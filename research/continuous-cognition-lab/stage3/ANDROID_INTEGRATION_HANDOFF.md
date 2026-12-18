# Stage 3 Android 統合への引継ぎ

> **注意**: Android 本体（`feature/perception-integration` 系、`engawa/` 等）は本 Stage で**一切変更していない**。Android 実機評価・計測も**未実施**。以下は移植可能な研究知見と手順の文書化であり、実装済み・検証済みを意味しない。

## 1. すぐ移植価値が高い知見（根拠付き）
1. **IDF1/再登場識別のための Kalman+IoU+appearance 統合**
   - 合成 MOT で `combined` IDF1 .930 / HOTA .945 / IDSW 0.94 / 再登場識別 .813 / 人物混同 .034、`kalman_iou` は IDF1 .782・再登場 0.0、`appearance` 単独は IDF1 .619・IDSW 135.8。**見た目だけ・運動だけのどちらも不十分**（`OBJECT_TRACKING_REPORT.md`）。
   - ただし実映像・実埋め込み・検出誤差の検証は未実施。まずは軽量埋め込みの on-device ベンチが必要。
2. **即時 VAD による発話抑制ゲート（2 段階応答＋VAD）**
   - ASR 遅延＋15% 欠落条件で割り込み率 .300→**.000**、重要カバー率 .833 維持、反復違反 0（`AUTONOMOUS_REACTION_REPORT.md`）。
   - VAD は理想化 proxy（遅延 0・誤検出なし）。実機の VAD 誤検出・電池・プライバシー（発話を保存しない設計）を検証してから導入。
3. **gzip 非破壊アーカイブ＋質問時 top5 再水和＋再ランキング**
   - アクティブのみでは detail_hit .530・順序 .333・低重要記憶 0 だが、再水和で .882 / .830 / .849 に回復。ストレージは生 JSON 比 .772（アーカイブ単体 gzip 圧縮率 90.9%）（`MEMORY_REHYDRATION_REPORT.md`）。
   - 再水和は「検索したアーカイブを通常ランキングへ戻して再評価」する方式が必須。単純な RRF 融合では効果が出なかった。
   - 数値スパン保持 .63 は未解決。
4. **型フィルタと因果・伏線リゾルバ（M_v3 のロジック）**
   - 公開パイロットで M_v3 work_equal .860（M_v1 .853）。no_type は .798 に低下。
   - `cause` 辺・目標の有効期間 (`valid_from/valid_to`, `cap_pos`, `now_ms`) を使う因果/目的解決、effect+cause 本文のモチーフ照合による伏線解決。効果は小規模・探索的（causal 14 問中 +1、foreshadow 3 問中 +1）なので過大評価しない。
5. **記憶価値・remember 判定の過剰バイアス対策**
   - v1 教師の remember=true 93.0% は過剰。v2 プロンプトで 51.0%（多様データ 28.0%）に低下。端末内ルールで「永続的事実のみ true」を維持。
6. **採用すべきでない技術（現時点）**
   - 即時発話（割り込み率 1.000、反復違反 4.0）。
   - dHash 単独の画面変化検出（Recall .26）。
   - 蒸留モデル単独での実運用判断（source グループ/OOD F1 .29〜.57、ランダム CV からの大幅低下）。
   - 音声教師の詳細書き起こしの直接利用（FLEURS 10 本で bigram Jaccard .139、国・効果音の誤り）。
   - 大規模モデル（Qwen3-VL 8B / Qwen2-Audio 7B）の端末常駐（L4 で 16.5〜16.8 GB VRAM）。

## 2. 移植時のデータスキーマ（Stage2 から継続）
- `recorded_at` / `available_ms`, `pos` / `media_ms`, `valid_from`, `valid_to`, `kind`, `holder`, `source`, `confidence`, `importance`, `emotion`, `cause_id`, `outcome_of`, `summary_of`, `modality`, `deleted`。
- 可視性は `available_ms <= now_ms && media_ms <= cap_ms`（先読み禁止）。
- 削除は `summary_of` を辿っての連鎖削除＋DB 再オープンで再出現 0（合成で 5 seed × 20 件削除、再出現 0／再読込後 0）。

## 3. 未実施・検証が必要な項目
- Android 実機・JVM での推論速度・RAM・電池・ストレージ計測は未実施。
- 実カメラ/画面キャプチャでの追跡・画面変化検出・音声 VAD/ASR の検証は未実施。
- 端末内汎用 LLM は不使用（Qwen 系は Colab L4 の教師生成のみ）。オフライン小型蒸留モデルの端末内評価も未実施。
- したがって本引継ぎは「研究知見」であり、Android 本体へのマージや本番判断は別途検証を要する。
