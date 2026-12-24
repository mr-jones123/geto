# Geto research

What was measured on the QDC Snapdragon units, how, what the numbers were, what failed and
why. Last updated 2026-12-24. This document replaces the seven dated 2026-12-23-*.md notes;
their raw `GetoPerf`, `GetoEval` and `GetoPerf`/thermal logs are still in the dated folders
listed under **Artifacts**.

## Sessions

| Date | Unit | llama.cpp | What ran |
| --- | --- | --- | --- |
| 2026-12-23 | (emulator) | v0.8.0 | first end-to-end smoke, Qwen2.5-1.5B |
| 2026-12-23 | sa1144067 | v0.8.0 | CPU and HTP0 perf on LFM2.5, Qwen2.5, Nanbeige; thermal; first tag-envelope tool eval |
| 2026-12-23 | sa1144964 | v0.8.0 | tool eval through llama.cpp's chat parser, then through the real Agent loop |
| 2026-12-23 | sa1145616 | v1.2.0 | DFlash2 draft build, n_max sweep, first speculative decode numbers |
| 2026-12-23 | sa1145737 | v1.2.0 | cooled A/B: CPU and HTP0 plain against draft (draft pinned to CPU) |
| 2026-12-23 | sa1146150 | v1.2.0 | 12-task eval base (with token-id parse fix) and draft run (reservation ran out) |
| 2026-12-24 | sa1147811 | v1.2.0 | CPU, HTP0, GPUOpenCL, Hybrid, plain and with the draft on the target device |
| 2026-12-24 | sa1148160 | v1.2.0 | benchmark workflow: Nanbeige PerfTest CPU/HTP0/GPUOpenCL plain and spec, d1-2B D1EvalTest HTP0, thermals/memory/battery sampled |
| 2026-12-24 | sa1148742 | v1.2.0 | Nanbeige HTP0 12-task eval with the eval fixes (npm shim, outcome grading) |
| 2026-12-24 | sa1148160 | v1.2.0 | d1-2B decision navigator: AndroidControl tree choice eval on CPU and HTP0 |

Every phone is a QDC Snapdragon unit: SM8975 (Snapdragon 8 Elite Gen 6 Pro), Android 17
(API 37), 8 cores, Hexagon arch v85 (HTP0), Adreno 850 (GPUOpenCL). The registered devices
line is `[GPUOpenCL:gpu, HTP0:gpu, CPU:cpu]`. The 23 Dec units reported 11.5 GB RAM; the
24 Dec unit (sa1147811) reports 15.5 GB, and its Adreno OpenCL driver is
`OpenCL 3.0 QUALCOMM build: 0891.7 Compiler E17.52.10.04` (global mem 7.6 GB, max alloc
2 GB). QDC reach: `ssh -i <key> -L 127.0.0.1:5038:<unit>.sa.svc.cluster.local:5037 -N
sshtunnel@ssh.qdc.qualcomm.com`, then `ANDROID_ADB_SERVER_ADDRESS=127.0.0.1
ANDROID_ADB_SERVER_PORT=5038 adb ...`. The reservation ends when the tunnel's host stops
resolving.

Models:

| Model | File bytes | Notes |
| --- | ---: | --- |
| LFM2.5-1.2B-Instruct Q4_K_M | 730,895,168 | |
| Qwen2.5-1.5B-Instruct Q4_K_M | 1,117,320,736 | |
| Nanbeige4.3-3B Q4_K_M | 2,793,675,360 | looped: 22 physical layers x 2, 44 layer passes over shared weights, 166,144 vocab |
| LFM3-1.7B-Instruct Q4_K_M | 1,099,627,808 | recurrent/hybrid memory |
| Qwen3.5-2B Q4_K_M | 1,280,835,840 | recurrent/hybrid memory |
| Nanbeige4.3-3B DFlash2 draft Q4_K_M | 513,918,176 | 5 layers, 872M params, block size 8 |
| d1-2B Q4_K_M (LiquidAI/d1-2B-GGUF) | 1,099,636,928 | LFM3-D1 decision model, 1.92B, text/tree state only (no mmproj) |
| SmolLM2-135M-Instruct Q4_K_M | 105,454,432 | non-decision control model for the refusal check |

## Instruments and protocols

`PerfTest` (`app/src/androidTest/.../PerfTest.kt`) measures one model per load:
`-e devices CPU,Hybrid,HTP0,GPUOpenCL`, `-e threads 6`, `-e ctx 4096`, `-e maxTokens 128`,
`-e runs N`, optional `-e draft <gguf>`. It logs one `GetoPerf` line per generation:

```
RESULT model=<file> run=<n> loadMs=<n> device=<name> tokens=<n> ttftMs=<n> decodeTps=<n> totalMs=<n> reply=<chars>
```

`ttftMs` is request to first token (model load excluded); `decodeTps` is (tokens - 1) over
first-to-last-token time; `totalMs` is the whole generation.

`EvalTest` (`app/src/androidTest/.../EvalTest.kt`) runs the 12 tasks of
`docs/tool-call-eval.md` through the real `Agent` loop (`maxRounds = 8`) against a fresh
fixture per task, grades the end state, and logs one `GetoEval` line per task. Arguments:
`model`, `modelName`, `runs`, `maxTokens`, `thinking`, `only`, `draft`, and since 2026-12-24
`device` (empty or `CPU` is CPU; any other value sets `gpuLayers = 99` and pins that ggml
device).

`tools/bench.py` (host) runs one of those classes and samples the device every ~2-4 s while
it runs: thermal zones, battery (capacity, voltage, current, charge counter) and the app's
RSS/HWM; `bench.py report DIR` writes the four-axis report (section 6).

Protocols:

- Perf prompt: system "You are a helpful assistant." plus "Write a short paragraph about
  coffee."; 128 output tokens unless stated; 6 threads; ctx 4096; model freshly loaded per
  run; plain sampler temp 0.2 / top-k 64 / top-p 0.95; speculative sampler temp 1.0 / top-k
  20 / top-p 0.95.
- Hexagon session (sa1144067): medians of 3 back-to-back runs per device, no cooldown.
- Cooled A/B (sa1145737) and the 24 Dec matrix (sa1147811): 40 s cooldown before every run,
  2 repeats per cell.
- Eval: `maxTokens 1024`, thinking on, one run per model on one unit. The first tool-eval
  run (tag envelope) used `maxTokens 256` and a first-call grader; the later native-parser
  run used `maxTokens 1024` and a first-call grader; the loop run grades the end state.

## Why the model and the chip shape the numbers

Nanbeige4.3-3B is a looped model. llama.cpp expands its 22 layers to 44 (sharing the
physical weights between the two loops) and its untied 166k output layer adds about 510M
parameters on top of ~2.24 GB of layer weights. Every token therefore reads about 4.7 GB of
weights. Dividing that by the measured decode rate gives roughly the same memory bandwidth
on the CPU for all models:

| Model | bytes/token (approx) | CPU decode tok/s (v0.8.0) | implied GB/s |
| --- | ---: | ---: | ---: |
| LFM2.5-1.2B | 0.65 GB | 81.8 | ~53 |
| Qwen2.5-1.5B | 0.90 GB | 57.5 | ~52 |
| Nanbeige4.3-3B | 4.7 GB | 13.4 | ~63 |

So Nanbeige decode is memory-bandwidth bound on the CPU, which is why it decodes about 5x
slower than LFM here (model size x2, loop x2). That also explains the shape of the NPU
result: prefill is compute bound (HTP0 cut TTFT 4.6x to 5.3x on v0.8.0), decode is
bandwidth bound (HTP0 moved decode by -10% to +6% on v0.8.0). The chip's decode advantage
grew on later units and versions (table under "How the device comparison moved"), so the
bandwidth story was inferred from v0.8.0 and the CPU; it does not fully explain the later
HTP0 numbers.

Thermal (sa1144067, one 512-token generation per device, cooled below 45 C first, zones
sampled every 3 s):

| Zone | CPU run | HTP0 run |
| --- | --- | --- |
| CPU cpu-6-0 | 41.7 -> 103.4 C | 43.0 -> 50.6 C |
| CPU cpu-4-0 | 41.7 -> 102.2 C | 42.7 -> 51.8 C |
| NPU nspllv-0-0 | 38.4 -> 56.9 C | 39.0 -> 89.0 C |
| NPU nspq6 | 38.1 -> 59.6 C | 38.4 -> 80.3 C |
| NPU nspmxutop | 38.1 -> 57.5 C | 38.7 -> 76.9 C |
| GPU gpu-0-0 | 39.6 -> 54.6 C | 40.3 -> 54.6 C |
| result | 512 tok, 108.6 ms TTFT, 80.48 tok/s | 512 tok, 22.2 ms TTFT, 72.44 tok/s |

The CPU run hit 103 C on the big cores within about 6 s; the NPU run heated the NPU zones
to 80-89 C and left the CPU near 55 C. Neither run lasted long enough to show sustained
throttling, and no thermal run exists for Nanbeige.

Hybrid-memory models (LFM3, Qwen3.5) behave differently from Nanbeige in the eval loop.
Their recurrent state refuses a suffix trim in `llama_memory_seq_rm`, so `nativeGenerate`
clears the KV cache and re-prefills the whole ~1500-token prompt on every task (TTFT 3.2 to
6.1 s for LFM3, 5.6 to 11.4 s for Qwen3.5). Nanbeige trims normally: 26.5 s for the first
task's cold prompt, then 600 to 1015 ms per task.

## What was measured, in order

### 1. First smoke (emulator, v0.8.0, Qwen2.5-1.5B)

Android 37 arm64 emulator, Pixel 6 profile, headless. The prompt "Write index.html with
heading Hello Geto then call preview" produced a `write_file` call and a `preview` call,
wrote 98 bytes through SAF, and the WebView rendered the page. The `run_command` approval
card appeared; the fake Termux path returned the expected refusal. Nothing crashed. That
run found the edge-to-edge UI bug (`targetSdk 36` put the header under the status bar), fixed
with `statusBarsPadding`, `navigationBarsPadding`, `imePadding`. No throughput was measured
on the emulator, on purpose: all numbers come from the QDC phones.

### 2. Hexagon NPU on v0.8.0 (sa1144067)

Medians of 3 runs each, 6 threads, ctx 4096, short prompt:

| Model | Device | Load ms | TTFT ms | Decode tok/s |
| --- | --- | ---: | ---: | ---: |
| LFM2.5-1.2B Q4_K_M | CPU | 503 | 104.2 | 81.76 |
| LFM2.5-1.2B Q4_K_M | HTP0 | 461 | 22.8 | 73.60 |
| Qwen2.5-1.5B Q4_K_M | CPU | 745 | 111.0 | 57.51 |
| Qwen2.5-1.5B Q4_K_M | HTP0 | 666 | 30.7 | 52.21 |
| Nanbeige4.3-3B Q4_K_M | CPU | 2501 | 608.7 | 13.43 |
| Nanbeige4.3-3B Q4_K_M | HTP0 | 2482 | 127.6 | 14.22 |

What it took to make ggml-hexagon run:

1. llama.cpp built with `GGML_BACKEND_DL=ON`, so each backend is a module loaded from
   `applicationInfo.nativeLibraryDir` (`ggml_backend_load_all_from_path`). Without it
   `libggml.so` drags in `libggml-opencl.so` and its `libOpenCL.so`.
2. `packaging.jniLibs.useLegacyPackaging = true`, so the native libs are extracted and the
   loader can scan the directory.
3. `<uses-native-library>` entries for `libcdsprpc.so` and `libOpenCL.so` with
   `required="false"`; API 31+ refuses vendor public libs otherwise.
4. `ADSP_LIBRARY_PATH` set in `nativeInit` to the app lib dir plus the vendor DSP paths
   (`libggml-htp-v85.so` is loaded by name from the DSP); without it the session failed
   with `error 0x80000406`.
5. Device selection through `mp.devices` (`ggml_backend_dev_by_name`) and
   `mp.n_gpu_layers = 99` for a non-CPU device.

Not checked then: GPUOpenCL, long-context prefill, sustained runs, and accuracy parity
between backends.

### 3. Tool calling (sa1144067, sa1144964, v0.8.0)

Three iterations, each measured with the same 12 tasks:

| Harness | LFM | Qwen | Nanbeige |
| --- | ---: | ---: | ---: |
| Hand-written tag envelope, first call (LFM2.5, Qwen2.5) | 1 / 24 | 8 / 24 | 1 / 12 |
| Native chat template parser, first call (LFM3, Qwen3.5) | 10 / 12 | 5 / 12 | 6 / 12 |
| Real Agent loop, end state graded | 11 / 12 | 11 / 12 | 10 / 12 |

The tag envelope failed because the models write their own syntax instead (attributes, bare
`list_files()`, `<think>` blocks, native XML), so the hand-written parser scored 20 of 36 and
12 of 36 replies as broken. Switching to llama.cpp's own chat template and parser removed
every broken reply. The first-call grader then scored 14 of its 15 misses as "the model
called `list_files` first"; the loop grader measures the end state, so exploration no longer
fails a task.

Loop costs (one run each, CPU): LFM3 22 calls, 311 s; Qwen3.5 31 calls, 604 s; Nanbeige
40 calls, 2184 s (one generation observed at 1.26 tok/s, probably thermal throttling, the
rest 8 to 9 tok/s). Every model fails `shell_01` (none knows
`npm create vite ... --template vanilla`); Nanbeige also fails `read_02` (it read 15 lines
instead of 11).

Fixes that got there: `common` linked into `libgeto.so` (`LLAMA_BUILD_COMMON=ON`);
`nativeChatPrompt` / `nativeChatParse` bridge JSON to llama.cpp's chat layer;
`common_chat_parser_params(chat_params)` needs the parser arena assigned explicitly; one
repeated assistant-header copy is stripped from the reply; a refused KV suffix trim clears
the cache and re-prefills instead of appending to stale state.

### 4. DFlash2 speculative decoding and llama.cpp v1.2.0 (sa1145616, sa1145737, sa1146150)

llama.cpp moved from v0.8.0 to v1.2.0 for `common_speculative`. The draft is loaded with
`common_speculative_init_from_params` (`COMMON_SPECULATIVE_TYPE_DRAFT_DFLASH2`, `n_max = 3`,
`probabilistic = true`), target context gets `n_rs_seq = 3` for rollback, and the spec path
uses temp 1.0 / top-k 20 / top-p 0.95. `generate_speculative` prefills through
`llama_process` + `common_speculative_process`, drafts up to 3 tokens, verifies
[anchor + drafts] in one target forward, accepts with
`common_sampler_sample_and_accept_n_rejection`, trims the target KV to the accepted prefix,
and clears the draft context's noise-block KV before and after drafting.

Draft-size sweep (sa1145616, single runs, 128 tokens, CPU):

| Draft n_max | Decode tok/s | Drafted / accepted |
| ---: | ---: | ---: |
| none | 11.39, 11.55, 11.10 | - |
| 7 (temp 0.2) | 10.81 | 316 / 81 |
| 7 (temp 1.0) | 12.61 | 275 / 87 (32%) |
| 4 | 14.13 | 167 / 84 (50%) |
| **3** | **16.92** | 144 / 77 (53%) |
| 2 | 9.76 | 116 / 69 (hot run) |

Breakdown at n_max 3 for 128 tokens: draft 0.95 s, target verify 6.35 s, feature inject
0.08 s, sampler accept 0.01 s, TTFT 0.83 s. The draft always re-prefills the prompt from
scratch: the draft reads target layer features at every prompt position, so the KV prefix
cannot be reused in spec mode.

Cooled A/B (sa1145737, 40 s cooldown, 2 repeats, draft pinned to CPU):

| Device | Run | Decode tok/s | TTFT ms | Drafted / accepted |
| --- | --- | ---: | ---: | ---: |
| CPU | plain | 11.67, 11.25 | 780, 740 | - |
| CPU | DFlash2 n_max 3 | **16.21, 18.43** | 839, 927 | 151/76, 136/81 |
| HTP0 | plain | 15.84, 15.85 | 126, 133 | - |
| HTP0 | DFlash2 n_max 3 (draft CPU) | 13.30, 13.76 | 368, 355 | 163/72, 153/76 |

So on the CPU the draft pays (11.46 -> 17.32 tok/s, +51%). On HTP0 with the draft pinned to
the CPU it cost 14%: the CPU draft ran at 43 ms/step instead of 20 ms/step and feature
injection went from 85 ms to 719-1188 ms per run, because target features crossed devices.

What went wrong on the way: the draft crashed on load on GPUOpenCL because `common_params`
defaults `n_gpu_layers = -1` and offloaded the draft to the Adreno compiler; fixed by
pinning the draft to CPU with a null-terminated `{cpu, nullptr}` device list (a single
device list must be null-terminated or llama.cpp reads past the vector). Acceptance was
4/111 until the draft context's noise-block KV was cleared before and after drafting; then
it reached 53% at n_max 3.

The v1.2.0 tool-call regression: Nanbeige fell from 10/12 to 1/12 with `calls=0` after the
bump, although it still emitted proper `<tool_call>` XML. v1.2.0's PEG parsers match
special tokens like `<think>` and `<tool_call>` by token id, and a text-only
`common_chat_input` leaves every slot NULL. The fix records each generated piece with its
token id in `Session.last_reply` and tokenizes the generation prompt too
(`docs/tool-call-schema.md`). Re-measured with the fix:

| Run (sa1146150, v1.2.0) | Result |
| --- | --- |
| `nb-v12base`, plain CPU | 11 / 12, only `shell_01` fails (10 of 12 log lines saved; the ring buffer dropped `list_01`/`list_02`) |
| `nb-v12spec`, draft on CPU, temp 1.0 | 5 of 5 reached before the reservation ran out: `list_01`, `list_02`, `read_01`, `read_02`, `write_01`, each 5 to 13 minutes |

The spec run's slowness is not only the sampler. The saved logs give per-task ms and call
counts. On the three tasks present in both v1.2.0 logs: `read_01` 64 s plain against 313 s
with the draft (1 call each), `read_02` 123 s against 405 s, `write_01` 354 s against 805 s
(6 calls each). That is about 42 s per round plain and 127 s per round with the draft, with
nearly the same round count, so most of the loss is per-round cost, where the from-scratch
prefill in spec mode is a confirmed contributor.

The draft placement was then changed (`ebf4e12` + rebuilt `libgeto.so` `c0799f0`): the
draft follows the target device (same pinned device, hybrid when the target is hybrid, CPU
when the target is CPU) instead of always CPU. That is measured on 24 Dec below.

### 5. Adreno GPU, Hybrid and draft-on-target (sa1147811, 2026-12-24, v1.2.0)

Same unit, same session, two repeats per cell with 40 s cooldown, 128 tokens, short prompt.
Plain model:

| Device | TTFT ms | Decode tok/s | Total ms | Load ms |
| --- | ---: | ---: | ---: | ---: |
| CPU | 536 | 11.82 | 11,284 | 1,085 |
| HTP0 | 107 | 20.40 | 6,330 | 1,100 |
| GPUOpenCL | 1,257 | 14.63 | 9,940 | 7,189 (plus one cold-cache crash) |
| Hybrid | crash | crash | crash | crash |

With the DFlash2 draft, which now runs on the target device:

| Target | TTFT ms | Decode tok/s | Total ms | Accepted | Steps | Draft ms/step | Verify ms/step |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| CPU | 562 | 16.89 | 8,095 | 151 / 300 (50%) | 50.5 | 19.1 | 126.2 |
| HTP0 | 143 | 9.28 | 13,825 | 53 / 596 (9%) | 99.5 | 23.0 | 111.9 |
| GPUOpenCL | 1,325 | 9.11 | 15,291 | 161 / 278 (58%) | 46.5 | 127.4 | 164.8 |
| Hybrid | 1,299 | 7.54 | 18,155 | 58 / 581 (10%) | 97.5 | 25.4 | 142.3 |

What this says, on this unit:

- HTP0 plain is first on decode and total time. CPU with the draft is the best draft setup
  at 16.89 tok/s but second overall.
- GPUOpenCL plain lands between CPU and HTP0 (decode 14.63, TTFT 1.26 s, load 7.2 s). Its
  prefill is slow and its load is dominated by loading the compiled OpenCL kernel cache.
- The draft on GPUOpenCL produces good drafts (58% accepted) but costs 127 ms per step
  against 19 ms on CPU, so GPU + draft is slower than GPU plain.
- The draft on HTP0 collapses acceptance to 9% (53 of 596) against the 44-50% seen when the
  draft ran on CPU on sa1145737. HTP0 plain is 20.40 tok/s; with the draft on HTP0 it is
  9.28.
- Hybrid with the draft ran but showed the same ~10% acceptance as the HTP0-draft cell.

### 6. d1-2B decision navigator on AndroidControl trees (sa1148160, 2026-12-24, v1.2.0)

Unit: SM8850 ("Canoe"), Android 16, 8 cores, 23.7 GB RAM, Hexagon v81
(`libggml-htp-v81`). Model: LiquidAI d1-2B-GGUF Q4_K_M, 1,099,636,928 bytes, no mmproj;
the navigator reads the accessibility tree, not the screen. Build: llama.cpp v1.2.0 with the
LFM3-D1 decision path ported into `geto_jni.cpp` (`docs/d1-navigator.md`).

Protocol: `D1EvalTest` over `app/src/androidTest/assets/android_control_eval.jsonl`, 100 rows
from the AndroidControl test split (60 click, 18 scroll, 8 input_text, 8 navigate_back, 4
wait, 2 open_app), one `choice` question per row built by `TreeSerializer` (state up to 80
candidate nodes plus 8 global actions). `n_ctx 16384`, `n_ubatch = n_ctx` (a question is one
batch), threads 6, Q4_K_M, `goal=0` (step instruction).

| Fixture / serializer | Device | n | typeAcc | typeAccExpr | target hit | scroll dir | prompt tok | prefill ms | prefill tok/s | ms/decision | load ms |
| --- | --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| baseline (no viewId, full labels) | HTP0 | 100 | 0.660 | 0.733 | 0.500 (30/60) | 0.333 (6/18) | 6228 | 1404 | 4435 | 1420 | 835 |
| + viewId, 80-char clip, viewId in options | HTP0 | 100 | 0.690 | 0.767 | 0.533 (32/60) | 0.389 (7/18) | 6462 | 1453 | 4448 | 1470 | 1570 |
| two-stage kind then target (rejected) | HTP0 | 100 | 0.620 | 0.689 | 0.450 (27/60) | 0.500 (9/18) | 8158 | 1952 | 4180 | 1973 | 1201 |
| tap options interactive-only (rejected) | HTP0 | 100 | 0.650 | 0.722 | 0.550 (33/60) | 0.278 (5/18) | 5779 | 1370 | 4218 | 1390 | 1407 |
| CPU arm (not completed) | CPU | 100 planned | stopped after ~6 rows; ~6-8 s per 1k-token row at 8 threads (~50 min total) | | | | | | | | |

The baseline HTP0 log is `docs/research/2026-12-24-d1-navigator/htp0-100.log`;
the enriched run summary is in `docs/research/2026-12-24-d1-navigator/enriched-htp0-summary.txt`.
The CPU arm was stopped on request after ~6/100 rows because full CPU prefill was
~50 minutes; no CPU summary is reported.

Reading:

- `click` is 60 of 100 rows. The model picks a tap 53/60 times; the chosen node's bounds
  contain the ground-truth point 30/60 (50%).
- `input_text` 0/8, `navigate_back` 1/8, `wait` 0/4 and `open_app` 0/2 are the gap. One
  choice over node taps plus global actions almost never picks a global action, and
  `input_text` and `open_app` have no option at all (coverage 0.90).
- Scroll direction is 6/18. GT direction `right` (5 rows) drew `scroll:left` 3 times and
  GT `up` (4 rows) drew `scroll:down` 3 times. The option wording does not say whether
  "down" is the finger or the content, and the dataset means the finger; fix the wording
  before reading this as a model error.
- Confidence is low and separates right from wrong weakly: mean 0.39 for a correct type,
  0.34 for a wrong one, across 100+ options.
- HTP0 prefill is 4,435 tok/s over 6,228-token prompts, 1.42 s per decision, load 0.84 s.
- The cheap text fixes (viewId from `view_id_resource_name`, tooltip fallback, 80-char label
  clip, viewId in option text) moved type accuracy 0.660 -> 0.690, target hit 0.500 ->
  0.533, scroll 0.333 -> 0.389 on the same 100 rows. After the fix, 14 of the 25 tap rows
  whose target node has no text still have no text, hint, tooltip or view id.
- Two-stage (kind then target) was worse overall (0.620 type, 0.450 hit) though scroll
  direction rose to 0.500; the kind question alone matched the ground-truth type on about
  half of the sampled rows and click rows pay two prefills.
- Restricting tap options to interactive nodes cut prompt tokens to 5,779 and raised hit
  slightly to 0.550, but lowered type accuracy to 0.650 and scroll to 0.278; rejected.
- Parity: the JNI matches the recorded llama-server 0.8.0 b11960 golden request within
  0.004 probability (tolerance 0.02); a separate local llama.cpp v1.2.0 Mac build differed
  from the device CPU by up to 0.029 on fixture rows, so parity depends on the reference
  build/backend. Device CPU on the 5-row smoke was ~179-219 tok/s. The CPU arm was stopped.

### How the device comparison moved

| Setup | sa1144067 (v0.8.0) | sa1145737 (v1.2.0) | sa1147811 (v1.2.0) |
| --- | ---: | ---: | ---: |
| CPU plain tok/s | 13.43 | 11.46 | 11.82 |
| HTP0 plain tok/s | 14.22 | 15.85 | 20.40 |
| CPU TTFT ms | 609 | 760 | 536 |
| HTP0 TTFT ms | 128 | 130 | 107 |
| HTP0 against CPU, decode | +6% | +38% | +73% |

Units, llama.cpp versions and run protocols all changed between columns, so the growth of
the HTP0 decode advantage is not attributable to one cause. The CPU side did drop 15%
between v0.8.0 and v1.2.0 and stayed there on two different units (11.1-11.8).

### 6. Benchmark workflow on SM8850 (sa1148160, 2026-12-24)

A second QDC unit: SM8850 (Snapdragon 8 Elite Gen 5, board "canoe"), Android 16, 8 cores,
23.7 GB RAM, Adreno 840 (OpenCL 3.0). The unit had been left by the d1-2B decision-model
session (`docs/d1-navigator.md`); the leftover request dumps in the app's files dir were
deleted before measuring. Workloads: `PerfTest` on Nanbeige4.3-3B (128 tokens, 6 threads,
ctx 4096, plain and with the DFlash2 draft) and `D1EvalTest` on d1-2B-Q4_K_M (100
AndroidControl rows, HTP0). `tools/bench.py` runs the workload through `am instrument` and
samples the thermal zones, the battery and the app process memory while it runs, then
aggregates the run JSONs into `report.md` (artifacts:
`docs/research/2026-12-24-bench-sm8850/`). One run per cell, 40 s cooldown between cells.

| Run | Quality | Speed | Memory (peak RSS / HWM) | Thermal peak |
| --- | --- | --- | --- | --- |
| Nanbeige CPU plain | - | 9.27 tok/s, TTFT 636 ms, total 14.3 s, load 1.3 s | 3254 / 3255 MB | cpu 100.4 C, modem 91.1 C |
| Nanbeige HTP0 plain | - | 13.81 tok/s, TTFT 137 ms, total 9.3 s, load 1.5 s | 397 / 791 MB | npu 72.9 C, cpu 66.3 C |
| Nanbeige GPUOpenCL plain | - | 12.87 tok/s, TTFT 1729 ms, total 11.6 s, load 21.4 s | 790 / 1146 MB | cpu 99.3 C, modem 83.0 C, gpu 76.8 C |
| Nanbeige CPU + DFlash2 | - | 12.83 tok/s, TTFT 641 ms, total 10.5 s | 4266 / 4271 MB | cpu 104.2 C, modem 94.2 C |
| Nanbeige HTP0 + DFlash2 (draft on HTP0) | - | 7.91 tok/s, TTFT 179 ms, total 16.2 s, 26/297 accepted | 791 / 791 MB | npu 96.1 C, cpu 79.9 C |
| d1-2B HTP0, 100 rows | typeAcc 0.690, typeAccExpr 0.767, hit 0.533, scroll 0.389 | 1357 ms/decision, prefill 1343 ms, 6462 prompt tokens | 396 / 593 MB | npu 105.4 C, cpu 102.4 C, modem 91.9 C |
| Nanbeige HTP0, 12-task eval | 11/12 (`shell_01` fails) | 726 s total, 25 to 145 s per task | 396 / 792 MB | npu 105.4 C, cpu 88.8 C, modem 91.5 C |
| Nanbeige HTP0, `shell_01` only, maxRounds 16 | 0/1 | 162 s, 16 calls | 790 / 790 MB | npu 105.8 C, cpu 86.8 C, modem 89.9 C |
| Nanbeige HTP0, `shell_01` only, maxRounds 16, real sh feedback | 0/1 | 214 s, 16 calls | 395 / 791 MB | npu 106.2 C, cpu 86.1 C, modem 89.2 C |

What it shows:

- Same order as the SM8975 unit: HTP0 plain first (13.81 tok/s, 9.3 s total), GPUOpenCL
  second (12.87), CPU third (9.27). HTP0 keeps its TTFT advantage (137 ms against 636 ms).
  All three are slower than the 24 Dec SM8975 unit (20.40 / 14.63 / 11.82); the chips and
  the builds differ, so this is a per-unit observation, not a chip ranking.
- DFlash2 on CPU is +38% decode here (9.27 -> 12.83); on HTP0 it again collapses (26 of 297
  accepted, 8.8%) and loses (7.91 tok/s). The 9% acceptance is not an SM8975 quirk.
- Memory separates the backends: CPU holds the 2.8 GB of weights in the process (3.25 GB
  RSS), HTP0 keeps them off-process on the DSP (397 MB RSS, 791 MB HWM), GPUOpenCL sits in
  between (790 MB RSS, 1.15 GB HWM). CPU + draft adds about 1 GB (4.27 GB RSS). MemAvailable
  never dropped below 18.8 GB of 23.7 GB.
- GPUOpenCL compiled its kernels from scratch on this unit too (21.4 s load) but did not
  crash: the cold-cache segfault seen on SM8975 is in the Adreno 850 driver (E17.52.10.04),
  and this unit's GPU is an Adreno 840.
- Thermals: a 14 s CPU generation takes the CPU zones from ~31 to 100 C; GPUOpenCL also
  heats the CPU (99 C); HTP0 heats the NPU (73 C) and leaves the CPU at 66 C. The 145 s
  d1-2B HTP0 eval pushed NPU zones to 105 C and CPU to 102 C (start 35 C, still 51 C three
  minutes later). No 512-token thermal run was repeated on this unit.
- Battery and energy: the QDC unit's battery telemetry does not reflect the workload.
  Capacity stays 100%, `current_now` stays 2 to 14 mA (0.02 to 0.05 W in the harness) in
  every run, and `charge_counter` never moves, against hundreds of mA a real phone draws.
  The harness records and integrates the axis, but these are idle-level samples, not energy.
- The 12-task eval on HTP0 (the quality axis for Nanbeige) scored 11/12 (`shell_01` fails,
  as on the CPU runs) in 726 s for 12 tasks against 2702 s on the SM8975 CPU, with 25 to
  145 s per task and 12.6 to 12.7 tok/s decode; memory stayed at the HTP0 baseline and the
  peak was the same NPU zone (105.4 C) as the d1 run. The `EvalTest` command line was
  `-e model <Nanbeige> -e modelName nanbeige-htp0 -e device HTP0 -e runs 1 -e maxTokens 1024
  -e thinking 1`.
- Raising the round cap does not fix `shell_01`. With `-e maxRounds 16 -e only=shell_01` on
  Nanbeige HTP0 the model used all 16 rounds (162 s) and never ran the scaffolder: it ran
  `which npm node`, `ls /usr/bin`, `echo hello`, `pwd`, `npm init -y site`, `cd site && npm
  install vite` and `npm install vite --yes`, plus `ls` checks. The eval's fake shell was
  returning `(recorded)` with exit 0 for every command at that point (no real feedback).
- The eval shell then executed commands for real (`/system/bin/sh` in the workdir, stdout,
  stderr and exit code returned to the model) and the same run was repeated: 16 calls,
  214 s, 0/1. With real feedback the model discovered there is no node or npm on the QDC
  unit and spent the rounds hunting for it (`which node npm`, `ls /usr/bin`, `command -v
  apt-get apk dnf`, `curl` of nodejs.org tarballs into `.node-install`, `uname`, and a
  final `run_command{}` with no command). So `shell_01` stays failed on this device for a
  second reason: the toolchain the task assumes is not there.
- Eval fixes after that run: every `run_command` now sources `eval-shim.sh` (node, npm and
  npx as shell functions on the device), `shell_01` is graded on the installed template
  (`site/package.json`, `site/index.html`, `site/src/main.js`) instead of the command
  string, `read_02` accepts `limit` 11 to 15, and `write_01/02/03` are graded by parsing
  the HTML, CSS and JS (`eval/EvalGrades.kt`, covered by 4 JVM tests). Not yet re-run on a
  device: the sa1148160 session had expired.
- Rerun on sa1148742 (SM8975, Android 17, 15.5 GB RAM, 23:42 to 00:13) after the eval fixes,
  Nanbeige HTP0: 11/12 in 564.5 s (15 to 103 s per task), only `shell_01` missed. With the
  shim in place the model asked `node --version && npm --version`, ran `cd site && npm
  create vite@latest vite-vanilla -- --template vanilla --yes` and `npm install`; the
  first outcome grader wanted the template files directly in `site/` and scored the
  subfolder a miss, so the grader now accepts `site/` or one subfolder of `site/`. A rerun
  of `shell_01` alone with that grader passed (8 calls, 72.9 s; this time `cd site && npm
  create vite@latest . -- --template vanilla --yes`). The earlier `shell_01` misses were the
  missing toolchain and the missing feedback; with a working npm the model reaches the
  scaffolder.
- A full 12-task rerun with the final grader (`eval-htp0c`) scored **12/12** in 556.1 s
  (`shell_01` 8 calls, 74.6 s), the first clean 12/12; thermal peak NPU 104.1 C, CPU 80.7 C,
  process RSS 337 MB / VmHWM 759 MB. An isolated `write_01` rerun produced no tool call once
  (1024 thinking tokens, empty reply) before passing on the next attempt, so single-task
  sampling variance is real.
- A first full run scored `write_02` as failed because the CSS comments broke the body
  grader (`/* dark */ color: #ffffff` had the comment in the property name); the grader now
  strips comments and `write_02` passes (5 to 6 calls, 42 to 50 s). The end-of-run `logcat
  -d` also lost two EVAL lines to the ring buffer (it counted 8 of 12), so `tools/bench.py`
  streams logcat into `<label>.logcat` from the start of a run.
- The d1-2B quality numbers match the SM8975 run (typeAcc 0.690, hit 0.533, scroll 0.389)
  and the latency is slightly lower (1357 ms per decision against 1470 ms).

## Crashes and slowness: causes

### Adreno 850 crashes compiling its OpenCL kernels on a cold cache

Symptom: the first GPUOpenCL run after a fresh install (or after `cl-cache` is cleared)
dies at model load with SIGSEGV in the vendor compiler:

```
libllvm-qgl.so  llvm::CloneFunctionInto <- LowerType <- CLBuiltinLoweringBase::PostProcessCoopMat
                <- CLBuiltinLoweringPass::run <- QGPUCLPassBuilder::runPipeline
<- libCB.so cb_build_program <- libOpenCL_adreno.so qCLDrvAPI_clBuildProgram
<- libggml-opencl.so build_program_from_source_ex <- ggml_cl_load_kernels_mul_mat_adreno
<- load_cl_kernels <- ggml_backend_buft_alloc_buffer <- llama_model_load_from_file
```

Cause: `ggml-opencl` is built with `GGML_OPENCL_USE_ADRENO_KERNELS`, and for device names
containing "850" `load_cl_kernels_coopmat` compiles a set of cooperative-matrix kernels at
model load (`cl_qcom_kernel_cooperative_matrix` builtins). The phone's OpenCL compiler is
E17.52.10.04, and it segfaults in `PostProcessCoopMat` while lowering one of them (a null
dereference at 0x70). The device also reports `failed to load libadreno-opencl-kernels.so,
will use builtin kernels`, so every program is built from source on the phone. Reproduced
twice: on the first GPU run of the session and again after deleting
`/data/user/0/io.github.mrjones123.geto/cache/llama.cpp/cl-cache` and rerunning. The run
after the crash works: 321 of 329 kernels are then in `cl-cache`, load takes 7.1 to 7.8 s
(against 1.0 to 1.4 s for CPU/HTP0) and decode is 14.5 to 14.6 tok/s. Loading the cached
programs is itself part of the 7 s load.

### Hybrid plain crashes in ggml_cl_rope

Symptom: `device=Hybrid` plain crashes on both runs with SIGSEGV at `ggml_cl_rope+0x68`
inside `libggml-opencl.so`, during `llama_decode`, right after the OpenCL backend compiled
its flash-attention kernels. The faulting instruction is `ldr x13, [x20, #8]` where `x20`
is `dst->extra` (`offsetof(ggml_tensor, extra) == 0x140`). `dst->extra` held `0xe98b1c00`,
so `extra->offset` faults at `0xe98b1c08`; `GGML_ASSERT(dst->extra)` passes because the value
is non-zero.

Cause: llama.cpp's `ggml_cl_compute_forward` sends `GGML_OP_ROPE` to `ggml_cl_rope` when
`tensor->extra || src0->extra || src1->extra` (`any_on_device`), and `ggml_cl_rope` then
treats all three `extra` pointers as OpenCL extras. Under Hybrid the scheduler runs a graph
across `GPUOpenCL` and `HTP0` (see next section), so a rope node can reach the OpenCL op
with a `dst` that was not allocated in an OpenCL buffer, and the garbage in its `extra`
field is dereferenced. With a single pinned device every tensor is that backend's, which is
why CPU, HTP0 and GPUOpenCL runs never hit it. Hybrid with the draft ran twice without
crashing, so the failure depends on the layer split llama.cpp chose for that run; it is a
llama.cpp ggml-opencl/scheduler bug reached through Geto's "no device pinned" option, not
something in the JNI.

### Hybrid is not HTP0 plus CPU

Geto's `Hybrid` means `mp.devices = nullptr` with `n_gpu_layers = 99`. llama.cpp's
`llama_prepare_model_devices` then takes every device of type `GPU` from all loaded backends
(skipping duplicates only when both report the same `device_id`) and splits layers across
them with the default `LLAMA_SPLIT_MODE_LAYER`; CPU handles ops no offload backend supports.
On this phone that list is `GPUOpenCL` and `HTP0`, so Hybrid is a three-backend scheduler.
That is why plain Hybrid crashed inside `ggml-opencl`, and why Hybrid with the draft showed
the HTP0-like 10% acceptance. The docs' earlier description of Hybrid as "HTP plus CPU" is
wrong. A true HTP-plus-CPU mode is just the `HTP0` pin, because llama.cpp already falls back
to CPU for unsupported ops.

### Draft on HTP0 drops acceptance to 9%

The 24 Dec matrix measures the "draft follows the target" change for the first time. On
HTP0, the draft on HTP0 was accepted 53 times out of 596 (9%) and the run took 99.5 steps to
produce 128 tokens, against 44-50% acceptance and 48-55 steps when the draft ran on CPU
(sa1145737). Draft per step was 23 ms and verify 112 ms, so the target side was not slow;
the drafts themselves were rejected. Whether this is a Hexagon numerics problem in the draft
model or in the target features fed to it is not isolated. GPUOpenCL and CPU drafts are both
around 50-58%, so the collapse is specific to HTP0 placement.

### Why the GPU is slow at prefill and at drafting

GPUOpenCL plain has TTFT 1.26 s against 0.54 s on CPU and 0.11 s on HTP0, and with the
draft it spends 127 ms per draft step and 165 ms per verify step. Decode at 14.63 tok/s is
below HTP0 (20.40) and above CPU (11.82). The OpenCL path here is running Adreno kernels
built from source at load, on a driver whose compiler is old enough to crash on the A850
cooperative-matrix kernels; no further tuning was attempted.

### Why speculative decoding loses in the agent loop

Two costs stack: the draft always re-prefills the prompt from scratch (the KV prefix cannot
be reused, because the draft needs target features at every prompt position), and the spec
sampler is temp 1.0 against 0.2. In the v1.2.0 eval logs, rounds took about 127 s with the
draft against 42 s plain on the same three tasks, with nearly equal round counts (12 against
13). The sampler alone does not explain that: a round capped at 1024 tokens at 17.3 tok/s
with a 26 s prefill would take about 86 s, not 127 s, so either decode in the loop ran
slower than the benchmark rate or prefill costs more than the 26.5 s cold measurement. The
logs hold no per-round TTFT or token counts.

### Other causes worth keeping

- The v1.2.0 tool-call parse regression is a token-id requirement in `common_chat_parse`
  (`docs/tool-call-schema.md`), not a prompt or template change.
- Recurrent/hybrid-memory models cannot trim a KV suffix; the code clears and re-prefills.
- The CPU decode regression between v0.8.0 and v1.2.0 (13.43 to 11.46-11.82) is consistent
  across two units but was never isolated.

## What worked

- llama.cpp's chat template and PEG parser for tool calls; all three model families work
  without per-model prompt text.
- Grading the 12 tasks on end state through the real Agent loop.
- The token-id reply record for v1.2.0 parsing.
- DFlash2 on CPU: 11.46 -> 17.32 tok/s in the cooled A/B, 53% acceptance at n_max 3.
- Hexagon packaging (dynamic backends, extracted libs, vendor lib declarations,
  `ADSP_LIBRARY_PATH`, device pin) and the 4.6x to 5.3x TTFT improvement on v0.8.0.
- HTP0 plain on sa1147811: 20.40 tok/s, 6.33 s for 128 tokens.
- The per-run and per-eval logging that made every number above reproducible.
- d1-2B as one choice over the accessibility tree: 0.733 type accuracy on the 90
  expressible rows (0.660 on all 100), 0.500 target hit on 60 clicks, 1.40 s per decision
  on HTP0 over a 6.2k-token prompt (4,435 tok/s prefill); the viewId/clip pass raised it to
  0.767 / 0.690 / 0.533 / 0.389. The JNI answer matches the recorded llama-server 0.8.0
  golden request within 0.004 probability; a local v1.2.0 Mac build differs by up to 0.029.

## What failed

- The hand-written tag envelope (1/24, 8/24, 1/12).
- The first-call grader as a measure of ability (exploration fails it).
- Sampler/temperature as the sole explanation for the slow draft eval (see above).
- Draft on GPUOpenCL (works, 58% accepted, but 9.11 tok/s).
- Draft on HTP0 (acceptance 9%, 9.28 tok/s).
- Hybrid plain (crashes in ggml_cl_rope).
- GPUOpenCL cold kernel cache (one crash after every cache clear).
- Treating the split draft (target HTP0, draft CPU) as a spec-on-NPU measurement: it mixed
  a crash workaround with a measurement.

## Open questions and how to run them

- The 12-task eval has not run on GPUOpenCL (HTP0 is done: 11/12 in 726 s, section 6).
  `EvalTest -e device GPUOpenCL` runs it; expect the slow prefill to dominate.
- HTP0 with the draft pinned to CPU on sa1147811 is no longer reachable without reverting
  the draft-follows-target placement; it is the fair comparison for the 20.40 tok/s plain
  HTP0.
- The remaining 7 tasks of the Nanbeige + DFlash2 CPU eval (`-e only=write_02,write_03,
  search_01,delete_01,shell_01,preview_01,none_01 -e draft <draft.gguf>`).
- Process RAM with the draft loaded (only the 490 MB file size is known).
- d1-2B navigator: fix the scroll direction wording (finger or content), add an `input_text`
  path for the 8 rows that need it, and choose between screenshot/vision input and a
  learned node reranker for the 14/25 unlabeled icon targets. Re-run `D1EvalTest` with
  `-e devices HTP0 -e limit 100`.
- d1-2B accuracy and latency on CPU again (the CPU arm was stopped after ~6/100 rows);
  compare the same 15 rows on HTP0 to check parity per device.
- Long-prompt prefill on HTP0 and GPUOpenCL (the CPU numbers are 26.5 s cold, 0.6 to 1.0 s
  warm for the ~1500-token tool prompt).
- GPUOpenCL at long context and thermal behaviour; Nanbeige thermal on any device.
- Why the draft on HTP0 gets rejected; why v1.2.0 CPU decode is 15% below v0.8.0.
- The remaining Hybrid and draft-placement levers named in the GenieX investigation:
  `GGML_HEXAGON_*` env defaults already match GenieX's recommendation in v1.2.0; QAIRT's
  `qairt` backend ignores speculative decoding and has no Nanbeige model spec.

## Artifacts

| Path | Content |
| --- | --- |
| `2026-12-23-hexagon-sm8975/` | `perf-{lfm,qwen,nanbeige}.txt` (`GetoPerf` lines), `thermal-lfm-{cpu,htp0}.txt`, `perf-thermal-*.txt` |
| `2026-12-23-tool-eval/` | raw `GetoEval` JSONL for the tag-envelope run |
| `2026-12-23-tool-eval-native/` | raw `GetoEval` JSONL for the native-parser first-call run |
| `2026-12-23-tool-eval-loop/` | raw `GetoEval` JSONL for the Agent-loop run |
| `2026-12-24-adreno-gpu/` | `summary.txt` (24 Dec runs), `crash-gpuopencl-cold-cache.txt`, `crash-hybrid-plain.txt` |
| `2026-12-24-bench-sm8850/` | `tools/bench.py` run JSONs and `report.md` from sa1148160 |
| `2026-12-24-bench-sa1148742/` | eval run JSONs and `report.md` from sa1148742 (fixed eval) |

Not in the repo: the 23 Dec DFlash2 and eval logs (`/Users/xy/geto-npu/results/`,
`/Users/xy/geto-npu/eval/`) and the 24 Dec full logcat files
(`/Users/xy/geto-adreno/logcat-*.txt`).
