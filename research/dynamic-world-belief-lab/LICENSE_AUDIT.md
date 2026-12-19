# ライセンス監査（LICENSE_AUDIT）

- 本書は研究室内の自己監査であり、法的助言ではない。
- 本研究は既存の研究ブランチ・worktree を**参照のみ**（読み取り）し、変更していない。コミットしたのは `research/dynamic-world-belief-lab/` 配下の新規成果物のみ。

## 1. データ・出典

| データ | 出典・コミット | ライセンス / 根拠 | 本研究での扱い |
|---|---|---|---|
| Stage 7 世界モデル QA・シナリオ・参照結果 | `3c7b114` `research/real-world-cognition-lab/stage7/results/world_model_s7_*` | 同リポジトリの研究生成物（テンプレート生成の合成データ）。外部著作物なし。 | `data/stage7/` に SHA-256 を保って複製。参照値として `reference_stage7_published` に収録。 |
| Long-Video Teacher Lab イベント fixture | `669436f` `research/long-video-teacher-lab/event_fixtures/*.narrative.jsonl`, `data/narrative_event_schema.json` | 同リポジトリの研究生成物。教師 VLM（Qwen3-VL-4B、研究用ローカル実行）の出力を決定論的変換したもの。元動画・生メディアは含まない。 | `data/long_video/` に複製（12 narrative + conversion_summary + schema）。 |
| 青空文庫 4 作品（蜘蛛の糸・藪の中・走れメロス・注文の多い料理店） | `https://www.aozora.gr.jp/` の公開 HTML（URL・SHA-256 は `data/aozora/aozora_manifest.json`） | 著者没後 70 年超のパブリックドメイン（芥川龍之介 1927 没、太宰治 1948 没、宮沢賢治 1933 没）。青空文庫の公開カードを出典明記。 | 原典 HTML・本文はコミットせず、研究用に著者が作成した**構造化イベント 125 件・QA 60 問・要約**のみを `data/aozora/*.json` に保存。 |
| 既存 Episodic Memory / Personality Lab | `49727d0` / `251edd1` | 同リポジトリの研究生成物 | 参照のみ。データ・コードのコピーなし（Java の `Json.java` のみ同リポジトリ内の姉妹研究ラボから流用し、ヘッダに明記）。 |

## 2. コード・依存

| 項目 | 内容 |
|---|---|
| Python | 標準ライブラリのみ（`json`, `math`, `random`, `hashlib`, `gzip`, `ctypes`, `tracemalloc`, `argparse` 等）。サードパーティ依存なし。 |
| Java | JDK 17 標準ライブラリのみ。`Json.java` は同リポジトリ `research/episodic-memory-relationship/java/src/dev/engawa/episodic/Json.java` を流用（同リポジトリ内・ヘッダに明記）。 |
| 外部モデル・重み | なし（教師 VLM の再実行なし）。 |
| 有料 API / クラウド | 0 回。Colab 未使用。 |
| 封印データ（Astra 等） | 未アクセス。 |

## 3. 制約の遵守

- Android 本体 `engawa/`、`main`、既存研究ブランチ/worktree: **未変更**。
- 生メディア・個人情報・認証情報: 含まない。
- 研究倫理: 青空文庫注釈は単一注釈者（AI 研究者）によるもので、人手検証なしを `aozora_manifest.json` と各レポートに明記。長編動画ラベルは教師モデル由来の弱い代理であり人手 GT ではないことを明記。
