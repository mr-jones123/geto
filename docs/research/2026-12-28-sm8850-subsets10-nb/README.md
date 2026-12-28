# Nanbeige4.3-3B Q4 (2 Loops) — 10-Problem GSM8K & HumanEval+ Subsets on SM8850 HTP0

Device: QDC `sa1155361` (`f5139b8f`, SM8850 `canoe`, Android 16, 23.7 GB RAM, Hexagon v81).
Model: `Nanbeige4.3-3B-Q4_K_M.gguf` (`13e6af49…67d8`, `ctx=2048`, `maxTokens=256`, `greedy=1`, `thinking=off`, `HTP0`, 6 threads).
Variants: Serial (`lookahead=0`) vs Suffix-Gated `w16s3` (`lookahead=16`, `GETO_LOOKAHEAD_MIN_SUFFIX=3`).
Raw logs and JSON: `raw/`, `summary.json`.

## Head-to-Head: Nanbeige4.3-3B vs Ouro-1.4B (SM8850 HTP0, identical 10+10 subsets)

| Model | Benchmark (10 problems) | Serial Score / Time | `w16s3` Score / Time | Wall Speedup | Exact Token Parity |
| --- | --- | --- | --- | ---: | ---: |
| **Nanbeige4.3-3B Q4 (2L)** | **HumanEval+ (Coding)** | **10 / 10** (49.2 s) | **10 / 10** (**42.7 s**) | **1.15×** (up to 1.34×) | **9 / 10** |
| **Ouro-1.4B Q8 (4L)** | **HumanEval+ (Coding)** | **8 / 10** (78.9 s) | **8 / 10** (**65.7 s**) | **1.20×** (10/10 faster, up to 1.62×) | **10 / 10** |
| **Nanbeige4.3-3B Q4 (2L)** | **GSM8K (Math)** | **6 / 10** (160.2 s) | **6 / 10** (162.6 s) | 0.99× (0 regression) | 5 / 10 |
| **Ouro-1.4B Q8 (4L)** | **GSM8K (Math)** | **6 / 10** (175.9 s) | **6 / 10** (**157.7 s**) | **1.11×** (up to 1.64×) | 2 / 10 (0 accuracy diff) |
