# SM8850 (Hexagon v81) Identical-Prompt Ouro vs Nanbeige, PyTorch Reference & GSM8K/HumanEval+

Device: QDC `sa1155361` (`f5139b8f`, SM8850 `canoe`, Android 16 / SDK 36, 23.7 GB RAM, Hexagon v81).
Models verified by SHA-256:
- `Nanbeige4.3-3B-Q4_K_M.gguf` (`13e6af49…67d8`, 2 loops × 22 layers)
- `Ouro-1.4B-Q8_0.gguf` (`07f38112…7d46`, 4 loops × 24 layers, dual layer norms)

Raw logs and JSON: `raw/`, `results.json`.

---

## 1. Ouro-1.4B Independent PyTorch Reference Parity

Compared official FP32 PyTorch `ByteDance/Ouro-1.4B` (`transformers==4.55.0`, `use_cache=False`, greedy) against `Ouro-1.4B-Q8_0.gguf` running on Qualcomm Hexagon NPU (`ouro_math` prompt, `pt=43`):
- **Result: 24 / 24 exact greedy token match (`first_diff=None`)** (`'The integral of x^2 from 0 to 3 is:\n\n∫(x^2) dx'`).
- Confirms the `nanbeige.cpp` + optional `attn_post_norm`/`ffn_post_norm` + `OuroModel` conversion is numerically faithful to the official checkpoint.

---

## 2. Identical-Prompt Comparison: Nanbeige4.3-3B vs Ouro-1.4B (SM8850 HTP0, greedy)

| Model | Prompt | Serial ms (tok/s) | `w16` ms (tok/s) | Wall Speedup | Exact IDs | Accepted / Drafts |
| --- | --- | ---: | ---: | ---: | :---: | ---: |
| Nanbeige Q4 (2L) | HTML cards (96 tok) | 7,019 ms (13.78) | 2,889 ms (35.05) | **2.43×** | no (idx 12) | 69 / 144 |
| Nanbeige Q4 (2L) | LaTeX eq (96 tok) | 7,008 ms (13.77) | 3,006 ms (33.66) | **2.33×** | no (idx 10) | 71 / 176 |
| Nanbeige Q4 (2L) | GSM8K (128 tok) | 9,335 ms (13.76) | 12,035 ms (10.72) | 0.78× | no (idx 43) | 30 / 713 |
| Nanbeige Q4 (2L) | HumanEval+ (128 tok) | 9,362 ms (13.74) | 9,870 ms (13.12) | 0.95× | no (idx 68) | 41 / 472 |
| Nanbeige Q4 (2L) | Prose (fill=50) | 6,579 ms (13.19) | 9,982 ms (11.99) | 0.66× | no (idx 33) | 17 / 293 |
| **Ouro Q8 (4L)** | **HTML cards (96 tok)** | 8,443 ms (11.46) | **1,525 ms (79.40)** | **5.54×** | **96/96 YES** | **88 / 104** |
| **Ouro Q8 (4L)** | **LaTeX eq (96 tok)** | 8,371 ms (11.56) | **1,358 ms (94.38)** | **6.16×** | **96/96 YES** | **89 / 90** |
| **Ouro Q8 (4L)** | GSM8K (128 tok) | 11,236 ms (11.46) | 12,187 ms (10.62) | 0.92× | **128/128 YES** | 43 / 664 |
| **Ouro Q8 (4L)** | HumanEval+ (128 tok) | 11,237 ms (11.47) | 12,753 ms (10.18) | 0.88× | no (idx 61) | 43 / 551 |
| **Ouro Q8 (4L)** | Prose (15 tok) | 1,885 ms (9.82) | 2,336 ms (8.30) | 0.81× | **15/15 YES** | 3 / 55 |

---

## 3. Adaptive Gate Diagnostic Finding

- `GETO_LOOKAHEAD_MIN_EXP=2.2/2.5` gated **100% of draft steps** (`drafts=0`, `1.00×`, 100% exact across all 5 matched GSM8K pairs: `11,193–11,257 ms` vs `11,240–11,255 ms`).
- **Root cause:** Cold-start Laplace prior `r = (0+1)/(0+2) = 0.5` bounds the geometric sum `1 + 0.5 + 0.25 + ... < 2.0`, so any threshold `> 2.0` deadlocks before the first hit can update the bucket counts.
- **Fix for next iteration:** Gate on **matched suffix length** (e.g., require `matchLen >= 3` and chain length `>= 4` for cold buckets, or initialize long-suffix priors higher) instead of a flat `0.5` prior.
