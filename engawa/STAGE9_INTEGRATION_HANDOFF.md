# STAGE9_INTEGRATION_HANDOFF — Stage 8 仕様（71f58df）再照合と Stage 9 接続引き継ぎ

- **対象:** `engawa/STAGE8_ANDROID_INTEGRATION_SPEC.md`（`71f58df` から `d8bdc20` で取込）と `research/active-perception-stage8` `7b54684` の再照合、および Phase 14 で実装した接続点の引き継ぎ。
- **前提:** Stage 8 の S8-CNN / S8-HGB8 / 音響生徒 Conformer-lite は**研究試作であり、本ブランチに重み・ONNX/TFLite 実行基盤・200 特徴抽出器を同梱していない**。既定 OFF・opt-in・通常ユーザー UI なし。既存 `Stage8AdoptionPolicyTest` は 3/3 成功（禁止トークン/重みファイルなし）。
- **制約:** 新規外部依存なし、有料 API 0、GPU なし、実機 Motorola edge 40 未検証。`main` へ直接マージしない。

## 1. `71f58df` 仕様と `7b54684` 最終成果の再照合

| 項目 | `71f58df` 仕様（`STAGE8_ANDROID_INTEGRATION_SPEC.md`） | `7b54684` 最終成果（`research/real-world-cognition-lab/stage8/FINAL_REPORT.md` 等） | Phase 14 の扱い |
|---|---|---|---|
| S8-CNN fp32 | ONNX 候補、326,855 B、9,537 params、制御ベンチ recall .9889 / precision .9036、strict Recall@3 .7778 は目標 .90 未達。映画 scene proxy は F1 .3825 で不向き | 同じ数値で確定。S8-CNN fp32 が本命（326,855 B、recall 1.0 / prec .90、parity 0 は統合時点の別集計）。Colab VM CPU 0.766 ms/frame は実機値ではない | `visual_event_score` の唯一の正本候補として契約・TTL のみ実装。重み・推論は非同梱/未接続で production は 0 |
| S8-HGB8 | `s8_vis_hgb.json` 1,693,766 B、NEW5 映画 proxy F1 .7108 / FA .408 ep/min、ゲーム UI 零ショット AUROC .5838 のためゲーム禁止 | 同じ数値で確定。200 特徴抽出器（MobileNetV3 埋め込み/flow 等）は未移植 | `scene_transition` は FULL・動画・opt-in のときだけ HGB8 枠、無効/失効時は既存 `ScreenChangeAnalyzer` の `SCENE_CUT`（1500 ms TTL）に fallback。重み非同梱 |
| 統合リアルタイム評価 | 仕様 §2.6/0 は offline 3 本（wall 168/311/552 s, RTF .190/.173/.154, drop 0）と realtime 3 本（2fps）を引用し、realtime 15 分の drop 34 等に言及 | `7b54684` で **realtime 15/30/60 の統合評価が確定**。realtime wall 888/1800/3600 s、RTF 1.0、busy .150–.187、drop **34/10/3**。イベント過多・フレーム予算超過を記録 | 最終値は `7b54684` の `FINAL_REPORT.md` / `results/integrated/integrated_s8.json` / `events_30min_hgf_realtime.jsonl` / `events_60min_night_realtime.jsonl` を正とする。本ブランチの性能主張には使わない（すべて研究側の制御ストリーム） |
| 音響生徒 Conformer-lite | ライセンス・精度のため `audio_cue_conf` に使わない。YAMNet 既存経路のみ | 597k params、ESC/FSD の目標未達（event P .3962/R .5000/onset .471 s 等）、ライセンス確認課題あり | 不採用を維持。`audio_cue_conf` は既存 YAMNet の `strong()` 6 分類のみ |
| SenseVoiceSmall ASR | 既存 int8 経路を継続、新規 ASR なし。`media_dialogue` は ASR 区間と既存会話保持から算出 | FLEURS 読み上げで CER/WER 目標達成（自然会話は未実施） | 既存 `PlaybackWords.Result` の `[startMs,endMs]` を利用。`MuseOverlay.words` から `recordAsrDialogue` を接続 |
| ゲーム UI / ReID / 追跡 | HGB8 零ショットはゲーム禁止。ゲームは legacy `ScreenChangeAnalyzer` のみ | 追跡 IDF1 .6241（目標 .70 未達）、HGB8 ゲーム AUROC .5838 | ゲーム時は HGB8 を無効化（`Stage8RuntimePolicy`）。追跡/ReID は接続しない |
| `SHA256SUMS` / 計算予算 | 研究成果の参照 | `7b54684` で SHA256SUMS 184 エントリ、最終 CU 95.47（コミットメッセージ）。研究ブランチは未変更 | 参照のみ。Phase 14 は研究成果物をコピーしない |
| 仕様書の数値の扱い | すべて「合成・制御イベント・proxy・構築シミュレーション・Colab VM CPU」の区分付き | 同じ区分。実機・実ライブ・意味理解・欠落耐性は未実施/未達 | 仕様書は 71f58df のまま保持し、本引き継ぎで最終値を明示。実機値を装わない |

## 2. Phase 14 で整備した接続点

| 接続 | 実装 | 動作条件 |
|---|---|---|
| `ScreenChangeAnalyzer` → `scene_transition` fallback | `MuseOverlay` の画面変化計算で `SCENE_CUT` かつ許可/非機密フレームなら `stage8GateSignals.acceptLegacySceneCut((float) confidence, capturedAt)`。`Stage8GateSignalState.snapshot` が直近 1500 ms の `legacy_screen_change` として使用 | SHADOW の snapshot 時のみ特徴へ反映。LEGACY は従来どおり `screenChange` の既存イベント処理のみ |
| `PlaybackWords`/SenseVoiceSmall → `media_dialogue`・`audio_available` | `MuseOverlay.words()` が `stage8GateSignals.recordAsrEvidence(now)` と `recordAsrDialogue(result.text(), start, end, now)` を呼ぶ。`Rules.confidential` 該当は空文字化後に渡す。テキストは保持しない | `audio_available=1` かつ ASR 区間が 3500 ms 以内で 0.90、既存 `awareness.mediaDialogue` 保持で 0.85 |
| YAMNet → `audio_cue_conf`・`audio_available` | `MuseOverlay.acoustic()` が `stage8GateSignals.acceptYamnet(at, hits)` を呼ぶ。`Stage8GateSignalState` が `strong()` かつ `SALIENT_AUDIO` 6 分類のみ 2500 ms ヒット窓に保持（累積・古いヒット削除） | `audioCaptureEnabled`・再生音ルート生存・`yamnetIntervalMs>0`・YAMNet 評価 TTL `max(3000, 2*interval+975)` ms・raw≥0.20 |
| Silero VAD → `audio_available` | `MuseOverlay.vad()` が speech 検出時に `recordVadEvidence(now)` | 5000 ms 鮮度内の VAD/ASR/YAMNet 証拠のいずれかで availability |
| `RuntimeBudget` → Stage 8 配置 | `Stage8RuntimePolicy.evaluate(outputs, optInCnn, optInHgb8, activity, privacySafe, backpressure)`。`MuseOverlay` は既存 `budgetState()` を渡す | FULL: CNN/HGB8(動画時)/音響、LIGHT: CNN/音響、MODERATE: 音響のみ、SEVERE/画面消灯: 全停止・snapshot 全 0 とクリア。`conserveBattery` 時 HGB8 無効 |
| Gated Fusion | `Stage8GateSignals` 不変条件（clamp01、audio_available<0.5 → audio 系 0、source allowlist、NaN/Inf→0）、`SpontaneousSpeechIntegration.features` の τ<0.20 → audioCue=0、`PerceptionIntegration.abstains(packet)` 時 `audio_available=0` と `apiAllowed=false` | `Stage8GateSignalState.snapshot` は `abstain` 引数で音響を 0 に落とす。`PerceptionPacket` の既存計算は不変 |
| `SpontaneousSpeechGate` | `MuseOverlay.evaluate()` が SHADOW のときだけ `stage8GateSignals.snapshot(...)` → `SpontaneousSpeechIntegration.observe(...)` を呼び、結果を破棄 | LEGACY では snapshot を計算しない。`SpontaneousSpeechGate` 本体は不変 |
| `WorldModelSession` / `OccAppraisal` | `worldModel.companion()` を渡し、`features` が `appraisal.peek(nowMs)` を読み取り専用で使用。`OccAppraisal.peek` は Phase 13/14 で追加済み | companion OFF / `worldModel` null は OCC 全 0。Mood で捏造しない |
| `spontaneousSpeechGate` 開発者設定 | `MainActivity.developerSettings()` の文字列 pref 1 経路＋数値ログ opt-in。通常設定には非表示 | debug 限定、既定 LEGACY |
| 身体反応 | `SpontaneousEmbodiedBridge.deliver/deliverScheduled/deliverNaturally`（DISTILLED 限定、既存 53 ID）、`EmbodiedReactionScheduler`（封印候補） | 製品経路は LEGACY のため未呼び出し |
| ハイブリッドポリシー | `HybridSpontaneousSpeechPolicy`（封印候補、56 ベクタ parity） | `SpontaneousSpeechGate` 本体・32 ベクタ parity は不変。`resolveMode` から到達不能 |

### 2.1 `MuseOverlay` の接続箇所（要点）

- `evaluate()`: `SpontaneousSpeechIntegration.mode(store) == SHADOW` のときのみ `stage8GateSignals.snapshot(gateAt, budgetState(), PlaybackService.active != null, store.flag("observe"), false, situation.mediaDialogue(), optInCnn=false, optInHgb8=false, situation.activity(), false)` を取得し、`SpontaneousSpeechIntegration.observe(store, situation, signals, gate, gateBudget, gateQuiet, preferSilent, embodiedReady(...), duplicateEvidence=false, companion, gateAt, -1f, shadowLog)` を呼ぶ。戻り値は未使用。
- `acoustic()` / `words()` / `vad()` / screen change 計算で Stage 8 数値状態を更新。`resetScene()` と `onDestroy()` で `stage8GateSignals.reset()`。`onCreate()` / `onDestroy()` / `setDeveloperMode` / `Store.clearAll` で SHADOW カウンタとログをリセット/消去。
- 現在 **`optInCnn=false` / `optInHgb8=false`** をハードコードしている（モデル・実行基盤・opt-in UI が未導入）。このため production では `visual_event_score=0`、`scene_transition` は legacy fallback のみ。

## 3. 受入テスト（UT-01〜UT-14）の Phase 14 時点の状態

| ID | 状態 | 根拠・備考 |
|---|---|---|
| UT-01 | **未実施（モデル非同梱）** | S8-CNN ONNX/実行基盤/重みがないため fixture 推論不能。Stage 9 でモデル導入時に必須 |
| UT-02 | **未実施（前処理器未移植）** | 4ch 前処理（グレー・差分・Canny・リサイズ）は未実装。Stage 9 で Python 参照と配列一致を検証 |
| UT-03 | **実装・成功** | `Stage8GateSignalStateTest.ut03VisualWindowAggregatesMaxIn1500msAndExpiresAtTtl` / `ut03VisualHandlesNaNInfinityNegativeTimeAndDisabledOptIn`：1500 ms 窓・TTL 境界・NaN/Inf・opt-in OFF・LIGHT/MODERATE 配置 |
| UT-04 | **未実施（HGB8 抽出器・重み未移植）** | 既存 `HgbScreenChangeModel` 系は残置。legacy `SCENE_CUT` fallback の写像は `Stage8GateSignalStateTest.sceneTransitionUsesHgb8OnlyForFullVideoAndFallsBackToLegacySceneCut` で検証済み |
| UT-05 | **実装・成功** | `Stage8GateSignalStateTest.ut05*`（3 テスト）：6 分類/strong /会話・音楽除外/ヒット 2500 ms/YAMNet TTL/evidence 5000 ms/累積ヒット/τ/ASR 0.90・hold 0.85/機密除外 |
| UT-06 | **実装・成功** | `Stage8GateSignalStateTest.ut06UnavailableAudioProducesIdenticalFeaturesToZeroAudioAndNeverAddsSpeak`：audio_available=0 とゼロ音響特徴が完全一致し SPEAK を増やさない |
| UT-07 | **実装・成功** | `SpontaneousSpeechIntegrationTest.features...`、`FeatureParityTest`（21 ケース＋NaN/Inf で Python 一致・全特徴 [0,1]）、`Stage8GateSignalStateTest.ut07AllZeroFeaturesAndHardGuardsFailClosed`、`SpontaneousSpeechGateContractTest` の安全ガード・32 ベクタ parity |
| UT-08 | **実装・成功** | `Stage8GateSignalStateTest.ut08RuntimePlacementMatchesTierTable` / `ut08SevereAndScreenOffSnapshotsAreAllZeroAndClearPriorEvidence`：FULL/LIGHT/MODERATE/SEVERE/画面消灯/バックプレッシャー/conserveBattery/privacy |
| UT-09 | **実装・成功** | `Stage8GateSignalStateTest.ut09ResetIncrementsGenerationClearsWindowsAndDropsLateResults` / `ut09ThreadSafetyConcurrent...`：generation で遅延結果破棄、reset で全窓クリア、並行更新・snapshot・reset の安全性 |
| UT-10 | **実装・成功** | `Stage8GateSignalStateTest.ut10ConflictAbstentionForcesAudioZeroAndNoApiConsult`：`PerceptionIntegration.abstains` の conflicting packet で音響 0、`SpontaneousSpeechIntegration.apiAllowed` が false |
| UT-11 | **実装・成功** | `Stage8GateSignalStateTest.ut11ConfidentialAsrAndProtectedScreensNeverLeak...`、`FeatureParityTest.nanAndInfinityAreSanitizedFailClosedInJava`、`ShadowEvaluationLogTest`：`Rules.confidential` テキスト非使用、privacySafe=false で全 0・クリア、source allowlist、数値ログに本文なし。保護画面でのモデル非実行はモデル未実装のため N/A（モデル呼び出し経路自体がない） |
| UT-12 | **対象外（二重発行経路なし）** | Stage 8 プロバイダはイベントを発行しない。`MuseOverlay` の既存 `trackEvent(scene_cut or visual_object, ...)` は 1 フレーム 1 回のまま。Stage 9 で S8 イベントを追加する場合に重複防止テストを追加 |
| UT-13 | **成功** | 既存 `Stage8AdoptionPolicyTest` 3 件・`Stage7AdoptionPolicyTest` を含む全 JVM 623 テスト成功。新規アセットなし |
| UT-14 | **成功** | `SpontaneousSpeechIntegrationTest` 14 件、`SpontaneousSpeechGateContractTest` 5 件、`DeepSeekContextBridgeContractTest` 4 件、`FeatureParityTest` 2 件、`HybridSpontaneousSpeechPolicyTest` 7 件、`EmbodiedReactionSchedulerTest` 9 件、`Stage8GateSignalStateTest` 15 件、`ShadowEvaluationLogTest` 7 件、`Phase14LongRunTest` 1 件 |
| IT-01 | **一部実施（エミュレーター）** | Android 15 `emulator-5556`（AVD `MuseCI10`、競合確認済み）で `Phase14DeviceTest` 3/3＋既存回帰 21/21＝**24/24 成功**。全 instrumentation スイートは未実行 |
| DT-01 | **未実施** | Motorola edge 40 未接続。実機での 30/60 分連続、熱・電池・メモリ・実再生音・実映像・DRM/権限撤回は未検証 |

## 4. Stage 9 への差替えインターフェース

1. **視覚（S8-CNN）:** 単一ワーカーで既存 `ScreenAccess` フレーム（追加キャプチャなし）から 4ch 前処理→推論→sigmoid を行い、`stage8GateSignals.acceptVisual(prob, capturedAtMs, generation)` を呼ぶ。`generation` はディスパッチ前に `stage8GateSignals.generation()` を取得し、推論完了後に古い世代なら `acceptVisual` 側で自動破棄される（明示チェックも可）。メインスレッド推論禁止・at-most-one in-flight・遅延超過破棄。`Stage8RuntimePolicy.evaluate(...).cnnEnabled()` が false のときは推論しない。モデル重みは `app/src/main/assets` に無条件同梱せず、Stage 9 のモデル受入ゲート（サイズ・ライセンス・SHA-256・parity）を追加した上で opt-in フラグを新設する。
2. **シーン遷移（S8-HGB8）:** `hgb8Enabled()` が true のとき（FULL・動画・opt-in・非バックプレッシャー・非 conserveBattery）だけ 200 特徴を抽出して純 Java ツリー評価し、`stage8GateSignals.acceptHgb8(prob, capturedAtMs, generation)` を呼ぶ。失敗・未実装・遅延は既存 legacy fallback が自動で使われる。ゲーム・非動画・LIGHT 以下では起動しない。
3. **音響（既存 YAMNet/SenseVoice/VAD）:** すでに接続済み。`audio_cue_conf` は教師確率へ未校正（恒等写像・τ .20）。実機で YAMNet スコア分布と `media_dialogue` の精度を収集してから校正定数を導入する（学習不要・CPU 統計のみ）。Conformer-lite は採用しない。
4. **`evidence_duplicate`:** 現在 production は `false` 固定。Stage 9 で `EmbodiedBody.gate().contains(now, key)` 等の実重複判定と、ゲート評価時点の証拠 ID 設計を決めて注入する（「fresh meaningful なし」を 1 にしない）。それまでは 0 のまま（安全側）。
5. **`budget_ok`:** `CallBudget.allow(now)` は実測で渡しているが、残予算分数は未提供のため -1 → 1.0（preferSilent 時 0.1）。必要なら `CallBudget` に残回数/上限比の読み取り API を追加し、`MuseOverlay.evaluate` から渡す。
6. **ポリシー:** 既定 LEGACY、SHADOW は debug のみ。`HybridSpontaneousSpeechPolicy` は封印候補で、製品に採用する場合は (a) 実機 SHADOW データでの再評価、(b) SHADOW 比較対象をベース MLP からハイブリッドへ切り替えるかの別承認、(c) `DISTILLED` 解禁ゲート（安全違反 0、既存テスト不変、実機 30/60 分、電池/発熱、人手評価）の全通過が必要。`SpontaneousSpeechGate` 本体と 32 ベクタ parity は変更しない。
7. **SHADOW ログ:** `ShadowEvaluationLog` は `engawa-shadow-v1` minimal のみ。Stage 9 で extended (`features_q`) を追加する場合は明示的オプトイン・別スキーマ検証・最小化原則の再承認が必要。保持期間のレコード単位 TTL は未実装（ファイル単位 7 日）。

## 5. 既知の未実装・リスク・実機検証項目

- **未実装:** S8-CNN 推論・4ch 前処理、HGB8 200 特徴抽出/埋め込み・ツリー評価の実機接続、YAMNet→`audio_cue_conf` 確率校正、`evidence_duplicate` の実 BodyEvidenceGate 接続、残予算分数、`features_q` extended ログ、レコード単位保持期限、ハイブリッドの製品採用、DISTILLED 解禁。
- **プライバシー残存:** PS-01（キーワード限定 `Rules.confidential`・生 PII の観測/記憶/API 経路・DeepSeekContextBridge は未使用）、PS-02（episodic 非同期消去）、PS-03（wipe 後の `saveNarrative` 復活）は未修正。詳細は `SHADOW_PRIVACY_REPORT.md` §5。Stage 9 のモデル追加時も SHADOW ログ/特徴に生テキスト・音声・画像を入れないこと。
- **実機検証（Motorola edge 40 / Android 14+）:** S8-CNN/HGB8 の ONNX Runtime/TFLite 実行基盤決定と依存サイズ・ライセンス、レイテンシ/RAM/熱/電池/ドロップ（30/60 分連続、画面消灯・復帰、熱遷移、アプリ切替、停止/削除/権限撤回）、実再生音キャプチャと DRM アプリ可否、実 YAMNet/ASR 分布での校正、SHADOW ログの実配布統計、ユーザー設定（preferSilent 等）との整合、人手による自然さ・過剰発話評価。
- **ライセンス注意:** 本ブランチは研究モデル重みを同梱していないため新規モデルライセンスの同梱はない。Stage 9 で S8-CNN/HGB8・ONNX Runtime/TFLite・MobileNetV3 等を持ち込む際は、重み・学習データ・ランタイムの配布条件を再確認し、`PerceptionModelAcceptance` と `THIRD_PARTY_NOTICES.md` / `OSS_DEPENDENCIES.md` を更新すること。既存 OSS 依存（AndroidX/JUnit 等）は不変。
