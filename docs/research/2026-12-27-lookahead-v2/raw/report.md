# Benchmark report

Device: SM8750 | 16 | MemTotal:       15519768 kB

## Model quality

| run | class | quality |
| --- | --- | --- |
| cancel-probe | UiBenchTest#cancelProbe | n/a |
| cancel-probe2 | UiBenchTest#cancelProbe | n/a |
| capture-long | UiBenchTest#lookaheadProbe | n/a |
| capture-long32 | UiBenchTest#lookaheadProbe | n/a |
| capture-short | UiBenchTest#lookaheadProbe | n/a |
| capture-short32 | UiBenchTest#lookaheadProbe | n/a |
| domain-1 | UiBenchTest#domainTrace | n/a |
| screen-2048-serial-w2-w4-w8 | UiBenchTest#lookaheadProbe | n/a |
| screen-2048-serial-w2-w4 | UiBenchTest#lookaheadProbe | n/a |
| screen-2048-serial-w2 | UiBenchTest#lookaheadProbe | n/a |
| screen-2048-serial | UiBenchTest#lookaheadProbe | n/a |
| screen-512-serial-w2-w4-w8 | UiBenchTest#lookaheadProbe | n/a |
| screen-512-serial-w2-w4 | UiBenchTest#lookaheadProbe | n/a |
| screen-512-serial-w2 | UiBenchTest#lookaheadProbe | n/a |
| screen-512-serial | UiBenchTest#lookaheadProbe | n/a |
| screen-8192-serial | UiBenchTest#lookaheadProbe | n/a |
| stab-long-1 | UiBenchTest#lookaheadProbe | n/a |
| stab-long-2 | UiBenchTest#lookaheadProbe | n/a |
| stab-long-3 | UiBenchTest#lookaheadProbe | n/a |
| stab-repeat-1 | UiBenchTest#lookaheadProbe | n/a |
| stab-repeat-2 | UiBenchTest#lookaheadProbe | n/a |
| stab-repeat-3 | UiBenchTest#lookaheadProbe | n/a |
| stab-short-1 | UiBenchTest#lookaheadProbe | n/a |
| stab-short-2 | UiBenchTest#lookaheadProbe | n/a |
| stab-short-3 | UiBenchTest#lookaheadProbe | n/a |

## Speed and memory

| run | speed | memory |
| --- | --- | --- |
| cancel-probe | 3 gens, 19 tok, 0.00 tok/s median, TTFT 0-112 ms, 1.5 s | peak RSS 520.4 MB, HWM 778.5 MB, free 12191.7 MB |
| cancel-probe2 | 3 gens, 41 tok, 13.17 tok/s median, TTFT 72-112 ms, 3.2 s | peak RSS 384.2 MB, HWM 777.1 MB, free 12259.3 MB |
| capture-long | 1 gens, 16 tok, 3.87 tok/s median, TTFT 3790-3790 ms, 7.7 s | peak RSS 778.2 MB, HWM 780.4 MB, free 12261.0 MB |
| capture-long32 | 1 gens, 32 tok, 3.98 tok/s median, TTFT 3772-3772 ms, 11.6 s | peak RSS 649.9 MB, HWM 780.8 MB, free 12296.0 MB |
| capture-short | 1 gens, 16 tok, 4.34 tok/s median, TTFT 988-988 ms, 4.4 s | peak RSS 781.4 MB, HWM 781.4 MB, free 12269.0 MB |
| capture-short32 | 1 gens, 26 tok, 4.45 tok/s median, TTFT 994-994 ms, 6.6 s | peak RSS 780.1 MB, HWM 780.1 MB, free 12279.0 MB |
| domain-1 | 8 gens, 1030 tok, 13.51 tok/s median, TTFT 108-156 ms, 76.6 s | peak RSS 385.2 MB, HWM 777.2 MB, free 12325.2 MB |
| screen-2048-serial-w2-w4-w8 | 1 gens, 96 tok, 12.15 tok/s median, TTFT 1684-1684 ms, 9.5 s | peak RSS 379.6 MB, HWM 776.9 MB, free 12273.4 MB |
| screen-2048-serial-w2-w4 | 1 gens, 98 tok, 11.82 tok/s median, TTFT 1683-1683 ms, 9.9 s | peak RSS 380.8 MB, HWM 778.2 MB, free 12265.3 MB |
| screen-2048-serial-w2 | 1 gens, 96 tok, 11.03 tok/s median, TTFT 1670-1670 ms, 10.3 s | peak RSS 380.9 MB, HWM 778.9 MB, free 12269.9 MB |
| screen-2048-serial | 1 gens, 96 tok, 11.03 tok/s median, TTFT 1655-1655 ms, 10.3 s | peak RSS 777.7 MB, HWM 777.7 MB, free 12272.8 MB |
| screen-512-serial-w2-w4-w8 | 1 gens, 82 tok, 13.20 tok/s median, TTFT 439-439 ms, 6.6 s | peak RSS 384.4 MB, HWM 779.3 MB, free 12280.8 MB |
| screen-512-serial-w2-w4 | 1 gens, 119 tok, 13.48 tok/s median, TTFT 437-437 ms, 9.2 s | peak RSS 780.2 MB, HWM 780.2 MB, free 12283.3 MB |
| screen-512-serial-w2 | 1 gens, 117 tok, 12.92 tok/s median, TTFT 438-438 ms, 9.4 s | peak RSS 383.2 MB, HWM 778.6 MB, free 12290.3 MB |
| screen-512-serial | 1 gens, 117 tok, 12.95 tok/s median, TTFT 437-437 ms, 9.4 s | peak RSS 780.0 MB, HWM 780.0 MB, free 12292.5 MB |
| screen-8192-serial | 1 gens, 100 tok, 6.78 tok/s median, TTFT 15936-15936 ms, 30.5 s | peak RSS 354.2 MB, HWM 778.3 MB, free 12269.8 MB |
| stab-long-1 | 1 gens, 32 tok, 9.92 tok/s median, TTFT 2903-2903 ms, 6.0 s | peak RSS 385.8 MB, HWM 779.0 MB, free 12306.9 MB |
| stab-long-2 | 1 gens, 32 tok, 9.94 tok/s median, TTFT 2905-2905 ms, 6.0 s | peak RSS 513.1 MB, HWM 778.2 MB, free 12317.1 MB |
| stab-long-3 | 1 gens, 32 tok, 9.92 tok/s median, TTFT 2904-2904 ms, 6.0 s | peak RSS 778.2 MB, HWM 778.2 MB, free 12314.7 MB |
| stab-repeat-1 | 1 gens, 32 tok, 13.56 tok/s median, TTFT 130-130 ms, 2.4 s | peak RSS 379.2 MB, HWM 777.0 MB, free 12305.1 MB |
| stab-repeat-2 | 1 gens, 32 tok, 13.48 tok/s median, TTFT 130-130 ms, 2.4 s | peak RSS 382.2 MB, HWM 777.5 MB, free 12322.1 MB |
| stab-repeat-3 | 1 gens, 32 tok, 13.57 tok/s median, TTFT 130-130 ms, 2.4 s | peak RSS 383.8 MB, HWM 778.4 MB, free 12316.0 MB |
| stab-short-1 | 1 gens, 19 tok, 13.34 tok/s median, TTFT 111-111 ms, 1.5 s | peak RSS 383.8 MB, HWM 778.4 MB, free 12271.3 MB |
| stab-short-2 | 1 gens, 19 tok, 13.39 tok/s median, TTFT 111-111 ms, 1.5 s | peak RSS 383.7 MB, HWM 778.3 MB, free 12307.0 MB |
| stab-short-3 | 1 gens, 19 tok, 13.26 tok/s median, TTFT 111-111 ms, 1.5 s | peak RSS 382.5 MB, HWM 777.0 MB, free 12301.5 MB |

## Battery and energy

| run | duration s | battery |
| --- | ---: | --- |
| cancel-probe | 5.0 | 0.03 W mean, 0.1 J, 0.03 mWh, charge 0.0 mAh |
| cancel-probe2 | 10.1 | 0.02 W mean, 0.14 J, 0.04 mWh, charge 0.0 mAh |
| capture-long | 14.8 | 0.02 W mean, 0.22 J, 0.06 mWh, charge 0.0 mAh |
| capture-long32 | 19.6 | 0.04 W mean, 0.82 J, 0.23 mWh, charge 0.0 mAh |
| capture-short | 9.8 | 0.04 W mean, 0.31 J, 0.09 mWh, charge 0.0 mAh |
| capture-short32 | 14.9 | 0.02 W mean, 0.27 J, 0.08 mWh, charge 0.0 mAh |
| domain-1 | 80.9 | 0.04 W mean, 3.36 J, 0.93 mWh, charge 0.0 mAh |
| screen-2048-serial-w2-w4-w8 | 15.2 | 0.05 W mean, 0.55 J, 0.15 mWh, charge 0.0 mAh |
| screen-2048-serial-w2-w4 | 15.3 | 0.03 W mean, 0.45 J, 0.12 mWh, charge 0.0 mAh |
| screen-2048-serial-w2 | 15.0 | 0.04 W mean, 0.56 J, 0.16 mWh, charge 0.0 mAh |
| screen-2048-serial | 15.1 | 0.05 W mean, 0.53 J, 0.15 mWh, charge 0.0 mAh |
| screen-512-serial-w2-w4-w8 | 10.0 | 0.04 W mean, 0.37 J, 0.1 mWh, charge 0.0 mAh |
| screen-512-serial-w2-w4 | 15.0 | 0.05 W mean, 0.62 J, 0.17 mWh, charge 0.0 mAh |
| screen-512-serial-w2 | 14.9 | 0.06 W mean, 0.75 J, 0.21 mWh, charge 0.0 mAh |
| screen-512-serial | 15.1 | 0.05 W mean, 0.58 J, 0.16 mWh, charge 0.0 mAh |
| screen-8192-serial | 35.4 | 0.04 W mean, 1.36 J, 0.38 mWh, charge 0.0 mAh |
| stab-long-1 | 10.0 | 0.05 W mean, 0.45 J, 0.12 mWh, charge 0.0 mAh |
| stab-long-2 | 9.9 | 0.04 W mean, 0.4 J, 0.11 mWh, charge 0.0 mAh |
| stab-long-3 | 10.2 | 0.05 W mean, 0.36 J, 0.1 mWh, charge 0.0 mAh |
| stab-repeat-1 | 10.1 | 0.03 W mean, 0.21 J, 0.06 mWh, charge 0.0 mAh |
| stab-repeat-2 | 10.2 | 0.03 W mean, 0.2 J, 0.06 mWh, charge 0.0 mAh |
| stab-repeat-3 | 10.4 | 0.02 W mean, 0.17 J, 0.05 mWh, charge 0.0 mAh |
| stab-short-1 | 5.0 | 0.04 W mean, 0.12 J, 0.03 mWh, charge 0.0 mAh |
| stab-short-2 | 5.0 | 0.03 W mean, 0.09 J, 0.02 mWh, charge 0.0 mAh |
| stab-short-3 | 5.0 | 0.04 W mean, 0.12 J, 0.03 mWh, charge 0.0 mAh |

## Thermal behavior

| run | peak | top zones |
| --- | ---: | --- |
| cancel-probe | 94.9 C | cpu 94.9, other 74.6, ddr 64.6, npu 62.3 |
| cancel-probe2 | 85.7 C | cpu 85.7, other 68.8, gpu 62.3, ddr 61.5 |
| capture-long | 103.4 C | cpu 103.4, npu 88.8, other 86.9, ddr 71.1 |
| capture-long32 | 103.4 C | cpu 103.4, other 90.3, npu 84.9, ddr 71.5 |
| capture-short | 103.0 C | cpu 103.0, other 87.6, gpu 68.0, npu 68.0 |
| capture-short32 | 103.0 C | cpu 103.0, other 91.1, npu 76.9, ddr 67.2 |
| domain-1 | 104.2 C | npu 104.2, cpu 103.8, other 93.8, modem 89.9 |
| screen-2048-serial-w2-w4-w8 | 104.6 C | npu 104.6, cpu 103.8, other 91.9, modem 88.8 |
| screen-2048-serial-w2-w4 | 103.8 C | cpu 103.8, npu 103.4, other 91.9, modem 88.4 |
| screen-2048-serial-w2 | 103.4 C | cpu 103.4, npu 102.2, other 91.9, modem 88.4 |
| screen-2048-serial | 103.4 C | cpu 103.4, npu 101.5, other 91.5, modem 86.5 |
| screen-512-serial-w2-w4-w8 | 103.0 C | cpu 103.0, npu 96.5, other 89.6, modem 81.9 |
| screen-512-serial-w2-w4 | 104.2 C | npu 104.2, cpu 103.4, other 90.7, modem 84.9 |
| screen-512-serial-w2 | 103.4 C | cpu 103.4, npu 97.6, other 90.3, modem 83.4 |
| screen-512-serial | 103.4 C | cpu 103.4, npu 95.7, other 89.6, modem 81.9 |
| screen-8192-serial | 104.9 C | npu 104.9, cpu 103.8, other 93.8, modem 90.3 |
| stab-long-1 | 101.1 C | cpu 101.1, other 80.7, npu 80.7, modem 66.9 |
| stab-long-2 | 101.9 C | cpu 101.9, npu 83.4, other 82.6, modem 69.9 |
| stab-long-3 | 102.6 C | cpu 102.6, npu 85.3, other 83.4, modem 71.1 |
| stab-repeat-1 | 69.2 C | cpu 69.2, other 50.3, ddr 43.0, gpu 42.6 |
| stab-repeat-2 | 76.5 C | cpu 76.5, other 55.3, gpu 47.3, ddr 46.9 |
| stab-repeat-3 | 81.5 C | cpu 81.5, other 58.0, ddr 49.2, gpu 48.4 |
| stab-short-1 | 70.7 C | cpu 70.7, other 48.8, ddr 40.3, npu 38.4 |
| stab-short-2 | 74.6 C | cpu 74.6, other 51.9, ddr 47.3, npu 45.3 |
| stab-short-3 | 80.3 C | cpu 80.3, other 60.3, ddr 49.6, npu 47.3 |

## Lookahead replay

| run | mode/k | steps | committed | drafts | accepted | rejected | rowsSpent | msLookup/msBatch/msLogits/msRollback/msPrefill/msHead/msHidden/msSetup | entries | tableBytes |
| --- | --- | ---: | ---: | ---: | ---: | ---: | ---: | --- | ---: | ---: |
| screen-2048-serial-w2-w4-w8 | 0/k4 | 76 | 96 | 35 | 20 | 15 | 111 | 14/7800/6/0/1682/0/0/0 | 2262 | 398112 |
| screen-2048-serial-w2-w4 | 0/k4 | 80 | 98 | 21 | 18 | 3 | 101 | 15/8184/4/0/1680/0/0/0 | 2294 | 403744 |
| screen-2048-serial-w2 | 0/k4 | 85 | 96 | 11 | 11 | 0 | 96 | 16/8598/2/0/1667/0/0/0 | 2262 | 398112 |
| screen-512-serial-w2-w4-w8 | 0/k4 | 71 | 82 | 28 | 11 | 17 | 99 | 12/6119/4/0/438/0/0/0 | 2085 | 366960 |
| screen-512-serial-w2-w4 | 0/k4 | 104 | 119 | 18 | 15 | 3 | 122 | 18/8730/3/0/436/0/0/0 | 2631 | 463056 |
| screen-512-serial-w2 | 0/k4 | 107 | 117 | 10 | 10 | 0 | 117 | 18/8954/2/0/437/0/0/0 | 2600 | 457600 |

## Fixed-context probes

| run | mode | k | lookahead | tokens | promptTokens | ms | ttftMs | decodeTps |
| --- | --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| cancel-probe | n/a | 0 | 0 | 0 | 0 | 0 | 0.0 | 0.00 |
| cancel-probe2 | n/a | 0 | 0 | 0 | 0 | 0 | 0.0 | 0.00 |
| capture-long | replay | 4 | 0 | 16 | 3045 | 7679 | 3790.2 | 3.87 |
| capture-long32 | replay | 4 | 0 | 32 | 3045 | 11569 | 3771.5 | 3.98 |
| capture-short | replay | 4 | 0 | 16 | 45 | 4449 | 987.6 | 4.34 |
| capture-short32 | replay | 4 | 0 | 26 | 45 | 6619 | 993.7 | 4.45 |
| screen-2048-serial-w2-w4-w8 | replay | 4 | 8 | 96 | 2035 | 9516 | 1684.4 | 12.15 |
| screen-2048-serial-w2-w4 | replay | 4 | 4 | 98 | 2035 | 9896 | 1683.3 | 11.82 |
| screen-2048-serial-w2 | replay | 4 | 2 | 96 | 2035 | 10296 | 1669.5 | 11.03 |
| screen-2048-serial | replay | 4 | 0 | 96 | 2035 | 10277 | 1655.2 | 11.03 |
| screen-512-serial-w2-w4-w8 | replay | 4 | 8 | 82 | 515 | 6584 | 439.0 | 13.20 |
| screen-512-serial-w2-w4 | replay | 4 | 4 | 119 | 515 | 9197 | 437.0 | 13.48 |
| screen-512-serial-w2 | replay | 4 | 2 | 117 | 515 | 9421 | 437.7 | 12.92 |
| screen-512-serial | replay | 4 | 0 | 117 | 515 | 9399 | 437.1 | 12.95 |
| screen-8192-serial | replay | 4 | 0 | 100 | 8045 | 30546 | 15935.9 | 6.78 |
| stab-long-1 | replay | 4 | 0 | 32 | 3045 | 6036 | 2903.2 | 9.92 |
| stab-long-2 | replay | 4 | 0 | 32 | 3045 | 6033 | 2905.2 | 9.94 |
| stab-long-3 | replay | 4 | 0 | 32 | 3045 | 6038 | 2904.2 | 9.92 |
| stab-repeat-1 | replay | 4 | 0 | 32 | 90 | 2423 | 129.9 | 13.56 |
| stab-repeat-2 | replay | 4 | 0 | 32 | 90 | 2436 | 130.4 | 13.48 |
| stab-repeat-3 | replay | 4 | 0 | 32 | 90 | 2422 | 129.8 | 13.57 |
| stab-short-1 | replay | 4 | 0 | 19 | 45 | 1468 | 110.9 | 13.34 |
| stab-short-2 | replay | 4 | 0 | 19 | 45 | 1463 | 111.4 | 13.39 |
| stab-short-3 | replay | 4 | 0 | 19 | 45 | 1476 | 111.1 | 13.26 |

## Aggregate

| run | quality | speed | memory | energy | thermal |
| --- | --- | --- | --- | --- | --- |
| cancel-probe | n/a | 3 gens, 19 tok, 0.00 tok/s median, TTFT 0-112 ms, 1.5 s | peak RSS 520.4 MB, HWM 778.5 MB, free 12191.7 MB | 0.03 W mean, 0.1 J, 0.03 mWh, charge 0.0 mAh | peak 94.9 C (cpu-0-1-1), cpu 94.9, other 74.6, ddr 64.6 |
| cancel-probe2 | n/a | 3 gens, 41 tok, 13.17 tok/s median, TTFT 72-112 ms, 3.2 s | peak RSS 384.2 MB, HWM 777.1 MB, free 12259.3 MB | 0.02 W mean, 0.14 J, 0.04 mWh, charge 0.0 mAh | peak 85.7 C (cpu-0-1-1), cpu 85.7, other 68.8, gpu 62.3 |
| capture-long | n/a | 1 gens, 16 tok, 3.87 tok/s median, TTFT 3790-3790 ms, 7.7 s | peak RSS 778.2 MB, HWM 780.4 MB, free 12261.0 MB | 0.02 W mean, 0.22 J, 0.06 mWh, charge 0.0 mAh | peak 103.4 C (cpu-1-1-1), cpu 103.4, npu 88.8, other 86.9 |
| capture-long32 | n/a | 1 gens, 32 tok, 3.98 tok/s median, TTFT 3772-3772 ms, 11.6 s | peak RSS 649.9 MB, HWM 780.8 MB, free 12296.0 MB | 0.04 W mean, 0.82 J, 0.23 mWh, charge 0.0 mAh | peak 103.4 C (cpu-1-1-1), cpu 103.4, other 90.3, npu 84.9 |
| capture-short | n/a | 1 gens, 16 tok, 4.34 tok/s median, TTFT 988-988 ms, 4.4 s | peak RSS 781.4 MB, HWM 781.4 MB, free 12269.0 MB | 0.04 W mean, 0.31 J, 0.09 mWh, charge 0.0 mAh | peak 103.0 C (cpu-1-1-1), cpu 103.0, other 87.6, gpu 68.0 |
| capture-short32 | n/a | 1 gens, 26 tok, 4.45 tok/s median, TTFT 994-994 ms, 6.6 s | peak RSS 780.1 MB, HWM 780.1 MB, free 12279.0 MB | 0.02 W mean, 0.27 J, 0.08 mWh, charge 0.0 mAh | peak 103.0 C (cpu-1-1-1), cpu 103.0, other 91.1, npu 76.9 |
| domain-1 | n/a | 8 gens, 1030 tok, 13.51 tok/s median, TTFT 108-156 ms, 76.6 s | peak RSS 385.2 MB, HWM 777.2 MB, free 12325.2 MB | 0.04 W mean, 3.36 J, 0.93 mWh, charge 0.0 mAh | peak 104.2 C (nsphvx-2), npu 104.2, cpu 103.8, other 93.8 |
| screen-2048-serial-w2-w4-w8 | n/a | 1 gens, 96 tok, 12.15 tok/s median, TTFT 1684-1684 ms, 9.5 s | peak RSS 379.6 MB, HWM 776.9 MB, free 12273.4 MB | 0.05 W mean, 0.55 J, 0.15 mWh, charge 0.0 mAh | peak 104.6 C (nsphvx-2), npu 104.6, cpu 103.8, other 91.9 |
| screen-2048-serial-w2-w4 | n/a | 1 gens, 98 tok, 11.82 tok/s median, TTFT 1683-1683 ms, 9.9 s | peak RSS 380.8 MB, HWM 778.2 MB, free 12265.3 MB | 0.03 W mean, 0.45 J, 0.12 mWh, charge 0.0 mAh | peak 103.8 C (cpu-1-0-1), cpu 103.8, npu 103.4, other 91.9 |
| screen-2048-serial-w2 | n/a | 1 gens, 96 tok, 11.03 tok/s median, TTFT 1670-1670 ms, 10.3 s | peak RSS 380.9 MB, HWM 778.9 MB, free 12269.9 MB | 0.04 W mean, 0.56 J, 0.16 mWh, charge 0.0 mAh | peak 103.4 C (cpu-1-0-1), cpu 103.4, npu 102.2, other 91.9 |
| screen-2048-serial | n/a | 1 gens, 96 tok, 11.03 tok/s median, TTFT 1655-1655 ms, 10.3 s | peak RSS 777.7 MB, HWM 777.7 MB, free 12272.8 MB | 0.05 W mean, 0.53 J, 0.15 mWh, charge 0.0 mAh | peak 103.4 C (cpu-1-0-1), cpu 103.4, npu 101.5, other 91.5 |
| screen-512-serial-w2-w4-w8 | n/a | 1 gens, 82 tok, 13.20 tok/s median, TTFT 439-439 ms, 6.6 s | peak RSS 384.4 MB, HWM 779.3 MB, free 12280.8 MB | 0.04 W mean, 0.37 J, 0.1 mWh, charge 0.0 mAh | peak 103.0 C (cpu-1-0-1), cpu 103.0, npu 96.5, other 89.6 |
| screen-512-serial-w2-w4 | n/a | 1 gens, 119 tok, 13.48 tok/s median, TTFT 437-437 ms, 9.2 s | peak RSS 780.2 MB, HWM 780.2 MB, free 12283.3 MB | 0.05 W mean, 0.62 J, 0.17 mWh, charge 0.0 mAh | peak 104.2 C (nsphvx-1), npu 104.2, cpu 103.4, other 90.7 |
| screen-512-serial-w2 | n/a | 1 gens, 117 tok, 12.92 tok/s median, TTFT 438-438 ms, 9.4 s | peak RSS 383.2 MB, HWM 778.6 MB, free 12290.3 MB | 0.06 W mean, 0.75 J, 0.21 mWh, charge 0.0 mAh | peak 103.4 C (cpu-1-0-1), cpu 103.4, npu 97.6, other 90.3 |
| screen-512-serial | n/a | 1 gens, 117 tok, 12.95 tok/s median, TTFT 437-437 ms, 9.4 s | peak RSS 780.0 MB, HWM 780.0 MB, free 12292.5 MB | 0.05 W mean, 0.58 J, 0.16 mWh, charge 0.0 mAh | peak 103.4 C (cpu-1-0-1), cpu 103.4, npu 95.7, other 89.6 |
| screen-8192-serial | n/a | 1 gens, 100 tok, 6.78 tok/s median, TTFT 15936-15936 ms, 30.5 s | peak RSS 354.2 MB, HWM 778.3 MB, free 12269.8 MB | 0.04 W mean, 1.36 J, 0.38 mWh, charge 0.0 mAh | peak 104.9 C (nsphvx-1), npu 104.9, cpu 103.8, other 93.8 |
| stab-long-1 | n/a | 1 gens, 32 tok, 9.92 tok/s median, TTFT 2903-2903 ms, 6.0 s | peak RSS 385.8 MB, HWM 779.0 MB, free 12306.9 MB | 0.05 W mean, 0.45 J, 0.12 mWh, charge 0.0 mAh | peak 101.1 C (cpu-1-1-1), cpu 101.1, other 80.7, npu 80.7 |
| stab-long-2 | n/a | 1 gens, 32 tok, 9.94 tok/s median, TTFT 2905-2905 ms, 6.0 s | peak RSS 513.1 MB, HWM 778.2 MB, free 12317.1 MB | 0.04 W mean, 0.4 J, 0.11 mWh, charge 0.0 mAh | peak 101.9 C (cpu-1-1-1), cpu 101.9, npu 83.4, other 82.6 |
| stab-long-3 | n/a | 1 gens, 32 tok, 9.92 tok/s median, TTFT 2904-2904 ms, 6.0 s | peak RSS 778.2 MB, HWM 778.2 MB, free 12314.7 MB | 0.05 W mean, 0.36 J, 0.1 mWh, charge 0.0 mAh | peak 102.6 C (cpu-1-1-1), cpu 102.6, npu 85.3, other 83.4 |
| stab-repeat-1 | n/a | 1 gens, 32 tok, 13.56 tok/s median, TTFT 130-130 ms, 2.4 s | peak RSS 379.2 MB, HWM 777.0 MB, free 12305.1 MB | 0.03 W mean, 0.21 J, 0.06 mWh, charge 0.0 mAh | peak 69.2 C (cpu-1-0-1), cpu 69.2, other 50.3, ddr 43.0 |
| stab-repeat-2 | n/a | 1 gens, 32 tok, 13.48 tok/s median, TTFT 130-130 ms, 2.4 s | peak RSS 382.2 MB, HWM 777.5 MB, free 12322.1 MB | 0.03 W mean, 0.2 J, 0.06 mWh, charge 0.0 mAh | peak 76.5 C (cpu-0-1-1), cpu 76.5, other 55.3, gpu 47.3 |
| stab-repeat-3 | n/a | 1 gens, 32 tok, 13.57 tok/s median, TTFT 130-130 ms, 2.4 s | peak RSS 383.8 MB, HWM 778.4 MB, free 12316.0 MB | 0.02 W mean, 0.17 J, 0.05 mWh, charge 0.0 mAh | peak 81.5 C (cpu-0-1-1), cpu 81.5, other 58.0, ddr 49.2 |
| stab-short-1 | n/a | 1 gens, 19 tok, 13.34 tok/s median, TTFT 111-111 ms, 1.5 s | peak RSS 383.8 MB, HWM 778.4 MB, free 12271.3 MB | 0.04 W mean, 0.12 J, 0.03 mWh, charge 0.0 mAh | peak 70.7 C (cpu-0-1-1), cpu 70.7, other 48.8, ddr 40.3 |
| stab-short-2 | n/a | 1 gens, 19 tok, 13.39 tok/s median, TTFT 111-111 ms, 1.5 s | peak RSS 383.7 MB, HWM 778.3 MB, free 12307.0 MB | 0.03 W mean, 0.09 J, 0.02 mWh, charge 0.0 mAh | peak 74.6 C (cpu-0-1-1), cpu 74.6, other 51.9, ddr 47.3 |
| stab-short-3 | n/a | 1 gens, 19 tok, 13.26 tok/s median, TTFT 111-111 ms, 1.5 s | peak RSS 382.5 MB, HWM 777.0 MB, free 12301.5 MB | 0.04 W mean, 0.12 J, 0.03 mWh, charge 0.0 mAh | peak 80.3 C (cpu-0-1-1), cpu 80.3, other 60.3, ddr 49.6 |
