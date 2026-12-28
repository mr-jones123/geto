# Benchmark report

Device: SM8850 | 16 | MemTotal:       23760480 kB

## Model quality

| run | class | quality |
| --- | --- | --- |
| nb-write-ser | UiBenchTest#writeTrace | n/a |
| nb-write-w16s3 | UiBenchTest#writeTrace | n/a |
| ouro-site-ser | UiBenchTest#lookaheadProbe | n/a |
| ouro-site-w16s3 | UiBenchTest#lookaheadProbe | n/a |

## Speed and memory

| run | speed | memory |
| --- | --- | --- |
| nb-write-ser | 2 gens, 1536 tok, 12.83 tok/s median, TTFT 131-375 ms, 123.3 s | peak RSS 391.7 MB, HWM 791.5 MB, free 19344.5 MB |
| nb-write-w16s3 | 2 gens, 1536 tok, 15.04 tok/s median, TTFT 321-483 ms, 113.6 s | peak RSS 366.4 MB, HWM 791.6 MB, free 19239.4 MB |
| ouro-site-ser | 1 gens, 473 tok, 10.99 tok/s median, TTFT 129-129 ms, 43.1 s | peak RSS 287.7 MB, HWM 382.6 MB, free 19199.9 MB |
| ouro-site-w16s3 | 1 gens, 471 tok, 13.00 tok/s median, TTFT 213-213 ms, 36.4 s | peak RSS 277.1 MB, HWM 380.2 MB, free 19168.6 MB |

## Battery and energy

| run | duration s | battery |
| --- | ---: | --- |
| nb-write-ser | 130.1 | 0.03 W mean, 4.38 J, 1.22 mWh, charge 0.0 mAh |
| nb-write-w16s3 | 118.1 | 0.03 W mean, 3.58 J, 1.0 mWh, charge 0.0 mAh |
| ouro-site-ser | 47.6 | 0.03 W mean, 1.28 J, 0.36 mWh, charge 0.0 mAh |
| ouro-site-w16s3 | 40.7 | 0.04 W mean, 1.68 J, 0.47 mWh, charge 0.0 mAh |

## Thermal behavior

| run | peak | top zones |
| --- | ---: | --- |
| nb-write-ser | 94.6 C | npu 94.6, modem 77.1, cpu 72.5, gpu 68.7 |
| nb-write-w16s3 | 102.3 C | npu 102.3, cpu 100.0, modem 95.3, ddr 78.4 |
| ouro-site-ser | 101.6 C | cpu 101.6, modem 93.8, npu 92.3, other 80.2 |
| ouro-site-w16s3 | 98.4 C | npu 98.4, cpu 96.9, modem 94.6, other 80.2 |

## Lookahead replay

| run | mode/k | steps | committed | drafts | accepted | rejected | rowsSpent | msLookup/msBatch/msLogits/msRollback/msPrefill/msHead/msHidden/msSetup | entries | tableBytes |
| --- | --- | ---: | ---: | ---: | ---: | ---: | ---: | --- | ---: | ---: |
| nb-write-w16s3 | 0/k4 | 1096 | 1536 | 3116 | 440 | 2676 | 4212 | 44/110199/2754/4/505/0/0/0 | 26657 | 4691632 |
| ouro-site-w16s3 | 0/k4 | 359 | 471 | 740 | 112 | 628 | 1099 | 3/36175/53/0/124/0/0/0 | 7048 | 1240448 |

## Fixed-context probes

| run | mode | k | lookahead | tokens | promptTokens | ms | ttftMs | decodeTps |
| --- | --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| ouro-site-ser | replay | 4 | 0 | 473 | 66 | 43091 | 129.0 | 10.99 |
| ouro-site-w16s3 | replay | 4 | 16 | 471 | 66 | 36372 | 212.7 | 13.00 |

## Aggregate

| run | quality | speed | memory | energy | thermal |
| --- | --- | --- | --- | --- | --- |
| nb-write-ser | n/a | 2 gens, 1536 tok, 12.83 tok/s median, TTFT 131-375 ms, 123.3 s | peak RSS 391.7 MB, HWM 791.5 MB, free 19344.5 MB | 0.03 W mean, 4.38 J, 1.22 mWh, charge 0.0 mAh | peak 94.6 C (nsphvx-2), npu 94.6, modem 77.1, cpu 72.5 |
| nb-write-w16s3 | n/a | 2 gens, 1536 tok, 15.04 tok/s median, TTFT 321-483 ms, 113.6 s | peak RSS 366.4 MB, HWM 791.6 MB, free 19239.4 MB | 0.03 W mean, 3.58 J, 1.0 mWh, charge 0.0 mAh | peak 102.3 C (nsphvx-0), npu 102.3, cpu 100.0, modem 95.3 |
| ouro-site-ser | n/a | 1 gens, 473 tok, 10.99 tok/s median, TTFT 129-129 ms, 43.1 s | peak RSS 287.7 MB, HWM 382.6 MB, free 19199.9 MB | 0.03 W mean, 1.28 J, 0.36 mWh, charge 0.0 mAh | peak 101.6 C (cpu-1-0-1), cpu 101.6, modem 93.8, npu 92.3 |
| ouro-site-w16s3 | n/a | 1 gens, 471 tok, 13.00 tok/s median, TTFT 213-213 ms, 36.4 s | peak RSS 277.1 MB, HWM 380.2 MB, free 19168.6 MB | 0.04 W mean, 1.68 J, 0.47 mWh, charge 0.0 mAh | peak 98.4 C (nsphvx-2), npu 98.4, cpu 96.9, modem 94.6 |
