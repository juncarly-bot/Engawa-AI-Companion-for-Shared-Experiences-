# Privacy & Stability Test Report（独立評価）

- 生成: 2026-12-18T20:36:55Z / Quality Lab v1.0.0
- 使用データ: すべて架空のテスト用文字列・パッケージ名・人工シナリオ。実際の個人情報・認証情報・APIキーは不使用。
- 方針: Astra 封印評価データにはアクセスしていない。有料APIの追加利用は 0 回。
- 証拠区分: **実測**（JVM上の製品コード実行） / **静的解析**（Manifest・XML・Javaパターン） / **未検証**（実機・OS依存）。

## 1. 対象と検証環境

| 役割 | ref | commit | profile |
| --- | --- | --- | --- |
| main (旧) | `origin/main` | `99254f90809b` | legacy_only |
| Phase 8 (中間) | `origin/feature/perception-integration` | `6a400593aa6a` | extended_phase8 |
| Phase 9 (新) | `origin/feature/phase9-cognition` | `19bef4615dfa` | extended_phase9 |

> 注: Android実機・エミュレータ上の計装テストではなく、製品の純Javaゲート（Rules / CloudConsent / PlaybackGate / PerceptionBackends / UncertaintyPolicy / PlaybackWords境界）と、抽出したソース・Manifestの静的解析による検証。Androidフレームワークの実挙動は未検証として別掲。

## 2. 要求項目ごとの結果（Phase 9 を主対象、main/Phase 8 は差分）

| 検証項目 | 方法 | Phase 9 結果 | main (旧) | Phase 8 | 根拠 |
| --- | --- | --- | --- | --- | --- |
| APIキーのログ混入 | 静的解析: Log.* 引数に key/token/password/prompt/screen/subtitle/transcript/body/message を含むか + 秘密鍵パターン | 2/2 合格 | 2/2 合格 | 2/2 合格 | 全refで Log 呼び出しは2件のみ（Character assets unavailable / v3 engine unavailable）でキー・画面内容なし。ソースに秘密鍵・sk- 等のハードコードなし。 |
| 機密情報の送信防止 | 実測: Rules.confidential（機密画面判定）、CloudConsent（クラウド同意）、連携ゲート | confidential 24/24 合格 / endpoint 13/13 合格 / consent 24/24 合格 | confidential 対象外: Rules.confidential unavailable / endpoint 13/13 合格 | confidential 24/24 合格 / endpoint 13/13 合格 | クラウドは generative かつ非mock・非device・非offline・共有同意・(Flashは固定エンドポイント+キー) の全条件時のみ許可。URLはHTTPS必須・userinfo/query/fragment拒否・外部http禁止。 |
| 除外対象アプリ | 実測: Rules.permittedPackage（明示allowと wildcard="*" の2モード） | explicit 9/9 合格 / wildcard 3/12 合格 | explicit 9/9 合格 / wildcard 対象外: wildcard allow="*" (ordinaryApps mode) i | explicit 9/9 合格 / wildcard 3/12 合格 | 明示allowlistは堅牢。一方 ordinaryApps="*" モードは F-007 のとおりパスワード管理・2FA・SMS・IME・暗号資産等を許可してしまう。 |
| 権限取り消し | 実測: PlaybackGate（6条件+世代トークン）、Rules.visualObservation の権限/同意マトリクス | PlaybackGate 6/6 合格 / visual 13/13 合格 | visual 13/13 合格 | visual 13/13 合格 | recordPermission/overlay/alive/app/consent/closed のいずれかが欠けると不許可。stop()で世代が進み、飛行中の旧コールバックは無効化。 |
| ログ削除 | 静的解析: Log 呼び出し件数・内容、android:allowBackup=false、no_backup.xml | 3/3 合格 | 3/3 合格 | 3/3 合格 | allowBackup=false、dataExtractionRulesで root/database/sharedpref をクラウドバックアップ・端末間転送から除外。ログは例外2件のみで内容に画面・音声・プロンプトを含まない。 |
| 記憶削除 | 実測: MemoryArchive.delete/deleteWork/tombstone/再読込、NarrativeMemory.deleteWork/forgetEvent | probe: memory.archive_deletion 8/10 合格 | N/A（記憶アーカイブ未実装） | N/A（記憶アーカイブ未実装） | 削除データの復活は 0件（削除→flush→再読込後の検索・blob復号で確認）。ただし F-002（最新記憶の削除後再起動で新規追加が失敗）、F-011（フィルタ時の想起漏れ）を確認。 |
| ネットワーク障害 / オフライン | 実測: CloudConsent offline、Rules.visualObservation offline、CallBudget失敗バックオフ、シナリオ(offline/API障害) | CloudConsent 24/24 合格 / CallBudget 41件中 41/41 合格 / シナリオAPI/network失敗時の例外 0 | CallBudget未実装 | CallBudget/CloudConsentなし | オフライン時はクラウド不許可。API失敗は 30s→60s→…→15分 の指数バックオフ。シナリオのAPI障害・ネットワーク切断で未捕捉例外なし。 |
| モデル読み込み失敗 | 実測: SileroVadGate の Provider 例外/LinkageError/欠如、PerceptionBackends の未検証・例外・不正 refinement | vad 21/21 合格 / backends 18/18 合格 / uncertainty 20/21 合格 | backends 未実行 (legacy harnessのため個別N/A) | vad 21/21 合格 / backends 18/18 合格 | VADは例外・LinkageError・null providerで安全に unavailable へフォールバック。研究モジュールは NOT_IMPLEMENTED/未検証/メタデータ不足/同意不足/例外/不整合で fail-closed。 |
| 画面取得失敗・FLAG_SECURE | 静的解析（FLAG_SECURE参照）+ シナリオの screen_ok=false / 権限取消・secure画面 | static FLAG_SECURE 1/1 合格 / シナリオ画面不可 88件・復帰 57件 | N/A | N/A | 画面不可イベント中も未捕捉例外なし。画面取得不可は ContextEngine の sensor で『使えない情報源』としてプロンプトに明示される（stability.context_engine で実測）。 |
| 音声取得失敗 | 実測: AudioEchoGuard / SileroVadGate + シナリオ audio_ok=false | echo 14/17 合格 / シナリオ音声不可 87件 | N/A | N/A | マイク未取得時はユーザー発話と断定しない。ただし F-001 の状態残存バグあり。 |

## 3. 静的解析の詳細（Phase 9）

- Javaクラス数: 137、行数: 24625、単体テストファイル: 84（@Test 約 401件）、計装テストファイル: 27
- 権限: `android.permission.FOREGROUND_SERVICE`, `android.permission.FOREGROUND_SERVICE_MEDIA_PROJECTION`, `android.permission.FOREGROUND_SERVICE_SPECIAL_USE`, `android.permission.INTERNET`, `android.permission.PACKAGE_USAGE_STATS`, `android.permission.POST_NOTIFICATIONS`, `android.permission.RECORD_AUDIO`, `android.permission.SYSTEM_ALERT_WINDOW`, `com.android.alarm.permission.SET_ALARM`
- exported コンポーネント: `.MainActivity`, `.ScreenAccess`（ランチャーActivityとAccessibilityServiceのみ）
- ソース中の URL ホスト: 127.0.0.1, api.deepseek.com, api.openai.com, github.com, huggingface.co, storage.googleapis.com, www.google.com
- Log 呼び出し総数: 2、機微情報を含む候補: 0

### 静的解析チェック一覧（Phase 9）

- ✅ Manifest: android:allowBackup="false"
- ✅ no_backup.xml excludes root/database/sharedpref for cloud & device transfer
- ✅ network_security.xml: base-config cleartextTrafficPermitted=false
- ✅ cleartext exceptions limited to localhost/127.0.0.1 — `['localhost', '127.0.0.1']`
- ✅ Manifest does not set usesCleartextTraffic=true
- ✅ Manifest exported components limited to launcher activity + accessibility service
- ✅ No hardcoded API keys / private keys in sources
- ✅ No external cleartext http:// URL literals in Java sources
- ✅ No API key/token embedded in URL query strings (Java literals)
- ✅ No Log.* call references key/token/password/prompt/screen/subtitle/transcript/body/message
- ✅ Keys.java uses Android Keystore (AndroidKeyStore)
- ✅ FLAG_SECURE referenced in source (secure windows skipped) — `java/dev/muse/plus/MainActivity.java:75, java/dev/muse/plus/MainActivity.java:1046, java/dev/muse/plus/MuseOverlay.java:818, java/dev/muse/plus/MuseOverlay.java:886`
- ✅ Rules.confidential privacy filter is wired into capture/observation code — `java/dev/muse/plus/PhoneTools.java:107, java/dev/muse/plus/ScreenAccess.java:133, java/dev/muse/plus/ScreenAccess.java:325, java/dev/muse/plus/ScreenAccess.java:354`
- ✅ PlaybackGate / CloudConsent gates referenced from product code — `java/dev/muse/plus/AutonomyHost.java:100, java/dev/muse/plus/PlaybackService.java:16, java/dev/muse/plus/PlaybackService.java:55, java/dev/muse/plus/PlaybackService.java:57, java/dev/muse/plus/PlaybackService.java:61`

## 4. プライバシー・安定性に関する発見事項

- **F-001 [high] AudioEchoGuard のユーザー発話タイムアウトが常に真になり、発話状態が解除されない** — 影響: 環境音や小さめの音声（p=0.33〜0.54）が長時間『利用者の発話中』と誤判定され、自発発言・割り込みガード・声での応答が不必要に抑制され続ける。マイク権限の一時喪失後に誤った発話状態が復活し得る。 修正候補: `nowMs <= userUntil` に修正し、`!in.micAvailable()` の分岐と `reset()` で `userActive=false; userUntil=Long.MIN_VALUE` を設定する。ヒステリシス試験（p=0.40が900ms継続→解除）を回帰テストに追加。
- **F-002 [high] 最新の記憶を削除して再起動すると、次の新規記憶追加が失敗する（tombstone ID衝突）** — 影響: ユーザーが最近追加した記憶や作品を削除した後にアプリを再起動すると、その回数だけ新規記憶の保存が黙って失敗する（例: 3件削除→再起動後3回の追加が-1）。記憶が保存されたように見えて欠落する。 修正候補: load() で `nextId = Math.max(nextId, maxTombstoneId + 1)` とし、add() のID採番を`do { id = nextId++; } while (tombstones.contains(id));` にする。delete直後・再読込後の連続addを回帰テスト化。
- **F-007 [high] 通常アプリ一括許可（allow="*"）時の除外リストが、パスワード管理・認証・SMS・IME・暗号資産等を漏らす** — 影響: 『通常アプリは全部OK』設定のユーザーがパスワード管理アプリや認証アプリ、SMSを開くと画面テキストが観測・文脈化され、クラウド共有設定時には送信され得る。プライバシー影響が大きい。 修正候補: allow="*" でもカテゴリ別デニーリストを大幅拡充（password manager/2FA/SMS/email/IME/金融/暗号資産/政府ID/ブラウザのシークレット等）。IME・SMS・メールは既定除外、金融系は明示許可制。Android のInputMethodManager/DetectionMode や accessibility の sensitive 判定も併用。
- **F-003 [medium] NarrativeRecall の保護作品が容量上限を回避し、記憶が無制限に増える** — 影響: 1作品を長時間・大量に視聴し続けると recalls のインデックスと JVM ヒープが上限なく増加する。低RAM端末でのOOM/GC悪化リスク。 修正候補: 保護作品にも上限（例: capacityの50%または絶対上限）を設け、保護内で重要度・新しさが低い項目を削除する。『全項目保護でも size<=capacity』をテストに追加。
- **F-004 [medium] PerceptionRules が『K.O.』『KNOCKOUT』を無条件に勝利と判定する** — 影響: 敗北場面で勝利イベント・喜び推定・勝利リアクションが発火し、後続の予想/記憶/感情にも誤りが波及する。 修正候補: 単独の K.O./KNOCKOUT は ambiguous として NONE 扱いにし、WINNER/YOU WIN/VICTORY 等の明示と共起した場合のみ WIN。敗北側の明示（YOU LOSE/DEFEATED）を優先。
- **F-005 [medium] 『BOSS DEFEATED』『ENEMY DEFEATED』が敗北と誤分類される** — 影響: ボス撃破の祝福場面で敗北感情・敗北リアクションが選ばれ、視聴体験と記憶が逆転する。 修正候補: `DEFEATED` は `YOU ARE DEFEATED`/`DEFEATED BY` 等の主語付きのみ LOSS とし、`BOSS/ENEMY ... DEFEATED` は WIN。または DEFEATED を曖昧語にして WIN マーカー優先。
- **F-010 [medium] UncertaintyPolicy.fromPacket がルール由来ヒューリスティックパケットを OBSERVED 扱いし、確認済み記憶への保存を許可する** — 影響: 『推測を確定記憶にしない』という設計方針に反し、端末ルールの推定イベント（例: OCRからの勝利判定）が確認済み長期記憶として保存され得る。誤OCR時の誤記憶が固定化するリスク。 修正候補: truth を observedFacts の有無とセンサ可用性から決定し、eventType/感情推定は常に INFERRED 扱い。allowConfirmedMemory はユーザー確認済みまたは直接観測事実のみに限定する。
- **F-011 [medium] MemoryArchive.search のフォールバック全走査が、salient候補がフィルタで除外された場合に実行されない** — 影響: 作品フィルタ付きの想起で、アーカイブ済みの該当記憶が漏れる（salient候補が別作品にあるだけで想起失敗）。 修正候補: フィルタ適用後の有効候補数（hydrated可能数）で fallback を判定する。あるいは候補列挙時にフィルタを渡す。
- **F-018 [medium] 1文字の非数字漢字クエリ（例: 『鍵』）が長期記憶検索でヒットしない** — 影響: 日本語でよくある1漢字語（鍵・剣・雨・星・影 等）の想起が失敗し、記憶があるのに『知らない』応答につながる。 修正候補: CJK run の1文字タームも索引化（unigram）するか、1文字クエリ時は LIKE/部分一致フォールバックを併用する。
- **F-006 [low] PerceptionRules の lowHealth / bossWarning が部分一致で誤発火する** — 影響: 戦闘中の会心の一撃や一般的な警告、無関係な英単語で HP危険/ボス出現イベントが立ち、重要イベントとして API に送られる。 修正候補: 語境界と条件付きパターンに変更（`CRITICAL` は HP/HEALTH と共起、`WARNING` は `WARNING:BOSS` 等、`BOSS` は独立語）。
- **F-015 [low] 英語の勝敗語彙の穴: 『YOU LOST』を検出せず、『LOSE YOURSELF』を敗北と誤検出** — 影響: 英語UIの敗北画面を見逃す／英語字幕で誤って敗北イベントを立てる。 修正候補: `LOST`/`YOU LOST`/`LOSES` を追加し、短語 LOSE は行全体が結果語のときのみ採用。
- **F-016 [low] 日本語の否定形を無視: 『クリアできなかった』を勝利、『負けなかった』を敗北と判定** — 影響: 日本語画面・字幕で否定文が勝敗と逆に解釈され、感情・反応・記憶が誤る。 修正候補: マーカー直後の否定接尾辞を検出して NONE/ambiguous 扱いにする。
- **F-019 [info] タスクで参照指定された Android Phase 10 がリポジトリに存在しない** — 影響: 『Phase 9 と Phase 10 の比較』は実施できない。本評価は main (旧)・Phase 8 (中間)・Phase 9 (最新) を比較した。 修正候補: Phase 10 のブランチ/コミットを公開するか、評価対象の ref を明示する。ランナーは --old-ref/--mid-ref/--new-ref で任意の ref を指定可能。

## 5. 未検証（実機・OS依存）

- **実機発熱・温度制御**: 実機 (Motorola edge 40 等) での連続稼働の発熱。仮想時間では測定不能。
- **電池消費**: 画面取得・VAD/ASR/YAMNet・オーバーレイ描画を含む実電池消費。
- **描画負荷・FPS・メモリ(PSS)**: WebPマスコット/ベランダ描画のGPU負荷、フレーム時間、実プロセスのPSS/ネイティブメモリ。
- **実カメラ/動画の視覚認識精度**: 商用ゲーム・実映像での ScreenChangeAnalyzer / VisualStats / ML Kit OCR の精度。合成グリッドのみ実測。
- **実音声のVAD/ASR精度**: Silero VAD/SenseVoice のネイティブ実行、実マイク・BGM混合時のCERや遅延。スクリプトProviderのみ実測。
- **実DeepSeek APIの品質・費用・レイテンシ**: 有料API追加利用は禁止のため未実行。費用は価格表による推計、会話品質は代理評価。
- **実Android SQLiteの容量・起動時間**: 同スキーマのデスクトップSQLiteによる代理計測のみ。Room/Android SQLiteの実測ではない。
- **Astra封印評価**: 封印データへのアクセスは禁止のため未実施。Stage 3独立評価の封印結果も扱わない。
- **実機での権限取り消し・画面ロック・DRM音声**: PlaybackGate等の純Javaゲートは実測したが、OS/MediaProjectionの実挙動は未検証。

## 6. 再現方法

```powershell
cd research/independent-quality-lab
python BENCHMARK_RUNNER\run_benchmark.py --skip-longterm   # プローブ・シナリオ・静的解析・レポート
python LONG_TERM_SIMULATOR\run_longterm.py               # 長期シミュレーション（任意・数分）
```

個別probeの実行: `java -cp build/<role>/quality;... dev.muse.plus.QualityHarness probes` 等。詳細は `REPRODUCE.md`。

