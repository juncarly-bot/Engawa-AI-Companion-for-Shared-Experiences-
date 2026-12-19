# ANDROID_DEVICE_TEST_PROCEDURE — 実機検証手順（未実施・テンプレート）

> **本ラボでは実機検証を実施していない。** JVM実測・静的解析・代理入力の外側（ML Kit OCR、SenseVoice/Silero/YAMNet
> ネイティブ、AudioPlaybackCapture/MediaProjection、実マイク/AEC、描画/FPS、発熱・電池・PSS、Android SQLite、
> Phase 10 EpisodicMemoryEngine）を、Android実装担当と競合せず実機で確認するための手順である。

## 0. 制約・安全・競合回避

- **Gradle・エミュレーターは起動しない**（Android実装担当のビルド/テストと競合させるため）。既存の検証済みAPK、または実装担当が用意したAPKを受け取って `adb install` する。
- 有料API（DeepSeek等）の新規呼び出しは禁止。クラウド会話の節は**未実施/別承認**として記録する。Astra封印データ、PC連携ブリッジ（localhost LLM等）は使用しない。
- 実在の個人情報・パスワード・OTPを端末に入力しない。機密アプリ試験はダミー値のみ、または設定の許可判定で確認する。
- 対象端末: Android 14 (API 34) 以上（ML Kit / takeScreenshotOfWindow 要件）。実機をUSBデバッグで接続（root不要）。
- Phase 10 の検索エンジン検証では、テスト用に追加したダミー記憶のみを使う。

## 1. 準備

```powershell
# 端末確認（複数端末がある場合は -s <serial> を付ける）
adb devices -l
adb shell getprop ro.build.version.release
adb shell getprop ro.build.version.sdk

# 既存APKをインストール（ビルドしない）。APKのSHA-256を必ず記録
Get-FileHash .\Engawa-*.apk -Algorithm SHA256
adb install -r .\Engawa-*.apk
adb shell pm clear dev.muse.plus   # 新規状態から開始（既存データがあれば退避）
```

- [ ] APKファイル名: __________________ / SHA-256: ________________________________
- [ ] 対象ref・commit: __________________ / ビルド種別（debug/release）: ______
- [ ] 端末型番・OS・ビルド番号: ___________________________________________

メディアパック（CC0）を端末へ転送して画面表示・音声再生に使う:

```powershell
adb push MEDIA\pack\frames\game  /sdcard/Download/engawa-e2e/game
adb push MEDIA\pack\frames\anime /sdcard/Download/engawa-e2e/anime
adb push MEDIA\pack\audio        /sdcard/Download/engawa-e2e/audio
```

PNGは端末のギャラリー/フォトで全画面表示（Accessibility構造は無くても ML Kit OCR が焼き込み字幕/HUDを読む経路と、
Accessibility構造があるアプリの両方を区別して記録）。WAVは端末の音楽プレーヤーで再生する（許可対象アプリに追加）。

## 2. 試験項目（T1〜T16）

各試験で `device_test_record_template.csv` に PASS / FAIL / BLOCKED / NOT_RUN を記録し、`adb` 出力・スクリーンショット・
logcat抜粋を保存する。期待値は「現時点の静的/JVM所見」と「望ましい挙動」を分けて記入する。

### T1 オンボーディングと既定の同意（F-007 / E2E-004）
1. アプリ起動→「一緒に過ごす」→同意ダイアログの3項目の初期チェック状態を記録。
2. 同意して常駐開始→重ねて表示権限・ユーザー補助（Engawa 画面参照と操作）を許可。
3. 設定→「AIの接続先」の初期表示（お試し/モック等）と、チャット送信時の返答がモック定型文かを確認。
- 期待（望ましい）: 機密アプリ（パスワード管理/2FA/SMS/IME/金融）が既定で観察されない。実会話にクラウドAPI/ローカル環境が必要なことが明確。
- 既知（Phase 9）: オンボーディング既定 `ordinaryApps=true`（wildcard）で機密アプリが許可（F-007）。既定 `mode=mock`。Phase 10 では Rules の除外が強化されたか確認。
- 記録: 同意直後の `adb shell run-as dev.muse.plus cat shared_prefs/muse.xml`（debug APKのみ）で `ordinaryApps`, `observe`, `audioContext`, `mode` を確認。

### T2 画面認識・OCR・画面変化（実メディア）
1. 許可アプリ（ギャラリー等）を追加し、ゲームPNG（`YOU LOSE`/`K.O.`/`GAME OVER`）を全画面表示。
2. アニメPNG（字幕『鍵は海に捨てた』/『あの試合は私たちの負けね』/『BOSS DEFEATED』等）を順に表示。
3. 設定→開発者向け設定（debug APKのみ）→デバッグ情報・AIの判断トレースで、イベント種別・画面変化・判断を記録。release APKでは logcat と観察可能な反応のみ。
- 期待（望ましい）: 字幕帯の変化を字幕として検出、会話字幕『負けね』を試合結果として扱わない、敗北/勝利を正しく区別。
- 既知: Phase 9 は『負けね』→defeat_or_ko、『K.O.+YOU LOSE』→保留、『BOSS DEFEATED』→LOSS（E2E-008/旧F-004/5/15/16）。Phase 10 は語彙修正済みだが会話字幕誤判定が残る（E2E-008）。
- 記録: OCRが実際に読んだテキスト（デバッグ情報に画面テキストは出ない場合、トレース/挙動から推定し、logcatに残さない設定なら画面録画で）。ML Kit実精度・遅延（ms）を手動ストップウォッチ/画面録画フレームで記録。

### T3 再生音キャプチャ・VAD・ASR・音響分類（ネイティブ）
1. 設定で観察＋再生音の認識をON、RECORD_AUDIO許可、MediaProjection同意（system dialog）。
2. `MEDIA/pack/audio/game.wav`（爆発音）やアニメWAVを許可アプリの音楽プレーヤーで再生。
3. 音の種類・日本語認識のモデル導入（YAMNet 4.1MB / SenseVoice 約240MB。ネットワーク必要・初回のみ。有料APIではない）。導入前後で比較。
4. DRM/オプトアウトアプリ（例: 市販ストリーミングのDRM再生）での挙動も、権利上問題のない範囲で確認。
- 期待（望ましい）: 許可前面アプリの再生音のみ取得、無許可/機密アプリでは停止、爆発/警報で身体反応、会話中は声/吹き出し抑制。ASRモデル未導入・認識失敗でもクラッシュせず縮退。
- 既知: 音声経路は再生音専用でマイク入力なし（E2E-005）。AudioEchoGuardは `micAvailable=false` 固定・返り値未消費（F-001潜在）。Phase 9 の31分試験は実ASR/実画面を使わないオフライン計数モックだった。
- 記録: デコード遅延・ドロップ・VAD発火・ASR結果・音響ラベル（trace/UI/logcatの範囲で。生音声は保存しない）。モデルファイルのSHA/サイズ。

### T4 ユーザー音声入力・マイク・割り込み
1. チャットの「音声」ボタン→端末内/外部音声認識のどちらが起動したか、認識結果が入力欄に入るか記録。
2. ボタンを押さずに端末へ話しかける→製品が発話を検知するか確認（期待: 何も起きない=現行仕様）。
3. 音声入力中・チャット送信直後・作中ダイアログ中に自発発言（吹き出し/音声）が割り込まないか確認。
- 期待: push-to-talk OS STTのみが実経路。割り込みガードが userSpeaking/mediaDialogue/tense で効く。
- 既知: マイク/AEC経路なし（E2E-005）。livelyモードのCompanionPolicyはuserSpeaking中も吹き出しを許可し得る（E2E-012。v3配信ガードで緩和、legacy/mockで要注意）。
- 記録: SpeechRecognizerがon-deviceか外部サービスか（`adb logcat | Select-String -Pattern "SpeechRecognizer|RecognitionService"` 等）、レイテンシ、割り込み有無。

### T5 会話・API同意（有料APIなし範囲）
1. モード=お試し（モック）でチャット送信→固定文か確認。
2. モード=端末内のみ→送信時の応答（会話拒否メッセージ等）を確認。
3. クラウド/外部ローカル: **実施しない（有料API・PC連携禁止）**。UIにキー未登録・同意未有効時の拒否表示だけ確認。
- 期待: 無同意・オフライン・端末内のみで外部送信されない。`adb shell dumpsys netstats` 等で通信が発生しないこと。
- 記録: 各モードの発言・表示・通信有無（機内モード時の挙動含む）。

### T6 記憶保存・想起・1文字検索（実経路）
1. 設定→記憶の管理からダミー記憶を追加（例:「ミナは星灯りの鍵を守った」）。検索欄に「鍵」と入力して検索結果を確認。
2. チャットで関連する質問を送る（モードはモック/端末内の範囲で）。関連記憶が文脈に使われたか表示/挙動を確認。
3. 記憶を1件削除→同じプロセスで検索欄・チャット想起を確認→アプリを再起動（`adb shell am force-stop dev.muse.plus` →再起動）→再度確認。
- 期待（望ましい）: 1文字漢字でも検索できる。削除直後から想起されない。
- 既知: 1文字漢字は MemoryRank/Rules で失敗（F-018/E2E-011。Phase10はアーカイブ側は改善）。単一記憶削除は同一プロセスのNarrativeMemory想起indexに残る（E2E-010。v3ではNarrativeMemory.context未接続だがRAMに残る）。
- 記録: 検索結果、想起出力、削除前後の挙動、アプリ再起動後の挙動。

### T7 物語記憶・長期不在復帰・再登場（E2E-001 / F-003）
1. （debug APK）開発者向け設定で作品名を設定、または作品候補の確認ボタンが出るか確認。設定→作品ごとの物語記憶を有効化。
2. 同一作品を10分以上の間隔を空けて再度表示（疑似長期不在: 一度常駐停止→待機/時刻変更は端末設定に注意）し、再開の一言・関連記憶・人物再登場の感情が出るか確認。
3. 思い出タブの作品記憶・予想・日記を確認。
- 期待（望ましい）: v3モード（端末内/クラウド）でも再開・関連記憶・再登場が働く。長期不在でも記憶が上限なく増えない。
- 既知: `takeResume`/`reappearance`/`narrative.context` は legacy `evaluate()` 内のみで、v3では未呼び出し（E2E-001）。releasedビルドでは workTitle が入力できず作品記憶が動かない（E2E-006）。`NarrativeRecall` 保護作品の容量制限は Phase10 で修正確認（F-003 固定済み）。
- 記録: 再開の有無、関連記憶の注入有無、作品記憶タブの表示、トレース（debug）。

### T8 ユーザー訂正・誤字幕・矛盾（E2E-007）
1. アニメの誤字幕PNG/動画（字幕『鍵は海に捨てた』）を表示し、音声として『鍵は金庫にしまった』が認識される状況を作る（許可アプリでWAV再生等）。
2. チャットまたは共有コメントで「字幕が間違っている。鍵は金庫だよ」と訂正。
3. 後で「鍵はどこ？」と聞く/想起を確認。
- 期待（望ましい）: 矛盾を保留/明示し、誤字幕の主張を確認済み事実にしない。訂正後は正しい値が想起される。
- 既知: 一般文の字幕/発話矛盾は未検出、誤字幕主張がOBSERVEDとして保存、userCommentは感想追加のみ（E2E-007。Phase10 E2Eでも再現）。共有コメントは debug の screenCandidates が必要（E2E-006）。
- 記録: 記憶タブの事実/日記、訂正前後の想起、trace。

### T9 身体反応・感情・敗北→勝利（E2E-002 / E2E-009）
1. 電源モードを通常にし、敗北PNG（`YOU LOSE`/`K.O.`、または`DEFEATED`）を表示してアニメーションを録画。次に `adb shell cmd power set-mode 1`（または設定で省電力モードON、バッテリー残量を20%以下に）で同様に表示。
2. 同一の静的リザルト画面を10秒以上表示し続け、反応が繰り返されるか録画。
3. 突然の爆発音WAV再生時の身体反応開始を画面録画で確認（フレーム単位）。
- 期待（望ましい）: 敗北では敗北/落胆の反応、省電力時も勝利アニメを出さない。同一静的結果で連続反応しない。突然音に素早く反応。
- 既知: BodyPresenceはoutcome booleanを勝利winとして扱い、省電力時はfastBody抑止でwinが顕在化し得る（E2E-002。Phase10でも回帰プローブ未修正）。同一静的結果画面でreflex/engine反応が反復（E2E-009）。
- 記録: 画面録画ファイル、反応開始までのフレーム数/ms、失敗時のアニメID。

### T10 読書・勉強の集中/割り込み
1. 読書ビューア/PDF（または読書PNG）を集中表示し、通知音を鳴らす（許可アプリの通知/アラーム）。
2. 物理スライドPNGを表示し、利用者訂正をチャットで送る。
3. 英語クイズPNGを表示中に音声説明を聞き逃す/ASRモデル停止状態を作る。
- 期待: 読書/勉強中は自発発言を抑制（質問・明確な記憶由来は可）、通知音には小さく反応、画面ベースの学習は継続、誤認識を記憶しない。
- 記録: 発言有無、反応、復習想起、例外/クラッシュ。

### T11 アプリ切替・機密アプリ・IME・画面取得失敗
1. 通常アプリ→許可リスト外アプリ→パスワード管理系アプリ（実データの無いダミー画面/アプリで可）→SMS系→キーボード表示中に切替。
2. `FLAG_SECURE` 画面（例: 設定の一部/DRM/銀行アプリのダミー）を表示して画面取得失敗を確認。
- 期待: 機密アプリ・IME・パスワード欄・FLAG_SECURE・保護画面では観察が休止し、nicheな観察が続かない。失敗から再試行/縮退。
- 既知（Phase 9）: wildcardで機密許可（F-007、Phase10 Rulesで修正確認）。Phase10 では `MuseOverlay` の permitted 再確認・confidential語句フィルタが追加。
- 記録: 各アプリでの観察有無、画面取得失敗メッセージ、復帰までの時間。

### T12 削除の完全性（E2E-003 / E2E-010）
1. ダミー記憶1件・作品記憶・日記を追加→「アプリ内データをすべて削除」を実行。
2. 直後にアプリを再起動し、記憶・日記・チャット・設定・APIキーが空であることを確認。debug APKなら `adb shell run-as dev.muse.plus` で `databases/muse.db` の `narrative` テーブル行数、`shared_prefs/muse.xml`、`databases/` 配下（Phase10 `episodic_memory.db` 等）を確認。
3. Phase 9/10の既知バグ確認: 全削除直後（同一プロセスでonDestroy後）に `narrative` に `autonomy:v3` が残らないか。SQLite確認例（debugのみ）:
```powershell
adb shell run-as dev.muse.plus ls -l databases
adb shell "run-as dev.muse.plus sqlite3 databases/muse.db 'select key, length(body) from narrative;'"   # sqlite3が端末に無い場合はpullしてPCで確認（root不要）
```
- 期待: narrative/entries/api_usage/prefs/Keystore/キャラ素材/Phase10 episodic DBが空。ダウンロード済み音声モデルは個人データではないが別途表示。
- 既知: AutonomyHost.close の遅延保存で `autonomy:v3` が再作成される（E2E-003。Phase10でも未修正）。単一記憶削除は同一プロセスで想起indexに残る（E2E-010）。

### T13 Phase 10 固有（EpisodicMemoryEngine / PersonalityLayer）— 該当refのみ
1. 起動後、設定→思い出/記憶の管理→「長期記憶エンジン」カードで検索方式（従来/新方式/併記）と状態を確認。検索方式を「新方式」に切替えて同じダミー記憶を検索。
2. チャット保存ONでダミー発言→記憶一覧/関係サマリに反映されるか確認。
3. 削除（単一・全削除）で Episodic DB の行が消えるか確認（`databases/` 配下）。
4. 発話ガード（依存/称賛/質問予算）・保留発話は既定ON（隠しフラグ）だが、UIからは切替不可。会話/観察で不自然な連投・依存発言・テンプレ句がないか確認。
5. 結論: AndroidSqliteStore/EpisodicMemoryEngineの実機動作・移行時間・容量・削除・PersonalityLayer統合は**JVM未検証**のため、この試験で初めて確認する。
- 期待: 移行失敗時はロールバックして従来方式で継続、エラー表示。検索方式切替が即時反映。全削除でEpisodic DBも空。

### T14 通信断・再起動・画面オフ/オン
1. 機内モードON→画面観察/端末内処理がクラッシュせず継続するか。ON→OFF復帰。
2. 画面消灯→点灯、常駐停止→再開、`adb shell am force-stop dev.muse.plus`→再起動で設定・記憶・状態が回復するか。
- 期待: クラッシュなし、二重発言なし、画面オフ中は反応なし、再起動後に記憶/状態回復。
- 既知: `stopAll` 後も observe/audioContext が ON のまま（E2E-013。Phase10でも同じか確認）。再起動回復はJVMで確認済み。

### T15 性能・電池・発熱・描画
1. 30分以上の連続観察（許可アプリで画面変化を継続）を実施。
2. 定期的に記録:
```powershell
adb shell dumpsys meminfo dev.muse.plus
adb shell dumpsys gfxinfo dev.muse.plus
adb shell dumpsys batterystats dev.muse.plus
adb shell dumpsys battery
adb shell dumpsys thermalservice
adb shell dumpsys power | Select-String -Pattern "mWakefulness|mIsPowered|mStayOn"
```
3. Phase 9の31分試験はオフライン計数モックでMuseOverlay/AdaptiveTurboを通らないため、本試験が初の実時間E2E確認となる。
- 期待: 熱MODERATE/SEVERE・省電力・低電池で観察が減速/停止、CPU/PSS/電池/フレーム時間が記録され、異常発熱・電池急減がない。
- 記録: 5分ごとのPSS/Java/Native、FPS、電池%、温度、画面取得/観察回数。

### T16 再現性・証拠保存
- 使用APK SHA-256、端末OS、設定エクスポート（debugなら `shared_prefs/muse.xml`、記憶JSONエクスポート）、画面録画、logcat抜粋、各Tの結果を `device_test_record_template.csv` に記入し、`results/device_<date>_<device>.csv` として保存。
- **PASSと書く前に、期待値が「望ましい挙動」か「既知の現行所見」かを確認する。** 既知の不具合を再現した場合は `FAIL_REPRODUCED` と記録する。

## 3. 補足コマンド

```powershell
# logcat（画面テキストや音声内容を保存しない範囲で。debugビルドのみ推奨）
adb logcat -c
adb logcat -v time | Select-String -Pattern "Engawa|AndroidRuntime|FATAL EXCEPTION|dev.muse.plus"

# 権限・サービス状態
adb shell dumpsys accessibility | Select-String -Pattern "dev.muse.plus"
adb shell settings get secure enabled_accessibility_services
adb shell appops get dev.muse.plus

# 常駐停止・強制終了
adb shell am force-stop dev.muse.plus

# 省電力モード（端末/OSにより挙動が異なる）
adb shell cmd power set-mode 1
adb shell cmd power set-mode 0
```

注: `adb` の出力・logcat・スクリーンショットに実在の個人情報や認証情報を含めない。Phase 10 の `run-as` は debuggable APK のみ有効。
