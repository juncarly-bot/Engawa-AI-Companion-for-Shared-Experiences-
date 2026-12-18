# Engawa PC Bridge Protocol v1

- プロトコル識別子: `engawa-bridge-v1`
- バージョン: `1`
- トランスポート: TCP（ローカルネットワークのみ）
- 暗号化: ECDH P-256（一時鍵）+ HKDF-SHA256 + AES-256-GCM（方向別キー・暗号文フレームごとの暗号化）
- 実装: C# サーバ `src/Engawa.PcBridge/Protocol/`、独立 Python 実装 `clients/receiver_client.py`
- 既定ポート: 47653/TCP（UI で変更可、0 指定で空きポート）

本書は実装と 1 対 1 に対応する仕様です。実装と本書が食い違う場合は実装を正とし、不具合として扱ってください（統合試験で両実装の相互接続を確認済み）。

## 1. ネットワーク境界

- サーバはユーザーが選んだ **1 つの明示アドレス** にだけバインドします。許可: IPv4 loopback（127.0.0.0/8）、RFC1918（10/8, 172.16/12, 192.168/16）、リンクローカル（169.254/16）、IPv6 loopback / ULA（fc00::/7）/ リンクローカル。
- `0.0.0.0`、`::`、ブロードキャスト、公開アドレスは `ArgumentException` で拒否します（終了コード 1、取得なし）。
- 受理する接続元も loopback / プライベート / リンクローカルのみ。それ以外は即切断します。
- UPnP、NAT ポートマッピング、リレー、外部サーバへのトンネルは実装しません。

## 2. フレーム

すべてのフレームは 4 バイトの符号なしビッグエンディアン長 + ボディです。

### 2.1 平文フレーム（ハンドシェイクのみ）

- 長さ: 1〜16384 バイト。
- ボディ: UTF-8 JSON オブジェクト。

### 2.2 暗号化フレーム（認証後）

- 長さ: 1〜524305 バイト（平文最大 524288 バイト + 16 バイト GCM タグ）。
- ボディ: AES-256-GCM の暗号文 || 16 バイトタグ。
- 平文: `[type:1 バイト] + payload`
  - `type = 1`: JSON（UTF-8）
  - `type = 2`: バイナリ。`[uint32_be header_len][header JSON UTF-8][bytes]`
- ノンス: `0x00000000 || uint64_be(seq)` の 12 バイト。
- AAD: ASCII 文字列 `engawa-bridge-v1|<direction>|<seq>`。`direction` は送信方向から見て `c2s` または `s2c`。`seq` は 0 始まりの 10 進表記。
- 送信カウンタと受信カウンタを方向別に独立して持ちます。各キーエポックで 0 にリセット。
- 受信側は `seq` が受信カウンタと完全一致することを要求します。順序不正・再送・改ざん・誤った方向のキーは GCM 認証失敗として接続を切断します。
- キーエポックは 2 つ: **ハンドシェイクエポック**（client auth と server auth_result の 2 フレーム）と **セッションエポック**（session_open 以降）。

## 3. ハンドシェイク

### 3.1 hello（クライアント → サーバ、平文）

```json
{
  "type": "hello",
  "v": 1,
  "mode": "pair",
  "pairing_id": "pair_0123456789abcdef",
  "client_nonce": "<base64url 16 bytes>",
  "client_eph": "<base64url SubjectPublicKeyInfo DER (P-256)>",
  "client_name": "Python test receiver (Android-compatible)"
}
```

- `mode` は `"pair"` または `"reconnect"`。
- `pair` では `pairing_id`、`reconnect` では `client_id` が必要です。
- `client_nonce` は 16 バイト。`client_eph` は P-256 の SPKI DER。
- サーバは `Invalid` な hello に平文 `{"type":"error","code":...,"message":...}` を返して閉じます。
  - 例: `invalid_hello`, `unsupported_version`, `pairing_unavailable`（招待なし・期限切れ・使用済み）, `rate_limited`

### 3.2 challenge（サーバ → クライアント、平文）

```json
{
  "type": "challenge",
  "v": 1,
  "connection_id": "0123456789abcdef",
  "server_nonce": "<base64url 16 bytes>",
  "server_eph": "<base64url SPKI DER>",
  "server_name": "Engawa PC"
}
```

- `connection_id` は 8 バイトの hex。
- クライアントは challenge を受け取ってから、一時 ECDH 秘密鍵と nonce を使って鍵を導出します。
- 不明な `client_id` への再接続でも、列挙を防ぐためサーバは challenge を返し、認証失敗は auth_result でのみ通知します。

### 3.3 鍵導出（両方向同一）

記法: `||` はバイト列連結、`|` は文字列連結、`b64(x)` はパディングなし base64url、`hex(x)` は小文字 hex。

```
transcript = "engawa-bridge-v1|1|{mode}|{reference_id}|{client_nonce_b64}|{client_eph_b64}|{server_nonce_b64}|{server_eph_b64}|{connection_id}"
transcript_hash = SHA-256(UTF-8(transcript))                  # 32 バイト
reference_id = pairing_id (pair) または client_id (reconnect)

shared = ECDH-P256(client_eph_private, server_eph_public)     # 32 バイトの x 座標（.NET DeriveRawSecretAgreement / cryptography exchange）
salt   = client_nonce_raw (16) || server_nonce_raw (16)       # 32 バイト
prk    = HMAC-SHA256(key = salt, msg = shared)                # HKDF-Extract

hs_c2s = HMAC-SHA256(key = prk, msg = "engawa-bridge-v1|hs|c2s|" || transcript_hash || 0x01)
hs_s2c = HMAC-SHA256(key = prk, msg = "engawa-bridge-v1|hs|s2c|" || transcript_hash || 0x01)

auth_context = "engawa-bridge-v1|auth|{mode}|{reference_id}|{hex(transcript_hash)}"
client_proof = HMAC-SHA256(key = secret, msg = auth_context || "|client")
server_proof = HMAC-SHA256(key = secret, msg = auth_context || "|server")

binding = SHA-256(client_proof || server_proof)
session_c2s = HMAC-SHA256(key = prk, msg = "engawa-bridge-v1|session|c2s|" || transcript_hash || binding || 0x01)
session_s2c = HMAC-SHA256(key = prk, msg = "engawa-bridge-v1|session|s2c|" || transcript_hash || binding || 0x01)
```

- HKDF-Expand は 32 バイト出力なので T(1) = HMAC(PRK, info || 0x01) の 1 ブロックのみ。
- `secret`:
  - `pair`: 招待の `pairing_secret` を base64url デコードした 32 バイト。
  - `reconnect`: ペアリング時に発行された 32 バイトの再開トークン。
- `pairing_secret` は 256-bit ランダムで推測不能。短い PIN やパスワードではありません。

### 3.4 auth（クライアント → サーバ、ハンドシェイクエポックの暗号化フレーム seq=0、type=1）

```json
{
  "type": "auth",
  "v": 1,
  "client_name": "Python test receiver (Android-compatible)",
  "client_proof": "<base64url 32 bytes>",
  "last_ack_seq": 0
}
```

- クライアントは `hs_c2s` で暗号化して送ります。
- サーバは `client_proof` を定数時間比較します。`last_ack_seq` は再接続時のリプレイ開始位置（0 以上）。

### 3.5 auth_result（サーバ → クライアント、ハンドシェイクエポックの暗号化フレーム seq=0、type=1）

成功時（pair）:

```json
{
  "type": "auth_result",
  "ok": true,
  "v": 1,
  "client_id": "cli_0123456789abcdef",
  "client_name": "Python test receiver (Android-compatible)",
  "server_proof": "<base64url 32 bytes>",
  "server_time_ms": 1797620000000,
  "token": "<base64url 32 bytes; pair のときのみ>"
}
```

- クライアントは `server_proof` を検証してからトークン・セッション鍵を採用します。不一致なら接続を破棄します。
- `reconnect` 成功時は `token` フィールドなし。
- 失敗時: `{"type":"auth_result","ok":false,"error":"auth_failed"}`。サーバは接続を閉じます。
- 招待は pair 成功で即座に無効化されます。失敗 1 回では無効化されませんが、同一招待で 5 回失敗すると無効化されます。
- 同一 IP から 60 秒間に 5 回認証失敗すると 30 秒ロックアウト（`rate_limited`）。

### 3.6 セッションエポック開始

サーバはハンドシェイクエポックで auth_result を送った直後、セッションエポックの `session_s2c` seq=0 で `session_open` を送ります。クライアントは auth_result 検証後、ただちにセッション鍵へ切り替えます。

```json
{
  "type": "session_open",
  "v": 1,
  "server_name": "Engawa PC",
  "server_time_ms": 1797620000000,
  "heartbeat_interval_ms": 3000,
  "transport": "engawa-bridge-v1",
  "max_frame_bytes": 524288,
  "features": ["events", "media_frame", "clock_sync", "pause_control", "replay_dedup", "traffic_budget"]
}
```

## 4. セッションメッセージ（すべてセッションエポック、type=1 JSON）

### 4.1 event（サーバ → クライアント）

```json
{
  "type": "event",
  "seq": 12,
  "event": { "...": "EVENT_SCHEMA.json 準拠の完全なイベント" },
  "sent_at_ms": 1797620001234
}
```

- `seq` はサーバ起動中に単調増加する 64-bit 整数（1 始まり）。イベントごとに 1 つ。
- 同じイベントのリプレイは同じ `seq` と同じ `event_id` を持ちます。
- クライアントは `ack` を返します。

### 4.2 media_frame（サーバ → クライアント、type=2 バイナリ）

`payload = uint32_be header_len || header JSON || JPEG bytes`

```json
{
  "kind": "media_frame",
  "frame_id": "frame_<hex>",
  "event_id": "evt_<hex>",
  "seq": 12,
  "source_kind": "media_frame",
  "mime": "image/jpeg",
  "width": 1024,
  "height": 600,
  "quality": 62,
  "bytes": 26538,
  "sha256": "<hex>",
  "captured_ms": 1797620001234,
  "expires_at": 1797620006234
}
```

- `event` の直後に送られます。送信ロックで順序を保証。
- 予算不足で画像だけ落とされた場合、`event`（`attributes.kind=media_frame` 等）は届いてもバイナリフレームが来ないことがあります。クライアントは `event_id` と `expires_at` で欠落を許容してください。
- 受信側は `bytes` と `sha256` を検証します。既定では画像を保存しません。

### 4.3 ack（クライアント → サーバ）

```json
{"type":"ack","last_seq":12}
```

- 累積 ACK。サーバは保留バッファから `seq <= last_seq` を削除します。
- テストクライアントはイベントごとに即 ACK しますが、Android 側ではバッチ ACK でも構いません。

### 4.4 ping / pong（双方向）

クライアント起点:

```json
{"type":"ping","t0":<client_send_ms>}
{"type":"pong","t0":...,"t1":<server_recv_ms>,"t2":<server_send_ms>}
```

- クライアントは `t3`（受信時刻）から `RTT = (t3-t0) - (t2-t1)`、`offset(server - client) = ((t1-t0)+(t2-t3))/2` を計算できます。
- 時計は UTC エポック ms。ループバック実測では RTT 平均 0.56〜1.06 ms、offset は最大 1.5 ms 以内でした。

サーバ起点:

```json
{"type":"ping","t0":<server_send_ms>}
{"type":"pong","t0":...,"t1":<client_recv_ms>,"t2":<client_send_ms>}
```

- サーバは 3 秒ごと（`heartbeat_interval_ms`）に ping を送ります。3 回連続で未応答のまま次の送信時刻になると接続を閉じます（約 12 秒）。
- サーバは `OnPeerDisconnected` → 画面取得を一時停止（`waiting_for_peer`）します。再接続で自動再開します。

### 4.5 capture_state（サーバ → クライアント）

状態が変わるたび、および接続直後に送信されます。

```json
{
  "type": "capture_state",
  "state": "observing",
  "reason": "",
  "paused": false,
  "session_id": "sess_...",
  "consent": {"screen": true, "audio": false},
  "ts": 1797620001234
}
```

状態:

| state | 意味 | 取得 |
|---|---|---|
| `awaiting_consent` | 画面同意なし | 停止 |
| `waiting_for_peer` | 認証済みピアなし | 停止 |
| `paused` | ユーザーが一時停止 | 停止 |
| `paused_remote` | スマホから pause 要求 | 停止 |
| `waiting_for_target` | 対象ウィンドウなし | 停止 |
| `blocked` | 機密・保護コンテンツ等の除外対象 | 停止 |
| `observing` | 観察中 | 実行 |
| `error` | 観察ループのエラー（700ms 待機後に再評価） | 停止 |

`paused` は `"paused"` または `"paused_remote"` のとき true。`consent.screen` はユーザーが同意を取り消していないかを示します。

### 4.6 metrics（サーバ → クライアント、2 秒ごと）

```json
{
  "type": "metrics",
  "ts": 1797620002000,
  "session_id": "sess_...",
  "state": "observing",
  "capture": {
    "frames_attempted": 32, "frames_captured": 32, "frames_black": 0, "frames_failed": 0,
    "capture_fps_actual": 1.975, "target_fps_last": 2.0, "capture_interval_avg_ms": 507.0,
    "ocr_runs": 32, "ocr_errors": 0, "onnx_runs": 0, "onnx_errors": 0,
    "recognition_ms_avg": 99.0, "recognition_ms_p95": 106.0, "ocr_ms_avg": 64.8, "onnx_ms_avg": 0.0,
    "events_generated": 32, "events_accepted": 32, "events_budget_dropped": 0, "media_budget_dropped": 0,
    "media_frames_included": 0, "dedup_suppressed": 0, "rate_limited": 0,
    "change_score_avg": 0.0676, "change_score_max": 0.0872,
    "adaptive_burst_entries": 0, "adaptive_active_entries": 0
  },
  "budget": {"capacity_bytes_per_minute": 1000000, "tokens_remaining_bytes": 900000, "spent_bytes_total": 55297, "dropped_events": 0, "dropped_media": 0},
  "resources": {"bridge_cpu_pct_one_core": 34.1, "bridge_cpu_pct_all_cores": 2.84, "bridge_ram_mb": 83.0, "bridge_ram_peak_mb": 98.6, "system_ram_used_pct": 72.0},
  "pending_events": 0
}
```

（例示の値はイメージです。実際のフィールド名は実装に一致します。`onnx_ms_avg` は ONNX 未使用時 0。）

### 4.7 control（クライアント → サーバ）

```json
{"type":"control","action":"pause"}
```

| action | 動作 |
|---|---|
| `pause` | `paused_remote=true`。取得停止（ユーザー同意は保持）。 |
| `resume` | `paused_remote=false`。ユーザーが一時停止中なら解除しない。 |
| `request_frame` | 次の取得で JPEG を 1 枚生成してイベントに同梱（予算適用）。モード A/C でも利用可。 |
| `query_status` | `capture_state` と `metrics` を即時送信。 |

未知の action には `{"type":"error","code":"unsupported_control",...}` を返します（接続は維持）。

### 4.8 error / goodbye（サーバ → クライアント）

- `{"type":"error","code":"unsupported_message","message":"..."}`: 未知のメッセージ種別（接続維持）。
- `{"type":"bye","reason":"..."}`: サーバ終了通知（現状のヘッドレス終了では送らずに切断）。クライアントは EOF を正常終了として扱えます。
- クライアントからの `{"type":"goodbye"}` はサーバが接続を閉じます。

## 5. イベント写像

| 種類 | event_type | source | state | 備考 |
|---|---|---|---|---|
| OCR 変化・初期スナップショット | `screen_change` | `ocr` | `observed` | `attributes.kind=ocr_snapshot` / `ocr_text_changed`、`attributes.ocr` |
| 画素変化 | `screen_change` | `heuristic` | `observed` | `attributes.kind=pixel_change`、`change` |
| 高変化 | `importance_event` | `heuristic` | `observed` | `attributes.kind=high_screen_change` |
| 圧縮画像オファー / 要求 | `screen_change` | `heuristic` | `observed` | `attributes.kind=media_frame` / `requested_frame`、バイナリフレームを同梱 |
| HUD 状態予測（モード C） | `game_state` | `vision_model` | `uncertain` | Stage6 HUD CNN、信頼度上限 0.70 |
| HUD イベント予測（モード C） | `game_event` | `vision_model` | `uncertain` | 同上。top event 確率 0.55 以上で生成 |
| 音声レベル（明示同意時） | `audio_event` | `heuristic` | `observed` | `audio_activity_started` / `summary` / `ended`、生音声なし |

- `media_ms`: 観察セッション開始からの経過 ms（単調）。
- `available_ms`: イベントを生成した UTC エポック ms。
- `expires_at`: そのイベントを現在の事実として扱える期限（UTC エポック ms）。
- `session_id`: 観察開始ごとに `sess_<epoch_ms>_<6 hex>`。再接続で新しいセッションになります。
- `event_id`: `evt_<GUID N>`。リプレイ時は同一。
- 信頼度は「パイプラインのヒューリスティックな確からしさ」で、校正済み確率ではありません（`attributes.pipeline_confidence` に明記）。

## 6. 重複排除

### PC 側

- セマンティックキー（例: `ocr|<app>|<sha256(normalized_text)>`, `pixel|<app>|<level>|<score_bucket>`, `hud|<app>|<quantized_state>`, `audio|...`）ごとに TTL 付きキャッシュで抑止。
- 抑止時は `dedup_suppressed` を増やし、イベントを送りません。
- 送信イベントには `attributes.dedup_key`（意味キーの SHA-256 先頭 16 hex）と `attributes.dedup_ttl_ms` を付けます。

### 受信側

- 受信側は `event_id` の集合と `dedup_key -> ローカル受信時刻 + ttl_ms` を保持します。
- 同じ `event_id`、または有効期限内の同じ `dedup_key` を持つイベントは破棄（`duplicates_suppressed` を加算）しますが、ACK は返します。
- 再接続時は同じアプリの重複排除ストアを維持する必要があります（Android 移植時の必須事項）。

## 7. リプレイと ACK

- サーバは ACK 未受信のイベントをメモリ内の保留バッファ（既定 64 件、TTL 60 秒、画像含む）に保持します。
- 再接続ハンドシェイクの `auth.last_ack_seq` を受け取り、`session_open` 送信後、`seq > last_ack_seq` の保留イベントを古い順に再送します。この間、新規イベントの送信はイベントゲートでブロックされ、順序逆転しません。
- リプレイは at-least-once です。受信側の重複排除が必須です。
- バッファ容量を超えた場合、最も古い未 ACK イベントから破棄されます（重要なイベントは ACK を早めに返してください）。
- 取得はピア切断中は停止するため、切断中に新規イベントが増え続けることはありません。

## 8. 通信量制限（トークンバケット）

- 容量 = 補充速度 = `max_bytes_per_minute`（既定 1,000,000 バイト）。開始時は満タン。
- 課金対象: `event` の JSON バイト数、`media_frame` のヘッダ + 画像バイト数（4 バイト長含む）。制御フレーム（ping/pong/ack/capture_state/metrics/error/bye）は対象外。
- 画像が予算超過の場合: 画像だけ落としてイベントは送信（`media_budget_dropped` 加算）。
- イベント自体が予算超過の場合: イベントを破棄（`events_budget_dropped` 加算、`seq` は消費しない）。
- 保留バッファのリプレイは再課金しません（元の送信時に課金済み）。

## 9. タイムアウト・制限値

| 項目 | 値 |
|---|---|
| ハンドシェイク全体のタイムアウト | 10 秒 |
| 平文フレーム最大 | 16,384 バイト |
| 暗号文フレーム最大 | 524,305 バイト（平文 524,288 + タグ 16） |
| 同時ハンドシェイク | 8 |
| 接続あたりの認証失敗 | 60 秒に 5 回で 30 秒ロック（IP 単位） |
| 招待の失敗上限 | 5 回で招待無効化 |
| 招待 TTL | UI 180 秒、ヘッドレス 300 秒（使い捨て） |
| サーバ ping 間隔 | 3 秒（設定可） |
| ping 未応答による切断 | 3 回連続未応答の次の周期 |
| 保留イベント | 64 件 / 60 秒（設定可） |
| イベント生成レート | 秒間 8 件（トークンバケット、設定可） |

## 10. バージョニング

- `v` は 1 固定。未知の `v` はハンドシェイクで `unsupported_version`。
- 将来の互換変更では `features` と `transport` を利用します。未知のセッションメッセージは `unsupported_message` を返し、接続は維持します。
- 既存 Android 本体のイベントスキーマ（Stage6 EVENT_SCHEMA.json）と衝突しないよう、本プロトコルは PC ブリッジ専用の別トランスポートです。
