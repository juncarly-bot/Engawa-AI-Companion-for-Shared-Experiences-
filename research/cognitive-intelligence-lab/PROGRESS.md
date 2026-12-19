# Progress — Cognitive Intelligence Lab

| Stage | 状態 | 主な成果 | Commit |
|---|---|---|---|
| 0. Setup | 完了 | 新規 worktree `Engawa-cognitive-intelligence-lab`, branch `research/cognitive-intelligence-lab` (起点 `785f42f` = research/episodic-memory-stage2)。Android/main/既存ブランチ未変更。 | — |
| 1. Long-term Memory Stage 3 | 完了 | Stage 3 engine, verifier, file/SQLite compact stores, independent suite dev/test, LongMemEval public rerun, 10k/100k synthetic, ablations, tests | `d91009e` |
| 2. Dynamic World Model 拡張 | 完了 | raw multimodal extractor, oracle vs raw suite, Aozora/long-video raw probes, structured references, tests | `c302f75` |
| 3. Personal Adaptation | 完了 | 8 strategies + Controller contract, synthetic 30 users / 120d, drift 365d, contextual 420d, explicit/nonresponse contracts, 96 tests | `3c5596a` |
| 4. Personality & Spontaneous Thought | 完了 | opinion ledger / history, evidence update, sycophancy suppression, memory gating, timing gate, question budget, predictions, 28 tests, ablations | `0e0b1de` |
| 5. Adaptive Learning | 完了 | BKT/IRT/EMA, SM-2/FSRS-like/fixed/no-review, concept graph, misconception memory, staged hints + direct-answer override, 29 tests | `15c73af` |
| 6. Cognitive Architecture Integration | 完了 | `CognitiveArchitecture` pipeline, 13 variants ablations, virtual 30/90/365/730d, restart/deletion, token accounting, 25 tests | (本コミット) |
| 7. Audits, Reports, Reproduce | 進行中 | 全レポート、CSV、RESEARCH_STATE、SHA256、データ/ライセンス監査 | (最終コミット) |

## 実測サマリ（要点）

- Stage 3 独立合成 test: answerable session hit@10 **1.000**, evidence hit@10 **1.000**, reject recall **0.800**,
  over-abstention **0.000**, updated top1 **1.000** / stale **0.000**, p95 **2.90 ms**。
- Stage 3 100k synthetic (file): DB **15.78 MB**, p95 **6.86 ms**, reopen p95 **6.98 ms**, 削除復活 **0**,
  important recall **1.000**, update top1 **1.000** / stale **0**, abstain **1.000**, scope **1.000**。
  SQLite blob store: DB **23.70 MB** (vacuum後 16.42 MB), p95 **7.87 ms**。
- LongMemEval S cleaned (既閲覧公開; 最終再実行値): session hit@10 **0.844**, evidence **0.780**,
  reject recall **0.300**, over-abstention **0.130**, p95 **7.63 ms**, KU latest **0.9744** / stale **0.0128**
  (`results/stage3/stage3_lme_s_cleaned_all.json`)。独立合成目標は達成するが、公開実会話では目標未達
  (FAILURE_ANALYSIS 参照)。
- World: raw synthetic dev/test extraction F1 1.000 / pronoun 1.000 / correlation trap 偽因果 0 / oracle QA 1.000 = raw QA 1.000。
  Aozora raw probe event-type recall 0.346 / slot 0.231、long-video raw probe 0.333 (n=6)。structured reference は全て高精度
  (synthetic 1620/1620, Stage7 1.0, Aozora 60/60, long-video causal asserted 0, visibility 0)。
- Adaptation: static accuracy 0.995–1.000、drift 365d は EMA が late 1.000 / 回復 8 日、ADWIN 風 1.000 / 60 日、
  contextual bandit と DLTS が contextual 1.000、明示設定遵守 1.000、沈黙 40 回無視。
- Personality: full は opinion hold 1.000 / sycophancy 0 / evidence update 1.000 / memory P/R 1.0/1.0 /
  focus violation 0 / questions per session 3 / prediction Brier 0.2233。
- Learning: IRT Brier 0.1886 (BKT 0.2742, MA 0.2287)。review 90d は fixed-3d 0.7277 が簡易 FSRS 0.6556 / SM-2 0.6510 を
  やや上回る（合成指数忘却モデル、4 reviews/day 上限）。concept graph ordering で mastery 0.8942 vs random 0.5871。
  直接回答要求 69/69 遵守・拒否 0。
- Architecture full vs basic: factual grounded 1.0 vs 0.0、misrecognition recovery 1.0 vs 0.0、
  honest missing-info abstention 1.0、memory mention precision 1.0 vs 0.0、unverified trap spoken 0 vs 0 (verification off で 1.0)、
  focus violation 0 vs 1.0、questions/burst 3 vs 5、adaptation style applied 1.0 vs 0、study direct answer 1.0 vs 0、
  token 33 vs RAG baseline 146 (77.5% 削減)、avg latency ~1 ms/turn。再起動・削除・vacuum 検証通過。
