# 教師 VLM 出力 → Engawa 構造化イベント変換仕様（Narrative Event Profile v1）

## 1. 目的
長時間動画（5/15/30 分）を理解した大型 VLM（教師）の自由文・JSON 出力を、Android の軽量認知エンジンがオフラインで読み込み、時間検索・人物検索・根拠参照・推論状態の区別に使える **構造化イベント列** に変換する。教師モデルは Android に載せず、変換と消費は端末内の軽量処理（決定論的コンバータ＋インデックス）で行う想定。

## 2. 既存資産との関係
- **Engawa Common Event v1**（`research/real-world-cognition-lab/stage6/EVENT_SCHEMA.json`）の必須 13 フィールド（`event_id`, `session_id`, `event_type`, `media_ms`, `available_ms`, `source`, `confidence`, `entity_ids`, `attributes`, `evidence_ids`, `expires_at`, `model_version`, `state`）をそのまま維持する。
- 教師の物語理解は Common Event v1 の `event_type` 19 種だけでは表現しきれないため、**Narrative Event Profile v1**（`data/narrative_event_schema.json`）を定義し、同じエンベロープに 10 種のナラティブ `event_type` を載せる:
  `person_appearance`, `scene_state`, `action_event`, `dialogue_event`, `past_reference`, `causal_link`, `foreshadow_hint`, `prediction`, `payoff_event`, `summary`。
- 同時に **厳密な Common Event v1 投影**（`*.common.jsonl`）を出力する。`event_type` は既存 enum に写像し、`attributes.narrative_type` / `attributes.common_event_v1_type` / `attributes.text` 等を保持する。既存の Common Event v1 バリデータ・消費者は無変更で読める。

### 2.1 Common Event v1 への crosswalk
| Narrative type | Common Event v1 event_type | 既定 state | 理由 |
|---|---|---|---|
| person_appearance | visual_object | observed | 人物の出現・属性の観測記述 |
| scene_state | visual_object | observed | 場所・状況の観測記述 |
| action_event | importance_event | observed | 物語上重要な行動 |
| dialogue_event | asr_segment | observed | 発話・台詞の要約 |
| past_reference | memory_item | observed | 過去の出来事への言及（記憶参照） |
| causal_link | importance_event | **inferred** | 因果関係は動画から直接観測されない仮説 |
| foreshadow_hint | importance_event | **inferred** | 伏線の解釈は仮説 |
| prediction | importance_event | **inferred** | 未来予測は仮説 |
| payoff_event | importance_event | observed | 回収・結果の観測記述 |
| summary | importance_event | observed | 区間・全体の要約 |

- `source` は常に `"teacher_model"`（Common Event v1 の既存 enum に含まれる）。
- `state` は既存 4 値（`observed` / `inferred` / `uncertain` / `retracted`）を維持。変換器は `causal_link` / `foreshadow_hint` / `prediction` を必ず `inferred` にし、`state_reason` に仮説である旨を書く。低信頼・矛盾・撤回は上流で `uncertain` / `retracted` とし、消費者は現在事実に使わない。
- `expires_at` は null（動画内事実は時間で失効しない）。予測・伏線の「未回収」状態は `attributes.links` / 将来の `payoff_event` との照合で管理する（本研究では自動照合の本格評価は未実施、設計のみ）。

## 3. 教師への抽出指示（`gpu/lv_extract_events.py`, prompt_version `evp1`）
- 入力: タイムスタンプ付きフレーム（single は 64 枚、chunked は 5 分窓ごとに最大 16 枚）＋時間フィルタ付き字幕＋音響イベントタグ＋動画長。
- 出力: JSON 配列のみ。各要素は `{type, t:[start_s,end_s], text, entities[], confidence, evidence}`。single は 12–28 件（短編は 8–18 件）、chunked は各チャンク 4–10 件。**絶対秒（full-video seconds）** を指示。
- chunked は 5 分窓（`chunk_s=300`）ごとに抽出し、ローカル CPU で時刻順ソート・重複統合・ID 再採番・リンク解決を行う。

## 4. 決定論的コンバータ（`scripts/convert_teacher_events.py`）
入力: GPU が保存した生出力 JSON（`events_{job_id}.json`）。
処理:
1. **JSON 抽出**: コードフェンス除去、直接 JSON → 平衡括弧ブロック → 個別オブジェクト救助（salvage）の順で試行。`parse_modes`, `parsed_events_raw`, `invalid_events` を記録。
2. **型正規化**: 別名（`foreshadowing`→`foreshadow_hint` 等）を既知表で正規化。未知型は破棄し `invalid_examples` に記録（捏造しない）。
3. **時刻正規化**: `t`/`start`/`time`/`media_ms` から開始・終了秒を取り、[0, duration] に clamp。ms 様の巨大値は /1000、chunk 相対時刻は「全時刻が chunk_start 未満かつ chunk 長以内」の場合のみオフセット補正し警告を残す。欠損時刻は chunk 開始で補完し警告。
4. **信頼度**: 教師の 0–1（または 0–100%）を使用。欠損時は型別既定値（観測 0.70–0.72、過去 0.62、因果 0.50、伏線 0.45、予測 0.40、要約 0.62）と `confidence_source=converter_type_default` を記録。
5. **エンティティ**: `entities`/`participants` を正規化し `entity:slug` の `entity_ids` と `attributes.participants` を生成。
6. **ID・エンベロープ**: 時刻・型・本文で安定ソート後 `{video_id}_evt_{i:04d}`。`session_id="session:{video_id}"`、`media_ms`、`available_ms=media_ms`（オフライン replay の擬似時計）、`source="teacher_model"`、`model_version="{model}+{prompt_version}"`、`expires_at=null`。
7. **重複統合**: 同一型・`media_ms` 差 ≤15s・本文トークン Jaccard ≥0.55 を重複とし、高信頼を残す。削除件数を記録。
8. **リンク解決**: 教師が `links`（cause/effect/clue/predicts 等）にローカル ref を書いた場合、同一チャンク内 ref 対応表で `event_id` に解決。未解決は文字列のまま残す。
9. **出力**: `*.narrative.jsonl`（Narrative Event Profile v1）、`*.common.jsonl`（厳密 Common Event v1 投影）、`*.compact.txt`（軽量 TSV 風 1 行 1 イベント）、`*.events.txt`（可読タイムライン）、`*.summary.json`、集約 `conversion_summary.json`。
10. **検証**: コンバータ内蔵の必須・enum・型検査に加え、外部 `jsonschema` で narrative schema と Stage6 Common Event schema の両方を検証（結果は `jsonschema_validation.json`）。

## 5. 軽量消費側（`scripts/java/EngawaEventLite.java`）
- 純 JDK 17・外部依存なしの参照実装（Android の `org.json` 等に置換可能な最小構造）。
- `EngawaEventLite` は `*.common.jsonl` を 1 行ずつ読み、Common Event v1 の必須・enum 検証→無効行は拒否理由付きでカウント、有効イベントを `media_ms` 昇順ソートし `event_type` / `entity_id` / `state` の逆引き索引を構築。`state=retracted` と `supersedes_event_id` で上書きされたイベントを現在事実から除外。
- 提供クエリ: 時間範囲検索、エンティティ検索、型検索、本文キーワード検索。負荷試験としてイベント複製による 1k/5k/10k 件スケーリングを測る（`event_lite_java_benchmark.json`）。
- Android 実機・ART での性能は**未検証**。JVM での数値は参考値。

## 6. 保存・転送形式
- 推奨: `*.common.jsonl`（UTF-8、1 行 1 イベント）を gzip または zlib 圧縮してローカル保存。イベント本文は 1 件 25 語以内に制限し、`attributes.evidence_quote` で根拠を短く保持。
- `*.narrative.jsonl` は教師イベントの完全表現、`*.common.jsonl` が Android 既存 Consumer 向け転送形式、`*.compact.txt` は超軽量インデックス用。
- 画像・動画・生字幕はイベントに埋め込まない。生メディアは端末に配信済みである前提で、`media_ms` で再生位置にジャンプする。

## 7. 既知の限界
- 教師の幻覚・時刻ずれ・型誤分類はコンバータでは直せない（コンバータは正規化と検証のみ）。
- 因果・伏線・予測は教師の推論であり、`state=inferred` でも正しいとは限らない。イベントのみ QA の精度は教師自身のテキスト推論能力に依存する（軽量非 LLM 消費者での精度は未検証）。
- 重複統合は語彙重複ベースの簡易ヒューリスティック。リンク解決は明示 ref のみで、暗黙の伏線回収の自動対応付けは未実装。
