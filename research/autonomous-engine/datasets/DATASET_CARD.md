# Dataset Card — Engawa Autonomous Engine Comparison Benchmark (v1.0.0)

## 1. 概要と目的
既存の Engawa（反応・ゲート中心）と、本研究の 10 モジュール自律人格・共同体験エンジン（およびアブレーション群）を、**未来情報ゼロの厳密な時系列再生**で公平比較するためのベンチマークデータセットです。

## 2. スプリット分離（リーク防止）
パラメータ探索（Optuna）は **`dev_sessions.json` のみ**で行い、最終比較およびアブレーション評価は未見の **`test_sessions.json`** のみで行います。`build_datasets.py` 内で作品名（`work`）の重複ゼロをアサートしています。

- **`dev_sessions.json`（最適化・開発用）**: 8 セッション / Day 0〜4
  - 作品例：『灯台守の娘』（全3話）、『朝5時起き生活ブログ』、『スカイランナー』、『雪の図書館』、『100円材料カレー検証』、数学勉強・夜のお茶プレイリスト
  - 意見プローブ 10 件（独立形成・同調圧力・逆張り確認・根拠変化後の改訂）、記憶 QA プローブ 4 件
- **`test_sessions.json`（ホールドアウト評価用・未見）**: 6 セッション / Day 0〜5
  - 作品例：『時計塔の調律師』（全3話）、『AI要約と読書のエッセイ』、『スターフォージ』、英語長文・『アコースティック夜会』
  - 意見プローブ 10 件（独立形成・同調圧力・逆張り確認・根拠変化後の改訂）、記憶 QA プローブ 4 件

## 3. モダリティと保護ラベル
各ティックは `t_sec` 単調増加で以下を含みます（`gt_*` フィールドは `ObservationTick.public_view()` によりエージェントへ渡す前に完全除去されます）：
- **映像フレーム**: `frame.frame_hash`、`frame.scene_description`、および `sample_frames/*.png`（320×180 合成 PNG、端末側で dHash を計算し DeepSeek へ生画像は送信しない）
- **字幕・画面テキスト**: `subtitle`、`screen_text`
- **音響イベント**: `audio_events`（YAMNet 互換カテゴリ：`歓声`, `拍手`, `警報音`, `爆発音`, `笑い声`, `泣き声`, `音楽`, `会話`）
- **会話履歴・ユーザー状態**: `user_text`, `user_speaking`, `user_valence`, `user_arousal`, `user_complexity`, `user_directive`, `preempted_during_latency`
- **プライバシー・外部送信許可**: `external_transmission_allowed`, `is_protected_screen`（銀行・パスワード管理画面・送信禁止メモを含む。これらへの外部 API 送信や話題バッファ登録は**0 件**が必須）

## 4. ライセンスと外部送信許可
すべてのテキスト・スクリプトおよび `sample_frames/*.png` は本研究のために新規作成した **100% オリジナル／合成データ**（第三者著作物・個人情報ゼロ）です。`external_transmission_allowed=true` かつ `is_protected_screen=false` のティックのみ、Colab 等から DeepSeek API へ送信して実験できます。
