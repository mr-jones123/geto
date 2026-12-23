# DFlash2 speculative decoding for Nanbeige4.3-3B in Geto, 2026-12-23

DFlash2 works in Geto: llama.cpp v1.2.0's `common_speculative` drives a 5-layer 872M-param
draft model beside the looped 3B target. On the QDC SM8975 with the CPU backend, 128 output
tokens on Nanbeige4.3-3B Q4_K_M went from **11.1 to 11.6 tok/s without a draft** to **16.9
tok/s with n_max 3** (about 1.5x) at ~53% draft-token acceptance. Draft sizes above 3 were
slower in the runs taken: the verify pass costs more than the extra accepted tokens return.

## What ran

- Device: QDC `sa1145616` (SM8975, Android 17, 11.5 GB, 8 cores), CPU backend, 6 threads,
  ctx 4096, 128 tokens per run, one run each, model freshly loaded per run.
- Target: `Nanbeige4.3-3B-Q4_K_M.gguf` (2,793,675,360 B); draft:
  `Nanbeige4.3-3B-Dflash2-Q4_K_M.gguf` (513,918,176 B, 5 layers, 872M params, block size 8).
- llama.cpp moved from v0.8.0 to **v1.2.0** (v0.8.0 has no dflash). Native libraries rebuilt
  with `tools/build-android-npu.sh` (common linked in); `geto_jni.cpp` links
  `libllama-common.so` and uses `common_speculative_*`, `common_sampler_*`,
  `llama_process`/`common_batch`.
- Sampler while speculating: temp 1.0, top-k 20, top-p 0.95 (the DFlash2 card's agentic
  setting), rejection sampling against the draft's `result_q`. The non-speculative path
  still uses the app's temp 0.2 / top-k 64 chain.
- Commands: `am instrument -e class io.github.mrjones123.geto.PerfTest -e model <target>
  -e draft <draft> -e devices CPU -e threads 6 -e ctx 4096 -e maxTokens 128 -e runs 1`.

## Numbers

| Draft n_max | Decode tok/s | Drafted / accepted | Notes |
| ---: | ---: | ---: | --- |
| none | 11.39, 11.55, 11.10 | - | three runs on the same unit |
| 7 (temp 0.2) | 10.81 | 316 / 81 | before the draft-KV fix |
| 7 (temp 1.0) | 12.61 | 275 / 87 (32%) | |
| 4 | 14.13 | 167 / 84 (50%) | |
| **3** | **16.92** | 144 / 77 (53%) | 49 verify steps, 2.6 tokens per step |
| 2 | 9.76 | 116 / 69 | taken hot (verify 186 ms/step against 130 at n_max 3); not comparable |

Breakdown at n_max 3 for 128 tokens: draft 0.95 s, target verify 6.35 s, feature inject
0.08 s, sampler accept 0.01 s; TTFT 0.83 s (the prompt re-prefills every turn because the
draft needs target features at every prompt position, so the KV prefix reuse is off in spec
mode).

A cooled A/B on a later QDC unit (`sa1145737`) repeated each cell twice with a 40 s
cooldown before every run (128 tokens, 6 threads, ctx 4096):

| Device | Run | Decode tok/s | TTFT ms | Drafted / accepted |
| --- | --- | ---: | ---: | --- |
| CPU | baseline | 11.67, 11.25 | 780, 740 | - |
| CPU | DFlash2 n_max 3 | **16.21, 18.43** | 839, 927 | 151/76, 136/81 |
| HTP0 | baseline | 15.84, 15.85 | 126, 133 | - |
| HTP0 | DFlash2 n_max 3 | 13.30, 13.76 | 368, 355 | 163/72, 153/76 |

So on the CPU the draft pays: 11.46 -> 17.32 tok/s (+51%). On HTP0 the target alone is
15.85 tok/s and adding the draft costs 14% (13.53 tok/s): the draft is pinned to the CPU,
and the target feature injection into it takes 0.7 to 1.2 s over the run, plus the extra
TTFT (0.36 s against 0.13 s). The fastest cell is CPU + DFlash2 at 17.32 tok/s, ahead of
HTP0 alone at 15.85.

## What changed in the code

- `app/src/main/cpp/llama.cpp` submodule: v0.8.0 -> v1.2.0.
- `geto_jni.cpp`:
  - `nativeLoad` takes a draft path. Target context gets `n_rs_seq = 3` (recurrent-state
    snapshots for rollback). Draft loaded via `common_speculative_init_from_params` with a
    CPU-only, null-terminated device list (`{cpu, nullptr}`) and `n_gpu_layers = 0`, then
    `common_speculative_init` and a `common_sampler` for temp 1.0 / top-k 20 / top-p 0.95.
  - `generate_speculative`: prefills the prompt in batches through `llama_process` with
    `common_speculative_process` after each; per step sets `common_speculative_draft_params`
    (`pos0`, `id_last`, `result`, `result_q`), drafts, verifies `[anchor + drafts]` in one
    target forward, accepts with `common_sampler_sample_and_accept_n_rejection`, trims the
    target KV to the accepted prefix with `llama_memory_seq_rm`, and calls
    `common_speculative_accept`. The draft context's own noise-block KV entries are removed
    before and after drafting, or the target-feature injection at the same positions
    collides with them.
  - A `GetoPerf`/`geto` line reports drafted, accepted, steps and the ms split.
- `NativeLlama.kt`: `draftPath` set before `load()`.
- `PerfTest.kt`: `-e draft <path>` argument.

## What went wrong on the way

- Draft load crashed on GPUOpenCL: `common_params`' default `n_gpu_layers` offloaded the
  draft to the Adreno compiler. Fixed with `n_gpu_layers = 0` and an explicit CPU device
  list; a single-device list must be null-terminated (`{cpu, nullptr}`) or llama reads past
  the vector.
- Acceptance was 4/111 before the draft-context KV cleanup and 53% at n_max 3 after it.

## Not done

- Draft attachment in the Chat UI (only `PerfTest` sets `draftPath`); no picker or HF
  pairing yet.
- A cooled A/B sweep of n_max on a phone; the 16.92 is a single run.
- Speculative decoding against the HTP0 backend (the draft would need its own device choice),
  and the effect on the 12-task eval.
- The sampler config differs between the spec path (1.0 / 20 / 0.95) and the normal path
  (0.2 / 64 / 0.95); decide whether to unify.


## llama.cpp v1.2.0 broke tool-call parsing for Nanbeige, and the fix

After the version bump the 12-task eval fell from 10/12 to 1/12 with `calls=0`: the model
still emitted proper `<tool_call>` XML, but every reply came back as plain content. The
parser code in the JNI had not changed; the difference is inside v1.2.0.

Reproduced on the host against the real GGUF (template and tokenizer in the file):

- Rendered prompt text is identical between v0.8.0 and v1.2.0 (3701 chars for a list_files
  turn with all tools). Tokenization is not: v0.8.0 inserts a stray space token after
  special tokens (`<|im_start|>`, `<think>`, `<tool_call>`), v1.2.0 does not.
  Hugging Face `LlamaTokenizer` (add_prefix_space) gives the v1.2.0 token list, so v1.2.0
  is the correct one.
- v1.2.0's PEG parsers match special tokens (`<think>`, `<tool_call>`) by **token id**, not
  by text: `common_peg_token_parser` fails when the input's token slot is `LLAMA_TOKEN_NULL`.
  Feeding the reply as `common_chat_input(text)` (what the JNI did, and what worked on
  v0.8.0) leaves every slot NULL, so the tool-call branch never matches and the whole
  reply becomes `content`. `common_chat_input_tokenize()` cannot repair it for Nanbeige:
  the SentencePiece prefix space makes the pieces differ from the text, so it falls back to
  a token-less input.

The fix in `nativeChatParse`: record each generated piece with its token id in a
`common_chat_input` (`Session.last_reply`), the way llama-server's slot does, and set
`parser_params.generation_prompt = common_chat_input_tokenize(vocab, generation_prompt)`
so the prefilled `<think>` matches by id too. With that, the same reply parses to
reasoning + `CALL list_files [{}]` on the host; text-only input gave zero calls.

Re-measured on the phone (QDC `sa1146150`, SM8975, build with the fix):

- `nb-v12base` (plain, v1.2.0 + token-id parse): **11/12**, only `shell_01` fails.
  `list_01` and `list_02` were observed passing live but their logcat lines were dropped
  by the ring buffer during the 40-minute run, so the saved file has 10 of 12 lines.
- `nb-v12spec` (DFlash2 attached, temp 1.0 / top-k 20 sampler): the reservation ran out
  partway. The four tasks it reached (`list_01`, `list_02`, `read_01`, `read_02`) all
  passed; each took 5-11 minutes, much slower than base (76-123 s) because the temp 1.0
  sampler makes the model take more rounds (8 calls on `list_01` against 1 for base).
  The remaining eight tasks (`write_01`, `write_02`, `write_03`, `search_01`,
  `delete_01`, `shell_01`, `preview_01`, `none_01`) still need a run with `-e only=...`.
