# FINAL_REPORT.md — Engawa Personality & Shared Memory Lab 最終報告

- **ブランチ:** `research/personality-shared-memory-lab`（独立 worktree `C:\Users\junca\AppData\Local\Temp\opencode\personality-shared-memory-lab`）
- **基点:** `4e840575fdbb6b5bd3e72ede9ccd37a805daac21`（`integration/phase13-embodied-speech-gate`）。`main`・既存研究ブランチ・他 worktree・`engawa/` 製品コードは未変更。
- **Phase 14:** 並行作業中のローカル worktree `integration/phase14-unified-companion` HEAD `cfbde7e` を参照（未変更・未マージ）。
- **制約遵守:** 有料 API **0 回 / $0**、ネットワーク呼び出しなし、GPU 学習なし、新規 OSS 依存なし、個人データなし、キャラクター素材・デザイン未変更。

## 1. 何を実現したか

1. **既存機能監査（Phase 0）:** `EXISTING_SYSTEM_AUDIT.md`。既存製品には `CompanionMemory`, `NarrativeMemory/StoryGraph`, `NarrativeRecall`, `MemoryArchive`, `WorldModelSession`, `TruthMaintenanceLayer`, `NarrativeUnderstanding`, `OccAppraisal`, `AdaptiveProfile`, `ReflectionTiming`, `SpontaneousSpeechGateBridge`, `EmbodiedBody`, 自律人格エンジン v3, `Diary`, `Predictions`, `Store` 削除連鎖が実装済みであることを確認。再実装せず、差分（統一 L0–L6 スキーマ、ユーモア/内輪ネタ、構造化反省、キャラ独自嗜好、有界多次元感情、独立関係性、長期評価）に集中した。
2. **学術・OSS 調査:** `ACADEMIC_SURVEY.md` / `OSS_RESEARCH.md` / `LICENSE_AUDIT.md`。理論・実証・実装仮説を区別し、新規外部コードは不採用。
3. **階層型記憶 + 統合:** `src/psmlab/schema.py`, `memory.py`。L0–L6、必須 16 フィールド、転置索引検索、重複統合、L5 意味 gist、L4 daily digest、詳細/要約分離、削除世代・tombstone・派生削除・復活拒否、明示訂正、ピン留め保護。
4. **忘却モデル比較:** `forgetting.py`。固定 TTL / FIFO / LRU / LFU / 指数 / べき乗 / 重要度 / 感情 / 再想起 / 階層要約 / hybrid adaptive。想起は確信度を上げない。
5. **ユーモア + 内輪ネタ:** `humor.py`。15 分類、安全ハードゲート、根拠記憶必須、7 日クールダウン/30 日窓上限/休止/復活/廃止の状態機械、明示拒否の永続記憶、沈黙=unknown、削除フック。
6. **構造化自発考察:** `reflection.py`。証拠・支持/反証・確信度・仮説状態・冪等再評価・未来イベント拒否・偶然と因果の分離・予測 hit/miss・自己訂正・削除再計算・モック委譲。
7. **キャラクター独自嗜好・人格:** `personality.py`。固定ベースライン、ユーザー嗜好と別名前空間、有界経験ドリフト、反迎合、削除時 event-sourced 再計算。
8. **感情ダイナミクス:** `emotion.py`。指数 / 複数時定数 / 有界 ODE の比較、飽和・相互作用・余韻・回復、既存身体キュー語彙のみ。
9. **多次元関係性:** `relationship.py`。独立 5 次元、不在不変・罪悪感なし、明示嗜好・境界、オフライン機能維持。
10. **長期シミュレーション・比較・アブレーション:** `simulation.py` + `scripts/run_experiments.py`。11 プロファイル × 1–365 日 + 3 年プローブ、dev/eval seed 分離、A–F 比較、10 アブレーション、容量 1k–300k、失敗事例、会話例。
11. **Android 準備:** `ANDROID_INTEGRATION_HANDOFF.md` + 純 Java 17 移植候補 `android/src/dev/engawa/psm/`（自己テスト 25 checks 成功）。製品未接続。

## 2. 主要結果（eval seed、合成データ・自動指標）

- **テスト:** Python 単体テスト **56/56 成功**（`tests/test_core.py`）。Java プロトタイプ **25/25 checks 成功**。
- **実験規模:** 長期 **178 run / 192,760 イベント**、モデル比較 132 run、アブレーション 242 run。総実験時間 309.72 秒。
- **重要記憶 Recall@10（eval full）:** 平均 **0.9977**、最小 **0.9286**（目標 ≥0.90）
- **削除済み記憶の復活:** **0** / **L6 ピン喪失:** **0**
- **ユーモア:** 不適切率 **0**（<1%）、根拠正確性 **1**（≥95%）、反復率 **0**（<5%）、拒否無視 **0**（0）。安全ゲート無しアブレーションでは不適切 17 件。
- **反省:** 根拠付き率 **1**、未来リーク **0**、捏造主張率最大 **0**、予測的中率（重み付き）**0.6976**（合成 RNG）。
- **人格:** ベースライン cosine 平均 **0.9979**（最小 0.9912）、キャラ独自嗜好 **10** topics、ユーザーとの不一致 **1.2921** topics、過剰同調率 **0**。
- **感情:** bounds 違反 **0**、48h 回復距離平均 **0.00071**。
- **関係性:** 不在合計 **180** 日で劣化 **0**、罪悪感/依存/排他性イベント 0（設計・シナリオ）。
- **容量検索（Python デスクトップ）:** 100k p50/p95/p99 = **19.911 / 22.955 / 164.145 ms**（目標 p95 ≤50ms）、重要 recall 1.0。300k も完走。
- **統合ベンチマーク:** 272 レコード、重複 20 抑制、L5 6 + digest 8 作成、active 272 → 86（0.3162 倍）、cold 詳細 200 保持、semantic probe recall 1。

## 3. 目標に対する率直な評価

`results/summary.json` の `target_checks_eval_full` 参照。自動検査は 9/9 が合成基準を満たした（Recall@10 は平均 0.9977 / 最小 0.9286、100k p95 は 22.955 ms）。 ただし **これは研究目標の達成保証ではない**:
- すべて合成データ・合成プローブ・合成ユーザー反応。実ユーザー・実会話・実機性能ではない。
- **人間評価は 0 件**。ユーモアの面白さ・不快さ・タイミング、関係性の質、人格変化の魅力は未検証であり、自動指標で合格扱いにしていない。
- 100k p95 は Python デスクトップの値（実行ごとに p95 約 20–47 ms で変動。本実行 22.955 ms）。Android 実機 Java での再計測が必須。
- 深い反省の DeepSeek 委譲はモックのみ。実 API 品質・コスト・幻覚は未検証。

## 4. 残留リスク・未達・失敗事例

`FAILURE_CASES.json` に 7 件を記録:
1. 固定 TTL / 指数 / 重要度・感情単独忘却は 365 日で重要記憶 recall 0.0（hybrid/power-law で緩和、ただし合成データ）。
2. 安全ゲート無しでは不適切ユーモアが発生（ゲートで緩和、ただし実会話の安全性は人間評価が必要）。
3. legacy flat proxy は recall 低・ピン喪失・ユーモア/反省/人格なし（簡易 proxy であり製品 APK の実測ではない）。
4. 人間評価なし。
5. 実データ・実機計測なし。
6. 沈黙は曖昧で unknown 扱い（設計上の制約）。
7. DeepSeek 委譲はモックのみ。

追加の制約: 検索候補上限 500 のため高頻度語だけのクエリでは recall が低下し得る。実データの言語・OCR ノイズ・長文・多言語は未検証。記憶統合は cold 詳細を保持するため総 storage は増える。多次元感情の優位は 30 日アブレーションでは小さく、効果を過大主張しない。Phase 14 並行 worktree とのマージ・実機検証は未実施。

## 5. 成果物一覧

- 必須ドキュメント 20: `FINAL_REPORT.md`, `EXISTING_SYSTEM_AUDIT.md`, `ACADEMIC_SURVEY.md`, `OSS_RESEARCH.md`, `MEMORY_CONSOLIDATION_REPORT.md`, `FORGETTING_MODEL_REPORT.md`, `HUMOR_ENGINE_REPORT.md`, `INSIDE_JOKE_REPORT.md`, `AUTONOMOUS_REFLECTION_REPORT.md`, `PERSONALITY_EVOLUTION_REPORT.md`, `EMOTION_DYNAMICS_REPORT.md`, `LONG_TERM_SIMULATION_REPORT.md`, `ANDROID_INTEGRATION_HANDOFF.md`, `MODEL_COMPARISON.csv`, `ABLATION_RESULTS.csv`, `FAILURE_CASES.json`, `LICENSE_AUDIT.md`, `REPRODUCE.md`, `PROGRESS.md`, `RESEARCH_STATE.json`
- コード・テスト: `src/psmlab/*.py`, `tests/test_core.py`, `scripts/*.py`, `android/src/dev/engawa/psm/*.java`
- 結果: `results/`（`summary.json`, `long_term_*.json`, `capacity_benchmark.json`, `model_comparison.json`, `ablation_results.json`, component eval JSON, `examples_day30_90_365.md`）、`data/DATASET_MANIFEST.json`

## 6. 次のステップ（このラボの範囲外）

1. `ANDROID_INTEGRATION_HANDOFF.md` のフラグ・削除フック・既存クラス写像に従い、別ブランチで opt-in 実装。
2. 実機 A/B・Shadow 計測（CPU/PSS/電池/発熱/検索 p95/削除復活 0）。
3. 人間評価プロトコルによるユーモア・人格・関係性の評価（倫理同意・中止基準付き）。
4. 必要なら実データ・公開ベンチマーク（ライセンス確認後）での再評価。
