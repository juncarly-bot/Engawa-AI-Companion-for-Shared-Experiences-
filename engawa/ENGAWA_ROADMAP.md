# Engawa 開発ロードマップ

[開発状況](DEVELOPMENT_STATUS.md) · [技術ガイド](TECHNOLOGY.md) · [過去の計画](https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-/blob/4a61653882805e7526fa840fd94554c04d16cf7c/engawa/ENGAWA_ROADMAP.md)

2026年12月20日。以下は統合版の検証結果を踏まえた推奨順です。

| 順番 | 作業 | 次へ進む判断材料 |
| --- | --- | --- |
| 1 | [独立監査](https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-/blob/505e3eb48a43009d98877da9b41d97902bb932ca/research/continuous-independent-audit/PRIVACY_AUDIT.md) の High 3件を修正 | 元のプローブと新しい回帰試験で、保存・送信・再起動・古い書き込みを確認 |
| 2 | [Stage 8](https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-/blob/20198ca56bd0b8b09fb4507a07b44ff3a95b390a/research/real-world-cognition-lab/stage8/END_TO_END_REPORT.md) の実時間表とログを照合 | 15・30・60分ごとの遅延、処理落ち、誤反応が追跡可能 |
| 3 | [Android 統合仕様](https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-/blob/71f58dffa4d2f5cd8f6394070f66847debb4702e/engawa/STAGE8_ANDROID_INTEGRATION_SPEC.md) に沿い既存経路と候補を比較 | 未知の作品での見逃し・誤反応、音声欠落、処理負荷、配布条件を確認。改善がないモデルは外す |
| 4 | 発話と身体反応を比較 | 同一場面で LEGACY と SHADOW の実動作が一致。人の評価で重要な発話機会の損失、割り込み、動作の反復を記録 |
| 5 | Motorola edge 40 で長時間試験 | ゲーム・アニメ・勉強・待機で30/60/120分。電池、熱、メモリ、動作中の描画、音声の回り込み、好みを比較 |
| 6 | 配布候補を確認 | 署名・移行・削除・権利・戻し方を確認。許可を得た実 API 試験で用途別の回数と請求額を測る |

[実機試験手順](https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-/blob/505e3eb48a43009d98877da9b41d97902bb932ca/research/continuous-independent-audit/DEVICE_TEST_PROTOCOL.md) · [権利と配布](../RIGHTS_AND_DISTRIBUTION.md)
