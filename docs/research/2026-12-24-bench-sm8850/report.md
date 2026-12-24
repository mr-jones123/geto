# Benchmark report

Device: SM8850 | 16 | MemTotal:       23760480 kB

## Model quality

| run | class | quality |
| --- | --- | --- |
| base-cpu | PerfTest | n/a |
| base-gpu | PerfTest | n/a |
| base-htp | PerfTest | n/a |
| d1-htp0 | D1EvalTest | typeAcc 0.690 hit 0.533 scroll 0.389 |
| eval-htp0 | EvalTest | eval 11/12 |
| shell01-r16-exec | EvalTest | eval 0/1 |
| shell01-r16 | EvalTest | eval 0/1 |
| spec-cpu | PerfTest | n/a |
| spec-htp | PerfTest | n/a |

## Speed and memory

| run | speed | memory |
| --- | --- | --- |
| base-cpu | 9.27 tok/s, TTFT 635.5 ms, total 14333.8 ms | peak RSS 3254.1 MB, HWM 3254.5 MB, free 19164.1 MB |
| base-gpu | 12.87 tok/s, TTFT 1729.0 ms, total 11598.0 ms | peak RSS 789.9 MB, HWM 1145.6 MB, free 19149.4 MB |
| base-htp | 13.81 tok/s, TTFT 137.3 ms, total 9336.4 ms | peak RSS 396.8 MB, HWM 790.7 MB, free 18845.3 MB |
| d1-htp0 | 1357.4 ms/decision, prefill 1342.5 ms, 6462 tokens | peak RSS 396.3 MB, HWM 593.3 MB, free 19747.5 MB |
| eval-htp0 | n/a | peak RSS 396.3 MB, HWM 791.5 MB, free 19704.6 MB |
| shell01-r16-exec | n/a | peak RSS 394.8 MB, HWM 790.6 MB, free 19672.6 MB |
| shell01-r16 | n/a | peak RSS 789.8 MB, HWM 789.8 MB, free 19642.3 MB |
| spec-cpu | 12.83 tok/s, TTFT 641.0 ms, total 10542.8 ms | peak RSS 4265.8 MB, HWM 4271.0 MB, free 19165.8 MB |
| spec-htp | 7.91 tok/s, TTFT 179.2 ms, total 16230.3 ms | peak RSS 791.4 MB, HWM 791.4 MB, free 19740.9 MB |

## Battery and energy

| run | duration s | battery |
| --- | ---: | --- |
| base-cpu | 19.9 | 0.04 W mean, 0.6 J, 0.17 mWh, charge 0.0 mAh |
| base-gpu | 40.3 | 0.02 W mean, 0.66 J, 0.18 mWh, charge 0.0 mAh |
| base-htp | 15.9 | 0.03 W mean, 0.26 J, 0.07 mWh, charge 0.0 mAh |
| d1-htp0 | 145.9 | 0.04 W mean, 6.42 J, 1.78 mWh, charge 0.0 mAh |
| eval-htp0 | 726.2 | 0.03 W mean, 22.75 J, 6.32 mWh, charge 0.0 mAh |
| shell01-r16-exec | 225.3 | 0.03 W mean, 6.66 J, 1.85 mWh, charge 0.0 mAh |
| shell01-r16 | 168.7 | 0.04 W mean, 5.97 J, 1.66 mWh, charge 0.0 mAh |
| spec-cpu | 14.9 | 0.05 W mean, 0.53 J, 0.15 mWh, charge 0.0 mAh |
| spec-htp | 26.1 | 0.03 W mean, 0.66 J, 0.18 mWh, charge 0.0 mAh |

## Thermal behavior

| run | peak | top zones |
| --- | ---: | --- |
| base-cpu | 100.4 C | cpu 100.4, modem 91.1, other 70.9, ddr 67.2 |
| base-gpu | 99.3 C | cpu 99.3, modem 83.0, gpu 76.8, ddr 71.0 |
| base-htp | 72.9 C | npu 72.9, cpu 66.3, other 60.5, modem 58.5 |
| d1-htp0 | 105.4 C | npu 105.4, cpu 102.4, modem 91.9, other 76.8 |
| eval-htp0 | 105.4 C | npu 105.4, modem 91.5, cpu 88.8, ddr 85.7 |
| shell01-r16-exec | 106.2 C | npu 106.2, modem 89.2, cpu 86.1, ddr 82.2 |
| shell01-r16 | 105.8 C | npu 105.8, modem 89.9, cpu 86.8, ddr 83.4 |
| spec-cpu | 104.2 C | cpu 104.2, modem 94.2, other 73.6, ddr 69.1 |
| spec-htp | 96.1 C | npu 96.1, cpu 79.9, modem 69.0, other 58.8 |

## Aggregate

| run | quality | speed | memory | energy | thermal |
| --- | --- | --- | --- | --- | --- |
| base-cpu | n/a | 9.27 tok/s, TTFT 635.5 ms, total 14333.8 ms | peak RSS 3254.1 MB, HWM 3254.5 MB, free 19164.1 MB | 0.04 W mean, 0.6 J, 0.17 mWh, charge 0.0 mAh | peak 100.4 C (cpu-0-4-1), cpu 100.4, modem 91.1, other 70.9 |
| base-gpu | n/a | 12.87 tok/s, TTFT 1729.0 ms, total 11598.0 ms | peak RSS 789.9 MB, HWM 1145.6 MB, free 19149.4 MB | 0.02 W mean, 0.66 J, 0.18 mWh, charge 0.0 mAh | peak 99.3 C (cpu-1-0-1), cpu 99.3, modem 83.0, gpu 76.8 |
| base-htp | n/a | 13.81 tok/s, TTFT 137.3 ms, total 9336.4 ms | peak RSS 396.8 MB, HWM 790.7 MB, free 18845.3 MB | 0.03 W mean, 0.26 J, 0.07 mWh, charge 0.0 mAh | peak 72.9 C (nsphvx-1), npu 72.9, cpu 66.3, other 60.5 |
| d1-htp0 | typeAcc 0.690 hit 0.533 scroll 0.389 | 1357.4 ms/decision, prefill 1342.5 ms, 6462 tokens | peak RSS 396.3 MB, HWM 593.3 MB, free 19747.5 MB | 0.04 W mean, 6.42 J, 1.78 mWh, charge 0.0 mAh | peak 105.4 C (nsphmx-1), npu 105.4, cpu 102.4, modem 91.9 |
| eval-htp0 | eval 11/12 | n/a | peak RSS 396.3 MB, HWM 791.5 MB, free 19704.6 MB | 0.03 W mean, 22.75 J, 6.32 mWh, charge 0.0 mAh | peak 105.4 C (nsphvx-1), npu 105.4, modem 91.5, cpu 88.8 |
| shell01-r16-exec | eval 0/1 | n/a | peak RSS 394.8 MB, HWM 790.6 MB, free 19672.6 MB | 0.03 W mean, 6.66 J, 1.85 mWh, charge 0.0 mAh | peak 106.2 C (nsphvx-2), npu 106.2, modem 89.2, cpu 86.1 |
| shell01-r16 | eval 0/1 | n/a | peak RSS 789.8 MB, HWM 789.8 MB, free 19642.3 MB | 0.04 W mean, 5.97 J, 1.66 mWh, charge 0.0 mAh | peak 105.8 C (nsphvx-2), npu 105.8, modem 89.9, cpu 86.8 |
| spec-cpu | n/a | 12.83 tok/s, TTFT 641.0 ms, total 10542.8 ms | peak RSS 4265.8 MB, HWM 4271.0 MB, free 19165.8 MB | 0.05 W mean, 0.53 J, 0.15 mWh, charge 0.0 mAh | peak 104.2 C (cpu-0-4-1), cpu 104.2, modem 94.2, other 73.6 |
| spec-htp | n/a | 7.91 tok/s, TTFT 179.2 ms, total 16230.3 ms | peak RSS 791.4 MB, HWM 791.4 MB, free 19740.9 MB | 0.03 W mean, 0.66 J, 0.18 mWh, charge 0.0 mAh | peak 96.1 C (nsphvx-2), npu 96.1, cpu 79.9, modem 69.0 |
