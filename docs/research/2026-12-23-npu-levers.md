# ggml-hexagon NPU levers for Nanbeige, 2026-12-23

Two levers to try on the NPU side, landed in `geto_jni.cpp` and the device picker.

## What changed

- **Hybrid device**: `device = "Hybrid"` pins no ggml device and sets
  `n_gpu_layers = 99`, so llama.cpp's scheduler assigns tensors per backend (ggml-hexagon
  HTP plus CPU). This is the mode GenieX's docs call the fast path on Snapdragon. The
  device chip now cycles CPU -> Hybrid -> the registered ggml devices
  (`llm/Devices.kt`, `deviceOptions`).
- **Draft follows the target**: in `nativeLoad`, when the target offloads
  (`gpuLayers > 0`, device not CPU), the DFlash2 draft is loaded with the same placement
  (same pinned device, or hybrid with `devices` left empty) instead of the old CPU-only
  pin (`cparams.n_gpu_layers = 0`, `devices = {cpu, nullptr}`). `common_speculative_init_result`
  builds the draft's model params from the top-level `common_params` via
  `common_model_params_to_llama`, so `cparams.n_gpu_layers` and `cparams.devices` are what
  place the draft. A LOGI line reports the draft placement.
- The Chat UI no longer forces CPU when a draft is attached; the chip reads
  `<device> + DFlash2`.
- What was not changed: ggml-hexagon env defaults already match GenieX's recommended ones
  in v1.2.0 (`GGML_HEXAGON_POWER_MODE` defaults to burst, `MM_SELECT=3`, `NHMX=1`,
  `RT_REPACK=1`, `OPLOWER=1`, `FA_SELECT=3`; `MM_FWHT` auto only affects Q6_K/Q8_0).

## Why

Measured before this change (128 tokens, Nanbeige4.3-3B Q4_K_M, QDC SM8975):

| Cell | Decode tok/s |
| --- | ---: |
| CPU plain | 11.46 |
| CPU + DFlash2 (draft CPU) | 17.32 |
| HTP0 plain | 15.85 |
| HTP0 + DFlash2 (draft CPU) | 13.53 |

The HTP0 spec cell was slow because the draft ran on the CPU and target features crossed
devices (draft 2.4 s, feature inject 0.7 to 1.2 s over 55 steps). GenieX's llama.cpp
plugin loads the draft on the same device as the target; that is the untested cell here.

## Pending measurement (needs a QDC reservation)

`am instrument ... PerfTest -e devices CPU,Hybrid,HTP0 -e draft <dflash2 path>` plus a
plain `-e devices Hybrid,HTP0` baseline, 2 repeats each with 40 s cooldown, logcat
`GetoPerf` RESULT + `spec tokens` lines.

## GenieX notes from the investigation

- GenieX is Qualcomm's runtime, two backends: `llama_cpp` (GGUF, CPU/Adreno/HTP via
  ggml-hexagon) and `qairt` (QAIRT, NPU only, pre-compiled w4a16 AI Hub bundles).
- SM8975 is Snapdragon 8 Elite Gen 6 Pro, HTP v85; QAIRT SDK 2.53 lists it as supported,
  but GenieX 0.13 ships QAIRT 2.51 with only V79/V81 skels, the QAIRT plugin has no
  Nanbeige model spec, and speculative decoding is ignored on qairt.
- Its Android SDK exposes `spec_type` (`draft-dflash2`), `spec_draft_model`,
  `spec_n_max` (default 3), power mode and chat-template grammar; tool-call parsing is
  only in the Go CLI server, not the Android SDK.
