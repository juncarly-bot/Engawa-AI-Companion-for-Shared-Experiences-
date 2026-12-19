# Phase 10 Android 統合レポート：研究統合・品質修正・実行時最適化・E2E 検証

- **ブランチ:** `feature/phase10-integrated-companion`（基準 `19bef4615dfadc61d0ce61494bfcbe2c0b885066` = Phase 9 最終）。
  `main` へのマージ・公開リリース・研究ブランチ全体のマージ・PC 連携（Issue #20）の統合は行っていない。
- **環境:** Windows 11、JDK 17、Gradle 8.10.2（オフライン）、Android SDK API 35 / build-tools 35.0.0、
  Android 15 x86_64 エミュレーター（新規 AVD `MuseCI10`、320×640、WHPX + SwiftShader）および GitHub Actions
  `ubuntu-latest`（Android 15 エミュレーター）。**実機（Motorola edge 40 / Android 14+）は未接続・未検証。**
- **金銭的コスト:** 有料 API 呼び出し **0 回・$0**（すべてオフライン計数モデル / モック / 端末内モデル）。

## 1. 参照研究と整合確認

| 研究 | 参照 SHA（すべて一致確認済み） | Phase 10 での扱い |
|---|---|---|
| Phase 9 認知 | `19bef4615dfadc61d0ce61494bfcbe2c0b885066` | 本ブランチの起点。Phase 1〜8 の修正・統合対象。 |
| Stage 7（multimodal） | `3c7b11402918d754f870baec31c1290b8d9d4330` | JudgementV4 Java 移植・HGB7 shadow・モデル採用ポリシー。 |
| エピソード記憶 | `49727d063c391e9380001a82e5bafce1df8152a2` | エンジン 23 クラス移植・AndroidSqliteStore・CompanionMemory。 |
| 人格・会話ラボ | `251edd1a928942f6fff548b300bd763f3b97bfb3` | ConversationGuard/PendingSpeechQueue/StanceLedger・プロンプト 8 モジュール+7 スキーマ。 |
| 実行時効率 | `73e3a1ca48a4cba62badb8ded468817397065175` | パッチ 01–05 を手動統合し個別フラグ化（14 フラグ）。 |
| 独立品質評価ラボ | `a355cb5321ef750ff6308ae713ed1261ac3fa669` | F-001〜F-018 修正、再実行（6 章）。 |
| 長編動画ティーチャー | `669436f50eaf28488fe5e989f98cbc404ee7902d` | CommonEvent/NarrativeEventProfile/EventTimeline を採用、モデル重みは研究試作。 |

参照研究リポジトリの作業ツリー・ブランチは変更していない（品質ラボ再実行はコピーで実施し、終了後に削除）。

## 2. 基準確認（Phase 9 最終状態）

- JVM 401 テスト成功、Android 15 CI 43 成功 / 0 失敗 / 6 スキップ（49 テスト）。
- 31 分共同鑑賞 trial（オフライン計数モデル）: 620 フレーム、`spoken=1`、`modelRequests=44–50`、API 0 回・$0。
- 検証済み APK: `Engawa-0.6.0-dev-bb00ac9-debug.apk`、107,651,388 bytes、SHA-256
  `66451802edc949947b415ffc966498522424dc78de2219a810faf601ab67b6c4`、v2 デバッグ署名。
- 既知の重大不具合 4 件（F-001 / F-002 / F-007 / Runtime F1）と品質ラボ指摘 F-003〜F-018 が未修正。

## 3. 実装・統合の段階（commit 順）

### 3.1 Phase 1 — 重大不具合 4 件と品質ラボ指摘の修正（`31b7473`）

- **F-001** AudioEchoGuard: 900 ms 発話ホールドの期限切れ、マイク損失時の古い状態クリア。
- **F-002** MemoryArchive: 永続化した単調増加 `next_id` で墓標との ID 衝突を解消（旧アーカイブ互換）。
- **F-007** プライバシー fail-closed: 常時拒否（パスワード管理/2FA/SMS/IME/システム）と
  ワイルドカード時拒否（金融/決済/証券/暗号資産/メール/政府）、`ScreenAccess` の IME 検出・`observe` ゲート・
  `privacyGeneration` によるキャッシュ無効化、`PlaybackService`/`MuseOverlay` の許可アプリ・機密テキスト防御、
  `Store.add` の自動機密書込み拒否。
- **Runtime F1**: 単一消費の `AudioPacing` を導入し、v3 自律 `evaluate()` で消費。`AdaptiveTurbo` が
  1.2 秒バーストに固定される問題を解消（`8363880` で定期キャプチャ経路も補完）。
- **F-003〜F-018**: NarrativeRecall 容量上限、勝敗判定の曖昧語・否定・字幕対策、HP/ボス警告の文脈条件、
  アニメーション一意 53 件（`clap` 追加）、ヒューリスティック推論の確定記憶禁止、カウンター制約と
  フォールバック走査、PersonaLines の口調漏れ、単一漢字検索（Han unigram）。
- 回帰テスト `Phase10RegressionTest` 14 件。詳細は `CRITICAL_BUG_FIXES.md`。

### 3.2 Phase 2 — 長期記憶統合（`105a24c`、`71587ab`、`c86d4e2`）

- `dev.engawa.episodic` 23 クラスを移植（デスクトップ用 JDBC を除き、フレームワーク SQLite の
  `AndroidSqliteStore` を新設）。
- `LegacyMemoryMigrator`（トランザクション、ロールバック、チェックポイント再開、`sourceRef` 保持）。
- `CompanionMemory`: 単一ワーカー、`Store` の増分ミラー、検索モード `legacy`（既定）/ `episodic` / `shadow`、
  関係サマリ、自発想起候補、削除整合性。
- 配線: `MuseOverlay`（文脈・自発想起・削除通知）、`ChatPanel`（関係サマリ・想起・ターン記録）、
  `MainActivity`（人物・思い出タブ・作品削除）、`AutonomyHost`、`Store.memoryArchive()` 実行時初期化。
- 詳細は `MEMORY_INTEGRATION_REPORT.md`。

### 3.3 Phase 3 — 人格・会話ガード統合（`f83b8e0`）

- `ConversationGuard` / `PendingSpeechQueue` / `StanceLedger` と `PersonalityLayer`。
- 実行時 v3 エンジンに `AutonomyHost` が既定で接続（個別フラグ `personalityLabBudgets` /
  `personalityLabPendingQueue` / `personalityLabSilence`）。`AutonomyEngine` 直接生成のパリティは不変。
- プロンプト 8 モジュール・7 スキーマをアセット同梱し、`PersonalityPromptAssembler` で `base_persona` を
  バイト 0 に固定。`Ai.java` の think/chat プロンプトと `maxTokens`、`ChatPanel` のチャットガード・関係サマリに接続。
- 詳細は `PERSONALITY_INTEGRATION_REPORT.md`。

### 3.4 Phase 4/5 — Stage 7・長編動画イベント（`aa70e5e`、`c86d4e2`）

- `JudgementV4` Java 移植と `JudgementV4Gate`（`judgementV4Mode`: 既定 `legacy` / `shadow` / `v4`）。
- `HgbScreenChangeModel`（40 件フィクスチャ一致、最大誤差 < 5e-4）と `Hgb7Shadow`
  （`hgb7Shadow` 既定 OFF の opt-in shadow、同一フレームで並行評価・数値のみ）。
- `CommonEvent` v1 厳格検証、`NarrativeEventProfile`（10 種クロスウォーク、因果・伏線・予測を `inferred` 強制）、
  `EventTimeline`（gzip JSONL 永続化、未来拒否、訂正・撤回、プロンプト重複除去・低信頼音響除外）。
- `Stage7ModelPolicy`: 制限重み（Conformer CC BY-NC、ReID MOT17、ゲーム HUD、YOLO）と静的 INT8 を非同梱・
  禁止登録。同梱は `frame_hgb_stage7_features_80.json` と README のみ（テストで強制）。
- 詳細は `STAGE7_INTEGRATION_REPORT.md`。

### 3.5 Phase 6 — 実行時効率研究の統合（`aab8a46`、`6091577`、`e0fd6e0`）

- `RuntimeFlags` 14 フラグで個別無効化可能:
  アクセシビリティ 250 ms 合流（`optA11yCoalescing`）、先端デバウンス（`optLeadEdgeDebounce`）、
  `AdaptiveTurbo` preview/commit 分離（`optTurboPreview`）、描画 cadence/dirty/caps と通知重複排除
  （`optRenderCadence` / `optNotificationDedupe`）、`RuntimeBudget`（`optThermalBudget`）、
  OCR 静的再利用（`optOcrReuse`）、画面バッファ再利用（`optScreenBufferReuse` **既定 OFF**）、
  音声ブロックプール（`optAudioBlockPool`）、VAD 無音ゲート（`optVadSilenceGate`）、
  音声エンジン 300 秒保持（`optAudioRetention`）、3 秒ポーリング + kick（`optPollKick`）、
  playbackSafe 1 秒キャッシュ（`optPlaybackSafeCache`）、画面 ON 即時再開（`optScreenOnImmediate`）。
- `RuntimeBudget`: FULL/LIGHT/MODERATE/SEVERE の 4 段階、60 秒回復ホールド、画面 OFF 即時 SEVERE・ON 即時復帰、
  描画上限（38/84/160 → 132/333/500、省電力時 400）、YAMNet 間隔 1000/1500/2000/2500/0 ms、
  ASR all/priority/off、観察一時停止は SEVERE のみ。
- OCR 再利用の判定を粗い格子/dHash からフル解像度の面積平均 32×18 輝度シグネチャへ修正（`6091577`）。
  キャプション変化（ALPHA→BETA）を粗い格子は検出できないが面積平均では最大 26/255 の差で検出できる。
- アクセシビリティ合流は窓内の異なるパッケージを順序どおり転送し、未許可の一時イベントで観察中シーンを
  破棄しないよう `stillOn` ガードを復元（`6091577`）。
- TFLite XNNPACK が x86_64 エミュレーター（WHPX）で SIGSEGV するため、`YamNet.interpreterOptions()` は
  エミュレーターのみ XNNPACK を無効化（実機は既定の高速化を維持）。`PlaybackTest` も同オプションを使用（`e0fd6e0`）。
- 詳細は `RUNTIME_OPTIMIZATION_REPORT.md`。**研究の「43% 削減」は処理・描画負荷の削減率であり、
  電池削減率としては報告しない（電池持続時間は実機未検証）。**

### 3.6 E2E ハードニング・Lint・CI 安定化（`c86d4e2`、`71587ab`、`28a58ee`、`8363880`、`10dacab`）

- 全削除・削除の整合性（世代/破棄ガード、プロセス内想起インデックス削除、削除作品名を含む行の抑止、
  v3 保留発話/候補からの除去）。
- v3 経路の物語想起・再登場・長期不在再開の配線、明示 WIN/LOSS の身体反応（`BodyPresence.tick(Inputs, Result)`）、
  静的結果の連続反復抑止、字幕内台詞を結果と誤認しない `PerceptionRules.outcome`、字幕発話と音声の矛盾検出、
  1 漢字検索の到達経路修正、lively 時の利用者発話中バブル保留。
- `MicInput`: プッシュ・トゥ・トーク押下中のみ短命に動くマイクプローブ。`RECORD_AUDIO` を明示確認し
  拒否時は no-op（fail-closed）。`PlaybackService` が `AudioEchoGuard` へマイク状態を渡し、`MuseOverlay` は
  発話・バブル表示前に `allowSpeechOutput()` を確認（再生音キャプチャ自体はマイク経路なし）。
- Lint 修正: `MissingPermission`（`MicInput`）とリソース ID 算術（オンボーディングのラジオ選択）。
- CI 安定化: 画面取得の一時失敗を 1.5 s / 4 s / 8 s の有界再試行、テスト待機のポーリング化
  （アサーション条件は不変）。v3 の定期キャプチャで `AudioPacing` を消費し `adaptiveMode` を更新（F1）。

## 4. 検証結果

### 4.1 テスト総数

| 区分 | 件数 | 結果 |
|---|---:|---|
| JVM ユニットテスト（93 スイート） | **471** | 成功 471 / 失敗 0 / エラー 0 |
| Android 15 エミュレーター端末テスト（PCM なし、全スイート・最終ビルド） | 56 | 成功 49 / スキップ 7 / 失敗 0（`Time: 233.167`）。追加テスト 2 クラス前は 54 テスト 48 成功 / 6 スキップ。CI `50446253905` も 49 成功 / 7 スキップ。 |
| 個別端末テスト（`Phase10LongHorizonDeviceTest` + `Phase10MemoryDeviceTest` + `Phase10PersonalityDeviceTest`） | 5 | 成功 5 |
| PCM/VAD/ASR モデル端末テスト（固定 SHA フィクスチャ） | 4 | 成功 4（`PlaybackTest` 2、`SileroVadDeviceTest` 1、`AsrRealDecodeDeviceTest` 1） |
| 実時間トライアル（15 / 31 / 61 分） | 3 | 成功 3（15 分は成功、31/61 分は §4.2） |
| 仮想 8 時間 / 30 日 / 365 日（JVM + 端末） | 4 | 成功 4 |

Phase 10 新規 JVM テスト: `Phase10RegressionTest`(14), `EpisodicEngineJVMTest`(11), `MemoryMigrationTest`(4),
`PersonalityGuardTest`(7), `Stage7JudgementHgbTest`(6), `TimelineProfileTest`(6), `Stage7AdoptionPolicyTest`(2),
`RuntimeOptimizationTest`(4), `Phase10E2ETest`(11), `Phase10CoViewingDiagnosticsTest`(1),
`Phase10LongHorizonTest`(3)。

### 4.2 実時間・仮想時間試験（要約）

- **15 分実時間トライアル**（`Phase10EndToEndTrialDeviceTest`、`Time: 900.596 s`、OK）:
  `frames=300 decisions=300 memoryWrites=15 memoryFailures=0 recallRuns=14 recallHits=53 timelineEvents=300
  timelineReloaded=300 adaptiveBurst=24 adaptiveNormal=66 adaptiveStatic=210 engineMeanMs=2.7659
  engineMaxMs=35.395 memoryMeanMs=15.432 recallMeanMs=2.562 actualApiCalls=0 actualCostUsd=0.0
  warmPssKb=37127 finalPssKb=39378 warmJavaKb=3364 finalJavaKb=4680 warmNativeKb=7079 finalNativeKb=7684`。
- **31 分実時間トライアル**（ローカル、`Time: 1,861.086 s`、OK）:
  `frames=620 decisions=620 memoryWrites=31 memoryFailures=0 recallRuns=30 recallHits=117 timelineEvents=620
  timelineReloaded=620 adaptiveBurst=48 adaptiveNormal=138 adaptiveStatic=434 engineMeanMs=2.5413
  engineMaxMs=37.950 engineBytes=48685 actualApiCalls=0 actualCostUsd=0.0 warmPssKb=37330 finalPssKb=38517
  warmJavaKb=3268 finalJavaKb=3472 warmNativeKb=7026 finalNativeKb=6746`（PSS +1,187 KB / +3.2%）。
- **61 分実時間トライアル**（GitHub Actions run `50449448376`、commit `7eb2ffc`、ジョブ 05:33:17Z〜06:37:10Z success、
  XML `time=3660.87`）: `frames=1220 decisions=1220 memoryWrites=61 memoryFailures=0 recallRuns=60 recallHits=237
  timelineEvents=1220 timelineReloaded=1220 adaptiveBurst=94 adaptiveNormal=272 adaptiveStatic=854
  engineMeanMs=0.9314 engineMaxMs=10.041 engineBytes=92235 memoryMeanMs=3.808 recallMeanMs=0.833
  actualApiCalls=0 actualCostUsd=0.0 warmPssKb=36082 finalPssKb=39442（+9.3%） warmJavaKb=3272 finalJavaKb=4144
  warmNativeKb=7021 finalNativeKb=6818`。artifact `Engawa-phase10-soak-results`（id 17296441534）。
- **仮想 8 時間（JVM）**: `normal=73 burst=688 static=8107 slow=732 maxIntervalMs=20000 minBurstMs=1200
  pausedBudgetSteps=0 yamnetSlowedSteps=456 asrPrioritySteps=40`。
- **仮想 30 日（JVM）**: 記憶 151 件（ホット 96 / コールド 54）、関係 3 作品・好み 1、タイムライン 32 件、
  人格予算 質問 4,320 / 43,200・称賛 8,640（間隔制約どおり）。
- **仮想 365 日（JVM）**: 105 件（ホット 64 / コールド 41、gzip 11 チャンク）、アンカー想起成功・削除非想起・
  スナップショット復元成功。**端末 SQLite**: 105 件、DB 184,320 bytes、コールド再水和 53 ms、
  再オープン後もアンカー想起・削除維持・コールド想起成功、実行 1,334 ms。
- **Phase 9 の 31 分発言 1 回の原因:** オフライン計数モデルがテキストを返さないため v3 端末内フォールバックが
  620 フレーム中 1 回（フレーム 132、`CHAT_DELIVERED`）だけ発話したもの。`AudioEchoGuard` はハーネス経路に
  存在せず原因ではない（`audioEchoGuardUses=0`）。詳細は `END_TO_END_TEST_REPORT.md` §3。

### 4.3 独立品質評価ラボ再実行（Phase 10 = commit `828cc70`、自己テスト 11/11、298 秒）

- 能力別（0–100）: 視覚 98.9 / 音声 100 / 時間同期 100 / 自発発話 100 / 長期記憶 100 / 人格 100 / 感情 100 /
  非言語 99.7 / API 使用 100 / プライバシー 99.3 / 安定性 100 / 会話（代理）83.0。
- 561 シナリオ完了・例外 0・発話期待 540/540・保留遵守 164/164・応答率 1.0。
- プローブ不一致は 46 中 7 ケース（Phase 8 の 24 から減少）。残りは
  (a) 金融アプリの明示許可ポリシー差 1 件、(b) 旧 1 引数 `BodyPresence.tick(Inputs)` が勝敗を推測しない
  E2E 修正による 6 件。品質ラボ指摘 F-003〜F-008/F-015/F-016/F-017 のプローブは Phase 10 で通過。
- 長期シミュレーション 365 日: 記憶 4,470 ユニーク・アクティブ 500（上限）・圧縮 133,808 bytes・想起 2,190 回
  すべてヒット・平均 1,160 µs（JVM）。
- 詳細は `END_TO_END_TEST_REPORT.md` §5。

### 4.4 GitHub Actions

- **run `50445664649`（commit `10dacab`、2026-12-19T04:52:36Z〜04:58:12Z）: 全 4 ジョブ成功**
  - `debug-apk`: JVM 467 成功、lint 成功、APK 生成。
  - `android-tests`: Android 15 で 48 成功 / 6 スキップ / 失敗 0。
  - `upgrade-from-051`: 0.5.1-preview からの更新・移行 成功。
  - `release-signed-apk`: `signed=false`（secrets 未登録、リリース署名 artifact なし）。
- **run `50446253905`（commit `828cc70`、2026-12-19T04:59:15Z〜05:05:30Z）: 全 4 ジョブ成功**
  - `debug-apk`: JVM **471 テスト成功**（93 ファイル）、lint 成功、APK 生成。
  - `android-tests`: Android 15 で **49 成功 / 7 スキップ / 失敗 0**（56 テスト。スキップは引数・モデル依存の
    `CoViewingProductDeviceTest`・`ContinuousSoakTest`・`PlaybackTest.japanesePcmWithoutMicrophone`・
    `SileroVadDeviceTest`・`AsrRealDecodeDeviceTest`・`WalkTest.tenMinutes`・`Phase10EndToEndTrialDeviceTest`）。
    `Phase10LongHorizonDeviceTest` は CI でも成功（0.652 s）、`Phase10AutonomousDeviceTest` 22.762 s、
    `AdaptiveTurboDeviceTest` 37.778 s、`ScreenObservationTest` 一式成功。
  - `upgrade-from-051`: 成功。`release-signed-apk`: `signed=false`（secrets 未登録、リリース署名 artifact なし）。
- **run `50459194868`（commit `c04b6fd` = 本レポート群を追加したコミット、2026-12-19T07:20:13Z〜07:25:48Z）:
  全 4 ジョブ成功。** `debug-apk`・`android-tests`・`upgrade-from-051`・`release-signed-apk`（`signed=false`）すべて
  success。artifact `Engawa-0.6.0-dev-c04b6fd-debug`（id 17298690190、zip 47,693,438 bytes、2026-12-19T07:22:43Z）、
  `Engawa-unit-test-results`（id 17298042859）、`Engawa-Android-test-results`（id 17298287311）。
  このコミットと `828cc70` の差分は CI スクリプト・workflow・Markdown のみで、アプリ・テストコードは同一
  （JVM 471 テスト・端末 56 テスト中 49 成功 + 7 スキップは 828cc70 と同条件）。
  **c04b6fd の APK もダウンロード・検証済み**: `Engawa-0.6.0-dev-c04b6fd-debug.apk`、108,261,032 bytes、
  SHA-256 `2db6568000c61e1f1e5d5ab2e72aa10a4c28eecd1fd8df81139e05e9db2ebe62`（同梱 `.sha256` 一致）、
  apksigner v2 署名検証成功（署名者 DN `C=US, O=Android, CN=Android Debug`、証明書 SHA-256
  `177036945fa51b026ea471ae0a10cf2117e1f8d112bea97503bf1b70384394c0`、RSA 2048）。
  本レポートの最終調整コミット（文書のみ）は `c04b6fd` の子で、アプリコードは同じ。

## 5. 検証済み APK

- **最終検証済み APK: run `50459194868`（commit `c04b6fd`、本レポート群を含む）の artifact
  `Engawa-0.6.0-dev-c04b6fd-debug`**（artifact id 17298690190、zip 47,693,438 bytes、2026-12-19T07:22:43Z 作成）
  - ファイル: `Engawa-0.6.0-dev-c04b6fd-debug.apk`、**108,261,032 bytes**
  - SHA-256: **`2db6568000c61e1f1e5d5ab2e72aa10a4c28eecd1fd8df81139e05e9db2ebe62`**
    （同梱 `.sha256` と一致）
  - `apksigner verify --verbose --print-certs`（build-tools 35.0.0）: 検証成功、**APK Signature Scheme v2: true**
    （v1/v3/v3.1/v4: false）、署名者 1、DN `C=US, O=Android, CN=Android Debug`、証明書 SHA-256
    `177036945fa51b026ea471ae0a10cf2117e1f8d112bea97503bf1b70384394c0`、RSA 2048。
  - Phase 9 APK（107,651,388 bytes、SHA-256 `66451802…b6c4`）との差: **+609,644 bytes（+0.57%）**。
- **先行検証済み APK（同一アプリコード・別 CI 実行）:**
  - run `50446253905`（commit `828cc70`、artifact id 17292073812、zip 47,693,440 bytes、2026-12-19T05:01:47Z）:
    `Engawa-0.6.0-dev-828cc70-debug.apk`、108,261,032 bytes、SHA-256
    `8726da4a6019bb5ac1b88fc773d6af0801738df048d13ffd399f80d4741b4916`、v2 署名検証成功、証明書
    `493533ddbb5cd1b61113acb3bc9d24bbfeb736d21a83593bf05c94899248562b`。
  - run `50445664649`（commit `10dacab`、artifact id 17292965347）: `Engawa-0.6.0-dev-10dacab-debug.apk`、
    108,261,032 bytes、SHA-256 `74d6813de74035c56178b9b55101e7bf47eecb0833a42c2f72cb095aa47853a8`、
    v2 署名検証成功、証明書 `ca45280519f1415b8591244dc95085312b9479fbd65334bdc75a281ad5af6f3d`。
  - 3 つとも APK サイズは 108,261,032 bytes で一致（差分は CI 実行ごとのデバッグ署名鍵・タイムスタンプ・
    テスト同梱物のみ）。
- これらは **CI 実行ごとの一時デバッグ鍵** によるデバッグ署名であり、継続署名の本番鍵ではない
  （将来の継続署名 APK との上書き更新不可）。`release-signed-apk` ジョブは secrets 未登録のため
  `signed=false` で、リリース署名 APK は未生成（`SIGNING.md`）。
- 本レポートの最終調整（文書のみの commit）は `c04b6fd` の子であり、アプリコードは `c04b6fd` と同一。

## 6. 研究成果の採用分類（要約）

詳細は `RESEARCH_ADOPTION_MATRIX.md`。

- **本番接続済み:** 重大 4 件・F-003〜F-018 修正、E2E 修正、エピソード記憶エンジン + AndroidSqliteStore +
  CompanionMemory（ミラー・移行・自発想起・関係サマリ）、会話ガード/PersonalityLayer/PromptAssembler
  （chat/think）、CommonEvent/NarrativeEventProfile/EventTimeline、JudgementV4Gate（ゲート・タイムライン配線）、
  RuntimeBudget・AdaptiveTurbo preview・先端デバウンス・A11y 合流・描画 cadence・通知重複排除・OCR 再利用・
  playbackSafe キャッシュ・音声ブロックプール・VAD 無音ゲート・音声保持 TTL・3 秒 poll + kick・画面 ON 即時再開。
- **shadow mode:** HGB7 画面変化モデル（`hgb7Shadow` 既定 OFF の opt-in 並行評価）、JudgementV4 の shadow 比較、
  エピソード検索の shadow 計測（`memorySearchMode=shadow`）。
- **研究試作:** StanceLedger（移植・テスト済み、実行時判断には未接続）、個別モード用プロンプト
  （co_viewing/game/reading/study/memory_update/prediction_revision）、画面バッファ再利用（実装済み・既定 OFF）、
  長編動画イベント抽出モデル。
- **未採用:** エピソード検索の既定バックエンド切替、JudgementV4 の既定 v4、Conformer-lite / ReID /
  ゲーム HUD 重み / YOLO / 蒸留 frame MLP（fp32/dynamic INT8）、静的 INT8（禁止）、JdbcSqliteStore、PC 連携 (#20)、
  VOICEVOX/端末内 LLM 依存。
- **未検証:** 実機（Motorola edge 40）の全項目、実 DeepSeek API の費用・品質・キャッシュ、実 LLM での人格層・
  長編動画・JudgementV4、電池・発熱・フレーム時間、HGB7/エピソード検索の実データ精度。

## 7. 未検証事項・残課題・次回最優先

- **実機未検証:** 実機 OCR/ASR/VAD/YAMNet 速度、実マイクと AEC（`MicInput` の権限・回り込み）、
  `AudioPlaybackCapture` のアプリ別可否（DRM/オプトアウト）、60 fps・電池・発熱、実時間 30/60 分、
  実 SQLite 長期性能（実データ移行時間・容量・電池）。`DEVICE_TEST_REPORT.md` の手順で実施する。
- **実 DeepSeek API 未検証:** 0 回・$0。実 API での費用・キャッシュ・発話品質・人格層の過剰抑制・
  JudgementV4 の実精度は承認済み予算で検証する。
- **エミュレーター数値の限界:** 本報告の数値は WHPX + SwiftShader のエミュレーターと JVM 仮想時間のものであり、
  実機性能ではない。43% 削減は電池削減ではない。
- **継続署名:** `ENGAWA_KEYSTORE_B64` 等は未登録。検証済み APK はデバッグ署名。
- **次回最優先:** 1) 実機で `DEVICE_TEST_REPORT.md` の Phase 10 手順を実施、2) 承認済み予算で実 DeepSeek API を
  使った品質・費用・人格層の検証、3) HGB7 shadow・エピソード検索 episodic モードの実データ評価、
  4) 継続署名鍵の登録。

## 8. 成果物・ブランチ・再現

- 必須ドキュメント: `PHASE10_ANDROID_REPORT.md`（本ファイル）、`CRITICAL_BUG_FIXES.md`、
  `MEMORY_INTEGRATION_REPORT.md`、`PERSONALITY_INTEGRATION_REPORT.md`、`STAGE7_INTEGRATION_REPORT.md`、
  `RUNTIME_OPTIMIZATION_REPORT.md`、`END_TO_END_TEST_REPORT.md`、`PRIVACY_AUDIT.md`、`API_COST_REPORT.md`（追記）、
  `DEVICE_TEST_REPORT.md`（追記）、`RESEARCH_ADOPTION_MATRIX.md`、`REPRODUCE.md`、`PROGRESS.md`（追記）。
- 主要コミット（実装・検証）: `31b7473`（Phase 1）、`105a24c`（Phase 2）、`f83b8e0`（Phase 3）、`aa70e5e`（Phase 4/5）、
  `aab8a46`（Phase 6）、`62642df`（自律 F1 端末テスト）、`6091577`（OCR/合流/シーンリセット修正）、
  `c86d4e2` / `71587ab` / `28a58ee` / `8363880` / `10dacab`（E2E・lint・CI 安定化）、
  `e0fd6e0`（YAMNet XNNPACK エミュレーター修正）、`828cc70`（実時間トライアル・仮想長期・診断テスト）。
- 再現手順: `REPRODUCE.md`。全検証はオフラインで再現可能（PCM/VAD/ASR フィクスチャは固定 SHA-256）。
