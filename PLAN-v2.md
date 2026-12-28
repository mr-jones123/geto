# Geto lookahead evaluation plan v2

**Decision: keep plain greedy decoding as the default.** Reopen performance testing only for variants that reproduce the same token IDs, files and tool effects. The primary metric is **successful coding tasks per hour within a fixed memory and thermal budget**. Divide passed tasks by total elapsed suite hours, including failed attempts and timeouts. Freeze task order, timeout, device limits and grader before testing. Never trade a correctness regression for speed.

This is the evaluation companion to [PLAN.md](PLAN.md), not a replacement for its implementation phases. All targets below are proposed, not measured results.

## Start with the known failures

The [SM8750 Nanbeige APK probes](docs/research/2026-12-27-lookahead/README.md) used HTP0, greedy decoding, six threads, thinking off and no DFlash. These individual observations define regression cases, not repeatable speedups.

| Probe | Observation | Next decision |
| --- | --- | --- |
| Offline HTML and CSS | Tree and chain saved the same simulated steps at equal row budgets. | Keep the tree offline until it beats the chain on held-out traces. |
| 3,045-token prompt, 32 outputs | Replay at 4 and 8 rows diverged at token 28. Two rows matched once. | Check repeated serial stability first, then retest each width independently. |
| `UiBenchTest#writeTrace` | Eight-row replay diverged at index 152 of round 1 and missed CSS. Serial wrote both files. | Reject the 119.4 s incomplete run as a comparison with the 148.3 s complete run. |
| `UiBenchTest#exhaustedWriteFixture` | Round 1 used 900/900 available tokens after a 15,484-token prompt in a 16,384-token window. It stopped without a partial file or retry. | Preserve this behavior. Do not rerun the exhausted CopperPan configuration. |

## Comparison matrix

Use [LoopTransX §3.2 and Table 2](https://arxiv.org/pdf/2612.08874) as a guide to isolating contributions. This tests lookahead, not the paper’s loop deferral or adaptive scheduler.

| ID | Source | Shape | Eligibility |
| --- | --- | --- | --- |
| A | None | Serial, one row | Required control, capture off |
| B | Replay | Chain | First candidate |
| C | Replay | Tree | Only after B passes and tree saves more offline steps |
| D | Historical intermediate top-k | Chain | Require a capture-only serial control identical to A |
| E | Replay + intermediate top-k | Chain | Same capture gate as D |
| F | Replay + intermediate top-k | Tree | Requires C and E |

Compare A/B for replay, B/C and E/F for branching, B/D/E for source selection. Hold total query rows including the root constant across draft variants. Include capture cost in D–F. Never substitute final logits for intermediate predictions. Mark unsupported combinations N/A.

## Run in this order

Each stage produces evidence for the next. Stop a failing variant, not the entire evaluation. Use a development split to select settings and a disjoint, frozen test split for final numbers.

### 1. Offline opportunity — L1 and L5

- [ ] Capture token IDs from the APK. Use `tools/replay_probe.py` for replay. For prediction modes require timestamped intermediate records and a compatible probe. Never use future tokens to choose candidates.
- [ ] Cover HTML, CSS, JavaScript, Kotlin, JSON tool calls, code editing, math and conversation. Separate successful writes from retries and reasoning. Sweep 2, 4, 8, 16 and 32 rows where supported.
- [ ] Report accepted drafts / proposed drafts, committed tokens / verification, simulated steps saved, rows spent, unused drafts, source overlap, table bytes and lookup/tree time. Simulated steps are not NPU calls or elapsed speedups.

### 2. Lossless correctness — mandatory before timing

- [ ] Run `UiBenchTest#lookaheadProbe` and `#writeTrace` with greedy explicitly enabled on both sides. Reproduce the short, repetitive, long and live cases above. If serial repeats differ, stop and resolve control instability.
- [ ] Exercise zero, partial and full matches, correction and bonus tokens, EOS, context boundaries, cancellation/restart and sibling isolation. Verify the next several tokens after rollback. Test capture alone before proposals from D–F.
- [ ] Require exact IDs, byte-identical files, identical tool arguments, order and side effects. Save the first differing position, prefix, logits if available, batch shape and cache actions. Reject any mismatch. Target at least 100,000 checked output tokens per finalist across context lengths; finite agreement is evidence, not a proof.

### 3. Device inference — separate prefill from decode

- [ ] Start with Nanbeige4.3-3B Q4 on HTP0. Screen widths first, then sweep occupied contexts of 512, 1K, 2K, 4K, 8K and 12K with 256, 512 and 1,024 generated tokens where they fit. Sweep intermediate k = 1, 2, 4, 8 only for eligible variants. Skip unsafe or unsupported settings, including the previously crashing 24,576-token window.
- [ ] Expand finalists to CPU and optionally OpenCL. Test replay on LFM3-1.7B and Qwen3.5-2B/4B Q4 with independent serial controls. Consider Ouro-1.4B only if supported. Do not assume ordinary hidden layers are loop predictions.
- [ ] Record prefill tokens/s, first-token latency, reused prompt length, decode tokens/s, ms per committed token, verification latency, host scheduling, LM head, rollback, cache resets and peak memory. Count actual NPU calls only if independently instrumented. Reject variants that cannot beat serial cost per committed token.

### 4. Geto tool use — `EvalTest`

- [ ] Run the full 12-task suite through the installed APK. Require all 12 unique IDs from continuously streamed logcat and inspect instrumentation output for failures. Never patch a suite score with isolated retries.
- [ ] Compare per-task success, valid calls, malformed arguments, redundant calls, recovery, wasted tokens and elapsed time. A matching total with a different failed task is not parity.

### 5. CopperPan Bistro — `UiBenchTest#run`

- [ ] Establish a fitting serial control with identical context management on both sides. Require all expected files, working preview, no uncaught browser errors and functional interactions. Inspect output rather than trusting the final reply. Report time to first valid file, first functional preview and completed task separately.
- [ ] If context runs out, stop. Record round, prompt length, context capacity, remaining budget, emitted tokens and truncation error. A redesigned task is a new matched pair. Never mix a partial write probe with full-task results.

### 6. Sustained heat, memory and energy

- [ ] Run fixed-length repeated prompts with state reset, then growing-context generation separately. Record initial throughput and checkpoints at 1, 5, 10, 20 and 30 minutes where safe. Stop at device safety limits or context capacity. Do not infer throttling solely from rising temperatures.
- [ ] Sample thermal zones, Android thermal status, available CPU/DSP clocks, app RSS/PSS/HWM, DSP allocations and system available memory. Report virtual allocations separately from physical use. Check telemetry availability first. Report joules per committed token and per completed task only with validated energy readings; otherwise mark unavailable.

### 7. Standard benchmarks

- [ ] Start with fixed subsets of HumanEval+, MBPP+, GSM8K and MATH-500. Add BFCL and IFEval for tools and instructions. Later consider MultiPL-E, LiveCodeBench and RepoBench for multilingual, recent and repository-level coding.
- [ ] Pin dataset versions, sample IDs, templates, decoding limits and graders. Run generated code in isolation. Report task-specific scores and elapsed time on identical inputs. Label subsets and timeouts. Lossless greedy acceleration should preserve scores, not improve them. Sampled decoding requires a separate protocol.

### 8. Expanded coding-agent suite

- [ ] Start with a restaurant, dashboard, storefront, portfolio and interactive utility. Expand to all 20 website prompts only after the five pass the harness checks. Grade functional requirements, not visual taste.
- [ ] Add ten deterministic fixtures: calculator, broken JS function, dark mode, validation, search/filtering, duplicate-component refactor, three-file bug, local persistence, Kanban board and extending an app without breaking its tests. Freeze starting repositories and executable acceptance checks. Restore a clean workspace before every run.

## Protocol and evidence

- **Setup:** on a fresh device install APKs first, then verify app-owned writable storage and model hashes. Record device, DSP, OS, revision, APK and native library hashes. Keep shell inference, transport canary and installed-app generation separate. For native hardware tests verify fixture hashes and same-build host and both DSP skeletons. Require raw stdout/stderr, zero runner exit and explicit PASS.
- **Controls:** pass explicit settings and verify effective backend, mode, width, k, context, threads, thinking and sampler before timing. Exclude mismatches. Use the same device, model, quantization, input IDs, grader and warm/cold policy. No competing profiling. Alternate at least five matched pairs per finalist at comparable starting temperatures. Report median, range and paired differences. Treat unstable or noise-sized gains as inconclusive.
- **Artifacts:** use `tools/bench.py` where supported. Keep a manifest, raw instrumentation, continuous logcat, token traces, file hashes, grader output, telemetry and summary JSON per run. Label missing counters as unavailable. Separate microbenchmarks from agent results.

## Promotion criteria

Speedup = matched serial elapsed time / candidate elapsed time for the same correct work. Set the device-specific safety limits and absolute memory budget before testing. The following are proposed thresholds, not forecasts.

| Metric | Minimum worthwhile | Stretch |
| --- | ---: | ---: |
| Greedy token agreement | 100% | 100% |
| New task failures or changed tool effects | 0 | 0 |
| Decode speedup | 1.25× | 2× |
| End-to-end task speedup | 1.15× | 1.75× |
| Extra peak memory, like-for-like metric | ≤15% | ≤5% |
| Sustained throughput gain | 15% | 50% |
| Energy reduction, if measurable | 10% | 30% |

Publish one row per device, model, variant, context and width: correctness verdict, accepted length, decode rate, task time, tasks/hour, peak memory, peak NPU temperature and energy availability. Link the raw artifacts. **Do not promote on a microbenchmark alone.** If no variant meets the correctness and resource gates with repeatable end-to-end gains, retain serial decoding.
