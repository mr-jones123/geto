# SM8650 (Hexagon v75) Looped-Transformer Triage, Ouro-1.4B Bring-up & LFM3-1.7B Eval

Device: QDC `sa1155163` (`80003b9c`, SM8650 `pineapple`, Android 14 / SDK 34, 11.5 GB RAM, Hexagon v75: 6 threads, 4 HVX, 1 HMX, 8 MB VTCM, 3.35 GB HTP vmem).
Models verified by SHA-256 on device:
- `Nanbeige4.3-3B-Q4_K_M.gguf` (`13e6af49…67d8`, 2 physical loops × 22 layers = 44 logical layers)
- `LFM3-1.7B-Q4_K_M.gguf` (`3793e1e6…c93c4`, tri-hybrid shortconv + SWA + global attn)
- `Ouro-1.4B-Q8_0.gguf` (`07f38112…7d46`, ByteDance `Ouro-1.4B`, 4 loops × 24 layers = 96 logical layers, dual layer norms `post_attention_norm` + `post_ffw_norm`)

Raw instrumentation outputs, logcats, and JSON summaries live in `raw/`, `stage1.json`, `stage2_2k.json`, `stage13_2k.json`, `lfm3_triage.json`, and `ouro.json`.

---

## 1. Root Cause of the Looped-Transformer Bottleneck & Parity Cliff

### A. Exact `ggml-hexagon` kernel-switch cliff (Stage 2 `rowScalingProbe`, `pt=511`, `ctx=2048`)

Sweeping actual batch size `M = 1, 2, 4, 5, 8, 16, 32` from one prefilled prompt with KV rollback (`rb = 0.01–0.03 ms`) isolates both the **HMX latency cliff** and the **logit-margin shift** to 4 decimal places:

| Model | `M=1` (HVX FA+MM) | `M=2` (HMX FA, HVX MM) | `M=4` (HMX FA, HVX MM) | `M=5` (HMX FA+MM) | `M=8` | `M=16` | `M=32` |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| **Nanbeige4.3-3B Q4 (2 loops)** | 104.05 ms (`11.2168`) | 141.63 ms (`11.2231`) | 235.35 ms (`11.2231`) | 243.96 ms (`11.1459`) | 265.43 ms (`11.1459`) | 272.79 ms (`11.1459`) | **275.70 ms** (`11.1459`, **8.62 ms/row**) |
| **Nanbeige4.3-3B Q4 (`pt=1411`)** | 112.30 ms (`11.2536`) | 154.71 ms (`11.2471`) | 254.25 ms (`11.2471`) | 264.08 ms (`11.2092`) | 287.36 ms (`11.2092`) | 309.66 ms (`11.2092`) | **308.63 ms** (`11.2438`, **9.64 ms/row**) |
| **Ouro-1.4B Q8 (4 loops)** | 144.52 ms (`8.0838`) | 160.45 ms (`8.0976`) | 206.39 ms (`8.0976`) | 282.74 ms (`8.3169`) | 278.96 ms (`8.3169`) | 287.50 ms (`8.3169`) | **308.20 ms** (`8.3169`, **9.63 ms/row**) |

Key takeaways:
1. **Two exact kernel boundaries** in `ggml-hexagon/htp-kparams.cpp`:
   - `M = 1 → M >= 2`: FlashAttention switches from HVX to HMX (`if (M > 1) return true;`).
   - `M <= 4 → M >= 5`: Matmul switches from HVX to W8A8 INT HMX (`HTP_MM_HMX_MIN_NROWS = 4`).
   - Within the HMX regime (`M = 5, 8, 16, 32`), **row-0 logit margins are identical to 4 decimal places** (`11.1459` for Nanbeige, `8.3169` for Ouro) and **batch latency is nearly flat** (`244 → 276 ms` on Nanbeige, `283 → 308 ms` on Ouro — **12.1× to 15.0× lower ms/row**).
2. **Parity divergence happens across kernel boundaries (even on CPU):**
   - On CPU (`pt=3045`, `maxTokens=32`), our new anchored carry-over `w2` matched serial **32/32** (`0.80 vs 0.68 tok/s = 1.18×`), while `w4`/`w8` flipped at the same near-tie `idx=28` (`43567 vs 747`).
   - On HTP0 (`pt=545`, `ctx=2048`), `w2` matched serial **96/96**, while `w4`/`w8` flipped at `idx=71` (`8103 vs 152402`).
   - Capture-only divergence (`llama_set_embeddings_layer_inp(ctx, 22, true)`) is caused by `ggml_set_output(t_layer_inp[22])` blocking op fusion at the pass-1→pass-2 `loop_norm` seam in `htp-fusion.cpp:1814,1881`.
3. **Break-even rule for `ggml-hexagon` lookahead:**
   - Because `M = 1` runs fast HVX (`104 ms` Nanbeige, `144.5 ms` Ouro) while `M = 8..32` pays HMX fixed overhead (`~265–308 ms`) with near-zero marginal row cost, lookahead breaks even at **≥2.65 committed tokens/step on Nanbeige** and **≥2.0 tokens/step on Ouro**.
   - On low-repetition prose (`htp2k_500`, 13% draft acceptance = 1.2 tok/step), `w8` is slower than serial (`8.31 vs 9.29 tok/s`) and should adaptively drop to `M = 1` when expected accepted length < break-even.

---

## 2. Anchored Carry-Over Verifier Results (Stage 3)

Fixing the double-decode bug in `app/src/main/cpp/geto_jni.cpp` (anchoring `[pending, draft_1..k]` and carrying `predicted[accepted-1]` as the next step's `pending` token instead of calling a separate `decodeTokenAt(extra)`):

| Model & workload (`ctx=2048`, HTP0 greedy) | Serial | `w8` | `w16` | Exact IDs |
| --- | ---: | ---: | ---: | --- |
| **Nanbeige4.3-3B Q4** (repeating HTML cards, 96 tok) | 9,635 ms (10.08 tok/s) | 5,653 ms (17.78 tok/s, **1.70×**) | **4,569 ms (22.30 tok/s, 2.11× wall / 2.21× decode)** | diff at idx 12/15 (kernel boundary) |
| **Ouro-1.4B Q8 (4 loops)** (repeating LaTeX, 96 tok) | 11,323 ms (8.55 tok/s) | **3,391 ms (32.61 tok/s, 3.34× wall)** | **1,984 ms (63.71 tok/s, 5.71× wall / 7.45× decode)** | **100% MATCH (96/96)** |

On Ouro-1.4B `w16`, `batchCalls` dropped **96 → 7** (`89/90` drafts accepted) and NPU temperature dropped from `52.1°C` to `47.5°C`.

---

## 3. Ouro-1.4B Bring-up on Hexagon NPU

Added optional `attn_post_norm` / `ffn_post_norm` (`TENSOR_NOT_REQUIRED`) to `nanbeige.cpp` and registered `OuroForCausalLM` in `conversion/nanbeige.py`, rebuilt `libllama.so`, and exported `Ouro-1.4B-Q8_0.gguf` (1.52 GB, 267 tensors, `num_loops = 4`).
- Calculus prompt (`integral of x^2 from 0 to 3`, 64 tokens):
  - CPU: `0.22 tok/s`, `3,217 ms` TTFT (`293 s` total).
  - **HTP0 (`v75`): `8.55 tok/s`, `198 ms` TTFT (`7.58 s` total — 39.3× decode, 16.2× TTFT)**, producing coherent step-by-step math (`∫(x^2) dx = x^3/3 + C`, matching CPU for the first 53/64 tokens).

---

## 4. LFM3-1.7B on SM8650 HTP0 (`v75`)

- Greedy parity vs CPU (`maxTokens=64`): `lfm3_htp_def` and `lfm3_htp_fa1` matched CPU **16/16 tokens** at **38.1 tok/s, 59.5 ms TTFT** (vs CPU `0.69 tok/s, 1,744 ms` TTFT).
- Full 12-task `EvalTest` on SM8650 HTP0 (`maxTokens=1024`, `thinking=1`): **11 / 12 PASS in 161.9 s** (`list_01`, `list_02`, `read_01`, `read_02`, `write_01`, `write_02`, `write_03`, `search_01`, `delete_01`, `preview_01`, `none_01` all passed in 2.8–13.9 s each; only `shell_01` missed on the non-interactive `npm create vite` invocation, matching CPU).
- Contrast with earlier SM8750 (`htp-v79`) 8/12 flakiness: LFM3-1.7B is clean and reliable on `htp-v75`.
