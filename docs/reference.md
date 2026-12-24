# Geto reference

Every option, argument, limit and file. The briefing is in `README.md`; the shape is in
`docs/architecture.md`.

## Versions and layout

- Package `io.github.mrjones123.geto`, one Gradle module `:app`. AGP 9.3.1, Kotlin 2.3.20,
  Gradle 9.7.0, Compose BOM 2026.06.01, compileSdk 37, targetSdk 36, minSdk 29, NDK
  29.0.14206865, ABI filter `arm64-v8a` (`app/build.gradle.kts`).
- llama.cpp submodule at **v1.2.0** (`app/src/main/cpp/llama.cpp`), built with
  `GGML_BACKEND_DL=ON`; `common` is linked in (`libllama-common.so`) for the chat template
  and parser layer and for speculative decoding.
- `app/src/main/jniLibs/arm64-v8a/` (14 files): `libgeto.so` (JNI),
  `libllama.so`, `libllama-common.so`, `libggml.so`, `libggml-base.so`, `libggml-cpu.so`,
  `libggml-hexagon.so`, `libggml-opencl.so`, `libggml-htp-v{73,75,79,81,85}.so`,
  `libc++_shared.so`.
- `AndroidManifest.xml`: permissions `INTERNET` and `com.termux.permission.RUN_COMMAND`;
  `<queries><package android:name="com.termux"/></queries>`; `<uses-native-library>` entries
  `libcdsprpc.so` and `libOpenCL.so` (`required="false"`);
  `packaging.jniLibs.useLegacyPackaging = true` so the native lib dir is a real directory.

## Build

```sh
export JAVA_HOME=/Library/Java/JavaVirtualMachines/temurin-21.jdk/Contents/Home
./gradlew :app:testDebugUnitTest          # 112 tests
./gradlew :app:assembleDebug :app:assembleDebugAndroidTest
```

Full native rebuild (Docker Desktop must be running; image is linux/amd64):

```sh
./tools/build-android-npu.sh /Users/xy/geto-npu-v12
```

The script rewrites the work dir, configures the snapdragon preset with `GGML_BACKEND_DL=ON`
and tools/app/tests off, installs into `<work>/pkg`, compiles `geto_jni.cpp` against
`<work>/pkg` and copies all `.so` into `jniLibs`. JNI-only rebuild against an existing work
dir (what was used for the last changes):

```sh
docker run --rm --platform linux/amd64 -v /Users/xy/geto-npu-v12:/w \
  -v "$PWD/app/src/main/cpp/geto_jni.cpp:/jni/geto_jni.cpp:ro" \
  ghcr.io/snapdragon-toolchain/arm64-android:v0.8 bash -c '
  NDK=$(ls -d /opt/android-ndk-* | head -1)
  $NDK/toolchains/llvm/prebuilt/linux-x86_64/bin/aarch64-linux-android34-clang++ \
    -O2 -std=c++17 -shared -fPIC -I/w/pkg/include -I/w/llama.cpp/common -I/w/llama.cpp/include \
    /jni/geto_jni.cpp /w/pkg/lib/libllama-common.so /w/pkg/lib/libllama.so \
    /w/pkg/lib/libggml.so /w/pkg/lib/libggml-base.so -llog -o /w/out/libgeto.so
  $NDK/toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-strip --strip-unneeded /w/out/libgeto.so'
cp /Users/xy/geto-npu-v12/out/libgeto.so app/src/main/jniLibs/arm64-v8a/
```

Never run two Gradle invocations at once.

## Native API (`llm/NativeLlama.kt`)

Constructor: `NativeLlama(libDir, contextTokens = 4096, threads = 4)`. `libDir` must be
the app's `applicationInfo.nativeLibraryDir`; `nativeInit` loads the backend modules from
there and sets `ADSP_LIBRARY_PATH` to that directory plus the vendor DSP paths.

Fields set before `load(path)`:

| Field | Values | Effect |
| --- | --- | --- |
| `device` | `null`, `"CPU"` | CPU only: `mp.n_gpu_layers = 0`, no offload (`gpuLayers` must be 0) |
| `device` | `"Hybrid"` | no pinned ggml device, `n_gpu_layers = gpuLayers` (99): llama.cpp's default device selection, which on this chip is `GPUOpenCL` + `HTP0` + CPU (plain Hybrid crashes in `ggml_cl_rope`; see `docs/research/README.md`) |
| `device` | `"HTP0"`, `"GPUOpenCL"`, any registered ggml device name | `mp.devices = {dev, nullptr}` pins offload to it; `n_gpu_layers = gpuLayers` |
| `gpuLayers` | 0 or 99 | layers offered for offload; callers set 0 for CPU, 99 otherwise |
| `draftPath` | path or null | DFlash2 draft GGUF; when set, generation takes the speculative path |

Methods: `load(path)`, `unload()`, `generate(messages, tools, maxTokens, enableThinking,
onToken): Reply`, `cancel()`, `devices(): List<String>` (as `name:kind`),
`isLoaded`, `lastStats: GenStats?`.

`GenStats`: `device, tokens, ttftMs, decodeTps, totalMs`. `ttftMs` is load-excluded start to
first emitted token; `decodeTps = (tokens - 1) / (last_token_time - first_token_time)`.

Device list in the app: `deviceOptions(registered)` (`llm/Devices.kt`) returns `["CPU"]`
plus `"Hybrid"` when any non-CPU device is registered, plus the registered names in order,
duplicates dropped. The backend menu adds Auto and persists the selection as `KEY_DEVICE`
in the `"geto"` SharedPreferences.

Draft pairing: `findDraft(modelPath)` (`llm/Draft.kt`) returns the first `.gguf` in the same
folder whose name contains `dflash2` (case-insensitive) and starts with the model's base
name (file name up to `-Q`/`-q`). A model whose own name contains `dflash2` returns null.

## JNI (`app/src/main/cpp/geto_jni.cpp`)

| Function | Notes |
| --- | --- |
| `nativeInit(libDir)` | once: `ggml_backend_load_all_from_path`, sets `ADSP_LIBRARY_PATH` |
| `nativeDevices()` | `name:kind,...` of registered ggml devices |
| `nativeLoad(path, nCtx, nThreads, gpuLayers, device, draftPath)` | target + optional draft, returns handle |
| `nativeFree(handle)` | frees context, sampler, speculator, draft |
| `nativeCancel(handle)` | stops the plain loop |
| `nativeChatPrompt(handle, messagesJson, toolsJson, enableThinking)` | renders with the model's chat template, stores `chat_params` in the session |
| `nativeChatParse(handle, reply)` | parses `last_reply` tokens; returns `{"content","reasoning","tool_calls"}` |
| `nativeGenerate(handle, prompt, maxTokens, sink)` | plain or speculative; returns raw text |

Session state: `model`, `ctx`, `vocab`, `sampler` (plain: top-k 64, top-p 0.95, temp 0.2,
dist default seed), `cached` (prompt token cache for prefix reuse), `chat_templates`,
`chat_params`, `has_chat_params`, `last_reply` (`common_chat_input`, piece + token id per
emitted token), `spec_init`, `spec`, `spec_sampler` (top-k 20, top-p 0.95, temp 1.0),
`spec_n_max = 3`, `spec_drafted/accepted/steps`, `cancel`, `mu`.

Context parameters: `n_ctx = nCtx`, `n_batch = 512`, `n_ubatch = 512`, `n_seq_max = 1`,
`n_threads = n_threads_batch = nThreads`, plus `n_rs_seq = 3` when a draft is attached
(rollback snapshots).

Chat prompt options: `use_jinja = true`, `add_generation_prompt = true`,
`enable_thinking = enableThinking`, `reasoning_format = COMMON_REASONING_FORMAT_AUTO`,
`parallel_tool_calls = false`, `tool_choice = COMMON_TOOL_CHOICE_AUTO`. If the rendered
prompt starts with the template's `generation_prompt`, that prefix is stripped from the
reply text before parsing.

Chat parse contract (why it is token based): v1.2.0's PEG parsers match special tokens by
token id; `nativeChatParse` parses `Session.last_reply` when its text equals the reply,
otherwise a tokenless `common_chat_input(text)`, and sets
`parser_params.generation_prompt = common_chat_input_tokenize(vocab, chat_params.generation_prompt)`.
See `docs/tool-call-schema.md`.

Speculative path (`generate_speculative`):

1. Clears target and draft memory and `cached`; prefills the prompt in 512-token chunks via
   `llama_process(ctx, LLAMA_PROCESS_TYPE_DECODE, batch)` plus `common_speculative_process`
   after each chunk.
2. Samples the first token with `spec_sampler`.
3. Each step: sets `common_speculative_draft_params` (`pos0`, `id_last = sampled`,
   `result`, `result_q`, `n_max = min(3, remaining - 1)`, temp 1.0, seed default), removes
   the draft context's KV from `n_past`, drafts, removes it again; verifies `[anchor +
   drafts]` in one target forward; calls `common_speculative_process`; accepts with
   `common_sampler_sample_and_accept_n_rejection` when `draft_q` matches the draft length,
   else `..._n`; trims the target KV to n_past + accepted count with
   `llama_memory_seq_rm`.
4. Logs `spec tokens=... drafted=... accepted=... steps=... ms draft=... verify=... process=...
   accept=...`.
5. Cannot use the prompt cache (the draft needs target features at every prompt position),
   so every speculative turn re-prefills.

Draft placement follows the target: `cparams.n_gpu_layers = gpuLayers` when the target
offloads and `cparams.devices` is `{pin, nullptr}` when pinned or empty for hybrid; CPU
target keeps `n_gpu_layers = 0` and `devices = {cpu, nullptr}`. `cparams.speculative.draft.n_gpu_layers`
mirrors `cparams.n_gpu_layers`. A `LOGI("draft device: ...")` line reports it.

## Agent and prompt

`Agent(llm, tools, maxRounds = 12, maxTokens = 1024, enableThinking = true, onEvent,
approve = { false })` (`agent/Agent.kt`). The app uses the defaults; `EvalTest` uses
`maxRounds = 8`. Each round sends `[system] + history` to `llm.generate`; no tool calls ends
the turn with `reply.content.trim()`. Tool results are appended as `role: tool` messages
with the call id and tool name. Unknown tool names and declined calls return an explanatory
`ToolResult(ok = false)`.

`Prompt.system()` (`agent/Prompt.kt`) is a fixed text: identity ("Geto, an agent running on an
Android phone" that works in the project folder with file tools and Termux commands, with
website building as one task it can do), rules: project-relative paths, keep everything in the folder,
static sites need no npm, `run_command` for npm/npx/node/python/vite/astro is non-interactive,
preview after a build, retry after errors, answer in plain text when done. No tool catalogue
and no tool syntax in the prompt; the chat template renders tools.

## Tools (`agent/Tools.kt`)

| Tool | Arguments | Defaults and limits | Asks |
| --- | --- | --- | --- |
| `list_files` | `path` optional subfolder | up to 200 entries, "N more entries not shown" | no |
| `read_file` | `path` (required), `offset`, `limit` | offset default 1, min 1; limit default 200, clamped 1..2000 | no |
| `write_file` | `path`, `content` (TEXT) | creates parent folders, replaces the file | no |
| `delete_file` | `path` | | no |
| `search_files` | `query` (required), `path` optional | prints `path:line: text`, skips `node_modules` and `.git` | no |
| `run_command` | `command` (required), `workdir` optional, `timeout_seconds` | timeout default 120, clamped 1..600; output capped 6000 chars (first 4000, last 2000); exit 124 = timeout | every call |
| `preview` | `path` to an HTML file | opens the preview dialog | no |

Path safety (`projectSegments` in `project/Project.kt`): absolute paths, empty segments,
`..`, `.`, `:`, `\` and over-long paths are refused with a `ProjectException`; the error
text goes back to the model as `ok = false`.

`formatShell(result, timeoutSeconds, maxChars = 6000)`: `exit code N` (with "stopped at the
N second timeout" for 124), then `stdout:` and `stderr:` blocks when non-empty.

`ToolSpec(name, summary, args)` with `ArgSpec(name, type, required, note)`; `ArgType` is
`LINE`, `TEXT` or `INTEGER`. `Wire.specJson` renders the JSON schema; `Wire.argsMap` turns
the parsed arguments into a `Map<String, String>`.

## UI state (`ui/ChatViewModel.kt`)

`ChatUiState`: `messages`, `busy`, `streaming`, `loadingModel`, `modelName`, `folderName`,
`notice`, `hubOpen`, `hubRepo`, `hubBusy`, `hubFiles`, `hubError`, `hubProgress`, `device`,
`devices`, `draftName`, `perf`, `pendingApproval`.

Orbit (`ui/ChatScreen.kt`): tap the model name for a GGUF picker, draft status or
Hugging Face. The settings icon opens session details, including the last `GenStats.line()`.
The footer opens the folder picker and backend menu. The three home shortcuts submit real
prompts. If setup is incomplete, Geto keeps the prompt in the composer while you pick a
model or folder. Review each proposed Termux command before allowing it once.

Model pick (`pickModel`) copies any `.gguf` URI into `filesDir/models/<name>` and loads it.
`savedModel` is restored on start. `send(text)` refuses with a notice when no folder, no
model, or busy; it builds the seven tools, runs `Agent.turn`, and appends tool events as
`ChatRole.TOOL` lines (first line, 300 chars). `run_command` approval goes through
`pendingApproval` (Compose card) and `resolveApproval(true/false)`.

## Preview server (`preview/PreviewServer.kt`)

- Listens on `127.0.0.1` on a random port (`PreviewServer.start()`); the dialog WebView
  loads `http://127.0.0.1:<port>/<path>`.
- `GET /__geto/version` returns `project.fingerprint()` as text; HTML pages get a script
  injected before `</body>` that polls it every 500 ms and reloads when it changes.
- `GET`/`HEAD` only, else 405. Path outside the project (after `previewTarget` normalizes
  the URL) returns 403; missing file 404; directory paths resolve to `index.html`.
- `previewMime`: html/htm, css, js/mjs, json, svg, png, jpg/jpeg, gif, webp, ico, txt/md,
  woff, woff2, wasm; anything else `application/octet-stream`. HTML gets the script
  injected; other types are served as `text` read through the `Project` API.

## Termux (`shell/Termux.kt`)

- Action `com.termux.RUN_COMMAND`, component `com.termux` / `com.termux.app.RunCommandService`.
- Extras: `com.termux.RUN_COMMAND_PATH` = `<PREFIX>/bin/bash`,
  `..._ARGUMENTS` = `["-lc", "exec timeout -k 2 <N> bash -c \"$1\"", "run_command", <cmd>]`,
  `..._WORKDIR` = project physical path, `..._BACKGROUND` = true, `..._PENDING_INTENT` =
  mutable `PendingIntent` to `shell.TermuxResultService` (non-exported, returns
  `resultBundle` and `PENDING_INTENT_CANCELLED`).
- `installed` checks for the Termux package; `permissionGranted()` checks
  `com.termux.permission.RUN_COMMAND`. Missing Termux or permission gives an error
  `ShellResult`.
- Timeout is enforced inside Termux by `timeout -k 2`.

## Hugging Face (`hub/Hf.kt`, `hub/HfDownloader.kt`)

- `Hf.repoId(input)` accepts `owner/name` or a huggingface.co URL; returns null otherwise.
- `Hf.listGguf` calls `/api/models/<repo>/tree/main?recursive=true`, keeps `.gguf` files,
  size from `lfs.size` when present.
- `HfDownloader.download(repo, path, onProgress)` -> `filesDir/models/<basename>`, 64 KB
  buffer, `.part` resume with `Range: bytes=<already>-`, a `200` reply rewrites the part,
  cancels via `Call.cancel()` (cancellation deletes the `.part`), rename into place on
  completion. Public repositories only; no token.

## Instrumented tests

`PerfTest` (`app/src/androidTest/.../PerfTest.kt`) arguments:

| Argument | Default | Meaning |
| --- | --- | --- |
| `model` | required | GGUF path on the device |
| `devices` | `CPU` | comma list: `CPU`, `Hybrid`, or ggml device names (`HTP0`, `GPUOpenCL`) |
| `threads` | 4 | n_threads and n_threads_batch |
| `ctx` | 4096 | context size |
| `maxTokens` | 128 | generation budget |
| `runs` | 2 | repeat count per device (model reloaded per run) |
| `task` | - | `long` selects a 500-word essay prompt |
| `prompt` | "Write a short paragraph about coffee." | custom user prompt |
| `draft` | none | DFlash2 draft GGUF path |

Each run logs `GetoPerf` `RESULT model=... run=... loadMs=... device=... tokens=... ttftMs=...
decodeTps=... totalMs=... reply=<chars>`; the `geto` tag logs the spec lines.

`EvalTest` (`app/src/androidTest/.../EvalTest.kt`) arguments:

| Argument | Default | Meaning |
| --- | --- | --- |
| `model` | required | GGUF path |
| `modelName` | basename | name in the EVAL log line |
| `runs` | 1 | repeat count per task |
| `maxTokens` | 1024 | generation budget |
| `thinking` | 1 | `0` sets `enableThinking = false` |
| `only` | all | comma list of task ids |
| `draft` | none | DFlash2 draft GGUF path |
| `device` | `CPU` | empty or `CPU` keeps the CPU; any other value (e.g. `HTP0`, `GPUOpenCL`) sets `gpuLayers = 99` and pins that device |
| `maxRounds` | 8 | round cap passed to `Agent` (the app uses 12) |

It runs the 12 tasks (`docs/tool-call-eval.md`) with `NativeLlama(libDir, 4096, 6)`,
`Agent(..., maxRounds = 8, maxTokens = maxTokens, enableThinking = thinking,
approve = { true })`, a fresh `DirectoryProject` seed per task, a recording `Shell` for
`run_command`, and logs `GetoEval` `EVAL model=... run=... task=... pass=0|1 calls=... ms=...
callsList=[...] reply=<300 chars>`.

`tools/bench.py` (host Python, stdlib) wraps an instrumented workload and samples the device
while it runs:

```sh
python3 tools/bench.py run --label NAME --class PerfTest --model <device gguf> --out DIR \
  [--arg key=value ...] [--interval 2] [--port 5038]
python3 tools/bench.py report DIR
```

`run` writes `DIR/NAME.json` with model quality (eval pass count or D1 accuracy), speed,
memory (app VmHWM and VmRSS, MemAvailable), battery/energy and thermal zone peaks; `report`
writes `DIR/report.md` with those four sections and a combined table. Thermal zones are
grouped into cpu, npu, gpu, ddr, modem, sys; trip-point and non-temperature zones are
skipped. On QDC units the battery telemetry stays at idle level (a few mA), so the energy
axis is recorded but not meaningful there (`docs/research/README.md`, section 6).

## Phone facts and QDC access

- QDC unit SM8975 = Snapdragon 8 Elite Gen 6 Pro, Hexagon arch v85, Android 17 / API 37,
  8 cores, 11.5 GB RAM on the 23 Dec units and 15.5 GB on sa1147811; Adreno 850 with OpenCL
  driver compiler E17.52.10.04. Devices line: `[GPUOpenCL:gpu, HTP0:gpu, CPU:cpu]`.
- Models used: `Nanbeige4.3-3B-Q4_K_M.gguf` (2,793,675,360 B),
  `Nanbeige4.3-3B-Dflash2-Q4_K_M.gguf` (513,918,176 B), plus LFM3-1.7B, Qwen3.5-2B,
  Qwen2.5-1.5B, LFM2.5-1.2B Q4_K_M on earlier units.
- Device model dir: `/data/data/io.github.mrjones123.geto/files/models/`.
- Tunnel: `ssh -i <key> -o ExitOnForwardFailure=yes -o ServerAliveInterval=15 -L
  127.0.0.1:5038:<host>.sa.svc.cluster.local:5037 -N sshtunnel@ssh.qdc.qualcomm.com`, then
  `ANDROID_ADB_SERVER_ADDRESS=127.0.0.1 ANDROID_ADB_SERVER_PORT=5038 adb ...`. Reservations
  expire: the key stops working and the tunnel drops.
- The device's HF download returns a 504 via the QDC egress; `adb push` models from the Mac
  to `/sdcard/Download/` and copy them into the model dir (then `chown` to the app uid).

## Gotchas

- llama.cpp v1.2.0 `common_chat_parse` on text-only input returns zero calls for Nanbeige;
  keep `last_reply` token ids (`docs/tool-call-schema.md`).
- A draft attached with `device = HTP0` before this change ran the draft on CPU (pinned):
  that was a GPUOpenCL crash workaround, not a measurement; the code now places the draft
  with the target. Measured 2026-12-24: the draft on HTP0 is accepted only 9% of the time and
  makes HTP0 slower than plain (9.28 against 20.40 tok/s); the draft on GPUOpenCL is 58%
  accepted but 127 ms per step.
- `Hybrid` is not HTP+CPU: with no device pinned llama.cpp takes every GPU-type device, here
  `GPUOpenCL` and `HTP0`. Plain Hybrid crashes in `ggml_cl_rope` (a `dst->extra` that is not
  an OpenCL extra); pin a device instead.
- `GPUOpenCL` crashes once in the Adreno OpenCL compiler (`PostProcessCoopMat`) while
  building its cooperative-matrix kernels when the kernel cache is empty; the next run works
  and loads in about 7 s.
- `EvalTest` has only ever run on the CPU; the `device` argument exists so the 12-task eval
  can run on HTP0.
- Spec path re-prefills every turn; plain path reuses the KV prefix.
- Samplers differ between paths: spec temp 1.0 / top-k 20 / top-p 0.95, plain temp 0.2 /
  top-k 64 / top-p 0.95.
- Toggling device reloads the model; the draft stays attached.
- `findDraft` matches by base name and `dflash2` in the file name; keep the pair in one
  folder with matching base names.
- `GGML_HEXAGON_*` env knobs are honoured by v1.2.0 (defaults: `POWER_MODE` burst,
  `MM_SELECT=3`, `NHMX=1`, `RT_REPACK=1`, `OPLOWER=1`, `FA_SELECT=3`, `MM_FWHT` auto);
  GenieX's docs name `hybrid` (our `Hybrid`) as the fast path and `Q4_0` as the best NPU
  quant.
