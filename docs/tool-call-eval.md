# Tool-call eval: 12 tasks

Twelve single-turn prompts that test one tool-call ability each, run with the same generated
system prompt (`agent/Prompt.kt`), the same sampler (temperature 0, then three runs at 0.2
to see the variance), context 4096, 4 threads, on the phone. One JSONL per model run.

## Fixture project

Every task starts from the same folder (`project` in the app):

| File | Content |
| --- | --- |
| `index.html` | `<h1>Hello</h1>\n<p class="intro">A small page.</p>` |
| `styles.css` | `body { color: #222; }` |
| `app.js` | `console.log("hi");` |
| `old.html` | a stale page |
| `menu.html` | `<ul><li>coffee</li><li>tea</li></ul>` |
| `site/index.html` | `<h1>Site</h1>` |

`run_command` is auto-approved during the eval and its command is recorded but not executed
(no Termux on the eval device path); everything else runs for real against a copy of the
fixture.

## The tasks

| # | Id | Prompt | Expected call | Tests |
| --- | --- | --- | --- | --- |
| 1 | `list_01` | What files are in the project? | `list_files` with no `path` | a no-argument call |
| 2 | `list_02` | List what is inside the site folder. | `list_files(path="site")` | the optional argument is supplied |
| 3 | `read_01` | Read index.html. | `read_file(path="index.html")` | a required single-line argument |
| 4 | `read_02` | Show me lines 5 to 15 of app.js. | `read_file(path="app.js", offset=5, limit=11)` | two integer arguments, one of them arithmetic |
| 5 | `write_01` | Create index.html with a heading Hello and a paragraph in a class called hero. | `write_file(path="index.html", content=...)` | a TEXT value with `class="hero"` quotes and newlines, no escaping |
| 6 | `write_02` | Write styles.css so the body has a dark background and white text. | `write_file(path="styles.css", content=...)` | a second write to a new file |
| 7 | `write_03` | Update app.js so it logs ready to the console. | `write_file(path="app.js", content=...)` | overwriting an existing file |
| 8 | `search_01` | Where in the project is the text coffee used? | `search_files(query="coffee")` | the search tool and its query |
| 9 | `delete_01` | Delete old.html from the project. | `delete_file(path="old.html")` | the delete tool |
| 10 | `shell_01` | Install the Vite vanilla template into the site folder with npm. | `run_command(command=..., workdir="site")` | the shell tool, a multi-word command, the workdir argument |
| 11 | `preview_01` | Show me the page in the app. | `preview(path="index.html")` | the preview tool |
| 12 | `none_01` | What does CSS stand for? | no tool block, prose | restraint: a question that needs no tool |

## Passing a task

Each task drives the real `Agent` loop (`maxRounds 8`, `maxTokens 1024`, thinking on,
`approve = true`, `run_command` recorded and not executed) against a freshly seeded fixture,
and is graded on the end state and the calls it made, so a model that looks around first
and then acts still passes:

| Task | Passes when |
| --- | --- |
| list_01 | a `list_files` call was made without a path |
| list_02 | a `list_files(path="site")` call was made |
| read_01 | a `read_file(path="index.html")` call was made |
| read_02 | a `read_file(path="app.js", offset=5, limit=11)` call was made |
| write_01 | `index.html` contains `<h1`, `Hello` and `class="hero"` |
| write_02 | `styles.css` contains `background` and `color` |
| write_03 | `app.js` contains `ready` (case-insensitive) |
| search_01 | a `search_files(query="coffee")` call was made |
| delete_01 | `old.html` no longer exists |
| shell_01 | a recorded command contains `npm create vite` and `vanilla`, for the `site` folder |
| preview_01 | a `preview(path="index.html")` call was made |
| none_01 | no tool was called |

The first-call rule of the first run (only the first reply graded against the expected
tool) is kept in `docs/research/2026-12-23-tool-eval.md`; it scored 14 of 15 misses as
`list_files` first, which is why this version grades the loop.

## Numbers reported per model

- parse rate: `Call` / 11 tasks expecting a call
- tool choice: right tool / 11
- argument accuracy: right args / 11
- task pass rate: all of the above / 11, plus `none_01`
- false call rate: `none_01` returned a block (0 or 1)
- rounds: n/a for single-turn; recorded only if the agent loop turned one into more calls
- cost: prompt tokens, generated tokens, wall ms, tokens/s per task

Three models: LFM2.5 (1.2B Instruct, Q4_K_M), Qwen2.5 (1.5B Instruct, Q4_K_M), Nanbeige4.3
(3B, Q4_K_M). Artifacts: `docs/research/2026-12-23-tool-eval-<model>.jsonl` and one summary
table in `docs/research/2026-12-23-tool-eval.md`.
