# Features

Geto is a portable `arm64-v8a` Android coding agent powered by `llama.cpp` (runs on any 64-bit ARM Android phone or tablet — Snapdragon, Tensor, Exynos, MediaTek — with automatic Hexagon NPU / OpenCL offload when present).

## Highlights
- **Portable On-Device Inference:** Full trained context window (`llama_model_n_ctx_train`) with automatic OOM/IOVA fallback ladder (`0 → 32K → 16K → 8K → 4K → 2K`), `maxTokens = 8192`, and thermal/memory Auto routing.
- **Two-Gear NPU Lookahead (`w16s3`):** Anchored carry-over + suffix-length gated lookahead for looped transformers (`Nanbeige4.3-3B`, `Ouro-1.4B`) on `ggml-hexagon`.
- **Zero-Generation Compaction (`NativeSpotlight`):** Automatic verbatim history compaction using `Qwen3.5-0.8B-Q4_K_M` (adapted from [openspotlight-mini](https://github.com/alfredosdpiii/openspotlight-mini/tree/main)).
- **Coding Agent Toolset:** `list_files`, `read_file`, `write_file`, surgical `edit_file`, `delete_file`, `search_files`, pure-JVM `git` (Eclipse JGit: `init`, `status`, `diff`, `add`, `commit`, `log`, `branch`, `checkout`, `clone`, `pull`, `push`), zero-build ES-Module `scaffold_web`, bundled BusyBox `LocalShell`, and loopback WebView `preview`.
- **Phone & Tablet UI:** Material 3 adaptive layout (`PermanentNavigationDrawer` + 2-pane landscape Home + bounded dialogs on tablets), native Compose Markdown renderer with code copy buttons, offline LaTeX & Mermaid/SVG rendering, collapsible thinking accordion, persistent conversation threads with delete, and Hugging Face GGUF keyword search with Ouro / Nanbeige / LFM3 / Qwen presets.

See [reference.md](reference.md) for every CLI flag, environment variable, and configuration detail.
