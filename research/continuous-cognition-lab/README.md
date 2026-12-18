# Engawa Continuous Cognition & Memory Lab

研究専用ディレクトリ `research/continuous-cognition-lab/`（研究ブランチ `research/continuous-cognition-lab`、起点 `feature/perception-integration` @ `3887832`、初回保存コミット `4f5fa17`）。
Engawa の継続的状況理解・長期記憶・忘却・自発的反応・選択的蒸留を、既存実装の監査 → 実データ評価 → GPU教師計測 → CPU軽量化まで一貫して検証するための実験基盤です。

## 重要な原則
- Android本体 (`engawa/`) と既存ブランチは変更しません。すべてこのディレクトリ内に追加しています。
- 有料APIの新規呼び出しは 0 回、追加CU購入・有料データセットは不使用です。
- GPUセッションは1台ずつ、成果物を回収して停止します。CU残量・使用レート・実験時間は `CU_USAGE.md` に記録します。
- 数値は「実測 / 実装済み未評価 / 推定 / 研究候補 / 採用非推奨 / 実行不能」を区別して記載します（`FINAL_REPORT_JA.md`）。

## クイックスタート
```powershell
# 1. ローカルCPU評価（Python 3.12+ / requirements.txt）
python -m venv .venv
.venv\Scripts\pip install -r requirements.txt
python scripts\real_suites.py                 # data_raw/ から凍結評価スイート再生成
python scripts\run_memory_eval.py --seeds 42,101,202,303,404 --embed-model cl-nagoya/ruri-v3-30m --output controlled_memory_eval_ruri
python scripts\run_real_eval.py --suites tos,fleurs,aozora --embed-model cl-nagoya/ruri-v3-30m --output real_memory_eval_ruri
python scripts\run_forgetting_eval.py
python scripts\run_scale_bench.py
python scripts\run_autonomy_eval.py
python scripts\run_distill_eval.py
```
詳細な再現手順・依存バージョン・乱数seed・SHA-256は [`REPRODUCE.md`](REPRODUCE.md) を参照。

## 主要成果物
| ファイル | 内容 |
|---|---|
| `FINAL_REPORT_JA.md` | 最終報告（完了範囲・改善点・技術別効果・性能表・CU・成果物・Android採用優先順位・引き継ぎ・未解決課題） |
| `BASELINE_AUDIT.md` | Phase 0: 既存実装・研究報告・未検証事項の監査 |
| `DATASET_AUDIT.md` | Phase 1: 凍結評価データ、由来、ライセンス、分割、リーク監査 |
| `RESEARCH_PLAN.md` | Phase 1〜8の実行計画と結果による再配分 |
| `MODEL_COMPARISON.md` | 記憶検索・GPU教師・軽量蒸留モデルの比較表 |
| `CONTINUOUS_UNDERSTANDING_REPORT.md` | Phase 2/3: 視聴覚教師観測、非同期・情報到着時刻、時系列順序 |
| `MEMORY_RESEARCH_REPORT.md` | Phase 4/5: 長期記憶・連想検索・忘却・矛盾・削除 |
| `AUTONOMY_RESEARCH_REPORT.md` | Phase 6: 自発的反応タイミングの代理評価 |
| `DISTILLATION_REPORT.md` | Phase 7: 教師ラベルからの軽量蒸留・量子化/Java向け重み |
| `FAILURE_ANALYSIS.md` | 失敗例・悪化した手法・棄却判断 |
| `LICENSE_AUDIT.md` | モデル・データセットのライセンスと蒸留可否 |
| `ANDROID_INTEGRATION_HANDOFF.md` | Android側エージェントへの引き継ぎ仕様・入出力スキーマ・テストケース |
| `REPRODUCE.md` | 再現手順・固定版・seed・SHA検証 |
| `CU_USAGE.md` | 実測GPUレート・CU消費・残量・セッション終了確認 |
| `RESEARCH_STATE.json` | 中断・再開用の状態 |
| `scripts/` | 評価・実験コード |
| `gpu/` | Colab L4/A100用スクリプトと実行ログ・出力 |
| `results/` | CSV / JSON の生の評価結果 |
| `data/suites/` | 凍結した派生評価スイート（作品・話者・セッション分離、SHAはDATASET_AUDIT参照） |
