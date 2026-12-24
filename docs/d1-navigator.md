# d1 navigator

d1-2B is a decision model: it answers named questions about a state in one forward pass and
generates no tokens. The navigator asks it one `choice` question per step over a serialized
accessibility tree and receives the next action key with its probabilities. No screenshot,
no vision encoder, no coordinates from the model: a tap uses the bounds of the node the
chosen key names.

## Data shapes

One screen (`Screen`) is what the selector needs:

```json
{"app": "com.android.settings", "w": 1080, "h": 2400,
 "nodes": [{"id": 7, "role": "Button", "text": "Search", "desc": "",
            "viewId": "search", "b": [56, 210, 1000, 280],
            "clickable": true, "longClickable": false, "scrollable": false,
            "editable": false, "enabled": true, "focused": false}]}
```

`role` is the class name's last segment. `viewId` is the last segment of the Android
`view_id_resource_name` (empty when absent). `desc` is `content_description`, falling back
to `hint_text` then `tooltip_text`. `b` is `[left, top, right, bottom]` in screen pixels.
The fixture and the live dumper produce the same `nodes` list; `TreeSerializer` does the
rest.

## Serializer

`TreeSerializer.serialize(screen)` returns the state JSON, the candidate options and the
candidate table, deterministically:

1. Drop a node with zero-area bounds, bounds outside `0..w`/`0..h`, `enabled == false`, or
   `text`, `desc` both blank and no interactive flag.
2. Drop exact duplicates (`b`, `role`, `text`, `desc`, flags equal), keeping the first.
3. Keep `clickable || longClickable || scrollable || editable || text.isNotBlank() ||
   desc.isNotBlank()`.
4. If more than 80 candidates remain, keep interactive nodes first in document order, then
   text nodes in document order, then restore document order. Renumber ids `0..n-1`.
5. Labels are collapsed to single spaces and clipped to 80 characters (`...` at the end).
   Option key `tap:<id>`, description `tap <role> "<label>" id:<viewId> at l,t,r,b` with
   `<label>` the longer of text and desc, the ` id:<viewId>` part only when a view id exists,
   and no quoted label when both are blank (`tap <role> id:<viewId> at l,t,r,b`, or
   `tap <role> at l,t,r,b` without a view id). For a candidate with `longClickable`, also
   `hold:<id>` with the same description prefixed `long press` instead of `tap`.
6. Then, in this order: `scroll:down`, `scroll:up`, `scroll:left`, `scroll:right`, `back`,
   `home`, `wait`, `done`, with fixed descriptions.

The state JSON is `{"app", "w", "h", "nodes": [{"id", "role", "text", "desc", ["viewId"],
"b", "clickable", "longClickable", "scrollable", "editable", "focused"}]}` with renumbered
ids, clipped text/desc, `viewId` only when non-blank and only the kept nodes; `enabled` is
dropped because disabled nodes are never candidates.

## Question

One `choice` question, `next`:

- `instructions`: `"Instruction: <step instruction>\nWhich single action on this screen
  moves the task forward?"` (the export keeps both `instruction` and `goal`; the eval asks
  with `instruction` unless `-e goal 1`)
- `criteria`: the option keys and descriptions from the serializer.

Answer JSON from the JNI: `{"next": {"type": "choice", "choice": "tap:3",
"confidence": 0.62, "probabilities": {"tap:3": 0.62, ...}, "promptTokens": 2503,
"prefillMs": 16891.3}}`. For `noul`: `{"q": {"type": "noul", "noul": 0.93,
"promptTokens": 12, "prefillMs": 1.5}}`.

## Native API

`cpp/geto_jni.cpp` ports the LFM3-D1 subset of `tools/server/server-decision.cpp`:

- `nativeIsDecision(handle)` true when the GGUF has LFM3-D1 decision metadata.
- `nativeDecide(handle, stateJson, questionsJson)` renders each question with the model's
  `systemone` template (`llama_model_chat_template(model, "systemone")`, jinja),
  `common_tokenize(vocab, prompt, false, true)`, one decode in one batch, scores each option
  as the max logit over its label token group, softmax with the model metadata
  temperatures (`choice.<bucket>`, `noul.2`), and returns the answers JSON.
- Question types: `choice`, `noul`. Limits: 255 options; prompt tokens must fit `n_ctx`.
- A decision model loads with `n_batch` and `n_ubatch` equal to the caller's `n_ctx`
  (`D1EvalTest` uses 16384), because one question is decoded in one batch; a prompt larger
  than `n_ctx` is an error, never a truncated prompt.

## Eval

Fixture: 100 rows from the AndroidControl test split (`splits.json`), written by
`tools/android_control_export.py` to `app/src/androidTest/assets/android_control_eval.jsonl`.
Each row: `episode`, `step`, `w`, `h`, `app`, `instruction`, `goal`, `action`
(`{"type","x","y","direction","text","app"}`) and `nodes` from the observation the action
starts from. The tree text only exists in the GCS TFRecords; the HF parquet mirrors drop
it or keep boxes only. The 100 rows come from 25 test episodes with per-type quotas: click
60, scroll 18, input_text 8, navigate_back 8, wait 4, open_app 2. The sampled stream has
long_press in about 0.3% of actions and no navigate_home at all, so those two are not
represented and their rows were reallocated. All 60 tap points fall inside a kept node's bounds.

`D1EvalTest` (`am instrument -e model <gguf> -e devices CPU,HTP0 -e limit 100 -e offset 0
-e goal 0 -e ctx 16384 -e threads 4 -e dump 0`): runs rows `offset` .. `offset+limit-1`.

- one model load per device at `n_ctx 16384`, then one `nativeDecide` per row
- type accuracy: the chosen option's kind maps to the action type (`tap:` -> click,
  `hold:` -> long_press, `scroll:*` -> scroll, `back` -> navigate_back, `home` ->
  navigate_home, `wait` -> wait). `input_text` and `open_app` have no option, so they count
  as wrong in `typeAcc` (all rows); `typeAccExpr` is the same score over the expressible
  rows only
- target hit rate for `click` and `long_press` rows: the chosen node's bounds contain the
  ground-truth `(x, y)`; a chosen non-tap option is a miss
- scroll direction accuracy for `scroll` rows
- coverage: rows whose ground-truth type is expressible (all but `input_text` and
  `open_app`, whose text and app name come from outside the model)
- latency: prompt tokens, prefill ms, prefill tok/s, total ms per decision, load ms
- log lines: `D1EVAL ...` per row, `D1EVAL_SUMMARY device=... n=... typeAcc=... hit=...
  coverage=... promptTokens=... prefillMs=... prefillTps=... msPer=... loadMs=...` on
  tag `GetoD1`.

## Results

`D1EvalTest` on the QDC device, d1-2B Q4_K_M, 100 fixture rows, `n_ctx 16384`, HTP0, one
`choice` question per step:

| Fixture / serializer | typeAcc | typeAccExpr | hit | scroll | coverage | promptTokens | prefillMs | msPer |
| --- | --- | --- | --- | --- | --- | --- | --- | --- |
| baseline (no viewId, full labels) | 0.660 | 0.733 | 0.500 | 0.333 | 0.900 | 6227.8 | 1404.1 | 1419.9 |
| + viewId, 80-char clip, viewId in options | 0.690 | 0.767 | 0.533 | 0.389 | 0.900 | 6462.4 | 1506.0 | 1524.4 |

Tested and rejected on the same rows and device:

- two-stage `kind` then `target` question: typeAcc 0.620, typeAccExpr 0.689, hit 0.450,
  scroll 0.500, promptTokens 8158.0; the kind question alone matched the ground-truth type on
  about half the sampled rows and click rows pay two prefills.
- `tap` options restricted to interactive nodes: typeAcc 0.650, typeAccExpr 0.722, hit
  0.550, scroll 0.278, promptTokens 5779.1.

The text-only fixes move accuracy only a little: after `viewId`, 14 of the 25 tap rows whose
ground-truth node has no text still have no text, hint, tooltip or view id, so those need the
screenshot or a different localization approach.

## QDC run

```sh
ADBQ="env ANDROID_ADB_SERVER_ADDRESS=127.0.0.1 ANDROID_ADB_SERVER_PORT=5037 adb"
$ADBQ push d1-2B-Q4_K_M.gguf /data/local/tmp/d1-2B-Q4_K_M.gguf
$ADBQ shell "run-as io.github.mrjones123.geto mkdir -p files/models"
$ADBQ shell "run-as io.github.mrjones123.geto sh -c 'cat > files/models/d1-2B-Q4_K_M.gguf' < /dev/null" # or cp from tmp
$ADBQ shell 'am instrument -w -e class io.github.mrjones123.geto.D1EvalTest \
  -e model /data/data/io.github.mrjones123.geto/files/models/d1-2B-Q4_K_M.gguf \
  -e devices CPU,HTP0 -e limit 100 \
  io.github.mrjones123.geto.test/androidx.test.runner.AndroidJUnitRunner'
$ADBQ logcat -d -s GetoD1
```

If HTP0 fails to load or decode, record the error and rerun with `Hybrid`.
