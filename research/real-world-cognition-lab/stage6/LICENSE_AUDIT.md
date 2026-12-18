# Stage 6 ライセンス・出典監査

## 1. 使用データセットとライセンス
| データ | 出典・取得方法 | ライセンス/利用区分 | 商用可否 | リポジトリ保存 | Stage6での用途 |
|---|---|---|---|---|---|
| **MOT17**（train 02/05、eval 10/13, FRCNN） | `Lekim89/MOT17`（HuggingFace dataset mirror）経由でMOTChallenge MOT17画像・GT・公開検出を一時取得。公式: motchallenge.net | MOTChallengeの研究・非商用条件（CC BY-NC-SA系、要確認）。HFメタデータは license "other" | **不可（非商用研究限定）**。動画・画像・GT・派生ReID重みの再配布/商用利用は不可 | 画像・動画・GTファイルは**非コミット**。導出メトリクスと学習ヘッド重み（非商用研究限定と明記）のみ `results/`・`weights/` | ReID学習（02/05）、独立追跡評価（10/13） |
| **ESC-50** | `github.com/karoldvl/ESC-50` master zip をColab一時取得 | **CC BY-NC 4.0** | **不可（非商用限定）**。学習した音響CRNN重みも非商用研究限定 | 音声は**非コミット**。メタデータはStage4参照、重み（`weights/audio_crnn.pt` 等）と指標のみ | 音響イベント学習（fold1-3）、テスト（fold4-5）、人工混合 |
| **FLEURS ja_jp dev** | `google/fleurs` dev tar（HuggingFace）をColab一時取得 | **CC-BY-4.0** | 可（出典表示） | 音声は**非コミット**。Stage4 `fleurs_whisper_40.json` 記述子を参照 | ASR・音声強調学習（24本）と独立テスト（16本） |
| **Big Buck Bunny** | `https://media.w3.org/2010/05/bunny/movie.mp4` をColab一時取得 | **CC-BY-3.0**（Blender Foundation） | 可（表示） | 動画・音声は**非コミット** | 実BGM背景（ASR混合物）、画面変化評価の比較用（3映画の一つ） |
| **Tears of Steel** | `https://download.blender.org/demo/movies/ToS/tears_of_steel_720p.mov` | **CC-BY-3.0** | 可（表示） | 非コミット | 画面変化評価（3映画） |
| **Elephants Dream** | `https://archive.org/download/ElephantsDream/ed_1024_512kb.mp4` | **CC-BY-2.5**（Orange Open Movie Project） | 可（表示） | 非コミット | 画面変化評価（3映画） |
| **自作検証ゲーム（6ジャンル）** | Stage6でPIL手続き型レンダリング生成（コード `gpu/s6_game.py`） | 自己作成（研究用）。**合成/自作であり実ゲームではない** | 可（自作） | 生成画像は実行時のみ。モデル重み `weights/game_hud_cnn.pt`、サンプルコンタクトシート `results/game_sample_frames.png`、指標を保存 | ゲームHUD・状態・イベント学習/未知タイトル評価 |
| 教師v2ラベル500件（Stage3） | Qwen3-VL-8B生成（Stage3成果物） | モデル生成。**Stage5で凍結済み** | 研究用 | Stage6では本番判断・学習に**使用しない**（監査のみ） | Phase0監査の参照のみ |

## 2. 学習モデルのライセンス・配布制約
- **ReIDヘッド**（MobileNetV3-small ImageNet事前学習＋MOT17 GTクロップで学習）: バックボーンはImageNet事前学習（torchvision、BSD系）だが、学習データMOT17が非商用研究条件のため、**重みは非商用研究限定**。Android製品への搭載・商用配布・再配布不可。商用化には商用可能な追跡データでの再学習が必要。
- **音響CRNN**（ESC-50学習）: ESC-50のCC BY-NC 4.0により**非商用研究限定**。商用Android搭載不可。代替としてStage5のCLAP zero-shot（モデルライセンスに従う）や商用可能データでの再学習が必要。
- **音声強調U-Net**（FLEURS＋Big Buck Bunny BGMで学習）: FLEURS CC-BY-4.0・BBB CC-BY-3.0のため、出典表示のうえ商用利用可能（ただし学習コード・モデルカードの整備が必要）。**注意**: 本Stage6では音声強調モデルの権利表示を成果物に明記する。
- **ゲームHUD CNN**（自作合成ゲームで学習）: 自己作成データのみで制限なし（研究用）。実ゲーム画面での性能は未検証。
- **ONNX/TFLite変換物**は元モデルのライセンスを継承する。

## 3. 禁止事項の遵守
- 有料外部API・追加課金・有料データセット購入なし。すべて公開URLまたは公開HuggingFaceデータ。
- 生メディア（MOT17画像/GT、ESC-50音声、FLEURS音声、映画動画/音声）はGitHubに保存せず、Colab VM終了で破棄。
- 既存Android本体・main・Stage1〜5ディレクトリ未変更。Astra封印テスト・正解・非公開素材は未アクセス（公開handoffのみ）。
- Stage5凍結のreaction/rememberモデルは本番判断に不使用、データ拡張なし。

## 4. 未確認・注意
- MOT17の正確なライセンス条項全文は未取得・法務確認なし（MOTChallenge配布条件に従う）。HFミラーのライセンス表記は"other"であり、原典の条件確認が必須。
- ESC-50/FLEURSの事前学習汚染は否定できない。MOT17 GTは人物クラスのみ（class=1）を評価に使用。
- 映画3本の音楽・効果音・出演者肖像等の個別権利は精査していない（CC-BYの映像利用条件の範囲で研究評価）。
- ライセンス監査は自己監査であり、法務レビューではない。
