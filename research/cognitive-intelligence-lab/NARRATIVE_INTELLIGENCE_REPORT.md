# NARRATIVE_INTELLIGENCE_REPORT.md — Narrative Understanding（Priority 3）

## 0. 目的と要約

観測済みの chapter / scene fact のみを入力に、foreshadowing / open mystery、character goal / conflict、causal な per-chapter tension、past prediction ledger（証拠に基づく revision、Brier、履歴保存）を扱う narrative engine を `dev.engawa.cognitive.narrative` に新設した。未来の展開や general prior knowledge を入力に混ぜず、エンジンは `beginChapter` → `observe` → `endChapter` の順に、その chapter までに観測した事実だけから状態を更新して chapter ごとの snapshot を保存する。

- 合成 long-form suite: 6 stories（dev 3: seeds 8101–8103、test 3: seeds 8201–8203）、各 9–11 chapters、1 story あたり 75–84 events、合計 59 chapters / 473 events。全 story に 3 mysteries（2 resolved）、5 foreshadows（4 resolved）、7 goals（5 explicit + 2 inferred）、4 conflicts（2 explicit + 2 inferred）、6 ground-truth payoff links を配置した。
- `NarrativeTest`: **49 checks all pass**（全 chapter の prefix invariance、future no-leakage、ablation を含む）。
- `NarrativeBenchmark`: 6 variants（full、4 ablations、bag-of-events baseline）を評価し、`results/narrative/narrative_eval.json` に出力した。
- Full engine の実測値: payoff precision / recall / F1 = **1.0000 / 1.0000 / 1.0000**、goal F1 = **1.0000**、goal accuracy = **1.0000**、conflict F1 = **1.0000**、prediction resolved 260（open 42）、hit rate 0.1154、Brier **0.0877**（revision なし 0.0977、original 0.0977）、prediction revision F1 **1.0000**、evidence grounding **1.0000**、tension Spearman **ρ = 0.9818**、future-info leakage violations **0**（59 prefix checks）。

## 1. 既存研究・既存ラボとの関係

### 1.1 計算物語論・suspense・narrative planning

- **構造主義 narratology / story grammar**: Propp (1928; 英訳 1968) *Morphology of the Folktale*、Bremond (1973) *Logique du récit*、Rumelhart (1975) "Notes on a schema for stories"、Mandler & Johnson (1977) "Remembrance of things parsed: Story structure and recall" (Cognitive Psychology 9(1), 111–151)。mystery / foreshadow の setup→echo→payoff、goal の status 遷移は、これらの「提示→展開→解決」スキーマの計算可能な縮約に対応する。
- **時間提示と anticipation / retrospection**: Genette (1972; 英訳 1980 *Narrative Discourse: An Essay in Method*) の anachrony / anticipation（prolepsis）と retrospect（analepsis）は、本実装の plant→payoff 追跡と「現在 chapter までの情報だけで状態を説明する」causal prefix の理論的対応物である。Sternberg (1992) "Telling in Time (II): Chronology, Teleology, Narrativity" (Poetics Today 13(3), 463–541) は suspense / curiosity / surprise を時間提示の効果として整理しており、per-chapter tension の動機づけに対応する。ただし本実装の線形加重式はこれらの認知的モデルの実装ではない。
- **Computational narratology**: Mani (2013) *Computational Modeling of Narrative* (Synthesis Lectures on Human Language Technologies, Morgan & Claypool)、Mani (2014) "Computational Narratology" (Handbook of Narratology, De Gruyter)。物語構造の計算モデルの概観であり、本実装は生テキスト処理ではなく構造化イベント上の限定的な trackers である。
- **Suspense の計算モデル**: Cheong & Young (2006) "A Computational Model of Narrative Generation for Suspense" (AAAI Workshop on Computational Aesthetics, WS-06-04, 8–15) は読者の解探索数から suspense を推定し、O'Neill & Riedl (2014) "Dramatis: A Computational Model of Suspense" (AAAI-14, 944–950) は protagonist の negative outcome を回避する escape plan の perceived likelihood から per-time-slice の suspense curve を計算する。本実装の tension は計画探索や読者モデルを使わず、open mystery / unresolved foreshadow / active conflict / blocked goal / recent surprise・stakes の線形和であり、Dramatis のような plan-based suspense 推定の lightweight proxy と位置づける。
- **Narrative planning / conflict**: Riedl & Young (2006) "From Linear Story Generation to Branching Story Graphs" (IEEE Computer Graphics and Applications 26(3), 23–31)、Ware & Young (2011) "CPOCL: A Narrative Planner Supporting Conflict" (AIIDE 2011) は character の goal と阻害・conflict を計画構造として扱う。本実装は生成プランナーではなく理解側の tracker であり、goal の blocked / achieved / abandoned と「known character による goal_blocked」からの conflict 推論だけを行う。
- **Character network**: Elson, Dames & McKeown (2010) "Extracting Social Networks from Literary Fiction" (ACL 2010) は会話・共起から人物ネットワークを抽出する。本実装は自然言語からの抽出を行わず、観測イベントの明示フィールドと単純ルールで conflict pair を作る。

### 1.2 既存ラボとの関係

- 既存 `dev.engawa.world.ForesightEngine` は `foreshadow_hint` / `issue` を open question として登録し、`payoff` / `resolution` イベントと availability（`availableMs`）を守って照合する。`PredictionEngine` は structured `Ev` に対する予測台帳で、basis evidence、cue による forecast 更新、status（open / resolved / void）、Brier を扱う。
- 本パッケージはそれらを変更せず、chapter / scene レベルの narrative schema（mystery / foreshadow の payoff リンク、explicit / inferred の goal・conflict、causal tension、prediction revision ledger、prefix invariance）に特化した独立モジュールとして追加した。`NarrativeEvent` は `Ev` を継承・依存せず、Android / Kotlin へ単独で移植しやすい。

## 2. 実装メカニズム

### 2.1 NarrativeConfig / NarrativeEvent

- `NarrativeConfig`: `trackForeshadow`, `trackGoalConflict`, `revisePredictions`, `modelTension` の 4 boolean（full はすべて true）。`NarrativeConfig.forVariant(name)` で ablation 設定を返す。
- `NarrativeEvent`: 観測済み chapter / scene fact の POJO。`id`, `type`, `chapter` と、type ごとのフィールド（`mysteryId`, `foreshadowId`, `linkedMysteryId`, `cues`, `stakes`, `polarity`, `strength`, `character`, `target`, `actionType`, `goalId`, `by`, `priority`, `a`, `b`, `issue`, `resolution`, `intensity`, `surprise`, `magnitude`, `text`）を持つ。
- イベント type: `mystery_introduced` / `mystery_cue` / `mystery_payoff`、`foreshadow_planted` / `foreshadow_echo` / `foreshadow_payoff`、`goal_stated` / `action` / `goal_blocked` / `goal_unblocked` / `goal_achieved` / `goal_abandoned`、`conflict_start` / `conflict_escalate` / `conflict_resolved`、`surprise`、および構造的効果を持たない filler `scene`。

### 2.2 Foreshadowing / open mysteries

- `Mystery{id, label, introducedChapter, stakes, cues[], cueEventIds[], resolved, resolvedChapter, payoffEventId, matchedBy}`。`mystery_introduced` で登録し、`mystery_cue` で cue 追加（`polarity="refute"` / `"red_herring"` のときは cue を追加せず証拠だけ残す）と予測 revision を行う。
- `Foreshadow{id, label, linkedMysteryId, plantedChapter, cues[], eventIds[], echoes, resolved, resolvedChapter, payoffEventId, matchedBy}`。`foreshadow_planted` → `foreshadow_echo`（回数と cue 追加）→ `foreshadow_payoff`。
- **Payoff リンク**: payoff イベントに `mysteryId` / `foreshadowId` が明示されていれば、その open な対象にリンクする（`matchedBy="explicit"`）。明示が無い場合は、イベントの `cues` と `text` のトークン集合を open な対象の cue 集合と比較し、重複数が最大（1 以上）の対象にリンクする（`matchedBy="cue_overlap"`、同点は先に導入された対象）。リンクは `PayoffLink{kind, targetId, payoffEventId, matchedBy, chapter, score}` として保持し、対象の `cueEventIds` / `eventIds` に payoff 証拠を追加する。
- `trackForeshadow=false` ではこれらのイベントをすべて無視し、mystery / foreshadow / payoff link / mystery 予測を生成しない。

### 2.3 Character goals / conflicts

- `Goal{id, character, target, actionType, kind (explicit|inferred), priority, status (active|blocked|achieved|abandoned), introducedChapter, blockedCount, evidenceIds[]}`。
  - 明示 goal: `goal_stated` で `explicit` として作成。`goal_blocked`（`by` は blocking 主体）、`goal_unblocked`、`goal_achieved`、`goal_abandoned` で status を遷移し、各イベント id を `evidenceIds` に追記する。terminal（achieved / abandoned）後の `goal_blocked` は無視する。
  - 推論 goal: `action` が同一 `(character, actionType, target)` について 2 回以上観測され、同じ組の explicit goal が存在しない場合に `inferred:<character>:<actionType>:<target>` を作成する（`kind="inferred"`, priority = `min(0.65, 0.45 + 0.05 × 回数)`, status active, evidence = その action イベント群）。
- `Conflict{key, a, b, issue, kind (explicit|inferred), status (active|resolved), intensity, startChapter, resolvedChapter, resolution, evidenceIds[]}`。key は文字列を辞書順に並べた `a|b`。
  - 明示 conflict: `conflict_start`（intensity 設定）、`conflict_escalate`（intensity を最大値で更新）、`conflict_resolved`（status resolved）。同じ pair に後から明示イベントが来た場合は kind を explicit に上げる。
  - 推論 conflict: `goal_blocked` の `by` が既知の character（それまでに goal / action / conflict に登場した名前）で、blocked された goal の character と異なる場合、その 2 人を pair とする inferred conflict を作成する（無ければ）。intensity は `clamp(0.45 + 0.30 × goal.priority, 0.2, 0.9)`、evidence に `goal_blocked` イベント id を入れる。人物でない blocker（例: `"storm"`）は conflict を作らない。
- `trackGoalConflict=false` では goal / action / conflict イベントを無視し、goal / conflict 予測も生成しない。

### 2.4 Causal narrative tension

各 chapter の `endChapter()` で、その時点の状態だけから次式を計算し `tensionSeries` に append する（`modelTension=false` なら常に 0.0）。

```
mNorm = min(1, Σ stakes(open mysteries) / 6)
fNorm = min(1, #unresolved foreshadows / 4)
cNorm = min(1, Σ intensity(active conflicts) / 2.5)
gNorm = min(1, #blocked goals / 2)
rSurprise = 0.55 * surprise[ch] + 0.28 * surprise[ch-1] + 0.17 * surprise[ch-2]
rStakes   = 0.55 * stakes[ch]   + 0.28 * stakes[ch-1]   + 0.17 * stakes[ch-2]
tension(ch) = clamp(0.24*mNorm + 0.14*fNorm + 0.26*cNorm + 0.14*gNorm
                    + 0.12*rSurprise + 0.10*rStakes, 0.0, 1.0)
```

- `surprise[ch]` / `stakes[ch]` はその chapter の `surprise` イベントの値の合計を 1.0 で clamp したもの。`rSurprise` / `rStakes` は現在 chapter と直前 2 chapter の減衰和。
- 未来 chapter の状態は参照しない。`endChapter()` の時点で観測済みのイベントとそれ以前の surprise / stakes バッファだけを使う。予測生成や deadline miss 処理は tension 計算の前に行うが、tension の入力には使わない。

### 2.5 Past prediction ledger

- **生成**: 各 `endChapter()` で、未解決の mystery、active / blocked の goal、active の conflict のうち、同じ `(kind, targetId)` の open な予測が無いものに対して予測を作る。`id = pred|<kind>|<targetId>|<madeChapter>`、`deadlineChapter = madeChapter + 2`。元予測は `originalConfidence`、現在値は `currentConfidence` として保持し、`originalConfidence` / `madeChapter` / `deadlineChapter` / `proposition` は不変。

| kind | 初期確率（made chapter の状態から計算） |
|---|---|
| mystery | `clamp(0.14 + 0.035 × (chapter − introducedChapter) + 0.04 × min(2, cues 数) + 0.02 × stakes, 0.04, 0.88)` |
| goal | `clamp(0.06 + 0.18 × priority + (explicit ? 0.04 : 0) − 0.12 × blockedCount + (blocked ? −0.03 : 0.02), 0.03, 0.90)`（unblock 時に `blockedCount` を 1 減算） |
| conflict | `clamp(0.10 + (explicit ? 0.10 : 0) − 0.08 × intensity, 0.03, 0.90)` |

- **Outcome**: mystery は対応する `mystery_payoff` で hit、goal は `goal_achieved` で hit、`goal_abandoned` で miss、conflict は `conflict_resolved` で hit。deadline chapter の `endChapter()` で未解決のままなら miss。story 終了時に deadline 未到達の予測は open のまま残し、hit rate / Brier の集計から除外する。hit は「予測した事象が期限内に起こったか」で決まり、確率の大小では決まらない。Brier は `(currentConfidence − y)^2`（`finalBrier`）と `(originalConfidence − y)^2`（`originalBrier`）を保存する。
- **証拠に基づく revision**（`revisePredictions=true` のときのみ）: open な予測の対象に次のイベントが届くと、`currentConfidence` を更新し `PredictionRevision{chapter, before, after, reason, evidenceIds}` を追記する。`supportingEvidence` / `refutingEvidence` にもイベント id を追加する。値は `[0.03, 0.97]` に clamp。

| イベント | 予測 kind | 方向 | Δ |
|---|---|---|---|
| `mystery_cue` polarity=support | mystery | 支持 | `+0.07 × max(0.3, strength)` |
| `mystery_cue` polarity=refute | mystery | 反証 | `−0.12 × max(0.3, strength)` |
| `goal_blocked` | goal | 反証 | `−0.12 × max(0.3, strength)` |
| `goal_unblocked` | goal | 支持 | `+0.07 × max(0.3, strength)` |
| `conflict_escalate` | conflict | 反証 | `−0.10 × max(0.3, strength)` |

- `revisePredictions=false` の ablation では予測の生成・outcome・Brier はそのまま行うが、revision と supporting / refuting evidence の記録を行わない（`finalBrier == originalBrier` になる）。
- 予測の履歴は `revisions` にすべて残り、snapshot にも revision ごとの before / after / reason / evidence_ids が含まれる。

### 2.6 Prefix invariance / snapshots

- `beginChapter(ch)` は直前 chapter + 1 のみを受け付け、`observe(e)` は現在 chapter 以外のイベントを `IllegalArgumentException` で拒否し、重複 event id は無視する。`endChapter()` で (1) deadline miss 確定、(2) 新規予測生成、(3) tension 計算、(4) `snapshotMap()` の保存、を行う。
- `snapshot` は chapter、mysteries、foreshadows、goals、conflicts、payoff_links、predictions（status, confidence, revisions, evidence, brier）、tension 配列、revision_count を含む。すべての値は primitive / String / List / Map で、JSON 化可能。
- エンジンは未来 chapter のイベントを保持・参照しないため、最初の k chapter だけを処理した状態は、full story を処理した後の `chapterSnapshot(k)` と一致する。`NarrativeTest` では 6 chapter すべての k について JSON 文字列一致を検証し、`NarrativeBenchmark` では各 variant について 59 回（6 stories の全 chapter 数、6 variants 合計 354 回）の prefix checks を実行して mismatch 0 を確認している。
- 予測の evidence は「madeChapter より後、resolution / deadline 以前」のイベントだけから来る。benchmark はこれを evidence event の chapter で検査し、future evidence violations 0 を確認する。

### 2.7 Public API

```java
NarrativeEngine(NarrativeConfig config) / NarrativeEngine(String variant)
void beginChapter(int chapterNo)
void observe(NarrativeEvent e)
void endChapter()
NarrativeEngine process(List<List<NarrativeEvent>> chapters)
Collection<Mystery> mysteries(); Collection<Foreshadow> foreshadows(); Collection<Goal> goals(); Collection<Conflict> conflicts();
List<PayoffLink> payoffLinks(); List<NarrativePrediction> predictions(); NarrativePrediction prediction(String id);
List<Double> tensionSeries(); double tensionAt(int chapterNo); int revisionCount();
Map<String, Object> snapshot(); Map<String, Object> chapterSnapshot(int chapterNo); List<Map<String, Object>> chapterSnapshots();
int currentChapter(); Collection<NarrativeEvent> observedEvents();
```

## 3. 評価設計

### 3.1 Suite と ground truth

`NarrativeBenchmark` 内の generator が Java の `Random(seed)` で決定的に生成する。dev / test は seed と、人物名・cue 語彙（`DEV_CUES` / `TEST_CUES`、各 16 語）が disjoint。外部コーパスは使用しない。

| story | split | seed | chapters | events |
|---|---|---:|---:|---:|
| dev_story_0 | dev | 8101 | 9 | 75 |
| dev_story_1 | dev | 8102 | 10 | 77 |
| dev_story_2 | dev | 8103 | 10 | 80 |
| test_story_0 | test | 8201 | 9 | 75 |
| test_story_1 | test | 8202 | 10 | 82 |
| test_story_2 | test | 8203 | 11 | 84 |
| 合計 | | | **59** | **473** |

- 各 story の ground truth: mysteries 3（M1, M2 resolved、M3 open）、foreshadows 5（F1, F2, F3, F5 resolved、F4 open）、goals 7（explicit 5 + inferred 2）、conflicts 4（explicit 2 + inferred 2）、payoff links 6（mystery 2 + foreshadow 4）。payoff イベントは各々 35% の確率で明示 id を持たず cue のみで付与され、cue 重複リンクを要求する。
- 人物 5 名。goal は c0: storm による blocked → unblocked → achieved、c1: c2 による blocked → unblocked → achieved、c2: c3 による blocked → abandoned、c3: abandoned、c4: active のまま。c1 と c4 は同種 action を 2 回行い inferred goal を生む。conflict は explicit 2 組（一方は escalate → resolved、他方は escalate のみで active）と、上記 2 つの goal_blocked（by = 既知人物）から生じる inferred 2 組。
- 予測は generator が与えるのではなく、engine が各 chapter 末に生成する。generator は refuting cue を deadline 前の miss と、supporting cue を payoff 直前の hit と相関するよう配置している。
- **Ground-truth tension**: generator が latent state（open mystery の stakes 合計、unresolved foreshadows 数、active conflicts の intensity 合計〈inferred conflict を含む〉、blocked goals 数、chapter ごとの surprise と stakes の減衰和）から次式で計算する合成系列。

```
gt(ch) = clamp(0.20*mNorm + 0.12*fNorm + 0.30*cNorm + 0.16*gNorm
               + 0.13*rSurprise + 0.09*rStakes + noise[-0.025, 0.025], 0.0, 1.0)
```

  重みは engine の式と少し変え、ノイズを加えている。人間読者の suspense rating ではない。

### 3.2 指標

- **Payoff**: mystery / foreshadow の `(targetId, payoffEventId)` リンク集合を micro で TP / FP / FN 集計し precision / recall / F1。`payoff_*` は両者の合算。
- **Goal**: `(goalId, character, kind)` の集合一致で TP / FP / FN を計算し `goal_f1`。`goal_status_accuracy` は TP のうち最終 status が ground truth と一致した割合、`goal_accuracy` は status 一致数 /（GT goal 数 + FP）。TP 42 = 7 goals × 6 stories。
- **Conflict**: canonical pair key の集合一致で TP / FP / FN を計算し `conflict_f1`。`conflict_status_accuracy` は TP のうち status と kind が一致した割合。TP 24 = 4 conflicts × 6 stories。
- **Prediction**: engine が生成した予測のうち open を除いた resolved について hit rate と Brier（final / original）を計算。`prediction_revision_f1` は各 resolved 予測について「madeChapter より後、resolvedChapter（deadline miss なら deadlineChapter）以前」に観測された対象イベント（mystery なら `mystery_cue`、goal なら `goal_blocked` / `goal_unblocked`、conflict なら `conflict_escalate`）の集合 E と、engine の revision の evidence id 集合 A を比較した micro F1。`revision_direction_accuracy` は revision の方向（support で上昇、refute で下降）の一致率。
- **Evidence grounding**: engine が記録した support claim（payoff link ごと、goal ごと、conflict ごと、prediction revision の evidence id ごと）のうち、実在する観測イベント id を持ち、予測・構造の type / target と整合する割合。claim が 0 件の variant は 0.0 と定義する。`evidenceless_claims = total − valid`。
- **Tension**: 各 story について engine の per-chapter tension と GT tension の Spearman 順位相関を計算し、6 story のマクロ平均を `tension_spearman` とする。片方が定数系列の場合は 0.0 と定義する。
- **Future-info leakage**: `future_info_leakage_violations = prefix_mismatches + future_evidence_violations`。prefix check は全 story × 全 chapter（59 回）について、prefix だけを処理した新規 engine の snapshot と full run の `chapterSnapshot(k)` の JSON 一致を比較する。future evidence は予測の revision / supporting / refuting evidence が `madeChapter` 以前または deadline 以降のイベントを指していないかを検査する。

### 3.3 Variants

| variant | 内容 |
|---|---|
| `full` | 全機構を有効化 |
| `no_foreshadow_tracker` | mystery / foreshadow tracker、payoff linking、mystery 関連の tension 項、mystery 予測を無効化 |
| `no_goal_conflict_tracker` | goal / conflict tracker、inferred goal / conflict、goal・conflict 関連の tension 項、それらの予測を無効化 |
| `no_evidence_linked_prediction_revision` | 予測の生成・outcome・Brier は行うが、supporting / refuting evidence による revision を無効化 |
| `no_tension_model` | tension を全 chapter 0.0 に固定（他は full と同じ） |
| `bag_of_events_baseline` | 永続状態を持たず、chapter ごとの dramatic イベント種別の減衰カウントと surprise / stakes から tension を計算。構造・予測・証拠リンクは一切出力しない |

Bag-of-events baseline の tension は `dramatic = Σ event 重み`（mystery_introduced 1.5, mystery_payoff 1.2, conflict_escalate 1.2, conflict_start 1.0, goal_blocked 1.0, goal_abandoned 0.9, foreshadow_payoff 0.8, conflict_resolved 0.8, goal_achieved 0.7, mystery_cue 0.5, foreshadow_planted 0.4）、`rDram = 0.55*min(1, dramatic/4) + 0.28*prev1 + 0.17*prev2`、`rSurprise` / `rStakes` は engine と同じ減衰和とし、`tension = clamp(0.45*rDram + 0.30*rSurprise + 0.25*rStakes, 0, 1)`。

## 4. 結果

### 4.1 総合指標（`results/narrative/narrative_eval.json`、6 stories / 59 chapters / 473 events）

| variant | payoff P / R / F1 | goal F1 / accuracy | conflict F1 / status acc | pred resolved (open) | hit rate | Brier (final) | Brier (original) | revision F1 | grounding | tension ρ | leakage violations |
|---|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| **full** | **1.0000 / 1.0000 / 1.0000** | **1.0000 / 1.0000** | **1.0000 / 1.0000** | **260 (42)** | **0.1154** | **0.0877** | **0.0977** | **1.0000** | **1.0000** | **0.9818** | **0** |
| no_foreshadow_tracker | 0.0000 / 0.0000 / 0.0000 | 1.0000 / 1.0000 | 1.0000 / 1.0000 | 204 (36) | 0.0882 | 0.0792 | 0.0835 | 1.0000 | 1.0000 | 0.9038 | 0 |
| no_goal_conflict_tracker | 1.0000 / 1.0000 / 1.0000 | 0.0000 / 0.0000 | 0.0000 / 0.0000 | 56 (6) | 0.2143 | 0.1184 | 0.1493 | 1.0000 | 1.0000 | 0.9139 | 0 |
| no_evidence_linked_prediction_revision | 1.0000 / 1.0000 / 1.0000 | 1.0000 / 1.0000 | 1.0000 / 1.0000 | 260 (42) | 0.1154 | 0.0977 | 0.0977 | 0.0000 | 1.0000 | 0.9818 | 0 |
| no_tension_model | 1.0000 / 1.0000 / 1.0000 | 1.0000 / 1.0000 | 1.0000 / 1.0000 | 260 (42) | 0.1154 | 0.0877 | 0.0977 | 1.0000 | 1.0000 | 0.0000 | 0 |
| bag_of_events_baseline | 0.0000 / 0.0000 / 0.0000 | 0.0000 / 0.0000 | 0.0000 / 0.0000 | 0 (0) | 0.0000 | 0.0000 | 0.0000 | 0.0000 | 0.0000 | 0.5247 | 0 |

注: bag_of_events_baseline の Brier 0.0 は resolved 予測が 0 件のためで、予測性能が良いという意味ではない。grounding 0.0 も claim が 0 件のためである。`no_tension_model` の ρ = 0.0 は tension が全 chapter 0 の定数系列になるためである。

### 4.2 full の内訳

| 項目 | 値 |
|---|---:|
| mystery payoff TP / FP / FN | 12 / 0 / 0（precision 1.0, recall 1.0, F1 1.0） |
| foreshadow payoff TP / FP / FN | 24 / 0 / 0（precision 1.0, recall 1.0, F1 1.0） |
| payoff 合計 TP / FP / FN | 36 / 0 / 0 |
| goal TP / FP / FN | 42 / 0 / 0 |
| conflict TP / FP / FN | 24 / 0 / 0 |
| prediction total / resolved / open | 302 / 260 / 42 |
| prediction hits / hit rate | 30 / 0.1154 |
| prediction Brier final / original | 0.0877 / 0.0977 |
| prediction revision TP / FP / FN | 72 / 0 / 0（revision F1 1.0、revisions 総数 72） |
| revision direction accuracy | 1.0000 |
| evidence claims valid / total | 174 / 174（grounding 1.0、evidenceless claims 0） |
| tension Spearman | 0.9818 |
| prefix checks / mismatches | 59 / 0 |
| future evidence violations | 0 |
| wall time（JSON 記録値の一例） | 163 ms（実行ごとに変動） |

### 4.3 dev / test split（full）

| split | stories | chapters | events | payoff F1 | goal F1 / acc | conflict F1 | pred resolved (open) | Brier final / original | revision F1 | grounding | tension ρ | leakage |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| dev | 3 | 29 | 232 | 1.0000 | 1.0000 / 1.0000 | 1.0000 | 130 (21) | 0.0878 / 0.0978 | 1.0000 | 1.0000 | 0.9879 | 0 |
| test | 3 | 30 | 241 | 1.0000 | 1.0000 / 1.0000 | 1.0000 | 130 (21) | 0.0875 / 0.0977 | 1.0000 | 1.0000 | 0.9758 | 0 |

dev / test で構造指標は同じく 1.0000、Brier と tension ρ も近い。test は seed と語彙が disjoint であり、test 固有の調整は行っていない。

### 4.4 Ablation deltas（variant − full、overall）

| variant | payoff_f1 | goal_f1 | goal_acc | conflict_f1 | hit_rate | Brier final | Brier original | revision_f1 | grounding | tension ρ | leakage |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| no_foreshadow_tracker | −1.0000 | 0.0000 | 0.0000 | 0.0000 | −0.0272 | −0.0085 | −0.0142 | 0.0000 | 0.0000 | −0.0780 | 0.0 |
| no_goal_conflict_tracker | 0.0000 | −1.0000 | −1.0000 | −1.0000 | +0.0989 | +0.0307 | +0.0516 | 0.0000 | 0.0000 | −0.0679 | 0.0 |
| no_evidence_linked_prediction_revision | 0.0000 | 0.0000 | 0.0000 | 0.0000 | 0.0000 | +0.0100 | 0.0000 | −1.0000 | 0.0000 | 0.0000 | 0.0 |
| no_tension_model | 0.0000 | 0.0000 | 0.0000 | 0.0000 | 0.0000 | 0.0000 | 0.0000 | 0.0000 | 0.0000 | −0.9818 | 0.0 |
| bag_of_events_baseline | −1.0000 | −1.0000 | −1.0000 | −1.0000 | −0.1154 | −0.0877 | −0.0977 | −1.0000 | −1.0000 | −0.4571 | 0.0 |

- **Foreshadow / mystery**: full は mystery 12/12、foreshadow 24/24 の payoff リンクを、cue のみ（明示 id なし）で生成された payoff を含めて正しく解決した。`no_foreshadow_tracker` ではこれらが 0 になり、tension ρ は 0.9818 → 0.9038（−0.0780）に下がる。予測対象から mystery が消えるため resolved は 260 → 204、Brier は 0.0877 → 0.0792 と小さくなるが、これは予測集合が変わるためで品質向上ではない（第 5 節参照）。
- **Goal / conflict**: full は goal 42/42（explicit 30 + inferred 12）、conflict 24/24（explicit 12 + inferred 12）を検出した。`no_goal_conflict_tracker` では両者 0、tension ρ は 0.9139（−0.0679）、prediction resolved は 56 のみになる。Brier は 0.1184、hit rate 0.2143 と見かけ上高くなるが、mystery 予測だけの部分集合の値である。
- **Prediction revision**: full の Brier は 0.0877（revision なし 0.0977、差分 −0.0100）。revision F1 は 1.0 → 0.0。original Brier は両者 0.0977 で、made-at 確率だけのスコアは変わらない。証拠リンクの claim 数は full 174、no_revision 102（予測 revision 分が減る）で、どちらも grounding 1.0。
- **Tension**: `no_tension_model` 以外の全 variant が因果的な tension を計算し、Spearman は full 0.9818、foreshadow 無し 0.9038、goal/conflict 無し 0.9139、bag-of-events 0.5247。bag-of-events は構造・予測・grounding がすべて 0 である。
- **Leakage**: 全 6 variants で prefix mismatches 0、future evidence violations 0、`future_info_leakage_violations = 0`。prefix checks は各 variant 59 回（6 stories の全 chapter 数）。

## 5. 失敗・制限（率直な限界）

1. **合成データ依存とスキーマ整合**: 6 stories / 473 events はすべて Java コードで生成した合成データである。GT の payoff / goal / conflict は generator が知っており、event type、cue 語彙の disjoint 性、閾値（inferred goal は同種 action 2 回、inferred conflict は known character の blocker、mystery の cue は各 thread 固有）が engine のルールと整合するよう設計されている。1.000 は open-domain の narrative understanding 性能ではなく、仕様検証の上限値に近い。実テキスト・実小説・脚本での評価は未実施である。
2. **入力が構造化イベントに限定**: 生テキストからのイベント抽出、共参照、省略、比喩、皮肉、語り手の信頼性、flashback による語り直しは扱わない。cue 重複リンクは完全一致トークンのみである。
3. **Tension の ground truth が合成 proxy**: GT tension は generator の latent state に engine と少し違う重み（0.20 / 0.12 / 0.30 / 0.16 / 0.13 / 0.09 + noise）を適用した合成系列であり、人間読者の suspense rating ではない。ρ = 0.9818 は「同型の状態推定ができている」ことの確認であり、Dramatis のような読者評価との一致を意味しない。重み（0.24 / 0.14 / 0.26 / 0.14 / 0.12 / 0.10 等）と予測確率式は hand-tuned で、学習していない。
4. **予測設計への依存**: 予測は engine が `endChapter` に生成し、期限は常に 2 chapters。hit rate 0.1154 は「2 chapters 以内の解決」が実際に少ないためで、タスク設定依存である。Brier 0.0877（revision なし 0.0977）の差は約 0.010（相対約 10%）で、6 stories 由来の 260 resolved predictions に基づく。シードを変えた信頼区間や有意性検定はない。「証拠に基づく revision が常に Brier を改善する」とは言えず、本 generator では refute cue が miss 前に、support cue が payoff 直前に来るよう配置している。
5. **Ablation の一部指標は比較不能**: `no_foreshadow_tracker` では mystery 予測が消えるため Brier 0.0792 と full より小さくなるが、予測対象集合が変わるためで品質向上ではない。`no_goal_conflict_tracker` は hit rate 0.2143 と高く見えるが resolved 56 件のみである。prediction 指標は「その variant が生成した予測集合」に対する値であり、被覆率は `prediction_total` / `prediction_resolved` を併記して読む必要がある。
6. **推論ルールの限定**: inferred goal は同一 `(character, actionType, target)` の action が 2 回以上、inferred conflict は known character による `goal_blocked` のみ。対立する目標の自動検出、共起による conflict 推定、goal の階層・放棄理由の推論はない。`blockedCount` は unblock で 1 減算する簡易カウントである。foreshadow は mystery と独立に解決され、mystery 解決に伴う自動解決はしない。
7. **Prediction revision の意味論**: revision は confidence の線形加算（+0.07 / −0.12 / −0.10 に strength を乗算、[0.03, 0.97] clamp）で、ベイズ更新ではない。予測ごとの同一証拠の重複到着を弾く仕組みはない。deadline は固定 2 chapters、horizon の学習はない。story 終了時に open の予測は Brier から除外され、open 自体の calibration は評価していない。
8. **Evidence grounding の定義**: 「記録された support claim のうち、実在する観測イベント id を持ち、type / target が整合するものの割合」であり、claim が 0 件の baseline は 0.0 になる。構造化 variant が 1.0 なのは engine が観測イベント id をそのまま保存しているためで、claim の内容が真に妥当かの意味検証ではない。`no_evidence_linked_prediction_revision` は予測 revision の証拠が 0 件（revision F1 0.0）だが、他の構造 claim は 102/102 有効で grounding 1.0 のままである。
9. **Prefix invariance / leakage の射程**: engine が未来を参照しないことは構造上ほぼ自明で、テストは実装漏れの検出用である。59 prefix checks は variant ごとに 0 mismatch、future evidence violations も 0。ただし snapshot は engine の内部状態のみを対象とし、外部の入力パイプラインが未来情報を混ぜないことまでは保証しない。
10. **永続化・性能・Android**: snapshot は Map / List のみで JSON 化可能だが、engine 自体の保存・再開 API は未実装。benchmark は 6 stories を full で約 0.2 s 未満で処理するが、実規模の長編や大量ストリームでのスケーラビリティ評価はない。Android 実機での計測も行っていない。

## 6. API / Android portability

- `dev.engawa.cognitive.narrative` の src は pure Java 17、`java.util` のみに依存する（benchmark のみ `dev.engawa.world.Json` と `java.nio.file` を使用）。外部ライブラリ、SQLite、org.json、ネットワーク、スレッド、乱数、現在時刻に依存しない。
- `NarrativeEvent` は public field の POJO、`NarrativeEngine` は `beginChapter` / `observe` / `endChapter` の逐次 API と `snapshot()` の Map 出力だけを持つ。Android では Kotlin の data class と `when` で同型に再実装しやすく、UI へは chapter ごとの snapshot（tension 推移、open mysteries、goal / conflict status、prediction ledger）をそのまま渡せる。
- 状態は chapter 単位で完結し、`chapterSnapshot(k)` を保存すれば中断・再開や UI のスクラブ表示に使える（現状はインメモリのみ）。JSON 化は benchmark では既存 `Json.stringify` を使っている。

## 7. 再現コマンド

PowerShell（`$root` は実際の research root に置き換える）:

```powershell
$root = "C:\Users\junca\OneDrive\ドキュメント\Default Project\Engawa-cognitive-intelligence-lab\research\cognitive-intelligence-lab"
$deps = "$env:LOCALAPPDATA\Temp\opencode\episodic\deps"
$cp = "$deps\sqlite-jdbc-3.46.1.3.jar;$deps\slf4j-api-2.0.16.jar;$deps\slf4j-nop-2.0.16.jar"
$classes = "$env:LOCALAPPDATA\Temp\opencode\subagent-a-allclasses"

# 全ソースコンパイル（本作業時 122 files、exit 0、unchecked note のみ）
$files = Get-ChildItem "$root\java\src","$root\java\bench","$root\java\test" -Recurse -Filter *.java | % FullName
javac -encoding UTF-8 -cp $cp -d $classes $files

Set-Location $root
java -Dfile.encoding=UTF-8 -cp "$classes;$cp" dev.engawa.cognitive.narrative.NarrativeTest
java -Dfile.encoding=UTF-8 -cp "$classes;$cp" dev.engawa.cognitive.narrative.NarrativeBenchmark
```

- 本作業時の結果: compile exit 0、`== NARRATIVE TESTS passed=49 failed=0 ==`、`wrote results\narrative\narrative_eval.json`。
- narrative パッケージと依存（`dev.engawa.world.Json` を含む world）だけを部分コンパイルして実行する場合は、`$files` を `java\src\dev\engawa\world`、`java\src\dev\engawa\cognitive\narrative`、`java\test\dev\engawa\cognitive\narrative`、`java\bench\dev\engawa\cognitive\narrative` の `*.java` に限定すればよい。
- ベンチマークの出力先は引数で変更可能（既定 `results/narrative/narrative_eval.json`）。結果は決定的で、seed と generator が同じ限り再現する。

## 8. ファイル一覧

| パス（research root 相対） | 役割 |
|---|---|
| `java/src/dev/engawa/cognitive/narrative/NarrativeConfig.java` | 機構フラグと ablation 設定 |
| `java/src/dev/engawa/cognitive/narrative/NarrativeEvent.java` | 観測 chapter / scene fact の POJO |
| `java/src/dev/engawa/cognitive/narrative/NarrativeEngine.java` | foreshadow / mystery、goal / conflict、causal tension、prediction ledger、snapshot 本体 |
| `java/test/dev/engawa/cognitive/narrative/NarrativeTest.java` | 49 checks の単体テスト（prefix invariance 含む） |
| `java/bench/dev/engawa/cognitive/narrative/NarrativeBenchmark.java` | 合成 story generator、GT、6 variants、baseline、metrics |
| `results/narrative/narrative_eval.json` | ベンチマーク結果（meta, story_stats, variants, ablation deltas） |
| `NARRATIVE_INTELLIGENCE_REPORT.md` | 本レポート |
