# Running looped transformers on mobile NPUs: Geto research handoff

**Research question:** Can Nanbeige4.3-3B run a sustained coding session on a phone’s NPU, keep the same greedy decisions as serial decoding, and finish useful work within the phone’s memory and thermal limits?

**Current answer:** Geto has generated tokens and written files on Qualcomm Hexagon through llama.cpp. Our accelerated paths have not demonstrated reliable, lossless end-to-end generation. Keep serial HTP0 as the control. The first unresolved question is why the same target changes its answer when we batch positions or expose an intermediate state.

This is an NPU-first project. Nanbeige’s use on a Mac motivates the move to a phone; it is not a measured Mac baseline. Qwen and LFM already run in our Android app. They are controls for the app and device, not the research subject. Portability through llama.cpp is useful, but it is secondary to making **repeated transformer passes** practical on mobile hardware. We are not claiming the first mobile deployment or trying to beat a paper’s headline speedup.

## Why looped decoding is different

Nanbeige shares 22 physical layers across two passes. Its Q4_K_M file is 2.79 GB, but each token still traverses 44 layer applications. The same layer sees different hidden states on each pass. Its weights can be reused; its attention history cannot be shared indiscriminately.

```text
                         same 22 sets of weights
                         ┌─────────┴─────────┐
                         ▼                   ▼
token at position t → pass 1 ── hidden ──► pass 2 → final LM head → next token
                         ↕                   ↕
                   KV[1, layer, t]     KV[2, layer, t]
                         │
                         └─ optional intermediate prediction: a guess, not a commit
```

The practical difficulty is moving weights and preparing the right key/value (KV) cache repeatedly for one new token. A small file does not imply a cheap decode. The reference for tackling this is Park et al., [*LoopTransX: Lossless Acceleration of Looped Transformer Decoding on Mobile NPUs*](https://arxiv.org/abs/2612.08874). The paper already demonstrates this on phones. Geto asks what transfers to **a two-pass model, a different quantization and runtime, and a real multi-turn Android agent**.

## The paper’s central result: which rows share a cache matters

Qualcomm’s Hexagon Matrix eXtensions (HMX) perform matrix operations in 32 × 32 tiles on the studied hardware. A single query uses just 1 of 32 input rows. The other rows can process candidate positions against the same weights. But each distinct loop depth needs its own KV data transferred into fast local memory (VTCM) and repacked by Hexagon Vector eXtensions (HVX).

```text
Ouro-1.4B, latency per NPU call (paper Fig. 5)       Each character = one query row

 1 row,  1 depth   A...............................    68.8 ms
32 rows, 1 depth   AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA    80.6 ms   +17% vs 1 row
32 rows, 2 depths  AAAAAAAAAAAAAAAABBBBBBBBBBBBBBBB   105.0 ms   +30% vs 32 at 1 depth
32 rows, 4 depths  AAAAAAAABBBBBBBBCCCCCCCCDDDDDDDD   172.2 ms  +114% vs 32 at 1 depth

A–D = different loop caches. Row allocations illustrate grouping, not measured splits.
```

**Maximize useful rows that share weights and KV preparation, not occupancy alone.** Filling a tile at one depth was relatively cheap. Mixing four depths more than doubled latency at the same row count. These are the paper’s measurements, not Geto timings. A requested llama.cpp batch width is not a measured HMX occupancy, and one `llama_decode()` need not equal one NPU call.

### M1. The Lookahead Table supplies rows without serial drafting

[Section 3.2 and Figure 7](https://arxiv.org/pdf/2612.08874#page=5) answer an apparent contradiction: how do you batch future tokens before knowing the next one? Retrieve guesses from contexts already seen. The table is keyed by suffixes of **token IDs** and has two sources:

| Source | What is stored | Why it matters |
| --- | --- | --- |
| Replay | What followed a context in the prompt or verified output | Repeated markup and tool syntax need no extra model pass. |
| Mid-loop | Top-k predictions and ranks from earlier intermediate passes | A token that lost previously may be useful when the context recurs. |

Find the longest matching suffix independently for each source. Append each guess to its hypothetical path and look up the next continuation. Shared prefixes occupy one node. Estimate hit rate `r = (hits + 1) / (trials + 2)` by source and matched length, and additionally by rank for mid-loop predictions. Score a child as `parent score × r`. Expand the highest-scoring frontier node across all paths until the draft budget is exhausted.

```text
Illustrative lookup, not measured tokenization or probabilities

last committed token (score 1)
 ├─ the   0.80  [replay]   ─┬─ mat   0.80 × 0.80 = 0.64
 │                           └─ roof  0.80 × 0.70 = 0.56
 └─ a     0.70  [mid-loop]

With three draft slots: choose “the”, then “a”, then “mat”.
The “mat” row sees “the” but never its sibling “a”.
```

The verifier must isolate branches. Only count a prediction trial when verification reaches its parent. Commit the matching path and the target’s correction on a miss. Never send speculative text to a tool. A frequent first-pass miss need not disqualify historical top-k lookup: it measures a different thing.

### M2. Loop alignment lets deferred work share one cache

[Section 3.3](https://arxiv.org/pdf/2612.08874#page=6) uses the probability gap between the top two predictions as a confidence margin. A confident intermediate guess can advance **tentative** decoding while the remaining passes wait. Group deferred positions at the same depth when possible. All final passes still run for accepted tokens; this is not early exit.

```text
Illustrative two-pass schedule, when proposals for the positions are available

                  position t    t+1    t+2
pass 1, KV[1]         A          B      C     → tentative continuation
pass 2, KV[2]         A          X      ×     → keep A, correct B to X, discard C
                                         rebuild any hidden/KV state that depended on B
```

For deeper models, compare adjacent deferred passes and roll back dependent work as soon as a prediction changes. Nanbeige has only one intermediate depth. There is no third pass to avoid through an earlier check. Its main opportunity may be batching positions **within** each pass rather than elaborate depth scheduling.

### M3. The two-axis scheduler decides what fits and when to wait

[Section 3.4 and §4](https://arxiv.org/pdf/2612.08874#page=7) combine two decisions:

1. **Row allocation:** spend spare rows on more draft candidates or on a group of deferred positions? Prefer the group when avoided calls and earlier rollback save more time, after extra KV costs, than the expected value of the displaced guesses.
2. **Loop depth:** use recent disagreement rates and wasted work to decide whether waiting one more pass is cheaper than rollback. Adjust the confidence threshold as the workload changes. For two passes, this reduces largely to whether to defer at all.

The paper’s C++ host selects precompiled Qualcomm AI Runtime (QNN) graph variants with fixed query rows and KV inputs. It uses a separate LM-head graph and consistent position-dependent attention partitioning across variants to limit quantized rounding differences. **QNN alone does not guarantee parity.** That partitioning choice is a concrete lead for Geto, not a proven explanation for our failures.

## What the paper established, and what remains open

The paper used W8A16 weights/activations and 16-bit KV on Galaxy S26 Ultra and Xiaomi 15 Ultra. Its four workloads were GSM8K, MATH500, HumanEval+ and MBPP+. The following [Table 2 ablation](https://arxiv.org/pdf/2612.08874#page=9) is for the Galaxy, relative to each model’s vanilla decoder.

| Mechanism | Ouro-1.4B, 4 loops | Huginn-3.5B, 8 loops | Raven-OLMo-1.35B, 32 loops |
| --- | ---: | ---: | ---: |
| M1: multi-token lookahead | 2.45× | 5.46× | 3.74× |
| M2: loop alignment | 2.03× | 1.62× | 1.31× |
| M1 + M2 | 3.64× | 5.32× | 4.95× |
| M1 + M2 + M3 | 3.84× | 5.80× | 5.48× |

Across the paper’s overall comparisons, speedup was 3.30–5.72× with identical token sequences. HMX input-row utilization rose from about 3% to 60–71%; NPU calls per accepted token fell 82.5–86.3%. Peak DRAM rose 6.2% (850 MiB, including 740 MiB of extra graphs); decoding energy fell 70–73%. The context sweep stopped at 3K because 4K exceeded available memory. None of these numbers is a forecast for Geto. In particular, **M1 includes more than replay alone**, and M1 + M2 was slightly worse than M1 on Huginn.

## Where Geto fits

```text
                            Geto Android coding agent
                         prompt → tools → files → preview
                                      │
                    ┌─────────────────┴──────────────────┐
                    ▼                                    ▼
        Existing APK: JNI → llama.cpp         Proposed opt-in native backend
        GGUF → ggml-hexagon → HTP0           C → FastRPC → DSP kernels
        real agent runs; replay probes        shell inference demonstrated
                    │                                    │
                    └────────── Qualcomm Hexagon ────────┘

        LoopTransX / QNN = design reference, not a Geto dependency
```

**Do not conflate the two Geto paths.** The existing APK can generate on HTP0. The independent native engine has separate gates: shell inference, APK transport canary, and generation in the installed Geto APK. Only loading the opt-in native backend and generating tokens there proves the last gate. The [native handoff](../../geto/docs/research/native-mobile-inference/handoff.md) is background only. Its BF16 first-score timings are not GGUF decode throughput.

### What our measurements say

| Observation | Interpretation |
| --- | --- |
| [DFlash2, SM8975](research/2026-12-24-adreno-gpu/summary.txt): CPU 11.82 → 16.89 tok/s, HTP0 20.40 → 9.28. The NPU accepted 53/596 proposals vs CPU 151/300. | A separate learned draft is a comparison, not LoopTransX. NPU verification was cheaper per step (112 vs 126 ms), but required about 100 vs 51 steps for 128 tokens. These short runs used different plain/speculative sampling settings. |
| [Earlier CPU-pinned draft](research/README.md): HTP0 target accepted 148/316 (46.8%), yet throughput fell from 15.85 to 13.53 tok/s. | Better acceptance did not cover drafting and feature processing. Different sessions prevent attributing the 9% result to draft placement alone. |
| [Native reference probe](../../geto/docs/research/native-mobile-inference/phase-2.md): first-pass top-1 matched final top-1 at 3/8 positions. | Too small to judge top-k recall or the utility of historical guesses. Pass-indexed KV already exists in the native path. |
| SM8750 V2 replay: at eight rows the simulator saved 338/768 HTML steps and 340/750 CSS steps. | About 44–45% fewer simulated steps, not hardware calls. One replay continuation per suffix makes a replay-only tree a chain by construction. |
| SM8750 serial was stable on three repeats per probe. Four- and eight-row replay diverged at index 28 on the 3,045-token prompt. Capture alone changed `13241` to `43567` there. | Exact greedy verification failed even before testing the full scheduler. Separate capture, graph shape and state-restoration effects. |
| Live write: serial wrote HTML and CSS in 148.3 s; replay diverged at index 152 of round one and stopped after HTML in 119.4 s. | An incomplete run is not a speedup. V2 stopped before the wider evaluation. |

A separate plain CopperPan run on SM8750 produced 17,272 tokens in 54m 20s. Decode fell from 11.17 to 3.91 tok/s as context grew and the NPU sensor reached 107.2°C. Heat and context effects were not isolated. Rounds 7–10 had roughly 15.4K prompt tokens in a 16,384-token window. JS writes truncated at 965, 903, 853 and 803 tokens (`write_file needs a path`). **Do not repeat an exhausted configuration.** Those 902 seconds of failed work are an agent limitation, not a kernel benchmark.

## Where the evidence lives

Keep all lookahead code, research notes, benchmarks and run artifacts in **`geto-lookahead` (`lookahead-replay`)**. Run commands from this worktree. The separate `native-mobile-inference` checkout is reserved for the native C engine; treat it as read-only reference material. Some reports and probes are untracked; a checkout of base `3300838` alone will not contain them. Preserve local edits. When transferring to another machine, include the reports and raw artifacts separately.

| Checkout | Read first | Code to inspect |
| --- | --- | --- |
| `../geto` · `native-mobile-inference` | [Native progress](../../geto/docs/research/native-mobile-inference/phase-2.md), [experiment log](../../geto/docs/research/native-mobile-inference/experiments.tsv), [APK benchmarks](research/README.md) | `tools/native-inference/hexagon-decode/`, `app/src/main/cpp/geto_jni.cpp` |
| `geto-lookahead` (here) · `lookahead-replay` | [Plan](../PLAN.md), [evaluation plan](../PLAN-v2.md), then [V2 report](research/2026-12-27-lookahead-v2/README.md), `manifest.json`, `raw/` | `tools/replay_probe.py` (`LookaheadTable`), `geto_jni.cpp` (`lookaheadOneStep`, `applyVerifiedState`), `UiBenchTest.kt`, `tools/bench.py` |
| `../geto-ui-bench` · `ui-bench` | `docs/research/2026-12-27-uibench-lfm3/README.md` and transcripts | `UiBenchTest.kt` and the CopperPan task asset |

## What the next agent should resolve

1. **Isolate the first divergence.** Freeze model, prompt IDs, positions, quantization, seed and greedy settings. Feed identical prefixes to serial and batched HTP0, then repeat on CPU against its own serial baseline. Run capture-only before proposing anything. Compare layer outputs, KV and top-two logit margins at the earliest difference. Do not assume DFlash2 rejection and replay divergence share a cause.
2. **Count real work.** Separate lookup, target batches, serial fallbacks, bonus-token decodes, rollback, prefill and DSP submissions. At width two, 11/11 verified drafts matched on the 2,035-token probe yet both paths achieved 11.03 tok/s. The verifier decodes a bonus/correction separately. Test carrying it as the next batch’s pending input only after state parity is established.
3. **Test the paper’s hardware hypothesis.** Sweep 1/2/4/8/16/32 rows where supported with fixed weights and occupied contexts. Compare same-depth vs mixed-depth work at equal rows. Measure weight traffic, KV transfer, HVX preparation and HMX occupancy where counters exist. Report unavailable counters as unknown. Use QNN as a possible controlled reference, not a prerequisite for Geto.
4. **Test genuine branching offline.** Keep several historical continuations per suffix and compare best-first trees against chains at equal total rows. Only add intermediate predictions after capture itself preserves outputs. Only schedule deferred work if measured savings exceed KV and rollback costs.
5. **Return to the installed app.** Require identical greedy IDs, file bytes and tool effects before timing finalists. Alternate at least five matched pairs on the same device with comparable starting temperatures. Report time to first token, sustained committed tokens/s, peak memory and successful coding tasks per hour under fixed thermal limits. Keep short probes separate from whole tasks. QDC battery readings near idle cannot establish energy savings.

Before physical tests, verify device/DSP architecture, model and fixture hashes, and a matched host and both DSP skeletons for native runs. Save unfiltered logs, runner exit status and explicit PASS. For APK runs verify app storage ownership and effective settings, capture continuous logcat and check instrumentation failures. Never count partial retries as a full evaluation.
