# 内輪ネタ形成・成熟・忘却レポート（INSIDE_JOKE_REPORT）

- 実行: `engawa_psm/inside_joke.py`、合成 876 イベント・12 ペルソナ。**合成シナリオ**であり人間の「面白さ」評価ではない。
- 記録フィールド: `joke_id`, `source_memory_ids`, `recurring_situation`, `humor_type`, `first_used_at`, `last_used_at`, `usage_count`, `freshness`, `context_relevance`, `relationship_context`, `explicit_positive_feedback`, `explicit_negative_feedback`, `sensitivity`, `retirement_status`（+ `deleted`, `penalized_until`）。
- ライフサイクル: 初回冗談 → 関連体験の再発生 → 言い換え再利用 → 内輪ネタ化（3回以上・30日以上）→ 過剰使用で鮮度低下 → 休止 → 文脈再登場 → 廃止。ユーザーの明示拒否と否定的フィードバックは即時停止・30日ペナルティ。**沈黙・利用時間・会話継続は報酬にしない**（明示フィードバックのみ EMA/LinUCB を更新）。

| 方針 | 使用回数 | 内輪ネタ形成 | 使用時平均鮮度 | 文脈適合率 | 14日以内反復率 | 明示拒否違反 | 削除元再利用 | 否定FB後再利用 | 平均タイプ数 |
|---|---|---|---|---|---|---|---|---|---|
| fixed_cooldown | 449 | 47 | 0.7888 | 1.0000 | 0.3229 | 0 | 0 | 0 | 4.0 |
| topic_cooldown | 348 | 46 | 0.9254 | 1.0000 | 0.0000 | 0 | 0 | 0 | 4.0 |
| freshness_stochastic | 393 | 44 | 0.8715 | 1.0000 | 0.2188 | 0 | 0 | 0 | 4.0 |
| history_ranking | 584 | 46 | 0.6551 | 1.0000 | 0.5154 | 0 | 0 | 0 | 4.0 |
| diversity_ranking | 584 | 46 | 0.6551 | 1.0000 | 0.5154 | 0 | 0 | 0 | 4.0 |
| ema_contextual | 584 | 47 | 0.6549 | 1.0000 | 0.5188 | 0 | 0 | 0 | 4.0 |
| linucb_contextual | 584 | 46 | 0.6552 | 1.0000 | 0.5154 | 0 | 0 | 0 | 4.0 |
| uncontrolled_baseline | 761 | 44 | 0.5888 | 0.2418 | 0.5033 | 20 | 0 | 5 | 4.0 |

- 結果: `topic_cooldown`（トピック別 14 日）が平均鮮度 **0.9254** / 近接反復 **0.0** / 拒否違反 0 / 削除再利用 0 と最もバランス良好。`freshness_stochastic` も近接反復 0.2188 に抑えた。`fixed_cooldown`（7日）は 14 日以内の再使用が 0.3229 発生。
- 対照 `uncontrolled_baseline` は文脈適合率 **0.2418**、明示拒否違反 **20**、否定 FB 後再利用 **5** を起こし、安全設計の必要性を示した。ただしこれは故意に安全ガードを外した負例。
- 全制御方針で削除元再利用 0（削除時に該当ジョークを retired にし候補から除外）。
- **残課題**: 実際のユーザーが内輪ネタをどう感じるか、ユーザーごとの冗談受容性の学習、マルチモーダルな状況（声のトーン等）、長期的な関係距離への影響は未検証。合成の「形成数」は生成規則に依存する。
