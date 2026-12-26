# One UI-Bench task through LFM3-1.7B Q4_K_M

**Question:** can quantized LFM3 (and Qwen3.5) do one AfterQuery/ui-bench task well in
Geto?
**Answer:** LFM3-1.7B no: not in the shipped configuration (ctx 4096, maxTokens 1024), and
only a beige wireframe on CPU with ctx 16384 / maxTokens 4096 (`site.tar.gz`). Qwen3.5-2B
on CPU (30 min) produced a 31 KB site; Qwen3.5-4B on HTP0 (15.6 min) produced a 50.6 KB
site that covers every brief item structurally, though with placeholder art, a placeholder
map and an inline reservation modal instead of an external link. Inference-wise Qwen3.5-4B
on HTP0 is the only setup that completes the full loop in a practical time.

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

## Qwen3.5-2B Q4_K_M on the same task (CPU, ctx 16384, maxTokens 4096, thinking on)

Model `unsloth/Qwen3.5-2B-GGUF` Qwen3.5-2B-Q4_K_M.gguf (1,280,835,840 B, sha256
`aaf42c8b…99223`), same harness and prompt, threads 6, maxRounds 10.

- Run `qwen2b/run.log`: 1,797 s (30 min), 6 calls, 3 files — `index.html` 13,407 B,
  `styles.css` 7,854 B, `app.js` 10,185 B; `preview` called; 969-char final reply.
- Rounds: `list_files`, `write_file index.html` (3,441 tok, 6.4 min), `write_file
  styles.css` (2,789 tok, 11 min), `write_file app.js` (2,229 tok, 6 min), `preview`,
  `list_files`, final reply. TTFT grew from 7 s to 97 s per round as the prompt grew
  (hybrid memory re-prefills), decode 4.5-10 tok/s.
- Site: sticky-looking top nav with anchors, hero with two CTAs, About, 3x3 menu cards
  with prices and dietary tags, chef story, gallery, events cards, contact block,
  private dining form, press kit, sourcing (farms/seafood/local), parking/transit cards,
  footer. Renders on 1440 and 390 with no horizontal overflow.
- Defects: gallery references `gallery/1.jpg`-`4.jpg` that were never written (four
  broken images); every action is an `alert()`; reservations and event buttons are
  `href="#"`; "Add to Order" cart and $ prices are invented; palette and layout are a
  generic brown/orange template with no imagery. Still much closer to a website than
  LFM3's output.


## Qwen3.5-4B Q4_K_M on the same task (HTP0, ctx 24576, maxTokens 8192, thinking on)

Model `unsloth/Qwen3.5-4B-GGUF` Qwen3.5-4B-Q4_K_M.gguf (2,740,937,888 B, sha256
`00fe7986…1a4`), same harness and prompt, threads 6, maxRounds 10, plain decode.
Host is SM8750 (Hexagon v79); PerfTest: CPU 1.32 tok/s, HTP0 9.32 tok/s short prompt.
EvalTest sanity on HTP0: `read_02`, `write_01`, `write_02` 3/3 pass.

- Run `qwen4b/run.log`: 936.6 s (15.6 min), 5 calls, 3 files — `index.html` 24,483 B,
  `styles.css` 17,531 B, `app.js` 8,590 B (50.6 KB total).
- Rounds on HTP0 at 13.5-19 tok/s: `list_files` 14.5 s; `write_file index.html` 5,915 tok
  / 331 s; `write_file styles.css` 5,927 tok / 385 s; `write_file app.js` 2,048 tok /
  157 s; `preview` 15 s; final round 285 tok of reasoning and an empty reply.
- First attempt at maxTokens 4096 truncated `write_file` twice (17.9k and 15.1k chars
  generated, arguments lost, `write_file needs a path`); 8192 + ctx 24576 finishes it.
- Site: nav, hero, 3x3 menu cards with prices and dietary tags, chef story with CSS
  portrait placeholder, 6 CSS gallery tiles, 4 event cards, private dining form,
  reservation modal, sourcing (farms/seafood/seasonal/meat), parking/transit cards,
  "Find Us" with map placeholder, hours, newsletter, press kit button, footer. No `<img>`
  tags and no console errors. Sections start at `opacity: 0` and fade in through
  `IntersectionObserver`, so an unscrolled full-page shot looks blank; `shot-*.png` are
  after scrolling. Missing vs the brief: the map is a placeholder box, reservations are
  an inline modal form (not an external link), press kit is an alert.


## Nanbeige4.3-3B Q4_K_M on HTP0: crash, corruption, then two files

Model `Nanbeige/Nanbeige4.3-3B-GGUF` Q4_K_M (2,793,675,360 B, sha256 `13e6af49…67d8`),
plain decode (no DFlash draft), threads 6, ctx 16384, maxTokens 8192.

- **Crash at ctx 24576.** The first launch on HTP0 (ctx 24576) crashed the unit during
  model load; QDC showed the crash-dump screen and the unit came back about 1.5 min later.
  ctx 4096-16384 load and run.
- **Crash corrupted the model file.** After the reboot the file sha256 on disk was
  `abadbe6a…`, not `13e6af49…`. Every run on that file (CPU, HTP0, GPUOpenCL; ctx 4096 and
  16384; thinking on/off; UiBenchTest and EvalTest `list_01`) emitted degenerate
  mixed-language token streams (` user cra wants 创建一个名为 …`). Re-pushed the verified
  file and re-checked the hash on the device before running again. Lesson: after a device
  crash, re-verify model sha256 on the device before trusting any output.
- **Thinking on, ctx 16384.** Rounds 1-3 were quick tool calls (`list_files`, two
  `run_command`s to probe the toolchain). Round 4 then spent the whole 8,192-token budget
  thinking and drafting HTML (1,128 s, 7.27 tok/s, 26,967 chars) and was cut mid-argument
  (`write_file` with no args, 4 rounds later still failing). Killed at ~25 min.
- **Thinking off, ctx 16384, same task.** Rounds 1-4: `list_files`, `list_files(project)`
  (rejected), `run_command(pwd && ls -la)`, `run_command(mkdir -p project)`, 2-4 s each.
  Round 5 wrote `project/index.html` (20,234 chars, 6,781 tok, 908 s, 7.47 tok/s); round 6
  wrote `project/styles.css` (17,143 chars, 6,836 tok, 1,436 s, 4.76 tok/s, throttled).
  Rounds 7-10 tried `write_file` for `app.js` but the prompt had grown to ~15.4k tokens
  (the 20 KB HTML and 17 KB CSS live in the tool-call history), leaving only ~900 tokens
  of the 16,384-token window; every call was cut mid-argument (`write_file needs a path`).
  Ended at maxRounds 10: **3,260 s (54 min), 10 calls, 2 files** (index 20,896 B, CSS
  18,603 B), no `app.js`, no `preview` call, reply "Stopped after 10 rounds without an
  answer."
- **Thermal and memory** (sampler every ~2 s, `nanbeige/samples-thermal-mem.txt`, last
  1,751 s covering rounds 6-10): peak NPU **107.2 C** (median 102.6), CPU **105.7 C**
  (median 89.9), modem 95.7, DDR 94.2 (median 93.4), GPU 90.3, sys 77.5. Decode fell
  11.2 -> 7.5 -> 4.8 -> 3.9 tok/s as the unit throttled. Memory: peak app RSS **270 MB**,
  peak HWM **784 MB**, min MemAvailable **6.28 GB** of 15.5 GB (the weights live in the
  HTP session; the Hexagon backend reserved ~3.35 GB vmem at ctx 16384). Battery telemetry
  on QDC stays at idle level, so energy is not meaningful.
  The earlier thinking-on run sampled a matching window (1,027 s): NPU 107.6, CPU 105.7,
  modem 95.7, DDR 94.2, GPU 89.9, sys 77.0; RSS 261 MB, HWM 779 MB, min avail 6.26 GB.
- **Site quality.** Sections: hero, seasonal menu with dietary tags and filter pills,
  chef story, gallery, events, external reservations block, private dining form,
  newsletter, sourcing note, footer; a serif hero and card grid, clearly the most
  designed-looking of the three models. Two defects: the gallery `<img>` data-URI SVGs
  contain raw `<` / unclosed tags, so the four gallery images are broken, and `app.js`
  was never written (its `<script src="app.js">` 404s; menu filtering and form handlers
  are missing). No map embed (placeholder box), no `preview` call.
- **bench.py now covers UiBenchTest**: it parses the `DONE model=` line and each
  `GEN device=` line (and captures the `GetoUiBench` tag), so a future run gets the full
  four-axis JSON (quality, speed/memory, battery, thermal) in one file. The wrapper job
  for this run was cancelled by an aborted turn, so the numbers above come from the
  sampler file.

## Files here

- LFM3: `site.tar.gz` (run-6 output), `transcript-cpu.txt`, `shot-desktop-1440.png`,
  `shot-mobile-390.png`, `live.log`, `run2.log`-`run6.log`.
- Qwen3.5-2B: `qwen2b/site.tar.gz`, `qwen2b/transcript.txt`, `qwen2b/run.log`,
  `qwen2b/shot-desktop-1440.png`, `qwen2b/shot-mobile-390.png`.
- Qwen3.5-4B: `qwen4b/site.tar.gz`, `qwen4b/transcript.txt`, `qwen4b/run.log`,
  `qwen4b/shot-desktop-1440.png`, `qwen4b/shot-mobile-390.png`.
- Nanbeige4.3-3B: `nanbeige/site.tar.gz`, `nanbeige/transcript.txt`, `nanbeige/run.log`,
  `nanbeige/shot-desktop-1440.png`, `nanbeige/shot-mobile-390.png`,
  `nanbeige/samples-thermal-mem.txt`.
- EvalTest: `eval12.log` (LFM3 HTP0), `eval12cpu.log`, `htp0read02.log`.
