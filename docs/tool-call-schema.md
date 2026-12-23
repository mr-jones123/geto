# Tool calls through llama.cpp's chat layer

Geto does not define its own tool-call syntax. Each model's own chat template renders the
tools and its own parser reads the call back, both from llama.cpp's `common` library
(`app/src/main/cpp/geto_jni.cpp`, `agent/Wire.kt`). A model that was trained with a tool
dialect therefore works without per-model prompt text.

## How a turn is rendered

1. `Prompt.system()` (`agent/Prompt.kt`) is a plain system message with the rules; it never
   lists the tools or their syntax.
2. `Wire.messagesJson` / `Wire.toolsJson` (`agent/Wire.kt`) build the OpenAI-shaped JSON:
   messages with `role` (`system`, `user`, `assistant`, `tool` with `tool_call_id` and
   `name`, assistant `tool_calls` with `id`, `type: function`, `function.name`,
   `function.arguments`) and tools as `{type: function, function: {name, description,
   parameters: {type: object, properties, required}}}`.
3. `nativeChatPrompt` calls `common_chat_templates_apply` with
   `use_jinja = true`, `add_generation_prompt = true`, `enable_thinking`,
   `reasoning_format = COMMON_REASONING_FORMAT_AUTO`, `parallel_tool_calls = false`,
   `tool_choice = auto`, and stores the resulting `common_chat_params` (prompt text,
   generation prompt, format, PEG parser arena) in the JNI session.
4. The model generates; `nativeGenerate` records each emitted piece together with its
   **token id** into `Session.last_reply` (`common_chat_input`).
5. `nativeChatParse` calls `common_chat_parse` on that input with
   `parser_params.parser = chat_params.parser` and
   `parser_params.generation_prompt = common_chat_input_tokenize(vocab, generation_prompt)`,
   and returns `{content, reasoning, tool_calls: [{name, arguments, id}]}` to
   `Wire.parseReply`.

## Model dialects observed (llama.cpp v1.2.0)

| Model | Template detection | Call it emits |
| --- | --- | --- |
| Nanbeige4.3-3B | Qwen3-Coder XML (`<tool_call>`, `<function=`, `<parameter=`) | `<tool_call>\n<function=list_files>\n</function>\n</tool_call>`, thinking inside `<think>` |
| LFM3-1.7B | template's own dialect, autoparser | works on the same path |
| Qwen3.5-2B | Qwen3-Coder XML | works on the same path |

All three scored 10-11 of 12 on the 12-task eval before and after the layer landed
(`docs/research/2026-12-23-tool-call-eval-loop.md` and `...-tool-eval-loop.md`).

## The v1.2.0 rule: parse from tokens, not from text

llama.cpp v1.2.0's PEG parsers match special tokens (`<think>`, `<tool_call>`) by **token
id** (`common_peg_token_parser` compares `ctx.tokens[start_pos]` to the token id). Text-only
input (`common_chat_input(text)`) fills every slot with `LLAMA_TOKEN_NULL`, so the
tool-call branch never matches: the whole reply comes back as `content` with zero tool
calls, with no exception thrown. On Nanbeige this turned 10/12 into 1/12 after the v1.2.0
bump.

`common_chat_input_tokenize(vocab, text)` does not repair it for Nanbeige: its SentencePiece
tokenizer (add_space_prefix) makes the pieces differ from the text, so the helper falls back
to a tokenless input. The fix is to record the generated tokens with their ids as they are
emitted (what llama-server's slot does) and parse that; `parser_params.generation_prompt` is
tokenized the same way. Host check against the real GGUF:

```
failing, v1.2.0 text-only input:   PARSED content_len=194 reasoning_len=0 calls=0
passing, v1.2.0 with token ids:    GENPARSE calls=1 content_len=0 reasoning_len=117
                                   CALL list_files [{}]
```

Note also that v0.8.0 tokenized Nanbeige with stray space tokens after special tokens
(980 tokens against 976 in v1.2.0); Hugging Face `LlamaTokenizer` matches v1.2.0. That
changed the token counts but not the prompt text, and was not the cause of the parse
failure.

## Arguments and failures

- `Wire.argsMap(arguments)` turns the JSON arguments into `Map<String, String>`; a non-JSON
  string yields an empty map.
- Unknown tool name: the agent returns `There is no tool called "...". Tools: ...` with
  `ok = false` and keeps going.
- Declined `run_command`: the agent returns "The user declined this command..." as `ok =
  false` and keeps going.
- Tool exceptions become `The tool failed: <message>`.
- A broken reply (no tool call parsed) ends the turn as plain text; `EvalTest` and the
  `GetoEval` line record `calls=0`.

## Limits

- Tool calls are parsed once per generation, not streamed; the UI shows raw streamed tokens
  only while generating.
- The parser is defined by llama.cpp for the model's template; a GGUF whose template has no
  tool support falls back to content-only parsing (no calls).
- One generation is one reply's worth of calls; the agent loop bounds the turn at
  `maxRounds` (12 in the app, 8 in `EvalTest`).
