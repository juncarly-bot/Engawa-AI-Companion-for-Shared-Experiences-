# 認知イベント統合（Phase 9 item 1）

視覚・聴覚・記憶・会話・感情を共通イベント形式で接続する。既存の `PerceptionPacket v1` / `SceneEvent` / `PlaybackWords.Result` / `AutonomyBridge.Observation` は壊さず、アダプター経由で `CognitionEvent` に変換する。

## 1. 共通形式

| フィールド | 意味 |
|---|---|
| `event_id` | bus が採番する単調増加 ID |
| `session_id` | `app|work` など。発言・画面・記憶を同じ共同体験で束ねる |
| `event_type` | `victory_or_clear` などの PerceptionPacket 語彙、SceneEvent 種別、`speech`、`user_statement`、`audio_hit`、`retraction` |
| `media_ms` | 内容が起きた時刻（再生・発話区間の開始）。遅延 ASR でもここは変えない |
| `available_ms` | データが利用可能になった時刻（遅延到着の検出に使う） |
| `source` | `perception` / `scene` / `asr` / `yamnet` / `user` / `review` |
| `confidence` | 0..1 |
| `entity_ids` | 認識人物・作品など最大 4 件 |
| `attributes` | 事実・状態・再生区間などの小さなキー値（生の画像・PCM は入れない） |
| `evidence_ids` | 元の事実・ASR 区間・SceneEvent fingerprint |
| `expires_at` | 情報の有効期限（静止・字幕・音響で短く、発言・記憶候補で長く） |
| `model_version` | 生成元の版（`perception-v1`, `sensevoice-v1`, `yamnet-v1`, `scene-v1`, `user-v1`） |
| `state` | `observed` / `inferred` / `uncertain` / `retracted` |

## 2. `CognitionEventBus` の機能

- **重複統合**: `session|event_type|media_ms(100ms バケット)|source` で同一時刻の重複を検出。同一内容は `DUPLICATE`、追加の証拠・エンティティ・属性があれば `MERGED` として証拠集合を統合し confidence は最大、state は最も慎重なもの（retracted > uncertain > observed > inferred）を採る。
- **時系列整列**: `active(now, mediaCap)` は `available_ms <= now` かつ `media_ms <= mediaCap` かつ未期限・未取消のものだけを `media_ms` 順で返す。先読み（未来の展開）は `REJECTED_FUTURE_MEDIA` で拒否。
- **遅延 ASR/API 結果**: `available_ms - media_ms >= 2000ms` を `late` として計数しつつ、内容時刻 `media_ms` で整列。`PlaybackWords.Result.startMs()` を保持する。
- **期限**: `expires_at <= now` は `active` から除外し、`expire(now)` でメモリから削除する。
- **矛盾検出**: 同一 session・±1500ms で同じ `claim` に異なる `claim_value`、または `victory_or_clear` と `defeat_or_ko` が競合した場合、両方を `uncertain` に落とし `contradictions++`。断定発言・確定記憶には使わない。
- **取消**: `retract(eventId)` または `retraction(...)` マーカー（`target_event_id`）で既存イベントを `retracted` にし、以後 `active` に現れない。
- **容量制限**: 既定 512 件（最小 8）。上限超過時は最も古いエントリを追い出し `evicted++`。長時間利用でもメモリが単調増加しない。
- **メトリクス**: `Stats.summary()` に offered / active / capacity / merged / dup / late / expired / evicted / retracted / contradictions / rejectedFuture / rejectedExpired / observed / inferred / uncertain を数値のみで出す。

## 3. アダプターと実機接続

- `fromPacket(PerceptionPacket, sessionId, availableMs)`: `observedFacts` を証拠に、conflict/高不確実性は `uncertain`。感情推定は `emotion_hypothesis` 属性に留め、事実にしない。
- `fromScene(SceneEvent, ...)`: 画面・音響・端末イベント。`observed=false` は `inferred`。静止は寿命 10 秒。
- `fromSpeech(...)`: SenseVoice の区間 `[start,end]` を `media_ms`、配信時刻を `available_ms` にし、生音声は入れずテキストは 160 コードポイント以内の一時属性に留める。
- `fromUserText(...)`: ユーザー明示情報は `observed` + `user_stated=true` で推測と区別する。

`MuseOverlay` は `rememberFrame` で SceneEvent / PerceptionPacket を、`acoustic` で YAMNet ヒットを、`words` で遅延 ASR を、`sharedComment` でユーザー発言を bus に offer する。`clearAudio` / `resetScene` でクリアし、`debugReport()` に `Stats.summary()` を表示する（画面テキストは含まない）。

## 4. テスト

- `CognitionEventBusTest`: 重複統合、時系列・遅延 ASR、未来/期限拒否、取消、矛盾（claim と勝敗）、容量上限、アダプターのフィールドと状態。
- `Phase9LongRunTest` / `Phase9DeviceTest`: 30/60/120 分相当の連続イベントで queue 容量・期限切れ・追い出し・メモリが有界であることを確認。
