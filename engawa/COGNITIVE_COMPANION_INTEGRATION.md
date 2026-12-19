# COGNITIVE_COMPANION_INTEGRATION.md — Phase 13 認知コンパニオン統合仕様

- ブランチ: `feature/phase13-cognitive-companion`（基点 `7389280` = Phase 12 最終コミット）
- 研究参照: `research/cognitive-intelligence-lab` = `7f4e7ff`（既存知識統合・Priority 1–6 レポート）
- 方針: 既存 `WorldModel` / `WorldModelSession` / `StoryGraph` / `NarrativeMemory` / `PredictionEngine` / `Appraisal` / `Mood` / `PersonalAdaptation.Controller` を置換せず、共通イベント `Ev` と根拠 ID（`event_id`）の上に追加層を接続する。`engawa/` のキャラクター・アニメーション素材・既存 UI は変更しない。
- 既定: **すべてオプトイン**。`cognitiveCompanion` 既定 `false`。OFF では Phase 11/12 のコード経路・出力は不変。ON でも未実データ検証のため研究モデルは shadow/opt-in 扱いで、既存の身体表現・気分 (`Appraisal.Feeling` / `Mood` / 既存 animation ID) だけを使う。
- 有料 API: 追加 0 回。ネットワーク呼び出しなし。個人データなし。Graph Memory（100k 150MB / p95 146ms で目標未達）は既定検索に不採用。公開知識ベースの全量展開も不採用。

## 1. フラグと実行時接続

| フラグ (`SharedPreferences "muse"`) | 既定 | 役割 |
|---|---|---|
| `cognitiveCompanion` | `false` | マスターオプトイン。`CognitiveCompanionFlags.enabled(store)` |
| `cognitiveTruth` | `true` (master ON 時) | 根拠維持層（TMS/Event Calculus/prediction ledger） |
| `cognitiveNarrative` | `true` | 物語理解（伏線・謎・目的・対立・緊張・予測修正） |
| `cognitiveAppraisal` | `true` | OCC/Appraisal 感情と既存 `Appraisal.Feeling` 接続 |
| `cognitiveKnowledge` | `true` | SQLite 知識索引のオンデマンド参照とネタバレ防火壁 |
| `cognitiveReversibleAdaptation` | `true` | 適応 journal/rollback（適応自体は既存 `adaptationEnabled` オプトイン） |

`MuseOverlay.worldModel()` がフラグを読み、`WorldModelSession(..., companion)` を生成。フラグ変更時はセッションを作り直す。`worldModel` 既定 ON の既存動作は変えず、`cognitiveCompanion` OFF では `companion == null` で従来と同一。

## 2. コンポーネント

| クラス | 役割 | 既存との関係 |
|---|---|---|
| `CognitiveCompanionFlags` | オプトインゲート | 既存 `Store.prefs` のみ |
| `TruthMaintenanceLayer` | JTMS/ATMS-lite（観測/派生/仮説の provenance 不変、support/out-justification、fixpoint、代替保持、矛盾・解消、反復 retraction） | 既存 `Ev` ログを `event_id` そのまま根拠 ID として読む。別イベントストア・別 WorldModel は作らない。`WorldModelSession` の `addEvent` / `rebuild` から同一 `Ev` を渡す |
| `NarrativeUnderstanding` | 未解決の謎/伏線 (`foreshadow_hint`/`issue`)、人物目的 (`goal`/`goal_text`/`person`)、目的対立・明示 conflict、因果 tension proxy、回収 (`payoff`/`resolution`) | 既存 `StoryGraph`/`NarrativeMemory`/`WorldModel.foresight` は維持。共有 `Ev` の観測済みイベントのみ処理。未来 `availableMs > now` は prompt に出さない |
| `OccAppraisal` | OCC 17 感情（joy/distress/hope/fear/satisfaction/disappointment/relief/fear_confirmed/gratitude/anger/pride/shame/admiration/reproach/love/hate/surprise） | 期待差・関係評価・共有履歴・agency・規範・伏線回収・予測的中/失敗・訂正を入力に valence/arousal/dominance を計算。`Appraisal.Feeling` に変換し既存 `Mood.event`/`feel`/body 表現へ。事実・確信度は変更しない |
| `AdaptiveProfile` 拡張 | 既存 Phase 12 適応 JSON (`adaptation:v1`) を維持しつつ hash-chain 付き状態遷移 journal (`adaptation_journal:v1`) を追加 | 明示優先・未知 abstain・沈黙非学習・`AdaptiveProfile.Port` は不変。`rollbackTo(seq, now)` / `journalEvents()` / `journalHealthy()` を追加 |
| `KnowledgeCore` / `KnowledgeGateway` | 5 層 (general/domain/work/shared_experience/personal)、provenance (observed/external/inferred)、source、confidence、validity `[from,to)`、work/user scope、`reveal_from` の fail-closed 防火壁、on-demand retrieval、発言ガード | 既存 Store の SQLite DB 内に遅延 `knowledge_index` テーブル + `(layer, work_id, user_id)` / `(subject)` index を作成。新 DB/version bump なし。全量 KB 非同梱、無関係 query は空、prompt は最大 2 行 |
| `WorldModelSession` 変更 | 共有ログから companion を rebuild/ingest、retraction イベント `retractEvidence`、highlight に `Appraisal.Feeling` を decorate、`promptContext` に物語理解を最大 1600 字で付加、`statsJson` に cognitive 診断 | companion OFF では既存と同一。既存 `Highlight` コンストラクタは互換維持 |
| `MuseOverlay` 変更 | `cognitiveCompanion` 時のみ companion 接続、知識コンテキスト (許可済み frame 内のみ) をローカル DB から付加、highlight に feeling があれば既存 `feel()` で気分・身体表現へ接続 | キャラクター・アニメーション素材・新規設定画面なし。`PersonalityLayer`/`ReflectionTiming`/抑制ゲートは未変更（過剰抑制なし） |
| `Store` 変更 | `knowledge()` 遅延ゲートウェイ、作品削除・単一記憶削除・全削除で知識行も同期削除 | 既存 narrative/entries/api_usage スキーマ不変 |

## 3. データフロー（共通イベント・根拠 ID）

```
screen/dialogue/audio/game/user observation
        │  (MuseOverlay → WorldModelSession.observeScreen / record* / retractEvidence)
        ▼
WorldModelSession (既存 Phase 11/12: Ev log, WorldModel, BeliefEngine, Foresight, PredictionEngine)
        │ same Ev object / same event_id
        ▼
CognitiveCompanion (opt-in)
 ├─ TruthMaintenanceLayer:
 │    observed evidence node = event_id (retraction may exclude it without deleting log)
 │    derived claim node = justification(antecedent event_id(s))
 │    retraction → fixpoint re-evaluation → alternative reactivation / contradiction resolution
 │    Event Calculus holdsAt(variable, eventTime, asKnownAt) via event media/available times
 │    prediction ledger immutable; reconcile outcome; Brier; outcome retraction → open again
 ├─ NarrativeUnderstanding:
 │    foreshadow/issue -> open mystery; payoff/resolution -> resolved; goal/conflict; tension
 │    payload: only currently available events; future events hidden (fail closed)
 ├─ OccAppraisal:
 │    expectation contrast / relationship / shared history / foreshadow payoff / prediction hit/miss / correction
 │    → Reading + Appraisal.Feeling (existing Mood/BodyMotion event names only)
 └─ knowledge (separate SQLite store, only in permitted frames):
      scoped query + progress firewall + validity + provenance → at most 2 prompt lines
```

### 3.1 誤認識の訂正

`WorldModelSession.retractEvidence(targetEventId, reason, nowMs)` は既存ログへ `retract` `Ev` を追記し、元イベントを書き換えない。`TruthMaintenanceLayer` は対象 event_id を根拠とする派生クレームを再評価し、代替値が残っていれば復活、対立が解消すれば `contradiction_resolved`、以前の勝者から値が変われば `belief_revised` を生成する。`CognitiveCompanion` は同じ event_id を根拠に OCC 訂正感情（安堵/驚き/失望）を計算し、`WorldModelSession.drainHighlights` が既存アニメーション + `Appraisal.Feeling` を返す。再起動時は `world:v1` のログから companion を `rebuild` するため、訂正済み状態が復元される（テストで確認）。

### 3.2 長編作品の伏線・目的・対立

- `recordForeshadow` / `recordIssue` → `NarrativeUnderstanding` の未解決スレッド。`resolveForeshadow` / `resolveIssue` で一致する hint/issue を回収。
- `recordState("goal", {person, goal})` 等で人物目的を登録。同一標的を狙う別人物の active goal から対立を推論、`recordState("conflict", ...)` で明示対立も登録可能。
- `tension` は未解決 mystery、active conflict、active/blocked goal の有界な線形合成（0..1）。回収で減少。
- 予測は新規 ledger を二重に持たず、`TruthMaintenanceLayer` の既存 `prediction`/`payoff` `Ev` を共有。`resolvePrediction` の結果が narrative/appraisal に流れる。
- `availableMs > now` の未来イベントは `promptContext`・`openMysteries(now)` から除外（fail-closed）。作品知識も `reveal_from <= progress` のみ。

### 3.3 感情と既存身体表現・Android 接続

- OCC は `Appraisal.Feeling(event,label,intensity,target,targetName,reason)` に変換。イベント名は既存 `Mood.event` / `BodyMotion` / 既存 animation ID の範囲のみ（win/relief/surprise/disappointed/sad/worry/angry）。
- `MuseOverlay` の世界モデル highlight ループで、feeling が present なら新規 `feel()` 経路（既存 `Mood.event` + `playAnimation` + `gesture`）、なければ従来 `express()`。highlight は最大 12 件、companion の追加反応は事象駆動（goal conflict / evidence retraction / correction 等）に限定。
- 既存の抑制ゲート (`PersonalityLayer`, `ReflectionTiming`, `allowSpontaneous`, `allowDuringFocus`) は変更していない。companion は反応を追加/装飾するだけで、発話・身体反応の抑制を増やさない。
- キャラクターのデザイン・アニメーション素材 (`assets/`) は変更なし。Astra 研究・Stage 9 研究成果物は存在しないため待機・不採用のまま。

### 3.4 可逆的個人適応（互換性と rollback）

- Phase 12 の `AdaptiveProfile` 保存形式 `adaptation:v1`（version/settings/observations、JSON）を維持し、`paused` を追加保存（旧 JSON は欠落時 false として読込）。
- `adaptation_journal:v1` に `{seq, action, at, state, prev, hash}` を SHA-256 チェーンで保存（最大 128 イベント、古いものから切り詰め）。復元は最古の有効イベントからチェーンの prev/hash を検証し、最新の状態から再構築（イベントソース風の状態遷移ログ）。壊れた journal は fail-closed で `adaptation:v1` root にフォールバックし、`journalHealthy=false` を公開。
- `rollbackTo(seq, now)`: 保持中の指定 seq の状態を復元し、`rollback:<seq>` イベントを追記して `adaptation:v1` と journal を更新。作品/テキスト/全削除フックは従来通り `Store` から呼ばれる。`eraseAll`/`onStoreCleared` は journal も消去。
- 既存 Phase 12 テスト（設定明示優先、未知 abstain、非response/silence 非学習、delete/hidden、再起動）は全通過。既存 UI 設定・`PersonalityLayer`/`ChatPanel`/`AutonomyHost` のインターフェースは不変。

### 3.5 既存知識の軽量 SQLite 索引とネタバレ防止

- `KnowledgeCore.Entry` は `layer, provenance, source, license, evidence_id, confidence, utility, valid_from, valid_to, work_id, user_id, reveal_from, spoiler_work, spoiler_from` を保持。
- `KnowledgeGateway` は既存 Store DB に `knowledge_index` テーブルを遅延作成（`CREATE TABLE IF NOT EXISTS` + `idx_knowledge_scope(layer, work_id, user_id)` + `idx_knowledge_subject(subject)`）。DB バージョンは上げない。
- SQL 段階で layer/work_id/user_id/reveal_from/validity/spoiler_from を絞り、`LIMIT 64` のみ読み込み、Java 側で query token 一致と confidence/utility を scoring。`promptContext` は query 無し/不一致なら空、最大 2–4 行。全量参照・無差別 dump はしない。
- WORK 層は `work_id` 一致 + `reveal_from` 非 NULL + `reveal_from <= progress` のみ。未設定は fail-closed。個人層は user 一致、共有層は user 空または一致、他作品は混入しない。`spoilerFor` 付き一般知識も進捗で遮断。
- `guardSpeech` は現在の進捗で隠れている作品知識の語（2 文字以上）を検出して伏字化・`leaked` を返す。`MuseOverlay` は許可済み frame の時だけ `promptContext` を呼び、未来知識は prompt に混ぜない。`Store.delete`/`deleteWorkEntries`/`clearAll` は知識行も同期削除する。

## 4. 既定検索・Graph Memory 不採用の明示

研究ラボの Graph Memory は公開 LongMemEval で session@10 .936 まで改善したが、100k 件で DB 150MB・p95 146ms と端末目標を満たさないため、**本 Phase の既定検索には採用しない**。既定検索は Phase 12 通り既存 `CompanionMemory`/`NarrativeMemory` 経路。Phase 13 の SQLite 知識索引は「少量の明示的既存知識を scoped query でオンデマンド参照する試作」であり、グラフ検索や大規模ベクトル検索の代替ではない。

## 5. 既知の制約

- 新規層はすべてオプトインで、有効化 UI は追加していない（`CognitiveCompanionFlags.setEnabled(store, true)` または prefs）。既定 OFF のため一般ユーザーの既定挙動は Phase 12 のまま。
- 研究評価は合成・制御シナリオが中心であり、実ユーザー・実作品での有効性は未検証。OCC の支配感情・閾値は設計式に基づく。
- TMS は完全な ATMS（環境ラベル・最小矛盾集合）や完全 Event Calculus ではなく、共有クレーム・単純 fluent・fixpoint の軽量版。矛盾は明示された topic/事実の対立と goal 対立に限定。
- 適応 journal は操作列の再生ではなく状態遷移スナップショットのハッシュチェーン（最大 128 件）。rollback は保持期間内の seq のみ可能。成長上限・古い seq の rollback 不可は制約。
- SQLite 知識索引の実機テストはエミュレーターのみ。実機 (Motorola edge 40) の電力・発熱・実 DB 長期性能は未検証。
- `knowledge_index` の `LIKE`/token scoring は軽量プロトタイプで FTS5/embedding 検索ではない。大量知識では別途索引設計が必要。
- 既存の研究評価データ・API は有料呼び出しなし。DeepSeek 実 API は引き続き承認前 0 回。
