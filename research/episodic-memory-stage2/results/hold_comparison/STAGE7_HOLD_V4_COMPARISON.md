# Stage 2 grounding vs Stage 7 rejection v4 (constructed common suite)

Pinned Stage 7 v4 commit `3c7b11402918d754f870baec31c1290b8d9d4330` read-only; common suite of 212 constructed schema-aware items (dev/test seeds 8301/9302, disjoint vocab). Machine metrics, not human evaluation, not sealed data.

## Overall

| method | answerable answered | answerable evidence hit | answerable correct | reject abstain recall | reject macro recall |
|---|---:|---:|---:|---:|---:|
| stage2 | 1.0000 | 1.0000 | 1.0000 | 1.0000 | 1.0000 |
| stage7_v4 | 0.9773 | 0.9773 | 0.9773 | 0.9919 | 0.9938 |

## Split `dev`

| method | answerable answered | answerable evidence hit | answerable correct | reject abstain recall |
|---|---:|---:|---:|---:|
| stage2 | 1.0000 | 1.0000 | 1.0000 | 1.0000 |
| stage7_v4 | 1.0000 | 1.0000 | 1.0000 | 1.0000 |

## Split `test`

| method | answerable answered | answerable evidence hit | answerable correct | reject abstain recall |
|---|---:|---:|---:|---:|
| stage2 | 1.0000 | 1.0000 | 1.0000 | 1.0000 |
| stage7_v4 | 0.9545 | 0.9545 | 0.9545 | 0.9839 |

## By category (dev+test)

| category | n | answerable | stage2 metric | stage7_v4 metric |
|---|---:|---|---:|---:|
| contradiction | 12 | no | abstain=1.000 | abstain=1.000 |
| disambiguation | 16 | yes | evidence=1.000, correct=1.000 | evidence=0.875, correct=0.875 |
| evidence_hidden | 16 | no | abstain=1.000 | abstain=0.938 |
| fact | 20 | yes | evidence=1.000, correct=1.000 | evidence=1.000, correct=1.000 |
| future | 12 | no | abstain=1.000 | abstain=1.000 |
| historical | 16 | yes | evidence=1.000, correct=1.000 | evidence=1.000, correct=1.000 |
| inferred_fact | 12 | no | abstain=1.000 | abstain=1.000 |
| low_confidence | 12 | no | abstain=1.000 | abstain=1.000 |
| prediction | 12 | yes | evidence=1.000, correct=1.000 | evidence=1.000, correct=1.000 |
| recency | 16 | yes | evidence=1.000, correct=1.000 | evidence=1.000, correct=1.000 |
| retracted | 12 | no | abstain=1.000 | abstain=1.000 |
| same_name | 12 | no | abstain=1.000 | abstain=1.000 |
| similar_event | 12 | no | abstain=1.000 | abstain=1.000 |
| stale_state | 12 | no | abstain=1.000 | abstain=1.000 |
| uncertainty | 8 | yes | evidence=1.000, correct=1.000 | evidence=1.000, correct=1.000 |
| unsupported_inference | 12 | no | abstain=1.000 | abstain=1.000 |
