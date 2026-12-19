# PHASE13_SPEECH_GATE_INTEGRATION_REPORT.md — Embodied × Cognitive × Spontaneous Speech Gate

- **作業ブランチ:** `integration/phase13-embodied-speech-gate-2`（独立性確保のため。下記「ブランチ衝突」参照）
- **基点コミット:** `63a01f9`（`0adced1` = Phase 12 embodied `b7cb0f6` × Phase 13 cognitive `7058105` の統合、`38d4ad5` = spontaneous-speech-policy-distillation の統合済みマージコミット）
- **統合対象:** `feature/phase12-personal-companion` (`b7cb0f6`) / `feature/phase13-cognitive-companion` (`7058105`) / `feature/spontaneous-speech-policy-distillation` (`38d4ad5`, 蒸留本体 `d7722e3`)
- **変更範囲:** `engawa/app/src/main/java/dev/engawa/policy/`（新規 3 ファイル）、`engawa/app/src/main/java/dev/muse/plus/`（新規 2 ファイル + `MuseOverlay.java` / `MainActivity.java` / `OccAppraisal.java` の最小接続）、`app/src/test`、本レポート。素材・デザイン・`main`・他ブランチ・研究ラボ・`spontaneous-speech-gate/` の研究物は未変更。
- **コスト:** 有料 API 呼び出し **0 回 / $0**、ネットワーク呼び出しなし、GPU 学習なし、新規個人データなし。

## 1. 実装内容

### 1.1 モードと既定値（新規フラグは既定 OFF）

- `SpontaneousSpeechIntegration.resolveMode(raw, debugBuild)` / `mode(Store)`:
  - 既定は **`LEGACY`**（`spontaneousSpeechGateMode` 未設定、空、未知値、`DISTILLED` 指定のすべて）。
  - **`SHADOW`** は debug ビルドの開発者設定からのみ到達可能（`setDeveloperMode` は `BuildConfig.DEBUG` が false なら書き込みを拒否）。
  - release ビルドでは pref が `shadow` でも `resolveMode(..., false)` が `LEGACY` を返し fail-closed。
- `MainActivity.developerSettings()`（debug ビルド限定ページ）に「自発発話ゲート（実験）: 従来（LEGACY）/ 併記比較（SHADOW）」トグルと `calls/agree/avoidedApi` 数値表示を追加。通常ユーザー向け設定には追加していない。
- `MuseOverlay.debugReport()` に `自発発話ゲート <mode> calls=.. agree=.. avoidedApi=..` を追加（数値のみ）。

### 1.2 ゲート接続（既存挙動を変えない）

- `MuseOverlay.evaluate()` の `CompanionPolicy.dispatchGate` 呼び出し直前に `callBudget.allow` / `callBudget.quiet` を 1 回だけ評価してローカル変数に固定し、`CompanionPolicy.dispatchGate(...)` → `deviceOnly(...)` → 再開上書き、で確定した最終 `gate`（`CompanionPolicy.Gate`）の直後・`gate.consult()` 分岐の直前で `SpontaneousSpeechIntegration.observe(...)` を呼ぶ。
  - **SHADOW の `legacyDecision` は最終 `gate`**（実際に API 呼び出し/端末内判断へ進む値）を 3 値語彙へ写像したもの。`dispatch` / `modelGate` / `gate` / 再開処理 / 以降の判断・発話・身体表現は一切書き換えない。
  - `LEGACY` では追加の特徴量計算もモデル推論も行わず、返り値（診断用 `Outcome`）は捨てる。カウンタも動かさない。
  - SHADOW は `SpontaneousSpeechGate.evaluate(features, SHADOW, legacyDecision)` を呼び、`shadowCalls` / `shadowAgree` / `shadowAvoidedApi` の数値カウンタのみ更新する。返り値の `Outcome` は診断専用でパイプラインへ戻さない。
  - 観測は例外をすべて握って fail-closed（既存 `gate` は既に確定済み）。`features == null` / 例外時もカウンタを動かさずレガシー判断を返す。
- 共有イベント `SYNC` ではなく、既存の `CompanionPolicy` 経路（`autonomous()` ではないレガシー経路）のみに接続。v3 自律エンジン経路は不変更。

### 1.3 特徴量マッピング（テキスト・生データ非使用）

`SpontaneousSpeechIntegration.features(...)` は端末内の数値・センサ利用可否のみから 22 特徴量を `[0,1]` にクランプして生成する（画面/OCR/記憶/文字起こし/パッケージ名/認証情報は読まない）:

| 特徴量 | 実装上の入力 |
|---|---|
| `visual_event_score` | `Situation.importance / 100` |
| `scene_transition` | `Situation.novelty / 100`、fresh に `SCENE_CHANGE`/`TEXT_CHANGE`/`APP_ENTER` があれば `1.0` |
| `audio_cue_conf` / `audio_available` | fresh の音声イベント最大 confidence / fresh 音声イベントまたはセンサ「再生音」「再生音の認識」「マイク」が `利用可` |
| `media_dialogue` | `Situation.mediaDialogue()` |
| `occ_*` 7 項目 | `CognitiveCompanion` がある場合のみ `OccAppraisal.peek(now)` の減衰済み読み取り（**状態を進めない読み取り専用**、`OccAppraisal.java` に追加）。無い場合は 0（捏造しない） |
| `user_speaking` / `tense_scene` | `Situation.userSpeaking()` / `Situation.tense()` |
| `activity_video/game/reading` | 活動文字列 `"動画"` / `"ゲーム"` / `"読書"` の one-hot |
| `recency_norm` | 前回の発話（`ContextEngine.spoke` の `sinceUtterance`）からの経過 / 90 秒。未発話は `1.0` |
| `utterance_load_10m` | `recentUtterances / 8` |
| `embodied_ready` | `embodiedEnabled && (engine == null || !stopped && !paused && !hot)` |
| `evidence_duplicate` | fresh に意味のあるイベントが無ければ `1` |
| `budget_ok` | 予算あり かつ quiet cache なし かつ `preferSilent` なし → `0.85`、それ以外 → `0.05`（ガード閾値 `<0.15`） |

### 1.4 `SILENT_EMBODIED` ヒント → 既存 `EmbodiedBody`

- `SpontaneousEmbodiedBridge` を追加。**新規アセットなし**、既存カタログ ID のみ:
  - `ATTENTIVE_TENSE` → `tense`
  - `NOD_LISTENING` → `nod`
  - `QUIET_EMPATHY` → `emotional_silence`
  - `SURPRISE_GLANCE` → `surprise`
  - `NONE` / `COOLDOWN_PRESENCE` → マップなし（既存の汎用待機・注意経路に任せる）
- `deliver(...)` は **`Outcome.mode() == DISTILLED` かつ `SILENT_EMBODIED`** の場合のみ `EmbodiedBody.Event`（kind=`flash`, observed=`false`, opaque evidence id `speech-gate:<HINT>:<4秒バケット>`）を投入する。`LEGACY` / `SHADOW` の診断用 `Outcome` は、たとえ `decision == SILENT_EMBODIED` でも **拒否** する（SHADOW が身体表現を変えないことを保証）。現在の本番経路は LEGACY/SHADOW のみのため `deliver` は製品パイプラインからは呼ばれない（設計・テスト済みの将来 opt-in 接続点）。

### 1.5 `DeepSeekContextBridge` と `Ai.java` `deepseek-flash` 契約

- `SpontaneousSpeechGate.java` / `SpontaneousSpeechGateWeights.java` / `DeepSeekContextBridge.java` は `spontaneous-speech-gate/android/` の 3 ファイルを **バイト一致でそのまま再利用**（パッケージ `dev.engawa.policy`、外部依存ゼロ、627 float パラメータ埋め込み）。
- `DeepSeekContextBridge` は `IGNORE` / `SILENT_EMBODIED` で `RequestPlan` を API 非呼び出し（`shouldCallDeepSeek=false`, `route=NONE`, 空 payload/prefix）にし、`SPEAK` のみ FAST（20 s / 64 tokens）または DELIBERATE（40 s / 120 tokens）の canonical JSON を組み立てる。
- 検証した `Ai.java` / `DeepSeekProtocol.java` 契約:
  - `DeepSeekProtocol.request("deepseek-flash", system, payload, "", false, false)` は `messages[0]`（system）に不変プレフィックス、`messages[1]`（user）に canonical JSON をそのまま入れ、`thinking=disabled`・`response_format=json_object`・既定 `max_tokens=550` とする。ブリッジのトークン上限 64/120 はこの既定内。
  - `Ai.java` は deliberate 時 40 s、それ以外 20 s の read timeout を使う。ブリッジの DELIBERATE/FAST の 40,000/20,000 ms と一致。
  - システムプロンプトは `STABLE_SYSTEM_PREFIX` 定数で、呼び出し間・FAST/DELIBERATE 間でバイト一致（タイムスタンプ・可変カウンタなし）。canonical JSON は固定キー順 `mode,reason,act,ev,emo,int,nar,mem` の 1 行・決定論的・PII 除去済み。
  - 本ブリッジはまだ `Ai.java` の実送信経路へは接続していない（既存 `Ai` のプロンプト・API 呼び出しは不変更）。契約検証と将来接続用の計画クラスとして同梱。

## 2. 検証結果（すべて CPU / JVM、実測）

### 2.1 JVM テスト

- **全 JVM ユニットテスト: 579 / 579 成功、失敗 0、エラー 0、スキップ 0（113 スイート）**
  - ベースライン 559（Phase 12/13 統合済み）+ 新規 20 = 579。既存テストは 1 件も削除・緩和していない。
  - 実行: `gradlew.bat --offline testDebugUnitTest` → `BUILD SUCCESSFUL in 1m 53s`
- 新規テスト内訳（20 件、全成功）:
  - `dev.engawa.policy.SpontaneousSpeechGateContractTest` **5/5**
    - Python 蒸留出力との数値パリティ: **32/32 ベクトルでラベル一致**、`max |p_java - p_py| = 0.0000036`（≤1e-4）
    - 安全不変条件（user_speaking 中 SPEAK 禁止、重複証拠 IGNORE、予算枯渇 SILENT_EMBODIED、緊迫クライマックス SILENT_EMBODIED/ATTENTIVE_TENSE）
    - `LEGACY`: 推論なし・カウンタ不変・レガシー判断返却
    - `SHADOW`: レガシー判断を返しつつ `shadowCalls/shadowAgree/shadowAvoidedApi` のみ増加
    - 24 時間仮想ベンチマーク（17,280 イベント / 5 秒間隔、決定論 seed）: 安全違反 0
  - `dev.engawa.policy.DeepSeekContextBridgeContractTest` **4/4**
    - `IGNORE`/`SILENT_EMBODIED` が API 計画・payload を一切作らない
    - FAST/DELIBERATE のルート・timeout・token 上限・不変システムプレフィックス・固定順 compact canonical JSON
    - カード / 電話 / OTP / メールアドレスの redaction、改行・引用符の安全化、記憶 2 件上限、長さ上限
    - null コンテキストでも有効な JSON、null outcome は非 API
  - `dev.muse.plus.SpontaneousSpeechIntegrationTest` **11/11**
    - モード解決（既定 LEGACY、debug のみ SHADOW、`DISTILLED`/未知値/release は LEGACY へ fail-closed）
    - レガシー `Gate` → 3 値語彙写像
    - 特徴量の数値マッピング・`[0,1]` クランプ・budget/quiet/preferSilent 行列・欠損データ・OCC 読み取り専用性・実 `ContextEngine` スナップショットからの導出
    - LEGACY 非推論、SHADOW カウンタのみ増加・レガシー `Gate` 不変、機能欠損時 fail-closed
    - 4 ヒント → 既存 `EmbodiedBody` カタログ ID（`EmbodiedBody.catalog()` と `AutonomyPersona.ALL_ANIMATIONS` に存在）と Mode.B / HYBRID での実配信、`SHADOW`/`LEGACY`/`SPEAK`/`IGNORE`/未マップの拒否
    - `DeepSeekProtocol.request("deepseek-flash", ...)` と突き合わせた canonical JSON・prefix-cache・timeout・PII 除去の一致

### 2.2 ビルド・lint・APK

- `lintDebug`: **0 errors / 40 warnings**（ベースラインと同数、新規警告なし）
- `assembleDebug` / `assembleDebugAndroidTest` / `compileReleaseJavaWithJavac`: **成功**
- debug APK: `engawa/app/build/outputs/apk/debug/app-debug.apk`
  - サイズ **108,837,765 bytes**（統合前 `7058105` 検証時 108,755,845 bytes から **+81,920 bytes**、約 0.075%）
  - SHA-256: `2F97B6D62732235804A845BE31FE27C2F0CB89918C4960C75C20C956CBD959A1`
- 新規 main ソース合計 43,026 bytes（そのうち研究ブランチからバイト一致再利用 25,971 bytes、アプリ接続コード 17,055 bytes）。新規アセット・ネイティブライブラリ・Gradle 依存なし。

### 2.3 性能・評価値（合成データ / 仮想ベンチマークのみ）

- 蒸留ゲート（source branch 由来・今回同一コード）:
  - Python↔Java パリティ 32/32、最大確率誤差 0.0000036
  - 今回の JVM 24h 仮想ベンチマーク実測: **p50 = 0.90 µs / p95 = 3.90 µs / p99 = 9.20 µs**、**legacy API 12,178 → distilled 2,051（83.2% 削減）**、`SILENT_EMBODIED` 12,801、`IGNORE` 2,428、安全違反 0
  - 参考: source branch README の別 JVM 実行値は p50 1.40 / p95 4.70 / p99 11.70 µs。いずれも JVM JIT を含む仮想値で、実機 CPU 値ではない。
  - パラメータ数 627 float32（2,508 bytes）; 1 回の推論で 22 特徴量ベクトル + 24 隠れ + 3 出力の小さな一時配列のみ。スレッド追加・常駐キャッシュなし。
- **注意（合成 vs 実データ）:** 上記 9682 Macro-F1 等の蒸留評価・24h ベンチマークはすべて合成 teacher データ / 仮想イベント列に対する結果であり、実ユーザーデータや実機センサでの精度・レイテンシ・API 削減率ではない。今回、実データ評価は追加していない。SHADOW の実測カウンタは本番の近似特徴量マッピングに依存するため、オフライン評価値と直接比較できない。

## 3. 残課題・既知の制約

1. **ブランチ名衝突（重要）:** 指定名 `integration/phase13-embodied-speech-gate` は別セッションの worktree `C:\Users\junca\AppData\Local\Temp\opencode\phase13-integration` がチェックアウト中で、こちらから変更禁止のため、独立 worktree `phase13-speech-2` 上の `integration/phase13-embodied-speech-gate-2` として実装・コミットした。統合先ブランチへは下記手順で合流させる必要がある。
2. `DISTILLED` は意図的に設定から到達不能（既定 LEGACY / debug SHADOW のみ）。実機 A/B でカウンタ評価が完了するまで本番有効化しない。
3. `SpontaneousEmbodiedBridge.deliver` は製品パイプライン未接続（設計・テストのみ）。DISTILLED を導入する際に `MuseOverlay` の無言反応経路へ opt-in で接続する必要がある。
4. `evidence_duplicate` / `budget_ok` / `audio_available` / `scene_transition` / `visual_event_score` は学習時の合成特徴量に対する端末内近似であり、実データでのキャリブレーション前。特に `quietCached` と `preferSilent` を `budget_ok` に折り込む判断は実機ログで検証が必要。
5. `DeepSeekContextBridge` は `Ai.java` の実リクエスト経路に未接続。FAST/DELIBERATE のトークン上限（64/120）を適用する場合は `DeepSeekProtocol.request` の既定 `max_tokens`（550）を上書きする配線が別途必要。
6. `setDeveloperMode` / `mode(Store)` の `SharedPreferences` 実書き込み・UI トグル表示は JVM テスト対象外（`resolveMode` の純関数のみ検証）。実機/エミュレータでの確認が必要。
7. 共有エミュレータ `emulator-5556` は別セッションと競合し得るため、今回 `connectedAndroidTest` は実行していない（**未実行**）。`assembleDebugAndroidTest` のコンパイルのみ確認済み。
8. 実機での CPU / PSS / バッテリー / 発熱 / APK サイズ（release）は未計測。`MainActivity.diagnostics()` の PSS 表示と `debugReport()` で次段検証する。
9. 新規 OSS 依存はゼロ。研究ブランチ内の蒸留スクリプト・重み JSON・評価レポートは APK 非同梱。

## 4. 他ブランチとの統合手順（次セッション向け）

1. 別セッションの `phase13-integration` worktree の未コミット変更を確認・コミットまたは退避してから、`integration/phase13-embodied-speech-gate-2` を `integration/phase13-embodied-speech-gate` へ通常の merge / fast-forward で取り込む（force push 禁止、`main` 不変更）。両ブランチは同じ `63a01f9` を基点とする。
2. 想定コンフリクト箇所（他セッションが同じファイルを触っている場合）:
   - `engawa/app/src/main/java/dev/muse/plus/MuseOverlay.java`（`evaluate()` の gate ブロック周辺 2861–2878 と `debugReport()`）
   - `engawa/app/src/main/java/dev/muse/plus/MainActivity.java`（`developerSettings()` の実験カード末尾）
   - `engawa/app/src/main/java/dev/muse/plus/OccAppraisal.java`（`peek(long)` 追加箇所）
   - `engawa/app/src/main/java/dev/engawa/policy/*` と `engawa/app/src/test/resources/java_parity_vectors.json`（他セッションが同じ研究ブランチを取り込んでいる場合は同一内容の追加として重複解消）
3. マージ後に `gradlew.bat --offline testDebugUnitTest lintDebug assembleDebug assembleDebugAndroidTest` を再実行し、579 テスト以上・lint 0 errors を確認する。

## 5. 実機検証手順（次の A/B テスト）

1. `gradlew.bat --offline assembleDebug` で APK を作成し、Motorola edge 40 等の Android 15 実機へ `adb install -r app-debug.apk`（debug ビルドのみ開発者設定が現れる）。
2. アプリ起動 → 設定 → 開発者向け設定・デバッグ情報 → 「自発発話ゲート（実験）」を **LEGACY → SHADOW** に切り替える（画面にカウンタ表示）。通常設定・利用者データ削除・権限には影響しない。
3. 同一条件で LEGACY / SHADOW の 2 セッションを実施し、`AI の判断トレース` の `debugReport()` で `calls / agree / avoidedApi` を記録。**SHADOW は実 API 呼び出しを増やさず、判断・発話・身体表現が LEGACY と一致すること**を確認する。
4. `MainActivity.diagnostics()` の実使用 RAM（PSS）・空き RAM、`adb shell dumpsys meminfo` / `cpuinfo` / battery / thermal を LEGACY と SHADOW で比較。ログに例外がないことも確認。
5. 検証後は同トグルで LEGACY に戻す（またはアプリデータ削除で pref が消え既定 LEGACY に戻る）。
6. 実データで `shadowAgree` と `shadowAvoidedApi` を評価するまで DISTILLED は有効化しない。有効化する場合は別フラグ・別レビュー・`SpontaneousEmbodiedBridge` の opt-in 配線を追加する。

## 6. OSS 採用・不採用とライセンス上の注意

- **直接再利用（同一リポジトリ内）:** `SpontaneousSpeechGate.java` / `SpontaneousSpeechGateWeights.java` / `DeepSeekContextBridge.java` を `spontaneous-speech-gate/android/` からバイト一致で Android ソースへ配置。純 Java 17・依存ゼロ・JNI なし・minSdk 34 互換。学習済み 627 float パラメータは 2,508 bytes の静的定数で追加ランタイム不要（TFLite/ONNX 等の新規依存なし）。APK 増加は debug で +81,920 bytes。保守は 3 ファイル + パリティ固定テストで完結。
- **今回の再実装（新規コード）:** `SpontaneousSpeechIntegration.java`（モード解決・特徴量写像・SHADOW カウンタ接続）と `SpontaneousEmbodiedBridge.java`（既存 ID へのヒント写像・配信ガード）のみ。外部アルゴリズムの再実装ではなくアプリ内グルー。
- **設計参考・非同梱:** `distill.py` / `teacher_dataset.py` / `weights.json` / `eval_report.json` / `stress_eval.py` などの研究物は参考・再現用として `spontaneous-speech-gate/` に残し、APK には含めない。新規に外部 OSS モデル・ライブラリは採用していない（不採用候補の新規評価なし）。
- **ライセンス注意:** 追加コードはリポジトリの既存配布条件に従う。`THIRD_PARTY_NOTICES.md` にある既存の第三者表示（TFLite 等）は不変更。キャラクター画像・音声・フォント等の素材は一切追加・変更していない。蒸留重みは合成 teacher データから生成された数値定数で、個人データ・外部データセット・外部モデル重みの再配布は含まない。実機配布時はリポジトリ全体の `RIGHTS_AND_DISTRIBUTION.md` / `ASSET_LICENSE.md` の条件を再確認すること。
