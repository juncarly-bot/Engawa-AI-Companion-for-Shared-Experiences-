# 実装タスク

- [x] 1. 話し方の方針（lively / calm）と、吹き出し・音声・身体反応の独立したペース（CompanionPolicy、MuseOverlay）
- [x] 2. Appraisal：経緯に基づく怒り・失望・心配・安堵・喜び・驚き。人物の印象に怒り・失望を追加し、Mood（Miru）と BodyMotion に接続
- [x] 3. 再開時の想起（Resume）と、感情を持つ人物の再登場への無言の反応
- [x] 4. 表現豊かなプロンプト（Prompts.LIVELY）と Commentary（定型句・繰り返し・口癖・長文・根拠のない過去）
- [x] 5. 一度の同意で有効化する「一緒に楽しむ設定」と、画面の題名を一回の操作で作品に設定する提案
- [x] 6. 実モデル評価（tools/eval、Qwen3.5 4B/2B/0.8B を llama-server で実行）と5回の改善
- [x] 7. 内蔵向けの比較：短い story 指示と RuleStory（RuleStory を採用）、0.8B/2B では表現豊かな発言を無効化
- [x] 8. JSON モードと寛容な JSON 抽出（実モデルで見つかった不具合）
- [ ] 9. 人による面白さの採点、クラウドの大きなモデルでの評価（API キーが必要）
- [ ] 10. 実際の YouTube・ゲーム・電子書籍と Motorola edge 40 での長時間試験
