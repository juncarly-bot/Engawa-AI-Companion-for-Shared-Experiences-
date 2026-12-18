# Stage 4 ライセンス・出典監査

## 1. 使用した実データとライセンス
| データ | 出典・取得方法 | ライセンス | リポジトリ保存 | 用途・制約 |
|---|---|---|---|---|
| FLEURS ja_jp dev 音声 | `google/fleurs`（HuggingFace）`data/ja_jp/audio/dev.tar.gz` を Colab 一時取得 | **CC-BY-4.0** | 音声は**非保存**。記述子 `data/fleurs_whisper_40.json`, `data/fleurs_qwen_10.json` と結果のみ | Whisper CER 40本、Qwen2-Audio 10本。公開 dev split。事前学習汚染は否定できない |
| ESC-50 | `github.com/karoldvl/ESC-50` master zip を Colab 一時取得、メタデータ `meta/esc50.csv` は保存 | **CC BY-NC 4.0**（非商用研究） | 音声は**非保存**。メタデータ `data/esc50_meta.csv`、導出埋め込み `results/esc50_embeddings.npz`（取得時）のみ | 研究・非商用評価のみ。商用利用・再配布不可。公式fold 1-3学習/4-5テスト、5-fold CV |
| COCO val2017 画像・注釈 | `images.cocodataset.org` の `val2017.zip` / `annotations_trainval2017.zip` を Colab 一時取得 | 注釈 **CC BY 4.0**、画像は Flickr 各ライセンス（COCO 利用規約に従う研究利用） | 画像・注釈ファイルは**非保存**。120画像の選択条件・指標・サンプル予測のみ `results/` | 検出モデル評価。画像の再配布なし |
| 公共ドメイン小説 | `data_raw/botchan.txt`（夏目漱石『坊っちゃん』1906）、`kokoro.txt`（『こころ』1914）。Stage1 `data_raw` 由来 | **パブリックドメイン**（著作権保護期間満了） | 保存（既存 data_raw をコピー） | 読書記憶ベンチマーク、因果接続表現プローブ |
| TOS字幕 | `data_raw/TOS-en.srt`, `TOS-JP.srt` | Stage1 データ監査に従う（Stage4 では未使用） | コピーのみ | 未使用 |
| Stage3 教師v2ラベル 500件 | Stage3 `gpu/outputs/stage3_teacher_labels_v2.jsonl`（Qwen3-VL-8B 生成） | モデル生成出力。モデルライセンスは配布元に従う。**人手ゴールドではない** | Stage3 成果物を参照 | Stage4 蒸留再解析のみ |
| オープンウェイトモデル | Whisper base/small (MIT)、Qwen2-Audio-7B-Instruct (Apache-2.0 系)、AST (BSD-3 系)、CLAP (MIT 系)、YOLOS-tiny / DETR (Apache-2.0 系)、Qwen3-VL-8B | 各 HuggingFace モデルカードに従う | 重みは保存せず HF キャッシュ一時利用 | 研究推論のみ |

## 2. 禁止事項の遵守
- 有料外部 API・追加課金・有料データセット購入なし。すべて公開 URL から取得または再利用率。
- 再配布が認められない素材（ESC-50音声、COCO画像、FLEURS音声）は GitHub に保存していない。Colab VM 終了で破棄。
- 既存 Android 本体・main・過去研究ブランチは変更なし。
- Astra 封印テスト・正解・非公開素材へのアクセスなし。

## 3. 注意・未確認
- ライセンス全文の法務レビューは未実施（自己監査）。ESC-50 の CC BY-NC は商用利用不可のため、Android製品への組み込み・再配布には別途許諾または代替データが必要。
- COCO 画像は画像ごとに CC ライセンスが異なるため、画像の再配布・保存は行っていない。
- FLEURS は CC-BY のため出典表示（Google FLEURS）が必要。
- 小説テキストの底本・校異は Stage1 取得時のまま。学術引用時は原典（青空文庫/Project Gutenberg 等）を確認すること。
