# SM8750 (Hexagon v79) Apples-to-Apples Results — Nanbeige4.3-3B & Ouro-1.4B

Device: QDC `sa1155290` (`f2639aa0`, SM8750 `sun`, Android 16 / SDK 36, 15.5 GB RAM, Hexagon v79) — same hardware class as the v2 baseline (`60eeb749`).
Models verified by SHA-256:
- `Nanbeige4.3-3B-Q4_K_M.gguf` (`13e6af49…67d8`, 2 loops × 22 layers)
- `Ouro-1.4B-Q8_0.gguf` (`07f38112…7d46`, 4 loops × 24 layers, dual layer norms)

Raw logs and JSONs: `raw/`, `nb_scale.json`, `nb_probes.json`, `ouro.json`.

---

## 1. Nanbeige4.3-3B Q4 — Direct Apples-to-Apples vs v2 (SM8750 HTP0)

| Probe (`HTP0`, greedy) | v2 (before fix) | Today (anchored carry-over) | Parity vs serial |
| --- | --- | --- | --- |
| `515 → 2048` (`w2`) | 9,399 → 9,421 ms (**1.00×**) | 7,297 → 7,037 ms (**13.14 → 13.82 tok/s, +5.2%**) | **91/91 EXACT** |
| `2035 → 4096` (`w2`) | 10,277 → 10,296 ms (**1.00×**) | 10,463 → 10,035 ms (**11.24 → 11.94 tok/s, +6.2%**) | **100/100 EXACT** |
| `3045 → 8192` (`w2`) | 6,042 → 6,039 ms (**1.00×**) | 6,000 → 5,638 ms (**10.03 → 11.77 tok/s, +17.4% decode**) | **32/32 EXACT** |
| Repeating HTML (`w8`) | — | 7,001 → 3,774 ms (**13.83 → 26.63 tok/s, 1.93× decode / 1.86× wall**) | diff idx 15 |
| Repeating HTML (`w16`) | 1.37× (`w4` repeat) | 7,001 → 3,091 ms (**13.83 → 32.95 tok/s, 2.38× decode / 2.26× wall**) | diff idx 15 |

### Nanbeige SM8750 HMX row scaling (`ms/batch` and row-0 `margin`)

| Context | `M=1` | `M=2` | `M=4` | `M=5` | `M=8` | `M=16` | `M=32` |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| `pt=511` | 74.46 ms (`11.1795`) | 95.09 ms (`11.1890`) | 143.63 ms (`11.1890`) | 157.48 ms (`11.0580`) | 166.86 ms (`11.0580`) | 176.75 ms (`11.0580`) | **178.90 ms** (`5.59 ms/row`, **13.3×**) |
| `pt=2011` | 87.38 ms (`11.1410`) | 107.84 ms (`11.1383`) | 160.86 ms (`11.1383`) | 176.88 ms (`10.9948`) | 201.55 ms (`10.9948`) | 225.38 ms (`10.9948`) | **212.81 ms** (`6.65 ms/row`, **13.1×**) |

---

## 2. Ouro-1.4B Q8 (4 Loops) on SM8750 HTP0 (`v79`)

### Ouro SM8750 HMX row scaling

| Context | `M=1` | `M=2` | `M=4` | `M=5` | `M=8` | `M=16` | `M=32` |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| `pt=511` | 103.93 ms (`8.0169`) | 111.83 ms (`8.0578`) | 130.18 ms (`8.0578`) | 186.84 ms (`8.0283`) | 189.07 ms (`8.0283`) | 197.56 ms (`8.0283`) | **213.46 ms** (`6.67 ms/row`, **15.6×**) |
| `pt=2011` | 153.13 ms (`8.5743`) | **158.45 ms** (`8.5743`, **+3.5%**) | **176.94 ms** (`8.5743`, **+15.5%**) | 234.22 ms (`8.7345`) | 240.84 ms (`8.7345`) | 263.00 ms (`8.7345`) | **283.59 ms** (`8.86 ms/row`, **17.3×**) |

Notice at `pt=2011`, `M=1, 2, 4` have the **exact same row-0 margin (`8.5743`)** (no gear switch at all!) while 4 rows cost only **+15.5%** more than 1 row.

### Ouro SM8750 generation & lookahead

| Probe (`HTP0`, greedy) | Serial | `w8` | `w16` | Exact IDs |
| --- | ---: | ---: | ---: | --- |
| Calculus (`integral x^2`, 64 tok) | 5,544 ms (**11.69 tok/s**, 138 ms TTFT) | — | — | coherent LaTeX math |
| Repeating LaTeX (96 tok) | 8,228 ms (**11.76 tok/s**) | 2,347 ms (**46.83 tok/s, 3.51× wall / 3.98× decode**) | **1,354 ms (92.77 tok/s, 6.08× wall / 7.89× decode)** | **96/96 EXACT** |

NPU temperature on Ouro `w16` dropped from `43.4°C` (serial) to `39.1°C` (`w16`, 7 NPU calls instead of 96).
