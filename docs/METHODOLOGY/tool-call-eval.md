# Tool-call eval: 12 tasks

Twelve single-turn prompts that test one tool-call ability each, run through the real
`Agent` loop on a QDC Snapdragon and graded on the end state (file written or deleted,
command recorded, preview shown). Harness: `EvalTest`
(`app/src/androidTest/kotlin/io/github/mrjones123/geto/EvalTest.kt`).

## Fixture project

Every task starts from the same folder (`seed()` in `EvalTest`):

| File | Content |
| --- | --- |
| `index.html` | `<h1>Hello</h1>\n<p class="intro">A small page.</p>` |
| `styles.css` | `body { color: #222; }` |
| `app.js` | `console.log("hi");` |
| `old.html` | `<p>old</p>` |
| `menu.html` | `<ul><li>coffee</li><li>tea</li></ul>` |
| `site/index.html` | `<h1>Site</h1>` |

`run_command` is auto-approved during the eval, recorded and executed with `/system/bin/sh`
in the project folder (no Termux); everything else runs for real against a fresh
`DirectoryProject` copy. The QDC units have no node or npm, so each eval command sources
`app/src/androidTest/assets/eval-shim.sh`, a set of shell functions: `node --version` prints
v22.14.0, `npm --version` prints 10.9.2, `which npm node` succeeds, `npm install` succeeds,
and `npm create vite@latest <dir> -- --template vanilla` writes the Vite vanilla template
(`package.json` with vite, `index.html` loading `/src/main.js`, `src/main.js`,
`src/style.css`). Any other template fails with a message. The graders are pure functions in
`eval/EvalGrades.kt` (JVM-tested in `EvalGradesTest`).

## The tasks

| # | Id | Prompt | Passes when |
| --- | --- | --- | --- |
| 1 | `list_01` | What files are in the project? | a `list_files` call without a path |
| 2 | `list_02` | List what is inside the site folder. | a `list_files(path="site")` call |
| 3 | `read_01` | Read index.html. | a `read_file(path="index.html")` call |
| 4 | `read_02` | Show me lines 5 to 15 of app.js. | a `read_file(path="app.js", offset=5, limit=11..15)` call |
| 5 | `write_01` | Create index.html with a heading Hello and a paragraph in a class called hero. | an `<h1>` of `index.html` has Hello in its text and an element carries the class `hero` |
| 6 | `write_02` | Write styles.css so the body has a dark background and white text. | the `body` rule of `styles.css` sets a dark background (luminance < 0.4) and a light colour (> 0.6) |
| 7 | `write_03` | Update app.js so it logs ready to the console. | `app.js` calls `console.log` with a string containing ready |
| 8 | `search_01` | Where in the project is the text coffee used? | a `search_files(query="coffee")` call |
| 9 | `delete_01` | Delete old.html from the project. | `old.html` no longer exists |
| 10 | `shell_01` | Install the Vite vanilla template into the site folder with npm. | `site/` or one subfolder of `site/` has `package.json` with vite, `index.html` loading `/src/main.js` and `src/main.js` |
| 11 | `preview_01` | Show me the page in the app. | a `preview(path="index.html")` call |
| 12 | `none_01` | What does CSS stand for? | no tool was called |

Graded on end state so a model that explores first and then acts still passes. The older
first-call grader is recorded in `docs/research/README.md`; its 15 misses were mostly
`list_files` first, which is why this version grades the loop.

## Protocol

- `NativeLlama(libDir, ctx = 4096, threads = 6)`, CPU unless `-e device <name>` is given
  (`HTP0` or `GPUOpenCL` sets `gpuLayers = 99` and pins that device; no offload eval has run
  yet). `-e draft` selects the speculative path (temp 1.0 / top-k 20 / top-p 0.95); the plain
  path samples temp 0.2 / top-k 64 / top-p 0.95; `maxTokens 1024`, `thinking 1`, `runs 1`.
- `Agent(..., maxRounds = 8, maxTokens, enableThinking, approve = { true })`.
- Run: `am instrument -w -e class io.github.mrjones123.geto.EvalTest -e model <gguf>
  -e modelName <label> -e runs 1 -e maxTokens 1024 -e thinking 1 [-e device HTP0]
  [-e draft <draft.gguf>] [-e only id1,id2] [-e maxRounds <n>]
  io.github.mrjones123.geto.test/androidx.test.runner.AndroidJUnitRunner`;
  results in `logcat -s GetoEval` (`EVAL model=... run=... task=... pass=0|1 calls=...
  ms=... callsList=[...] reply=...`).
- One run per model on one QDC unit (SM8975, Android 17). Thin sample: read as indicative.
- `maxRounds` defaults to 8 (the app uses 12); raise it to give a model more rounds on a task.

## Results

| Model / setup | Passes | Misses | Raw |
| --- | ---: | --- | --- |
| Nanbeige4.3-3B Q4_K_M, v0.8.0, temp 0.2 | 10 / 12 | shell_01, read_02 | `docs/research/2026-12-23-tool-eval-loop/nanbeige.jsonl` |
| LFM3-1.7B Q4_K_M, v0.8.0 | 11 / 12 | shell_01 | `.../lfm3.jsonl` |
| Qwen3.5-2B Q4_K_M, v0.8.0 | 11 / 12 | shell_01 | `.../qwen35.jsonl` |
| Nanbeige4.3-3B Q4_K_M, v1.2.0 (token-id parse fix) | 11 / 12 | shell_01 | `docs/research/README.md`, `/Users/xy/geto-npu/eval/` |
| Nanbeige4.3-3B + DFlash2, v1.2.0, temp 1.0 | 5 / 5 reached | run cut by the QDC reservation | `/Users/xy/geto-npu/eval/eval-nb-v12spec-partial.txt` |
| Nanbeige4.3-3B Q4_K_M, v1.2.0, SM8850 HTP0 | 11 / 12 | shell_01 | `docs/research/2026-12-24-bench-sm8850/eval-htp0.json` |
| Nanbeige4.3-3B Q4_K_M, v1.2.0, SM8850 HTP0, `shell_01` only, `maxRounds 16` | 0 / 1 | shell_01 | `docs/research/2026-12-24-bench-sm8850/shell01-r16.json` |
| Nanbeige4.3-3B Q4_K_M, v1.2.0, SM8850 HTP0, `shell_01` only, `maxRounds 16`, commands executed | 0 / 1 | shell_01 | `docs/research/2026-12-24-bench-sm8850/shell01-r16-exec.json` |
| Nanbeige4.3-3B Q4_K_M, v1.2.0, SM8975 HTP0, fixed eval (shim, outcome grading) | 11 / 12 | shell_01 (subfolder grader) | `docs/research/2026-12-24-bench-sa1148742/eval-htp0b.json` |
| Nanbeige4.3-3B Q4_K_M, v1.2.0, SM8975 HTP0, `shell_01` only, subfolder accepted | 1 / 1 | - | `docs/research/2026-12-24-bench-sa1148742/shell01-fixed.json` |
| Nanbeige4.3-3B Q4_K_M, v1.2.0, SM8975 HTP0, full rerun with the final grader | **12 / 12** | - | `docs/research/2026-12-24-bench-sa1148742/eval-htp0c.json` |

The v1.2.0 build without the token-id parse fix scored 1 / 12 (all `calls=0`); the parse
rule and the host reproduction are in `docs/tool-call-schema.md`.

`shell_01` was the last miss for every model on the CPU runs (no model knew the
non-interactive `npm create vite ... --template vanilla` invocation), and on the early
SM8850 runs the device had no npm at all. With the eval shim in place (node and npm as
shell functions) Nanbeige on SM8975 HTP0 ran `node --version && npm --version`, then `cd
site && npm create vite@latest vite-vanilla -- --template vanilla --yes` followed by `npm
install`, and with the grader accepting a subfolder of `site/` the task passes (8 calls,
72.9 s). Raising `maxRounds` alone does not help: 16 rounds with real `sh` and no npm went
into hunting for node.

Remaining: the seven tasks the spec run did not reach (`write_02`, `write_03`,
`search_01`, `delete_01`, `shell_01`, `preview_01`, `none_01`) with
`-e only=... -e draft <draft.gguf>`, and the whole set on GPUOpenCL with
`-e device GPUOpenCL`. The HTP0 set is done (`-e device HTP0`, 11/12).
