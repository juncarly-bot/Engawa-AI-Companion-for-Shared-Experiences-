# LICENSE_AUDIT — モデル・データ・成果物のライセンス監査

監査日: 2026-12-18。`research/perception-lab/reports/LICENSE_AUDIT.md` の記載を再確認し、今回追加した素材・モデルを追記する。

## 1. 今回追加したデータ・モデル
| 対象 | 出典・固定版 | ライセンス | 研究・蒸留・再配布の扱い |
|---|---|---|---|
| Blender "Tears of Steel" 映像・日本語字幕 `TOS-JP.srt` | `https://download.blender.org/demo/movies/ToS/tears_of_steel_720p.mov`、`.../subtitles/TOS-JP.srt` | CC-BY 3.0 (Blender Foundation) | クレジット表示のうえ研究利用可。生動画・生字幕はGit未追跡。映像から抽出した教師キャプション・観測要約のみ `data/suites/` に保存（出典明記）。再配布時はBlender Foundationのクレジット必須。 |
| `google/fleurs` `ja_jp/test.tsv` | Hugging Face `datasets/google/fleurs`、test.tsv SHA-256 `5dd96435...d300b` | CC-BY 4.0 | 出典表示のうえ利用可。生TSVはGit未追跡。派生レコード（書き起こし文）を `data/suites/fleurs.json` に保存（出典・SHA記録）。 |
| 青空文庫「こころ」「坊っちゃん」（夏目漱石） | `https://www.aozora.gr.jp/cards/000148/files/773_14560.html` / `752_14964.html` | パブリックドメイン（著者没1916年） | 自由利用可。生テキストはGit未追跡、派生チャンクを `data/suites/aozora.json` に保存。 |
| 統制コーパス（自作） | `scripts/synth_suite.py`、seed 42/101/202/303/404 | 自作（プロジェクト内利用可） | 自由に再現・改変可。 |
| `cl-nagoya/ruri-v3-30m` | Hugging Face、37M params / 256 dim | Apache-2.0 | ローカルCPU評価にのみ使用。重みはGit未追跡・Android同梱しない。蒸留対象にはしていない（埋め込み検索の比較用）。 |
| `Qwen/Qwen3-VL-8B-Instruct` | Hugging Face、bf16でL4に搭載 | Apache-2.0 | GPU教師（映像キャプション・教師ラベル生成）に使用。出力の蒸留可否にApache-2.0上の禁止なし。Android同梱しない。Apache-2.0 noticeを成果物に保持。 |
| `Qwen/Qwen2-Audio-7B-Instruct` | Hugging Face、bf16でL4に搭載 | Apache-2.0 | GPU教師（音声観測）に使用。Android同梱しない。 |
| scikit-learn 1.10.0 / sentence-transformers 6.3.0 / PyTorch 2.16.0+cpu / transformers 5.27.1 | PyPI | BSD-3 / Apache-2.0 / BSD-3 / Apache-2.0 | ローカルCPU評価・蒸留のみ。アプリへ同梱しない。 |

## 2. 既存Perception Labからの継承事項（再確認）
- `research/perception-lab/reports/LICENSE_AUDIT.md` のとおり、Phase 5の蒸留TFLite（`engawa_*_student_*.tflite`）は CC-BY-NC-3.0 の ESC-50 音声を学習に含むため**非商用研究限定**であり、Git未追跡・Driveのみ。今回この重みは取得・再利用していない（未取得）。
- YOLO11/Ultralytics は AGPL-3.0 のため不採用を継続。
- 商用ゲーム映像・有料データセット・有料APIは今回一切使用していない。
- DeepSeek APIは既存OpenCode側の利用を除き、研究スクリプトから新規呼び出しなし（0回）。

## 3. 今回の成果物の公開区分
- **公開可能（GitHub研究ブランチ）**: コード、評価スイート（出典・SHA明記）、集計CSV/JSON、レポート、教師観測テキスト（CC-BY 3.0出典表示）、小型蒸留モデルの重みJSON（Apache-2.0教師出力由来、研究利用可）。
- **非公開・ローカル退避**: `data_raw/` の生動画・生TSV・青空文庫全文、FLEURS生音声（未取得）。
- **非再配布**: 既存Perception LabのDrive専用チェックポイント、第三者素材（今回は未使用）。
- **Android製品候補**: 今回の小型蒸留モデルは研究用実験（128件規模・5分割CV）であり、製品投入前に実機・多ジャンルデータでの再検証が必要。研究限定成果として扱う。

## 4. セキュリティ監査
- APIキー・OAuthトークン・個人情報はコード・ログ・成果物に含めていない。Colab認証情報はWSL側のADCに存在し、ログへ出力していない。
- 画面・音声・記憶の同意/停止ゲートは既存`PlaybackGate`/`CloudConsent`の監査結果を維持し、本研究ではAndroid本体を変更していない。
