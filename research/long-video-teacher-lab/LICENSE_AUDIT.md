# ライセンス監査（Long-Video Teacher Lab）

## 1. データ
| データ | 出典 | ライセンス/条件 | リポジトリへの保存 | 備考 |
|---|---|---|---|---|
| LongVideoBench validation サブセット（15 動画・40 問） | LongVideoBench (NeurIPS 2024), HF `Jialuo21/LongVideoBench` ミラー、字幕 `lccshunli/LongVideoBench/subtitles.tar` | **CC-BY-NC-SA-4.0**（非商用研究限定、出典明記） | 生動画・字幕 tar は非保存。選択 QA マニフェスト（質問・選択肢・正解・ID）のみ保存 | 公式データセットは CC-BY-NC-SA-4.0。研究・非商用の範囲で利用、出典とライセンスを明記。ミラーの完全性は公式配布物との照合未実施（限界）。 |
| Video-MME 公開サブセット（15 動画・45 問） | Video-MME (CVPR 2025), 注釈 HF `lmms-eval/Video-MME`、動画・字幕ミラー HF `vid-modeling/videomme` | Video-MME は評価・研究利用向けに公開。HF ミラーカードに明示的 license タグなし。動画は YouTube 由来で原権利者の条件に従う。**非商用研究評価のみ、生動画再配布なし** | 生動画・SRT は非保存。選択 QA マニフェストのみ保存 | ミラーは 900 動画中 155 動画を確認（2026-12-19 時点の tree API）。選定 15 動画は ffprobe で音声ストリーム存在を実測。 |
| Tears of Steel（0–300s 切出し） | Blender Foundation, archive.org `Tears-of-Steel` | **CC-BY 3.0** | 生動画非保存。開発用質問 6 問と出典を保存 | 出典表示: Blender Foundation / mango.blender.org |
| Sintel（全 888s） | Blender Foundation, archive.org `Sintel` | **CC-BY 3.0** | 生動画非保存。開発用質問 6 問と出典を保存 | 出典表示: Blender Foundation / durian.blender.org |
| Night of the Living Dead (1968, 0–1800s) | archive.org `night_of_the_living_dead_dvd` | **米国パブリックドメイン**（1968年公開時著作権表示不備による。米国外では保護される可能性があるため研究利用に限定） | 生動画・ASR字幕非保存。開発用質問 6 問と出典を保存 | 地域によっては権利が異なる旨を明記。 |
| ESC-50 クラス名一覧 | GitHub `karoldvl/ESC-50` meta CSV | CC BY-NC 4.0（非商用研究） | クラス名のみ実行時取得、リポジトリ非保存 | Stage6 重みの利用条件に従う |

## 2. モデル・既存資産
| モデル/資産 | ライセンス | 利用方法 | 備考 |
|---|---|---|---|
| `HuggingFaceTB/SmolVLM2-2.2B-Instruct` | Apache-2.0 | Colab 推論のみ | 重みは非コミット |
| `Qwen/Qwen2.5-VL-3B-Instruct` | **Qwen Research License**（`license_name: qwen-research`、非商用研究） | Colab 推論のみ | 商用利用には別条件。研究目的に限定。 |
| `Qwen/Qwen3-VL-4B-Instruct` / `Qwen/Qwen3-VL-8B-Instruct` | Apache-2.0 | Colab 推論のみ | 重みは非コミット |
| Stage6 `s6_audio_crnn_v2.onnx` | ESC-50 由来 **CC BY-NC 4.0**（非商用研究限定） | 音響イベントタグ抽出の推論のみ（再学習なし） | Stage6 の研究試作。精度は低くラベルは noisy。 |
| Stage6 `EVENT_SCHEMA.json` (Common Event v1) | 本リポジトリ研究成果物 | スキーマ互換投影の対象 | 変更しない |
| 新規作成物（コード・スキーマ・文書・fixture） | 本リポジトリの研究ライセンスに従う | コミット対象 | 出典明記 |

## 3. 禁止事項・未使用
- 有料 API: **未使用（0 件）**。
- Astra 封印評価: **未アクセス**。
- 商用利用・再配布: 本ラボのデータ・重みは非商用研究限定のものが含まれるため、商用 APK 同梱前にライセンス再確認・再学習/差替えが必要。
