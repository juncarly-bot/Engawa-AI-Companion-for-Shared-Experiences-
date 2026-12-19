# SHADOW_PRIVACY_REPORT — SHADOW 副作用ゼロ・数値ログ・プライバシー再監査

- **対象:** Phase 14 の SHADOW モード（`SpontaneousSpeechIntegration`）、数値ログ `ShadowEvaluationLog`、Stage 8 数値状態、および監査 `505e3eb` の PS-01/02/03。
- **前提:** `fix/privacy-audit-high3` は remote（84 ブランチ）・local worktree のいずれにも存在しない（確認済み）。したがって本報告は**現行コードの再監査と残存リスクの明記**であり、PS-01/02/03 の修正は行っていない。他ブランチは変更していない。
- **制約:** 有料 API 0、ネットワークなし。実機（Motorola edge 40）未検証。Android 15 エミュレーター（`emulator-5556`）で一部の実機相当動作を確認。

## 1. モード契約（LEGACY 既定・SHADOW はデバッグ開発者設定のみ・DISTILLED 到達不能）

| 項目 | 実装 | 検証 |
|---|---|---|
| 既定 | `SpontaneousSpeechIntegration.mode(Store)` は pref 未設定・null・不正値で `LEGACY` | `SpontaneousSpeechIntegrationTest.modeIsLegacyByDefaultShadowOnlyInDebugAndUnknownFailsClosed`、`Phase14DeviceTest` |
| `DISTILLED` 到達不能 | `resolveMode(raw, debugBuild)` は `shadow` のみ SHADOW、`distilled` や未知値は LEGACY。`setDeveloperMode` は SHADOW/LEGACY 以外を LEGACY に丸める | 同テスト、`Phase14DeviceTest.developerModeSwitch...`（debug ビルドでも `resolveMode("distilled", true)==LEGACY`） |
| release ビルド | `resolveMode(..., false)` は常に LEGACY。`setDeveloperMode` は `BuildConfig.DEBUG` でなければ false。`numericLogEnabled` も `BuildConfig.DEBUG` 必須 | 同テスト（JVM の debug 単体テストでは `resolveMode(..., false)` を直接検証） |
| 開発者設定の重複なし | `MainActivity.developerSettings()` は先頭で `if (!BuildConfig.DEBUG) return;`。自発発話ゲートは **SHADOW 切替ボタン 1 件**＋**数値ログ opt-in トグル 1 件**のみ。4e の boolean pref トグルは追加していない | ソース確認（`MainActivity.java:1067–1111`）、`BRANCH_RECONCILIATION.md` |
| 通常ユーザー設定 | 新規の通常設定・既定 ON の機能なし。Stage 8 の `optInCnn`/`optInHgb8` は product から `false` 固定（モデル非同梱） | `MuseOverlay.evaluate` / `Stage8RuntimePolicy`、`git diff` |

## 2. SHADOW の副作用ゼロ（既存判断・API・身体・記憶・OCC・予算・クールダウン不変）

- `MuseOverlay.evaluate()` は `SpontaneousSpeechIntegration.observe(...)` の戻り値（`Outcome`）を**破棄**する。`gate` / `dispatch` / `modelGate` / `resume` / `gate.consult()` の制御には一切使わない。LEGACY/SHADOW は既存 `CompanionPolicy.Gate` オブジェクトを置換・変更しない。
- SHADOW の `observe` は `SpontaneousSpeechGate.evaluate(features, SHADOW, legacyDecision)` を呼び、返す `Outcome.decision()` は常に legacy 決定（`shadowCalls` / `shadowAgree` / `shadowAvoidedApi` のみ加算）。`features == null` や例外時は推論・カウンタ移動なしで legacy 決定を返す。
- Stage 8 の計算は **SHADOW のときだけ** `MuseOverlay.evaluate()` で snapshot を取る（LEGACY では snapshot を計算しない）。`acoustic` / `words` / `vad` / screen change からの `Stage8GateSignalState` への記録は数値バッファのみで、LEGACY の出力・イベント・予算・UI を変更しない。バッファは `resetScene` / `onDestroy` / SEVERE snapshot でクリア。
- OCC は `CognitiveCompanion.appraisal().peek(nowMs)` の**読み取り専用減衰ビュー**のみ。`current(now)` は状態を進めるため使わない。`peek` が状態を変えないことは `SpontaneousSpeechIntegrationTest.featuresPropagateDecayedOccAppraisalReadOnly` で検証（呼び出し前後で `peek` の intensity/valence/arousal が不変）。
- SHADOW の身体反応: `SpontaneousEmbodiedBridge.deliver` / `deliverScheduled` / `deliverNaturally` はすべて `outcome.mode() == DISTILLED` を要求し、SHADOW/LEGACY を拒否（`SpontaneousSpeechIntegrationTest.shadowLegacyAndNonSilentOutcomesNeverDeliverToEmbodiedBody`、`EmbodiedReactionSchedulerTest.deliverNaturally...`）。SHADOW のヒントは診断用で `EmbodiedBody` に渡らない。
- API: `DeepSeekContextBridge.buildPlan` / `Ai` 呼び出しは SHADOW から行われない（`observe` 内に API 呼び出しなし、`MuseOverlay` の既存 API ゲート・`callBudget` は不変）。テスト・評価で有料 API 呼び出し **0 回**。
- 予算・クールダウン・記憶: `observe` は `CallBudget` を更新せず、記憶・台詞・イベントを書き込まない。数値ログのファイル書き込みだけが唯一の副作用で、失敗しても例外を外へ出さず戻り値 `false`。
- カウンタのセッション別リセット: `SpontaneousSpeechIntegration.resetSession()` → `SpontaneousSpeechGate.resetShadowCounters()`。`MuseOverlay.onCreate` / `onDestroy` / `setDeveloperMode` / `Store.clearAll` で呼ぶ。`onDestroy` では `Stage8GateSignalState.reset()`・`EmbodiedReactionScheduler.reset()`・`ShadowEvaluationLog.clearAll(dirFor)` も実行。
- 検証: `SpontaneousSpeechIntegrationTest`（14 件）、`SpontaneousSpeechGateContractTest`（5 件）、`EmbodiedReactionSchedulerTest`（9 件）、`Phase14LongRunTest`（72h 仮想で SHADOW 51,840 回、legacy 決定不変・カウンタ整合）、`Phase14DeviceTest.shadowModeWiresObserveAndNumericLogWhileLegacyStaysInert`（実 Store/SharedPreferences で legacy Gate の salience/reasons 不変、SHADOW ログ 1 行、LEGACY では 0 行・カウンタ 0 を確認）。

## 3. SHADOW 数値ログ（`engawa-shadow-v1`, minimal）

| 契約 | 実装 | 根拠・テスト |
|---|---|---|
| 保存場所 | アプリ内部 `Context.getFilesDir()/shadow-eval/shadow_events.jsonl`（外部・world-readable・SDK 共有なし） | `ShadowEvaluationLog.dirFor`、`Phase14DeviceTest`（canonical path が filesDir 配下） |
| 形式 | 1 行 1 JSON、UTF-8、**17 キーのみ**（`schema_version`, `gate_mode`, `session_id`, `seq`, `t_bucket_5s`, `activity_coarse`, `legacy_decision`, `distilled_decision`, `legacy_call_api`, `distilled_call_api`, `avoided_api`, `distilled_hint`, `guard_triggered`, `reason_category`, `confidence_bin`, `feature_presence_bits`, `diagnostic_capture_level`）。`additionalProperties` なし。`features_q`（extended）は書かない | `ShadowEvaluationLogTest` が公式スキーマと同じ allowlist/型/列挙/意味整合を全行検証。`shadow_spec_validate.py` でサンプル 5 行 `invalid=0` |
| 禁止データ | 生画面・OCR・ASR/会話本文・音声・画像・認証情報・アプリ/パッケージ名・URL・作品名・自由記述・壁時計/uptime 絶対時刻なし。`session_id` はランダム 16 hex、`seq` はセッション内、`t_bucket_5s` はセッション開始からの 5 秒バケット、`activity_coarse` は `video/game/reading/idle/unknown` のみ（未知文字列は `unknown` に正規化） | `ShadowEvaluationLog.append` の列挙ホワイトリストと `String.format` 固定テンプレート。テストでパッケージ名様文字列・`本人確認`・`123456`・`user@example.com` 等が行に現れないことを確認 |
| 理由カテゴリ | `shadow:` 接頭辞を除いた蒸留理由コード（14 種）。未知は `legacy_mode` に丸める | `ShadowEvaluationLogTest.eventsMatch...`、`REASONS` 集合 |
| 信頼度 | `confidence_bin = clamp(round(max(probs)*10), 0, 10)` | 同上 |
| 特徴グループ | `feature_presence_bits`: bit0 Stage8 visual source 非 none、bit1 audio_available、bit2 Phase13 OCC Reading、bit3 Situation、bit4 safety/budget。数値のみ | `SpontaneousSpeechIntegration.featurePresenceBits`、`Stage8GateSignalStateTest.ut11...` |
| 上限 | 2,000 件 / 1 MiB。超過時は最古を 100 件バッチで削除（常に上限以下）。メモリ内ミラーを持ち O(1) 追記、トリム時のみ全書き換え（一時ファイル + atomic move、未対応時は replace） | `ShadowEvaluationLogTest.ringBuffer...`（2,200 回追記→2,000 行・1 MiB 以下・seq 連続）、`Phase14DeviceTest`（2,100 回→2,000 行、最終 seq 2099） |
| 保持期間 | 最大 7 日。コンストラクタと各 append 前に `lastModified` が 7 日超ならファイル削除 | `ShadowEvaluationLogTest.sevenDayRetention...`（境界 7 日ちょうどは保持、7 日+1 ms で削除） |
| 消去 | 開発者設定でモード OFF / 数値ログ OFF、`observe`（同意）OFF、`onDestroy`（停止）、`Store.clearAll`（全削除）で消去（`resetScene` では消去しない）。`ShadowEvaluationLog.clear()` はファイル削除と `session_id` 再生成・seq 0。外部削除後の古いライターはキャッシュを再利用しない | `ShadowEvaluationLogTest.clearResetSession...`、`Phase14DeviceTest.developerModeSwitch...`（`setDeveloperMode`・`Store.clearAll` でファイル消去・カウンタ 0・epoch 増加）、`MainActivity` の `observe` OFF / 数値ログ OFF ハンドラで `ShadowEvaluationLog.clearAll` |
| オプトイン | `PREF_ENABLED="spontaneousSpeechGateNumericLog"`、既定 false。`BuildConfig.DEBUG && mode==SHADOW && pref` のときだけ有効（`ShadowEvaluationLog.enabled` / `SpontaneousSpeechIntegration.numericLogEnabled`）。通常設定には非表示 | `ShadowEvaluationLogTest.enabledOnlyForDebugShadowAndExplicitOptIn`、`MainActivity.developerSettings`（debug ページ） |
| 自動送信 | なし（アップロードコードなし） | ソース確認、ネットワーク呼び出しなし |
| 例外耐性 | I/O・JSON 失敗は `false` を返して飲み込み、製品経路に影響させない | `ShadowEvaluationLog.append` の catch、`SpontaneousSpeechIntegration.observe` の catch |

### 3.1 プライバシー上の限定・注意

1. **保持期間はファイル単位の `lastModified` 判定**。スキーマが壁時計時刻を禁止しているためレコード単位の絶対時刻を持たない。通常は停止で消去されるが、プロセス強制終了などで残ったファイルは最後の追記から 7 日超で起動時/追記前に一括削除される（7 日以内の古いレコードが個別に落ちるわけではない）。要件上は「起動時/新規レコード追加時に期限切れを削除」を満たすが、レコード単位 TTL ではない点を残課題として明記する。
2. **ASR テキストの一時利用:** `MuseOverlay.words()` は `Rules.confidential(result.text())` に該当する場合にテキストを空へ置換した後で `Stage8GateSignalState.recordAsrDialogue` に渡す。`recordAsrDialogue` 自体もテキストを保持せず、非空白・非機密の判定結果（boolean）と時刻だけを保持する。SHADOW ログ・Stage8 状態に本文は残らない。ただし `Rules.confidential` がキーワード限定である問題（PS-01）は別途残存する（§5）。
3. **`activity_coarse` は列挙のみ**。元のアプリ名・作品名・ウィンドウタイトルは `SpontaneousSpeechIntegration.activityCoarse` で `video/game/reading/idle/unknown` に写像され、未知は `unknown`。
4. **`MuseOverlay` の開発者画面は debug 限定**。release ビルドでは `developerSettings()` が即 return し、prefs が仮に `shadow` でも `resolveMode(..., BuildConfig.DEBUG=false)` が LEGACY を返す。

## 4. 検証結果（Phase 14）

- JVM: `ShadowEvaluationLogTest` **7/7 成功**、`SpontaneousSpeechIntegrationTest` **14/14 成功**、`Stage8GateSignalStateTest` **15/15 成功**（UT-11 含む）、全体 **623/623 成功**（119 クラス、失敗 0・エラー 0・スキップ 0）。
- Python 公式検証器: `python spontaneous-speech-gate/evaluation/shadow_spec_validate.py engawa/app/build/phase14/shadow_sample.jsonl` → `{"total": 5, "invalid": 0, "errors": []}`（サンプルは Java の `ShadowEvaluationLog` が実際に生成した JSONL）。
- Android 15 エミュレーター（`emulator-5556`、AVD `MuseCI10`、他セッションの instrumentation/アプリプロセスなしを確認して使用）: `Phase14DeviceTest` **3/3 成功**（SHADOW ログの実ファイル・2,000 件上限・`Store.clearAll`/`setDeveloperMode` 消去・`observe` 配線）、既存回帰サブセット **21/21 成功**（`ConsentDeviceTest`, `StoreTest`, `Phase13CognitiveCompanionDeviceTest`, `Phase12PersonalCompanionDeviceTest`, `ActivityTest`, `PerceptionTest`, `Phase10MemoryDeviceTest`, `Phase11MemoryStage2DeviceTest`）。計 24 テスト。
- 72 時間仮想テスト: SHADOW 評価 51,840 回・リセット 17 回・全ての legacy 決定不変・例外なし。ログへの影響は数値ファイルのみ。
- 有料 API 呼び出し 0 回。実機での動作・電池・長時間連続は未検証。

## 5. プライバシー監査 PS-01 / PS-02 / PS-03 の再監査（現行コード・未修正）

監査基準: `research/continuous-independent-audit/PRIVACY_AUDIT.md`（`505e3eb`）。以下は現行ブランチのコードを直接確認した結果で、**3 件とも未修正の High リスクとして残存**する。Phase 14 の SHADOW / Stage 8 変更はこれらを悪化させないが、解消もしていない。

### PS-01（High・残存）— `Rules.confidential()` がキーワード依存で、生の PII を見逃す

- **現行コード:** `engawa/app/src/main/java/dev/muse/plus/Rules.java:103–108` の `PRIVATE` 正規表現は「パスワード」「認証コード」「カード番号」「password」「credit card number」「2fa code」「totp」等の**キーワード**のみ。`Rules.confidential("4111 1111 1111 1111")` / `"090-1234-5678"` / `"contact@example.com"` / 裸の OTP は false になる（`505e3eb` の probe P1 で再現、現行も同一実装）。
- **影響経路:** `MuseOverlay` の画面観測・`AutonomyHost`・`Store.add` の自動記憶・`Ai.online()`（`Ai.java:152` 付近で `context_data` に `request.memory` を無加工で格納）。`DeepSeekContextBridge` には PII リダクション（カード/メール/電話等）があるが、**production の main ソースからは呼ばれていない**（`SpontaneousSpeechIntegrationTest` / `DeepSeekContextBridgeContractTest` 等のテストのみ）。`ShareContext` が ON のとき、キーワードなしの PII が観測・記憶・クラウド API に到達し得る。関連して PS-06（チャット/ユーザー入力/インポート記憶のプロンプト時リダクションなし）も未修正。
- **Phase 14 の扱い:** `SHADOW 数値ログ` は本文を一切保存しない。`Stage8GateSignalState.recordAsrDialogue` はテキストを保存せず boolean/時刻のみ。DeepSeekContextBridge のリダクションは canonical JSON 用であり、**全経路が安全である根拠にはしない**。
- **推奨修正（未実施）:** Luhn 検証付き PAN・メール・電話・MyNumber 様数字・裸の OTP/認証コード検出をキーワードと併用し、観測/保存/API 送信前の各経路でサニタイズ。プロンプト組み立て時の履歴リダクション。合成回帰ベクタを追加。

### PS-02（High・残存）— 全削除/作品削除の episodic DB 消去が非同期で、プロセス kill により復活し得る

- **現行コード:** `Store.clearAll()`（`Store.java:406–427`）は `MemorySink sink = memorySink; if (sink != null) sink.onCleared();` を呼ぶだけ。`CompanionMemory` の `onCleared()` は `worker.execute(CompanionMemory.this::eraseAllInternal)`（`CompanionMemory.java:61`）で非同期実行。`eraseAllInternal()` は `ensureEngine()` の後 `eng.eraseAll()`（`CompanionMemory.java:318–330`）。再起動時 `ensureEngine()` は既存の `episodic-memory.db` を読み込み、`LegacyMemoryMigrator.migrate(...)` を実行するが、`LegacyMemoryMigrator` は `entryId > upto` の行を挿入するだけで、Store に存在しない古い episodic 行を削除・照合しない（`LegacyMemoryMigrator.java:86–115`）。
- **影響:** 全削除または作品削除の直後、worker が走る前にプロセスが kill されると、削除したはずの記憶・PII が `episodic-memory.db` に残り、次回起動の recall で復活し得る（`505e3eb` の probe P2 で再現）。Phase 14 はこの経路を変更していない。SHADOW ログの消去は別物で、この問題を軽減しない。
- **推奨修正（未実施）:** 消去完了を待てる同期/トランザクション化または起動時照合（Store と episodic DB の差分削除、wipe マーカー）。Robolectric 回帰テスト追加。

### PS-03（High・残存）— 全削除後の遅延 `saveNarrative` が `work:*` / `bond` / `predictions` を再作成し得る

- **現行コード:** `MuseOverlay.saveNarrative`（`MuseOverlay.java:316–320`）は `if (narrative != null && narrative.dirty()) narrative.save();` の後に `EventTimeline.get(this).flush()`・`worldModel.flush()` を呼ぶが、**`store.clearEpoch()` や `ownsState` のガードがない**。`NarrativeMemory.save()`（`NarrativeMemory.java:799–804`）は `store.write("work:" + current.key, ...)`・`store.write("bond", ...)`・`store.write("predictions", ...)` を無条件に実行する。`NarrativeMemory.clearAll()`（`NarrativeMemory.java:859–874`）は存在するが、`Store.clearAll()` からも `MuseOverlay` からも full wipe 時に呼ばれていない（overlay の in-memory `narrative` は残る）。
- **wipe ウィンドウ:** `MainActivity.confirmDelete()`（`MainActivity.java:2052–2059`）は `stopAll()` の後 `try { Keys.clear(); CharacterPack.clear(this); store.clearAll(); LifeHost.reset(); home(); } catch ...` を実行する。`stopAll()` の `stopService` は非同期なので、`onDestroy()` が走る前に `ACTION_SCREEN_OFF` レシーバ・30 秒遅延 `saveNarrative`・`refreshSettings()` 等のコールバックが動き得る。`onDestroy()` は `ownsState` で自らの保存を抑止するようになったが（`MuseOverlay.java:3269–3294`）、それ以前のウィンドウは未保護。
- **影響:** 全削除直後にユーザーが削除した作品・関係プロフィール（work/bond/predictions）が narrative テーブルへ再作成され得る（`505e3eb` の probe P3 で再現）。関連する PS-04（`confirmDelete` の単一 try で `Keys.clear()`/`CharacterPack.clear()` が失敗すると `store.clearAll()` に到達しない・非同期停止）と PS-07（同ウィンドウの `saveLife`/`saveWellbeing`/timeline prefs 再書き込み）も現行コードで残存。
- **推奨修正（未実施）:** `MuseOverlay.saveNarrative` / 各保存コールバックに `clearEpoch`/`ownsState` ガードを追加し、wipe 前に main コールバック削除・receiver 解除・in-memory `NarrativeMemory.clearAll()` を同期実行。`confirmDelete` を独立 try/catch の段階処理にし、DB/narrative 消去を最優先で保証する。

### 5.1 残存リスク一覧（Phase 14 完了時点）

| ID | 深刻度 | 状態 | Phase 14 への影響 |
|---|---|---|---|
| PS-01 | High | **残存（未修正）** | SHADOW ログ・Stage 8 状態は本文非保存で安全側だが、既存の観測/記憶/API 経路の生 PII リスクは残る。DeepSeekContextBridge は未使用のため全経路安全とは言えない。 |
| PS-02 | High | **残存（未修正）** | 全削除・作品削除の episodic 非同期消去。SHADOW ログの消去とは独立。 |
| PS-03 | High | **残存（未修正）** | wipe ウィンドウの `saveNarrative` 復活。`onDestroy` の `ownsState` ガードは部分的緩和のみ。 |
| PS-04 | Medium | 残存（参考） | `confirmDelete` の順序・例外処理。 |
| PS-07 | Low | 残存（参考） | 同ウィンドウの pref/timeline 書き込み。 |

- `fix/privacy-audit-high3` が存在しないため、Phase 14 では上記を**修正せず**、本報告と `PHASE14_INTEGRATION_REPORT.md` に残存リスクとして明記した。修正は別ブランチ・別承認で行う必要がある。
