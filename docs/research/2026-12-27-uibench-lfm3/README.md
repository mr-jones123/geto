# One UI-Bench task through LFM3-1.7B Q4_K_M

**Question:** can quantized LFM3 do one AfterQuery/ui-bench task well in Geto?
**Answer:** not in the shipped configuration, and barely when given room. With large limits
(ctx 16384, maxTokens 4096) on CPU it produced a complete but plain static site
(`site/`, screenshots beside this file). With the app's defaults (ctx 4096, maxTokens 1024)
or on HTP0 it did not finish a usable site.

## Setup

- Task: UI-Bench prompt 26 **CopperPan Bistro** (Website, Local/Service, 477-char
  scenario; the shortest scenario among the 20 website prompts in
  `UI-Bench Prompts - Main.csv`, revision 3a8ec80d).
- Prompt: title/type/category, goal, scenario, brand vibe, constraints, "Build this
  website in the project folder."
- Harness: `UiBenchTest` (`app/src/androidTest/.../UiBenchTest.kt`), the real `Agent` loop
  with the seven tools on an empty project, `approve = { true }`, `eval-shim.sh` for
  `run_command`. Args: `-e ctx -e maxTokens -e maxRounds -e threads -e device -e thinking`.
- Device: QDC `sa1152459` (SM8750 "sun", Android 16, 8 cores, 15.5 GB RAM, Hexagon v79),
  adb tunnel `127.0.0.1:5037 -> sa1152459:5037`.
- Model: `LiquidAI/LFM3-1.7B-GGUF` `LFM3-1.7B-Q4_K_M.gguf`, 1,099,627,808 bytes,
  sha256 `3793e1e6…c93c4`, loaded from `/data/data/io.github.mrjones123.geto/files/models/`.
- Build: Geto at `main` c7dafe4 plus this change (llama.cpp v1.2.0).

A phase-5 native profiling loop (`~/.cache/geto-phase5/sa1152459-profile/run.sh`) ran on
the same unit during run 1 and the 12-task sanity runs; CPU decode fell to 2.9-4.3 tok/s
(CPU zones 85-102 C). Run 6 ran with the unit quiet: CPU 7.2-9.3 tok/s, HTP0 49-52 tok/s
(TTFT 47-360 ms).

## Runs

| Run | Device | thinking | ctx | maxTokens | Result |
| --- | --- | --- | ---: | ---: | --- |
| 1 `live.log` | CPU | on | 8192 | 2048 | 600.7 s, 2 calls, 0 files. `list_files` OK; round 2 spent the 2048-token budget thinking and drafting HTML, truncated mid `write_file` argument, next prompt render failed (non-mapping arguments against LFM3's template). |
| 2 `run2.log` | HTP0 | on | 16384 | 8192 | 5.3 s, 1 call. `list_files(path=/workspace)` rejected; next round emitted malformed multiple `<tool_call>` tags, parsed no calls, empty reply; turn ended. |
| 3 `run3.log` | HTP0 | off | 16384 | 8192 | 0.8 s: "I'll start by exploring the project folder to see what we're working with." No tool call. |
| 4 `run4.log` | HTP0 | on | 16384 | 8192 | 57 s, 8 calls. Rewrote `index.html` with 53-593 byte broken/placeholder fragments; final `index.html` 53 bytes; ended with empty reply. |
| 5 `run5.log` | HTP0 | on | 16384 | 8192 | Same with reasoning preserved in history and invalid args sanitized: 60.6 s, 9 calls, final `index.html` 0 bytes, empty reply. |
| 6 `run6.log` | CPU | on | 16384 | 4096 | 488.2 s, 5 calls: `list_files`, `write_file index.html` (3,722 B), `write_file styles.css` (1,238 B), `write_file app.js` (551 B), `preview index.html`; 1,344-char final reply. `site/`. |

The model's reasoning is verbose: run 1's round 2 drafted the whole page inside the
thinking block before starting the tool call; with `enable_thinking=false` LFM3 emits no
tool calls at all. `maxTokens 1024` (the app default) cannot fit one complete `write_file`
call for a full page.

## Quality of the run-6 site

Coverage: header, chef story (with one line on farms/seafood), menu table with dietary
tags, hours, location line with a Google Maps link, events note, external reservations
link, private dining form, press-kit link, newsletter form, parking/transit text.
Confabulated or stubbed: `Chef ...`, street address, `https://example.com/press-kit…`,
placeholder `OpenTable/Resy link`, gallery is the sentence "(placeholder)", the form and
newsletter handlers just `alert()`, there is no map embed, no images, no separate sourcing
section, and the model's final reply claims more than the files contain.

Visual design (UI-Bench judges visual craft by pairwise "would you deliver this to a
client?"): plain stacked beige cards, flat brown accents, default browser form controls,
no hero composition, no imagery, no type scale or responsive layout beyond one column.
It renders cleanly on desktop (1440) and mobile (390, no horizontal overflow) with no
console errors, but it is a wireframe, not a deliverable design.

## 12-task EvalTest sanity with the harness change (LFM3 Q4_K_M, v1.2.0)

- HTP0, ctx 4096, maxTokens 1024, thinking on: **8 / 12** (miss `read_02`, `write_01`,
  `write_02`, `shell_01`). The three model misses returned `calls=0` with empty replies,
  two of them after hitting the 1024-token cap. `read_02` on HTP0 re-run twice: 1 pass,
  1 fail, so HTP0 output for LFM3 is flaky on this unit (htp-v79).
- CPU, same settings, `only=read_02,write_01`: both **pass** (45 s and 81 s).
- The earlier LFM3 11 / 12 in `docs/tool-call-eval.md` was CPU with v0.8.0, not HTP0.

## Harness changes in this worktree

- `Message.reasoning`; `Agent` keeps `reply.reasoning`; `Wire` sends it as `reasoning`
  (LFM3's template renders `message.reasoning` inside `<think>`). Earlier rounds lost it.
- `Wire.messagesJson` replaces tool-call `arguments` that are not a JSON object with
  `"{}"`, so a truncated call cannot make `common_chat_templates_apply` throw and kill
  the turn on the next round.
- `evalShell` made `internal`; `UiBenchTest.kt` + `assets/uibench/26-copperpan.json`.
- `./gradlew :app:testDebugUnitTest`: 112 tests, 0 failures.
