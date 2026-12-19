# Long-Video Teacher Lab

Engawa の長編動画理解に特化した独立研究（Stage7 とは別ブランチ・別作業環境）。
大きな視覚言語モデル（教師）の長編理解を比較・情報量スケーリングし、その理解結果を Android の軽量認知エンジンが扱える構造化イベント（Narrative Event Profile v1 / Engawa Common Event v1 投影）へ変換する方式を検証した。

- ブランチ: `research/long-video-teacher-lab`
- 起点: `origin/research/perception-stage6` `4ce1af3736bcb82070041771b3093e065d343c3a`
- 主な結論: `FINAL_REPORT_JA.md`
- 予算・残高: `CU_USAGE.md`（追加消費 約 4.3 CU、最終残高 112.48 CU、予備 28 CU 維持）
- 有料 API 未使用 / Astra 封印評価 未アクセス / 生メディア・重みは非コミット

## 文書
- `RESEARCH_PLAN.md` — 計画・制約・Stage7 との非重複
- `FINAL_REPORT_JA.md` — 総括
- `MODEL_COMPARISON_REPORT.md` — RQ1 モデル比較
- `INFORMATION_SCALING_REPORT.md` — RQ2 フレーム・字幕・音響・時系列
- `NARRATIVE_DEV_REPORT.md` — 因果・伏線・予測などの探索（汚染限界付き）
- `EVENT_CONVERSION_REPORT.md` — 教師出力→構造化イベント変換とイベントのみ QA
- `ANDROID_HANDOFF.md` / `docs/EVENT_CONVERSION_SPEC.md` — Android 引き継ぎ
- `FAILURE_ANALYSIS.md` — 失敗・限界・未実施
- `DATASET_MANIFEST.json` / `LICENSE_AUDIT.md` / `DATA_LEAKAGE_AUDIT.md`
- `PROGRESS.md` / `RESEARCH_STATE.json` / `REPRODUCE.md`

## ディレクトリ
- `data/` — 選定マニフェスト（公開評価・dev・イベントスキーマ）
- `scripts/` — 選定・変換・検証・QA 準備・Java 参照コンシューマ
- `gpu/` — Colab 実行スクリプト（準備・評価・イベント抽出・QA・キャッシュ復元）
- `analysis/` — ローカル CPU 集計
- `results/` — 生結果・CSV・集計 JSON・ログ・SHA256SUMS
- `event_fixtures/` — 変換済みイベント fixture（narrative/common/compact/events/summary）
