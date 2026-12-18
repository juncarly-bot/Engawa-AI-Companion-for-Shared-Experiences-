# Stage 5 ライセンス・出典監査

## 1. 実作品ミニGT（映像＋音声）
| 作品 | 種別 | 取得元 URL | ライセンス | 商用可否 | 長さ・解像度 | 取得方法・保存 |
|---|---|---|---|---|---|---|
| Big Buck Bunny | 3Dアニメーション | `https://media.w3.org/2010/05/bunny/movie.mp4` | **CC-BY-3.0**（Blender Foundation / Peach Open Movie） | 商用可（著作者表示・ライセンス明示） | 596.42秒・853×480・24fps・249,224,577 B | Colab一時取得。生動画・生音声はリポジトリ非保存 |
| Tears of Steel | 実写SF | `https://download.blender.org/demo/movies/ToS/tears_of_steel_720p.mov` | **CC-BY-3.0**（Blender Foundation / Mango Open Movie） | 商用可（表示） | 734.17秒・1280×534・24fps・372,178,639 B | 同上 |
| Elephants Dream | 3Dシュールアニメ | `https://archive.org/download/ElephantsDream/ed_1024_512kb.mp4` | **CC-BY-2.5**（Orange Open Movie Project / Blender Foundation） | 商用可（表示） | 653.79秒・426×240・24fps・47,065,346 B | 同上 |

- 生メディアの SHA-256 とバイト数は `results/tracking_metrics.json` の `media_hashes`（取得できた場合）および `DATASET_MANIFEST.json` に記録。動画・音声ファイル自体はコミットしない。派生的な数値・カット時刻・VAD区間・CLAPタグ・YOLOS検出統計のみ保存。
- 参照カット（ffmpeg scene>0.25）・VAD発話区間・CLAPタグは**機械支援ラベル**であり、人手独立アノテーションではない。`results/annotations_review_template.csv` にレビュー用テンプレート、`scripts/validate_annotations.py` に検証ツールを用意（人手検証済み件数は 0、未検証）。

## 2. 音声・画像・テキスト（Stage4から継続使用、再取得/参照）
| データ | 出典・ライセンス | 利用区分 | 保存方針 |
|---|---|---|---|
| FLEURS ja_jp dev 実音声（40本） | google/fleurs, **CC-BY-4.0** | 商用可（表示） | 音声はColab一時のみ。`stage4/data/fleurs_whisper_40.json` 参照（Stage4成果物は未変更） |
| ESC-50 実環境音 2,000本 | karoldvl/ESC-50, **CC BY-NC 4.0** | **非商用限定**（研究・評価のみ。商用Android組込・再配布不可） | 音声はColab一時のみ。Stage5ではCLAP onset/重複・単発速度評価に使用（メタデータはStage4と同一公式） |
| 公共ドメイン小説2冊（坊っちゃん・こころ） | パブリックドメイン（Stage4データ） | 制限なし | `stage4/data_raw` を参照（Stage5では複製変更しない） |
| 教師v2ラベル500件 | Qwen3-VL-8Bモデル生成（人手ゴールドではない） | 研究用。モデルライセンスは配布元に従う | Stage3成果物を参照のみ |
| オープンウェイトモデル: Whisper tiny/base/small, CLAP HTSAT, YOLOS-tiny, DETR等, Silero VAD, CLIP ViT-B/32 | 各HuggingFace/配布元ライセンス（MIT/Apache/BSD系） | 研究推論 | 重みは保存せずキャッシュ一時利用 |
| ONNX/TFLite変換モデル | 自己生成（Stage3線形重み由来） | 制限なし | `results/` に小さい変換ファイルを保存（サイズ実測のみ、実機未検証） |

## 3. 禁止事項の遵守
- 有料API・追加課金・有料データセット購入なし。外部API呼び出し0。
- 再配布不可の生メディア・音声・画像はGitHubに保存していない。
- Android本体・main・Stage1-4ディレクトリ・Stage3 `independent_submission/` は変更していない。
- Astra封印テスト・正解・非公開素材へのアクセスなし。

## 4. 注意・未確認
- ライセンス全文の法務レビューは未実施（自己監査）。CC-BY作品のクレジット表記（作品名・作者・ライセンスURL）を成果物に明記する必要がある。
- CC BY-NC の ESC-50 は商用利用不可。ESC-50音声を再配布しない。
- 映画作品内の音楽・効果音・出演者の肖像・商標等の個別権利までは精査していない（研究・評価目的の一時利用に限定）。
- FLEURS/ESC-50の事前学習汚染は否定できない。ミニGTは機械支援ラベルであり人手検証は未実施。
