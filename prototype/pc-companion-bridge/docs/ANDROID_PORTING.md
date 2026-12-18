# Android 移植手順

> **重要**: 本環境には Android SDK / adb / 実機（Motorola edge 40）がなく、Android アプリのビルド・実機接続・Android 上でのプロトコル検証は **一切実施していません**。以下のコード断片は参考であり、コンパイル・実機検証は未実施です。検証済みの参照実装は独立 Python クライアント（[clients/receiver_client.py](../clients/receiver_client.py)）です。移植時はこの Python 実装と C# サーバの相互接続試験を回帰基準にしてください。

## 1. 方針

- 既存 Android 本体（`engawa/`）や `main`・研究ブランチは変更しません。移植は別ブランチ・別モジュール（例: `:pcbridge`）で行い、既存の認知・反応・記憶層へのアダプタだけを追加します。
- **同じ認識を二重に実行しない**:
  - モード A/C のイベントには PC 側 OCR（C では HUD CNN の構造化結果も）が入っているため、Android 側は再 OCR・再推論をせず、イベントをそのまま Engawa の共通イベント／認知入力へ渡します。
  - モード B だけは PC が OCR をしないので、Android 側が必要時にのみ受信 JPEG を既存の画像認識パイプラインへ渡します。TTL を過ぎた画像や予算落ちで届かなかった画像は処理しません。
- 有料 API は使いません。既存 Engawa のクラウド連携設定に従う場合も、PC ブリッジ自体はローカル処理のみです。

## 2. 推奨モジュール構成

```
:pcbridge-protocol   … フレーミング、ハンドシェイク、HKDF/HMAC/AES-GCM、メッセージ DTO（Android 非依存に近い純 Kotlin）
:pcbridge-transport  … TCP 接続、Reader/Ping/ACK コルーチン、再接続バックオフ、状態フロー
:pcbridge-store      … Keystore 保護のクライアント状態、event_id / dedup_key の重複排除ストア
:pcbridge-ui         … 招待 JSON の貼り付け（将来 QR スキャン）、接続状態・同意・切断 UI
:app（既存 Engawa）  … PcBridgeEventAdapter で既存の共通イベント／認知層へ接続
```

依存候補: Kotlin Coroutines、kotlinx.serialization（JSON）、AndroidX DataStore（任意）、Room（任意）。暗号は JDK/Android 標準の `java.security` / `javax.crypto` のみで実装可能です。

## 3. 暗号・フレーミングの移植対応表

| 項目 | 仕様 | Android API |
|---|---|---|
| 一時鍵 | ECDH P-256、SPKI DER を base64url | `KeyPairGenerator.getInstance("EC")` + `ECGenParameterSpec("secp256r1")`、`public.encoded`、`KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(bytes))` |
| 共有秘密 | ECDH の生 x 座標 32 バイト | `KeyAgreement.getInstance("ECDH")` → `generateSecret()` |
| HKDF-SHA256 | Extract = HMAC(salt, IKM)、Expand32 = HMAC(PRK, info \|\| 0x01) | `Mac.getInstance("HmacSHA256")` |
| 証明 | HMAC-SHA256(secret, auth_context \| "client"/"server") | 同上。比較は `MessageDigest.isEqual` |
| 暗号化 | AES-256-GCM、ノンス 12 バイト（4 ゼロ + 64-bit BE seq）、AAD `engawa-bridge-v1\|dir\|seq` | `Cipher.getInstance("AES/GCM/NoPadding")`、`GCMParameterSpec(128, nonce)`、`cipher.updateAAD(aad)`。`doFinal` は暗号文+16 バイトタグを返す |
| base64url | パディングなし、`+/` の代わりに `-_` | `android.util.Base64` の `URL_SAFE or NO_PADDING or NO_WRAP`（`java.util.Base64.getUrlEncoder().withoutPadding()` でも可） |
| フレーム | 4 バイト BE 長 + ボディ。暗号文フレームの平文は `[type:1][payload]` | `DataInputStream`/`DataOutputStream` または `ByteBuffer` |
| 平文 | ハンドシェイクは JSON、暗号化後は type=1 JSON / type=2 バイナリ | 下記参照 |

トランスクリプト・ラベル・鍵導出の正確な文字列は [PROTOCOL.md](PROTOCOL.md) §3.3 のとおりです。1 文字でも違うと認証に失敗します。

### 3.1 参考 Kotlin 断片（未コンパイル・未検証）

```kotlin
// 参考: 未コンパイル。Python 実装 / C# 実装と突き合わせて単体テストすること。
private fun hmacSha256(key: ByteArray, data: ByteArray): ByteArray {
    val mac = Mac.getInstance("HmacSHA256")
    mac.init(SecretKeySpec(key, "HmacSHA256"))
    return mac.doFinal(data)
}

fun hkdfExtract(salt: ByteArray, ikm: ByteArray): ByteArray = hmacSha256(salt, ikm)

fun hkdfExpand32(prk: ByteArray, info: ByteArray): ByteArray {
    val input = info + byteArrayOf(0x01)
    return hmacSha256(prk, input)
}

fun base64UrlNoPad(bytes: ByteArray): String =
    Base64.encodeToString(bytes, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)

fun decodeBase64Url(text: String): ByteArray =
    Base64.decode(text, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)

class AesGcmFrameCodec(key: ByteArray, private val direction: String) {
    private val cipher = Cipher.getInstance("AES/GCM/NoPadding")
    private val keySpec = SecretKeySpec(key, "AES")
    var sendSeq: Long = 0
    var recvSeq: Long = 0

    @Synchronized
    fun seal(type: Int, payload: ByteArray): ByteArray {
        val seq = sendSeq
        val nonce = ByteArray(12)
        ByteBuffer.wrap(nonce, 4, 8).putLong(seq)               // 先頭 4 バイトは 0
        val aad = "engawa-bridge-v1|$direction|$seq".toByteArray(Charsets.US_ASCII)
        cipher.init(Cipher.ENCRYPT_MODE, keySpec, GCMParameterSpec(128, nonce))
        cipher.updateAAD(aad)
        val plain = byteArrayOf(type.toByte()) + payload
        val out = cipher.doFinal(plain)                         // 暗号文 + 16 バイトタグ
        sendSeq++
        return out
    }

    @Synchronized
    fun open(wire: ByteArray): Pair<Int, ByteArray> {
        val seq = recvSeq
        val nonce = ByteArray(12)
        ByteBuffer.wrap(nonce, 4, 8).putLong(seq)
        val aad = "engawa-bridge-v1|$direction|$seq".toByteArray(Charsets.US_ASCII)
        cipher.init(Cipher.DECRYPT_MODE, keySpec, GCMParameterSpec(128, nonce))
        cipher.updateAAD(aad)
        val plain = cipher.doFinal(wire)                         // AEADBadTagException で失敗
        recvSeq++
        return Pair(plain[0].toInt() and 0xFF, plain.copyOfRange(1, plain.size))
    }
}
```

- `Cipher` はスレッドセーフではないため、送信は `Mutex` で直列化し、受信は単一 Reader コルーチンだけが `recvSeq` を進めます。
- 接続ごとに新しい `AesGcmFrameCodec` を作り、`seq=0` から開始します。
- GCM の `doFinal` 出力は Java では「暗号文 + タグ」順です。.NET/Python 実装と同じ並びです。

### 3.2 ハンドシェイクの流れ（Android 側）

1. 招待 JSON（`host`, `port`, `pairing_id`, `pairing_secret`）を読み込む。`host` がプライベート／ループバック／リンクローカルでなければ拒否。
2. `Socket(host, port)` 接続、`tcpNoDelay = true`。read timeout 10 秒。
3. 一時 ECDH 鍵 + 16 バイト nonce を生成し、平文 `hello` を送信。
4. `challenge` を受信（`type=="error"` ならコード表示）。
5. 共有秘密 → HKDF → ハンドシェイクキー `hs_c2s` / `hs_s2c` を導出。
6. `auth`（`client_proof`, `last_ack_seq`）を `hs_c2s` の seq=0 で送信。
7. `auth_result`（`hs_s2c` seq=0）を復号し、`ok` と `server_proof` を検証。pair なら `token` を Keystore 保護で保存。
8. セッションキー `session_c2s` / `session_s2c` を導出してコーデックを差し替え。
9. `session_open`（`s2c` seq=0）を受信したら Reader/Ping を開始。

### 3.3 参考: 検証用の既知値

`tests/test_crypto_vectors.py` に RFC 5869 Test Case 1（HKDF-SHA256）と AES-GCM の改ざん・リプレイ検査があります。Kotlin 実装でも同じ入力で一致することを単体テストにしてください。C#↔Python の完全な相互接続は `scripts/recovery_tests.py` で回帰確認できます。

## 4. トランスポート実装

- **Reader コルーチン**（`Dispatchers.IO`）: `type=1` JSON をパースし、`event` なら検証・重複排除・アダプタへ渡し、`ack` を返す。`media_frame`（type=2）はヘッダ長・`bytes`・`sha256` を検証。`ping` には即 `pong`。`pong` から RTT と時刻差を更新。`capture_state` / `metrics` を StateFlow に反映。
- **Ping コルーチン**: 1 秒ごとに `ping` を送信。RTT 平均・時刻差を保持。
- **ACK**: イベントごとに即 ACK でもよいが、バッテリー節約のため 50〜200ms のバッチ ACK も可。重複イベントにも ACK を返す。
- **再接続**:
  - ソケット EOF・例外で Reader が終了したら、UI 状態を「切断」にし、指数バックオフ（1, 2, 4, 8, 16, 最大 30 秒 + ジッター）で `reconnect` を試みる。
  - `auth_failed` は自動リトライを止め、再ペアリングを促す。`rate_limited` は 30 秒以上待つ。
  - 再接続時は `last_ack_seq` に最後に処理した `seq` を渡す。重複排除ストアは **再接続をまたいで保持** する（アプリ再起動後も直近を保持できればなおよい）。
- **一時停止**: UI の「一時停止」は `control: pause` を送る。切断中は送れないので、次の接続後に再送する。PC 側のユーザー同意が取り消されている場合、`capture_state` は `awaiting_consent` のまま。
- **画像要求**: モード B や任意の瞬間に `control: request_frame` を送ると、次の取得で JPEG が 1 枚届く（予算適用）。
- **Android 14 以降のバックグラウンド**:
  - 画面OFF・バックグラウンドで接続を維持する場合は、ユーザーに通知が表示される Foreground Service（`dataSync` または `connectedDevice` タイプ、Android 14 では対応する `FOREGROUND_SERVICE_*` 権限と `POST_NOTIFICATIONS` が必要）を検討する。フォアグラウンドでだけ接続する設計なら不要。
  - Doze / Wi-Fi 省電力 / Motorola の電池最適化でソケットが切れ得る。再接続バックオフと状態表示を必須にする。
- **ネットワーク権限**: `INTERNET` のみで TCP ソケットは使える。招待ホストの検証（プライベート／ループバック／リンクローカル）をクライアント側でも行う。Android の将来バージョンでローカルネットワーク権限が導入された場合は追加対応が必要。

## 5. クライアント状態の保存（Keystore）

保存するもの: `client_id`, 再開トークン, `host`, `port`, `client_name`。テストクライアントの `client_state.json` に相当します。

参考手順:

1. AndroidKeyStore に AES-256-GCM キーを生成:
   ```kotlin
   val kg = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
   kg.init(
       KeyGenParameterSpec.Builder("engawa_pc_bridge_state", KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
           .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
           .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
           .setKeySize(256)
           .build()
   )
   kg.generateKey()
   ```
2. 状態 JSON を `Cipher.getInstance("AES/GCM/NoPadding")` で暗号化し、IV と暗号文を SharedPreferences / DataStore に保存（GCM のランダム IV は Android が生成）。
3. バックアップ対象外にする（`android:allowBackup="false"` またはバックアップルールで除外）。トークンをログ・クラッシュレポート・Analytics に出力しない。
4. ペアリング解除（「この PC を削除」）でキーと保存状態を削除する。

## 6. 重複排除とイベント検証

- **受信側の重複排除**（Python 実装と同じ）:
  - `seenEventIds`: 直近 20,000 件の `event_id` 集合（可能なら LRU）。
  - `dedupExpiry`: `dedup_key -> 受信時刻 + dedup_ttl_ms`。`attributes.dedup_key`（16 hex 文字列）と `attributes.dedup_ttl_ms` を使う。
  - 重複時は破棄するが ACK は返す。再接続後も同じストアを使う。
- **スキーマ検証**:
  - 必須フィールド: `event_id`, `session_id`, `event_type`, `media_ms`, `available_ms`, `source`, `confidence`, `entity_ids`, `attributes`, `evidence_ids`, `expires_at`, `model_version`, `state`。
  - トップレベルの追加フィールドは仕様違反（`additionalProperties: false`）。`attributes` は任意キーを許容。
  - `event_type` / `source` / `state` の列挙値は [protocol/EVENT_SCHEMA.json](../protocol/EVENT_SCHEMA.json) を参照。未知の値は破棄せずログしつつ無視する（前方互換）。
  - `confidence` は 0〜1、`available_ms >= media_ms`、`expires_at` は null または `available_ms` 以上。
- **既存 Engawa へのアダプタ写像（例）**:
  - `screen_change`（source=`ocr`）→ 画面テキスト変化イベント。`attributes.ocr.text` を既存の画面理解入力へ。
  - `importance_event` → 反応候補（話す／身を乗り出す等）のトリガー候補。`expires_at` と `attributes.change.score` を考慮。
  - `game_state` / `game_event`（`state=uncertain`）→ 参考情報。確定事実として記憶・発言に使わない。
  - `audio_event` → 音声活動の開始/終了。内容理解には使わない（レベル情報のみ）。
  - `state=retracted` が将来来た場合は `supersedes_event_id` に従い以前のイベントを無効化。
- **時刻**: `available_ms` / `expires_at` は PC 時計。ping で得た `offset(server - client)` を加えて端末時計と比較する。ループバック実測ではオフセットは 1.5ms 以内でしたが、実機では数十 ms になり得ます。

## 7. モード B を Android 側で実装する場合

1. `media_frame` の `sha256` / `bytes` / `mime` を検証。
2. 対応する `event_id` のイベント（`kind=media_frame` / `requested_frame`）と関連付け、`expires_at` を確認。
3. 端末側の既存画像認識（ML Kit OCR 等）を **必要なときだけ** 実行し、結果を既存の認知層へ渡す。
4. 画像はメモリ内で処理し、既定ではディスクに保存しない。保存する場合もユーザー設定と保持期限を設ける。
5. モード A/C のイベントで同じ画像認識を再実行しない。

## 8. 実機検証チェックリスト（本環境では未実施）

- [ ] PC と Motorola edge 40 を同じ Wi-Fi に接続（AP アイソレーション無効）。
- [ ] Windows ファイアウォールをプライベートネットワークのみ許可し、PC の LAN IP で待受。
- [ ] 招待 JSON を貼り付けてペアリング成功、`session_open`、`capture_state=observing`。
- [ ] 誤った招待／期限切れ／使用済み招待が拒否される。
- [ ] 画面 OFF → 復帰、Wi-Fi OFF → ON、機内モード → 解除で再接続できる。
- [ ] 未 ACK リプレイで同じイベントが二重表示されない（重複排除ストアが再接続をまたぐ）。
- [ ] スマホからの pause/resume、PC 側ユーザー一時停止との優先関係。
- [ ] 通信量上限（例: 60,000 B/分）で Mode B の画像が間引かれ、制御が継続する。
- [ ] 同意前・機密ウィンドウではイベントが 1 件も来ない。
- [ ] バッテリー消費・発熱・遅延（Wi-Fi 同一 AP）・長時間（1 時間以上）接続を測定。
- [ ] Android Keystore の保存状態がバックアップ・ログに漏れない。

## 9. 実装の目安とリスク

| 作業 | 目安（人日） | リスク |
|---|---:|---|
| Kotlin 暗号・フレーミング移植 + ベクタ試験 | 0.5〜1 | ラベル文字列・SPKI 形式・base64url の微妙な差。Python/C# との相互接続テストで早期検出 |
| トランスポート（Reader/Ping/ACK/再接続/状態） | 1〜2 | コルーチン取消し、ソケット半閉、Doze・Wi-Fi 省電力 |
| Keystore 状態保存・重複排除ストア | 0.5〜1 | 端末バックアップ・移行・ログ漏洩 |
| UI・既存 Engawa アダプタ | 2〜3 | 既存認知層のイベント形式との整合、バックグラウンド方針 |
| 実機検証・調整 | 1〜2 | 未検証の Wi-Fi 遅延、電池最適化、Motorola 固有設定 |

**本試作の成果物だけでは Android 実機で動く APK は完成しません。** 上記は独立した移植作業のための設計・手順であり、実施後は本リポジトリの別ブランチでレビューを受けてください。
