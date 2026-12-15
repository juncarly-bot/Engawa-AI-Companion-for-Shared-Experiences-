# Engawa 自律人格・共同体験エンジン（隔離研究環境）

このディレクトリは、Engawa を「反応中心の AI コンパニオン」から「独自の関心・意見・話題を持ち、能動的に共同体験を楽しむ AI コンパニオン」へ発展させるための**隔離された Python 研究環境**です。

> **重要**: 比較実験（実 DeepSeek API 検証および人間評価を含む）による改善承認が得られるまで、Android 本体（`engawa/app/`）へは一切統合していません。

## ディレクトリ構成

| パス | 内容 |
| --- | --- |
| `docs/EXTERNAL_TECH_LEDGER.md` | 外部 5 リポジトリのファイル単位ライセンス監査・コミット SHA・採用／除外台帳 |
| `docs/EVALUATION_REPORT.md` | 比較実験・Optuna 探索・fANOVA 感度分析・11 種類のアブレーション評価報告書 |
| `docs/ANDROID_INTEGRATION_PLAN.md` | 既存 Android クラス群（`LifeHost`, `CompanionPolicy`, `Predictions` 等）への段階的統合計画 |
| `THIRD_PARTY_NOTICES.md` | 設計参照した外部 5 リポジトリの帰属・ライセンス表示 |
| `src/engawa_research/` | 10 モジュール自律エンジン、DeepSeek キャッシュ付きクライアント、因果シミュレーター、忠実ベースライン、9 指標評価、人間評価ツール |
| `datasets/` | 作品重複ゼロの `dev_sessions.json` / `test_sessions.json`、合成 PNG キーフレーム、Dataset Card |
| `notebooks/engawa_autonomous_engine_colab.ipynb` | Google Colab 再現実行ノートブック（Colab Secrets・キャッシュ・Optuna・ブラインド人間評価） |
| `results/` | 実験結果の CSV・JSON・決定トレース・ブラインド人間評価パック・可視化グラフ 4 枚 |
| `tests/` | 因果性（未来リークゼロ）・10 モジュール・DeepSeek キャッシュ/プライバシーゲート・53 動作整合性・ベースライン一致テスト |

## クイックスタート（ローカル / CPU）

```bash
cd research/autonomous-engine
python -m pip install -r requirements.txt pytest
PYTHONPATH=src pytest -v
PYTHONPATH=src python -m engawa_research.experiments --trials 80 --mode offline_replay
```

### 実 DeepSeek API で実行する場合（Colab Secrets 推奨）
```bash
export DEEPSEEK_API_KEY="sk-..."   # Colab では左の鍵アイコン (Secrets) に登録
PYTHONPATH=src python -m engawa_research.experiments --mode live_deepseek --cache-db results/deepseek_cache.sqlite --max-budget-usd 0.50
```

## プライバシーとライセンス上の原則
- `external_transmission_allowed=false` または `is_protected_screen=true`（銀行・パスワード管理画面等）は **Fail-Closed** で外部送信・記憶保存・話題バッファ登録を遮断します。
- キャラクター素材・アプリ本体コードのライセンスと、研究参照先の MIT / Apache-2.0 帰属を厳格に分離しています（`kairos-agent/backend/drivesoid/` の CC BY-NC-SA 4.0 は完全除外）。
