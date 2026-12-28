# Geto: verify several likely next tokens in one batch

**Try a single replay chain first.** HTML and CSS repeat markup already in the request. Copy likely continuations from that history and let the target model check them together. No draft model or training is needed. Keep plain decoding as the default. Stop if verification and state restoration cost more than the serial steps they replace.

## Landing order and ownership

Proposed PRs, not open changes. Use `ui-bench` (`3300838`) as the integration base because it contains the CopperPan harness. Paths below use unique filenames within the repo; new files have full paths.

| ID | Start from | One change | Files in scope |
| --- | --- | --- | --- |
| L1 | Base, independent | Measure replay opportunity offline | `tools/replay_probe.py`, `tools/test_replay_probe.py` |
| L2 | Base, independent | Stop exhausted writes | `Agent.kt`, `AgentTest.kt`, `UiBenchTest.kt` |
| L3 | L1 + L2 | Verify one replay chain in the APK | `geto_jni.cpp`, `NativeLlama.kt`, `UiBenchTest.kt`, `tools/bench.py` |
| L4 | L3, optional | Verify a branching tree | Same as L3 plus `tools/replay_probe.py` |
| L5 | L3, independent of L4 | Compare replay, prediction and hybrid tables | Same as L3 plus `tools/replay_probe.py`, `tools/test_replay_probe.py` |

Land L1 and L2 before L3. L2 changes user-visible failure behavior and needs operator review before merge. Keep L3–L5 opt-in for instrumentation only. Any change to the default interaction needs separate review.

## Why start here?

[Geto’s CopperPan report](docs/research/2026-12-27-uibench-lfm3/README.md) records individual APK runs on `sa1152459` (SM8750). These observations are not controlled speed comparisons.

- **Useful work:** Nanbeige Q4 on HTP0 spent 908 s writing HTML and 1,436 s writing CSS. Decode fell from 11.17 to 3.91 tokens/s across rounds as context and temperature rose. The NPU peaked at 107.2°C. That does not distinguish throttling from context cost.
- **Failed work:** rounds 7–10 began with roughly 15.4k tokens in a 16,384-token window. JS writes truncated at 965, 903, 853 and 803 generated tokens (`write_file needs a path`). Those 902 s produced no JS or preview. Do not replay that exhausted configuration.
- **Duplicate work:** LFM3 drafted HTML in reasoning and again in a tool call that hit 2,048 tokens. In a separate successful CPU run, 99 of 488 seconds went to first-token waits. Lookahead fixes neither verbosity nor prefill. Test concise reasoning and log prefix reuse separately. Plain HTP0 writes were unreliable, so do not use LFM3 as the first correctness control.

[LoopTransX §3.2, Table 2](https://arxiv.org/pdf/2612.08874) reports 2.45–5.46× for lookahead **including intermediate-loop candidates and a tree**. The authors used QNN and models with 4–32 loops. Nanbeige has two. Its earlier host probe found pass-one top-1 agreement at just 3 of 8 positions, too little evidence to justify a scheduler. L5 tests whether historical top-k predictions help even when the first guess was wrong. Loop deferral and a QNN port remain out of scope. A llama.cpp batch is not necessarily one NPU call.

## Lookahead Table — what to store and how to choose drafts

Use one bounded table per request. Key entries by token-ID suffix, not decoded strings. L1–L4 use replay only. L5 adds a second source without changing the verifier.

| Mode | What a past context contributes |
| --- | --- |
| Replay-only | The token that actually followed it in the rendered prompt or committed output. |
| Prediction-only | The top-k next-token IDs and ranks from Nanbeige’s first pass at that context, including alternatives the final pass did not select. No draft model. |
| Hybrid | Both sources. Match the longest available suffix **independently for each source** so a long replay match cannot hide a shorter prediction match. |

1. **Learn only from the past.** Publish predictions only for verified contexts and only after the original step. Never index rejected branches. A previously unselected prediction is a candidate for a later occurrence, never permission to commit it.
2. **Estimate hit rates.** Keep counts by source and matched suffix length, splitting prediction counts by top-k rank as well. Use `r = (hits + 1) / (trials + 2)`. Count a trial only when verification reaches the candidate’s parent. A hit means the target chose that token. Unreached descendants are not misses.
3. **Spend the row budget.** Start at the last committed token with score 1. Score each child as `parent_score × r`. For a chain, follow the best child. For a tree, repeatedly pop the highest-scoring candidate across all paths, add it, and look up continuations of that extended path. Stop when the frontier is empty or the root plus all unique nodes fill the budget.
4. **Handle overlap deterministically.** For Geto, merge identical children under the same parent, keep both source labels, use the higher score rather than adding correlated probabilities, and break ties by token ID then path. Charge one row and update each contributing bucket once. This is a proposed implementation choice, not a result from the paper.

## Evidence required for every PR

Record the unmodified trunk revision and baseline before each change. If trunk lacks the harness, apply the same harness to both sides and record that difference. For dependent PRs also measure the immediate parent with replay disabled. Use the same device, model hash, prompt, greedy settings, backend, context and output limits. Verify effective settings in logs. Alternate at least five matched pairs at comparable starting temperatures without competing jobs. Report median and range. Overlapping noise means inconclusive, not a win.

Save raw instrumentation output, continuous logcat, token IDs, tool results, timings, peak memory, thermal zones and available clock readings. Check instrumentation failures and inspect the files and preview. Separate fixed-context probes from agent runs. A shell or transport pass never proves APK generation. All thresholds below are proposed decision rules, not measured gains.

## L1 — Is there enough repetition?

- [ ] **Scope:** use the L1 files above. Compare serial, chain and tree on HTML and CSS separately at 2, 4, 8 and 16 total rows, including the root.
- [ ] **Unit:** index only the current rendered prompt and committed token IDs. Match the longest suffix to an earlier continuation. Changing unseen tokens must not change current guesses. Require exact reconstruction on misses, partial matches and EOS.
- [ ] **Live:** capture successful `UiBenchTest` writes from the installed APK. Replay saved IDs; label retokenized files as proxies. Keep failures out of useful-write totals.
- [ ] **Performance:** compare simulated verification steps with serial one-token steps on the same trace. Report rows spent and accepted drafts. Stop if neither file saves any steps. This measures opportunity, not seconds.

## L2 — Stop retrying a write that cannot fit

- [ ] **Scope:** use the independent L2 files. Detect exhausted output space before retrying. Report the round, prompt size, remaining budget and truncation instead of repeating the same action.
- [ ] **Unit:** distinguish a context-limited write from an unrelated malformed argument. Preserve valid writes at the boundary.
- [ ] **Live:** drive a bounded `UiBenchTest` fixture with a deliberately oversized write. Require an explicit failure, no partial file and no identical retry. Verify a fitting control still writes and previews.
- [ ] **Performance:** use the historical four failed attempts as evidence, not a timed control. Fail on any repeated exhausted attempt or more than 5% median wall-time regression on fitting controls. Get operator approval for the failure message.

## L3 — Does a chain save time on HTP0?

- [ ] **Scope:** after L1 and L2, use the L3 files. Start with Nanbeige, thinking off, no DFlash. Check guesses in a causal batch against greedy logits from the preceding position. Commit the matching prefix and correction, or a bonus token on a full match if budget permits. Never stream rejected text or execute an unverified tool.
- [ ] **Unit:** compare serial tokens and subsequent state after zero, partial and full matches, cancellation, EOS and tool boundaries. If suffix removal fails, restore a known-good state before returning to plain decode. `geto_jni.cpp` already handles hybrid cache cuts that require full prefill; count that cost.
- [ ] **Live:** run the installed Geto APK on a fitting CopperPan control. Require identical token IDs, file contents and tool effects. If only isolated writes finish, report only write latency, not task completion.
- [ ] **Performance:** time lookup, batch, logits and rollback together at short and long contexts. Stop if cost per committed token is not below serial, or if median time to valid writes does not improve. Report cumulative first-token time and full-task time separately.

## L4 — Are branches worth their cost?

- [ ] **Scope:** only after L3 passes and L1 shows fewer steps for trees at equal row budgets. Use the best-first expansion below with replay candidates only. Share prefixes, never sibling state.
- [ ] **Unit:** perturb one sibling and confirm other logits do not change. Require branch-specific attention, positions and KV isolation. A flat causal batch is insufficient.
- [ ] **Live:** repeat the L3 APK scenario; require serial-equivalent tokens and tool effects, including after branch rejection.
- [ ] **Performance:** compare with the best chain at equal total rows. Keep the chain if the tree saves no median wall time on correct writes or causes any additional failures.

## L5 — Do historical predictions beat replay alone?

- [ ] **Scope:** after L3, use the L5 files to capture first-pass top-k predictions for committed Nanbeige contexts. Confirm the backend can expose intermediate logits without changing final tokens. If not, report the missing capability; do not substitute final logits or infer ranks from saved text.
- [ ] **Unit:** replay timestamped traces with all three modes. Cover unequal match lengths, duplicate candidates, rank-specific counts, unseen contexts, and rejection before a descendant. Changing future predictions must not alter earlier drafts.
- [ ] **Live:** compare plain greedy decoding, replay-only, prediction-only and hybrid in the installed APK. Hold chain shape, row budget and workload fixed. If L4 passes, repeat with trees as a separate comparison. Verify the effective mode and k, identical output IDs and identical tool effects. Disable intermediate capture for plain and replay-only timing.
- [ ] **Performance:** report per-source coverage, accepted drafts, committed tokens per verification, table memory and median valid-write time. Include intermediate LM-head, transfer, lookup and rollback costs. Keep replay alone unless another mode beats both replay and plain decode beyond run variation with zero correctness regressions. Report source gains separately from tree gains; this tests §3.2, not the full Table 2 scheduler.
