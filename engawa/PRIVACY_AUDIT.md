# Phase 10 プライバシー監査

対象: `feature/phase10-integrated-companion`（Android 本体 Engawa 0.6.0-dev）
方法: 静的コード監査、JVM 回帰テスト、Android 15 エミュレーターでの端末テスト、独立品質評価ラボの静的解析
（`Engawa-quality-lab` の再実行結果は `END_TO_END_TEST_REPORT.md` 参照）。実機（Motorola edge 40）は未接続のため
実機固有の挙動は未検証。

## 1. 権限とデータ境界の概要

| 項目 | Phase 10 の状態 |
|---|---|
| 画面取得 | `AccessibilityService.takeScreenshotOfWindow()` + `ScreenAccess`。`observe=false` では `target()` が null を返し取得しない。保護画面・入力欄・IME 表示中は fail-closed。 |
| 画面テキスト | アクセシビリティツリー + ML Kit OCR（日本語/中国語）。`Rules.confidential()` 一致時は観察を休止しキャッシュも破棄。 |
| 再生音 | `PlaybackService` + `AudioPlaybackCapture`。許可された前景アプリのみ・`Store.permitted()` を毎ブロック確認。マイク経路なし。 |
| マイク | `MicInput` はプッシュ・トゥ・トーク押下中のみ短命に起動。`RECORD_AUDIO` を `checkSelfPermission` で確認し、拒否時は no-op（fail-closed）。常時マイク・バックグラウンド録音なし。 |
| ネットワーク送信 | 生成 AI のチャット/観察相談のみ（設定済み API エンドポイント）。Phase 10 の検証・試験・端末テストはすべてオフライン計数モデルで、実 API 呼び出し 0 回・費用 $0。ローカル TTS の VOICEVOX (`127.0.0.1:50021`) は既存のオプトイン経路で、検証では未使用。 |
| 端末内モデル | Silero VAD v5（MIT）、SenseVoice int8（sherpa-onnx）、YAMNet（TFLite）、ML Kit OCR、HGB7 JSON（研究用）。Conformer/ReID/ゲーム HUD 重み・静的 INT8 は非同梱。 |
| 新規 DB | `episodic-memory.db`（Android SQLite、エピソード記憶）。既存の `muse` DB と別。すべて端末内。 |

## 2. アプリ許可ゲート（F-007）

`Rules.permittedPackage(name, allow, deny)`（`Rules.java` 34–101 行）:

- **常時拒否（明示許可でも不可）**: パスワード管理/認証器（1Password/Bitwarden/LastPass/Dashlane/KeePass/Enpass/
  NordPass/SamsungPass/ProtonPass/RoboForm/mSecure, authenticat/authy/freeotp/andotp/twofactor/aegis/wallet,
  `totp`/`2fa`/`mfa`/`otp`/`pin` トークン）、SMS/MMS/メッセージング、IME/キーボード（gboard/swiftkey 等）、
  `com.android.systemui`, `com.android.settings`, `com.google.android.gms*`, `com.android.vending`,
  permissioncontroller/keyguard/incognito/credential。
- **ワイルドカード許可時のみ拒否（明示許可で解除可）**: 銀行・決済・証券・暗号資産・送金（bank, paypay, paypal,
  mercari/merpay, LINE Pay, メルカード, 証券, crypto, coinbase 等）、政府（myna, jp.go., gov.）、メール
  （Gmail, Outlook, com.android.email 等）、カード（JCB/Visa/Mastercard/Amex）。
- **正規化**: NFKC 正規化・小文字化・前後空白除去。空文字・空白混入・null は拒否。`deny` は `*` を含め常に優先。
- 常時拒否の判定は「明示 allow より前」に行うため、`allow` にパスワード管理アプリを書いても許可されない。

## 3. IME・入力欄・保護画面の fail-closed

- `ScreenAccess.target()` は `getWindows()` に `TYPE_INPUT_METHOD` ウィンドウが 1 つでもあれば null を返す
  （ディスプレイキャプチャには変換候補が含まれ得るため）。
- 前景アプリが有効/既知の IME パッケージなら拒否。`InputMethodManager` 取得失敗時は拒否側に倒す。
- ノード取得時は `isPassword()` と「編集可能かつフォーカス中」で null、`FLAG_SECURE` 画面は
  `takeScreenshotOfWindow` 失敗で「保護された画面」として縮退。
- 未許可・未知名パッケージ（root の packageName が null 等）は拒否。

## 4. 同意・権限変更の即時反映（privacyGeneration）

- `Store` は `privacyGeneration`（`AtomicLong`）を持ち、共有設定の変更リスナーで
  プライバシー関連キー（`allow`, `deny`, `ordinaryApps`, `observe`, `audioContext`, `playbackWords`, `yamnet`,
  `shareContext`, `observeVision`, `cloudVision`, `localVision`, `ocrStaticReuse`, `ocrChinese`）の変更時に増分する。
- `ScreenAccess.target()` は世代を監視し、変化があれば `invalidatePrivacyCaches()` を実行:
  `lastCapture`、OCR 再利用キャッシュ（本文・シグネチャ・連続スキップ数）、playbackSafe キャッシュ、
  HGB7 影比較の履歴をクリア。
- 前景アプリ切替時も OCR 再利用キャッシュと playbackSafe キャッシュを無効化する。
- 画面観察の `eligible()` は `store.flag("observe")` を必須とし、`PlaybackService.pollOnce` も
  `observe=false` で停止する。`MicInput` は権限未付与なら起動しない。

## 5. 機密テキストの伝播防止

`Rules.confidential()` は日本語/英語/中国語のパスワード・暗証番号・認証コード・確認コード・ワンタイム・
二段階認証・リカバリー/バックアップコード・秘密鍵・シードフレーズ・セキュリティコード・パスコード・口座番号・
カード情報・`password`/`verification code`/`credit card number`/`passcode`/`seed phrase`/`totp`/`pin` 等に一致する。

| 経路 | 防御 |
|---|---|
| 画面取得 (`ScreenAccess.completeFrame`) | 構造テキスト + OCR テキストが機密なら失敗扱い（観察休止）にし、OCR キャッシュを破棄。 |
| 観察オブジェクト (`MuseOverlay.observation`) | 未許可アプリまたは機密テキストの場合、screenText/subtitle/audio/entities を空にし `permitted=false`。 |
| 再生音の発話 (`MuseOverlay.words`) | 機密ならテキストを空に置換してからイベント・タイムライン・記憶・シーンキューへ渡す。 |
| イベントタイムライン (`MuseOverlay.rememberFrame`/`trackEvent`) | 未許可アプリ・機密テキストは `trackEvent` しない。音声イベントは低信頼の音響タグをプロンプトから除外。 |
| 自動記憶 (`Store.add`) | `kind="chat"` / `source="user"` / `source="import"` 以外で機密一致する本文は保存しない（-1 を返す）。 |
| ログ・デバッグ表示 | デバッグレポートは数値・状態のみで画面テキストや文字起こしを含まない。 |
| 音声出力 | `MuseOverlay` は発話・バブル表示前に `echoAllowsSpeechOutput()` を確認（E2E-005）。再生音の回り込みや利用者発話中の誤出力を抑制。 |

## 6. 新規ストレージ（エピソード記憶）のプライバシー

- `AndroidSqliteStore` は別 DB `episodic-memory.db` を使用し、アプリのプライベート領域のみに保存。
  コールドチャンクは gzip 化して SQLite に格納。`eraseAll` で行・チャンク・ポスティング・墓標・スロット・
  言及履歴・スナップショットを全削除する。
- 検索バックエンドは既定 `legacy`（Phase 9 `MemoryArchive` + `Store.related`）。`episodic` / `shadow` は
  設定 `memorySearchMode` で切替。仮想 30 日・365 日試験では `episodic` を端末 SQLite で検証した。
- 移植元からデスクトップ JDBC (`JdbcSqliteStore`) とネットワーク依存は除外。
- 記憶の削除・忘却: 作品単位削除、単一記憶削除、全削除を備え、削除済み記憶は再起動後も想起されないことを
  端末テストで確認（`Phase10MemoryDeviceTest`, `Phase10LongHorizonDeviceTest`）。

## 7. 端末操作・IME・音声認識の境界

- `PhoneTools` の操作は利用者確認ダイアログ（`confirmation`）と実行前後の画面検証を必須とし、
  操作は `tools` トグルと明示許可アプリの範囲に限られる。
- `PlaybackWords`（SenseVoice）は VAD で発話区間のみデコードし、機密パターンは `MuseOverlay.words` で破棄。
- `MicInput` はマイクを常時開かず、`AudioEchoGuard` へマイク確率/レベル/オンセットを渡すためだけに存在する。
  録音データを保存・送信する経路はない。

## 8. 検証結果（Phase 10）

- JVM: `Phase10RegressionTest.wildcardAllowBlocksSensitiveAppClasses` ほか 14 件、`Phase10E2ETest` 11 件、
  `PrivacyAudit` 関連を含む全 471 件成功。
- 端末（Android 15 エミュレーター、新規 AVD `MuseCI10`）: `ScreenObservationTest` 一式
  （未許可/保護画面、IME、静かな字幕の ALPHA→BETA 取得、`observe` ゲート、端末内自律応答）、
  `ConsentDeviceTest`、`ApiUsageStoreTest` ほか全 54 件中 48 成功・6 スキップ・失敗 0。
- `Phase10MemoryDeviceTest`（新規): SQLite のホット/コールド再水和、削除、`eraseAll`、再起動、
  トランザクションのロールバック/再試行、ミラー検索モードを確認。
- 独立品質評価ラボの再実行結果は `END_TO_END_TEST_REPORT.md` に記録（ベースライン比較）。

## 9. 残るプライバシーリスク・未検証事項

- **実機未検証:** 実機ベンダーのアクセシビリティ実装差、`takeScreenshotOfWindow` の `FLAG_SECURE` 挙動、
  `AudioPlaybackCapture` のアプリ別オプトアウト/DRM、実マイクの AEC・回り込み、`MicInput` の端末マイク権限
  ダイアログは未確認。メーカー独自の「パスワード管理」「決済」パッケージ名は文字列ヒューリスティックのため
  取りこぼしの可能性があり、明示許可なしのワイルドカード運用では追加検証が必要。
- **共有設定リスナーの参照:** `Store` のリスナーは SharedPreferences が弱参照で保持するため、GC により
  リスナーが外れると `privacyGeneration` が増分されない可能性がある（`ScreenAccess.target()` は毎回
  `store.permitted()` を直接再評価するため許可判定そのものは最新設定を反映するが、キャッシュ無効化が遅れる
  可能性がある）。実機検証時にリスナーの強参照保持を検討する。
- **クラウド API:** 実 API キーを用いた送信内容・ログ・保持期間の検証は実施していない（費用 $0、未検証）。
- **VOICEVOX:** 既存のローカル TTS 連携はオプトインであり、本 Phase の試験・検証では未使用・未検証。
