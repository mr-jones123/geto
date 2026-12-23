# Research notes

Dated records of what was measured and how. They describe the system at the time they were
written; `README.md`, `docs/architecture.md` and `docs/reference.md` describe it as it is now.

| Note | What it records |
| --- | --- |
| `2026-12-23-first-smoke.md` | first device run: model loads and generates through the JNI |
| `2026-12-23-hexagon-sm8975.md` (+ `.../hexagon-sm8975/`) | ggml-hexagon on QDC SM8975 (v0.8.0): TTFT 4.6-5.3x faster on HTP0, decode -10% to +6%, thermal zones, the dynamic-backend setup |
| `2026-12-23-tool-eval.md` (+ `.../tool-eval/`) | first 12-task eval, first-call grader, hand-written tag envelope (deleted later) |
| `2026-12-23-tool-eval-native.md` (+ `.../tool-eval-native/`) | 12-task eval through llama.cpp's `common` chat layer (v0.8.0): LFM3 10/12, Nanbeige 6/12, Qwen3.5 5/12 on first call |
| `2026-12-23-tool-eval-loop.md` (+ `.../tool-eval-loop/`) | 12-task eval through the real Agent loop, graded on end state (v0.8.0): LFM3 11/12, Qwen3.5 11/12, Nanbeige 10/12 |
| `2026-12-23-dflash2-speculative.md` | llama.cpp v1.2.0 bump, DFlash2 execution path in the JNI, draft-size sweep, cooled A/B (CPU 11.46 -> 17.32 tok/s, HTP0 15.85 plain vs 13.53 with CPU-pinned draft), the v1.2.0 parse regression and its token-id fix, device eval after the fix (Nanbeige 11/12 base, spec reach 5/5) |
| `2026-12-23-npu-levers.md` | GenieX investigation, `Hybrid` device, draft follows the target device, pending measurements |

The raw JSONL/line logs under the dated folders are the device output those notes summarise.
