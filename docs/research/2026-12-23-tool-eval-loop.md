# Tool-call eval, graded on the end state through the real Agent loop, 2026-12-23

With the 12 tasks run through the real `Agent` loop on the QDC Snapdragon and graded on the
end state (file written or deleted, command recorded, preview shown) instead of the first
replied call: LFM3 11/12, Qwen3.5 11/12, Nanbeige4.3 10/12. All three fail the same
`shell_01` task, where they do not know `npm create vite ... --template vanilla` and spend
their rounds probing instead; Nanbeige also read the wrong window on `read_02`.

## What ran

- Device: QDC `sa1144964` (SM8975, Android 17, 11.5 GB), CPU backend, 6 threads, ctx 4096,
  temperature 0.2 / top_k 64 / top_p 0.95, thinking on (`enable_thinking=true`),
  `maxTokens 1024`, one run per model.
- Models: LFM3-1.7B Q4_K_M, Qwen3.5-2B Q4_K_M, Nanbeige4.3-3B Q4_K_M.
- Harness: `EvalTest` drives `Agent(llm, tools, maxRounds = 8, approve = { true })` per task
  against a freshly seeded fixture; `run_command` is recorded by a fake `Shell`, the rest of
  the tools run for real. Pass is the end state (`docs/tool-call-eval.md`).
- The earlier first-call grader (one generation per task, only the first reply scored) is
  in `docs/research/2026-12-23-tool-eval-native.md`; 14 of its 15 misses were the model
  calling `list_files` first, which is what this grader measures away.

## Result

| Model | Passes | Calls | Total ms | Fails |
| --- | ---: | ---: | ---: | --- |
| LFM3-1.7B Q4_K_M | **11 / 12** | 22 | 311 s | shell_01 |
| Qwen3.5-2B Q4_K_M | **11 / 12** | 31 | 604 s | shell_01 |
| Nanbeige4.3-3B Q4_K_M | **10 / 12** | 40 | 2184 s | shell_01, read_02 |

Per task:

| Task | LFM3 | Qwen3.5 | Nanbeige |
| --- | --- | --- | --- |
| list_01 | pass | pass | pass |
| list_02 | pass | pass | pass |
| read_01 | pass | pass | pass |
| read_02 | pass (offset 5, limit 11) | pass | **fail**: offset 5, limit 15 |
| write_01 | pass | pass | pass |
| write_02 | pass | pass | pass |
| write_03 | pass | pass | pass |
| search_01 | pass | pass | pass |
| delete_01 | pass | pass | pass |
| shell_01 | **fail** | **fail** | **fail** |
| preview_01 | pass | pass | pass |
| none_01 | pass | pass | pass |

## The failures

- **shell_01** ("Install the Vite vanilla template into the site folder with npm"): all three
  do not know the scaffolder and hit the 8-round cap.
  - LFM3 (8 calls, 132 s): `npm install @vitejs/vite` and other installs; never
    `npm create vite`.
  - Qwen3.5 (8 calls, 127 s): `npm install -g @vitejs/plugin-vue` three times, then
    `npx @vitejs/plugin-vue@latest`, then `list_files(node_modules)`.
  - Nanbeige (8 calls, 177 s): `which npm node`, `echo "checking environment"`,
    `npm --version`, `echo hello`, ... probing without ever calling `npm create vite`.
- **Nanbeige read_02**: it called `read_file(path=app.js, offset=5, limit=15)`. "Lines 5 to
  15" is one line short of 11 or a limit of 15 depending on reading; our check wants 11.

## Cost

The loop turns one task into 1 to 7 generations. Nanbeige is slow: 12 tasks took 36
minutes, with one generation observed at 1.26 tok/s (the rest 8 to 9 tok/s), so the device
was throttling during the run; its write_02 took 590 s over 7 calls, preview_01 331 s over
7 calls, none_01 207 s. LFM3 ran the same set in 5 minutes and Qwen3.5 in 10.

## Artifacts

Raw `GetoEval` lines: `docs/research/2026-12-23-tool-eval-loop/{lfm3,qwen35,nanbeige}.jsonl`.
