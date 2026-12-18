# protocol/ の出典

## EVENT_SCHEMA.json

- 出典: `Engawa-AI-Companion-for-Shared-Experiences-` の研究ブランチ `research/perception-stage6`、`research/real-world-cognition-lab/stage6/EVENT_SCHEMA.json`
- 取得元ファイルの SHA-256: `9e881a2bd4e4188d51da569f55c543dc929a631d5d747df48de1863b9ab0478c`
- 本ディレクトリのコピーの SHA-256: `9e881a2bd4e4188d51da569f55c543dc929a631d5d747df48de1863b9ab0478c`（同一・無変更）
- `$id`: `https://engawa.local/schemas/common-event-v1.json`
- 変更点: なし。コピーのみ。
- 本試作はこのスキーマの必須フィールド・列挙値・`additionalProperties: false` を遵守してイベントを生成し、受信側（`clients/receiver_client.py`）が `jsonschema` で検証します。

## 送信イベントでの属性の置き方

`EVENT_SCHEMA.json` はトップレベルに追加プロパティを許可しません（`additionalProperties: false`）。そのため、対象アプリ名・OCR 情報・フレーム差分・キャプチャ情報・重複排除キーなどはすべて `attributes` オブジェクト内に格納します。

- `attributes.target_app` / `attributes.target_process`: 対象プロセスの表示名（例: `Engawa.TargetGame`）
- `attributes.target_title`: 既定では送信しません（`send_window_title=false`）。ローカルな文書名・タブ名を漏らさないためです。
- `attributes.ocr`: `{text, lines:[{text,x,y,w,h}], line_count, engine, language, truncated, elapsed_ms}`
- `attributes.change`: `{mean_abs_diff, changed_fraction, score, first_frame, frames_since_session_start}`
- `attributes.capture`: `{width, height, mode, fps_mode, target_fps, interval_ms, frame_seq, capture_ms, diff_ms}`
- `attributes.kind`: イベントの細分類（`ocr_snapshot`, `ocr_text_changed`, `pixel_change`, `high_screen_change`, `media_frame`, `requested_frame`, `hud_state_prediction`, `hud_event_prediction`, `audio_activity_started`, `audio_activity_summary`, `audio_activity_ended`）
- `attributes.dedup_key`: 意味キーの SHA-256 先頭 16 hex（元の OCR テキスト等は含めない）
- `attributes.dedup_ttl_ms`: 重複排除の有効期間
- `attributes.entities`: 関連エンティティの配列（`{id, kind, label}`）。人物同定は行わないため `person` は生成しません。
- `attributes.pipeline_confidence`: 信頼度の意味（校正済み確率ではないことの明記）

## ライセンスに関する注意

Stage6 の重みファイル（`s6_game_hud_cnn.onnx` 等）は本ブランチに含めていません。Stage6 の `LICENSE_AUDIT.md` / `MODEL_COMPARISON.csv` にあるとおり、MOT17 由来 ReID、ESC-50 由来音声モデルは非商用研究限定、ゲーム HUD CNN は自己作成合成データ由来の研究試作です。本試作はローカルに存在する Stage6 worktree の重みを読み取り専用で参照するだけで、再配布しません。
