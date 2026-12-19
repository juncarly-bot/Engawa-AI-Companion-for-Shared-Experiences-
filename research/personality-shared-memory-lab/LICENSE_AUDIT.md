# ライセンス監査（LICENSE_AUDIT）

- 監査日: 2026-12-20
- 対象ブランチ: `research/personality-shared-memory-gpu-lab`（worktree: `Temp/opencode/psm-gpu-lab`）
- 方針: 有料 API 0、公開データ・公開モデルのみ。生データ・大型モデル重みはリポジトリに保存せず、出典・ライセンス・取得条件・サイズ・ハッシュ/URL を記録する。研究ブランチ全体・他 worktree は変更しない。

## 1. 使用・参照したデータとライセンス

| データ | 利用 | ライセンス（確認元） | 生データ保存 | 備考 |
|---|---|---|---|---|
| **LongMemEval cleaned** | 参照のみ（先行 Engawa Stage3 の数値を監査） | **MIT**（GitHub `xiaowu0162/LongMemEval/LICENSE`、HF `xiaowu0162/longmemeval-cleaned` タグ） | なし（277MB/2.7GB のため本ラボ未取得） | 先行 Stage3 は S cleaned 500 問を既閲覧。本ラボは新規独立評価と称さない。 |
| **LoCoMo** | 検索のみ評価（`scripts/eval_locomo.py`） | **CC BY-NC 4.0**（GitHub `snap-research/LoCoMo/LICENSE.txt` は Attribution-NonCommercial 4.0、HF `mteb/LoCoMo` も cc-by-nc-4.0） | なし（`Temp/opencode/psm_raw_locomo10.json` 2,805,274 B に一時保存のみ） | 非商用・研究限定。研究目的の分析のみ、データ再配布なし。論文中の引用・出典表示を維持する。 |
| **PersonaMem（v1/v2/v3）** | ライセンス・設計のみ監査 | コード **MIT**。HF: v1 `mit`、v2 `cc-by-4.0`、v3 `cc-by-nc-4.0` | なし | バージョンでデータライセンスが異なる。v3 は非商用。利用時はバージョン固定と出典明記が必要。 |
| **Stage 8 研究データ** | 既存研究の参照のみ（本研究で再取得なし） | ESC-50 CC BY-NC 4.0、FSD50K CC0/CC-BY、Blender CC-BY、ゲーム動画 GPL/CC BY-SA、MOT17 research-only、LongVideoBench CC-BY-NC-SA 等 | なし | 研究ブランチ `research/active-perception-stage8` (`7b54684`) は変更しない。本研究は Stage 8 知覚モデルを新規に再配布しない。 |
| **合成データ**（本ラボ生成: memories/queries/prompts/scenarios/results） | 本研究の評価・学習・レポート | 本プロジェクトの研究成果物（自作・合成、実在個人データなし） | 保存可（`data/synthetic/`, `data/teacher/`, `results/`） | 実在のユーザー会話・個人情報・秘密情報は含まない。合成であることを各ファイルに明記。 |

## 2. 使用・参照したモデル・OSS

| モデル / ソフトウェア | ライセンス（確認元） | 取得・保存 | 備考 |
|---|---|---|---|
| **Qwen/Qwen3-0.6B** | **Apache-2.0**（HF モデル API タグ） | CPU Colab VM 上でのみダウンロード・推論。重みはリポジトリ非保存 | パイロット教師候補（CPU 代替）。出力テキストのみ結果に保存。 |
| **Qwen/Qwen3-1.7B** | **Apache-2.0** | CPU Colab VM 上のみ。重み非保存 | 同上（実行・結果は `results/teacher/` 参照）。 |
| **Qwen/Qwen3-14B / 32B** | **Apache-2.0**（HF タグ） | 未取得（A100 割当拒否） | 将来 A100 で比較予定。 |
| **google/gemma-3-27b-it** | **Gemma Terms of Use**（gated） | 未取得（ライセンス同意・A100 未実施） | 利用には Google の規約同意が必要。研究でも再配布条件に注意。 |
| **minishlab/potion-multilingual-128M** | **MIT**（HF モデルカード/タグ） | ローカル一時キャッシュ `Temp/opencode/hf_cache` のみ。リポジトリ非保存 | 研究用埋め込み評価。512MB のため Android 非同梱。モデルカードの MIT 表示に従う。 |
| **model2vec** | MIT（PyPI パッケージ） | ローカル環境にインストール | 研究評価のみ。APK 非搭載。 |
| **scikit-learn / scipy / numpy** | BSD-3-Clause / BSD-3-Clause / BSD-3-Clause | ローカル CPU 環境 | 研究・小型モデル学習のみ。Android 非同梱。 |
| **SQLite / sqlite3 (FTS5)** | Public Domain（SQLite）／Python stdlib | Python 標準 | 研究評価・パリティ用。 |
| **OpenJDK 17 (javac/java)** | GPLv2 with Classpath Exception | 研究検証（`java/TinyLinearModel.java`）のみ | Android アプリへの同梱なし。 |
| **既存 Engawa コード**（`eb378c5`） | プロジェクト既存条件（`ASSET_LICENSE.md`, `RIGHTS_AND_DISTRIBUTION.md`） | 参照・変更なし | 本研究は `research/personality-shared-memory-lab/` 配下の成果物追加のみ。 |
| **SpontaneousSpeechGate 研究モジュール** | プロジェクト研究成果物 | 参照のみ | 研究ブランチ・他 worktree は未変更。 |

## 3. ライセンス上の注意点・禁止事項

- **LoCoMo は CC BY-NC 4.0**: 商用利用不可。本ラボの結果は研究目的の検索評価に限定し、データ本体を再配布しない。LoCoMo の数値・引用を公開する場合も出典とライセンスを明記する。
- **PersonaMem はバージョン依存**: v3 は CC-BY-NC-4.0。コードの MIT とデータのライセンスを混同しない。
- **Gemma 3**: Gemma Terms of Use は gated。同意・利用制限（派生モデル・配布条件）を確認せずに重みを取得・同梱しない。
- **Qwen3 出力**: Apache-2.0 モデルの生成物を研究データとして保存するが、**教師出力を真実・正解として無条件に扱わない**。生成物の再配布・商用利用時はモデルカードと適用される規約を確認する。
- **model2vec 128M**: MIT だが 512MB 重量。ライセンス上同梱可能でも APK 容量・学習元データ条件（モデルカード記載）を別途確認する。本研究では非同梱。
- **既存 Stage 7/8 の制限物**（ESC-50 非商用音響生徒、MOT17/AGPL YOLO、LongVideoBench CC-BY-NC-SA 等）は本研究に取り込まない・再配布しない。
- **キャラクター素材・名称**: 既存 `ASSET_LICENSE.md` / `RIGHTS_AND_DISTRIBUTION.md` を変更しない。新規素材・新規キャラクターは追加しない（本ラボは研究テキストのみ）。
- **個人情報**: 実在ユーザーの会話・秘密・認証情報は不使用。LoCoMo は公開研究データだが、引用例では短い範囲に留める。
- **有料 API**: 0 回。DeepSeek API 等の外部商用 API は呼び出していない。

## 4. 成果物のライセンス区分

- `research/personality-shared-memory-lab/` の自作コード・合成データ・レポート・小型モデル（`models/exported/`）は本プロジェクトの研究成果物。外部データ・外部モデルの再配布物は含まない。
- `results/teacher/*` は Qwen3 モデルの生成テキスト（合成プロンプトに対する応答）であり、モデル重みは含まない。
- 引用した公開ベンチマークの数値・ライセンス名は出典明記の上で報告のみに使用。
