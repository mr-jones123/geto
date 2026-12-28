# Lookahead replay, prediction and hybrid probes (L1-L5)

Device: QDC `60eeb749` SM8750 (`sun`), Android 16, 15.5 GB, Hexagon v79.
Model: Nanbeige4.3-3B Q4_K_M, 2,793,675,360 B, sha256
`13e6af49c47760a4f05cb438ca6d0828ff351f937e9f3fd78ae87a54b23c67d8`.
Base revision: `3300838` (`ui-bench`). Build: `app-debug.apk` from this worktree with the
rebuilt `libgeto.so`. Instrumented probes use `HTP0`, threads 6, `thinking off`, no DFlash,
greedy sampling, `ctx=8192` for the long fixed probes and `ctx=2048` for short/repeat probes.

## L1 - replay opportunity (offline probe)

A real `UiBenchTest#writeTrace` run on the installed APK (greedy, HTP0) produced 3
generations and two successful `write_file` calls (`index.html` 1,763 B, `styles.css`
1,506 B). Token IDs were captured from the APK and replayed with `tools/replay_probe.py`
(`raw/write-trace1-tokens.jsonl`, `raw/probe-write-trace1.txt`):

| family | serial steps | chain steps saved @2 / @4 / @8 / @16 | tree steps saved @2 / @4 / @8 / @16 | rows spent @8 / @16 | accepted drafts @8 / @16 | tokens/row @16 | table entries |
| --- | ---: | --- | --- | --- | --- | ---: | ---: |
| html (768 tok) | 768 | 209 / 304 / 338 / 356 | 209 / 304 / 338 / 356 | 1193 / 1816 | 339 / 357 | 0.423 | 18125 |
| css (750 tok) | 750 | 201 / 307 / 340 / 345 | 201 / 307 / 340 / 345 | 1348 / 2341 | 340 / 346 | 0.320 | 26305 |

Replay saves simulated steps on both files at every row budget (stop rule not triggered).
Rows spent exceeds committed tokens once rejected drafts are counted; tokens/row stays below
1. The tree never beat the chain at equal rows on this trace, so L4's prerequisite was not
met.

## L2 - exhausted writes

`UiBenchTest#exhaustedWriteFixture` passed on device: the oversized write stopped with
`Stopped on round 1: write_file was truncated at the context limit after 900 of 900 output
tokens (prompt 15484 of 16384 tokens, 900 remaining)`, left no file, was not retried, and
the fitting control wrote `index.html` and called `preview` (`raw/fixture.logcat`).

## L3 - chain verification on HTP0

Fixed-context probes (`UiBenchTest#lookaheadProbe`, greedy HTP0):

| probe | policy | prompt tokens | output tokens | ms | exact token IDs vs serial |
| --- | --- | ---: | ---: | ---: | --- |
| short | serial | 45 | 19 | 1486 | baseline |
| short | replay rows 8 | 45 | 19 | 1451 | yes (2 accepted / 3 drafts, 20 rows) |
| repeat line (32-token repeating continuation) | serial | 90 | 32 | 2427 | baseline |
| repeat line | replay rows 4 | 90 | 32 | 1772 | yes (22 accepted / 22 drafts, 32 rows) |
| long (`fill=300`) | serial | 3045 | 32 | 6042 | baseline |
| long | replay rows 2 | 3045 | 32 | 6039 | yes (5 accepted / 5 drafts, 32 rows) |
| long | replay rows 4 | 3045 | 32 | 5689 | no: token 28 13241 vs 43567 (8/9 accepted, 33 rows) |
| long | replay rows 8 | 3045 | 32 | 5582 | no: token 28 13241 vs 43567 (9/14 accepted, 37 rows) |

The repeat control shows multi-token full-match batches are faster with identical token IDs.
On the 3045-token prompt, any partial batch changes the KV values enough for HTP numerical
differences to flip a later near-tie at token 28; full prefill rollback did not remove the
flip.

The live agent control (`UiBenchTest#writeTrace`, same 632-token prompt, `maxTokens=768`,
`maxRounds=5`, HTP0 greedy) confirms the stop condition on a real write workload:
plain generated 3 rounds and saved `index.html` (1,763 B) and `styles.css` (1,506 B) in
148.3 s; replay rows 8 generated 2 rounds, diverged in token IDs at index 152 of round 1,
saved a different `index.html` (1,880 B), then hit the L2 output-limit stop on round 2 and
never wrote `styles.css` (119.4 s). Token IDs, file contents and tool effects all differ,
so per the plan's identical-output rule chain replay is not promoted over serial on HTP0;
it stays opt-in instrumentation.

## L4 - tree

Not landed. L1 showed tree steps saved = chain steps saved at equal row budgets on both the
HTML and CSS device traces, so the L4 scope gate ("only after L3 passes and L1 shows fewer
steps for trees at equal row budgets") was not met.

## L5 - prediction and hybrid tables

The offline probe implements replay, prediction and hybrid modes with a bounded
token-ID-suffix table, per-source longest-suffix matching, hit-rate buckets by
(source, match length, rank), merged children with higher score, and best-first tree
expansion. `tools/test_replay_probe.py` covers 19 cases (including unequal match lengths,
duplicate candidates, rank counts, unseen contexts, rejection before descendants, future
prediction isolation, and table memory).

On device, first-pass capture was implemented from Nanbeige loop 1 via
`llama_set_embeddings_layer_inp` at layer 22 and a CPU projection with the model output head:
setup copied 418,682,880 B of `output.weight` in 693 ms; the head cost about 143 ms per
committed context (4.7 s for 33 contexts). The effective settings and per-source counts
are logged (`mode`, `k`, `entries`, `tableBytes`, `predictions`, `published`, `msHead`,
`msSetup`), and every committed context logs its top-k tokens/ranks (`PREDICT` lines).
However, enabling the layer-input output changed final greedy tokens on the
3045-token HTP0 prompt at token 28 even with a one-draft batch (prediction rows 2:
13241 -> 43567 while replay rows 2 stayed exact). The backend therefore cannot expose
first-pass logits without changing final tokens in this configuration; per the plan we
report the missing capability and keep replay alone. Prediction/hybrid stay opt-in
instrumentation and are not promoted. Hybrid's replay component also hit the same
batch-numerical divergence on the long prompt.

## Raw evidence

`raw/` contains the bench JSON/logcat records, captured UiBench token traces and
`report.md`; the probe reports are `raw/probe-write-trace1.txt` and the top-level
`probe-write-trace1.json`. All timings are single fixed-context probes unless noted; no
thermal-matched five-pair claim is made because the correctness stop rule fired first.
