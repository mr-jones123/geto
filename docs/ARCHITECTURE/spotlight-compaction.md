# Zero-Generation Spotlight Compaction (`NativeSpotlight`)

Geto compacts long conversation histories and oversized tool outputs **without generating summary tokens**, adapted from **[openspotlight-mini](https://github.com/alfredosdpiii/openspotlight-mini/tree/main)** by `alfredosdpiii`.

## How It Works in `libgeto.so`
- **Source files:** `app/src/main/cpp/spotlight_jni.cpp`, `NativeSpotlight.kt`, `SpotlightCompactor.kt`.
- **Model:** Dedicated tiny CPU model (`Qwen3.5-0.8B-Q4_K_M.gguf`, 508 MB, `n_gpu_layers = 0`) so it works on any `arm64-v8a` chip and never competes with the main chat model for Hexagon DSP IOVA.
- **Single chunked prefix prefill:** Older conversation turns are serialized into verbatim lines and prefilled once on `seq_id = 0` in 512-token chunks. `ggml_backend_sched_eval_callback` captures exact post-RoPE keys (`Kcur-3`, `Kcur-7`, `Kcur-11`, half-depth `low` profile).
- **Multi-cue suffix reuse:** Prefix KV/recurrent state is copied to `seq_id = 1` (`llama_memory_seq_cp`) for a neutral baseline (`"general overview of the document"`) and 3 agent cues (active prompt, requirements/decisions, file paths/errors).
- **Sink-aware softmax + neutral subtraction + halo folding:** Computes $O(H \cdot C \cdot N)$ query-to-prefix attention in `float64`, subtracts neutral attention per `(layer, head, token)`, pools per line via `top_k_mean` ($k=3$), and folds dropped spans into `... [folded lines A-B] ...` while keeping signal lines verbatim.

## Credits
The truncated prefill attention-highlighting algorithm, neutral-query subtraction, sink-aware softmax masking, and budget-constrained halo folding are adapted from **[openspotlight-mini](https://github.com/alfredosdpiii/openspotlight-mini/tree/main)**.
