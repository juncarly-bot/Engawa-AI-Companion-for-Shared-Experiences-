# 実装タスク

- [x] 1. 既存実装・ブランチ・CI 結果の調査と分類（requirements.md 0章）
- [x] 2. P0 端末内イベント検出 `EventDetector` と単体テスト
- [x] 3. P0 状況モデル `ContextEngine`（観測と推測の区別、情報源の状態、割り込み保持）
- [x] 4. P0 呼び出し判定と最終行動 `CompanionPolicy`（7種類の行動、沈黙を含む）
- [x] 5. P0 割り込み防止（利用者の発話、再生音の会話、緊迫、応答到着時の再確認、読み上げの抑制）
- [x] 6. P0 デバッグ：`DecisionTrace` と「AI の判断トレース」画面、`CallBudget` の集計
- [x] 7. P0 MuseOverlay への統合（既存の間隔・同一画面判定・視覚取得・記憶候補を維持）
- [x] 8. P1 記憶 v2（確信度・無効化・層の表示・推測ラベル・想起スコア）と移行テスト
- [x] 9. P1 関係性記憶 `SharedHistory` と記憶画面での確認・消去
- [x] 10. P1 感情ラベルと「集中」状態、プロンプトでの事実との分離
- [x] 11. 指示書 13 章のシナリオテスト（JVM）と Android テストの追加
- [x] 12. GitHub Actions でのビルド・単体テスト・lint・Android 15 テスト・APK 生成
- [ ] 13. 実機（Motorola edge 40）で実ゲーム・実動画・ライブ再生音・電池を検証
- [ ] 14. P1 動画の登場人物・出来事の継続追跡（ViewingSession と ContextEngine の統合）
- [ ] 15. P1 音響：YAMNet 等による音楽・効果音の分類（OSS_DEPENDENCIES.md の保留事項）
- [ ] 16. P2 表情とアニメーションの高度な連携、口パクの改善
