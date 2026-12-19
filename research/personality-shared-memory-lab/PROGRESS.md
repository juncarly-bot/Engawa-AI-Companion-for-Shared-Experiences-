# PROGRESS.md — 進捗

- **状態:** 完了（研究プロトタイプ・合成評価・文書・テスト・コミット対象）
- **最終更新:** 2026-12-20

| フェーズ | 内容 | 状態 | 成果物 |
|---|---|---|---|
| Phase 0 | 既存機能監査（A–E 分類） | 完了 | `EXISTING_SYSTEM_AUDIT.md` |
| Phase 1 | 学術・OSS 調査 | 完了 | `ACADEMIC_SURVEY.md`, `OSS_RESEARCH.md`, `LICENSE_AUDIT.md` |
| Phase 2 | 階層型記憶 L0–L6 + メタデータ | 完了（研究） | `schema.py`, `memory.py`, `MEMORY_CONSOLIDATION_REPORT.md` |
| Phase 3 | 忘却・再構成・削除伝播 | 完了（研究） | `forgetting.py`, `FORGETTING_MODEL_REPORT.md` |
| Phase 4 | ユーモア 15 型・安全・反復 | 完了（研究） | `humor.py`, `HUMOR_ENGINE_REPORT.md` |
| Phase 5 | 内輪ネタ形成・成長・休止・復活・廃止 | 完了（研究） | `INSIDE_JOKE_REPORT.md` |
| Phase 6 | 構造化自発考察・予測・モック委譲 | 完了（研究） | `reflection.py`, `AUTONOMOUS_REFLECTION_REPORT.md` |
| Phase 7 | キャラクター独自嗜好・人格進化 | 完了（研究） | `personality.py`, `PERSONALITY_EVOLUTION_REPORT.md` |
| Phase 8 | 感情時間発展モデル比較 | 完了（研究） | `emotion.py`, `EMOTION_DYNAMICS_REPORT.md` |
| Phase 9 | 関係性・生活適応 | 完了（研究） | `relationship.py`, `relationship_eval.json` |
| Phase 10 | 長期シミュレーション 1–365 日 + 1095 日プローブ | 完了（合成） | `LONG_TERM_SIMULATION_REPORT.md`, `results/long_term_*` |
| Phase 11 | モデル比較 A–F・アブレーション | 完了（合成） | `MODEL_COMPARISON.csv`, `ABLATION_RESULTS.csv` |
| Phase 12 | Android 統合準備・純 Java 候補 | 完了（研究・未接続） | `ANDROID_INTEGRATION_HANDOFF.md`, `android/` |
| テスト | Python 単体 56 件 / Java 25 checks | 成功 | `tests/test_core.py`, `PrototypeSelfTest.java` |
| 文書 | 必須 20 成果物 | 完了 | ルート一覧 |
| 実機・人間評価・実 API | 制約により未実施 | 未実施 | 次段階 |

## 実行済み検証

- `python -X utf8 -m unittest discover -s tests` → Ran 56 tests OK
- `python -X utf8 scripts/run_experiments.py` → 完了（所要 309.72 秒、`results/` と CSV/JSON を生成）
- `javac` + `java dev.engawa.psm.PrototypeSelfTest` → ALL JAVA PROTOTYPE TESTS PASSED (25 checks)

## 未実施・保留

- 実機（Android 15 / Motorola edge 40）での CPU/PSS/電池/発熱/UI 計測
- 人間評価（面白さ・不快感・関係性）
- 実 DeepSeek API への複雑反省委譲
- 製品 `engawa/` への統合、Phase 14 並行 worktree とのマージ
