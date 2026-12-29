# Methodology & Evaluation Results

All runtime, memory, and thermal measurements are collected on physical Qualcomm Snapdragon devices via Qualcomm Device Cloud (QDC: SM8650, SM8750, SM8850, SM8975).

## Evaluation Suites
- **On-device Compaction (`SpotlightBenchTest.kt`):** 20 cases (`app/src/androidTest/assets/compaction_cases.json`) combining 14 coding-agent cases from [openspotlight-mini](https://github.com/alfredosdpiii/openspotlight-mini/tree/main) and 6 multi-turn Geto agent memory cases, evaluated on-device at a 250-token fold budget against Head-Tail, BM25, and on-device Generative Summarization.
- **Graded Code & Math Lookahead (`tools/run_paper_evals.py`):** Paired Serial ($M=1$ HVX) vs. Suffix-Gated Lookahead (`w16s3`) on $N=30$ official HumanEval and $N=30$ official GSM8K problems (`tools/datasets/`), with per-problem NPU/CPU thermal zone sampling, system memory tracking, exact token-ID parity, and `pass@1` grading.
- **12-Task Agent Loop Eval:** See [tool-call-eval.md](tool-call-eval.md).

## Committed SM8975 Result Artifacts (`docs/METHODOLOGY/results/`)
| Artifact | Summary |
| --- | --- |
| [compaction_sm8975.json](results/compaction_sm8975.json) / [compaction_sm8975_full.json](results/compaction_sm8975_full.json) | `NativeSpotlight Q4`: **0.9194 ROC-AUC** (0.8848 14-case coding, 1.000 6-case memory), **3,415 ms** (**4.6× faster** than Gen Summary `15,642 ms`), 1,990 MB combined `VmHWM` |
| [humaneval_nb_sm8975_graded_n30.json](results/humaneval_nb_sm8975_graded_n30.json) | `Nanbeige4.3-3B HTP0`: **28/30 (93.3%)** Serial vs **27/30 (90.0%)** `w16s3`, **1.27× median speedup** (93.3% faster), `-0.9 °C` cooler |
| [gsm8k_nb_sm8975_graded_n30.json](results/gsm8k_nb_sm8975_graded_n30.json) | `Nanbeige4.3-3B HTP0`: **22/30 (73.3%)** Serial = **22/30 (73.3%)** `w16s3` (30/30 identical pass/fail), `-0.6 °C` cooler, 0 MB RAM overhead |

## Reproducing
```bash
python3 tools/run_paper_evals.py compaction --port 5037 --tag sm8975 --with-main Nanbeige4.3-3B-Q4_K_M.gguf
python3 tools/run_paper_evals.py humaneval --port 5037 --model Nanbeige4.3-3B-Q4_K_M.gguf --n 30 --max-tokens 384 --tag nb_sm8975_graded
python3 tools/run_paper_evals.py gsm8k --port 5037 --model Nanbeige4.3-3B-Q4_K_M.gguf --n 30 --max-tokens 384 --tag nb_sm8975_graded
```

## Credits
- Attention-highlighting compaction methodology & 14 coding-agent evaluation cases: **[openspotlight-mini](https://github.com/alfredosdpiii/openspotlight-mini/tree/main)**
- Mobile NPU looped-transformer lookahead inspiration: **LoopTransX** (Park et al., arXiv:2612.08874)
