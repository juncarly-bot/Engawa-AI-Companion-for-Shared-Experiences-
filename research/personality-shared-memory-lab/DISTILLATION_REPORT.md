# 蒸留・軽量モデルレポート（DISTILLATION_REPORT）

- 実行: `engawa_psm/tiny_models.py`, `scripts/export_parity_vectors.py`, `java/TinyLinearModel.java`。CPU のみ、新規 GPU 学習なし。**合成の代理ラベル/合成正解に基づく**軽量モデルであり、実 LLM 教師からの蒸留は A100 未割当のため未実施（別途 `TEACHER_GENERATION_REPORT.md`）。
- 出力形式: JSON（重み float + 対称 int8 量子化重み/scale）と TSV（Java パリティ検証用）。全モデルの JSON 合計 **4268 bytes**（4.3KB 未満、各 0.1–2MB 目標内）。

| モデル | 重み数 | JSON bytes | KB | int8量子化 max score error | 主な評価（合成） |
|---|---|---|---|---|---|
| humor_gate | 14 | 930 | 0.91 | 0.00341255 | {"n_train": 51, "n_test": 21, "accuracy": 0.8571, "macro_f1": 0.8571, "auc": 1.0} |
| humor_candidate | 25 | 1438 | 1.4 | 0.02756091 | {"n_train_scenarios": 51, "n_test_scenarios": 21, "mean_score_ratio_to_oracle": 0.9624, "unsafe_humor_rate_after_guard": 0.0} |
| memory_reranker | 16 | 1073 | 1.05 | 0.18794086 | {"n_train_candidates": 1404, "positive_rate_train": 0.0641, "test_answerable_session_hit@10": 0.9844, "test_answerable_evidence_hit@10": 0.9 |
| reflection_selector | 12 | 827 | 0.81 | 0.00567921 | {"n_train_candidates": 180, "train_accuracy": 1.0} |

- **パリティ検証**: 純 Java の `TinyLinearModel`（外部依存ゼロ）で 4 モデル×4 ベクトル=16 ベクトルを検証し、float 最大誤差 0.00000018 未満、int8 最大誤差 0.00000004 未満で全合格（`models/exported/parity_vectors.tsv`）。Java は float 演算のため許容差 1e-4 を設定。
- **量子化の注意**: `memory_reranker` は重みレンジが大きく、対称 per-vector int8 でスコア最大誤差 **0.18794086** と大きい。推論は float32 のまま小さい（JSON 1KB）ので、メモリ reranker は量子化せず float で持つ方が安全。ユーモア候補選択も誤差 0.0276 とやや大きい。ゲートと反省選択は 0.006 未満。
- **MLP 比較**: 隠れ 8 の小型 MLP は 217 パラメータ、ユーモア候補選択 oracle 比 0.989（HistGradientBoosting は 0.9624）。線形モデルで桁違いの容量差はないが、学習データが合成のため過信しない。
- **検索モデル容量**: model2vec `potion-multilingual-128M` は 512MB（int8 版でも 130MB）で APK 目標 5–30MB を超過し、LoCoMo/合成の結果も lexical を大きく超えなかった（MEMORY_RETRIEVAL_REPORT）。100k 埋め込み行列は 97.66MB（256 次元 float32）。したがって**巨大埋め込みの同梱は不採用**、既存 Java Stage3 lexical compact store + 小型 reranker（1KB）を基本とし、意味検索はオプション/端末外/軽量ハッシュ特徴として別途検証する。
- **Android 実機未検証**: 推論時間・RAM・APK 増加はデスクトップ/CPU のみ。Java パリティは線形モデルのみで、SQLite・Android 実機接続は未実施。

## 付録: メモリ検索スケール（デスクトップ Python）
| n | FTS p95 ms | semantic p95 ms | hybrid p95 ms | embed MB | FTS DB bytes |
|---|---|---|---|---|---|
| 1000 | 2.769 | 0.672 | 4.251 | 0.98 | 319488 |
| 10000 | 18.558 | 1.562 | 20.884 | 9.77 | 2752512 |
| 30000 | 52.486 | 3.035 | 54.547 | 29.3 | 8224768 |
| 100000 | 202.766 | 6.13 | 187.59 | 97.66 | 27389952 |
