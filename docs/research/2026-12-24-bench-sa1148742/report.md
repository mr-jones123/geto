# Benchmark report

Device: SM8975 | 17 | MemTotal:       15572396 kB

## Model quality

| run | class | quality |
| --- | --- | --- |
| eval-htp0b | EvalTest | eval 11/12 |
| eval-htp0c | EvalTest | eval 12/12 |
| shell01-fixed | EvalTest | eval 1/1 |
| write02-fixed | EvalTest | eval 1/1 |

## Speed and memory

| run | speed | memory |
| --- | --- | --- |
| eval-htp0b | n/a | peak RSS 337.5 MB, HWM 759.6 MB, free 11735.6 MB |
| eval-htp0c | n/a | peak RSS 337.3 MB, HWM 759.3 MB, free 11661.3 MB |
| shell01-fixed | n/a | peak RSS 384.6 MB, HWM 808.8 MB, free 11269.7 MB |
| write02-fixed | n/a | peak RSS 371.2 MB, HWM 803.5 MB, free 11687.0 MB |

## Battery and energy

| run | duration s | battery |
| --- | ---: | --- |
| eval-htp0b | 564.5 | 0.03 W mean, 16.14 J, 4.48 mWh, charge 0.0 mAh |
| eval-htp0c | 556.1 | 0.03 W mean, 15.88 J, 4.41 mWh, charge 0.0 mAh |
| shell01-fixed | 81.0 | 0.02 W mean, 2.06 J, 0.57 mWh, charge 0.0 mAh |
| write02-fixed | 61.5 | 0.03 W mean, 1.61 J, 0.45 mWh, charge 0.0 mAh |

## Thermal behavior

| run | peak | top zones |
| --- | ---: | --- |
| eval-htp0b | 102.8 C | npu 102.8, modem 87.4, ddr 79.9, cpu 79.8 |
| eval-htp0c | 104.1 C | npu 104.1, modem 87.4, cpu 80.7, ddr 79.6 |
| shell01-fixed | 106.7 C | cpu 106.7, npu 103.1, modem 91.5, ddr 84.6 |
| write02-fixed | 94.3 C | npu 94.3, modem 81.5, ddr 72.1, cpu 70.7 |

## Aggregate

| run | quality | speed | memory | energy | thermal |
| --- | --- | --- | --- | --- | --- |
| eval-htp0b | eval 11/12 | n/a | peak RSS 337.5 MB, HWM 759.6 MB, free 11735.6 MB | 0.03 W mean, 16.14 J, 4.48 mWh, charge 0.0 mAh | peak 102.8 C (nspvxu-2), npu 102.8, modem 87.4, ddr 79.9 |
| eval-htp0c | eval 12/12 | n/a | peak RSS 337.3 MB, HWM 759.3 MB, free 11661.3 MB | 0.03 W mean, 15.88 J, 4.41 mWh, charge 0.0 mAh | peak 104.1 C (nspvxu-1), npu 104.1, modem 87.4, cpu 80.7 |
| shell01-fixed | eval 1/1 | n/a | peak RSS 384.6 MB, HWM 808.8 MB, free 11269.7 MB | 0.02 W mean, 2.06 J, 0.57 mWh, charge 0.0 mAh | peak 106.7 C (cpu-6-0), cpu 106.7, npu 103.1, modem 91.5 |
| write02-fixed | eval 1/1 | n/a | peak RSS 371.2 MB, HWM 803.5 MB, free 11687.0 MB | 0.03 W mean, 1.61 J, 0.45 mWh, charge 0.0 mAh | peak 94.3 C (nspvxu-1), npu 94.3, modem 81.5, ddr 72.1 |
