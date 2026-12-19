# Stage 8 動的シーングラフレポート（TEMPORAL_SCENE_GRAPH_REPORT）

- 実行: `gpu/s8_tracking.py` 内のシーングラフ節（Colab T4、4動画で計約37秒）、結果: `results/tracking/scene_graph_s8.json`, `scene_graph_events.jsonl`（221イベント）, `relation_review_candidates.csv`（58候補）
- **性質**: 実動画フレームに対する COCO 事前学習 YOLO11s の検出と幾何ヒューリスティックによる関係抽出。**人手アノテーションされた関係GTは存在しないため、関係抽出の Precision/Recall は未評価**。関係候補は人間レビュー用CSVに分離した。生フレームは非コミット。

## 1. パイプライン
- 動画・区間: `night`（Night of the Living Dead, 30–90s, 実写映画, 2fps 120フレーム）、`sintel`（Sintel, 30–90s, 3Dアニメ, 120フレーム）、`0ad_test`（0 A.D. ゲームプレイ, 0–90s, 180フレーム）、`supertux`（SuperTux, 0–90s, 180フレーム）。ffmpeg で 640×360 2fps にデコード。
- 検出: YOLO11s COCO（Ultralytics, `yolo11s.pt`）640px, conf .25, max_det 60, T4。人物（person）と主要物体（bottle, cup, cell phone, laptop, book, bag, chair, tv, clock 等 29 クラス）を保持。
- 追跡: S8Tracker の ByteTrack 風 IoU トラッカー（score_high .25, score_low .1, max_age 6 detection steps, iou .3, ReIDなし・CMCなし）で人物・物体にID付与。
- 関係・イベント生成（すべてストリーミング、フレーム毎）:
  1. `near`（人物間）: 中心距離 < 0.18×画面対角。新規成立時に observed イベント（confidence = 0.5 + (0.18−dist)×2, 上限 .95）。
  2. `interacts_with`（人物–物体）: 物体中心が人物BBox拡張10%内、または IoU ≥ .08。新規成立時に observed。
  3. `conversation_subject_proxy_changed`（人物–人物）: 最も画面中心に近い人物が変化したとき。**inferred（confidence .35）**、根拠は「中心人物proxyのみ（音声・ダイアリゼーションなし）」と evidence に明記。
  4. `present_in_segment`: 各トラックの出現区間（観測）、可視フレーム数とギャップ数。
- 出力形式: `event_id, video_id, domain, type, t_start, t_end, provenance(observed|inferred), confidence, subject{id,type}, predicate, object{id,type}|null, evidence{...}`。Common Event v1 の `event_type`（person_track / visual_object / importance_event 等）・`state`（observed/inferred）・`media_ms`・`entity_ids` へ対応づけ可能な設計だが、**シーングラフJSONL自体の Common Event v1 スキーマ検証は未実施**（教師イベント・保留v4側では実施）。DeepSeek 側世界モデルへの接続は未接続（構造化イベント出力まで）。

## 2. 実測結果
| 動画 | ドメイン | 秒 | フレーム | ユニークトラック | イベント数 | YOLO ms/frame | トラッカー ms/frame | 合計 ms/frame |
|---|---|---:|---:|---:|---:|---:|---:|---:|
| night | 実写映画 | 60 | 120 | **0** | **0** | 12.7 | 0.015 | 12.7 |
| sintel | 3Dアニメ | 60 | 120 | 32 | 61 | 11.5 | 0.12 | 11.6 |
| 0ad_test | RTSゲーム | 90 | 180 | 62 | 123 | 11.7 | 0.063 | 11.8 |
| supertux | 2Dゲーム | 90 | 180 | 37 | 37 | 14.7 | 0.054 | 14.8 |
| 合計 | — | 300 | 600 | 131 | **221** | 11.5–14.7 | 0.015–0.12 | 11.6–14.8 |

- provenance: **observed 189 / inferred 32**（inferred は会話主体proxyのみ）。
- 述語別件数: `present_in_segment` 131、`near` 54、`interacts_with` **4**、`conversation_subject_proxy_changed` 32。
- 動画別内訳: sintel near 11 / interacts 4 / proxy 14 / presence 32、0 A.D. near 43 / proxy 18 / presence 62、Supertux presence 37、night 0。
- 処理時間: YOLO11s COCO 640px が 11.5–14.7 ms/frame（T4、GPU同期込み・フレームデコード/リサイズ除く）、トラッカー 0.02–0.12 ms/frame。**画面取得（ffmpegデコード）を含む合計は未計測**（T4 GPU上の検出・追跡のみ）。
- **失敗・観測事項**:
  - `night`（30–90s）は人物検出0で、イベント0。暗い実写・低解像度360pで YOLO11s COCO conf .25 が人物を検出できなかった（night の別区間や高解像度・低閾値なら検出可能性があるが未検証）。
  - `supertux` は 90秒で37トラック＝人物クラスが2Dスプライト/背景に誤検出されている可能性が高い（ゲーム画面へのCOCO人物検出器のドメインギャップ）。0 A.D. の62トラックもゲーム内キャラクター/UIへの検出で、実際の人物ではない。
  - `interacts_with` は4件のみ（手元・保持の幾何判定が保守的で、アニメ・ゲームでは物体検出漏れも多い）。
  - 「接近・離脱・移動」の時系列変化（approaching/separating）と「状態変化（HUD/OCR）」は**未実装**（near の成立イベントのみ）。`near` は成立時のみで終了時刻は固定+0.5s（関係の継続区間を厳密に追跡していない）。
  - 関係の正解率は未評価。レビュー候補58件（CSV、status=pending_human_review）を人手確認用に出力したが、Stage8 内で人手確認は実施していない。
- **判定**: 構造化イベント出力（observed/inferred分離、時刻・エンティティ・根拠付き）と処理時間の実測は達成。関係抽出の P/R 評価、実写映画でのロバスト検出、接近/離脱・行動主体/対象・状態変化の抽出は未達または未実施。
