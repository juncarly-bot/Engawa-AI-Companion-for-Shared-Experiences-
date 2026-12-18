# アーキテクチャ

## 全体構成

```
┌──────────────────────────── Windows PC（Engawa.PcBridge）────────────────────────────┐
│                                                                                      │
│  MainForm (WinForms) ──設定/同意/対象/接続操作──┐                                     │
│  HeadlessRunner ───────────────────────────────┤                                     │
│                                                 ▼                                     │
│  BridgeRuntime ── ResourceSampler (CPU/RAM)                                           │
│     │                                                                                 │
│     ├─ CaptureEngine（状態機械・取得・認識・イベント生成・重複排除）                   │
│     │     ├─ WindowEnumerator / SensitiveContentPolicy / WindowCapture (PrintWindow)  │
│     │     ├─ FrameAnalyzer（160x90 差分・黒画面・HUD テンソル・JPEG 予算内エンコード）  │
│     │     ├─ WindowsOcrService（Windows.Media.Ocr, オフライン）                        │
│     │     ├─ HudOnnxModel（任意・モード C・Stage6 fp32 ONNX）                          │
│     │     └─ LoopbackAudioMonitor（任意・明示同意時のみ・WASAPI レベル）               │
│     │                                                                                 │
│     └─ BridgeServer（engawa-bridge-v1）                                                │
│           ├─ PairingManager（招待・DPAPI 保護トークン・レート制限）                    │
│           ├─ HandshakeCrypto / SecureFrameCodec（P-256 / HKDF / HMAC / AES-GCM）      │
│           ├─ PeerConnection（送信ロック・セッション鍵）                                │
│           ├─ PendingEventBuffer（最大64件・60秒・メモリのみ）                          │
│           └─ ByteBudget（トークンバケット）                                            │
└──────────────────────────────────────────────────────────────────────────────────────┘
                                    │ TCP / プライベートアドレスのみ
                                    ▼
                     独立 Python 受信テストクライアント（Android 互換プロトコル）
                     pair / reconnect / 復号 / スキーマ検証 / 重複排除 / ACK / ping
                     （画像は既定で破棄、--save-media 指定時のみ保存）
```

Android 実機・既存 Android アプリはこの試作に含まれません。移植時の対応関係は [ANDROID_PORTING.md](ANDROID_PORTING.md) を参照してください。

## 状態機械（取得の可否）

`CaptureEngine` は常駐スーパーバイザで、次の優先順に状態を決めます。

1. 画面同意なし → `awaiting_consent`
2. 認証済みピアなし → `waiting_for_peer`
3. ユーザー一時停止 → `paused`
4. スマホからの pause → `paused_remote`
5. 対象未選択／見つからない → `waiting_for_target`
6. 対象が除外規則に該当 → `blocked`
7. それ以外 → `observing`

`observing` のときだけ観察ループと（同意済みなら）音声モニタを開始します。設定変更・対象変更・一時停止・切断・対象消失は観察ループのキャンセルトークンを介して即座に反映され、次のループで再評価されます。

## 3 方式の設計

### モード A — PC で軽量認識しイベントだけ送信（既定・推奨）

1. 対象ウィンドウのクライアント領域を `PrintWindow(PW_CLIENTONLY | PW_RENDERFULLCONTENT)` で取得（失敗時はクライアントのみ → ウィンドウ全体 → ウィンドウ DC の `BitBlt` にフォールバック。デスクトップ DC は使いません）。
2. 最大幅 `max_capture_width`（既定 1280px）に縮小。
3. 160×90 輝度へ縮小し、前フレームとの平均絶対差・変化画素率から `score = 0.6*changed_fraction + 0.4*min(1, mean_abs_diff*8)` を計算。黒画面判定も同時に行います。
4. 初回または変化時、かつ `ocr_min_interval_ms`（既定 450ms）経過ごとに Windows OCR を実行。正規化テキストが前回と変わったときだけ OCR イベントを生成。
5. 画素変化イベント・重要イベントを生成。OCR イベントと同時なら OCR イベントに差分情報を統合し、二重イベントを避けます。
6. イベントは `EVENT_SCHEMA.json` 準拠の封筒で送信。画像は送りません。

### モード B — 必要時に圧縮画像を送信

- PC 側では OCR も ONNX も実行しません（役割をスマホ側へ移す）。
- 初回・有意な変化・スマホからの `request_frame` のときに、予算内で JPEG を生成（品質 62→18、必要なら 75%→55% に縮小）。`media_min_interval_ms`（既定 1500ms）で間隔を制限。
- `event` JSON の直後に `media_frame` バイナリフレーム（ヘッダ + JPEG、SHA-256 付き）を送信。
- イベントは「画像オファー」であり、予算不足で画像だけ落ちることがあります。クライアントは `event_id` で関連付け、欠落を許容します。
- 認識を PC とスマホで二重に行わないため、モード B のイベントには OCR 結果を含めません。Android 側は受信画像に対してのみ必要時に認識を行います。

### モード C — PC で高度な認識を実行し構造化結果を送信

- モード A の OCR に加えて、Stage6 の `s6_game_hud_cnn.onnx`（fp32）を任意で使用。
- 入力: 96×96 RGB、`(x/255 - 0.5)/0.25`（Stage6 の学習前処理と同じ）。出力: `reg`（6 値、sigmoid 済み: HP/MP/リソース/スコア/進行度/アイテム数）、`danger`（sigmoid）、`event`（8 クラス logits → softmax）。
- `game_state`（量子化した状態が変化したとき）と `game_event`（`none` 以外かつ確率 0.55 以上）を生成。`state="uncertain"`、信頼度上限 0.70、`state_reason` に「Stage6 の合成ミニゲーム学習であり対象タイトル未校正」と明記。
- モデルフォルダ未設定・ロード失敗時は OCR のみで継続（警告ログ）。動的 INT8 エクスポートはホストの ONNX Runtime CPU EP で `ConvInteger` 未実装のためロード時セルフチェックで失敗し、明確なエラーを出してフォールバックします。
- 音声 CRNN は log-mel 前処理・精度・ライセンスの面からモード C に統合していません（[MODEL_COMPARISON.md](MODEL_COMPARISON.md)）。

## adaptive 観察

既定パラメータ:

- `pixel_event_score = 0.04`
- `significant_score = 0.10`
- `high_score = 0.14`
- `adaptive_burst_ms = 1200`
- `adaptive_active_ms = 4000`

動作:

- 現在時刻が `burst_until` 未満 → **5 fps**
- それ以外で `active_until` 未満 → **2 fps**
- それ以外 → **0.5 fps**
- `score >= significant_score` のフレームで `burst_until = now + 1200ms`、`active_until = burst_until + 4000ms` を更新。
- `pixel_event_score <= score < significant_score` のフレームで（バースト中でなければ）`active_until = max(active_until, now + 4000ms)` を更新。

結果として、連続的に動き続ける画面では 1 回のバースト後ほぼ 2 fps に落ち着き、大きな変化で 5 fps に跳ね上がり、静止画面では 0.5 fps まで下がります（ホスト実測: 合成ゲームで 1.98 fps、1 回のバースト、静止ターゲットで 0.526 fps）。

## イベント生成の優先順位とレート制御

1 フレームあたり次の順で候補を作り、秒間 `max_events_per_second`（既定 8）のトークンバケットと意味的重複排除（TTL 付き）を通ったものだけを送信します。

1. OCR 変化（source=ocr、TTL 4000ms の意味キー）
2. モード C の HUD 状態・イベント（TTL 2500/3500ms）
3. 画素変化（OCR イベントが出たフレームでは統合。レベル別・スコア 0.05 刻みバケットで TTL 1500ms）
4. 高変化の `importance_event`（TTL 2500ms）
5. 単独の圧縮画像イベント（モード B、または `request_frame` で他イベントがない場合）

メディアの `event_id` は対応するイベントと同じものを使います。

## タイムラインと時刻

- `media_ms`: 観察セッション開始からの単調経過 ms（`Stopwatch`）。
- `available_ms`: イベント生成時の UTC エポック ms。
- `expires_at`: `available_ms + TTL`。
- `session_id`: 観察開始ごとに新規。停止・切断・設定変更で新しいセッションになります。
- 時計同期は `ping`/`pong` の 4 タイムスタンプから RTT とオフセットを算出（[PROTOCOL.md](PROTOCOL.md) §4.4）。イベントの `expires_at` は PC 時計基準なので、Android 側は最後に測定したオフセットを加味して判定してください。

## リプレイ・重複排除・通信量

- PC 側: 意味キーの DedupCache（セッションごとにリセット）＋イベント ID。ACL 未受信イベントは保留バッファへ（最大 64 件・60 秒）。
- 再接続時: `last_ack_seq` 以降の保留イベントを `session_open` 後に再送。新規イベントはイベントゲートで待機し順序を保証。
- 受信側: `event_id` 集合と `dedup_key` の TTL マップで重複を抑止。ACK は重複イベントにも返す。
- 通信量: トークンバケットでイベント・画像のバイト数を制限。制御フレームは対象外。

## 負荷・資源

- 画面取得は `PrintWindow` のクライアント領域（CPU/GDI 経由）。GPU 推論や専用キャプチャ API は使っていません。このため iGPU の GPU Engine 使用率への寄与は PDH 上 0% 観測でしたが、DWM 経由の負荷は別途あり得ます。
- OCR は初回呼び出し時にエンジンを生成。日本語パックがあれば `ja` を優先し、文字数・行数を上限（2000 文字・30 行）で切り詰めます。
- リソースサンプラは 250ms ごとにプロセス CPU（1 コア基準と全コア基準）・ワーキングセット・システム RAM を記録します。UI は 500ms ごとに表示を更新します。

## 拡張ポイント

- **キャプチャ**: `WindowCapture` を `Windows.Graphics.Capture` + Direct3D11 実装に差し替えれば、より多くの GPU ゲームに対応できる可能性があります（本試作では未実装・未検証）。
- **OCR**: `WindowsOcrService` をインターフェース化して別エンジンを差し替え可能。
- **モード C**: 音声 log-mel 前処理と CRNN の統合、対象タイトルでのファインチューニング・校正は将来課題。
- **Android**: 本プロトコルは JSON + 標準暗号プリミティブのみに依存し、Kotlin/Java 標準ライブラリで実装可能なように設計しています。
