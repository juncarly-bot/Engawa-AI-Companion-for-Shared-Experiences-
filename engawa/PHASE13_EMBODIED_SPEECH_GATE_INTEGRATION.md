# Phase 12 Embodied × Phase 13 Cognitive × SpontaneousSpeechGate 統合レポート

- 新規作業ブランチ: `integration/phase13-embodied-speech-gate`（`main` は未変更）
- 統合元:
  1. `feature/phase13-cognitive-companion` `7058105`（起点）
  2. `feature/phase12-personal-companion` `b7cb0f6`（tag `phase12-embodied-eval-20261219`）
  3. `feature/spontaneous-speech-policy-distillation` `38d4ad5`（`d7722e3` + `38d4ad5`）
- 有料 API 呼び出し: **0 回 / $0**。CPU のみ。新規 GPU 学習・外部送信・新規素材なし。
- 既定挙動: `SpontaneousSpeechGate` は **`Mode.LEGACY`（既定）**。`SHADOW` はデバッグビルドの開発者設定
  （`spontaneousSpeechGateShadow`、既定 false）のみ。`DISTILLED` は製品設定から選択不可（テスト・将来検証用）。

## 1. 統合と競合解消

- `7058105` に `b7cb0f6` をマージ（競合 3 ファイル）:
  - `engawa/app/src/main/java/dev/muse/plus/MuseOverlay.java`: 世界モデル highlight 処理で、Phase 13 の
    `highlight.feeling` → 既存 `feel()` 経路を優先し、feeling が無い場合は Phase 12 の `embodiedEnabled()` →
    `embodiedWorldHighlight()`、それ以外は `legacyExpressionEnabled()` → `expressDirect()` にフォールバックする
    形で統合。両ブランチの他の変更は自動マージ。
  - `engawa/PROGRESS.md`, `engawa/RESEARCH_ADOPTION_MATRIX.md`: Phase 13 節と Phase 12 身体性節の両方を保持。
  - Phase 13 文書に混入していた制御文字（0x07）を `a` に修復。
- 続けて `38d4ad5` をマージ（`spontaneous-speech-gate/` リサーチ成果物、競合なし）。
- 研究成果物 `spontaneous-speech-gate/` はそのまま保持し、Android 実行コードとして以下を移植:
  - `engawa/app/src/main/java/dev/engawa/policy/SpontaneousSpeechGate.java`
  - `engawa/app/src/main/java/dev/engawa/policy/SpontaneousSpeechGateWeights.java`
  - `engawa/app/src/main/java/dev/engawa/policy/DeepSeekContextBridge.java`
  - パリティ検証用 `engawa/app/src/test/resources/policy/java_parity_vectors.json`

## 2. 実装内容

### 2.1 SpontaneousSpeechGate 接続（LEGACY 既定 / SHADOW 開発者設定のみ）

- 新規 `dev.muse.plus.SpontaneousSpeechGateBridge`:
  - `mode(Store)`: リリースビルドは常に `LEGACY`。デバッグビルドで `spontaneousSpeechGateShadow=true` のときだけ
    `SHADOW`。`modeFor(debugBuild, shadowPref)` は純粋関数としてテスト可能。
  - `legacyDecision(CompanionPolicy.Gate)`: consult → `SPEAK`、local `EXPRESSION` → `SILENT_EMBODIED`、
    それ以外 → `IGNORE`。
  - `apply(mode, features, legacyGate)`: `SpontaneousSpeechGate.evaluate(features, mode, legacyDecision(legacyGate))`。
    **`LEGACY` と `SHADOW` は渡された `legacyGate` オブジェクトをそのまま返す**（判断・抑制・身体表現・API 呼び出しに
    一切変更なし）。`SHADOW` は `SpontaneousSpeechGate` 内の数値カウンタ `shadowCalls` / `shadowAgree` /
    `shadowAvoidedApi` のみ増加。`DISTILLED` は製品設定から到達不能で、純粋テスト用に `distilledGate()` を提供。
  - `features(...)`: 既存の `ContextEngine.Situation`（重要度・新規性・音響イベント・会話中/緊迫・活動・経過時間・
    10分発話数・センサ可用性）、Phase 13 `OccAppraisal.Reading`（OCC 強度/覚醒/価値/期待差/伏線回収/予測/訂正）、
    `embodiedEnabled`、重複キャッシュ、CallBudget 可否から 22 特徴を生成。追加センサ・API なし、欠損時は 0 で安全。
  - `embodiedMapping(EmbodiedHint)`: SILENT_EMBODIED の既存ヒントを既存 `EmbodiedBody` の出荷済みアニメーション ID へ
    マップ（新規素材・デザイン変更なし）:
    | EmbodiedHint | kind | semantic (EmbodiedBody id) | emotion |
    | --- | --- | --- | --- |
    | `ATTENTIVE_TENSE` | `tense` | `tense` | `tense` |
    | `NOD_LISTENING` | `line` | `nod` | `talk` |
    | `QUIET_EMPATHY` | `flash` | `read` | `focus` |
    | `SURPRISE_GLANCE` | `flash` | `surprise` | `surprise` |
    | `COOLDOWN_PRESENCE` | `flash` | `curious_lean` | `focus` |
    | `NONE` | — | なし（反応しない） | — |
  - `MuseOverlay.evaluate()` のレガシー経路で `CompanionPolicy.dispatchGate(...)` の直後に接続し、`effectiveGate =
    spontaneous.gate()` を使用。LEGACY/SHADOW では同一 `Gate` 参照のため既存挙動は不変。SHADOW の `Outcome` は
    decision が legacy と同一でも `embodiedHint` に蒸留側ヒントが入るが、`shouldUseEmbodied(outcome)` は
    `mode == DISTILLED && decision == SILENT_EMBODIED` に限定しているため SHADOW では身体反応を一切変更しない。
  - `MuseOverlay.embodiedFromSpontaneousHint(...)` を追加（DISTILLED 時のみ到達する将来フック。`embodiedEvent` 経由で
    既存 `EmbodiedBody` に投入）。
  - 開発者設定（`MainActivity.developerSettings()`、`BuildConfig.DEBUG` のみ）に
    「自発発話ゲート SHADOW（実験）」トグルを追加（既定 false）。`debugReport()` に数値カウンタのみの
    `SpontaneousSpeechGateBridge.summary(store)` を追加。
- 入力・出力・状態管理・スレッド安全性・欠損/停止時の挙動:
  - 入力: 22 float 特徴（すべて端末内の既存状態から算出、生テキストなし、0..1 にクランプ）。`null` の Situation/Reading は
    0 特徴で安全に評価。
  - 出力: `Outcome`（decision / probs / reasonCode / embodiedHint / mode / guardTriggered）。`LEGACY` は
    legacy decision のみ返し、`SHADOW` は legacy decision + 蒸留 probs/hint を保持（挙動には不使用）。
  - 状態: 静的 `AtomicLong` カウンタ 3 個のみ（数値、プライバシー情報なし）。ゲート自体はステートレス。モデル重みは
    `SpontaneousSpeechGateWeights` の定数配列（627 float、読み取り専用）。
  - スレッド安全: 推論はローカル配列のみで `AtomicLong` を使用。`MuseOverlay` の呼び出しはメインスレッド
    （既存 `evaluate()` と同じ）。`EmbodiedBody` への投入も既存のメインスレッド経路のみ。
  - 停止/同意/削除: 新規の常駐・バックグラウンド処理・ネットワーク・保存は追加していない。`embodiedFromSpontaneousHint` は
    `store.flag("observe")` と `embodiedEnabled()` を確認し、既存 `embodiedEvent` の停止/削除/同意/画面状態の
    フェイルクローズを継承。`Store.clearAll()` では既存の prefs 消去によりトグルも既定 OFF に戻る。
- 他ブランチとの競合予想ファイル: `MuseOverlay.java`（世界モデル highlight / gate 境界）、`MainActivity.java`
  （開発者設定）、`CompanionPolicy.java`（将来の直接接続時）、`Ai.java` / `DeepSeekProtocol.java`（将来 DISTILLED の
  リクエスト経路）、`EmbodiedBody.java` / `BodyEvidenceGate.java`、`WorldModelSession.java`。

### 2.2 DeepSeekContextBridge の canonical JSON と Ai.java prefix cache 契約

- 確認結果:
  - `DeepSeekContextBridge.STABLE_SYSTEM_PREFIX` は不変文字列で、FAST / DELIBERATE / 複数呼び出し間でバイト一致。
    タイムスタンプ・可変カウンタを含まず、DeepSeek prefix cache の「system メッセージ先頭が安定」条件を満たす。
  - `buildPlan(...)`: `IGNORE` / `SILENT_EMBODIED` では `shouldCallDeepSeek=false`、`Route.NONE`、API ペイロードなし。
    `SPEAK` は reason に foreshadow / prediction / truth_correction を含む場合 `DELIBERATE`（40s / 120 tokens）、
    それ以外 `FAST`（20s / 64 tokens）。
  - `canonicalUserJson`: 固定キー順の UTF-8 JSON（`mode,reason,act,ev,emo,int,nar,mem`）、文字列は
    OTP / email / card / phone を `[REDACTED_*]` に置換し、活動 12 / 要約 80 / 感情 20 / 物語 70 / 記憶 50 文字
    （最大 2 件）に切り詰め、420 文字以内。同一入力で決定的に同一 JSON。
  - `DeepSeekProtocol.request("deepseek-flash", plan.systemPrompt(), plan.canonicalUserJson(), "", false, false)` は
    `messages[0]` に system prefix、`messages[1]` に canonical JSON をそのまま配置し、`model=deepseek-flash`、
    `thinking.type=disabled`、`stream=false` となることをテストで確認（`Ai.java` が使う DeepSeek ワイヤ契約と整合）。
- **統合上の注意（残課題）**: `Ai.java` の既存 chat/think リクエストは
  `PersonalityPromptAssembler`（`base_persona` 先頭固定）のシステムプロンプトを使っており、
  `DeepSeekContextBridge.STABLE_SYSTEM_PREFIX` はそれとは別の短い専用プレフィックスである。LEGACY/SHADOW では
  ブリッジ経由の送信が一切ないため既存の prefix cache 契約は不変だが、将来 `DISTILLED` を有効化する際は
  ブリッジ単独の prefix を混在させると経路間で cache が効かない。実運用時は `Ai.java` の安定プレフィックスを
  ブリッジに渡す（または共通化する）こと。今回の範囲では既存 `Ai.java` の送信内容・挙動を変更していない。

## 3. テスト・検証結果

- 実行環境: Windows 11, JDK 17, Gradle 8.10.2 wrapper, `--offline --no-daemon`, CPU のみ。有料 API 0 回。
- **全 JVM テスト: 111 クラス / 566 テスト / 失敗 0 / エラー 0 / スキップ 0（BUILD SUCCESSFUL, 2m19s）**
  - Phase 12 既存 553 テスト（embodied 15 テストを含む）: すべて成功
  - Phase 13 認知テスト `Phase13CognitiveCompanionTest`: 6/6 成功
  - 新規 `SpontaneousSpeechGateIntegrationTest`: 7/7 成功
    1. `legacyAndShadowReturnExactLegacyGateAndShadowOnlyCounts`
    2. `shadowOutcomeDecisionAlwaysEqualsLegacyDecisionForAllModesOfLegacyGate`
    3. `distilledOnlyMappingProjectsGateAndMapsToEmbodiedBody`
    4. `silentEmbodiedHintsMapToExistingEmbodiedBodyClips`（4 ヒント → EmbodiedBody 実クリップ受理）
    5. `javaParityVectorsAndSafetyInvariantsMatchDistilledPolicy`（32 ベクタ parity 最大誤差 < 1e-4、安全不変条件）
    6. `featureBuilderReflectsSituationOccReadingAndCaps`
    7. `deepSeekBridgeCanonicalJsonRedactsPiiAndMatchesDeepSeekFlashPrefixContract`
- **lintDebug: 成功（0 errors / 40 warnings）**（既存警告数のみ、新規エラーなし）
- `compileDebugAndroidTestJavaWithJavac`: 成功（Phase 12/13 の既存 device test のコンパイル互換を確認）
- 未実施: Android エミュレーター / 実機での実行、`connectedDebugAndroidTest`、実 DeepSeek API。
- 性能（研究ブランチ `d7722e3` の CPU/24h 合成ベンチマーク、再実行ではなく引用）:
  627 パラメータ、2 層 Gated MLP（22→24→3）、約 2.45KB、推論 p50 1.40µs / p95 4.70µs / p99 11.70µs（JVM）。
  24h 仮想 17,280 イベントで legacy 12,178 回 → 蒸留 2,051 回（83.2% 削減）、SILENT_EMBODIED 12,801 回、安全違反 0。
  これらは合成教師・JVM の参考値で、実機・実 API の費用/速度/品質ではない。今回の統合では既定 LEGACY のため
  実運用の API 呼び出し削減は **0（未測定・未有効）**。

## 4. 残存不具合・制約

1. `DISTILLED` モードは製品設定から選択不可。実機・実セッションでの人手評価と再蒸留なしに有効化しない。
   `feature(...)` の特徴量は既存状況・OCC からの近似で、recency/utteranceLoad/audioCueConf は実ログで未校正。
2. `SpontaneousSpeechGate` の教師は合成ドメイン教師オラクル。実機の共同鑑賞ログ・実 LLM 出力での精度は未検証。
3. `DeepSeekContextBridge` の PII 正規表現はカード/電話/OTP/メールの代表パターンで、完全な PII 検出ではない。
   また `STABLE_SYSTEM_PREFIX` は `Ai.java` 既存ペルソナ prefix と別物（§2.2 の注意参照）。LEGACY/SHADOW では未送信。
4. `EmbodiedHint` → `EmbodiedBody` マップは既存 ID のみを使用し、実機での見た目・口形・チラつき・自然さは未評価。
5. 既存 Phase 12/13 の制約（実機未検証、Stage 9 モデル未受領、Graph Memory 不採用、知識全量展開不採用）は継続。
   無関係な既知の監査残件（別監査ブランチの PS/SRC 指摘）は本タスクでは修正していない。

## 5. オープンソース技術・ライセンス

- 本統合で新規の外部 OSS ライブラリ・モデル重み・素材は追加していない。`SpontaneousSpeechGate` は研究ブランチ内の
  627 パラメータ蒸留 MLP を純 Java（JDK 標準ライブラリのみ）で移植したもので、外部依存なし・APK 増加はJavaコードのみ。
  PII リダクションは標準 `java.util.regex` のみで実装済みのため、追加ライブラリの APK 容量・メモリ・ライセンス比較は
  不要と判断（独自実装を採用）。既存の JUnit 4 / org.json はテスト用のみ。
- キャラクター素材（東北イタコ © 株式会社 SSS LLC、非公式・非商用・無料の二次創作）は未変更。既存 `ASSET_LICENSE.md` /
  `RIGHTS_AND_DISTRIBUTION.md` の条件を維持。研究ブランチ `spontaneous-speech-gate/` の Python スクリプト・重み JSON
  は既存ブランチのライセンス・出典に従う。ライセンス上の新規注意点はなし。

## 6. 実機検証が必要な項目

- 開発者設定の SHADOW トグル表示・保存・再起動後の既定 OFF、`debugReport()` の数値カウンタ表示（リリースでは非表示）。
- Motorola edge 40 での 30/60/120 分共同鑑賞（ゲーム/アニメ/読書/アイドル）での電池・発熱・FPS・PSS・音声自然さ・
  感情表現・ユーザー煩わしさ（`DEVICE_TEST_PROTOCOL.md` / `PHASE12_DEVICE_TEST_PROCEDURE.md` 準拠）。
- `EmbodiedBody` の `tense` / `nod` / `read` / `surprise` クリップの実描画・口形優先・停止/削除後の残余なし。
- SHADOW の数値カウンタと人手評価の突き合わせ、実セッションでの特徴量校正、必要なら再蒸留（CPU）。
- 実 DeepSeek API での prefix cache / token / 費用 / PII リダクションは別途明示承認後のみ検証（本タスクでは 0 回）。

## 7. 他ブランチとの統合手順

1. `integration/phase13-embodied-speech-gate` をリモートへ push 済みブランチから取得（`main` へのマージはしない）。
2. 起点は Phase 13 `7058105`、Phase 12 `b7cb0f6`、自発発話 `38d4ad5` の 3 ブランチをマージ済み。
3. 将来 `DISTILLED` を導入する場合は、`SpontaneousSpeechGateBridge.mode()` に明示的な開発者用モードを追加し、
   `Ai.java` の安定 system prefix と canonical JSON の共通化、実機評価・再蒸留・予算/同意ゲートの再確認を行ってから
   既定を変更する。`LEGACY` / `SHADOW` の既定不変条件を壊さないこと。
4. 他ブランチが `MuseOverlay.java` 等を変更した場合は本レポート §2.1 の競合予想ファイルを確認し、ゲート境界と
   highlight 処理の優先順位（feeling → embodied → legacy）を保持してマージする。
