# Phase 10 重大不具合修正・回帰防止記録

ブランチ: `feature/phase10-integrated-companion`（起点 `19bef4615dfadc61d0ce61494bfcbe2c0b885066`）
本書は Phase 9 までに残っていた重大不具合（実装前に修正必須とされた 4 件）、独立品質評価ラボの指摘（F-003〜F-018）、
および Phase 10 統合中に検出した E2E・CI・実行時の不具合と修正をまとめる。すべての修正に再現テストまたは実機相当の
エミュレーター検証を付けており、テストを通すための検証条件緩和は行っていない。

---

## 1. 重大 4 件（checkpoint commit `31b7473`）

### 1.1 F-001 AudioEchoGuard の 900 ms 発話ホールドが期限切れにならない

- **症状:** 利用者マイクの発話確率が一度でも高い値を示すと、`AudioEchoGuard` の 900 ms ホールドが再確認なしに
  継続し、再生音のみの環境でも「利用者が発話中」と誤認し続けた。マイク入力が失われた場合も古い状態が残った。
- **原因:** ヒステリシス退出条件（0.32 未満）と 900 ms 期限の評価が、マイク入力が継続している前提のままで、
  マイク利用不可（`micAvailable=false`）や再生音エコーとの区別を考慮していなかった。
- **修正:** `AudioEchoGuard` で 900 ms の発話ホールドを明示的に期限切れさせ、マイク入力が失われたときは
  古い「利用者発話」状態と再生音ブリードをクリアする。スピーカー再生音と相関する大きなマイク入力はエコーと
  判定し、`keepBodyReaction` は維持する。
- **回帰テスト:** `Phase10RegressionTest.echoGuardUserSpeechHoldExpiresAfter900msWithoutConfirmation` /
  `echoGuardMicUnavailableClearsStaleUserSpeechAndPlaybackBleedStaysGuarded`
  （0.40 は EXIT 0.32 超 ENTER 0.55 未満。900 ms までは保持、経過後は解除。マイク損失で即時解除）。

### 1.2 F-002 MemoryArchive の ID 衝突（削除・再起動後）

- **症状:** 墓標（tombstone）を残してアーカイブを再起動すると、`next_id` が最大生存 ID から再計算され、
  削除済み ID と衝突して新しい記憶を保存できなくなる。
- **原因:** 永続化メタデータに単調増加カウンタがなく、再起動時に生存行の最大 ID を使って再開していた。
- **修正:** `MemoryArchive` のメタデータに `next_id` を永続化し、墓標をスキップして単調増加させる。
  Phase 9 以前の `next_id` を持たない旧アーカイブ（`archive:blob` + `archive:tomb` のみ）も移行でき、
  移行後も削除済み ID を再利用しない。
- **回帰テスト:** `archiveIdsNeverCollideWithTombstonesAfterRestart` /
  `legacyArchiveWithoutNextIdMetaStillMigratesAndNeverReusesIds`。

### 1.3 F-007 プライバシー fail-closed ゲート

- **症状:** 全アプリ許可（`ordinaryApps` / ワイルドカード `*`）時に、パスワード管理・2FA・SMS/OTP・IME・
  金融/決済/証券/暗号資産/メール/政府系アプリまで観察対象になり得た。IME の表示中に画面取得を行うと
  変換候補（未確定の私的入力）までディスプレイキャプチャに含まれ得た。権限・同意変更後にキャッシュが
  残る経路があり、音声認識結果や画面テキストから機密情報がイベント・記憶・ログ・プロンプトへ流れる経路があった。
- **修正:**
  - `Rules.permittedPackage`: **常時拒否（explicit allow でも不可）** = パスワード管理/認証器（1Password, Bitwarden,
    LastPass, Dashlane, KeePass, Authenticator, Authy, Aegis 等）/SMS・MMS/IME・キーボード/`com.android.systemui`,
    `com.android.settings`, `com.google.android.gms*`, `com.android.vending`, permissioncontroller, keyguard,
    incognito, credential。**ワイルドカード時のみ拒否（明示許可で解除可）** = 銀行/決済/証券/暗号資産/
    メール/政府（銀行・カード・PayPay 等のサブストリングと `bank`/`stocks`/`invest`/`mail`/`email` トークン）。
    パッケージ名は NFKC 正規化・空白/空文字を fail-closed で拒否。
  - `ScreenAccess.target()`: `TYPE_INPUT_METHOD` ウィンドウが存在すれば即 fail-closed。前景パッケージが
    IME パッケージなら拒否。`Store.privacyGeneration()` を監視し、権限・同意キー（`allow`, `deny`,
    `ordinaryApps`, `observe`, `audioContext`, `playbackWords`, `yamnet`, `shareContext`, `observeVision`,
    `cloudVision`, `localVision`, `ocrStaticReuse`, `ocrChinese`）の変更で OCR 再利用・playbackSafe キャッシュ・
    HGB7 履歴を即時無効化。前景アプリ切替でも OCR/playbackSafe を無効化。`observe=false` のときは
    観察・ツール用ターゲットを生成しない（画面観察テストは `observe=true` を明示して実行）。
  - `PlaybackService`: 許可されていない前景アプリの再生音キャプチャを拒否（`permitted()` を毎ブロック確認）。
  - `MuseOverlay`: `sound()` / `words()` / `acoustic()` / `vad()` は許可アプリのみ受け付け、
    `observation()` は未許可アプリ・機密判定テキストの画面・字幕・音声・固有名詞を空へ落とす。
    音声認識結果が機密パターンに一致する場合は空テキストに置換してからイベント・記憶・ログへ渡す。
    E2E-005 で追加した音声出力前の `AudioEchoGuard` 確認（`echoAllowsSpeechOutput`）と、
    プッシュ・トゥ・トーク時のみ動く `MicInput`（`RECORD_AUDIO` を明示的に `checkSelfPermission` して
    拒否時は no-op の fail-closed）も同じ境界に置いた。
  - `Store.add`: 自動記録・フィードバック・AI 記憶（`chat` とユーザー明示 `user`/`import` 以外）は
    `Rules.confidential()` に一致する本文を保存しない。`Store` は `privacyGeneration` を
    共有設定リスナーで増分する。
- **回帰テスト:** `Phase10RegressionTest.wildcardAllowBlocksSensitiveAppClasses`（常時拒否・金融ワイルドカード拒否・
  明示許可・deny 優先・NFKC/大文字小文字・null）、`PrivacyAudit` 系の JVM テスト群、端末テスト
  `ScreenObservationTest` 一式。

### 1.4 Runtime F1: v3 自律経路で `salientAudio` が消費されず 1.2 秒バーストに固定

- **症状:** 再生音の会話や音響イベント後、v3 自律経路（`evaluate()` の autonomous 早期 return）で
  `salientAudio` がリセットされず、`AdaptiveTurbo` が 1.2 秒バーストを再武装し続けて発話・観察間隔が
  固定された。Phase 9 の Runtime Efficiency 研究が指摘した F1。
- **原因:** `salientAudio` の消費が旧レガシー経路の末尾にしかなく、v3 の早期 return と、評価を伴わない
  定期キャプチャ（`rememberFrame()` のみ）でフラグが残った。加えて v3 では `evaluate()` がスロットルされる
  ため、定期キャプチャ側でも消費・モード更新が必要だった。
- **修正:** 単一消費の `AudioPacing` を導入（`markSalient` / `trigger` / `salient` / `reset`）。
  v3 `evaluate()` の先頭で `audioPacing.reset()`、評価を伴わない定期キャプチャ後にも `reset()`。
  `nextTurboDelay` は純粋な `AdaptiveTurbo.preview` を使い、キャプチャ後に
  `observationJob == null` なら常に `adaptiveMode` を再計算する（`8363880`）。
  併せて静的画面バックオフは `Cognition` の連続不変判定（3/6 フレーム→10/20 秒）のみで駆動し、
  グリッド未取得の初回から STATIC 扱いしない。
- **回帰テスト:** `Phase10RegressionTest.v3AutonomousObservationConsumesSalientAudioAndReturnsFromBurstToBase`
  （未消費なら固定される対照付き）、端末テスト `Phase10AutonomousDeviceTest`（Android 15 実機相当。
  音声キュー後のバーストから基本/静止間隔へ復帰、実測ポストバースト間隔 16.5 秒）、
  `AdaptiveTurboDeviceTest`、`RuntimeOptimizationTest.adaptiveTurboPreviewDoesNotMutateStateAndMatchesNextDecision`。

---

## 2. 独立品質評価ラボ・E2E レビュー指摘（F-003〜F-018）の修正

| ID | 内容 | 修正 | 回帰テスト（`Phase10RegressionTest` ほか） |
|---|---|---|---|
| F-003 | 保護項目が多いと NarrativeRecall の容量が無制限に膨らむ | 保護項目を優先しつつ非保護項目から追い出す上限を維持 | `narrativeRecallCapacityIsBoundedEvenWhenEverythingIsProtected` |
| F-004 / F-005 / F-006 / F-015 / F-016 | 勝利/敗北判定が曖昧・否定・字幕内の台詞を誤検出、HP/ボス警告が単語一致のみ | 明示マーカー・否定・文脈条件を要求（`PerceptionRules`）。`KNOCKOUT` 単独は曖昧、`KNOCKOUT WINNER` は勝利 | `outcomeRulesRejectAmbiguousAndNegatedMarkers`, `lowHealthAndBossWarningUseWordAndContextConditions` |
| F-008 | アニメーション定義と実カタログの件数不整合（重複により一意 52 件） | 重複を解消し、既存 pose を流用した `clap` を `manifest-expansion.json` に追加して一意 53 件に一致 | `animationCatalogMatchesDocumentedUniqueCount` |
| F-010 | ヒューリスティック推論を確定記憶として保存し得る | `UncertaintyPolicy.Signals` に `heuristicInference` を追加し、確定記憶を禁止。競合パケットは UNKNOWN + contradiction | `heuristicPacketIsNeverConfirmedMemory` |
| F-011 | 数値/助数詞のカウンター制約が非該当クエリにも適用、顕著候補除外時にアーカイブ走査が落ちる | カウンター制約を数値/助数詞のみのクエリに限定。顕著候補が除外された場合はフォールバック走査 | `archiveFallbackScanRunsWhenSalientCandidatesAreFilteredOut`（キャラクター発話の件は下記参照） |
| F-017 | 通常の PersonaLines がお嬢様口調の語尾を漏らす | 口調別の行テンプレートを分離 | `plainPersonaLinesDoNotLeakOjousamaEndings` |
| F-018 | 単一漢字クエリが検索できない | `MemoryIndex` に Han unigram を追加。Phase 10 で到達経路（`Rules.relevance` / `MemoryRank`）も修正 | `singleKanjiQueryFindsActiveMemory`, `Phase10E2ETest.singleKanjiQueryWorksInRulesAndMemoryRank` |

> 注記: 上記表は Phase 10 のテストおよびコミット `31b7473` で修正・固定化された範囲を示す。品質評価ラボの
> ベースライン評価（Phase 9 時点の指摘一覧）に対する個別 ID の対応は `RESEARCH_ADOPTION_MATRIX.md` と
> `END_TO_END_TEST_REPORT.md` の品質ラボ再実行結果も参照。

---

## 3. Phase 10 統合中に発見・修正した不具合

### 3.1 E2E 統合ハードニング（`c86d4e2` / `71587ab` / `28a58ee`）

- **全削除・削除の整合性（E2E-010）:** 全削除時の世代・破棄ガード、プロセス内 `NarrativeMemory` 想起インデックスの
  即時クリーンアップ、削除作品名を含む行の抑止（再インデックスで復活させない）、ユーザー訂正の確定記憶化、
  v3 エンジンの保留発話・記憶ノードからの削除テキスト除去（`MuseOverlay.memoryDeleted`）。
- **v3 物語想起の配線（E2E-001）:** 再登場感情・長期不在の再開挨拶・想起ブロックを v3 プロンプト
  （`v3StoryNote`）へ接続。レガシー経路と v3 経路は同時に走らない。
- **身体・表情の意味論:** 勝利/敗北の明示的な身体存在反応（`BodyPresence.Result`）、静的結果の連続反復抑止、
  字幕内台詞をゲーム結果と誤認しない `PerceptionRules.outcome`、一般的な字幕発話と音声の矛盾検出と
  ユーザー訂正の確定化（E2E-007/008）。lively 時の利用者発話中バブル抑止（E2E-012）。
- **音声経路とエコー（E2E-005）:** `MicInput` はプッシュ・トゥ・トーク押下中のみ短命に動く
  （`RECORD_AUDIO` 権限/端末拒否は fail-closed、AEC 利用可否を取得）。`PlaybackService` は
  マイク状態・確率・レベル・オンセットを `AudioEchoGuard` へ渡し、`MuseOverlay` は発話・バブル表示前に
  `allowSpeechOutput` を確認する。再生音キャプチャ自体はマイク経路を持たない。
- **Lint 修正（`28a58ee`）:** `MicInput.start` の `RECORD_AUDIO` 明示チェック（`MissingPermission` 2 件）、
  オンボーディングのラジオ選択を ID 差し引きでなく子ビュー同一性で判定（`ResourceType`）。
- **CI 安定化（`10dacab`）:** 一時的な画面取得失敗を 1.5 s / 4 s / 8 s の有界再試行（最大 15 s）に変更し、
  成功でリセット。`AdaptiveTurboDeviceTest` は固定 45 秒待ちでなく最大 120 秒まで静止バックオフ間隔を
  ポーリング（元の間隔アサーションは不変）。`Phase10AutonomousDeviceTest` はバースト離脱後の遅いスタンプ間隔を
  待つ。検証条件の緩和ではなく、遅い CI エミュレーターでの待ち時間調整。

### 3.2 実行時最適化の不具合（`6091577` / `e0fd6e0`）

- **OCR 再利用の誤判定（キャプション変更を見逃す）:** 研究パッチの再利用判定は粗い 9×8 dHash と
  32×18 バイリニア格子（`ScreenChangeAnalyzer`）を使っていた。`CAPTION ALPHA`→`CAPTION BETA` のような
  細い文字変化は、この粗い格子・dHash では**完全に同一**（差分 0）になる一方、画面には実際に変化がある。
  OCR を再利用して古い字幕を返し続け、`ScreenObservationTest.periodicViewingReadsBothQuietCaptionsWithoutAnExtraAiEvaluation`
  が失敗していた。
  **修正:** スケール済みフレームの全画素を面積平均した 32×18 輝度シグネチャ（`ocrSignature`）を
  OCR 再利用の判定に使用。dHash 一致に加え、セル最大差 ≤ 2/255 かつ平均差 ≤ 0.1/255 を要求する。
  キャプション変化は面積平均で最大 26/255 の差となり検出される。端末テストで ALPHA→BETA の両方を
  取得して通過、実機相当で確認。
- **アクセシビリティ合流の取りこぼし:** 250 ms 窓内で最後のイベントパッケージだけを転送していたため、
  許可アプリのイベント直後にシステムバー/IME 等の一時パッケージが来ると許可アプリのイベントが落ちた。
  **修正:** 窓内の異なるパッケージを順序どおり（最大 16 件）転送。`MuseOverlay.schedule` の未許可パッケージ分岐に
  `stillOn(packageHint)` ガードを復元し、一時イベントで観察中の許可アプリのシーンを消去しないようにした
  （保護アプリへ実際に切り替わった場合は従来どおり即時リセット）。
- **YAMNet の TFLite XNNPACK が x86_64 エミュレーター（WHPX）で SIGSEGV:** `PlaybackTest` が
  `org.tensorflow.lite.Interpreter.run` 内でネイティブクラッシュすることを発見。XNNPACK 無効時は
  参照カーネルで正常（音声スコア 0.988）。`YamNet.interpreterOptions()` を追加し、エミュレーター判定時のみ
  `setUseXNNPACK(false)`、実機は高速化のため既定のまま。`PlaybackTest` も同じオプションを使用。

---

## 4. 修正の検証状態

- JVM: 471 テスト成功（失敗 0・エラー 0）。うち Phase 10 追加分は `Phase10RegressionTest` 14、
  `EpisodicEngineJVMTest` 11、`MemoryMigrationTest` 4、`PersonalityGuardTest` 7、`Stage7JudgementHgbTest` 6、
  `TimelineProfileTest` 6、`Stage7AdoptionPolicyTest` 2、`RuntimeOptimizationTest` 4、
  `Phase10E2ETest` 11、`Phase10CoViewingDiagnosticsTest` 1、`Phase10LongHorizonTest` 3。
- Android 15 エミュレーター（新規 AVD `MuseCI10`、320×640、API 35、x86_64）: 端末テスト 54 件中 48 成功・
  6 スキップ（引数/モデル依存）、失敗 0（追加テストは個別に 5 件成功）。CI run `50446253905`（commit `828cc70`）では
  56 テスト中 49 成功・7 スキップ・失敗 0。PCM/VAD/ASR フィクスチャ投入時は `PlaybackTest`（実 PCM・YAMNet）、
  `SileroVadDeviceTest`、`AsrRealDecodeDeviceTest` も成功（`END_TO_END_TEST_REPORT.md`）。
- 実機（Motorola edge 40 等）は未接続・未検証。実機での `AudioEchoGuard`、プッシュ・トゥ・トークの
  実マイク、`AudioPlaybackCapture` のアプリ別可否、電池・発熱は未測定であり、上記はエミュレーターと JVM の範囲。
