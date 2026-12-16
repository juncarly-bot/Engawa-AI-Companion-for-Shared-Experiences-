# 実装タスク

- [x] 1. PR #4 と Issue #5 の確認。integration/engawa-experience から feature/daily-life を作成し、物語記憶の続き（c8b072c、aa6f866）を取り込む
- [x] 2. Predictions と NarrativeMemory への接続（提案の検証、判定、期限切れ、感情、プロンプト、保存、作品削除の連鎖）
- [x] 3. LifeSupport・UsageReader・PersonaLines（端末内の集計と判断、口調の分離）
- [x] 4. Diary（材料の収集、本文、書き直しの検証、Book の保存・検索・訂正・削除・連鎖・想起）
- [x] 5. MuseOverlay・ChatPanel・Store・MainActivity への統合（3分ごとの集計、声かけ、日記の自動作成、会話の文脈、設定、日記画面、デバッグ表示）
- [x] 6. 東北イタコを面倒見のよい姉に
- [x] 7. JVM 試験（PredictionsTest、LifeSupportTest、DiaryTest）と Android 試験（DailyLifeTest）
- [x] 8. tools/eval に予想・答え合わせ・日記の書き直しの指標を追加し、実モデル（Qwen3.5 4B）で実行
- [ ] 9. Motorola edge 40 実機で UsageStats の精度、声かけの頻度と受け止め方、電池への影響
- [ ] 10. 人による採点（予想の面白さ、日記の自然さ、注意の言い方）
- [ ] 11. 任意：画面上の対象の指さし
