# Engawa 開発状況・ブランチ索引

[概要](../README.md) · [技術ガイド](TECHNOLOGY.md) · [ビルド](README.md) · [次の検証](ENGAWA_ROADMAP.md)

**2026年12月20日**　開発の参照点は [統合版 4e84057](https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-/blob/4e840575fdbb6b5bd3e72ede9ccd37a805daac21/engawa/PHASE13_EMBODIED_SPEECH_GATE_INTEGRATION.md)。公開試験版、統合コード、研究の検証範囲を分けています。数値は各コミットの報告値です。

## 何がどこにあるか

| 段階・固定資料 | 進んだこと | 適用範囲 |
| --- | --- | --- |
| [公開 v0.5.1-preview](https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-/releases/tag/v0.5.1-preview) | 旧構成での共同鑑賞 | 後続の開発機能を含む配布版ではない |
| [Phase 8～10](https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-/blob/4a61653882805e7526fa840fd94554c04d16cf7c/README.md) | 5タブ、端末内の判断、SQLite への記憶集約、発言の繰り返し抑制 | 当時の検証履歴。Phase 10 最終結果は次行の基準値を参照 |
| [Phase 11 · 1c91ef1](https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-/blob/1c91ef1b55f419402c7b66565f73e26776ba2bbd/engawa/PHASE11_ANDROID_REPORT.md) | 検索の再設計、世界モデル、事実・推測の分離 | 高度な検索は任意 |
| [Phase 12 · b7cb0f6](https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-/blob/b7cb0f60e0e334beb173037961c72da8a6b9b2ed/engawa/EMBODIED_INTELLIGENCE_INTEGRATION.md) | 個人適応、身体動作の調停・余韻・割り込み、口形の保護 | HYBRID は既定 OFF |
| [Phase 13 · 7058105](https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-/blob/70581056cbc60aff52919bf7e546b9afe5d3bd6c/engawa/PHASE13_ANDROID_REPORT.md) | 根拠の撤回、予想の訂正、人物の目的や感情の追跡 | 追加認知は既定 OFF |
| [発話モデル · 38d4ad5](https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-/blob/38d4ad559eaedc7407ec6d40ddb43f2ee8173ec3/spontaneous-speech-gate/README.md) | 22特徴から静観・無言反応・相談を分類 | 合成教師での試験 |
| [統合 · 4e84057](https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-/blob/4e840575fdbb6b5bd3e72ede9ccd37a805daac21/engawa/PHASE13_EMBODIED_SPEECH_GATE_INTEGRATION.md) | Phase 12・13と発話ゲートを接続 | LEGACY 既定、SHADOW は開発時の比較専用 |
| [認識研究 · 20198ca](https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-/blob/20198ca56bd0b8b09fb4507a07b44ff3a95b390a/research/real-world-cognition-lab/stage8/FINAL_REPORT.md) | 視覚・聴覚・追跡・融合・蒸留の比較 | T4、VM の CPU、代理評価を含む |
| [Android 選抜 · 71f58df](https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-/blob/71f58dffa4d2f5cd8f6394070f66847debb4702e/engawa/STAGE8_ANDROID_INTEGRATION_SPEC.md) | 33ファイルを選別し、22特徴の入力契約と受け入れ試験を定義 | 仕様のみ。新規コード・モデル同梱なし |
| [描画試作 · 6cfc0c4](https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-/blob/6cfc0c42fe89d6d7e3efa8c6038bbd023006fd2e/character-animation-engine/TEST_RESULTS.md) | 8チャンネルの独立制御 | Android 統合前 |
| [独立監査 · 505e3eb](https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-/blob/505e3eb48a43009d98877da9b41d97902bb932ca/research/continuous-independent-audit/PRIVACY_AUDIT.md) | プライバシーと記憶削除の再現試験 | 修正を確認するには同一条件で再試験が必要 |

## 試験の読み方

| 試験 | 結果 | 解釈 |
| --- | --- | --- |
| Phase 12 身体反応 | B 54/56、HYBRID 56/56 | 定義した場面の検査。自然さの人手評価は別 |
| Phase 12 エミュレーター | 30分、発話中1,259フレーム、口形描画漏れ0 | 平均描画ループ8.422回/秒は実機の動画 FPS とは異なる |
| 統合 JVM | 553件＋認知6件＋接続7件＝566件、失敗・スキップ0 | lint 0 errors / 40 warnings。端末テストはコンパイル確認 |
| Stage 8 連続動画 | オフライン15・30・60分の表あり | 最終報告は実時間3本完走と記載。[詳細表](https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-/blob/20198ca56bd0b8b09fb4507a07b44ff3a95b390a/research/real-world-cognition-lab/stage8/END_TO_END_REPORT.md)には未記入の箇所があり、各回の実時間結果は照合待ち |

## 安全性と公開判断

独立監査の13件は High 3、Medium 6、Low 4。PS 系8件に加え、記憶の確信度・保存処理など SRC 系5件を含みます。[監査の進捗と証拠](https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-/tree/505e3eb48a43009d98877da9b41d97902bb932ca/research/continuous-independent-audit)

| 優先度 | 問題 | 確認したい結果 |
| --- | --- | --- |
| High · PS-01 | 機密情報を見逃す | 保存と送信の両経路でマスクし、一般の数字の誤検出も測る |
| High · PS-02 | 削除中断後に記憶が残る | 強制終了後に再起動しても全削除・作品削除が完了する |
| High · PS-03 | 古い保存処理で記憶が復活する | 削除前に予約した遅延保存を棄却する |
| Medium · PS-04〜06 | 削除の一部失敗、広いアプリ許可範囲、入力や取り込み情報の再送 | 中断時の整合性、許可範囲、再利用時の保護を確認 |
| Low · PS-07〜08 | 画面消灯時の再保存、作品に紐づかない派生記録 | 消灯競合と旧データ移行後の削除を検証 |

統合報告では監査項目の修正は対象外です。機密データを含む日常利用には注意してください。

[過去のブランチ・PR 索引](https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-/blob/4a61653882805e7526fa840fd94554c04d16cf7c/engawa/DEVELOPMENT_STATUS.md) · [研究・デザイン履歴](RESEARCH_HISTORY.md) · [費用監査](https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-/blob/505e3eb48a43009d98877da9b41d97902bb932ca/research/continuous-independent-audit/API_COST_AUDIT.md)
