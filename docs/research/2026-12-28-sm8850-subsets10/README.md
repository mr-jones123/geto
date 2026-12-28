# Ouro-1.4B (4 Loops, Q8_0) — 10-Problem GSM8K & HumanEval+ Subsets on SM8850 HTP0

Device: QDC `sa1155361` (`f5139b8f`, SM8850 `canoe`, Android 16, 23.7 GB RAM, Hexagon v81).
Model: `Ouro-1.4B-Q8_0.gguf` (`07f38112…7d46`, `ctx=2048`, `maxTokens=256`, `greedy=1`, `HTP0`, 6 threads).
Variants: Serial (`lookahead=0`) vs Suffix-Gated `w16s3` (`lookahead=16`, `GETO_LOOKAHEAD_MIN_SUFFIX=3`).
Raw logs and JSON: `raw/`, `summary.json`.

## Aggregate

| Benchmark (10 problems) | Serial Score / Time | `w16s3` Score / Time | Wall Speedup | Exact Token Parity |
| --- | --- | --- | ---: | ---: |
| **HumanEval+ (Python)** | **8 / 10** in 78.9 s | **8 / 10** in **65.7 s** | **1.20×** | **10 / 10 (100%)** |
| **GSM8K (Math)** | **6 / 10** in 175.9 s | **6 / 10** in **157.7 s** | **1.11×** | 2 / 10 (0 accuracy diff) |

## Per-problem HumanEval+ (`10/10` faster, `10/10` exact token match)

| Problem | Serial ms | `w16s3` ms | Speedup | Pass | Exact IDs |
| --- | ---: | ---: | ---: | :---: | :---: |
| `he01` (`has_close_elements`) | 6,017 | 5,142 | 1.17× | PASS | YES |
| `he02` (`below_zero`) | 5,013 | 4,377 | 1.15× | fail | YES |
| `he03` (`mean_absolute_deviation`) | 10,847 | 10,014 | 1.08× | PASS | YES |
| `he04` (`intersperse`) | 22,603 | 20,600 | 1.10× | fail | YES |
| `he05` (`sum_product`) | 5,814 | 4,514 | 1.29× | PASS | YES |
| `he06` (`rolling_max`) | 10,992 | 8,194 | 1.34× | PASS | YES |
| `he07` (`string_xor`) | 4,019 | 2,991 | 1.34× | PASS | YES |
| `he08` (`greatest_common_divisor`) | 6,912 | 5,026 | 1.38× | PASS | YES |
| `he09` (`all_prefixes`) | 4,257 | 3,305 | 1.29× | PASS | YES |
| `he10` (`count_distinct_characters`) | 2,427 | 1,495 | **1.62×** | PASS | YES |

## Per-problem GSM8K

| Problem | Serial ms | `w16s3` ms | Speedup | Serial / `w16s3` Pass | Exact IDs |
| --- | ---: | ---: | ---: | :---: | :---: |
| `gsm01` | 14,798 | 14,462 | 1.02× | PASS / PASS | YES |
| `gsm02` | 16,062 | 13,360 | 1.20× | PASS / PASS | no |
| `gsm03` | 13,914 | 14,432 | 0.96× | PASS / PASS | no |
| `gsm04` | 9,417 | 9,707 | 0.97× | PASS / PASS | YES |
| `gsm05` | 18,431 | 11,253 | **1.64×** | PASS / PASS | no |
| `gsm06` | 22,727 | 20,965 | 1.08× | fail / fail | no |
| `gsm07` | 16,257 | 14,597 | 1.11× | PASS / PASS | no |
| `gsm08` | 23,040 | 18,648 | 1.24× | fail / fail | no |
| `gsm09` | 18,314 | 20,513 | 0.89× | fail / fail | no |
| `gsm10` | 22,896 | 19,782 | 1.16× | fail / fail | no |
