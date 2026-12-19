# TRUTH_MAINTENANCE_REPORT.md — 証拠維持型 World Model（Priority 2）

## 0. 目的と要約

既存の Dynamic World Model（`dev.engawa.world.WorldModel` / `BeliefEngine` / `EvidenceGraph` / `Ev`）を置き換えず、その上に「証拠・前提・導出規則の撤回や訂正が起きたときに、依存する派生信念を再帰的に再評価し、矛盾と予測を監査可能に保つ」層を追加した。新規パッケージは `dev.engawa.cognitive.truth` で、JDK 17 標準ライブラリのみで動作する。

- `TruthMaintenanceEngine`: JTMS/ATMS-lite。node の provenance（`observed` / `derived` / `assumed`）を不変に保ち、support / out-justification の fixpoint 再評価、矛盾検出・解消、version history、複数支持・代替仮説の保持を提供する。
- `EventCalculusLayer`: bi-temporal Event Calculus。`eventTime`（世界での発生時刻）と `recordedTime`（知識に到達した時刻）を分離し、`holdsAt(fluent, eventTime, asKnownAt)` と inertia、retroactive insertion / retraction、belief history を提供する。
- `PredictionLedger`: 予測の原始値・根拠・revision 履歴を不変保存し、観測結果との照合（hit / miss / open）、Brier score、証拠訂正後の再スコアを提供する。
- `WorldModelTruthAdapter`: 既存 `Ev` / `WorldModel` を読み取り専用で TMS の observed evidence と derived projection に変換する。
- 検証: `TruthMaintenanceTest` は **79 checks all pass**、既存 `dev.engawa.world.TestSuite` は **44/44 pass**（無変更）。`TruthMaintenanceBenchmark` は合成 36 scenarios（dev 18 / test 18、seeds 4201 / 4202）で、full が構造・時間・予測 status の全指標 1.000（prediction Brier は 0.0656）を達成し、5 つの ablation / naive baseline が機構ごとに低下することを確認した。結果は `results/truth/truth_eval.json`。

## 1. 既存研究・既存ラボとの関係

### 1.1 研究との対応

- **JTMS**: Doyle (1979) "A Truth Maintenance System" (Artificial Intelligence 12(3), 231–272)。node と justification による信念維持、antecedent の撤回に伴う再評価という考え方を採用した。本実装は well-founded モデル計算や依存 directed backtracking ではなく、support / out-justification の同期 fixpoint 反復で近似している。
- **ATMS**: de Kleer (1986) "An assumption-based TMS" (Artificial Intelligence 28(2), 127–162)。複数仮説・文脈の保持という動機は共有するが、本実装は環境ラベル（label = assumptions の集合）を全列挙せず、明示的な `assumed` node、`alternativeGroup`、`exclusive_pair` nogood のみを扱う "ATMS-lite" である。Forbus & de Kleer (1993) *Building Problem Solvers* (MIT Press) の justification / contradiction の整理を参照した。
- **Event Calculus**: Kowalski & Sergot (1986) "A logic-based calculus of events" (New Generation Computing 4, 67–95)。`initiate` / `terminate` と inertia による fluent の真理値計算を離散イベント列に単純化して実装した。McCarthy & Hayes (1969) "Some philosophical problems from the standpoint of artificial intelligence" (Machine Intelligence 4) の frame problem / inertia の枠組みに対応する。
- **Bi-temporal / as-known-at**: Snodgrass & Ahn (1986) "Temporal Databases" (Computer 19(9), 35–42)、Jensen & Snodgrass (1999) "Temporal Data Management" (IEEE TKDE 11(1), 36–44) の valid time / transaction time の区別を、本実装では `eventTime` と `recordedTime` の 2 軸に単純化した。SQL 型の完全な bitemporal モデルではなく、イベント単位の追記型ログである。
- **予測スコア**: Brier (1950) "Verification of forecasts expressed in terms of probability" (Monthly Weather Review 78(1), 1–3)。Brier score と hit / miss を採用した。Murphy (1973) の calibration / refinement 分解や ECE は未実装である。

### 1.2 既存ラボの Dynamic World Model との関係

- 既存 `dev.engawa.world` は structured event に対する episode ベース Bayesian belief（`BeliefEngine`）、evidence lineage による重複排除（`EvidenceGraph`）、decay、retraction、矛盾記録、予測・伏線・因果候補までを持つ（`WORLD_MODEL_REPORT.md`）。本パッケージはこれを fork せず、既存ファイルを無変更で残す。
- 既存 `BeliefEngine` は「現在可視な証拠から変数を再計算する」が、derived node の多段 justification、out-justification による明示的矛盾状態、代替仮説のグループ保持、予測履歴の不変性を直接は扱わない。そこを TMS / EC / ledger で補完する。
- `WorldModelTruthAdapter` は `Ev` を `ev:<eventId>` の observed node に変換し、`WorldModel.ingest` は呼ばずに `wm.events` を読むだけである。`projectBelief` は `BeliefEngine.Result` の independent evidence を antecedent とする derived projection を作る。テストでは、既存 `WorldModel` の場所 belief が `library` のままであること、同じ evidence を TMS に取り込んでも WorldModel が変化しないこと、WorldModel 側の retraction と TMS 側の retraction が独立に整合することを確認している（`existing_world_model_unchanged`, `adapter_projection_invalidated_by_retraction` など）。

## 2. 実装メカニズム

### 2.1 TruthMaintenanceEngine（JTMS/ATMS-lite）

**Node**: `id`, `proposition`, `provenance`（`observed` / `derived` / `assumed`、作成時に固定）, `state`（`IN` / `OUT` / `UNKNOWN` / `CONTRADICTED`）, `confidence`, `inConfidence`, `outConfidence`, `alternativeGroup`, `everIn`, `hasInSupport`, `hasOutSupport`。

- provenance は不変。`derived` / `assumed` node に対する `observe()` は無視され、`promotionBlockedObservations` を加算する（derived を observed に昇格させない）。observed / assumed node に後から justification を追加しても provenance は変わらない。
- **Justification**: `SUPPORT`（in）または `OUT_JUSTIFICATION`（out）。antecedent node id のリスト、結論、`ruleConfidence`、`active`、`base`（observation / assumption 用）を持つ。antecedent が存在しなければ unfounded な derived node として UNKNOWN で自動作成する。
- **Support strength**: `ruleConfidence × Π(antecedent.confidence)`。複数 support は noisy-OR `1 - Π(1 - s_i)` で結合し、out-support も同様に結合する。

| in support | out support | everIn | state | confidence |
|---|---|---|---|---|
| あり | あり | — | `CONTRADICTED` | `inConf × (1 - outConf)` |
| あり | なし | — | `IN` | `inConf` |
| なし | あり | — | `OUT` | `1 - outConf` |
| なし | なし | true | `OUT` | `0.0` |
| なし | なし | false | `UNKNOWN` | `0.0` |

- **Fixpoint 再評価**: 全 node を UNKNOWN / confidence 0 から開始し、antecedent が IN の active な justification だけを有効として同期更新する。状態と confidence が収束するまで最大 `max(24, 4 × node 数 + 12)` pass を回す。過去の IN 状態を初期値に使わないため、base を失った cycle は IN を維持できず、base のない相互支持 cycle は UNKNOWN のままになる。
- **撤回・削除**: `retractEvidence(nodeId, at)` は observed / assumed の base justification を無効化して再評価する。`removeJustification(id, at)` は任意の justification を無効化する。再評価により子孫は再帰的に OUT になる。`propagateRetraction=false` の ablation では再評価を飛ばし、直接対象だけ OUT にして子孫を stale IN のまま残す。
- **代替支持・複数仮説**: 独立した複数 support はすべて保持され、1 つを撤回しても他が残れば IN。`assume(id, proposition, confidence, group, at)` で同じ `alternativeGroup` の仮説を複数 IN で保持でき、`alternatives(group)` で参照できる。`retainAlternatives=false` の ablation では、同じ結論への新しい support が以前の非 base support を無効化し、同じ group の新しい assumption が以前の assumption を無効化する（single-hypothesis 挙動）。
- **矛盾**: (1) `node_conflict`: 同一 node に有効な in-support と out-support が両方あるとき（state は `CONTRADICTED`）。(2) `exclusive_pair`: `declareExclusive(a, b, at)` で宣言した排他 pair の両方が IN のとき。open な contradiction record を保持し、再評価で解消すると `status="resolved"`、`resolution`（`opposing_support_removed` / `support_removed_or_defeated` / `supports_removed` / `kept:<node>` / `neither_supported`）、`resolvedAt` を記録する。`hasOpenContradiction(nodeId)`、`openContradictions()` で参照する。
- **Version history**: 状態・confidence・矛盾のいずれかが変化した再評価ごとに `{version, at, cause, opened_contradictions, resolved_contradictions, changes:[{node, before_state, after_state, before_confidence, after_confidence}]}` を追記する。`nodeHistory(id)` で node 単位の履歴を取得できる。

主要 API:

```java
Node observe(String id, String proposition, double confidence, String evidenceId, long at);
Node assume(String id, String proposition, double confidence, String group, long at);
Node addJustification(String justId, List<String> antecedentIds, String conclusionId, double ruleConfidence, String label, long at);
Node addOutJustification(String justId, List<String> antecedentIds, String conclusionId, double ruleConfidence, String label, long at);
boolean removeJustification(String justId, long at);
boolean retractEvidence(String nodeId, long at);
void declareExclusive(String a, String b, long at);
String stateOf(String id); String provenanceOf(String id); double confidenceOf(String id); boolean isIn(String id);
List<Contradiction> contradictions(); List<Contradiction> openContradictions(); boolean hasOpenContradiction(String nodeId);
List<Node> alternatives(String group); List<Map<String,Object>> history(); List<Map<String,Object>> nodeHistory(String id);
```

### 2.2 EventCalculusLayer

- データ: `Event{eventId, fluent, kind = initiate | terminate, eventTime, recordedTime, confidence, seq}`、`Retraction{correctionId, targetEventId, recordedTime}`、`Snapshot{fluent, eventTime, asKnownAt, holds, confidence, decisiveEventId}`。
- 意味論: `snapshotAt(fluent, t, k)` は `recordedTime <= k` かつ `k` 時点で未撤回の event のうち `eventTime <= t` の最新を `(eventTime, recordedTime, seq)` の順で選び、`initiate` なら `holds = true`、`terminate` なら `false` を返す。event が無ければ `false`（initiation 前を unknown ではなく false とする closed-world 近似）。
- `holdsAt(fluent, eventTime, asKnownAt)`、`confidenceAt`、`beliefHistory(fluent, eventTime)`（知識時刻ごとの真理値変化点）、`retractEvent(target, recordedTime, correctionId)`、`versionLog` を提供する。
- `bitemporal=false` ablation: 同 id の event は上書き、retraction は即時削除、クエリは `asKnownAt` を無視して現在の event 集合のみを見る。`beliefHistory` は現在値 1 点のみを返す。

### 2.3 PredictionLedger

- `record(id, madeAt, eventTime, proposition, probability, expectedValue, evidenceIds)`: original fields（probability / madeAt / eventTime / expectedValue）は final で不変。
- `reconcile(id, outcome, actualValue, at, reason, evidenceIds)`: revision を append する。`outcome == null` は OPEN に戻す（結果証拠の撤回）。`status = hit` iff `(probability >= 0.5) == outcome`、それ以外は miss。Brier は `(probability - y)^2`（y は outcome の 0/1）。各 revision は original probability、Brier、valueError（actualValue − expectedValue）を保持し、元予測の probability / madeAt / eventTime は変更しない。
- 集計は最新 revision が resolved の予測のみを対象に `resolvedCount`, `hitCount`, `sumBrier`, `aggregateBrier`, `hitRate`, `openCount` を返す。`enabled=false` ablation では record / reconcile が no-op。

### 2.4 WorldModelTruthAdapter

- `propositionOf(Ev)`: location / possession / emotion / relation / topic 系の属性から `location(Mira)=harbor` のような命題文字列を作る。該当しない Ev は `<eventType>#<eventId>`。
- `observeEv(engine, ev, at)`: retraction event（`retractsEventId` あり）は対象 evidence node を `retractEvidence` し、retraction 自体は node にしない。それ以外は `ev:<eventId>` を OBSERVED として `observe` する。
- `ingestWorldModel(engine, wm, asKnownAt, eventTimeCap)`: `availableMs <= asKnownAt && mediaMs <= eventTimeCap` の Ev のみを取り込む。WorldModel は読み取り専用で変更しない。
- `projectBelief(engine, wm, variable, asKnownAt, eventTimeCap, at)`: `wm.currentBelief` の結果が非 null なら、independent evidence（無ければ evidenceIds）のうち TMS に存在して IN の node を antecedent として `belief:<variable>=<value>` を derived node として justification で作る。証拠 node が無ければ observed projection として observe する。

## 3. 評価設計

- 合成 36 scenarios = 6 types × 3 repeats × 2 splits（dev 18、test 18）。dev seed 4201、test seed 4202。scenario seed = `splitSeed × 1000 + typeOrdinal × 10 + repeat`。base time は scenario ごとに 10,000,000 ms ずらす。dev / test は seed と scenario id が disjoint で、test でのハイパーパラメータ調整は行っていない。
- 全データは `TruthMaintenanceBenchmark` 内で決定的に生成する合成データであり、外部データは使用していない。

| type | 内容 | full の主な probe 数（両 split 合計） |
|---|---|---:|
| A | justification chain（A→B→C→D）/ diamond（A→B, A→C, B∧C→D）の撤回、および justification 単体削除 | retraction probes 16 |
| B | 2 独立 support の片方撤回（撤回順を repeat で入替）、alternative hypothesis group の片方撤回 | alt probes 6、retraction probes 6、derived probes 4 |
| C | out-justification による node conflict（support 追加で confidence 上昇 → 矛盾で低下 → 撤回で復元）と exclusive pair（repeat 1） | 矛盾 positive checkpoint 6、resolution 6、confidence 14 |
| D | Event Calculus の inertia / termination / re-initiation / delayed availability | inertia queries 36 |
| E | retroactive insertion、event retraction + inertia、同時刻 correction chain、belief history | retro queries 34、history probes 6 |
| F | prediction 保存 → 初期 outcome → outcome 訂正 → 再スコア、未解決予測 | resolved 期待 12、revision checks 18、preserve 6、open 6 |

- provenance probe: derived node 22（A 18 + B 4）、observed node 6（A）。
- contradiction の TN checkpoint は A / B / C の最終状態（1 scenario 1 回、両 split で 18）。

**Variants**:

| variant | 内容 |
|---|---|
| `full` | JTMS/ATMS-lite + alternatives + recursive re-evaluation + bi-temporal EC + prediction ledger |
| `no_alt_hypotheses` | `retainAlternatives=false`。新しい support / hypothesis が古い代替を置換 |
| `no_derivation_reeval` | `propagateRetraction=false`。証拠・justification 削除後に再評価せず、子孫が stale IN のまま残る |
| `no_bitemporal` | `EventCalculusLayer.bitemporal=false`。in-place overwrite / remove、`asKnownAt` 無視 |
| `no_prediction_ledger` | `PredictionLedger.enabled=false`。予測を保存・照合しない |
| `naive_overwrite` | single-slot belief store。最初の support のみ保持し後続 support を無視、retraction は直接 witness 1 段のみ伝播、矛盾記録なし、derived も provenance `observed` と誤ラベル、bitemporal 無効、ledger なし |

**指標定義**:

- `retraction_correctness` = 撤回後に OUT が期待される probe のうち OUT になった割合。`stale_derived_rate` = 同 probe のうち IN のまま残った割合。
- `alternative_retention_rate` = 片方の support / hypothesis 撤回後も IN が期待される probe の成功率。
- `contradiction_precision / recall / f1` = 矛盾 checkpoint（open 期待 vs 非 open 期待）に対する検出の P / R / F1。`contradiction_resolution_accuracy` = 矛盾検出後に撤回で open が解消し状態が復元した割合。`confidence_update_accuracy` = 支持追加で上昇、矛盾で低下、撤回で復元の確認割合。
- `inertia_query_accuracy`（D）、`retroactive_temporal_accuracy`（E）、`temporal_query_accuracy`（D+E 合算）、`belief_history_accuracy`（E の old/new 系列一致）。
- `prediction_hit_rate` = hit 数 / 期待 resolved 予測数（12）。`prediction_brier` = 期待 resolved 予測数に対する Brier 平均。ledger 無効や予測欠損は hit 0、欠損 1 件あたり Brier 0.25（uninformative 予測と同値）のペナルティで集計するベンチマーク規約。`prediction_revision_accuracy` = 初期 reconcile、訂正後、履歴 2 revision の 3 検査 × 6 scenarios。`prediction_original_preserved_rate` = 元の probability / madeAt / 初期 revision の Brier が保持されているか。`prediction_open_tracking_accuracy` = 未照合 P3 が OPEN か。
- `derived_provenance_accuracy` = expected DERIVED node の provenance が DERIVED である割合。`derived_labeled_observed_rate` = OBSERVED と誤ラベルされた割合（低いほど良い）。`observed_provenance_accuracy` = observed node が OBSERVED である割合。

## 4. 結果

### 4.1 総合指標（`results/truth/truth_eval.json`、両 split 合計）

| variant | retraction_correctness | stale_derived_rate | alternative_retention_rate | contradiction_f1 | contradiction_resolution_accuracy | confidence_update_accuracy | temporal_query_accuracy | belief_history_accuracy | prediction_hit_rate | prediction_brier | prediction_revision_accuracy | prediction_original_preserved_rate | derived_provenance_accuracy | derived_labeled_observed_rate |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| **full** | **1.0000** | **0.0000** | **1.0000** | **1.0000** | **1.0000** | **1.0000** | **1.0000** | **1.0000** | **1.0000** | **0.0656** | **1.0000** | **1.0000** | **1.0000** | **0.0000** |
| no_alt_hypotheses | 1.0000 | 0.0000 | 0.3333 | 1.0000 | 1.0000 | 1.0000 | 1.0000 | 1.0000 | 1.0000 | 0.0656 | 1.0000 | 1.0000 | 1.0000 | 0.0000 |
| no_derivation_reeval | 0.0909 | 0.9091 | 1.0000 | 0.6667 | 0.0000 | 0.7143 | 1.0000 | 1.0000 | 1.0000 | 0.0656 | 1.0000 | 1.0000 | 1.0000 | 0.0000 |
| no_bitemporal | 1.0000 | 0.0000 | 1.0000 | 1.0000 | 1.0000 | 1.0000 | 0.7429 | 0.0000 | 1.0000 | 0.0656 | 1.0000 | 1.0000 | 1.0000 | 0.0000 |
| no_prediction_ledger | 1.0000 | 0.0000 | 1.0000 | 1.0000 | 1.0000 | 1.0000 | 1.0000 | 1.0000 | 0.0000 | 0.2500 | 0.0000 | 0.0000 | 1.0000 | 0.0000 |
| naive_overwrite | 0.5455 | 0.4545 | 0.6667 | 0.0000 | 0.0000 | 0.1429 | 0.7429 | 0.0000 | 0.0000 | 0.2500 | 0.0000 | 0.0000 | 0.0000 | 1.0000 |

### 4.2 full の内訳と probe 数

| 項目 | 値 |
|---|---:|
| retraction probes / correct | 22 / 22 |
| alternative probes / correct | 6 / 6 |
| contradiction TP / FP / FN / TN | 6 / 0 / 0 / 18（precision 1.0, recall 1.0, F1 1.0） |
| contradiction resolution | 6 / 6 |
| confidence update probes | 14 / 14 |
| inertia queries | 36 / 36 |
| retroactive queries | 34 / 34 |
| belief history probes | 6 / 6 |
| prediction resolved expected | 12、hits 12（hit rate 1.0000）、Brier 0.0656 |
| prediction revision checks / original preserved / open tracking | 18 / 18、6 / 6、6 / 6 |
| derived provenance probes | 22 / 22（derived_labeled_observed_rate 0.0） |
| observed provenance probes | 6 / 6 |
| dev / test の prediction Brier | 0.0653 / 0.0660（他の rate 指標は両 split とも 1.0000） |
| wall time（full、JSON 記録値の一例） | 66 ms（実行ごとに変動） |

補足: F シナリオでは P1 の outcome が false → true に訂正され、P2 は低確率予測に対して false が観測されるため、両方とも最終 status は hit になる。12/12 hit はシナリオ構成によるもので、難易度の低さを反映している（Brier 0.0656 は予測確率の精度を測る部分）。

### 4.3 Ablation の変化（full との差分、overall）

| variant | 主な差分（variant − full） |
|---|---|
| no_alt_hypotheses | alternative_retention_rate **−0.6667**（1.0000 → 0.3333）。他の指標は full と同一 |
| no_derivation_reeval | retraction_correctness **−0.9091**（→ 0.0909）、stale_derived_rate **+0.9091**、contradiction_f1 **−0.3333**（TP 6 / FP 6 / FN 0）、contradiction_resolution_accuracy **−1.0000**、confidence_update_accuracy **−0.2857**（→ 0.7143）。alternative_retention_rate は 1.0000 のままだが、これは stale IN を残すためであり stale_derived_rate が失敗を露呈する |
| no_bitemporal | temporal_query_accuracy **−0.2571**（→ 0.7429、inertia 30/36 = 0.8333、retroactive 22/34 = 0.6471）、belief_history_accuracy **−1.0000**（→ 0.0） |
| no_prediction_ledger | prediction_hit_rate **−1.0000**、prediction_brier **+0.1844**（→ 0.2500）、prediction_revision_accuracy / original_preserved_rate **−1.0000** |
| naive_overwrite | retraction_correctness −0.4545（→ 0.5455）、stale_derived_rate +0.4545、alternative_retention_rate −0.3333（→ 0.6667）、contradiction_f1 −1.0000、resolution −1.0000、confidence_update_accuracy −0.8571（→ 0.1429）、temporal −0.2571、belief_history −1.0000、prediction hit / Brier / revision / preservation は no-ledger と同じ、derived_provenance_accuracy −1.0000、derived_labeled_observed_rate **+1.0000** |

- dev / test は同じ傾向で、full の dev / test は全 rate 指標 1.0000、Brier 0.0653 / 0.0660 だった。
- `no_derivation_reeval` の contradiction は、open 検出はできる（TP 6）が撤回後の解消が行われず open が残るため、最終 TN checkpoint が FP になる（FP 6）。
- `naive_overwrite` の alternative_retention_rate 0.6667 は、最初の support のみを保持するため「古い support を先に撤回する」順序では偶然 IN が残る一方、「新しい support を先に撤回する」順序と alternative group では落ちる、という非対称性による。

## 5. 失敗・制限（率直な限界）

1. **合成データ・テンプレート整合**: 36 scenarios は制御された合成テンプレートであり、各 type 3 repeat / split のみ。full の 1.000 は「仕様どおりに実装されている」ことの確認であり、実世界のオープンエンドな推論性能や統計的有意性を示すものではない。
2. **意味的矛盾の非自動検出**: `node_conflict` は out-justification が必要で、`exclusive_pair` は明示宣言が必要である。`location(A)=P1` と `location(A)=P2` のような述語の関数性・排他性を自動推論しない。ルールやオントロジーは呼び出し側の責任である。
3. **ATMS-lite の限界**: 環境ラベルや nogood からの学習、最小矛盾集合の計算はない。代替仮説は group と node の明示が前提である。`retainAlternatives=false` の ablation は「新しい支持が古い支持を置換する」というベンチマーク用の操作的定義であり、JTMS の標準意味論ではない。
4. **矛盾解消は自動撤回ベース**: open conflict のどちらかを優先する意思決定機構はない。out-support の撤回、または exclusive pair の片方の支持喪失で解消する。exclusive pair では両方 IN の間は両者とも IN のままである。
5. **cycle と非単調性**: synchronous fixpoint は UNKNOWN からの反復で unfounded cycle を排除するが、out-justification が循環する非単調ネットワークでは振動しうる。pass 上限で打ち切り、その場合の意味論は保証しない。
6. **確率モデルとしての未校正**: confidence は noisy-OR と積のヒューリスティックであり、確率として校正されていない。信念 confidence の calibration（ECE など）は評価していない。
7. **予測シナリオの作為性**: F シナリオは resolved 予測が 12 件のみで、シード上は 12/12 が hit になるよう構成されている。Brier 0.0656 も 12 件の平均である。欠損予測への 0.25 ペナルティはベンチマーク上の規約であり、自然なスコアではない。
8. **Event Calculus の単純化**: boolean fluent のみ（引数付き fluent は文字列にエンコード）、同時刻イベントは `(recordedTime, seq)` で全順序化、initiation 前は false、連続変化・非単調 fluent・複数値の同時保持は扱わない。confidence は決定的イベントの confidence そのものである。
9. **統合の範囲**: `WorldModelTruthAdapter` は `Ev` / `WorldModel` → TMS の一方向変換と belief projection のデモにとどまり、既存 `CognitiveArchitecture` の実パイプラインには組み込んでいない。テキストからの抽出やルール学習もない。
10. **永続化・性能**: version history はインメモリのみでシリアライズ未実装。fixpoint は全 node × 全 justification を各 pass で走査する O(passes × N × J) で、ベンチマーク規模では full 数十 ms だが、大規模化には index 化が必要である。
11. **naive baseline の弱さ**: `naive_overwrite` は意図的に弱い single-slot baseline であり、既存 `BeliefEngine` のヒューリスティックを同一指標で評価したものではない。既存 engine との比較は今回の範囲外である。

## 6. API / Android portability

- `dev.engawa.cognitive.truth` の src は pure Java 17、`java.util` のみに依存する（`java.nio.file` と `dev.engawa.world.Json` はベンチマークのみ）。外部ライブラリ、SQLite、org.json、ファイル IO、ネットワーク、スレッド、現在時刻、乱数に依存しない。
- データクラスは public field と明示的なメソッドで構成し、Kotlin / Android へそのまま移植しやすい。時刻は `long` の epoch ms で、単位は呼び出し側が統一する。
- 既存 `dev.engawa.world` を import するのは `WorldModelTruthAdapter` のみで、`TruthMaintenanceEngine` / `EventCalculusLayer` / `PredictionLedger` は単独で Android アプリに組み込める。`TruthMaintenanceBenchmark` の出力は既存 `dev.engawa.world.Json` で JSON 化している。
- 永続化する場合は `history()`、`contradictions()`、`versionLog()`、`predictions()`（revision を含む）をそのまま Map / List に写像できるが、シリアライザと再構築 API は未実装である。

主要 API（再掲）:

```java
// Event calculus
boolean addEvent(String eventId, String fluent, String kind, long eventTime, long recordedTime, double confidence);
boolean retractEvent(String targetEventId, long recordedTime, String correctionId);
boolean holdsAt(String fluent, long eventTime, long asKnownAt);
Snapshot snapshotAt(String fluent, long eventTime, long asKnownAt);
List<Snapshot> beliefHistory(String fluent, long eventTime);

// Prediction ledger
Prediction record(String id, long madeAt, long eventTime, String proposition, double probability, double expectedValue, List<String> evidenceIds);
Revision reconcile(String id, Boolean outcome, Double actualValue, long at, String reason, List<String> evidenceIds);
String statusOf(String id); double brierOf(String id); int resolvedCount(); int openCount(); double aggregateBrier(); double hitRate();

// WorldModel adapter
static String nodeId(String eventId);
static String observeEv(TruthMaintenanceEngine engine, Ev ev, long at);
static List<String> ingestWorldModel(TruthMaintenanceEngine engine, WorldModel wm, long asKnownAt, long eventTimeCap);
static String projectBelief(TruthMaintenanceEngine engine, WorldModel wm, String variable, long asKnownAt, long eventTimeCap, long at);
```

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
java -Dfile.encoding=UTF-8 -cp "$classes;$cp" dev.engawa.cognitive.truth.TruthMaintenanceTest
java -Dfile.encoding=UTF-8 -cp "$classes;$cp" dev.engawa.cognitive.truth.TruthMaintenanceBenchmark
java -Dfile.encoding=UTF-8 -cp "$classes;$cp" dev.engawa.world.TestSuite
```

- 本作業時の結果: compile exit 0、`== TRUTH TESTS passed=79 failed=0 ==`、`wrote results\truth\truth_eval.json`、`JAVA_TEST_SUMMARY passed=44 failed=0`。
- truth パッケージと依存（`dev.engawa.world`）だけを部分コンパイルして実行する場合は、`$files` を `java\src\dev\engawa\world`、`java\src\dev\engawa\cognitive\truth`、`java\test\dev\engawa\cognitive\truth`、`java\bench\dev\engawa\cognitive\truth` の `*.java` に限定すればよい。
- ベンチマークの出力先は引数で変更可能（既定 `results/truth/truth_eval.json`）。

## 8. ファイル一覧

| パス（research root 相対） | 役割 |
|---|---|
| `java/src/dev/engawa/cognitive/truth/TruthMaintenanceEngine.java` | JTMS/ATMS-lite 本体（nodes, justifications, alternatives, contradictions, version history） |
| `java/src/dev/engawa/cognitive/truth/EventCalculusLayer.java` | bi-temporal Event Calculus（inertia, as-known-at, retraction, belief history） |
| `java/src/dev/engawa/cognitive/truth/PredictionLedger.java` | 予測台帳（immutable forecast, revisions, Brier, hit/miss/open） |
| `java/src/dev/engawa/cognitive/truth/WorldModelTruthAdapter.java` | 既存 `Ev` / `WorldModel` から TMS への非侵襲 adapter |
| `java/test/dev/engawa/cognitive/truth/TruthMaintenanceTest.java` | 79 checks の単体テスト |
| `java/bench/dev/engawa/cognitive/truth/TruthMaintenanceBenchmark.java` | 36 scenarios × 6 variants の合成ベンチマーク |
| `results/truth/truth_eval.json` | ベンチマーク結果（variants, dev/test/overall, ablation deltas） |
| `TRUTH_MAINTENANCE_REPORT.md` | 本レポート |
