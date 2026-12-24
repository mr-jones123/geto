# Geto

**An AI agent harness for Android: a local GGUF model runs in-process and works in one project folder on the phone with seven tools (files, a Termux shell with per-command approval, a preview WebView). Building a website is one of the tasks it can do.**

One module, Kotlin + Compose, package `io.github.mrjones123.geto`. The model runs in-process through llama.cpp; the agent loop gives it seven tools (file listing, reading, writing, deleting, searching, Termux commands, a loopback preview WebView). Tool calling goes through each model's own chat template and native tool parser, so LFM3, Qwen3.5 and Nanbeige4.3 all work without per-model prompt hacks.

## What it costs

| Requirement | Value |
| --- | --- |
| Phone | arm64-v8a, Android 10+ (API 29); NPU path needs a Qualcomm Hexagon chip (`SM8750`, `SM8850`, `SM8975` tested) |
| Disk | a GGUF model, 2.8 GB for Nanbeige4.3-3B Q4_K_M; DFlash2 draft adds 490 MB |
| RAM | model + KV cache + draft (~3.3 GB for the Nanbeige pair) |
| Termux | needed for `run_command`: `allow-external-apps=true`, `RUN_COMMAND` permission |
| Network | only for the Hugging Face download chip; public repositories, no token |

## Build and run

```sh
export JAVA_HOME=/Library/Java/JavaVirtualMachines/temurin-21.jdk/Contents/Home
./gradlew :app:testDebugUnitTest    # 112 JVM tests, no device
./gradlew :app:assembleDebug        # app/build/outputs/apk/debug/app-debug.apk
./gradlew :app:assembleDebugAndroidTest
```

Native libraries are prebuilt and committed in `app/src/main/jniLibs/arm64-v8a` (llama.cpp v1.2.0 with `GGML_BACKEND_DL=ON`; CPU, OpenCL and Hexagon backends). Rebuild them with Docker Desktop open:

```sh
./tools/build-android-npu.sh /Users/xy/geto-npu-v12
```

That script rebuilds llama.cpp from the submodule and recompiles `geto_jni.cpp`; for a JNI-only change, compile just `libgeto.so` against the existing `pkg` in the work dir (see `docs/reference.md`, "Build").

On the phone: pick a GGUF, pick a folder under Documents or Download, and ask it for a task (build a page, fix a file, run a command). If a DFlash2 draft GGUF sits next to the model with the same base name (`Nanbeige4.3-3B-Q4_K_M.gguf` + `Nanbeige4.3-3B-Dflash2-Q4_K_M.gguf`), it is attached automatically and the device chip reads `<device> + DFlash2`. The device chip cycles `CPU -> Hybrid -> GPUOpenCL -> HTP0`. `Hybrid` pins no device, so llama.cpp schedules across every offload backend at once (`GPUOpenCL` and `HTP0` here); plain `Hybrid` crashes in `ggml-opencl`, so pin a device. See `docs/research/README.md`.

## Measured numbers

All numbers are from QDC Snapdragon units (SM8975, Android 17, 8 cores, Hexagon arch v85, 11.5 or 15.5 GB RAM), 128 output tokens unless stated, model freshly loaded per run. Raw artifacts and protocols: `docs/research/`.

**DFlash2 speculative decoding, Nanbeige4.3-3B Q4_K_M** (cooled A/B, 40 s cooldown, 2 repeats each, 6 threads, ctx 4096; sampler temp 0.2 on the plain path, temp 1.0 / top-k 20 / top-p 0.95 on the spec path; draft n_max 3):

| Backend | Plain decode tok/s | With DFlash2 draft tok/s |
| --- | ---: | ---: |
| CPU | 11.46 (11.67, 11.25) | **17.32** (16.21, 18.43) |
| HTP0 | 15.85 (15.84, 15.85) | 13.53 (13.30, 13.76) |

The HTP0 + draft cell had the draft pinned to CPU (the only configuration built before 2026-12-23 evening), which is why it lost. Draft n_max 4 gave 14.13 tok/s and n_max 7 gave 12.61 on CPU; the pick of 3 predates the draft-device change.

**The same matrix on 2026-12-24 (sa1147811, v1.2.0, 40 s cooldown, 2 repeats), draft now on the target device:**

| Device | Plain tok/s / TTFT ms | With draft tok/s / TTFT ms | Draft accepted |
| --- | ---: | ---: | ---: |
| CPU | 11.82 / 536 | 16.89 / 562 | 50% |
| HTP0 | **20.40 / 107** | 9.28 / 143 | 9% |
| GPUOpenCL | 14.63 / 1,257 | 9.11 / 1,325 | 58% |
| Hybrid | crash | 7.54 / 1,299 | 10% |

HTP0 plain leads on this unit; the draft on HTP0 loses because its acceptance collapses to 9% against 50% on CPU. GPUOpenCL works only after one crash on a cold OpenCL kernel cache, and its draft is 127 ms per step. Hybrid is not the HTP+CPU scheduler it was described as: with no device pinned llama.cpp takes both GPU backends.

**Hexagon NPU, llama.cpp v0.8.0** (median of 3 runs, 6 threads, ctx 4096, temp 0.2, short prompt):

| Model | CPU TTFT ms / decode tok/s | HTP0 TTFT ms / decode tok/s |
| --- | ---: | ---: |
| LFM2.5-1.2B Q4_K_M | 104.2 / 81.76 | 22.8 / 73.60 |
| Qwen2.5-1.5B Q4_K_M | 111.0 / 57.51 | 30.7 / 52.21 |
| Nanbeige4.3-3B Q4_K_M | 608.7 / 13.43 | 127.6 / 14.22 |

The NPU cuts time to first token 4.6 to 5.3 times and changes decode by -10% to +6% at these sizes. Thermal: a 512-token CPU run took the CPU zones to 103 C; the same run on HTP0 took the NPU zones to 80-89 C and left the CPU near 55 C.

**Tool-call eval, 12 tasks through the real Agent loop** (`maxTokens 1024`, thinking on, `maxRounds 8`, graded on end state):

| Model / setup | Passes | Misses |
| --- | ---: | --- |
| LFM3-1.7B Q4_K_M (llama.cpp v0.8.0) | 11 / 12 | shell_01 |
| Qwen3.5-2B Q4_K_M (v0.8.0) | 11 / 12 | shell_01 |
| Nanbeige4.3-3B Q4_K_M (v0.8.0) | 10 / 12 | shell_01, read_02 |
| Nanbeige4.3-3B Q4_K_M (v1.2.0, token-id parse fix) | 11 / 12 | shell_01 |
| Nanbeige + DFlash2 (v1.2.0, partial run) | 5 / 5 reached | run cut by QDC reservation |

One run per model on a single device, so read all of these as indicative, not as a benchmark.

## Measure on the phone

The instrumented tests take their arguments from `am instrument` (see `docs/reference.md` for every argument):

```sh
ADBQ="env ANDROID_ADB_SERVER_ADDRESS=127.0.0.1 ANDROID_ADB_SERVER_PORT=5038 adb"
# decode speed: -e devices CPU,Hybrid,HTP0, optional -e draft <draft.gguf>
$ADBQ shell 'am instrument -w -e class io.github.mrjones123.geto.PerfTest \
  -e model /data/data/io.github.mrjones123.geto/files/models/Nanbeige4.3-3B-Q4_K_M.gguf \
  -e devices CPU,Hybrid,HTP0 -e threads 6 -e ctx 4096 -e maxTokens 128 -e runs 1 \
  io.github.mrjones123.geto.test/androidx.test.runner.AndroidJUnitRunner'
$ADBQ logcat -d -s geto GetoPerf
# 12-task tool eval (optional -e device HTP0, -e draft <draft.gguf>, -e only write_01,none_01)
$ADBQ shell 'am instrument -w -e class io.github.mrjones123.geto.EvalTest \
  -e model <model.gguf> -e modelName nanbeige -e runs 1 -e maxTokens 1024 -e thinking 1 \
  io.github.mrjones123.geto.test/androidx.test.runner.AndroidJUnitRunner'
$ADBQ logcat -d -s GetoEval
```

The four-axis benchmark (model quality, speed and memory, battery and energy, thermal behaviour) is `tools/bench.py`; arguments are in `docs/reference.md` and the measured runs are in `docs/research/README.md`.

QDC access is an SSH tunnel to the unit's adb port (`ssh -i <key> -L 127.0.0.1:5038:<host>:5037 -N sshtunnel@ssh.qdc.qualcomm.com`); device models live in `/data/data/io.github.mrjones123.geto/files/models/`, and the device's own Hugging Face download comes back as a 504 through the QDC egress, so push models over `adb push` from the Mac.

## Docs

| File | What it covers |
| --- | --- |
| `docs/architecture.md` | how the app is put together: agent loop, JNI session, devices, preview, shell, download |
| `docs/reference.md` | every option, argument, limit, file and command |
| `docs/tool-call-schema.md` | how tool calls are rendered and parsed through llama.cpp's chat layer, and the v1.2.0 token-id requirement |
| `docs/tool-call-eval.md` | the 12-task eval: fixture, tasks, pass rules, protocol |
| `docs/d1-navigator.md` | the d1-2B decision path, the tree serializer, the choice question and the AndroidControl eval |
| `docs/research/README.md` | the research: methods, numbers, failures and causes across every device session |

## Where it stands

Verified on a device: the 12-task eval numbers above; DFlash2 decode speed on CPU and HTP0; the v1.2.0 tool-call parse fix (Nanbeige 1/12 -> 11/12); Hexagon TTFT/decode/thermal numbers (on v0.8.0).

Also verified on 2026-12-24: CPU, HTP0, GPUOpenCL and Hybrid with and without the draft; the draft-on-target placement; the Adreno 850 cold-cache crash and the Hybrid plain crash (causes in `docs/research/README.md`).

Not yet verified: the 12-task eval on GPUOpenCL (HTP0 is done: 11/12 in 726 s on the SM8850 unit, `docs/research/README.md` section 6); the remaining 7 tasks of the Nanbeige + DFlash2 eval; process RAM with a draft loaded (only the 490 MB file size is verified); v1.2.0 Hexagon decode numbers on the other models; HTP0 with the draft pinned to CPU on the current unit.

## Limitations

- `run_command` needs Termux installed and configured; without it the tool reports an error back to the model.
- One model at a time; switching model reloads it. No mmap tricks beyond what llama.cpp does.
- The speculative path always prefills the prompt from scratch (the draft needs target features at every prompt position), so time to first token is higher than plain mode there.
- The speculative path uses temp 1.0 / top-k 20 / top-p 0.95 (the DFlash2 card's agentic setting); the plain path uses temp 0.2 / top-k 64. They are not unified.
- 12-task eval misses `shell_01` for every model: none of them knows the non-interactive `npm create vite ... --template vanilla` invocation.
- `Hybrid` (nothing pinned) makes llama.cpp split layers across `GPUOpenCL` and `HTP0`; plain `Hybrid` crashes in `ggml_cl_rope` on this build, so pin a device. A true HTP+CPU mode is the `HTP0` pin, since llama.cpp already sends ops it cannot do to the CPU.
- `GPUOpenCL` crashes once in the Adreno compiler on a cold OpenCL kernel cache (after install or cache clear); the retry works and its load is about 7 s.
- Public Hugging Face repositories only; no images or audio; ARM64 only; the app does not run on x86 emulators.
- llama.cpp v1.2.0 requires tool-call parsing from generated token ids for templates whose special tokens are tokenized by id (Nanbeige); a text-only parser call silently returns zero tool calls (`docs/tool-call-schema.md`).
