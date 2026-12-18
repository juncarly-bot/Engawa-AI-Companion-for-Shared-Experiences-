# ライセンス・出典監査（自己監査）

最終更新: 2026-12-19。法的助言ではなく、利用データ・依存・既存研究の出典を記録する自己監査です。

## 1. 研究で使用したデータ

| データ | 出典・固定 | ライセンス | リポジトリ保存 | 用途 |
|---|---|---|---|---|
| 合成ベンチマーク（`SyntheticGenerator`） | 本研究で新規生成（seed 42/101/202/303/404、すべて創作テキスト、実在人物・個人情報なし） | 本研究の自作 | コード・集計結果・サンプルのみ。生成データ本体は実行時のみ | 主評価（1/7/30/90/365/730 日、1万/10万件、比較・アブレーション） |
| LongMemEval-cleaned | Hugging Face `xiaowu0162/longmemeval-cleaned`、revision `98d7416c24c778c2fee6e6f3006e7a073259d48f`。`longmemeval_oracle.json` SHA-256 `821a2034…8620c`、`longmemeval_s_cleaned.json` SHA-256 `d6f21ea9…a442` | **MIT**（データセットカード / LongMemEval リポジトリ） | **生データ・変換 JSONL は非コミット**（一時ディレクトリのみ）。集計結果・失敗サンプルの短い抜粋のみ `results/public/` | 公開実データ評価（会話記憶検索・棄権、英語）。しきい値調整には不使用 |
| 青空文庫「坊っちゃん」「こころ」（夏目漱石） | カード 752 / 773、公式 HTML を取得（SHA-256 は `scripts/prepare_public_books.py` に固定） | **パブリックドメイン**（著者 1916 年没、著作権消滅）。青空文庫のカード・入力者情報を出典表示 | **HTML・チャンク・全文は非コミット**。集計結果のみ | 公開実データ評価（日本語実テキスト、数値・カタカナ検索） |
| `research/real-world-cognition-lab/stage4/data_raw/*.txt` | 既存研究 Stage 4（参照のみ、未変更） | 公開ドメイン小説（同上） | 参照のみ | 既存研究の確認。本研究では青空文庫公式 HTML を直接取得 |

- LongMemEval は公開ベンチマークであり、LLM の事前学習データに含まれる可能性は否定できません。本研究は LLM による回答生成を行わず、非 LLM の検索・棄権のみを評価するため、暗記による回答汚染の影響は小さいと考えますが、完全な汚染否定はできません。
- 失敗サンプルには公開データの短い質問・記憶テキスト断片が含まれる場合があります（MIT / パブリックドメインの範囲）。個人情報・認証情報・生メディアは含めません。

## 2. 実行時依存（ライブラリ本体には含めない）

| 依存 | バージョン / SHA-256 | ライセンス | 使う場所 | 同梱 |
|---|---|---|---|---|
| sqlite-jdbc | 3.46.1.3 / `4a4832720a65eaf7f4d6fd7ede52087b994dc5633c076f9e994dc0c8b4b0b4fa` | Apache-2.0 | デスクトップ評価の `JdbcSqliteStore` のみ | **しない**（`scripts/run_benchmarks.py` が一時ディレクトリへ取得） |
| slf4j-api / slf4j-nop | 2.0.16 / `a12578dd…c579a` / `deca6c04…c9ba7` | MIT | sqlite-jdbc のログ抑制 | しない |

- Java ライブラリ本体（`java/src/dev/engawa/episodic/*.java` のうち `JdbcSqliteStore` を除く部分）は **JDK 標準ライブラリのみ**に依存します。Android では `android.database.sqlite.SQLiteDatabase` 用のアダプタを実装するため sqlite-jdbc は不要です。

## 3. 既存研究・アルゴリズムの参照と採否

| 参照元 | ライセンス | 本研究での扱い |
|---|---|---|
| Engawa Phase 9 `MemoryArchive` / `MemorySalientIndex` / `MemoryIndex`（`19bef46`） | 同一リポジトリ（既存実装） | 設計・スコア式・salient/数値正規化・gzip archive・再水和の考え方を参照し、独立パッケージで拡張実装。B0 比較のため Phase 9 相当のフラットアーカイブを再実装（`BaselineFlatArchive`）。既存ファイルは未変更 |
| Engawa Stage 1〜5 記憶研究、`research/autonomous-engine` M10 | 同一リポジトリ | 非破壊アーカイブ、選択的再水和、数値索引、更新/削除/混同、忘却の知見を参照。コードはコピーせず独立実装 |
| mem0（`50d6f44`） | Apache-2.0 | BM25 正規化（logistic 中点・相対正規化）は既存 Engawa `MemoryIndex` 経由で踏襲 |
| Graphiti（`d34b01a`） | Apache-2.0 | valid_to / supersede の時間的妥当性の考え方のみ参考 |
| LongMemEval（論文・評価定義） | MIT | recall@k 等の指標定義の参考。データは上記のとおり MIT |
| 青空文庫 | 作品はパブリックドメイン | 日本語実テキスト評価のみ |

- 追加の外部モデル・埋め込み・有料 API・VOICEVOX・端末内汎用 LLM・PC Companion Bridge は使用していません。
- Astra の封印評価データ・非公開素材にはアクセスしていません。
- 既存研究ブランチ（`research/perception-stage6` `4ce1af3`、`research/integrated-real-world-stage5` `6246f84`）および `main`、`feature/phase9-cognition` は変更していません。`Engawa-research-stage7` の未コミット Stage 7 成果物は参照せず、変更もしていません。

## 4. 未確認・注意

- LongMemEval-cleaned の個別会話内容は公開合成データですが、内容の再配布条件は MIT 表記に従う自己判断です。
- 青空文庫の底本・入力者クレジットの全文は HTML に含まれますが、非コミットのためリポジトリ外にあります。公開利用時はカード URL を明記してください。
- 本監査は法務レビューではありません。
