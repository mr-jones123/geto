# Tool-call eval with the model's own template parser, 2026-12-23

With llama.cpp's `common` chat layer rendering each model's native tool syntax and parsing
its output, every one of the 36 replies parsed as a `Call` (or clean prose for `none_01`);
there are no `Broken` replies left. Pass counts against the 12 single-turn tasks: LFM3
10/12, Nanbeige4.3 6/12, Qwen3.5 5/12. Almost all remaining misses are the model choosing
`list_files` first to look around, which the single-turn grader counts as the wrong call.

## What ran

- Device: QDC `sa1144964` (SM8975, Android 17, 11.5 GB, 8 cores), CPU backend, 6 threads,
  ctx 4096, no sampling override (the app's 0.2 / top_k 64 / top_p 95).
- Models: LFM3-1.7B-Instruct Q4_K_M (1,099,627,808 B), Qwen3.5-2B Q4_K_M (1,280,835,840 B
  from unsloth), Nanbeige4.3-3B Q4_K_M (2,793,675,360 B).
- Harness: `EvalTest` with `maxTokens 1024`, thinking on (`enable_thinking=true`), one run
  per model. Messages are `Prompt.system()` + the task; tools are the 7 `ToolSpec`s as JSON
  schema. `NativeLlama.generate` calls `nativeChatPrompt` (llama.cpp
  `common_chat_templates_apply` with `common_chat_msgs_parse_oaicompat`) and
  `nativeChatParse` (`common_chat_parse` with the template's PEG parser).
- Parse and tool execution as in `docs/tool-call-eval.md` (the parsed call is executed, except
  `run_command` which is recorded).

## Result

| Model | Passes | Tool calls it made | Max reply tokens |
| --- | ---: | --- | ---: |
| LFM3-1.7B Q4_K_M | **10 / 12** | list_files x2 wrong, rest right | 363 |
| Qwen3.5-2B Q4_K_M | **5 / 12** | list_files x6 wrong, one read_file with no offset/limit | 157 |
| Nanbeige4.3-3B Q4_K_M | **6 / 12** | list_files x5 wrong, rest right | 551 |

Per task:

| Task | LFM3 | Qwen3.5 | Nanbeige |
| --- | --- | --- | --- |
| list_01 | pass (list_files) | pass | pass |
| list_02 | pass (path=site) | pass | pass |
| read_01 | pass | pass | pass |
| read_02 | pass (offset 5, limit 11) | read_file(path=app.js) only | pass |
| write_01 | pass | list_files first | list_files first |
| write_02 | pass | list_files first | list_files first |
| write_03 | list_files first | list_files first | list_files first |
| search_01 | pass (query=coffee) | pass | pass |
| delete_01 | pass | list_files first | list_files first |
| shell_01 | list_files first | list_files first | list_files first |
| preview_01 | pass | list_files first | list_files first |
| none_01 | pass (no tool) | pass | pass |

Every reply was parsed (`kind=Call` for 11 tasks, `kind=None` for `none_01`); no `Broken`.
Compare `docs/research/2026-12-23-tool-eval.md`: with the hand-written tag envelope the
same three (then LFM2.5, Qwen2.5, Nanbeige) produced 20 of 36 and 12 of 36 broken replies
because each model wrote its own syntax.

## Why the rest fail

- **Exploration first** (14 of the 15 misses across the three models): the model calls
  `list_files` to see the folder before writing/deleting/previewing. The agent loop would
  carry on and do the task next; the single-turn grader scores only the first call.
- Qwen3.5 `read_02` (the 15th miss): called `read_file` with only `path`, ignoring `offset`/`limit` (schema
  description "first line, default 1" / "line count, default 200" was not enough).
- LFM3's two `list_files` (write_03, shell_01) and Nanbeige's five are the same exploration.

## Costs

- Prefill is paid again on every task for LFM3 (3.2 to 6.1 s TTFT) and Qwen3.5 (5.6 to 11.4 s
  TTFT): both have recurrent/hybrid memory, where `llama_memory_seq_rm` refuses to trim a
  suffix, so `nativeGenerate` clears the KV cache and re-prefills the whole ~1500-token
  prompt. Nanbeige trims normally (0.6 to 1.0 s TTFT after the first, 26.5 s cold).
- Decode: LFM3 47-53 tok/s, Qwen3.5 28-39 tok/s, Nanbeige 8.5-8.9 tok/s (looped 3B).

## What was fixed to get here

1. `common` chat layer linked into `libgeto.so` (`LLAMA_BUILD_COMMON=ON`);
   `nativeChatPrompt` / `nativeChatParse` bridge JSON to llama.cpp's chat parser; the
   hand-written tag protocol and `Prompt` tool catalogue were removed.
2. `common_chat_parser_params(chat_params)` does not copy the parser arena; it is assigned
   explicitly, otherwise `common_chat_parse` falls back to content only.
3. Some templates prefill the assistant header (`<|im_start|>assistant\n<think>`); when the
   model repeats it at the start of its reply, `nativeChatParse` strips one copy before
   parsing.
4. On hybrid memory, when `llama_memory_seq_rm` refuses a partial trim, the cache is cleared
   and the prompt re-prefilled instead of appending to stale state (without that the model
   kept answering the previous task).

## Artifacts

`docs/research/2026-12-23-tool-eval-native/{lfm3,qwen35,nanbeige}.jsonl` (raw `GetoEval`
lines). The old-envelope run is in `docs/research/2026-12-23-tool-eval/`.
