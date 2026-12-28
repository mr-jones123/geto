# Benchmark report

Device: SM8750 | 16 | MemTotal:       15519768 kB

## Model quality

| run | class | quality |
| --- | --- | --- |
| long-hybrid | UiBenchTest#lookaheadProbe | n/a |
| long-pred2 | UiBenchTest#lookaheadProbe | n/a |
| long-replay | UiBenchTest#lookaheadProbe | n/a |
| long-replay2 | UiBenchTest#lookaheadProbe | n/a |
| long-replay4 | UiBenchTest#lookaheadProbe | n/a |
| long-serial | UiBenchTest#lookaheadProbe | n/a |
| rep-replay4 | UiBenchTest#lookaheadProbe | n/a |
| rep-serial | UiBenchTest#lookaheadProbe | n/a |
| short-hybrid | UiBenchTest#lookaheadProbe | n/a |
| short-pred-final | UiBenchTest#lookaheadProbe | n/a |
| short-prediction | UiBenchTest#lookaheadProbe | n/a |
| short-replay-table | UiBenchTest#lookaheadProbe | n/a |
| short-serial | UiBenchTest#lookaheadProbe | n/a |
| write-trace1-replay | UiBenchTest#writeTrace | n/a |
| write-trace1 | UiBenchTest#writeTrace | n/a |

## Speed and memory

| run | speed | memory |
| --- | --- | --- |
| long-hybrid | 1 gens, 32 tok, 4.26 tok/s median, TTFT 3782-3782 ms, 11.1 s | peak RSS 651.7 MB, HWM 782.3 MB, free 12268.7 MB |
| long-pred2 | 1 gens, 32 tok, 4.03 tok/s median, TTFT 3769-3769 ms, 11.5 s | peak RSS 780.2 MB, HWM 782.2 MB, free 12284.6 MB |
| long-replay | 1 gens, 32 tok, 11.64 tok/s median, TTFT 2909-2909 ms, 5.6 s | peak RSS 779.2 MB, HWM 779.2 MB, free 12271.3 MB |
| long-replay2 | 1 gens, 32 tok, 9.92 tok/s median, TTFT 2904-2904 ms, 6.0 s | peak RSS 520.6 MB, HWM 777.4 MB, free 12292.7 MB |
| long-replay4 | 1 gens, 32 tok, 11.19 tok/s median, TTFT 2910-2910 ms, 5.7 s | peak RSS 777.8 MB, HWM 777.8 MB, free 12332.0 MB |
| long-serial | 1 gens, 32 tok, 9.94 tok/s median, TTFT 2914-2914 ms, 6.0 s | peak RSS 772.2 MB, HWM 778.8 MB, free 12266.4 MB |
| rep-replay4 | 1 gens, 32 tok, 18.97 tok/s median, TTFT 130-130 ms, 1.8 s | peak RSS 382.3 MB, HWM 777.5 MB, free 12261.7 MB |
| rep-serial | 1 gens, 32 tok, 13.54 tok/s median, TTFT 130-130 ms, 2.4 s | peak RSS 384.1 MB, HWM 778.4 MB, free 12270.0 MB |
| short-hybrid | 1 gens, 8 tok, 4.11 tok/s median, TTFT 955-955 ms, 2.7 s | peak RSS 553.0 MB, HWM 779.1 MB, free 12274.2 MB |
| short-pred-final | 1 gens, 4 tok, 2.63 tok/s median, TTFT 1191-1191 ms, 2.3 s | peak RSS 781.2 MB, HWM 781.2 MB, free 12311.1 MB |
| short-prediction | 1 gens, 8 tok, 4.05 tok/s median, TTFT 947-947 ms, 2.7 s | peak RSS 779.6 MB, HWM 779.6 MB, free 12272.5 MB |
| short-replay-table | 1 gens, 19 tok, 13.54 tok/s median, TTFT 114-114 ms, 1.4 s | peak RSS 778.2 MB, HWM 778.2 MB, free 12285.5 MB |
| short-serial | 1 gens, 19 tok, 13.22 tok/s median, TTFT 116-116 ms, 1.5 s | peak RSS 360.0 MB, HWM 656.6 MB, free 12295.0 MB |
| write-trace1-replay | 2 gens, 1536 tok, 14.13 tok/s median, TTFT 451-466 ms, 119.3 s | peak RSS 383.1 MB, HWM 778.4 MB, free 12277.0 MB |
| write-trace1 | 3 gens, 1721 tok, 11.31 tok/s median, TTFT 160-465 ms, 148.3 s | peak RSS 778.4 MB, HWM 778.4 MB, free 12277.5 MB |

## Battery and energy

| run | duration s | battery |
| --- | ---: | --- |
| long-hybrid | 15.8 | 0.04 W mean, 0.52 J, 0.15 mWh, charge 0.0 mAh |
| long-pred2 | 15.7 | 0.06 W mean, 0.92 J, 0.26 mWh, charge 0.0 mAh |
| long-replay | 12.4 | 0.04 W mean, 0.44 J, 0.12 mWh, charge 0.0 mAh |
| long-replay2 | 12.1 | 0.03 W mean, 0.25 J, 0.07 mWh, charge 0.0 mAh |
| long-replay4 | 12.4 | 0.04 W mean, 0.47 J, 0.13 mWh, charge 0.0 mAh |
| long-serial | 12.5 | 0.04 W mean, 0.35 J, 0.1 mWh, charge 0.0 mAh |
| rep-replay4 | 8.3 | 0.04 W mean, 0.34 J, 0.09 mWh, charge 0.0 mAh |
| rep-serial | 8.2 | 0.06 W mean, 0.46 J, 0.13 mWh, charge 0.0 mAh |
| short-hybrid | 8.0 | 0.05 W mean, 0.33 J, 0.09 mWh, charge 0.0 mAh |
| short-pred-final | 9.0 | 0.02 W mean, 0.13 J, 0.04 mWh, charge 0.0 mAh |
| short-prediction | 8.0 | 0.04 W mean, 0.24 J, 0.07 mWh, charge 0.0 mAh |
| short-replay-table | 8.4 | 0.02 W mean, 0.16 J, 0.04 mWh, charge 0.0 mAh |
| short-serial | 8.1 | 0.04 W mean, 0.3 J, 0.08 mWh, charge 0.0 mAh |
| write-trace1-replay | 123.1 | 0.04 W mean, 5.28 J, 1.47 mWh, charge 0.0 mAh |
| write-trace1 | 153.2 | 0.04 W mean, 6.84 J, 1.9 mWh, charge 0.0 mAh |

## Thermal behavior

| run | peak | top zones |
| --- | ---: | --- |
| long-hybrid | 103.4 C | cpu 103.4, npu 92.2, other 90.3, modem 75.3 |
| long-pred2 | 102.6 C | cpu 102.6, npu 91.5, other 86.9, modem 73.4 |
| long-replay | 92.2 C | cpu 92.2, npu 77.2, other 75.7, modem 69.2 |
| long-replay2 | 86.9 C | npu 86.9, cpu 75.7, modem 72.6, other 70.3 |
| long-replay4 | 95.7 C | npu 95.7, cpu 83.4, other 79.9, modem 77.2 |
| long-serial | 83.0 C | npu 83.0, modem 67.2, cpu 66.5, other 64.9 |
| rep-replay4 | 80.7 C | cpu 80.7, other 56.5, ddr 51.5, gpu 50.7 |
| rep-serial | 76.5 C | cpu 76.5, other 63.8, gpu 54.9, ddr 53.8 |
| short-hybrid | 79.9 C | cpu 79.9, other 69.6, gpu 50.7, ddr 47.6 |
| short-pred-final | 76.1 C | cpu 76.1, other 70.3, ddr 64.2, npu 63.4 |
| short-prediction | 84.2 C | cpu 84.2, other 69.6, gpu 50.3, modem 46.1 |
| short-replay-table | 69.6 C | cpu 69.6, other 48.4, ddr 41.1, gpu 40.3 |
| short-serial | 77.6 C | cpu 77.6, other 45.3, gpu 42.3, ddr 41.5 |
| write-trace1-replay | 105.7 C | npu 105.7, cpu 104.9, other 96.5, modem 92.6 |
| write-trace1 | 106.5 C | npu 106.5, cpu 105.3, other 98.0, modem 92.2 |

## Lookahead replay

| run | mode/k | steps | committed | drafts | accepted | rejected | rowsSpent | msLookup/msBatch/msLogits/msRollback/msPrefill/msHead/msHidden/msSetup | entries | tableBytes |
| --- | --- | ---: | ---: | ---: | ---: | ---: | ---: | --- | ---: | ---: |
| long-hybrid | 2/k4 | 23 | 32 | 10 | 9 | 1 | 33 | 4/2675/2/0/2933/4739/0/702 | 1787 | 322304 |
| long-pred2 | 1/k4 | 31 | 32 | 1 | 1 | 0 | 32 | 5/3118/0/0/2926/4715/0/693 | 1787 | 322304 |
| long-replay | 0/k4 | 23 | 32 | 14 | 9 | 5 | 37 | 4/2658/2/0/2905/0/0/0 | 1300 | 228800 |
| long-replay2 | 0/k4 | 27 | 32 | 5 | 5 | 0 | 32 | 4/3120/1/0/2900/0/0/0 | 1300 | 228800 |
| long-replay4 | 0/k4 | 24 | 32 | 9 | 8 | 1 | 33 | 4/2764/1/0/2906/0/0/0 | 1300 | 228800 |
| rep-replay4 | 0/k4 | 11 | 32 | 22 | 22 | 0 | 32 | 2/1628/3/0/130/0/0/0 | 921 | 162096 |
| short-hybrid | 2/k4 | 6 | 8 | 3 | 2 | 1 | 9 | 1/546/0/0/126/1298/0/681 | 803 | 143120 |
| short-pred-final | 1/k4 | 4 | 4 | 0 | 0 | 0 | 4 | 1/288/0/0/121/1066/0/853 | 680 | 120448 |
| short-prediction | 1/k4 | 8 | 8 | 0 | 0 | 0 | 8 | 1/571/0/0/130/1297/0/671 | 803 | 143120 |
| short-replay-table | 0/k4 | 17 | 19 | 3 | 2 | 1 | 20 | 3/1326/0/0/113/0/0/0 | 866 | 152416 |
| write-trace1-replay | 0/k4 | 825 | 1536 | 1698 | 712 | 986 | 2522 | 171/118173/324/1/628/0/0/0 | 27524 | 4844224 |

## Fixed-context probes

| run | mode | k | lookahead | tokens | promptTokens | ms | ttftMs | decodeTps |
| --- | --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| long-hybrid | hybrid | 4 | 8 | 32 | 3045 | 11074 | 3781.5 | 4.26 |
| long-pred2 | prediction | 4 | 2 | 32 | 3045 | 11479 | 3769.2 | 4.03 |
| long-replay | replay | 4 | 8 | 32 | 3045 | 5582 | 2908.6 | 11.64 |
| long-replay2 | replay | 4 | 2 | 32 | 3045 | 6039 | 2904.0 | 9.92 |
| long-replay4 | replay | 4 | 4 | 32 | 3045 | 5689 | 2909.5 | 11.19 |
| long-serial | replay | 4 | 0 | 32 | 3045 | 6042 | 2914.4 | 9.94 |
| rep-replay4 | replay | 4 | 4 | 32 | 90 | 1772 | 130.3 | 18.97 |
| rep-serial | replay | 4 | 0 | 32 | 90 | 2427 | 130.4 | 13.54 |
| short-hybrid | hybrid | 4 | 8 | 8 | 45 | 2663 | 954.6 | 4.11 |
| short-pred-final | prediction | 4 | 8 | 4 | 45 | 2340 | 1191.4 | 2.63 |
| short-prediction | prediction | 4 | 8 | 8 | 45 | 2682 | 946.8 | 4.05 |
| short-replay-table | replay | 4 | 8 | 19 | 45 | 1451 | 113.5 | 13.54 |
| short-serial | n/a | 0 | 0 | 19 | 45 | 1486 | 116.3 | 13.22 |

## Aggregate

| run | quality | speed | memory | energy | thermal |
| --- | --- | --- | --- | --- | --- |
| long-hybrid | n/a | 1 gens, 32 tok, 4.26 tok/s median, TTFT 3782-3782 ms, 11.1 s | peak RSS 651.7 MB, HWM 782.3 MB, free 12268.7 MB | 0.04 W mean, 0.52 J, 0.15 mWh, charge 0.0 mAh | peak 103.4 C (cpu-1-1-1), cpu 103.4, npu 92.2, other 90.3 |
| long-pred2 | n/a | 1 gens, 32 tok, 4.03 tok/s median, TTFT 3769-3769 ms, 11.5 s | peak RSS 780.2 MB, HWM 782.2 MB, free 12284.6 MB | 0.06 W mean, 0.92 J, 0.26 mWh, charge 0.0 mAh | peak 102.6 C (cpu-1-1-1), cpu 102.6, npu 91.5, other 86.9 |
| long-replay | n/a | 1 gens, 32 tok, 11.64 tok/s median, TTFT 2909-2909 ms, 5.6 s | peak RSS 779.2 MB, HWM 779.2 MB, free 12271.3 MB | 0.04 W mean, 0.44 J, 0.12 mWh, charge 0.0 mAh | peak 92.2 C (cpu-1-0-1), cpu 92.2, npu 77.2, other 75.7 |
| long-replay2 | n/a | 1 gens, 32 tok, 9.92 tok/s median, TTFT 2904-2904 ms, 6.0 s | peak RSS 520.6 MB, HWM 777.4 MB, free 12292.7 MB | 0.03 W mean, 0.25 J, 0.07 mWh, charge 0.0 mAh | peak 86.9 C (nsphvx-2), npu 86.9, cpu 75.7, modem 72.6 |
| long-replay4 | n/a | 1 gens, 32 tok, 11.19 tok/s median, TTFT 2910-2910 ms, 5.7 s | peak RSS 777.8 MB, HWM 777.8 MB, free 12332.0 MB | 0.04 W mean, 0.47 J, 0.13 mWh, charge 0.0 mAh | peak 95.7 C (nsphvx-1), npu 95.7, cpu 83.4, other 79.9 |
| long-serial | n/a | 1 gens, 32 tok, 9.94 tok/s median, TTFT 2914-2914 ms, 6.0 s | peak RSS 772.2 MB, HWM 778.8 MB, free 12266.4 MB | 0.04 W mean, 0.35 J, 0.1 mWh, charge 0.0 mAh | peak 83.0 C (nsphvx-2), npu 83.0, modem 67.2, cpu 66.5 |
| rep-replay4 | n/a | 1 gens, 32 tok, 18.97 tok/s median, TTFT 130-130 ms, 1.8 s | peak RSS 382.3 MB, HWM 777.5 MB, free 12261.7 MB | 0.04 W mean, 0.34 J, 0.09 mWh, charge 0.0 mAh | peak 80.7 C (cpu-0-1-1), cpu 80.7, other 56.5, ddr 51.5 |
| rep-serial | n/a | 1 gens, 32 tok, 13.54 tok/s median, TTFT 130-130 ms, 2.4 s | peak RSS 384.1 MB, HWM 778.4 MB, free 12270.0 MB | 0.06 W mean, 0.46 J, 0.13 mWh, charge 0.0 mAh | peak 76.5 C (cpu-0-1-1), cpu 76.5, other 63.8, gpu 54.9 |
| short-hybrid | n/a | 1 gens, 8 tok, 4.11 tok/s median, TTFT 955-955 ms, 2.7 s | peak RSS 553.0 MB, HWM 779.1 MB, free 12274.2 MB | 0.05 W mean, 0.33 J, 0.09 mWh, charge 0.0 mAh | peak 79.9 C (cpu-1-0-1), cpu 79.9, other 69.6, gpu 50.7 |
| short-pred-final | n/a | 1 gens, 4 tok, 2.63 tok/s median, TTFT 1191-1191 ms, 2.3 s | peak RSS 781.2 MB, HWM 781.2 MB, free 12311.1 MB | 0.02 W mean, 0.13 J, 0.04 mWh, charge 0.0 mAh | peak 76.1 C (cpu-1-0-1), cpu 76.1, other 70.3, ddr 64.2 |
| short-prediction | n/a | 1 gens, 8 tok, 4.05 tok/s median, TTFT 947-947 ms, 2.7 s | peak RSS 779.6 MB, HWM 779.6 MB, free 12272.5 MB | 0.04 W mean, 0.24 J, 0.07 mWh, charge 0.0 mAh | peak 84.2 C (cpu-1-0-1), cpu 84.2, other 69.6, gpu 50.3 |
| short-replay-table | n/a | 1 gens, 19 tok, 13.54 tok/s median, TTFT 114-114 ms, 1.4 s | peak RSS 778.2 MB, HWM 778.2 MB, free 12285.5 MB | 0.02 W mean, 0.16 J, 0.04 mWh, charge 0.0 mAh | peak 69.6 C (cpu-0-1-1), cpu 69.6, other 48.4, ddr 41.1 |
| short-serial | n/a | 1 gens, 19 tok, 13.22 tok/s median, TTFT 116-116 ms, 1.5 s | peak RSS 360.0 MB, HWM 656.6 MB, free 12295.0 MB | 0.04 W mean, 0.3 J, 0.08 mWh, charge 0.0 mAh | peak 77.6 C (cpu-1-0-1), cpu 77.6, other 45.3, gpu 42.3 |
| write-trace1-replay | n/a | 2 gens, 1536 tok, 14.13 tok/s median, TTFT 451-466 ms, 119.3 s | peak RSS 383.1 MB, HWM 778.4 MB, free 12277.0 MB | 0.04 W mean, 5.28 J, 1.47 mWh, charge 0.0 mAh | peak 105.7 C (nsphvx-2), npu 105.7, cpu 104.9, other 96.5 |
| write-trace1 | n/a | 3 gens, 1721 tok, 11.31 tok/s median, TTFT 160-465 ms, 148.3 s | peak RSS 778.4 MB, HWM 778.4 MB, free 12277.5 MB | 0.04 W mean, 6.84 J, 1.9 mWh, charge 0.0 mAh | peak 106.5 C (nsphvx-1), npu 106.5, cpu 105.3, other 98.0 |
