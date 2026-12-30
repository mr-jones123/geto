# Geto

**An on-device AI coding agent for Android phones and tablets: runs standard GGUF models in-process via `llama.cpp` (portable across any `arm64-v8a` chip, with automatic Qualcomm Hexagon NPU acceleration), paired with two-gear NPU lookahead (`w16s3`), zero-generation Spotlight attention compaction, pure-JVM Git, surgical file edits, and live WebView preview.**

> **Download Android APK (`v0.1.1`):** **[geto-v0.1.1-arm64-v8a.apk](https://github.com/mr-jones123/geto/releases/download/v0.1.1/geto-v0.1.1-arm64-v8a.apk)** ([All Releases](https://github.com/mr-jones123/geto/releases/tag/v0.1.1)) — Android 10+ (`arm64-v8a`), works on any phone or tablet (automatic Qualcomm Hexagon NPU acceleration on Snapdragon, clean CPU fallback on any other chip).
>
> **Project Page (Live Demos & Paper):** **https://mr-jones123.github.io/geto-project-page/**
>
> **Technical Paper:** [paper/main.pdf](paper/main.pdf) ([LaTeX source](paper/main.tex)) — *Geto: Practical On-Device Coding Agents via Two-Gear NPU Lookahead and Zero-Generation Attention Compaction*

## Screenshots

<table>
  <tr>
    <td align="center" width="24%">
      <img src="docs/FEATURES/screenshots/phone_home.png" alt="Geto Phone Home" width="200" /><br />
      <sub><b>Phone Home</b></sub>
    </td>
    <td align="center" width="38%">
      <img src="docs/FEATURES/screenshots/tablet_home.png" alt="Geto Tablet 2-Pane Home" width="360" /><br />
      <sub><b>Tablet Landscape (2-Pane + Threads Sidebar)</b></sub>
    </td>
    <td align="center" width="38%">
      <img src="docs/FEATURES/screenshots/tablet_hf_hub.png" alt="Models and Hugging Face Hub" width="360" /><br />
      <sub><b>Models &amp; Hugging Face GGUF Search</b></sub>
    </td>
  </tr>
  <tr>
    <td colspan="3" align="center">
      <img src="docs/FEATURES/screenshots/tablet_settings.png" alt="Session Settings" width="460" /><br />
      <sub><b>Session Settings (Model, Workspace, Auto/NPU/CPU Routing, Lookahead Toggle)</b></sub>
    </td>
  </tr>
</table>

## Highlights

- **Portable across any `arm64-v8a` chip:** Bundles `libggml-cpu.so` alongside optional `libggml-hexagon.so` and `libggml-opencl.so` (`GGML_BACKEND_DL=ON`), cleanly falling back to CPU on non-Qualcomm devices.
- **Two-Gear NPU Lookahead (`w16s3`):** Anchored carry-over + suffix-length gated lookahead for looped transformers (`Nanbeige4.3-3B`, `Ouro-1.4B`) on `ggml-hexagon` with zero precompiled QNN graphs.
- **Zero-Generation Compaction (`NativeSpotlight`):** Compacts long histories verbatim in $O(H \cdot C \cdot N)$ using 12 truncated layers of `Qwen3.5-0.8B-Q4_K_M` on CPU — zero output tokens decoded. Adapted from **[openspotlight-mini](https://github.com/alfredosdpiii/openspotlight-mini/tree/main)**.
- **Full Coding Agent Harness:** Surgical `edit_file`, pure-JVM `git` (Eclipse JGit, no Termux required), zero-build ES-Module `scaffold_web`, bundled BusyBox `LocalShell`, loopback `PreviewServer`, and full trained `n_ctx` with automatic OOM fallback.
- **Phone & Tablet UI:** Adaptive tablet layout (permanent Threads sidebar + 2-pane landscape Home), native Compose Markdown + offline LaTeX/SVG/Mermaid rendering, collapsible thinking accordion, persistent conversation threads with delete, and Hugging Face GGUF keyword search + presets (`Ouro 1.4B`, `Ouro 2.6B`, `Nanbeige 4.3 3B`, `LFM3`, `Qwen 3.5`).

## Key Measured Results (Physical Snapdragon SM8975 `HTP0`)

| Benchmark | Quality / Accuracy | Speedup / Latency | Thermal & Memory |
| --- | --- | --- | --- |
| **HumanEval ($N{=}30$, graded)** | **28/30 (93.3%)** Serial vs **27/30 (90.0%)** `w16s3` | **1.27× median** (IQR `1.18–1.40×`, `93.3%` faster) | `53.6 °C` NPU (`-0.9 °C` cooler), `3.43 GB` RAM |
| **GSM8K ($N{=}30$, graded)** | **22/30 (73.3%)** Serial = **22/30 (73.3%)** `w16s3` | `0.97×` median (neutral on prose) | `58.9 °C` NPU (`-0.6 °C` cooler), `0 MB` overhead |
| **Compaction ($N{=}20$, on-device `Q4_K_M`)** | **0.9194 ROC-AUC** (`1.000` on 6 multi-turn memory) vs BM25 `0.668` | **3,415 ms** (**4.6× faster** than Gen Summary `15,642 ms`), **7.5× faster** next-turn TTFT | `994 MB` Spotlight / `1,990 MB` combined `VmHWM` |
| **Repeating HTML / LaTeX (`Ouro-1.4B`, SM8850)** | **96/96 exact** (24/24 PyTorch-verified) | **5.54× – 6.16×** (`79.4 – 94.4 tok/s`) | `380 MB` app HWM |
| **12-Task Agent Eval (`Nanbeige4.3-3B` / `LFM3-1.7B`)** | **11 / 12 PASS** | `38.1 tok/s` (`LFM3` SM8650 `HTP0`) | — |

Raw JSON artifacts live in [docs/METHODOLOGY/results/](docs/METHODOLOGY/results/).

## Build and Run

```sh
export JAVA_HOME=/Library/Java/JavaVirtualMachines/temurin-21.jdk/Contents/Home
export ANDROID_HOME="$HOME/Library/Android/sdk"
./gradlew :app:testDebugUnitTest        # 171 JVM unit tests
./gradlew :app:assembleDebug            # app/build/outputs/apk/debug/app-debug.apk
./gradlew :app:assembleDebugAndroidTest
```

Native libraries (`libgeto.so`, `libllama.so`, `libggml-*.so`, `libbusybox.so`) are prebuilt in `app/src/main/jniLibs/arm64-v8a`. To rebuild `llama.cpp` + backends from scratch with Docker Desktop open:

```sh
./tools/build-android-npu.sh /Users/xy/geto-npu-v12
```

## Documentation

| Section | What it covers |
| --- | --- |
| [docs/ARCHITECTURE/](docs/ARCHITECTURE/README.md) | System architecture, looped transformers on mobile NPUs, `NativeSpotlight` JNI, tool-call schema, `d1` navigator |
| [docs/METHODOLOGY/](docs/METHODOLOGY/README.md) | Evaluation protocols, on-device compaction & lookahead benchmarks, raw SM8975 JSON results |
| [docs/FEATURES/](docs/FEATURES/README.md) | App features, agent tools, tablet UI, and full reference guide |
| [paper/main.pdf](paper/main.pdf) | Compiled 9-page two-column arXiv-format technical paper ([main.tex](paper/main.tex), [refs.bib](paper/refs.bib)) |

## Credits & Acknowledgments

- **Spotlight Zero-Generation Compaction:** Adapted from **[openspotlight-mini](https://github.com/alfredosdpiii/openspotlight-mini/tree/main)** (`alfredosdpiii`), including the truncated prefill attention-highlighting algorithm, neutral-query subtraction, sink-aware softmax, halo folding, and the 14 coding-agent evaluation cases.
- **Looped-Transformer Lookahead:** Inspired by **LoopTransX** (Park et al., arXiv:2612.08874).
- **Inference Runtime:** Built on **[llama.cpp](https://github.com/ggml-org/llama.cpp)** and `ggml-hexagon`.
