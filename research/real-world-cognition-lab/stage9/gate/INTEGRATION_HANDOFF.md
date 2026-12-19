# 自発発話ゲート 統合担当者向け引き継ぎ書（Phase 13 / Stage 8 / EmbodiedBody）

- 対象ブランチ: `feature/spontaneous-speech-policy-distillation`（基点 `b7cb0f6` Phase 12、`d7722e3` / `38d4ad5` + 本評価コミット）
- 統合先候補: Phase 13 `feature/phase13-cognitive-companion` (`7058105`)、Stage 8 `research/active-perception-stage8` (`20198ca`)、Phase 12 `feature/phase12-personal-companion` (`b7cb0f6`)
- 本書は **インターフェース契約・状態/スレッド・欠損時・停止時・競合ファイル** を定める。Android 本体（`engawa/`）は本ブランチで変更していない。統合担当者が統合ブランチで配線する。
- **既定は `LEGACY`（従来完全維持）**。実機・人手評価前の `SHADOW` は開発者設定のみ、`DISTILLED` は標準有効化しない。オプトイン・フラグは既存の開発者設定/SharedPreferences に追加し、通常設定 UI は増やさない。
- 関連: `ADOPTION_EVALUATION_REPORT.md`（数値・残存不具合）、`SHADOW_EVALUATION_SPEC.md`（実機収集仕様）、`README.md`。

---

## 1. 配置場所と既存 API（このブランチの提供物）

パッケージ `dev.engawa.policy`（スタンドアロン Java 17、外部依存なし）:

| クラス | 役割 | 変更禁止の公開契約 |
|---|---|---|
| `SpontaneousSpeechGate` | 22 特徴 → 3 値判定 + 安全ガード + SHADOW カウンタ | `Mode {LEGACY, SHADOW, DISTILLED}`, `Decision {IGNORE, SILENT_EMBODIED, SPEAK}`, `EmbodiedHint {NONE, ATTENTIVE_TENSE, NOD_LISTENING, QUIET_EMPATHY, SURPRISE_GLANCE, COOLDOWN_PRESENCE}`, `Features` record（22 float）、`Outcome(decision, probs, reasonCode, embodiedHint, mode, guardTriggered)`, `evaluate(Features, Mode, Decision legacyDecision)`, `inferDistilled(Features)`, `legacyHeuristic(Features)`, `resetShadowCounters()`, `shadowCalls()/shadowAgree()/shadowAvoidedApi()` |
| `SpontaneousSpeechGateWeights` | 学習済み重み（生成物） | `IN_DIM=22, HIDDEN_DIM=24, OUT_DIM=3, TEMPERATURE=0.5`, `W1/B1/W2/B2`（変更しない） |
| `DeepSeekContextBridge` | SPEAK 時の API 計画・prefix 固定・PII 除去 | `buildPlan(Outcome, SceneContext) -> RequestPlan`, `SceneContext(activity, eventSummary, dominantEmotion, emotionIntensity, narrativeNote, recalledMemories)`, `RequestPlan(shouldCallDeepSeek, route, readTimeoutMs, maxOutputTokens, systemPrompt, canonicalUserJson, fallbackEmbodiedHint, reasonCode)` |

**重要契約:** `evaluate(f, SHADOW, legacyDecision)` は `Outcome.decision() == legacyDecision` を返すが、`Outcome.embodiedHint()` と `probs` は蒸留側の比較情報を保持する。**SHADOW ではこのヒント・確率・理由を絶対に身体表現/API/UI に反映してはならない**（カウンタと数値ログのみ）。

---

## 2. 接続位置とモード別動作

### 2.1 接続位置

- Phase 13 統合ブランチでは **`CompanionPolicy.gate` の直前**（既存の salience/閾値判定の後、DeepSeek 呼び出しまたはローカル発話決定の前）に置く。
- ゲートは既存 `CompanionPolicy.Gate(consult, local, salience, threshold, reasons)` を置き換えず、**追加の事前判定**として扱う。既存機能を削除してテストを通すことは禁止。
- 既存の `CloudConsent` / `UsageBudget` / `CallBudget` / `ApiCostGate` は維持し、ゲート通過後も必ず既存の同意・予算チェックを通す（多層防御）。ユーザーターン（会話パネル）は既存どおりゲート対象外（`API_COST_REPORT.md` の分離に従う）。

### 2.2 モード別の契約

| モード | 既定 | `evaluate` の戻り値 | 統合側が行うこと | 禁止 |
|---|---|---|---|---|
| `LEGACY` | **既定** | `decision=legacyDecision`, `probs={0,0,0}`, `reasonCode="legacy_mode"` | 従来と完全同一の経路。ゲート未接続時と差分ゼロ | 追加の API/身体/UI 変更 |
| `SHADOW` | 開発者設定のみ（既定 OFF） | `decision=legacyDecision` を維持。比較用に蒸留 `probs`・`reasonCode="shadow:..."`・`embodiedHint`・`guardTriggered` を返す | **従来の decision だけで動作**。`shadowCalls`/`shadowAgree`/`shadowAvoidedApi` と（仕様に従うなら）数値の SHADOW ログだけを記録 | 蒸留ヒント/確率で身体・API・ローカル発話を変えること。SHADOW ログへの raw 画面・音声・テキスト保存 |
| `DISTILLED` | 既定 OFF（実機/人手評価後のみオプトイン） | 蒸留 `decision`・`probs`・`reasonCode`・`embodiedHint` | `SPEAK` のみ `DeepSeekContextBridge.buildPlan` へ。`SILENT_EMBODIED` は身体へ（下記 §4）。`IGNORE` は何もしない | 実機検証前の標準有効化、ガード/同意/予算の迂回 |

- `LEGACY` / `SHADOW` で `evaluate(..., null, ...)` を呼ばないこと（`mode == null` は `LEGACY` 扱い）。`Features` は null 不可。
- `deepseek-gate` の既存 `CompanionPolicy.Gate.consult` が `true` の場合のみゲートを評価する運用を推奨（ユーザー発話・低 salience で不要に評価しない）。ただし `SHADOW` の一致率計測のため、評価対象を既存 `consult` 候補に限定するか全候補にするかは統合側で固定し、ログに定義を残す。
- `DISTILLED` で `Outcome.shouldCallApi()` が `true` のときのみ `buildPlan` を呼ぶ。`plan.shouldCallDeepSeek()` が `false` なら API を呼ばず、`plan.fallbackEmbodiedHint()` または既存ローカル反応へフォールバックする。API 失敗・タイムアウト・同意なしも既存フォールバックへ（無言クラッシュ・無制限リトライ禁止）。

---

## 3. 入力仕様（22 特徴）と欠損時挙動

### 3.1 特徴マッピング（確定）

| # | フィールド | 由来（ブランチ/クラス） | 範囲 | 欠損・未取得時 |
|---:|---|---|---|---|
| 0 | `visual_event_score` | Stage 8 `S8-CNN` importance_event 確信度（`visual_results.json` / 統合では ONNX/TFLite 最新出力） | 0..1 | 0.0（未観測を推測しない） |
| 1 | `scene_transition` | Stage 8 `HGB8` scene change スコア（映画/シーン遷移） | 0..1 | 0.0 |
| 2 | `audio_cue_conf` | Stage 8 音響生徒（Conformer-lite 等）の該当イベント確信度、または Gated Fusion 後の音響寄与 | 0..1 | 0.0（`audio_available=0` なら必ず 0） |
| 3 | `audio_available` | 音響経路が有効かつ今回ウィンドウで処理されたか（無音を音響欠落と混同しない） | 0/1 | 0.0 |
| 4 | `media_dialogue` | 観測された再生会話/字幕/ASR の会話中指標（確証がある場合のみ）。未接続・不明は 0 | 0..1 | 0.0（捏造禁止） |
| 5 | `occ_intensity` | Phase 13 `OccAppraisal.Reading.intensity`（0..1 に正規化、最大感情強度） | 0..1 | 0.0 |
| 6 | `occ_arousal` | Phase 13 `OccAppraisal.Reading.arousal`（0..1 に正規化） | 0..1 | 0.0 |
| 7 | `occ_valence_abs` | Phase 13 `OccAppraisal.Reading.valence` の絶対値 | 0..1 | 0.0 |
| 8 | `expectation_gap` | Phase 13 `OccAppraisal.Reading.expectationGap`（0..1） | 0..1 | 0.0 |
| 9 | `foreshadow_payoff` | Phase 13 `NarrativeUnderstanding` の payoff/resolution、`WorldModelSession.Highlight` の `foreshadow_payoff` 観測時 1 | 0/1 | 0.0 |
| 10 | `prediction_event` | 予測結果の確定イベント（hit/miss のいずれかが確定した瞬間）1 | 0/1 | 0.0（未確定の推測は 0） |
| 11 | `truth_correction` | `TruthMaintenanceLayer` の retraction / `belief_revised` / 訂正 highlight 発生時 1 | 0/1 | 0.0 |
| 12 | `user_speaking` | 既存 VAD/ユーザー発話状態（アシスタント発話ではない） | 0/1 | 不明なら安全側 1 ではなく「音声観測なし」を 0 とし、発話リスクは別途 `speaking` で EmbodiedBody が守る |
| 13 | `tense_scene` | Phase 13 `NarrativeUnderstanding` tension / 既存緊迫 proxy（0..1） | 0..1 | 0.0 |
| 14 | `activity_video` | 現在の共同鑑賞活動が動画/アニメ/映画 | 0/1 | 0.0（activity_unknown 扱い） |
| 15 | `activity_game` | ゲーム | 0/1 | 0.0 |
| 16 | `activity_reading` | 読書/漫画 | 0/1 | 0.0 |
| 17 | `recency_norm` | `min(1, max(0, seconds_since_last_utterance) / 90)` | 0..1 | 十分経過していれば 1.0、不明は 0.0（早期発話を防ぐ） |
| 18 | `utterance_load_10m` | `min(1, recent_utterances_10m / 8)`（直近 10 分の自発発話数） | 0..1 | 0.0 |
| 19 | `embodied_ready` | `EmbodiedBody` がクールダウン中でなく提示可能、かつ既存 `BodyEvidenceGate` 非重複（または engine の受理見込み） | 0/1 | 0.0（準備不明なら抑制） |
| 20 | `evidence_duplicate` | `BodyEvidenceGate.contains(evidenceId)`（30 秒窓の試行/受理済み重複） | 0/1 | 0.0（ID 無しなら重複扱いしない） |
| 21 | `budget_ok` | 既存予算・同意・`preferSilent` から算出。具体的には、CloudConsent なし/予算上限到達/`ApiCostGate` 拒否なら 0.0、残予算比率または `1 - preferSilent` を 0..1 にクランプ（契約上は **0.15 未満で SPEAK 禁止**） | 0..1 | **0.0（fail-closed。予算不明のまま有料 API を呼ばない）** |

### 3.2 入力サニタイズ（必須）

- 統合アダプタで全 22 特徴を `float` に変換し、**有限値チェック**（NaN/±Inf → 0.0）と **`[0,1]` クランプ**を行う。Boolean は 0.0/1.0。
- `SpontaneousSpeechGate.Features.fromVector(float[])` は長さ 22 のみ検証し、値域・非有限は検証しない（既存挙動）。**必ずアダプタ側でサニタイズしてから `Features` を構築する**。
- 同一イベント内で特徴を 1 回だけスナップショットし、途中で再計算しない（判定の一貫性）。
- `evidenceId` は既存 `BodyEvidenceGate`/`EmbodiedBody` と共通の不透明 ID（ハッシュ/イベント ID）。生テキスト・画面内容・音声を含めない。空 ID は重複ゲート対象外。

---

## 4. 出力と EmbodiedBody への接続

### 4.1 `Outcome` の扱い

| `decision` | API | 身体 | 備考 |
|---|---|---|---|
| `IGNORE` | 呼ばない | 何もしない | |
| `SILENT_EMBODIED` | **呼ばない**（`DeepSeekContextBridge.buildPlan` は `Route.NONE` を返す） | 下記 §4.2 のヒント→既存 ID を **提示前フィルタ** 経由で `EmbodiedBody.event()` に投入 | 発話中・ユーザー発話中は `EmbodiedBody` が口形保護/ブロックする。統合側でも `speaking`/`user_speaking` を Event に正しく渡す |
| `SPEAK` | `buildPlan` → `shouldCallDeepSeek` のときのみ既存 API 呼び出し経路 | なし（通常の音声/吹き出し経路） | `DELIBERATE`/`FAST` は `buildPlan` が自動選択。prefix 固定。PII は `DeepSeekContextBridge` が除去 |

### 4.2 ヒント→既存 EmbodiedBody アニメーション ID（提案・確定候補）

すべて Phase 12 で出荷済みの 53 ID 内。**新規アート・新規 ID は追加しない。**

| `EmbodiedHint` | 互換クリップ ID | 既存 duration / cooldown | 備考 |
|---|---|---|---|
| `ATTENTIVE_TENSE` | `tense` | 750ms / 4200ms | 緊張場面の静かな注視 |
| `NOD_LISTENING` | `nod` | 1100ms / 4200ms | 会話・傾聴 |
| `QUIET_EMPATHY` | `emotional_silence` | 3800ms / 4200ms | 読書・感情共感（`book_sad` 代替可） |
| `SURPRISE_GLANCE` | `curious_lean` | 3050ms / 4200ms | 驚きの覗き込み（強い驚愕は既存 `startled` に別途） |
| `COOLDOWN_PRESENCE` | `idle_alive` | 3130ms / 4200ms | 気配のみ |

- **提示前フィルタ（必須推奨）:** 生のヒントは独立評価で 40% のイベントに付き、同一ヒント 30 秒以内 94.5% と過剰。統合側（または EmbodiedBody 前段）で最低限 `min_interval >= 20秒` かつ `同一ヒント 60秒ロック` を置く（独立評価シミュレーションで 6.82 回/10 分、生比 −85.8%）。実際の値は実機 SHADOW 後に調整。`EmbodiedBody` の `MAX_QUEUE=4`, `BodyEvidenceGate` 30 秒重複, `RuntimeBudget`, `lipProtected` は維持する。
- `EmbodiedBody` へは直接 `MascotTrack.perform` せず、必ず `engine.event(new EmbodiedBody.Event(atMs, evidenceId, kind, activity, semantic, emotion, ... , userSpeaking, speaking, powerSave, observed=true))` 経由（既存 Phase 12 の `MuseOverlay.embodiedEvent` と整合）。`observed=false` にしない（ゲート判定は観測特徴に基づくが、認知推論そのものを確定事実として扱わない。`MuseOverlay` の推論専用経路は従来どおり `embodiedInferredSemantic` を使う）。
- **SHADOW では絶対に `engine.event` を追加発火しない。** `DISTILLED` の `SILENT_EMBODIED` 時のみ。既存機能フラグ `bodyLegacyExpression` 等を破壊しない。
- 発話（アシスタント `speaking`）・ユーザー発話中の口形優先は既存 `EmbodiedBody` と `MuseOverlay.syncEmbodied()` が保証する。統合テストで「発話中の `SILENT_EMBODIED` 入力が口形を消さず、全身クリップが 0 件」を確認する。

---

## 5. 状態管理・スレッド安全性・ライフサイクル

### 5.1 ゲートエンジン

- `SpontaneousSpeechGate` は不変重み配列（`static final`）を読むだけで、`inferDistilled` はローカル配列のみ使用 → **ステートレス・任意スレッドから呼び出し可能**（ただし重み配列は公開されているため変更禁止）。
- SHADOW カウンタは `static final AtomicLong`（`shadowCalls`, `shadowAgree`, `shadowAvoidedApi`）。スレッド安全だが **JVM プロセス全体で共有**。複数 `MuseOverlay`/セッションが並行する場合、カウンタは合算される。セッション開始時・停止時・破棄時に `resetShadowCounters()` を呼ぶ責務を統合側に置く（マルチセッションで個別集計が必要なら、ログに差分を記録する）。
- `DeepSeekContextBridge` は不変 `Pattern` と静的メソッドのみ・状態なし（スレッド安全）。`buildPlan` は `gateOutcome.shouldCallApi()` が false なら payload を作らず即 `RequestPlan` を返す。

### 5.2 統合側の状態

- 特徴スナップショット・判定・身体/API 発火・SHADOW 記録は **単一オーナースレッド（既存 `MuseOverlay` のメインスレッド/既存決定ループ）で直列化** する。`evaluate` 自体は純粋だが、`BodyEvidenceGate`・`EmbodiedBody`・`Store` は既存スレッド前提を守る。
- モードは既存の `SharedPreferences` 開発者設定（例 `spontaneousSpeechGateMode`: `"legacy" | "shadow" | "distilled"`、既定 `legacy`）で管理。設定変更は既存 `refreshObservation()` 等で即時再読込。`DISTILLED` はさらに明示的な検証済みビルド/フラグがない限り設定 UI に出さない。
- `DISTILLED` へ切り替えても既存 `CompanionPolicy.gate`/`PersonalityLayer`/`ReflectionTiming`/`allowSpontaneous` を削除・バイパスしない。ゲートは追加の事前条件として機能する。

### 5.3 停止・同意撤回・削除・プライバシー

- **停止 / 画面終了 / observe OFF / 観察同意撤回 / `clearAll` / `memoryDeleted` / Epoch 変更:** 
  1. モードを即 `LEGACY` に戻す（または `enabled=false`）。
  2. 保留中の API 呼び出し予約・身体イベントキューを破棄（`EmbodiedBody.clearPending()/resetAll()` は既存フック済み）。
  3. `SpontaneousSpeechGate.resetShadowCounters()` を呼ぶ。
  4. SHADOW ログを保存している場合は同一セッションのログを削除（仕様は `SHADOW_EVALUATION_SPEC.md`）。
- 停止後は `evaluate` を呼ばず、SHADOW 記録も再開しない。再開（resume/再同意）は新しいランダムセッション ID で開始。
- ゲートは 22 数値特徴と opaque ID 以外を保持しない。`reasonCode`/`Outcome` を永続化しない（SHADOW 仕様に従う数値ログのみ例外）。

---

## 6. 他ブランチとの競合予想ファイルと統合手順

### 6.1 競合が予想されるファイル（統合時は必ず最新の統合先を確認）

| ファイル | 理由 | 対応方針 |
|---|---|---|
| `engawa/app/src/main/java/dev/muse/plus/CompanionPolicy.java` | `gate` 直前への接続、Gate 構造 | 既存シグネチャ・挙動を維持し、追加の事前判定を挿入 |
| `engawa/app/src/main/java/dev/muse/plus/MuseOverlay.java` | 特徴収集、SHADOW 記録、EmbodiedBody 連携、停止フック | Phase 12 の `embodied`/`syncEmbodied`、Phase 13 の `feel`/highlight と競合しやすい。既存フックを壊さない |
| `engawa/app/src/main/java/dev/muse/plus/MainActivity.java` | 開発者設定トグル追加時 | 既存 Phase 12 の開発者設定 UI と同じ方式。通常設定には出さない |
| `engawa/app/src/main/java/dev/muse/plus/WorldModelSession.java` | Phase 13 の `OccAppraisal` / highlight / `TruthMaintenanceLayer` から特徴取得 | 既存変更を保持し、読み取り専用アクセサ追加のみ |
| `engawa/app/src/main/java/dev/muse/plus/CognitiveCompanion*.java` / `NarrativeUnderstanding.java` / `OccAppraisal.java` / `TruthMaintenanceLayer.java` | Phase 13 側の出力取得 | 内部式を変更しない。読み取りのみ |
| `engawa/app/src/main/java/dev/muse/plus/ApiCostGate.java` / `RuntimeFlags.java` / `CloudConsent.java` | ゲート対象/予算/同意分離 | 既存予算・同意を維持。費用推定の分離定義と整合 |
| `engawa/app/src/main/java/dev/muse/plus/BodyEvidenceGate.java` / `EmbodiedBody.java` / `BodyReflex.java` / `BodyPresence.java` | 重複 ID・身体投入・口形保護 | Phase 12 の変更をそのまま利用。提示前フィルタは上位で |
| `engawa/app/src/test/**`, `androidTest/**` | 回帰テスト追加 | 既存テスト削除・基準緩和は禁止。統合ブランチで全 JVM/端末回帰を実行 |
| `gradle` / `AndroidManifest` | 追加権限・依存は不要 | 新規権限/ネットワーク/依存を追加しない（Java 標準ライブラリのみ） |

### 6.2 統合手順（推奨順）

1. 本ブランチの `spontaneous-speech-gate/android/*.java` を統合ブランチの適切なソースセット（`app/src/main/java/dev/engawa/policy/` など）へ追加し、パッケージ/ビルド設定を確認。新規アセット・権限・外部依存は追加しない。
2. 統合フラグ（既定 `legacy`）と開発者設定（`shadow` のみ公開）を接続。`legacy` では同一動作をテストで固定。
3. 特徴アダプタ `FeatureSnapshot`（新設可）で §3 のマッピング・サニタイズ・欠損値 0 埋めを実装。Stage 8 / Phase 13 の未接続フィールドは 0 のままでも落ちないことをテスト（`audio_available=0` で `audio_cue_conf=0` 等）。
4. `SHADOW` で既存 decision 完全不変、カウンタと数値ログのみ記録することをテスト。**ヒント未被投入**を明示的に検証。
5. `DISTILLED` はテスト用フラグでのみ有効化し、`SPEAK`→`buildPlan`→モック API、`SILENT_EMBODIED`→提示前フィルタ→`EmbodiedBody.event`、`IGNORE`→無処理をテスト。既存の同意・予算・停止・削除・口形保護テストを再実行。
6. 実機 Motorola edge 40 で `SHADOW` データを仕様通り収集し、`ADOPTION_EVALUATION_REPORT.md` の残存不具合（静穏時誤発話、重要機会見逃し、身体反応反復）を確認してから `DISTILLED` の段階導入可否を判断。

### 6.3 統合テスト観点（最低限）

- `Mode.LEGACY` で既存 Phase 12/13 の全 JVM・端末回帰が不変（差分ゼロ）。
- `Mode.SHADOW`: `Outcome.decision == legacy`、既存 API 呼び出し回数/身体イベント数/UI が完全不変、`shadowCalls/Agree/AvoidedApi` のみ増加、ヒント未被投入。
- 安全ガード: `user_speaking=1` / `evidence_duplicate=1` / `budget_ok<0.15` で `SPEAK` にならない。NaN/範囲外/欠損入力で例外・誤発話なし。
- 口形保護: アシスタント発話中に `SILENT_EMBODIED` が来ても `lipProtected` が働き、`talk_small/talk_large` が消えない。発話中全身クリップ 0。
- 停止/同意撤回/削除/全消去後に遅延 API・遅延身体発火 0、SHADOW ログ消去。
- `DeepSeekContextBridge`: IGNORE/SILENT で `shouldCallDeepSeek=false`・payload 空、SPEAK で prefix 同一・PII 除去・`canonicalUserJson` 長上限。
- 実機 SHADOW データが `shadow_spec_validate.py` を通り、許可リスト外キー・自由文字列が 0。

---

## 7. OSS・ライセンス・依存の注意

- 本モジュール本体（`spontaneous-speech-gate/android`）は **Java 標準ライブラリのみ**。外部ライブラリ・新規 GPU 推論・ONNX/TFLite 依存を追加しない。
- 評価ディレクトリは **Python 標準ライブラリ + NumPy（BSD-3-Clause）** のみを開発環境で使用。NumPy は APK に含まれない。評価用の CART/ルールリストは自作実装であり、scikit-learn 等のコードを持ち込んでいない。新規 OSS 採用時はリポジトリの `THIRD_PARTY_NOTICES.md` / `ASSET_LICENSE.md` に追記し、ライセンス・APK 容量・メモリを比較すること。
- 既存の WebP キャラクター素材・アニメーション ID（Phase 12 の 53 ID）を参照するのみで、新規素材・外部モデル重みは追加していない。
- DeepSeek 価格表は Phase 13 の既存 `ApiUsage.java` の記録（2026-12-16 確認）を参照。実請求・実キャッシュ率は未検証。

---

## 8. 未解決事項（統合担当者への申し送り）

1. **OOD 静穏時の誤発話:** MLP は独立評価の純静穏 720 件で 25 件 SPEAK（`long_quiet` 全体で 34 件）。SHADOW 実データで再確認し、必要なら教師データ追加（実フィードバック）で再蒸留する。モデル再学習は CPU 数秒の既存手順で可能（`distill.py`）。ただし実データのラベルは人手確認とプライバシー同意が前提。
2. **身体ヒントの優先順位:** `pickEmbodiedHint` は `expectation_gap`/`arousal` を `media_dialogue`/`activity_reading` より優先するため、会話・読書で `SURPRISE_GLANCE` に偏る。実機で違和感があれば優先順位改訂（要再テスト・Parity 再生成不要なロジック変更）を検討。
3. **提示前フィルタ:** 本ブランチはフィルタを実装していない。統合側で `min_interval 20s / same_hint_lockout 60s` を初期値とし、実機で調整する。
4. **重要機会の見逃し:** 同一生成分布で Legacy 比 +1.54pt の悪化。`DISTILLED` 前に SHADOW で「LEGACY が話したが蒸留が黙った」候補を重点監査（`shadowAvoidedApi` は API 節約数だが、同時に見逃し候補としてサンプリング）。
5. **素の入力の安全性:** `Features` に入る前に §3.2 のサニタイズ必須。`Features.fromVector` は NaN を拒否しない。
6. **実機未検証:** 電力・発熱・レイテンシ・APK 容量増・実 Stage8/Phase13 特徴量・実マイク/AEC・実 SHADOW の分布はすべて未検証。

---

## 9. 参照

- 評価結果詳細: `ADOPTION_EVALUATION_REPORT.md`
- 実機 SHADOW 仕様: `SHADOW_EVALUATION_SPEC.md` / `evaluation/shadow_event_schema.json` / `evaluation/shadow_spec_validate.py`
- 再現: `REPRODUCE.md`
- 元成果: `README.md`、`distill.py`、`teacher_dataset.py`、`features.py`、`android/*.java`、`weights.json`、`eval_report.json`、`noise_stress_report.json`、`java_parity_vectors.json`
- 統合先参照: Phase 12 `EMBODIED_INTELLIGENCE_INTEGRATION.md`（`phase12-embodied-eval-20261219`）、Phase 13 `PHASE13_ANDROID_REPORT.md` / `COGNITIVE_COMPANION_INTEGRATION.md`、Stage 8 `FINAL_REPORT.md` / `ANDROID_MODEL_HANDOFF.md`
