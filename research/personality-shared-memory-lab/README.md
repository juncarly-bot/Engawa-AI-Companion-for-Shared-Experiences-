# Engawa Personality & Shared Memory Lab

長期間の共同体験から形成される **人格・記憶・ユーモア・内省・関係性** を、既存製品実装と重複させずに研究する独立ラボです。既存製品 `engawa/`・`main`・他研究ブランチ・並行 worktree は変更していません。

- **ブランチ:** `research/personality-shared-memory-lab`
- **基点:** `4e840575fdbb6b5bd3e72ede9ccd37a805daac21`（`integration/phase13-embodied-speech-gate`。Phase 12/13 + spontaneous speech gate 統合済み）
- **成果物:** Python 標準ライブラリのみの研究プロトタイプ（`src/psmlab/`）、実験スクリプト、56 単体テスト、純 Java 17 移植候補（`android/`、25 checks）、合成評価結果、20 の必須レポート/データ。
- **制約:** 有料 API **0 回 / $0**、ネットワーク呼び出しなし、GPU 学習なし、個人データなし、新規 OSS 依存なし、キャラクター素材変更なし。数値はすべて **合成データ / モック / デスクトップ Python** の結果で、**人間評価・実機計測ではない**。

## クイックスタート

```powershell
python -X utf8 -m unittest discover -s tests -v          # 56 tests OK
$env:PYTHONPATH = "src"
python -X utf8 scripts/run_experiments.py                # 約6分, results/ と CSV を再生成
# Java 17 候補: android/README または REPRODUCE.md 参照（25 checks）
```

## 主要結果（eval seed、合成）

- 長期シミュレーション: **178 run / 192,760 イベント**（11 プロファイル × 1/7/30/90/180/365 日 + 3 年プローブ）
- 重要記憶 Recall@10 平均 **0.9977**（最小 0.9286、目標 ≥0.90）
- 削除済み記憶の復活 **0 件**、L6 ピン喪失 **0 件**
- 不適切場面のユーモア率 **0**、根拠正しさ **1**、意図しない反復率 **0**、明示拒否無視 **0**
- 反省の未来リーク **0**、根拠付き仮説率 **1**、予測的中率（重み付き）**0.6976**
- 人格ベースライン類似度 平均 **0.9979**（最小 0.9912）、過剰同調率 **0**
- 感情の有界違反 **0**、不在による関係性劣化 **0**
- 100k 記憶の検索 p50/p95/p99: **19.911 / 22.955 / 164.145 ms**（Python デスクトップ、目標 p95 ≤50ms）
- 詳細・限界・失敗事例は [FINAL_REPORT.md](FINAL_REPORT.md), [FAILURE_CASES.json](FAILURE_CASES.json), [RESEARCH_STATE.json](RESEARCH_STATE.json)。

## ディレクトリ構成

- `src/psmlab/`: `schema.py`, `forgetting.py`, `memory.py`, `humor.py`, `reflection.py`, `personality.py`, `emotion.py`, `relationship.py`, `simulation.py`
- `tests/test_core.py`: 56 単体テスト
- `scripts/run_experiments.py`: 全実験・結果/CSV/会話例生成、`scripts/write_reports.py`: 本レポート群生成
- `android/src/dev/engawa/psm/`: 純 Java 17 移植候補（`MemoryCard`, `ForgettingPolicy`, `DeletionGuard`, `HumorGuard`, `BoundedEmotion`, `PrototypeSelfTest`）
- `results/`: JSON 結果・会話例、`data/DATASET_MANIFEST.json`
- 必須ドキュメント: `FINAL_REPORT.md`, `EXISTING_SYSTEM_AUDIT.md`, `ACADEMIC_SURVEY.md`, `OSS_RESEARCH.md`, `MEMORY_CONSOLIDATION_REPORT.md`, `FORGETTING_MODEL_REPORT.md`, `HUMOR_ENGINE_REPORT.md`, `INSIDE_JOKE_REPORT.md`, `AUTONOMOUS_REFLECTION_REPORT.md`, `PERSONALITY_EVOLUTION_REPORT.md`, `EMOTION_DYNAMICS_REPORT.md`, `LONG_TERM_SIMULATION_REPORT.md`, `ANDROID_INTEGRATION_HANDOFF.md`, `LICENSE_AUDIT.md`, `REPRODUCE.md`, `PROGRESS.md`
- 必須データ: `MODEL_COMPARISON.csv`, `ABLATION_RESULTS.csv`, `FAILURE_CASES.json`, `RESEARCH_STATE.json`

## 免責

本ラボの数値は合成 teacher/シミュレーション/自動指標です。ユーモアの面白さ、不快感、関係性の質、実機性能、実ユーザーでの有効性は検証していません。Android 製品への標準有効化は禁止し、実機 A/B と人間評価を経るまでオプトインのままにしてください。
