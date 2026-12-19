# BRANCH_RECONCILIATION — Phase 13 統合ブランチ比較と Phase 14 統合方針

- **基準コミット:** `63a01f9`（Phase 12 embodied `b7cb0f6` × Phase 13 cognitive `7058105` の統合）
- **比較対象:** `integration/phase13-embodied-speech-gate` = `4e84057`、`integration/phase13-embodied-speech-gate-2` = `eb378c5`（どちらも `63a01f9` からの単一コミット）
- **参照（読取のみ）:** `feature/spontaneous-speech-policy-distillation` `5f7cd87`（評価・SHADOW 仕様）、`feature/stage8-android-integration-spec` `71f58df`、`research/active-perception-stage8` `7b54684`、`research/continuous-independent-audit` `505e3eb`
- **Phase 14 作業ブランチ:** `integration/phase14-unified-companion`（`eb378c5` から分岐 → `d8bdc20` で Stage 8 仕様取込 → `cfbde7e` で `5f7cd87` をマージ）。`main`・既存タグ・研究ブランチは未変更。
- **`fix/privacy-audit-high3`:** remote（84 ブランチ）・local worktree のいずれにも存在しないことを確認。Phase 7 は現行コードの再監査と残存リスク明記で代替（`SHADOW_PRIVACY_REPORT.md` §5）。

## 1. 差分サマリ（`63a01f9` 起点）

| 項目 | `4e84057` | `eb378c5` |
|---|---|---|
| コミット数 | 1 | 1 |
| 追加ファイル数 / 行数 | 9 ファイル / +2,209（テスト 1 本を含む） | 13 ファイル / +2,838（テスト 3 本を含む） |
| 共通（内容一致） | `dev/engawa/policy/{SpontaneousSpeechGate,SpontaneousSpeechGateWeights,DeepSeekContextBridge}.java`、parity ベクタ 32 件 | 同上（ベクタ置き場は `src/test/resources/java_parity_vectors.json`） |
| 統合クラス | `SpontaneousSpeechGateBridge`（`Result(gate, outcome)`、`apply(mode, f, gate)`、`shouldUseEmbodied`、`embodiedMapping`、`features(...)`） | `SpontaneousSpeechIntegration`（`observe(...) -> Outcome` 診断のみ、`resolveMode`/`mode`/`features`）、`SpontaneousEmbodiedBridge`（DISTILLED 限定配信） |
| 身体反応 | bridge 内の `EmbodiedMapping`（QUIET_EMPATHY → `read`） | `SpontaneousEmbodiedBridge`（QUIET_EMPATHY → `emotional_silence`、既存 ID のみ、DISTILLED 限定） |
| `Gate` の扱い | DISTILLED 時に `CompanionPolicy.Gate` を投影して置き換える経路 | LEGACY/SHADOW は既存 `Gate` を一切置換・変更せず、`Outcome` は診断として捨てる |
| モード設定 | debug ビルド + boolean pref `spontaneousSpeechGateShadow` | debug ビルド + 文字列 pref `spontaneousSpeechGateMode`（`legacy`/`shadow`、未知値・`distilled` は LEGACY へ fail-closed） |
| 開発者設定 UI | `addToggleTo(..., "spontaneousSpeechGateShadow")` を 1 件追加 | 開発者設定に SHADOW 切替ボタン 1 件（`spontaneousSpeechGateMode`） |
| OCC 読み取り | 変更なし | `OccAppraisal.peek(long)` を追加（状態を進めない読み取り専用減衰ビュー） |
| 特徴量マッピング | 暫定近似（`visual=importance/100`、`scene=novelty/100`、`audioCue=max(event.confidence)/100`、`audioAvailable=s.audioVisual()||sensor`、`recency=1-sinceChange/600000` の逆方向）。`recency_norm` は正本 `features.py` と不一致 | `recency_norm = sinceUtterance/90000` の正本定義。Stage 8 5 特徴は未接続スタブ、残りは既存 Situation/OCC/予算から供給 |
| テスト | `SpontaneousSpeechGateIntegrationTest` 7 件 | `SpontaneousSpeechIntegrationTest` 11 件 + `SpontaneousSpeechGateContractTest` 5 件 + `DeepSeekContextBridgeContractTest` 4 件（計 20 件） |
| その他 | `MuseOverlay` に gate 投影を配線 | `MuseOverlay` に read-only SHADOW `observe` を配線、`MainActivity` に開発者ボタン、`OccAppraisal.peek` |

## 2. 機能別の採用判定

| 機能 | Phase 14 の採用 | 理由 |
|---|---|---|
| 構造的ベース | **`eb378c5` の `SpontaneousSpeechIntegration` / `SpontaneousEmbodiedBridge` / `OccAppraisal.peek` を採用** | SHADOW が既存 `CompanionPolicy.Gate` オブジェクトを置換しないこと、モード解決が文字列 pref + fail-closed で明確なこと、DISTILLED が設定から到達不能なこと、既存の契約テスト 20 件がそのまま資産になること。 |
| 4e の gate 投影 | `SpontaneousSpeechIntegration.projectForDistilled(legacy, outcome)` として **封印ヘルパのみ残置**（product 経路からは不呼び出し） | 4e の「DISTILLED 時に 3 値決定を Gate 語彙へ投影する」意図とテスト内容を保持しつつ、LEGACY/SHADOW の `Gate` 不変条件を破らないため。`SpontaneousSpeechGateBridge` は追加せず二重クラスを回避。 |
| モード解決 | `resolveMode(raw, debugBuild)` / `mode(Store)` / `setDeveloperMode` の 1 経路のみ | 4e の boolean pref と eb の string pref を両方持つと設定重複・不整合の原因になる。debug 限定・未知値 fail-closed・`distilled` 不可を 1 か所に集約。4e の「release では LEGACY」も `resolveMode(..., false)` テストで担保。 |
| 統合設定 UI | 開発者設定（`if (!BuildConfig.DEBUG) return;`）に **既存の SHADOW 切替ボタン 1 件** ＋ **SHADOW 数値ログ opt-in トグル 1 件**のみ。4e の `spontaneousSpeechGateShadow` トグルは追加しない | 開発者設定の重複禁止。通常ユーザー設定は増やさない。数値ログは既定 OFF・debug/SHADOW 限定のオプトイン（`SHADOW_EVALUATION_SPEC.md`）。 |
| 22 特徴量マッピング | Stage 8 仕様 `71f58df` §6 と Python `features.py` を正本に一本化（`SpontaneousSpeechIntegration.features`） | 4e の暫定近似（特に逆方向の `recency_norm`）を破棄。Stage 8 5 特徴は `Stage8GateSignals`、OCC は `peek`、`activity_reading` は読書＋勉強、`expectation_gap` は abs、`budget_ok` は残余分数＋preferSilent、`evidence_duplicate` は実重複のみ（未接続時 0）。 |
| Stage 8 接続 | `Stage8GateSignals` / `Stage8RuntimePolicy` / `Stage8GateSignalState` を新規追加し、`MuseOverlay` の `acoustic` / `words` / `vad` / screen change / `evaluate` に接続 | ScreenChangeAnalyzer・SenseVoiceSmall・YAMNet・RuntimeBudget・WorldModelSession/OccAppraisal・SpontaneousSpeechGate を数値契約で接続。S8-CNN/HGB8 の重みは同梱しない。 |
| 身体ヒント | eb の `SpontaneousEmbodiedBridge` の既定写像（`ATTENTIVE_TENSE→tense`, `NOD_LISTENING→nod`, `QUIET_EMPATHY→emotional_silence`, `SURPRISE_GLANCE→surprise`）を維持し、Phase 4 の `EmbodiedReactionScheduler` で既存 ID 内の互換クリップローテーション（`nervous`, `curious_lean`, `book_react`, `book_sad`, `read`, `moved`, `look_around`, `emotional_silence` 等）を追加 | 既存 53 ID・新規素材なし。4e の `QUIET_EMPATHY→read` は study 文脈の互換候補として取り込み、既定写像は eb の契約テストを維持。 |
| 評価・SHADOW 仕様 | `5f7cd87` の `spontaneous-speech-gate/` をマージし、`SHADOW_EVALUATION_SPEC.md` に準拠する `ShadowEvaluationLog` を追加 | 既存研究ブランチのファイルは変更せず、新規実装・評価は `engawa/tools/phase14/` と `engawa/app/src/main/java/dev/muse/plus/` に追加。 |
| `Store` / プライバシー | `Store.clearAll` と `setDeveloperMode` に SHADOW ログ消去・カウンタ/セッションリセットを追加 | 停止・削除・同意撤回・モード OFF で数値ログを残さない。既存のプライバシー問題 PS-01/02/03 は未修正のため残存リスクとして別紙に明記。 |

## 3. テストの統合対応（削除なし・期待値更新の理由を明記）

| 元ブランチのテスト（件数） | Phase 14 での保持先 | 備考 |
|---|---|---|
| `4e84057` `SpontaneousSpeechGateIntegrationTest`（7 件） | `SpontaneousSpeechIntegrationTest`（14 件） + `SpontaneousSpeechGateContractTest`（5 件） + `DeepSeekContextBridgeContractTest`（4 件）へ統合 | ①LEGACY/SHADOW の同一 Gate・カウンタのみ → `legacyModeDoesNoInferenceAndShadowOnlyMovesCountersWhilePreservingGate` / `shadowOutcomeDecisionAlwaysEqualsLegacyDecision...` と `observe` 非破壊検証。②SHADOW の決定不変 → 同テスト全 Gate 種別。③DISTILLED 投影 → `projectForDistilled` 直接テスト。④ヒント→既存 ID → `silentEmbodiedHintsMapToExistingEmbodiedBodyAnimationsOnly` / 新 `EmbodiedReactionSchedulerTest`。⑤パリティ 32/32 → `SpontaneousSpeechGateContractTest` が eb の同一ベクタで実施。⑥特徴ビルダー → 暫定近似の期待値を §6.7 契約に更新し `FeatureParityTest`（21 ケース）＋ `SpontaneousSpeechIntegrationTest` へ。⑦DeepSeek 契約 → `canonicalJsonAndPrefixMatchAiDeepSeekFlashRequestContract` ＋ `DeepSeekContextBridgeContractTest`。 |
| `eb378c5` `SpontaneousSpeechIntegrationTest`（11 件） | 同ファイル 14 件（既存 11 件を保持し 3 件追加） | 旧特徴期待値（visual=importance/100 等）は Stage 8 仕様 §6.7 に従い更新。契約テスト 20 件は無変更で維持。追加: `embodiedReadyRequiresEnabledLiveEngineAndFailsClosedAtUnknownOrStopped`、`features...` の契約テスト、`apiAllowed` 等。 |
| `eb378c5` `SpontaneousSpeechGateContractTest`（5 件） | 無変更（5/5 成功） | 32 ベクタ parity、安全ガード、LEGACY 非推論、SHADOW カウンタ、24h 仮想ベンチ。 |
| `eb378c5` `DeepSeekContextBridgeContractTest`（4 件） | 無変更（4/4 成功） | プレフィックス、PII リダクション、FAST/DELIBERATE。 |

## 4. 実施しなかったこと（意図的）

- `SpontaneousSpeechGateBridge` クラスは追加していない（`SpontaneousSpeechIntegration` と機能重複するため）。4e の `embodiedMapping` record も `SpontaneousEmbodiedBridge` と重複するため採用せず、互換クリップは `EmbodiedReactionScheduler.clipOptions` に集約した。
- 4e の boolean pref `spontaneousSpeechGateShadow` は追加していない（eb の文字列 pref に一本化）。
- `DISTILLED` は設定・UI から到達不能のまま。`HybridSpontaneousSpeechPolicy` は封印候補で、`SpontaneousSpeechGate` / `SpontaneousSpeechIntegration` の製品経路からは呼ばれない。
- `fix/privacy-audit-high3` は存在しないため、監査済み High 3 件は未修正の残存リスクとして `SHADOW_PRIVACY_REPORT.md` に記録した。

## 5. 検証結果（詳細は `REGRESSION_REPORT.md`）

- JVM 全テスト: **119 クラス / 623 テスト / 失敗 0 / エラー 0 / スキップ 0**（Gradle `:app:testDebugUnitTest`, offline）。
- Python/Java parity: 特徴量 21 ケース最大誤差 0.0000000（許容 1e-5 以内）、ハイブリッド 56 ベクタ全一致、SHADOW サンプル JSONL 5 件を公式 `shadow_spec_validate.py` で `invalid=0`。
- `lintDebug`: **0 errors / 40 warnings**（Phase 13 までのバックログと同数、新規警告なし）。`assembleDebug` / `assembleDebugAndroidTest` / `compileReleaseJavaWithJavac` 成功。
- Android 15 エミュレーター（`emulator-5556`、AVD `MuseCI10`、競合確認のうえ使用）: `Phase14DeviceTest` 3/3、既存回帰サブセット 14+7 件、計 **24/24 成功**。実機 Motorola edge 40 は未接続・未検証。
