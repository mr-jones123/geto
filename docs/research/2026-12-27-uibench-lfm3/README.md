# One UI-Bench task through LFM3-1.7B Q4_K_M

**Question:** can quantized LFM3 do one AfterQuery/ui-bench task well in Geto?
**Answer:** not in the shipped configuration (ctx 4096, maxTokens 1024), and barely when
given room. On CPU with ctx 16384 / maxTokens 4096 it produced a complete but plain
static site (`site/`, `shot-*.png`). On HTP0 it never got past broken fragments.

## Setup

- Task: UI-Bench prompt 26 **CopperPan Bistro** (Website, Local/Service), the shortest
  scenario among the 20 website prompts in `UI-Bench Prompts - Main.csv` (rev 3a8ec80d).
- Prompt sent: title/type/category, goal, scenario, brand vibe, constraints, "Build this
  website in the project folder."
- Harness: `UiBenchTest` — the real `Agent` loop, seven tools, empty project, `approve =
  { true }`, `eval-shim.sh` for `run_command`. Args: `-e ctx -e maxTokens -e maxRounds
  -e threads -e device -e thinking`.
- Device: QDC `sa1152459` (SM8750 "sun", Android 16, 8 cores, 15.5 GB, Hexagon v79),
  adb `127.0.0.1:5037 -> sa1152459:5037`. Model: LFM3-1.7B-Q4_K_M.gguf (1,099,627,808 B,
  sha256 `3793e1e6…c93c4`) in the app's `files/models/`. Build: `main` c7dafe4 + this
  worktree (llama.cpp v1.2.0).
- A phase-5 native profiling loop ran on the unit during run 1 and the EvalTest runs
  (CPU 2.9-4.3 tok/s, zones 85-102 C). Run 6 was quiet: CPU 7.2-9.3 tok/s, HTP0 49-52
  tok/s. Do not compare run-1 timings to run 6.

## Runs

| Run | Device | thinking | ctx / maxTok | Outcome |
| --- | --- | --- | --- | --- |
| 1 `live.log` | CPU | on | 8192 / 2048 | 600 s, 2 calls, 0 files: 2048-token cap cut `write_file` mid-argument, next render failed. |
| 2 `run2.log` | HTP0 | on | 16384 / 8192 | 5 s, 1 call, 0 files: bad `list_files(/workspace)`, then malformed `<tool_call>` spam. |
| 3 `run3.log` | HTP0 | off | 16384 / 8192 | 0.8 s: prose reply, no tool call. |
| 4 `run4.log` | HTP0 | on | 16384 / 8192 | 57 s, 8 calls: rewrote `index.html` with 53-593 B fragments; final 53 B. |
| 5 `run5.log` | HTP0 | on (reasoning kept) | 16384 / 8192 | 61 s, 9 calls: final `index.html` 0 B. |
| 6 `run6.log` | CPU | on | 16384 / 4096 | 488 s, 5 calls, 3 files (3,722 + 1,238 + 551 B), `preview` called. |

What this shows: LFM3 needs thinking on to emit tool calls, and its thinking is verbose
(run 1 drafted the whole page inside it); with `enable_thinking=false` it calls no tools.
A full page write does not fit the app's 1024-token budget. HTP0 output for LFM3 on this
unit was broken in every run, consistent with the flaky HTP0 EvalTest below.

## Quality of the run-6 site

Coverage: chef story (one line on farms/seafood), menu table with dietary tags, hours,
location line + Google Maps link, events note, external reservations link, private dining
form, press-kit link, newsletter form, parking/transit text. Stubbed or confabulated:
`Chef ...`, street address, `example.com` press kit, placeholder OpenTable link, gallery
is the word "(placeholder)", forms just `alert()`, no map embed, no images, no separate
sourcing section. The final reply claims more than the files contain.

UI-Bench judges visual craft by pairwise "would you deliver this to a client?": plain
stacked beige cards, default browser controls, no hero, no imagery, no type scale. It
renders at 1440 and 390 with no overflow or console errors, but it is a wireframe.

## 12-task EvalTest sanity (LFM3 Q4_K_M, v1.2.0)

- HTP0, ctx 4096, maxTokens 1024: **8 / 12** (miss `read_02`, `write_01`, `write_02`,
  `shell_01`; the model misses had `calls=0`, two hit the 1024-token cap). `read_02`
  re-run twice on HTP0: 1 pass, 1 fail — HTP0 is flaky for LFM3 here (htp-v79).
- CPU, same settings, `only=read_02,write_01`: both **pass** (45 s, 81 s).
- The 11 / 12 for LFM3 in `docs/tool-call-eval.md` was CPU on v0.8.0.

## Harness changes in this worktree

- `Message.reasoning`; `Agent` keeps `reply.reasoning`; `Wire` sends it as `reasoning`
  so the template can render prior thinking.
- `Wire.messagesJson` replaces non-object tool-call `arguments` with `"{}"`, so a
  truncated call cannot make `common_chat_templates_apply` throw on the next round.
- `evalShell` made `internal`; `UiBenchTest.kt` + `assets/uibench/26-copperpan.json`.
- `:app:testDebugUnitTest`: 112 tests, 0 failures.

## Files here

`site/` run-6 output; `transcript-cpu.txt` run-6 raw rounds; `shot-desktop-1440.png`,
`shot-mobile-390.png`; `live.log` run 1, `run2.log`-`run6.log`; `eval12.log` (HTP0),
`eval12cpu.log`, `htp0read02.log` (EvalTest).
