# Geto: first end-to-end smoke, 2026-12-23

Geto launched on an Android 37 arm64 emulator, loaded Qwen2.5-1.5B-Instruct Q4_K_M, and took
one prompt from the model through the tool protocol to a rendered page. The loop, the SAF
file write, the loopback preview and the `run_command` approval card all worked on the first
run. What was not exercised: a real Termux, live reload after a second save, and timings on a
phone (none was connected).

## What ran

- Device: Android Studio emulator, `system-images;android-37.0;google_apis_playstore;arm64-v8a`,
  Pixel 6 profile, headless (`-no-window -gpu swiftshader_indirect`), host: macOS arm64.
- APK: `app/build/outputs/apk/debug/app-debug.apk` built from commit `b5a33df`, 37.2 MB,
  `lib/arm64-v8a/libgeto.so` 6.3 MB.
- Model: Qwen2.5-1.5B-Instruct Q4_K_M, 1,117,320,736 bytes, pushed to
  `/sdcard/Download/geto-test.gguf` and chosen through the system file picker.
- Folder: `Documents` on internal storage, chosen through the system folder picker and
  granted via SAF.
- Prompt: `Write index.html with heading Hello Geto then call preview`, typed into the
  composer with `adb shell input text`.

Commands: `adb install -r app-debug.apk`, `adb shell am start -n
io.github.alpharomercoma.geto/.MainActivity`, then taps driven by `uiautomator dump` bounds.

## Findings

1. Model load and the first turn worked: the reply contained a `write_file` call and a
   `preview` call, each parsed by `Protocol.parse` and executed in order.
2. `write_file` created `/sdcard/Documents/index.html` (98 bytes) through the SAF grant:
   `<!DOCTYPE html><html><head><title>Hello Geto</title></head><body><h1>Hello Geto</h1></body></html>`.
3. `preview` opened the dialog and the WebView rendered the page (heading "Hello Geto") from
   `http://127.0.0.1:<port>/index.html`. A screenshot confirmed the rendered heading.
4. The second prompt (`call preview on index.html`) also worked and the final reply said the
   page was previewed.
5. `run_command` showed the approval card with the exact JSON:
   `{"command":"echo hi","workdir":"/","timeout_seconds":120}`. The model had invented an
   absolute `workdir`; after approval the tool refused it with `"/" is not a path inside the
   project folder.` as designed. The model asked again with the same arguments; declining the
   second card ended the turn.
6. Nothing crashed in `logcat` during the whole run.

## Evidence

| Step | Result | Where |
| --- | --- | --- |
| App launch | `topResumedActivity=io.github.alpharomercoma.geto/.MainActivity` | `dumpsys activity activities` |
| Model load | header showed `Model: geto-test.gguf` | `uiautomator dump` |
| Folder grant | header showed `Folder: Documents` | `uiautomator dump` |
| Protocol call 1 | `write_file {"path":"index.html", ...}` row, then `Saved index.html (98 characters).` | `uiautomator dump` |
| Protocol call 2 | `preview {"path":"index.html"}`, then `Showing index.html ... http://127.0.0.1:46515/index.html` | `uiautomator dump` |
| Preview | WebView screenshot shows the heading `Hello Geto` | screenshot taken 12:53 emulator time |
| Approval | `Run run_command?` card with the command JSON; Run then refusal; Decline ended the turn | `uiautomator dump` |
| File on disk | 98 bytes in `/sdcard/Documents/index.html` | `adb shell cat` |

## Not checked

- A real Termux `run_command` end to end (Termux is not installed in the emulator); only the
  approval card, the argument validation and the "Termux is not installed" path can be
  exercised there.
- Live reload: the second save did not happen during the smoke, so the `/__geto/version`
  script and fingerprint change were only unit-tested (`PreviewServerTest`).
- Tokens per second, prefill time, and the KV prefix skip on a phone CPU.
- Anything larger than a 1.5B model, and a real chat template other than what the Qwen
  GGUF carried.
- The app's behaviour when the process is killed mid-turn or the folder grant is revoked.

## After the rename to Geto

The app was renamed from Kiln to Geto (package `io.github.alpharomercoma.geto`, native
library `libgeto.so`) and the same emulator run was repeated from a clean install:
Qwen2.5-1.5B-Instruct Q4_K_M loaded, the prompt `Write index.html with heading Hello Geto
then call preview` produced a `write_file` and a `preview` call, and the WebView rendered
`Hello Geto`.

That run found one UI bug: with `targetSdk 36` the activity draws edge to edge, and the
header row sat under the status bar, so a tap at the button's centre (`x=169, y=95`) did
nothing while `y=130` worked. `ChatScreen` now applies `statusBarsPadding`,
`navigationBarsPadding` and `imePadding` to its root column, which also keeps the composer
above the soft keyboard.
