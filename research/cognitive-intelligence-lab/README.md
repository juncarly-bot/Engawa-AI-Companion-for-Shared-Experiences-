# Engawa Cognitive Intelligence Lab

統合研究ブランチ `research/cognitive-intelligence-lab` のルートです。Android 本体 (`engawa/`)、`main`、既存研究ブランチは一切変更していません。

## 構成

- `java/src/dev/engawa/cognitive/memory/` — 長期記憶 Stage 3 エンジン (`Stage3Engine`, `Stage3Verifier`, compact segment store)
- `java/src/dev/engawa/cognitive/extract/` — Java 軽量イベント抽出 (`EventExtractorLite`)
- `java/src/dev/engawa/cognitive/adapt/` — 個人適応 (`PersonalAdaptation`: Rule / Bayesian / Confidence-weighted / EMA / Time-decay / ADWIN 風 / LinUCB / Discounted Linear Thompson Sampling + Controller)
- `java/src/dev/engawa/cognitive/persona/` — 人格・意見台帳・自発的行動選択 (`PersonaEngine`)
- `java/src/dev/engawa/cognitive/learn/` — 学習支援 (`AdaptiveLearning`: BKT / IRT / SM-2 / FSRS 風 / 概念グラフ / 誤解記憶 / 段階ヒント)
- `java/src/dev/engawa/cognitive/CognitiveArchitecture.java` — 統合パイプライン
- `java/src/dev/engawa/episodic/`, `java/src/dev/engawa/world/` — 既存 Stage 2 / Dynamic World lab の再利用コピー（出典は `LICENSE_AUDIT.md`）
- `java/test/`, `java/bench/` — テストと評価ハーネス
- `world_model/` — 既存 Dynamic World Model lab (`dwb` Python + `bench` + データ) と Stage 2 拡張 (`dwb/raw_extract.py`, `bench/synth_raw.py`, `bench/evaluate_world_stage2.py`)
- `data/stage3/` — 新規の独立合成評価スイート dev/test JSONL（人工データ）
- `results/` — 全評価結果 JSON/ログ
- `scripts/` — データ生成・集計・再現スクリプト
- レポート: `FINAL_REPORT.md`, `MEMORY_REPORT.md`, `WORLD_MODEL_REPORT.md`, `PERSONAL_ADAPTATION_REPORT.md`, `PERSONALITY_REPORT.md`, `ADAPTIVE_LEARNING_REPORT.md`, `COGNITIVE_ARCHITECTURE.md`, `ANDROID_INTEGRATION_SPEC.md`, `FAILURE_ANALYSIS.md`, `DATA_LEAKAGE_AUDIT.md`, `LICENSE_AUDIT.md`, `REPRODUCE.md`

## 制約遵守

- 有料 API 0 回、GPU 学習 0、Colab 未使用、Astra 封印データ未使用、Stage 5 凍結蒸留モデル再採用なし
- 個人情報なし（すべて人工データまたは公開データ。公開データは生ファイルをコミットせず準備スクリプトとハッシュのみ）
- CPU のみ（Python 標準ライブラリ + numpy 不要、JDK 17+）
- 主な数値と未達点は `FINAL_REPORT.md` と各分野レポートを参照。
