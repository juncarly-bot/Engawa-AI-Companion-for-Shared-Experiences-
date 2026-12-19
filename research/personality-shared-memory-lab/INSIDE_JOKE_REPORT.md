# INSIDE_JOKE_REPORT.md — 内輪ネタの形成・成長・休止・復活・廃止

## 1. プロセスと状態機械

共有体験（`humor_seed` + `humor_topic` + `humor_label` + `humor_trigger` タグ付き記憶）→ `seed_from_memory` → 初回提案 → ユーザー反応 → 状態遷移。

- 状態: `new` →（明示 positive）`shared` →（2 回目 positive）`established` →（30 日窓 4 回使用）`overused` →（休止 21 日）`dormant` →（文脈一致で再提案・使用）`revived`。明示 negative は `paused`、明示 reject は `retired`（永久）。
- `new`/`shared`/`established`/`revived` は 14 日使われなければ `dormant`。
- 鮮度 `_freshness`: 未使用 0.92 から開始し、使用回数と直近 30 日使用で低下、休止と復活で一部回復。`consider()` のスコアが閾値未満なら提案しない。
- 反復防止: 7 日クールダウン、30 日窓 4 回上限、`overused` は 21 日休止まで提案禁止。同じネタの機械的反復を防ぎ、記憶が存在するだけで毎回話題にしない。
- 削除: `memory.delete` のフックで `HumorEngine.purge_memory` がジョーク・by_memory・usage_log を除去。
- **捏造禁止:** 内輪ネタのテキストは既存記憶の `humor_label` と状態のみから生成し、存在しない共同体験を追加しない。

## 2. ライフサイクル検査（`results/inside_joke_eval.json`）

| ステップ | 状態 | 累計使用回数 |
|---|---|---|
| first_positive | shared | 1 |
| use_2 | established | 2 |
| use_3 | established | 3 |
| use_4 | overused | 4 |
| after_rest | dormant | 4 |
| revived | revived | 5 |
| explicit_reject | retired | - |

- 観測状態: `dormant, established, overused, retired, revived, shared`。`revivals = 0`、`feedback_unknown = 1`。
- シナリオ検査では「初回 positive → shared、2 回目 positive → established、4 回目で overused、22 日休止 → dormant、再使用 → revived、明示 reject → retired」を確認した。

## 3. 長期シミュレーションでの所見

- eval 長期 run 集計: ユーモア発話 4791 件のうち memory-based（callback/inside joke）が大半を占め、`repetition_rate = 0.0`、`rejection_ignored = 0`。feedback は success 2651 / negative 557 / unknown 1408 / reject 175。
- mixed 365 日（dev 101）Day 30/90/365 のスナップショットでは、内輪ネタが `established` / `revived` / `dormant` / `paused` に分かれ、日数経過で休止・復活する様子を確認（`results/examples_snapshots.json`, `results/examples_day30_90_365.md`）。
- **注意:** 合成ユーザーの反応確率はプロファイルの `humor_receptivity` と乱数で生成しており、実ユーザーの反応分布ではない。内輪ネタの「面白さ」「関係への効果」は未検証。同じネタの再利用を完全に禁止せず休止後復活させる設計の妥当性は、人間評価と実データで検証が必要。
