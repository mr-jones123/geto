# Geto tool-call schema, v1

One wire format a model uses to ask for a tool, the same for every GGUF (LFM, Qwen,
Nanbeige) and independent of each model's chat template or native tool dialect. The app
renders it as plain text in the system prompt and parses it back without special tokens.

## Why not JSON, and not the template's own dialect

- Every model's template has its own tool call syntax (Qwen and Hermes
  `<tool_call>{...}</tool_call>`, LFM its own, Nanbeige its own). Supporting them is one
  prompt and one parser per model, and some templates have none.
- JSON strings need escaping for exactly the argument that matters most: `write_file`'s
  content. A real page has `class="hero"` and newlines; a 3B model inside a JSON string gets
  those wrong (today `Protocol.repair` fixes newlines and trailing commas, not an unescaped
  `"`). Tags carry raw text with no escaping.

## The envelope

A call is one `<tool>` block in the assistant's reply:

```
<tool name="write_file">
<param name="path">index.html</param>
<param name="content">
<!DOCTYPE html>
<html lang="en">
  <body class="hero">Hello</body>
</html>
</param>
</tool>
```

- One `<tool>` block per reply. Nothing else in that reply except whitespace.
- Opening tag: `<tool name="NAME">`. The prompt always shows double quotes; the parser also
  takes single quotes or none and tolerates spaces around `=`.
- Parameters: `<param name="KEY">VALUE</param>`, in any order.
- Value rules:
  - A single-line value is written inline: `<param name="path">index.html</param>`.
  - A multi-line value has one newline after the opening tag dropped and the one newline
    before `</param>` dropped; everything else is kept verbatim. No escaping.
  - A value must not contain the literal `</param>` or `</tool>`.
- A reply with no `<tool` is prose for the user, and the turn ends there.

A tool result goes back to the model as a user-role message:

```
<tool_result name="write_file">
Saved index.html (98 characters).
</tool_result>
```

A failed call carries `ok="false"`:

```
<tool_result name="read_file" ok="false">
There is no file called missing.html.
</tool_result>
```

## The tool catalogue

Tools are declared as typed specs and rendered in one format, so the prompt and the parser
read the same list and a new tool cannot be described differently from how it is checked.

```
Tools. Reply with plain text, or with exactly one <tool> block.
- list_files(path?: string)
    Lists the files and folders in the project folder.
- read_file(path: string, offset?: integer, limit?: integer)
    Reads one text file in the project folder.
- write_file(path: string, content: text)
    Writes a text file in the project folder, creating folders as needed. Replaces the file.
- run_command(command: string, workdir?: string, timeout_seconds?: integer)
    Runs one shell command in Termux, inside the project folder. Needs the user's approval.
- preview(path: string)
    Shows an HTML page of the project in the app. Later saves reload it.
```

In code:

```kotlin
enum class ArgType { LINE, TEXT, INTEGER }

data class ArgSpec(val name: String, val type: ArgType, val required: Boolean, val note: String)

data class ToolSpec(val name: String, val summary: String, val args: List<ArgSpec>)

interface Tool {
    val spec: ToolSpec
    val asks: Boolean get() = false
    suspend fun run(args: Map<String, String>): ToolResult
}

data class ToolCall(val name: String, val args: Map<String, String>)

sealed interface Parsed {
    data class Call(val call: ToolCall) : Parsed
    data class Broken(val reason: String) : Parsed
    data object None : Parsed
}
```

Types are checked by the parser against the spec: `INTEGER` must be digits (optional sign),
required arguments must be present, unknown tool names come back as `Call` and the agent
answers "no tool called X" with the list of names.

## Parser rules

Lenient where it does not change meaning, strict about required arguments.

1. Find the first `<tool` in the reply; if none, `None`.
2. Find the matching `</tool>`. If it is missing, the block runs to the end of the reply.
   A block with no `</tool>` and no `</param>` is `Broken`.
3. Read `name` from the opening tag with or without quotes. Missing name is `Broken`.
4. For every `<param name=...>` find the next `</param>`; an unclosed last param extends to
   `</tool>` (and is still `Broken` if it is a `LINE` or `INTEGER` argument, because those
   must be one line). Trim nothing except the two newlines the rules above drop.
5. Arguments the spec does not name are kept (a tool may ignore them) but a missing required
   argument or a bad type is `Broken` with the reason.
6. Anything outside the first block is ignored.

## Prompt rules (given to every model)

1. Reply in plain text, or with exactly one `<tool name="...">` block and nothing else.
2. Copy argument values verbatim: no escaping, no markdown fences, no extra quotes.
3. One call per reply. Wait for `<tool_result>` before the next call.
4. If the result has `ok="false"`, or the user declined, change the plan instead of
   repeating the same call.
5. Never write `</param>` or `</tool>` inside a value.

## Why this is model-agnostic

- The text is the same for every model; nothing depends on the chat template supporting
  tools. The template only wraps the messages (llama.cpp applies it, `chatMl` is the
  fallback when it is not recognised).
- The tags are plain ASCII and tokenize cleanly in any vocabulary; no special tokens are
  assumed.
- The only model-specific switch left is the sampling settings, which is what the
  measurement below varies.

## Comparing LFM, Qwen and Nanbeige

Same generated system prompt, same tasks, same sampler (temperature 0.2, top_p 0.95,
top_k 64, context 4096, 4 threads), one model at a time on the phone.

- Tasks: 12 fixed prompts covering tool choice, `write_file` with quotes and newlines in
  the content, `run_command` arg shape, `preview` after a write, and one answer with no
  tool.
- Record per task: `Call` / `Broken` / `None`, tool name correct, args exactly correct,
  rounds used, wall time, tokens/s.
- Summary: parse rate, choice accuracy, argument accuracy, average rounds, and whether the
  page task finished.
- Artifacts: one JSONL per run under `docs/research/`, plus a summary table.
