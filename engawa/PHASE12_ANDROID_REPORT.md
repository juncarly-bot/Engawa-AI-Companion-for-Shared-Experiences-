# Phase 12 Android 統合レポート：個人適応・永続化整合性・共同体験品質・Stage 9 準備

- **ブランチ:** `feature/phase12-personal-companion`（基点 `1c91ef1b55f419402c7b66565f73e26776ba2bbd` = Phase 11 最終）
- **Phase 11 基準:** JVM 517 テスト成功、Android 15 エミュレーター 60 テスト中 53 成功 / 0 失敗 / 7 スキップ、CI run `50467956328` 全 4 ジョブ成功、検証 APK SHA-256 `4ed38df1…79619`、タグ `phase11-eval-20261219`。
- **Phase 12 実装コミット:** `4c778457b854a6ca30829610e4de28dd3a74f0a6`
- **Phase 12 独立評価用固定コミット:** タグ `phase12-eval-20261219`（文書コミット先頭。実装コミット `4c77845` と Markdown のみの差分）
- **環境:** Windows 11 / JDK 17 / Gradle 8.10.2（オフライン）/ Android SDK API 35 / build-tools 35.0.0 / Android 15 x86_64 エミュレーター `emulator-5556`（320×640）/ GitHub Actions `ubuntu-latest`（Android 15 エミュレーター）
- **有料 API:** **0 回・$0**（モック・ループバックのみ。実 DeepSeek API は承認前のため未実行）。
- **実機:** Motorola edge 40 は未接続のため**未実施**。手順は `PHASE12_DEVICE_TEST_PROCEDURE.md`。
- **方針:** `main` へのマージなし。他研究ブランチ・他ブランチは変更なし。PC Companion Bridge / VOICEVOX / 端末内汎用 LLM は保留。Stage 9 研究成果物は未存在のため、モデル契約と feature flag のみ準備し、未完成・未評価モデルは同梱せず既存フォールバックを維持。

---

## 1. 要件と実装の対応

| 要件 | 実装・結果 |
|---|---|
| 個人適応を `PersonalAdaptationPort` 経由でオプトイン接続 | `PersonalAdaptation.java` を研究から移植し、`AdaptiveProfile` が `PersonalAdaptationPort` を実装。`adaptationEnabled` 既定 false。明示的好み・話題の興味・発言頻度・説明の詳しさ・集中時の接し方・ユーザー訂正を対象。 |
| 未知の好みは断定せず、無反応・沈黙は学習しない | EMA 最小スコア .20 未満は棄権。`AdaptationSignalParser` は質問・相槌・沈黙・曖昧文を無視。`observeSignal` も `silence` / `nonresponse` / `ignore` / `no_response` を保存しない。 |
| 学習内容の確認・訂正・削除・停止 UI | 既存「人物」タブに「あなたに合わせた接し方」カード＋サブ画面を追加。学習値・明示設定・根拠を表示し、好き/苦手訂正、忘れる、明示解除、一時停止/再開、全消去、オフを操作可能。設定タブの項目は増やさない。 |
| 再起動後の永続化と削除整合性 | `adaptation:v1` / `autonomy:v3` / `world:v1` / `predictions` / 作品グラフを端末内 SQLite（narrative 行）へ保存。Store 再起動テストで継続を確認。単一記憶削除・作品削除・全削除で、個人適応・意見台帳・ledger・予測根拠・世界モデル予測/伏線・共有記憶を削除/再計算。`clearAll` は `clearEpoch` と prefs 消去で再出現を防止。 |
| Phase 11 30 分 `spoken=0` の原因分離 | オフライン計数モデルの空応答＋稀な端末フォールバック 1 件が `PersonalityLayer` の `PERSONALITY_TEMPLATE_PREFIX` で抑制されたためと診断。`CoViewingDirector` の調整は 0。詳細 `CO_VIEWING_QUALITY_REPORT.md`。 |
| 重要場面での積極的な身体反応・世界モデル連動 | 信念更新→`realization`、矛盾→`debate`、予測的中→`nod`、予測失敗→`emotional_silence`、伏線回収→`realization`、問い解決→`nod`、重要人物再登場→`curious_lean`。`MuseOverlay` が drain して既存アニメーションのみ実行。予測 HIT/MISS を世界モデル台帳へブリッジ。 |
| Motorola edge 40 実機検証手順 | `PHASE12_DEVICE_TEST_PROCEDURE.md` に、ゲーム/アニメ・映画/読書/勉強・通常会話・30/60/120 分・電池/発熱/FPS/PSS・マイク/AEC/再生音・記憶/個人適応の再起動整合性・削除・Stage 9 確認を記載。未実施と明記。 |
| 実 DeepSeek API 評価ハーネス | `DeepSeekApiEvaluationPhase12Test` を追加。自然さ・人格維持・物語考察・長期記憶・迎合耐性・個人適応・実トークン・キャッシュ率・費用概算・発言頻度・体感遅延を 10 ターンで計測。モック検証済み、実 API は `ENGAWA_DEEPSEEK_EVAL_APPROVED=1`＋API キー＋上限時の明示承認後のみ。`API_EVALUATION_PROTOCOL.md`。 |
| Stage 9 モデル契約と feature flag | `Stage9ModelContract` を追加。`stage9Models` 既定 false、fail-closed（未登録・非同梱・ライセンス不適・未検証・ハッシュ不一致は全て既存フォールバック）。候補はすべて非同梱・未検証で、`Ai` のチャットモデル選択にゲートを接続しても挙動不変。Stage 9 研究成果物はリモートに存在しないことを確認。 |
| 知能研究所の最新研究確認・全面置換なし | `cognitive-intelligence-lab`（`6b18f76`）の個人適応のみ採用。8 戦略・他ドメイン・研究全体の置換はしない。`continuous-independent-audit`（`b8cc166`）、`active-perception-stage8`（`89138cc`）も再確認。 |

## 2. 主な変更ファイル

### 2.1 新規（アプリ本体）

- `app/src/main/java/dev/engawa/cognitive/adapt/PersonalAdaptation.java` — 研究の統計ライブラリ（`Controller` / `EmaStrategy` など）
- `app/src/main/java/dev/muse/plus/AdaptiveProfile.java` — オプトイン個人適応プロファイル（`PersonalAdaptationPort` 実装、永続化、削除、UI 用項目）
- `app/src/main/java/dev/muse/plus/AdaptationSignalParser.java` — 明示的好み・スタイル指示の保守的パーサ
- `app/src/main/java/dev/muse/plus/Stage9ModelContract.java` — Stage 9 モデル契約・feature flag・fail-closed ゲート

### 2.2 変更（アプリ本体）

- `PersonalAdaptationPort.java` — `allowDuringFocus(intent, focus)` 追加
- `Store.java` — `adaptation()`、削除フック（`AdaptiveProfile` / `NarrativeMemory` / `WorldModelSession` / `AutonomyHost`）、`clearAll` での `onStoreCleared`
- `AutonomyHost.java` — `PersonalityLayer` への個人適応接続、保存済み `autonomy:v3` の同期削除 `forgetStoredWork` / `forgetStoredText`
- `AutonomyState.java` — 意見台帳・ledger・興味・goal の作品削除/本文削除
- `PersonalityLayer.java` — `PERSONALITY_FOCUS_QUIET` 判定
- `MuseOverlay.java` — `adaptationPort()`、集中時フォーカスの `allowDuringFocus`、世界モデルハイライトの実行・予測結果ブリッジ・重要人物再登場
- `ChatPanel.java` — 送信時の `observeUserMessage` と `toneHint` の文脈注入
- `MainActivity.java` — 人物タブの個人適応カードと `adaptationSettings()` サブ画面
- `WorldModelSession.java` — `Highlight`、`drainHighlights`、`recordPredictionOutcome`、`noteKeyPersonReappearance`、`forgetStored` / `forgetStoredText`
- `Predictions.java` — `forgetText`（削除本文に一致する予測・根拠の除去）
- `NarrativeMemory.java` — `forgetStoredText`
- `Ai.java` — Stage 9 契約ゲートの呼び出し（既存モデル選択は不変）

### 2.3 テスト

- JVM 新規: `PersonalAdaptationPhase12Test`（7）、`CoViewingQualityPhase12Test`（2）、`Phase12CoViewingLongRunTest`（3）、`Phase12PersistenceDeletionTest`（4）、`Stage9ModelContractTest`（3）、`DeepSeekApiEvaluationPhase12Test`（2）＝ **21 テスト追加**
- Android 新規: `Phase12PersonalCompanionDeviceTest`（3）

### 2.4 ドキュメント

- `PHASE12_ANDROID_REPORT.md`（本ファイル）
- `PERSONAL_ADAPTATION_INTEGRATION.md`
- `CO_VIEWING_QUALITY_REPORT.md`
- `API_EVALUATION_PROTOCOL.md`
- `PHASE12_DEVICE_TEST_PROCEDURE.md`
- `RESEARCH_ADOPTION_MATRIX.md`（Phase 12 節を追記）
- `DEVICE_TEST_REPORT.md`（Phase 12 節を追記）
- `PROGRESS.md`（Phase 12 節を追記）

## 3. ローカル検証結果

### 3.1 JVM テスト

- 全 JVM テスト: **106 スイート / 538 テスト / 失敗 0 / エラー 0 / スキップ 0**（Phase 11 の 517 から +21）
- 内訳（新規 Phase 12 分）:
  - `PersonalAdaptationPhase12Test` 7/7 成功
  - `Phase12PersistenceDeletionTest` 4/4 成功
  - `CoViewingQualityPhase12Test` 2/2 成功
  - `Phase12CoViewingLongRunTest` 3/3 成功
  - `Stage9ModelContractTest` 3/3 成功
  - `DeepSeekApiEvaluationPhase12Test` 2/2 成功（モック＋実 API ゲート `SKIPPED`）
- 研究パリティ（`AutonomyParityTest` / `AutonomyStateTest`）を含む既存テストも成功。`AutonomyTopicBuffer` のフォールバック書き出しはパリティ維持のため変更していない。

### 3.2 lint・APK

- `lintDebug`: **成功（0 errors / 40 warnings）**
- `assembleDebug` / `assembleDebugAndroidTest`: 成功
- ローカル debug APK: `app-debug.apk`、**108,690,309 bytes**、SHA-256 `EF898992CA2BCBD6082B43D541E9720834996EE9CB194369214186097BE82908`（実機未検証・ローカルビルド）
- ローカル androidTest APK SHA-256: `9942BA7823958548F0E167745F672A864F7FE2346D60AA0392CC72DE5AB1CC12`

### 3.3 Android 15 エミュレーター

- `Phase12PersonalCompanionDeviceTest`: **3/3 成功**（`OK (3 tests)`）
- 既存回帰サブセット 7 クラス（`Phase12PersonalCompanionDeviceTest`, `Phase11MemoryStage2DeviceTest`, `Phase10PersonalityDeviceTest`, `Phase10MemoryDeviceTest`, `Phase10LongHorizonDeviceTest`, `ActivityTest`, `StoreTest`）: **18/18 成功**（`OK (18 tests)`、`Time: 15.046`）
- 詳細は `PERSONAL_ADAPTATION_INTEGRATION.md` §4.2 と `DEVICE_TEST_REPORT.md` Phase 12 節。

### 3.4 モック API 評価・Stage 9

- `DeepSeekApiEvaluationPhase12Test`: モック 10 ターンで `spoken=9/10 (0.90)`、`input=12,260 / output=612 / cacheHit=10,070 (0.8214)`、概算 `$0.001452`、自然さ 9/9・人格 9/9・話題 8/8・長期記憶 1/1・迎合耐性 9/9、ガード修復成功、個人適応 brief 遵守、レイテンシ平均 5.755 ms / 最大 22.785 ms（ループバック参考値）。実 API は `SKIPPED (NO_API_KEY)`、`paidCalls=0`、`costUsd=0.0`。
- `Stage9ModelContractTest`: `stage9Models` 既定 false、全候補が非同梱・ライセンス未確認・未検証・deviceMeasured=false、flag ON でも既存フォールバック、ゲートは完全検証済み合成候補のみ受理、assets に stage9 ファイルなし、を確認。
- 仮想 30/60/120 分の共同体験品質は `CO_VIEWING_QUALITY_REPORT.md` §3 を参照。

## 4. 永続化・削除整合性の要点

- **個人適応:** `adaptation:v1` に JSON 保存。`AdaptiveProfile` は再起動ごとに `Env.epoch()` と storage から復元。明示設定（`settings.explicit`）、hidden、paused、観測履歴 300 件を保持。無効時は保存しない。
- **意見台帳:** `AutonomyState.save` が opinions / active / ledger / interests / goals を `autonomy:v3` に保存。`AutonomyHost.forgetStoredWork` / `forgetStoredText` が overlay 非稼働時も同期削除し、`Retention.FULL` で既存内容を保ったままクリーンな状態だけ書き戻す。
- **予測・未解決疑問:** `NarrativeMemory` が `work:*` / `predictions` / `bond` を保存。作品削除でスコープ予測・グラフ・想起を除去。単一記憶削除では `Predictions.forgetText` が削除本文を引用する予測を除去し `predictions` 行を更新。
- **世界モデル:** `world:v1` にイベントログを保存し、作品/本文削除で `forgetWork` / `forgetText` が該当イベントとハイライトを除去。ハイライト読み取りカーソルは再構築・復元時に同期され、消費済みを再生しない。
- **全削除:** `clearAll` は `clearEpoch` 増加、`adaptation.onStoreCleared()`、narrative 全行削除、`prefs.edit().clear()` を実行。個人適応の opt-in も既定 OFF に戻る。端末テストで再起動後の再出現がないことを確認。

## 5. 既知の制約・未検証

- **実機（Motorola edge 40）:** 未実施。実 SQLite の長期性能、実マイク/AEC、再生音キャプチャ、実ゲーム/アニメ/映画、実時間 30/60/120 分、電池・発熱・FPS・PSS は未測定。`PHASE12_DEVICE_TEST_PROCEDURE.md` を参照。
- **実 DeepSeek API:** 0 回・$0。実モデルの品質・キャッシュ率・実費用・体感遅延は未検証。`API_EVALUATION_PROTOCOL.md` の承認手順が必要。
- **Stage 9:** 研究成果物が存在しないため契約・flag・フォールバックのみ。モデル評価はなし。
- **個人適応:** 合成・仮想・エミュレーター評価のみ。実ユーザー評価はプライバシー方針により未実施。対象ドメインは話す頻度・説明の詳しさ・集中時の接し方・話題のみで、ユーモア・感情表現などは未接続。
- **共同体験:** JVM 仮想時間のみ。オフライン計数モデルは実 LLM ではないため発話内容の自然さ・物語考察の実品質は未評価。
- **署名:** CI APK は実行ごとの一時デバッグ鍵。継続署名鍵は未登録（`signed=false`）。

## 6. GitHub Actions・検証済み APK

- **run `50477435966`（実装コミット `4c778457b854a6ca30829610e4de28dd3a74f0a6`、2026-12-19T10:40:44Z 作成〜10:46:12Z 完了）: 全 4 ジョブ成功**
  - `debug-apk`（10:40:52Z〜10:44:46Z）: JVM **106 スイート / 538 テスト成功**（失敗 0・エラー 0・スキップ 0）、`lintDebug` 成功（0 errors / 40 warnings）、`assembleDebug` 成功。
  - `android-tests`（10:40:56Z〜10:46:12Z）: Android 15 x86_64 エミュレーターで **63 テスト中 56 成功 / 0 失敗 / 7 スキップ**（ログに `Finished 70 tests` と表示されるが、サマリーおよび test XML 集計は 63 テスト: `56 passed, 0 failed, 7 skipped`）。画面フィクスチャ合格、周期字幕テスト合格。スキップ 7 件はモデル・長時間・fixture 依存（`AsrRealDecodeDeviceTest.realSenseVoiceDecodeLatencyAndDrops`, `CoViewingProductDeviceTest.thirtyMinuteCoViewingTrial`, `ContinuousSoakTest.continuousPerceptionSoak`, `Phase10EndToEndTrialDeviceTest.integratedRealTimeTrial`, `PlaybackTest.japanesePcmWithoutMicrophone`, `SileroVadDeviceTest.realModelLoadsInfersAndSeparatesSpeechFromSilence`, `WalkTest.tenMinutes`）。
  - `upgrade-from-051`（10:40:50Z〜10:43:42Z）: 0.5.1-preview からの同一鍵更新（データ・設定・権限・予算・端末のみ設定・廃止モデル質問）合格、別鍵更新は `INSTALL_FAILED_UPDATE_INCOMPATIBLE` で拒否。
  - `release-signed-apk`（10:45:03Z〜10:45:26Z）: `signed=false`（secrets 未登録、リリース署名 APK なし）。
- artifacts: `Engawa-0.6.0-dev-4c77845-debug`（id 17306185638、zip 47,889,913 bytes、2026-12-19T10:44:39Z 作成）、`Engawa-unit-test-results`（id 17306021743）、`Engawa-Android-test-results`（id 17305593082）。
- 文書コミット（本レポート等）は実装コミット `4c77845` の子で Markdown のみの差分。固定タグ `phase12-eval-20261219` を文書コミット先頭に付与する。

### 6.1 検証済み APK（run `50477435966`、commit `4c77845`）

- artifact `Engawa-0.6.0-dev-4c77845-debug`（id 17306185638、zip 47,889,913 bytes、2026-12-19T10:44:39Z 作成）
- ファイル: `Engawa-0.6.0-dev-4c77845-debug.apk`、**108,671,593 bytes**
- SHA-256: **`bc889e1922387c724a4f9f45bc27d7a40e0f53c626388430a2e3aea675459e01`**（同梱 `.sha256` と一致）
- 署名: `apksigner verify --verbose --print-certs` で **APK Signature Scheme v2 検証成功**（v1/v3/v3.1/v4 は false、署名者 1、DN `C=US, O=Android, CN=Android Debug`、証明書 SHA-256 `6865603b1340ec59834054a6172aed2afd6252f753da92fdbeb2a1883df6e20a`、RSA 2048、実行ごとの一時デバッグ鍵。継続署名の本番鍵ではない）。
- これはデバッグ署名であり、リリース署名 APK は secrets 未登録のため未生成（`SIGNING.md`）。

---

## 7. 実機検証結果（Motorola edge 40）

**未実施**（端末未接続）。実施時は `PHASE12_DEVICE_TEST_PROCEDURE.md` に従い、実施日・APK SHA-256・端末ビルド・数値・失敗/未実施項目をここへ追記する。未実施の項目を検証済みとして扱わない。

---

## 8. 追加受け入れ: 身体性・非言語知能（`research/embodied-intelligence-lab` 固定 `d186021`）

詳細は `EMBODIED_INTELLIGENCE_INTEGRATION.md`。既存 Phase 12 の変更は保持し、研究ブランチ・`main` は未変更。

- **実装:** `EmbodiedBody`（B 競合調停・B+D ハイブリッド: 即時ヘッド＋余韻/複合列、注意/視線、緊急割込み、RuntimeBudget、未確認推測の棄却）、`BodyEvidenceGate`（30 秒・64 件、表示受理後 commit）、`BodyReflex`/`BodyPresence` パッチ互換オーバーロード、`WebpMascot` afterglow 加算描画、`MuseOverlay` の勝敗明示・訂正・音響・世界モデル・予測・再登場・記憶再訪・個人適応・停止/削除フック、デバッグ開発者設定の 3 フラグ。
- **フラグ:** `bodyLegacyExpression` 既定 ON、`bodyArbitration` / `bodyHybrid` 既定 OFF（新方式はデバッグ開発者設定からのみオプトイン。実機・人間評価前のため標準有効化は保留）。通常の設定項目は増やしていない。
- **研究 30 場面（56 プローブ）:** B **54/56**（研究 B と同一、開始 63）、HYBRID **56/56**（開始 91、後続複合 21、研究 D は 93）。逆転 0・同一証拠再生 0・口形競合 0・連続反復 0・無効 ID 0。重要 15 件で HYBRID の初動 ≤ B、研究 D の遅延 4 件（4,883ms / 633ms / 633ms / 2,050ms）を 0ms に改善。
- **仮想 24 時間（JVM 参考値）:** HYBRID 開始 24,220（B 17,100）、後続複合 9,000、event p95 12.9µs、キュー最大 4・ゲート最大 8、停止/再開プローブでの停止中発火 0。
- **Android 15 エミュレーター:** 53 ID の実マニフェスト/WebP 受理、代表 13 の実 `WebpMascot.draw`（非透過）、発話中 `talk_small` 口形描画、開発者フラグ既定値、実 `MuseOverlay` サービスでのハイブリッド描画を確認。既存回帰含む 22/22 成功。実時間 30 分トライアルは **成功**（`OK (1 test)`、1,800.023 秒、`events=405 starts=461 seqClips=177 idle=8 duplicates=24 detectedDupes=32 conflicts=27 blocked=25 attemptsAfterStop=0 stopViolations=0 forbiddenViolations=0 probes=5 draws=15159 renderLoopFps=8.422 drawMeanMs=6.994 lipBodyCallsWhileSpeaking=0 lipDrawMisses=0 lipFramesWhileSpeaking=1259`、PSS 75,178〜103,256 kB、API 0 回）。初回はハーネス側 2 点で失敗しテストのみ修正（`8285aed`）して再実行。詳細は `EMBODIED_INTELLIGENCE_INTEGRATION.md` §6.2。
- **CI/APK（追加分）:** CI run `50487361007`（`8cf33d5`、研究統合本体）と run `50494659321`（`8285aed`、トライアルハーネス修正）がいずれも全 4 ジョブ成功 — JVM 109 スイート / 553 テスト成功（失敗 0・エラー 0・スキップ 0）、lint 0 errors / 40 warnings、Android 15 エミュレーター 59 passed / 0 failed / 8 skipped（`thirtyMinuteEmbodiedRealtimeTrial` は CI では任意フラグ未指定のためスキップ）、upgrade-from-051 合格、`release-signed-apk` は `signed=false`。両 run とも初回に Maven Central の一時的 HTTP 429 で一部ジョブが失敗し `--failed` 再実行で成功（コード起因の失敗なし）。最終検証済み APK `Engawa-0.6.0-dev-8285aed-debug.apk`（108,720,745 bytes、SHA-256 `71eff5e725898cc80662cff5db011076000aea9d0e3f70f6d6ff7b2442d96520`、v2 デバッグ署名、証明書 SHA-256 `01f9bd5934cef0558812e4d4608a64fa2b7923229aad368414a726cf77f8a17f`、artifact id 17312373938）。参考: `8cf33d5` の APK は同サイズ・SHA-256 `fa67464c799d9deae60ece133d4c4ed9a8fce2294f407d787916e0f8c7c02e92`。端末トライアルは `8cf33d5` と同一 `app/src/main` の手元ビルド APK（110,329,578 bytes、SHA-256 `ba8f64ee1d6a1b165aad4311d3c8a3ff2fa178b8888f542c77f3558773e558d1`）＋修正版テスト APK（`8285aed`）で実施。固定タグ `phase12-embodied-eval-20261219` を文書コミット先頭に付与（既存 `phase12-eval-20261219` は不変）。
- **未実施:** Motorola edge 40 実機（電池・発熱・GPU FPS・自然さの人間評価）は引き続き未実施。新フラグは既定 OFF のまま。
