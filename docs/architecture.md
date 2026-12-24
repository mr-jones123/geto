# Geto architecture

Geto is a one-module Android agent harness (Kotlin + Compose, package
`io.github.mrjones123.geto`) that runs a local GGUF model through llama.cpp and gives it
tools in one project folder on the phone: file listing, reading, writing, deleting and
searching, Termux commands with the user's approval for each one, and a preview WebView for
pages it writes. Building a website is one of the tasks it can do; the same loop edits files
and runs shell commands. Everything lives in `app/`. Every option and limit is in
`docs/reference.md`.

## Pieces

| Path | Role |
| --- | --- |
| `ui/ChatScreen.kt` | Orbit home, settings sheets, composer, messages, approval and preview dialogs |
| `ui/OrbitArt.kt` | animated Bayer-dithered planet and monochrome icons |
| `ui/ChatViewModel.kt` | owns `NativeLlama`, `TermuxShell`, the `Project`, the `Preview`, the agent loop call and the UI state |
| `ui/HubDialog.kt` | Hugging Face browser/download dialog in the model menu |
| `agent/Agent.kt` | the turn loop: render, generate, parse, approve, run tools, repeat |
| `agent/Llm.kt`, `agent/Messages.kt`, `agent/Tool.kt`, `agent/Prompt.kt` | interfaces and data types: `Llm.generate`, `Message`, `ToolSpec`/`Tool`/`ArgSpec`, the system prompt |
| `agent/Tools.kt` | the seven tools: list, read, write, delete, search, run_command, preview |
| `agent/Wire.kt` | OpenAI-shaped JSON for messages/tools, `parseReply`, argument parsing |
| `llm/NativeLlama.kt` | the `Llm` implementation on top of the JNI, device/draft fields, `GenStats` |
| `llm/Draft.kt` | `findDraft`: pairs a model with the DFlash2 draft beside it |
| `llm/Devices.kt` | `deviceOptions`: the device choices (`CPU`, `Hybrid`, registered ggml devices) |
| `cpp/geto_jni.cpp` | all JNI: init, load, chat prompt, chat parse, plain and speculative generation, cancel |
| `cpp/llama.cpp/` | llama.cpp submodule at v1.2.0 (not built by Gradle) |
| `jniLibs/arm64-v8a/` | prebuilt llama.cpp + JNI `.so` set, committed |
| `project/Project.kt`, `project/SafProject.kt` | the folder abstraction: SAF tree backed, path safety, physical path for Termux |
| `preview/Preview.kt`, `preview/PreviewServer.kt` | loopback HTTP server for the project folder, reload polling |
| `shell/Termux.kt`, `shell/TermuxResultService.kt` | `RUN_COMMAND` intent bridge to Termux, result delivery, timeout |
| `hub/Hf.kt`, `hub/HfDownloader.kt` | Hugging Face repo listing, resumable GGUF download |

## One turn

```mermaid
sequenceDiagram
  participant U as user
  participant VM as ChatViewModel
  participant A as Agent
  participant L as NativeLlama (JNI)
  participant T as tools
  U->>VM: "make a coffee shop page"
  VM->>A: turn(history, text)
  loop up to maxRounds (12)
    A->>L: generate(messages, tools, maxTokens, thinking)
    L->>L: nativeChatPrompt (common_chat_templates_apply)
    L->>L: generate (plain or speculative)
    L->>L: nativeChatParse (common_chat_parse, token ids)
    L-->>A: Reply(content, reasoning, toolCalls)
    alt no tool calls
      A-->>VM: final text
    else tool calls
      A->>U: approval card for run_command
      U-->>A: allow or decline
      A->>T: run each call
      T-->>A: ToolResult text
      A->>A: append assistant + tool messages
    end
  end
```

`Agent.turn` (`agent/Agent.kt`) rebuilds the prompt each round as `[system] + history`,
streams tokens through `onEvent(AgentEvent.Token)`, and feeds each tool result back as a
`role: tool` message with the call id. `run_command` asks every time: the approval gate is in
`Agent`, so a tool that declares `asks = true` cannot run its arguments without a yes.
Declining sends "the user declined" back to the model. A turn that reaches `maxRounds`
returns "Stopped after N rounds without an answer."

## Chat prompt, tool calls, parse

- `Prompt.system()` (`agent/Prompt.kt`) holds only the rules; the tools and their syntax are
  rendered by the model's own chat template.
- `Wire.toolsJson` / `Wire.messagesJson` build the OpenAI-shaped JSON;
  `nativeChatPrompt` (`geto_jni.cpp`) calls `common_chat_templates_apply` with
  `enable_thinking`, `reasoning_format = AUTO`, `parallel_tool_calls = false`,
  `tool_choice = auto`, `use_jinja = true`, and stores the result in `Session.chat_params`.
- `nativeGenerate` records every emitted piece with its token id into
  `Session.last_reply` (`common_chat_input`).
- `nativeChatParse` calls `common_chat_parse` with `parser_params.parser = chat_params.parser`
  and `parser_params.generation_prompt = common_chat_input_tokenize(vocab, generation_prompt)`.
  llama.cpp v1.2.0's PEG parsers match special tokens (`<think>`, `<tool_call>`) by token
  id, so the input must carry ids; a text-only input returns zero tool calls for Nanbeige.
  Details and the measurement are in `docs/tool-call-schema.md`.

## Model, devices, speculative decoding

`NativeLlama` (`llm/NativeLlama.kt`) owns one native `Session`. Fields that matter before
`load()`:

- `device: String?`: null or `"CPU"` (everything on CPU), `"Hybrid"` (no pinned ggml device,
  `ngl = 99`, so llama.cpp's default device selection takes every GPU-type device, here
  `GPUOpenCL` and `HTP0`; plain Hybrid crashes in `ggml_cl_rope`, see `docs/research/README.md`),
  or a registered ggml device name (`"HTP0"`, `"GPUOpenCL"`) pinning offload to it.
- `gpuLayers: Int`: 0 for CPU, 99 otherwise (set by the caller).
- `draftPath: String?`: a DFlash2 draft GGUF. `findDraft` (`llm/Draft.kt`) finds one next
  to the model with the same base name and `dflash2` in the file name.

`nativeLoad` (`geto_jni.cpp`) resolves the target placement, loads the target through
`llama_model_load_from_file`, creates the context (ctx 4096, batch 512, threads 4 by default
in the app, 6 in the tests), and when a draft is given:

- sets `cp.n_rs_seq = 3` on the target (rollback snapshots for the verify step);
- loads the draft through `common_speculative_init_from_params` with
  `COMMON_SPECULATIVE_TYPE_DRAFT_DFLASH2`, `n_max = 3`, `probabilistic = true`, and the
  draft placed on the **same device as the target** (pinned to the same device, hybrid when
  the target is hybrid, CPU when the target is CPU) via top-level `cparams.n_gpu_layers`
  and `cparams.devices` (those are what `common_model_params_to_llama` reads);
- builds a `common_sampler` for the spec path: temp 1.0, top-k 20, top-p 0.95, seed default.

`nativeGenerate` dispatches to `generate_speculative` when a draft is attached, otherwise
runs the plain loop (KV prefix reuse across turns, `llama_decode`, sampler temp 0.2 /
top-k 64 / top-p 0.95). The speculative loop prefills the prompt in 512-token chunks through
`llama_process` + `common_speculative_process`, drafts up to `n_max` tokens with the draft
context's noise-block KV cleared before and after, verifies `[anchor + drafts]` in one
target forward, accepts with `common_sampler_sample_and_accept_n_rejection`, trims the
target KV to the accepted prefix, and logs
`spec tokens=... drafted=... accepted=... steps=... ms draft=... verify=... process=... accept=...`.

Every generation logs a `GetoPerf` `GEN device=... tokens=... ttftMs=... decodeTps=... totalMs=...`
line; the UI shows the same line under the header.

## Project layer

`Project` (`project/Project.kt`) is the folder: `list`, `read`, `write`, `delete`, `exists`,
search. `DirectoryProject` backs tests and the eval; `SafProject` wraps a persisted SAF tree
grant from the folder picker and refuses anything outside the tree. `projectSegments` is the
single path check: absolute paths, `..`, `.`, colons, backslashes and over-long paths are
refused rather than repaired. `physicalPath()` maps a project path to the real filesystem
path that Termux needs (the SAF tree is under `Android/data/...` style storage).

## Preview

`Preview` (`preview/Preview.kt`) starts `PreviewServer` on a random loopback port and opens
the page in a Compose dialog with a WebView. `PreviewServer` serves files from the project
folder with a MIME guess (`previewMime`), injects a reload script that polls
`/__geto/version` (a folder fingerprint), and returns 404 for anything outside the folder
(`previewTarget` normalizes the URL path). Later saves under the folder reload the page.

## Termux contract

`TermuxShell` (`shell/Termux.kt`) sends `com.termux.RUN_COMMAND` to the explicit
`com.termux/.app.RunCommandService` with `RUN_COMMAND_PATH=$PREFIX/bin/bash`,
`RUN_COMMAND_ARGUMENTS=["-lc", "exec timeout -k 2 <N> bash -c \"$1\"", "run_command", <cmd>]`,
`RUN_COMMAND_WORKDIR=<project physical path>`, `RUN_COMMAND_BACKGROUND=true` and a mutable
`PendingIntent` to `TermuxResultService` (non-exported). `RUN_COMMAND` requires
`com.termux.permission.RUN_COMMAND` in the manifest and `allow-external-apps=true` in
`~/.termux/termux.properties`. Exit code 124 is reported as the timeout; output is capped
at 6000 characters (first 4000, last 2000) by `formatShell`.

## Model download

`Hf.kt` lists a repository's GGUF files from `/api/models/<repo>/tree/main?recursive=true`
(size from `lfs.size` when present) and builds the download URL; `repoId` accepts
`owner/name`. `HfDownloader` downloads one file into `filesDir/models` in 64 KB blocks,
resuming a `.part` file with a `Range` header (a 200 response rewrites the part from zero),
reports progress, and cancels via `Call.cancel()`. The target is the basename only. Public
repositories only.

## Build and tests

- `./gradlew :app:testDebugUnitTest` runs 112 JVM tests (`app/src/test/...`).
- `./gradlew :app:assembleDebug` packages `app/src/main/jniLibs/arm64-v8a/*.so` (14 libs,
  llama.cpp v1.2.0).
- `./tools/build-android-npu.sh <workdir>` rebuilds llama.cpp and `libgeto.so` in Docker.
- Instrumented: `PerfTest` (decode tok/s, TTFT per device, optional draft) and `EvalTest`
  (the 12-task eval). Arguments and commands: `docs/reference.md`.
