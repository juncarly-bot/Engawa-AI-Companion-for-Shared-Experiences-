# Virtual-time replay summary (deterministic simulation, NOT device measurement)

Evidence class: simulated replay with analytical cost model (`simulator/cost_model.py`).
`proxy_index` is a relative weighted sum (baseline per scenario = 100 %), not energy in mJ.


## game_30m

| bundle | captures | OCR calls | a11y sched | draws | main wakeups | YAMNet | ASR | engine loads | alloc MB | important det. | proxy vs base |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| baseline | 679 | 679 | 3698 | 29099 | 26775 | 1144 | 120 | 1 | 8780.3 | 21/40 | 100.0% |
| A_a11y_turbo | 1192 | 1192 | 1904 | 29099 | 25639 | 1144 | 120 | 1 | 15306.9 | 40/40 | 132.3% |
| B_render | 679 | 679 | 3698 | 26157 | 21662 | 1144 | 120 | 1 | 141.8 | 21/40 | 87.0% |
| C_thermal_ocr | 679 | 679 | 3698 | 29099 | 26775 | 1144 | 120 | 1 | 141.8 | 21/40 | 91.0% |
| D_audio_lifecycle | 679 | 679 | 3698 | 29099 | 24885 | 1144 | 120 | 1 | 8638.5 | 21/40 | 74.9% |
| ALL | 1192 | 1192 | 1904 | 26157 | 18636 | 1144 | 120 | 1 | 0.0 | 40/40 | 86.3% |

## game_120m

| bundle | captures | OCR calls | a11y sched | draws | main wakeups | YAMNet | ASR | engine loads | alloc MB | important det. | proxy vs base |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| baseline | 2771 | 2771 | 14699 | 116418 | 107085 | 4601 | 480 | 1 | 35823.0 | 80/160 | 100.0% |
| A_a11y_turbo | 4761 | 4761 | 7524 | 116418 | 102501 | 4601 | 480 | 1 | 61140.7 | 160/160 | 131.1% |
| B_render | 2771 | 2771 | 14699 | 104643 | 86632 | 4601 | 480 | 1 | 569.1 | 80/160 | 86.9% |
| C_thermal_ocr | 2771 | 2771 | 14699 | 116418 | 107085 | 4601 | 480 | 1 | 569.1 | 80/160 | 90.9% |
| D_audio_lifecycle | 2771 | 2771 | 14699 | 116418 | 99525 | 4601 | 480 | 1 | 35253.9 | 80/160 | 75.1% |
| ALL | 4761 | 4761 | 7524 | 104643 | 74488 | 4601 | 480 | 1 | 0.0 | 160/160 | 85.5% |

## video_30m

| bundle | captures | OCR calls | a11y sched | draws | main wakeups | YAMNet | ASR | engine loads | alloc MB | important det. | proxy vs base |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| baseline | 1053 | 1053 | 3531 | 27082 | 28002 | 1708 | 630 | 1 | 13638.9 | 13/20 | 100.0% |
| A_a11y_turbo | 1364 | 1364 | 719 | 27082 | 25534 | 1708 | 630 | 1 | 17595.6 | 20/20 | 112.4% |
| B_render | 1053 | 1053 | 3531 | 23754 | 22812 | 1708 | 630 | 1 | 242.2 | 13/20 | 87.3% |
| C_thermal_ocr | 1053 | 532 | 3531 | 27082 | 27997 | 1703 | 630 | 1 | 241.9 | 13/20 | 79.7% |
| D_audio_lifecycle | 1053 | 1053 | 3531 | 27082 | 26112 | 1708 | 630 | 1 | 13396.7 | 13/20 | 82.4% |
| ALL | 1364 | 612 | 719 | 23754 | 18449 | 1703 | 630 | 1 | 0.0 | 20/20 | 63.2% |

## video_120m

| bundle | captures | OCR calls | a11y sched | draws | main wakeups | YAMNet | ASR | engine loads | alloc MB | important det. | proxy vs base |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| baseline | 4156 | 4156 | 14235 | 108329 | 112065 | 6834 | 2520 | 1 | 53839.6 | 52/80 | 100.0% |
| A_a11y_turbo | 5417 | 5417 | 2989 | 108329 | 102228 | 6834 | 2520 | 1 | 69882.6 | 80/80 | 112.7% |
| B_render | 4156 | 4156 | 14235 | 95011 | 91299 | 6834 | 2520 | 1 | 965.1 | 52/80 | 87.4% |
| C_thermal_ocr | 4156 | 2103 | 14235 | 108329 | 112040 | 6809 | 2520 | 1 | 963.6 | 52/80 | 79.9% |
| D_audio_lifecycle | 4156 | 4156 | 14235 | 108329 | 104505 | 6834 | 2520 | 1 | 52874.5 | 52/80 | 82.2% |
| ALL | 5417 | 2442 | 2989 | 95011 | 73877 | 6809 | 2520 | 1 | 0.0 | 80/80 | 63.4% |

## study_30m

| bundle | captures | OCR calls | a11y sched | draws | main wakeups | YAMNet | ASR | engine loads | alloc MB | important det. | proxy vs base |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| baseline | 334 | 334 | 9882 | 25887 | 31710 | 260 | 0 | 1 | 4320.3 | n/a (no labeled events) | 100.0% |
| A_a11y_turbo | 400 | 400 | 1026 | 25887 | 23062 | 260 | 0 | 1 | 5160.0 | n/a (no labeled events) | 99.8% |
| B_render | 334 | 334 | 9882 | 18862 | 26495 | 260 | 0 | 1 | 71.0 | n/a (no labeled events) | 86.8% |
| C_thermal_ocr | 334 | 93 | 9882 | 25887 | 31710 | 260 | 0 | 1 | 71.0 | n/a (no labeled events) | 82.2% |
| D_audio_lifecycle | 334 | 334 | 9882 | 25887 | 29820 | 260 | 0 | 1 | 4249.3 | n/a (no labeled events) | 62.0% |
| ALL | 400 | 114 | 1026 | 18862 | 15957 | 260 | 0 | 1 | 0.0 | n/a (no labeled events) | 33.7% |

## study_120m

| bundle | captures | OCR calls | a11y sched | draws | main wakeups | YAMNet | ASR | engine loads | alloc MB | important det. | proxy vs base |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| baseline | 1339 | 1339 | 39562 | 103539 | 126831 | 1030 | 0 | 1 | 17318.9 | n/a (no labeled events) | 100.0% |
| A_a11y_turbo | 1605 | 1605 | 4175 | 103539 | 92293 | 1030 | 0 | 1 | 20703.1 | n/a (no labeled events) | 99.8% |
| B_render | 1339 | 1339 | 39562 | 75412 | 105965 | 1030 | 0 | 1 | 283.5 | n/a (no labeled events) | 86.8% |
| C_thermal_ocr | 1339 | 373 | 39562 | 103539 | 126831 | 1030 | 0 | 1 | 283.5 | n/a (no labeled events) | 82.1% |
| D_audio_lifecycle | 1339 | 1339 | 39562 | 103539 | 119271 | 1030 | 0 | 1 | 17035.4 | n/a (no labeled events) | 62.0% |
| ALL | 1605 | 466 | 4175 | 75412 | 63867 | 1030 | 0 | 1 | 0.0 | n/a (no labeled events) | 33.8% |

## idle_30m

| bundle | captures | OCR calls | a11y sched | draws | main wakeups | YAMNet | ASR | engine loads | alloc MB | important det. | proxy vs base |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| baseline | 92 | 92 | 0 | 25349 | 21243 | 36 | 0 | 1 | 1227.7 | n/a (no labeled events) | 100.0% |
| A_a11y_turbo | 92 | 92 | 0 | 25349 | 21243 | 36 | 0 | 1 | 1227.7 | n/a (no labeled events) | 100.0% |
| B_render | 92 | 92 | 0 | 13856 | 15993 | 36 | 0 | 1 | 57.3 | n/a (no labeled events) | 85.6% |
| C_thermal_ocr | 92 | 30 | 0 | 25349 | 21243 | 36 | 0 | 1 | 57.3 | n/a (no labeled events) | 92.8% |
| D_audio_lifecycle | 92 | 92 | 0 | 25349 | 19353 | 36 | 0 | 1 | 1170.5 | n/a (no labeled events) | 42.1% |
| ALL | 92 | 30 | 0 | 13856 | 14103 | 36 | 0 | 1 | 0.0 | n/a (no labeled events) | 23.4% |

## idle_120m

| bundle | captures | OCR calls | a11y sched | draws | main wakeups | YAMNet | ASR | engine loads | alloc MB | important det. | proxy vs base |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| baseline | 362 | 362 | 0 | 101394 | 84981 | 144 | 0 | 1 | 4834.6 | n/a (no labeled events) | 100.0% |
| A_a11y_turbo | 362 | 362 | 0 | 101394 | 84981 | 144 | 0 | 1 | 4834.6 | n/a (no labeled events) | 100.0% |
| B_render | 362 | 362 | 0 | 55424 | 63981 | 144 | 0 | 1 | 229.0 | n/a (no labeled events) | 85.7% |
| C_thermal_ocr | 362 | 120 | 0 | 101394 | 84981 | 144 | 0 | 1 | 229.0 | n/a (no labeled events) | 93.0% |
| D_audio_lifecycle | 362 | 362 | 0 | 101394 | 77421 | 144 | 0 | 1 | 4605.5 | n/a (no labeled events) | 42.0% |
| ALL | 362 | 120 | 0 | 55424 | 56421 | 144 | 0 | 1 | 0.0 | n/a (no labeled events) | 23.4% |

## thermal_ramp_60m

| bundle | captures | OCR calls | a11y sched | draws | main wakeups | YAMNet | ASR | engine loads | alloc MB | important det. | proxy vs base |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| baseline | 709 | 709 | 7322 | 58204 | 52937 | 2305 | 240 | 1 | 9304.6 | 23/80 | 100.0% |
| A_a11y_turbo | 1150 | 1150 | 3733 | 58204 | 50100 | 2305 | 240 | 1 | 14915.2 | 48/80 | 117.1% |
| B_render | 709 | 709 | 7322 | 52318 | 42711 | 2305 | 240 | 1 | 284.4 | 23/80 | 89.8% |
| C_thermal_ocr | 709 | 709 | 7322 | 27023 | 51670 | 1172 | 106 | 1 | 202.6 | 23/80 | 78.8% |
| D_audio_lifecycle | 709 | 709 | 7322 | 58204 | 49157 | 2305 | 240 | 1 | 9020.2 | 23/80 | 68.3% |
| ALL | 1150 | 1150 | 3733 | 26049 | 34827 | 1172 | 106 | 1 | 0.0 | 48/80 | 57.5% |

## mixed_8h

| bundle | captures | OCR calls | a11y sched | draws | main wakeups | YAMNet | ASR | engine loads | alloc MB | important det. | proxy vs base |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| baseline | 7328 | 7328 | 69417 | 328165 | 360574 | 11750 | 3062 | 19 | 95113.8 | 105/213 | 100.0% |
| A_a11y_turbo | 9787 | 9787 | 13260 | 328165 | 308253 | 11750 | 3062 | 19 | 126400.4 | 193/213 | 110.8% |
| B_render | 7328 | 7328 | 69417 | 265301 | 298409 | 11750 | 3062 | 19 | 1883.7 | 105/213 | 87.5% |
| C_thermal_ocr | 7328 | 4367 | 69417 | 304946 | 359092 | 10597 | 2733 | 19 | 1784.0 | 105/213 | 81.9% |
| D_audio_lifecycle | 7326 | 7326 | 69417 | 328165 | 330618 | 11910 | 3062 | 9 | 93300.7 | 105/213 | 74.2% |
| ALL | 9787 | 5854 | 13260 | 246818 | 214571 | 10677 | 2733 | 9 | 98.1 | 193/213 | 57.0% |

## game_8h

| bundle | captures | OCR calls | a11y sched | draws | main wakeups | YAMNet | ASR | engine loads | alloc MB | important det. | proxy vs base |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| baseline | 11055 | 11055 | 58750 | 465659 | 428287 | 18428 | 1920 | 1 | 142924.0 | 313/640 | 100.0% |
| A_a11y_turbo | 19030 | 19030 | 30082 | 465659 | 410012 | 18428 | 1920 | 1 | 244385.5 | 640/640 | 131.2% |
| B_render | 11055 | 11055 | 58750 | 418559 | 346474 | 18428 | 1920 | 1 | 2277.4 | 313/640 | 86.9% |
| C_thermal_ocr | 11055 | 11055 | 58750 | 465659 | 428287 | 18428 | 1920 | 1 | 2277.4 | 313/640 | 90.9% |
| D_audio_lifecycle | 11055 | 11055 | 58750 | 465659 | 398047 | 18428 | 1920 | 1 | 140646.6 | 313/640 | 75.1% |
| ALL | 19030 | 19030 | 30082 | 418559 | 297959 | 18428 | 1920 | 1 | 0.0 | 640/640 | 85.5% |

## study_8h

| bundle | captures | OCR calls | a11y sched | draws | main wakeups | YAMNet | ASR | engine loads | alloc MB | important det. | proxy vs base |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| baseline | 5331 | 5331 | 158503 | 414147 | 507651 | 4120 | 0 | 1 | 68957.5 | n/a (no labeled events) | 100.0% |
| A_a11y_turbo | 6418 | 6418 | 16873 | 414147 | 369560 | 4120 | 0 | 1 | 82786.8 | n/a (no labeled events) | 100.0% |
| B_render | 5331 | 5331 | 158503 | 301600 | 424190 | 4120 | 0 | 1 | 1134.2 | n/a (no labeled events) | 86.8% |
| C_thermal_ocr | 5331 | 1489 | 158503 | 414147 | 507651 | 4120 | 0 | 1 | 1134.2 | n/a (no labeled events) | 82.2% |
| D_audio_lifecycle | 5331 | 5331 | 158503 | 414147 | 477411 | 4120 | 0 | 1 | 67823.3 | n/a (no labeled events) | 61.9% |
| ALL | 6418 | 1854 | 16873 | 301600 | 255859 | 4120 | 0 | 1 | 0.0 | n/a (no labeled events) | 33.8% |

## Seed sensitivity (30 min, 5 seeds): important-event detection %

| scenario::bundle | mean % | min % | max % | captures mean | proxy mean |
|---|---:|---:|---:|---:|---:|
| game::baseline | 46.0 | 40.0 | 52.5 | 694.0 | 387621.0 |
| game::A_a11y_turbo | 100.0 | 100.0 | 100.0 | 1187.2 | 506814.2 |
| game::ALL | 100.0 | 100.0 | 100.0 | 1187.2 | 330459.2 |
| video::baseline | 65.0 | 50.0 | 75.0 | 1057.4 | 574513.6 |
| video::A_a11y_turbo | 100.0 | 100.0 | 100.0 | 1350.2 | 641457.5 |
| video::ALL | 100.0 | 100.0 | 100.0 | 1350.2 | 360592.9 |
| thermal_ramp::baseline | 38.5 | 30.0 | 45.0 | 551.0 | 352661.0 |
| thermal_ramp::A_a11y_turbo | 87.0 | 85.0 | 90.0 | 881.0 | 432159.0 |
| thermal_ramp::ALL | 87.0 | 85.0 | 90.0 | 881.0 | 251747.5 |
