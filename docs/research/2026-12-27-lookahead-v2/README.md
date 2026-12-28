# Geto lookahead evaluation v2 — Nanbeige HTP0

**Decision: retain plain serial greedy decoding as the default.** No looked-ahead variant
passed the lossless correctness gate on HTP0. Stages 4-8 were not run because no variant
became eligible; the L2 exhaustion stop behavior remains intact.

Device `60eeb749` (SM8750, Android 16, 15.5 GB, Hexagon v79), model Nanbeige4.3-3B
Q4_K_M sha256 `13e6af49…67d8`, base revision `3300838`, HTP0, 6 threads, thinking off,
no DFlash, greedy explicitly enabled on both sides. Hashes and settings are in
`manifest.json`; raw JSON/logcat and probe outputs are in `raw/`.

## Comparison matrix verdict

| ID | Source / shape | Eligibility and result |
| --- | --- | --- |
| A | Serial, one row, capture off | Control. Serial repeats were stable (3/3 identical on short, repeat and 3045-token prompts). |
| B | Replay chain | **Rejected on correctness.** Widths 4/8 changed tokens on the 3045-token probe and on the live write trace; width 2 was exact but saved no decode time. See screening table. |
| C | Replay tree | **N/A.** Offline tree steps saved equal chain steps saved on both HTML and CSS (356/356, 345/345 at 16 rows); L4/C gate not met. |
| D | Historical intermediate top-k chain | **Ineligible.** Capture-only serial control changed final tokens without any proposals: short diverged at index 19 (serial EOS vs continuation, 26 tokens), long diverged at index 28 (`13241 → 43567`). Backend exposes loop-1 hidden state only by enabling an extra graph output that changes HTP numerics. |
| E | Replay + intermediate top-k chain | **N/A** (D capture gate failed). |
| F | Replay + intermediate top-k tree | **N/A** (C and D failed). |

## 1. Offline opportunity (complete)

Token traces were captured from the installed APK with token IDs and families:
a real `writeTrace` HTML/CSS pair (device IDs) and a `domainTrace` covering HTML, CSS,
JavaScript, Kotlin, JSON tool calls, code editing, math and conversation. Probe rows
include 2, 4, 8, 16 and 32; reports accepted/proposed drafts, committed tokens per
verification, simulated steps saved, rows spent, unused drafts, overlap, table bytes and
lookup time (`raw/probe-write-trace.txt`, `raw/probe-domain.txt`).

Replay-only, chain, row 8 (and row 32 in parentheses); source overlap was 0 because these
traces have replay observations only:

| family | tokens | steps saved @8 (@32) | accepted / proposed @8 | committed / verification @8 | rows @8 | table bytes |
| --- | ---: | ---: | --- | ---: | ---: | ---: |
| HTML write | 768 | 338 (360) | 339 / 1836 | 1.786 | 1193 | 817492 |
| CSS write | 750 | 340 (346) | 340 / 2310 | 1.829 | 1348 | 1206920 |
| HTML domain | 192 | 33 (33) | 33 / 470 | 1.208 | 298 | 158312 |
| CSS domain | 192 | 45 (45) | 46 / 540 | 1.306 | 297 | 158928 |
| JavaScript | 66 | 4 (4) | 4 / 145 | 1.065 | 89 | 74968 |
| Kotlin | 184 | 23 (24) | 23 / 488 | 1.143 | 224 | 149332 |
| JSON tool call | 141 | 34 (34) | 34 / 337 | 1.318 | 219 | 129152 |
| code edit | 19 | 8 (8) | 8 / 30 | 1.727 | 21 | 50288 |
| math | 192 | 62 (63) | 63 / 586 | 1.477 | 309 | 159892 |
| conversation | 44 | 5 (5) | 5 / 68 | 1.128 | 56 | 58248 |

Opportunity exists, especially in repeated HTML/CSS markup, but rows spent grows with
width (unused drafts dominate at row 32); these are simulated steps, not NPU calls.

## 2. Lossless correctness

- **Serial stability:** three repeats each of short (45 prompt / 19 output), repeating
  line (90 / 32) and long (3045 / 32) probes produced identical token IDs (`raw/stab-*`).
- **Replay probes:** short/repeat/long fixed probes and the live write trace are in raw
  data. Widths 4 and 8 failed exact token agreement on long context; live `writeTrace`
  replay rows 8 diverged at index 152, changed `index.html`, and never wrote `styles.css`
  (previous plan evidence retained).
- **Capture-only control:** `capture-short32` changed length/final token after index 19
  (serial EOS vs 26 tokens) and `capture-long32` changed index 28 `13241 → 43567`, even
  with no draft proposals; D/E/F are therefore ineligible.
- **Zero/partial/full/EOS/sibling-unit cases:** covered by 19 probe tests including
  reconstruction, future isolation, best-first reach counts and duplicate/rank buckets.
  Context-boundary behavior is exercised by the L2 fixture. Native tree/sibling logits are
  N/A (tree not implemented).
- **Cancellation/restart:** `cancelProbe` produced baseline 19 tokens, 3 tokens before
  cancellation, and 19 identical tokens after restart (`match=true`), after fixing the
  plain path's stale-logit case when a prompt exactly matches a trimmed cache suffix.

## 3. Device inference screening

| occupied prompt -> ctx | variant | output tokens | exact IDs | first diff / prefix | elapsed ms | TTFT ms | accepted/proposed | rows | peak NPU C |
| --- | --- | ---: | --- | --- | ---: | ---: | --- | ---: | ---: |
| 515 -> 2048 | serial | 117 | baseline | 117 | 9399 | 437.1 | - | 117 | 95.7 |
| 515 -> 2048 | replay w2 | 117 | yes | 117 | 9421 | 437.7 | 10 / 10 | 117 | 97.6 |
| 515 -> 2048 | replay w4 | 119 | **no** | prefix 14 (`152378 → 152383`) | 9197 | 437.0 | 15 / 18 | 122 | 104.2 |
| 515 -> 2048 | replay w8 | 82 | **no** | prefix 35 | 6584 | 439.0 | 11 / 28 | 99 | 96.5 |
| 2035 -> 4096 | serial | 96 | baseline | 96 | 10277 | 1655.2 | - | 96 | 101.5 |
| 2035 -> 4096 | replay w2 | 96 | yes | 96 | 10296 | 1669.5 | 11 / 11 | 96 | 102.2 |
| 2035 -> 4096 | replay w4 | 98 | **no** | prefix 27 (`298 → 349`) | 9896 | 1683.3 | 18 / 21 | 101 | 103.4 |
| 2035 -> 4096 | replay w8 | 96 | yes | 96 | 9516 | 1684.4 | 20 / 35 | 111 | 104.6 |
| 8045 -> 16384 | serial | 100 | baseline | 100 | 30546 | 15935.9 | - | 100 | 104.9 |

Width 2 was lossless at both 515 and 2035 prompt tokens but 1.00× (no decode gain). Width 8
was lossless at 2035 tokens but only 1.08× elapsed speedup (10277/9516), below the 1.25×
minimum, with 35 proposed/20 accepted drafts and 111 rows for 96 tokens. Width 4 failed
token identity at 515/2035/3045; width 8 failed at 515/3045; both failed on the live write
trace. The 8192 screen stopped after
the serial control hit 104.9 °C NPU peak; candidate widths were not run there because B was
already rejected and the thermal safety stop applied. Peak RSS/HWM stayed around
380-780 MB / 777-780 MB with ~12.2-12.3 GB free; battery energy is unavailable on QDC
(telemetry stays near idle).

The L2 exhaustion fixture still passed (`raw/fixture.logcat`: oversized write stopped with
no partial file/retry; fitting control wrote and previewed). Stages 4-8 (EvalTest suite,
CopperPan full run, sustained heat loop, standard benchmarks, expanded agent suite) were
not run: no candidate passed the correctness gate, so they cannot yield a promotion
comparison. Energy readings are marked unavailable on QDC
(battery telemetry sits near idle); memory, HTP thermal peaks and logcat are recorded per
run in `raw/*.json` and `raw/report.md`.
