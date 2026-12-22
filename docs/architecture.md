# Geto architecture

Geto is a one-module Android app that runs a local GGUF model through llama.cpp and lets it
build a website in one folder on the phone. The model reads and writes files in that folder,
runs commands in Termux with the user's approval for each one, and shows the page in a
preview WebView. All of it lives in `app/` at package `io.github.mrjones123.geto`.

## Quick start

```sh
export JAVA_HOME=/Library/Java/JavaVirtualMachines/temurin-21.jdk/Contents/Home
./gradlew :app:testDebugUnitTest     # 95 JVM tests, no device needed
./gradlew :app:assembleDebug         # debug APK with lib/arm64-v8a/libgeto.so
```

On the phone: pick a GGUF file, pick a folder under Documents or Download, then ask for a
page. For `run_command` to do anything, Termux must be installed, Geto must hold
`com.termux.permission.RUN_COMMAND` (Android Settings > Apps > Geto > Permissions >
Additional permissions), and `~/.termux/termux.properties` must contain
`allow-external-apps=true`.

## What runs, and when

- `MainActivity` hosts `ChatScreen`, which drives `ChatViewModel`. The ViewModel owns the
  object graph by hand: `NativeLlama`, `TermuxShell`, the chosen `Project` and its `Preview`.
- Picking a model copies it into `filesDir/models/` and loads it with llama.cpp
  (`NativeLlama.load`, JNI in `app/src/main/cpp/geto_jni.cpp`). The native side ships as
  shared libraries in `app/src/main/jniLibs/arm64-v8a` (llama.cpp v0.8.0 built with
  `GGML_BACKEND_DL=ON`; CPU, OpenCL and Hexagon backends), rebuilt by
  `tools/build-android-npu.sh` from the Snapdragon toolchain container. `nativeInit` loads
  the backend modules from the app's native lib dir and sets `ADSP_LIBRARY_PATH`; the
  "Device" chip cycles CPU / HTP0 / GPUOpenCL and reloads the model, and every generation
  logs a `GetoPerf` line (TTFT, decode tok/s). Measurements:
  `docs/research/2026-12-23-hexagon-sm8975.md`.
- Picking a folder takes a persisted Storage Access Framework grant (`SafProject`).
- Sending a message starts `Agent.turn` (`agent/Agent.kt`): render the messages, generate,
  read one tool call, approve if the tool asks, run it, append the result, repeat up to 12
  rounds. Tokens stream to the screen as they arrive.
- `run_command` asks every time: the command's JSON is shown in the approval card, and
  nothing runs until the user taps Run. Declining feeds "the user declined" back to the
  model.
- `preview` starts `PreviewServer` on a random loopback port and opens the page in a Compose
  dialog with a WebView. Later saves under the folder reload the page because an injected
  script polls `/__geto/version` and reloads when the folder fingerprint changes.

```mermaid
flowchart TD
  U[user: build a coffee shop site] --> P[render prompt with tools]
  P --> L[llama.cpp generates]
  L --> Q{tool block?}
  Q -- no --> R[show reply]
  Q -- run_command --> A[approval card shows the command]
  A -- no --> F[tell the model it was declined]
  A -- yes --> X[run in Termux]
  Q -- other tool --> T[run tool in the project folder]
  X --> O[tool output appended to the prompt]
  T --> O
  F --> P
  O --> P
  Q -- preview --> W[WebView shows the page]
  W --> P
```

## The tool protocol

The envelope is defined in `docs/tool-call-schema.md`. The system prompt in `agent/Prompt.kt`
tells the model to answer in prose, or with exactly one `<tool>` block:

```
<tool name="write_file">
<param name="path">index.html</param>
<param name="content">
<!DOCTYPE html>
...
</param>
</tool>
```

`Protocol.parse(reply, specs)` reads the first block and classifies the reply as
`Parsed.None`, `Parsed.Call` or `Parsed.Broken`. Tags rather than JSON because `write_file`'s
content is a whole page: quotes and newlines need no escaping. Each tool declares a
`ToolSpec(name, summary, args)` with typed arguments (`LINE`, `TEXT`, `INTEGER`); the prompt
renders that catalogue and the parser checks required arguments and integer types against
the same spec. A broken block is fed back to the model with the reason and the turn
continues. Tool results go back as a user message
`<tool_result name="..." ok="false">text</tool_result>`. There is no dependency on any model
template supporting a tool-calling dialect: chat templates are applied in C++ with
`llama_chat_apply_template`, and `chatMl` in `llm/NativeLlama.kt` is the fallback when the
model's template is not recognised.

## Tools

| Tool | Arguments | Asks first |
| --- | --- | --- |
| `list_files` | `path` optional, relative to the project | no |
| `read_file` | `path`, `offset` lines (default 1), `limit` lines (default 200, max 2000) | no |
| `write_file` | `path`, `content` (whole file; parent folders created) | no |
| `delete_file` | `path` | no |
| `search_files` | `query`, `path` optional subfolder; prints `path:line: text`, skips `node_modules` and `.git` | no |
| `run_command` | `command`, `workdir` optional subfolder, `timeout_seconds` default 120, clamped to 1..600 | yes, every call |
| `preview` | `path` to an HTML file in the project | no |

Paths are split by `projectSegments` (`project/Project.kt`): an absolute path, `..`, `.`, a
colon, a backslash or an over-long path is refused rather than repaired.

`run_command` output is `exit code N`, then `stdout:` and `stderr:` when non-empty, capped
at 6000 characters by keeping the first 4000 and the last 2000 with a note of how many were
cut. Exit code 124 is reported as the command being stopped at its timeout. A non-zero exit
is a failed tool result but the text still goes back to the model.

## Model download

`hub/Hf.kt` lists a Hugging Face repository's GGUF files (`/api/models/<repo>/tree/main?recursive=true`,
size from `lfs.size` when present) and builds the download URL. `hub/HfDownloader.kt`
downloads one into `filesDir/models` in 64 KB blocks, resuming a `.part` file with a
`Range` header (a 200 response rewrites the part from zero), reporting progress, and
cancelling via `Call.cancel()`; the target is the path's basename only. `ui/HubDialog.kt` is
the "Hugging Face" chip's dialog: repo field, List, file rows with size, progress bar and
Cancel. Public repositories only; no token.

## The Termux contract

`shell/Termux.kt` talks to Termux's `RUN_COMMAND` intent API:

- intent action `com.termux.RUN_COMMAND`, explicit component `com.termux` /
  `com.termux.app.RunCommandService`
- extras `com.termux.RUN_COMMAND_PATH` = `$PREFIX/bin/bash`,
  `com.termux.RUN_COMMAND_ARGUMENTS` = `["-lc", "exec timeout -k 2 <N> bash -c \"$1\"", "run_command", <command>]`,
  `com.termux.RUN_COMMAND_WORKDIR` = the folder's real path,
  `com.termux.RUN_COMMAND_BACKGROUND` = true,
  `com.termux.RUN_COMMAND_PENDING_INTENT` = a mutable `PendingIntent` to
  `shell/TermuxResultService` (non-exported, declared in the manifest)
- the result arrives as an extra `result` Bundle with `stdout`, `stderr`, `exitCode`, `err`,
  `errmsg`. `err = -1` is Termux's success code.
- `TermuxResultService` completes the deferred in `TermuxRelay` keyed by the request code,
  which travels in the intent's data URI so Termux's fill-in cannot drop it.

The app's manifest declares the permission, `<queries><package android:name="com.termux"/>`
for the visibility check, and the service. Failures come back as sentences the model can
read: Termux not installed, permission not granted, `allow-external-apps` refused, or no
answer within `timeout_seconds + 15` seconds.

## The project folder

`SafProject` (in `project/SafProject.kt`) uses `DocumentFile` over the granted tree URI for
listing, reading and writing. `physicalPath` (in `project/Project.kt`) maps the tree's
document id to a real path for Termux: `primary:...` to `/storage/emulated/0/...`,
`raw:/...` to itself, a volume id `XXXX-XXXX:...` to `/storage/XXXX-XXXX/...`; anything else
(a cloud provider) returns null and `run_command` says the folder is not on this phone.

`PreviewServer` binds 127.0.0.1 only and resolves every request path through the project, so
`..` is refused with 403. HTML responses get a small script injected before `</body>` that
polls `/__geto/version` and reloads when `Project.fingerprint()` changes. The fingerprint
skips `node_modules` and `.git` and stops at depth 4.

## Settings and constants

There is no settings screen yet. The values are constants in the code:

| Setting | Value | Where |
| --- | --- | --- |
| Context window | 4096 tokens | `NativeLlama` constructor |
| Threads | 4 | `NativeLlama` constructor |
| Max reply tokens | 1024 | `Agent` default |
| Max rounds per turn | 12 | `Agent` default |
| Command timeout | 120 s default, 1..600 | `RunCommandTool` |
| Output cap | 6000 characters | `formatShell` |
| Preview port | random loopback | `PreviewServer.start` |

## Limits and what it does not do

- The app does not bundle Node or npm; Vite and Astro run through Termux's shell only. A
  folder not on local storage cannot be used with `run_command`.
- One tool call per turn, no parallel calls. No sub-agents, no plan board, no web search, no
  memory, no ExecuTorch, no conversation persistence across launches.
- Writes go through `DocumentFile` with no atomic staging or provider identity checks.
- The preview follows a model's Vite/Astro source files only through `dist/` (build first,
  then `preview dist/index.html`); a dev server URL is not wired into the WebView.
- `run_command` runs in Termux as the user's Termux shell: the path checks protect the model
  from itself, not the phone from a command the user approved.

## Files it reads and writes

- `filesDir/models/<name>.gguf`: the picked model, copied on selection.
- SharedPreferences `geto`: `model` (absolute path in `filesDir/models`) and `folder` (tree
  URI string).
- The user-chosen folder through the SAF grant.
- `app/src/main/cpp/llama.cpp`: git submodule pinned to `v0.8.0` (`8642541b`).
- `app/src/main/res/xml/network_security_config.xml`: cleartext only for `127.0.0.1` and
  `localhost`.

## Checks

- `./gradlew :app:testDebugUnitTest`: 95 JVM tests across `ProtocolTest`, `AgentTest`,
  `PromptTest`, `ToolsTest`, `TermuxShellTest`, `ProjectTest`, `PreviewServerTest`, `HfTest`,
  `HfDownloaderTest`.
- `./gradlew :app:assembleDebug`: builds `lib/arm64-v8a/libgeto.so` (llama.cpp v0.8.0 +
  `geto_jni.cpp`).
- Emulator smoke on Android 37 (arm64-v8a): launches, picks model and folder, writes a page
  through the protocol, renders it in the preview WebView, and shows the approval card for
  `run_command`. Details in `docs/research/2026-12-23-first-smoke.md`.
