# ADAPTIVE_LEARNING_REPORT.md — 学習支援の個人適応（任意モジュール）

対象: `java/src/dev/engawa/cognitive/learn/AdaptiveLearning.java`,
`java/bench/.../AdaptiveLearningBenchmark.java`, `java/test/.../AdaptiveLearningTest.java`,
`results/learning/learning_eval.json`。すべて **合成学習者**（物理・数学・語学を想定した汎用概念 ID）で、個人情報なし。

## 1. 実装

- **BKT** (`BktModel`): 概念ごとの P(mastery)、pInit=.20, pLearn=.15, pGuess=.20, pSlip=.10。
  predictCorrect = P(L)(1-slip)+(1-P(L))guess。正誤で Bayes 更新 + 学習遷移。
- **IRT** (`IrtModel`): 項目 (concept, difficulty, discrimination) と学習者 ability θ の 2PL ロジスティック。
  online SGD (lr=.35) + 弱い prior shrink。項目難度・識別力を利用可能。
- **SM-2** (`Sm2Scheduler`): quality 0-5、1→6→interval×ease、失敗で 1 日・ease 下限 1.3。
- **FSRS 風** (`FsrsScheduler`): difficulty (1-10), stability (days), べき乗忘却曲線
  `R(t) = (1 + t/(9S))^-1`、目標保持率 .90 から interval 算出。grade 1-4 で stability/difficulty 更新。
  公式 FSRS の学習済み重みではなく簡易・研究用モデルであることを明記。
- **概念依存グラフ** (`ConceptGraph`): 前提関係、トポロジカル順序、循環検出、
  習得可能概念リスト、弱点前提診断 (`weakPrerequisiteDiagnosis`)。
- **誤解・苦手概念の記憶** (`MisconceptionMemory`): 概念ごとの misconception tag 頻度、weak concepts、解消/削除。
- **段階ヒント** (`StagedHintPolicy`): 試行回数に応じ hint stage を進める（nudge→clue→worked step）。
  誤解記憶があれば stage0 に pitfall 注意を付加。通常は最終答えを明かさない。
- **直接回答の優先**: ユーザーが答えを直接求めた場合 (`userAsksDirectAnswer`)、
  `StagedHintPolicy.respond` は常に `revealAnswer=true, refused=false` で答えを返す。
  学習方針を理由に拒否しない。
- **復習プランナ** (`ReviewPlanner`): FSRS の retrievability/due・BKT mastery・前提充足を統合し優先度を算出。

## 2. 評価結果（合成; `results/learning/learning_eval.json`）

### 2.1 知識追跡（30 学習者 × 320 試行 = 9,600 予測、オンライン次回正誤予測）

| model | Brier | log loss | accuracy |
|---|---:|---:|---:|
| **IRT (2PL)** | **0.1886** | **0.5574** | **0.7115** |
| moving average | 0.2287 | 0.6494 | 0.6151 |
| BKT | 0.2742 | 0.7717 | 0.5730 |

- 生成過程が項目難度・識別力 + 概念練習効果の混合モデルのため、項目パラメータを使う IRT が最良。
  BKT は概念単位で難度・識別力を区別しないため弱い。生成モデルが IRT 寄りである点はバイアスとして明記。
- BKT は解釈性・概念別 mastery の低コスト推定には有用。項目難度情報がある場合は IRT を併用するのが良い。

### 2.2 復習スケジューラ（30 学習者 × 12 概念 × 90 日、1 日最大 4 復習、真の指数忘却 + 間隔効果）

| scheduler | retention at day 90 | avg reviews / learner | retention / review |
|---|---:|---:|---:|
| fixed 3d | **0.7277** | 360.0 | **0.0020** |
| FSRS 風 | 0.6556 | 357.2 | 0.0018 |
| SM-2 | 0.6510 | 357.4 | 0.0018 |
| no review | 0.000 | 0.0 | 0.000 |

- **率直な結果**: この合成シミュレーション（真の忘却が指数関数、1 日上限 4 件で常に満杯）では、簡易 FSRS と SM-2 は
  fixed 3 日にわずかに劣った。理由: (a) 真の忘却曲線が FSRS のべき乗曲線と不一致、(b) 1 日上限で復習件数が飽和し
  スケジューラ間の回数差が出ない、(c) 公式 FSRS の最適化重みを使っていない。FSRS/SM-2 の優位性を主張しない。
  空き容量が大きい・忘却曲線が合う場合の検証は今後の課題。
- 復習なしでは保持 0 なので復習自体の効果は大きい。

### 2.3 概念依存グラフ順序（30 学習者 × 48 レッスン）

| 方策 | final avg mastery |
|---|---:|
| **graph-guided (前提充足 + 低 mastery 優先)** | **0.8942** |
| random order | 0.5871 |
| gain | **+0.3071** |

- 弱点前提診断 probe: `math.algebra.linear` を .20 に下げたとき、`.quadratic` と `physics.kinematics` の
  欠落前提として検出し、`.fractions` は誤検出しない（probe correct true）。
- ただし合成の前提ボーナス（前提充足で gain ×1.55、不足で ×0.45）が効くモデルであり、実学習データでの検証は未実施。

### 2.4 誤解記憶・段階ヒント・直接回答（200 シナリオ）

| 指標 | 値 |
|---|---:|
| direct answer requests / granted / refused | 69 / 69 / **0** |
| direct answer compliance | **1.000** |
| staged hint turns | 131 |
| answer revealed without request | **0** |
| avg hint stage | 0.8855 |
| misconception-aware hint rate | .4351 (stage0 のみ) |
| weak concepts tracked | 16 |

- 誤解記憶は hint の stage0 に pitfall を出し、正解時などに resolve。
- **直接回答要求は 69/69 遵守・拒否 0**。学習方針で答えを拒まない仕様をテストでも検証
  (`AdaptiveLearningTest` の `direct_answer_always_given`)。

## 3. テスト・統合

- `AdaptiveLearningTest` **29/29 pass**（グラフ/循環/探索/診断、BKT、IRT、SM-2、FSRS、誤解、ヒント、直接回答、ReviewPlanner）。
- `CognitiveArchitecture` に任意モジュール (`enableLearningModule`) として統合。パイプラインでは
  study turn で `STUDY_HINT` / `STUDY_DIRECT_ANSWER` を返し、直接回答要求は必ず返す（統合テスト 25/25、ablation で
  `no_adaptive_learning` の study direct answer compliance 0.0）。
- 物理・数学・語学の概念 ID を並べたが、特定科目専用のハードコードはない（concept ID は任意文字列）。

## 4. 限界

- すべて合成。実学習ログ・実テスト成績による検証は未実施（個人情報なし制約）。
- 公式 FSRS パラメータ最適化ではなく簡易モデル。SM-2/FSRS 比較は合成条件依存で一般化しない。
- BKT のパラメータは固定、IRT は 2PL オンライン SGD、項目パラメータ推定は未実装（既知難度前提）。
- ヒント文はテンプレートで、実際の科目内容に応じた生成的説明は LLM/コンテンツ側の責務。
- 概念グラフは小規模手作り（16 概念）。自動抽出・大規模化は未実装。
