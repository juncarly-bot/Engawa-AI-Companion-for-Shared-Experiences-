# LICENSE_AUDIT.md — ライセンス・出典監査

## 1. 本ラボの新規コード

- `java/src/dev/engawa/cognitive/**`（memory, extract, adapt, persona, learn, CognitiveArchitecture）
- `java/bench/dev/engawa/cognitive/**`, `java/test/dev/engawa/cognitive/**`
- `world_model/dwb/raw_extract.py`, `world_model/bench/synth_raw.py`, `world_model/bench/evaluate_world_stage2.py`,
  `world_model/tests/test_raw_extract.py`
- `scripts/generate_stage3_suite.py`, `scripts/analyze_verifier.py`, `scripts/build_tables.py`, `scripts/update_checksums.py`
- すべて Engawa プロジェクト内で新規作成。外部コードのコピー・外部モデル重みなし。
- ライセンスはリポジトリ本体のライセンスに従う（`RIGHTS_AND_DISTRIBUTION.md` / ルート README を参照）。

## 2. 既存研究からの再利用（同一リポジトリ内）

| パス | 出典ブランチ / commit | 内容 |
|---|---|---|
| `java/src/dev/engawa/episodic/**`, `java/test/.../episodic/Stage1TestSuite.java`, `java/bench/.../episodic/**`, `scripts/{prepare_*,train_reranker,summarize_results,compare_stage7_hold,build_hold_schema_suite,encode_external_vectors}.py` | `research/episodic-memory-stage2` (`785f42f`) | Stage 2 ベースライン・回帰テスト・データ準備。Stage 3 と比較するため無改変コピー。 |
| `world_model/dwb/**` (既存ファイル) | `research/dynamic-world-belief-lab` (`9d1a17d`) | 既存 Python 世界モデル。本ラボで `raw_extract.py` を追加。 |
| `java/src/dev/engawa/world/**`, `java/test/.../world/**` | `research/dynamic-world-belief-lab` (`9d1a17d`) | 既存 Java WorldModel core。無改変コピー。 |
| `world_model/bench/{evaluate_*,synth_world}.py`, `world_model/data/**` | 同 `9d1a17d` | 既存評価ハーネスとデータ（合成 / Stage7 / Aozora 注釈 / long-video 弱教師）。 |
| `world_model/data/long_video/**` | 元は `research/long-video-teacher-lab` 由来 | Long-Video Teacher Lab の narrative events / evidence quotes（弱教師ラベル）。 |

いずれも同一プロジェクト内の研究資産の再利用であり、出典を上記に記録。既存研究ブランチ自体は変更していない。

## 3. データ・第三者ソフトウェア

| 項目 | ライセンス / 条件 | コミット状況 |
|---|---|---|
| LongMemEval-cleaned (`xiaowu0162/longmemeval-cleaned`, revision `98d7416c24c778c2fee6e6f3006e7a073259d48f`) | MIT | 生データ非コミット。`scripts/prepare_longmemeval.py` に取得・SHA-256 検証。 |
| LoCoMo (`locomo10.json`) | CC-BY-NC-4.0 | 生データ非コミット。Stage 3 未再評価。 |
| Aozora Bunko 4 作品（蜘蛛の糸, 藪の中, 走れメロス, 注文の多い料理店） | パブリックドメイン（著作権切れ） | 原文 HTML 非コミット。既存注釈 JSON（短い原文引用含む）のみ `world_model/data/aozora/` にコミット。 |
| Long-video teacher event fixtures | 既存ラボの派生物（元動画は公開 YouTube、権利は各権利者） | 既存ラボの派生 JSONL をコピー。生動画・音声・モデル重みは含まない。 |
| SQLite JDBC 3.46.1.3 | Apache-2.0 | 一時領域のみ、非コミット。 |
| SLF4J 2.0.16 (api/nop) | MIT | 一時領域のみ、非コミット。 |
| Python 標準ライブラリ | PSF | 使用のみ。 |
| Stage 5 凍結蒸留モデル（YOLO/ONNX/談話モデル等） | — | **再採用・コピーなし**。 |
| Astra 封印データ | — | **不使用**。 |
| 外部埋め込みモデル (potion-multilingual-128M) | Stage 2 で一時利用の記録のみ | 本ラボでは未使用・重み非コミット。 |

## 4. 個人情報・プライバシー

- 実ユーザー、個人情報、非公開会話、位置情報、連絡先は一切使用・保存していない。
- 合成ユーザー・合成学習者・合成シナリオのみ。公開データは上記の公開研究データセット/パブリックドメイン作品。
- 生データ・外部 jar・モデル重み・APK はコミットしていない。

## 5. 制約遵守チェック

- 有料 API 0 回、GPU 使用なし、Colab 不使用、CPU のみ。
- Android 本体 (`engawa/`)・`main`・既存研究ブランチは未変更。
- Astra 封印データ不使用、Stage 5 凍結蒸留モデル不採用。
- 合成評価と実データ評価を各レポートで明確に分離。
