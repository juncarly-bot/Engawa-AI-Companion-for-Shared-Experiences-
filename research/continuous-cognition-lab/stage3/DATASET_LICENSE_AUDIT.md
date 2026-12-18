# Stage 3 データセット・ライセンス監査

## 1. 一覧とライセンス
| データ | 種別 | 規模 | 出所・ライセンス | 保存 |
|---|---|---|---|---|
| Stage2 独立パイロット `stage2/data/independent_v2` | 自己執筆の視覚フレーム＋テキストイベント＋FLEURS由来の音声記述 | 297 records / 272 queries / 6 works | 自己執筆研究素材（CC0-like）＋FLEURS dev (CC-BY-4.0) の記述。Stage1/2 が作成 | 既存（Stage3 は変更せず参照） |
| Stage2 統制 v2 `stage2/data/controlled_v2` | 合成手続き型 QA コーパス 5 seed | 5 seeds | 自己執筆の合成素材 | 既存参照 |
| Stage3 開発コーパス `stage3/data/dev_worlds` | **完全合成** 手続き型オラクル世界 | 32作品・16ジャンル・64セッション、visual 23,040 / audio 11,520 / AV 5,760 / events 5,760 | 自己執筆のシミュレータ生成（`source=synthetic_oracle`, `split=train_dev_synthetic_procedural`）。実メディア・第三者コンテンツなし | 新規（gzip 約1.63MB+0.14MB、manifest 同梱） |
| 教師品質プール `stage3/data/teacher_quality_items.jsonl` | 開発用教師プロンプト混合 | 500 件（Stage2 既存ユニーク 314 + Stage3 合成 186） | 自己執筆/自己生成由来。封印データなし | 新規（151,207 B） |
| FLEURS ja_jp dev 音声サブセット（10 クリップ） | **実音声** 公開ベンチマーク | 10 clips（記述子のみリポジトリ保存） | `google/fleurs` ja_jp dev、**CC-BY-4.0**。公式 tar 179,387,192 B を Colab 上で一時ダウンロードし評価後に破棄（VM 終了）。リポジトリには音声を保存せず `data/audio_clips.json` に filename/参照文/性別記述子のみ | `data/audio_clips.json`（記述子）、音声は非保存 |
| Qwen3-VL-8B-Instruct / Qwen2-Audio-7B-Instruct 出力 | モデル生成教師ラベル・キャプション | 500 ラベル、10 音声キャプション | 公開モデルの出力。モデルライセンスは各配布元に従う。人手正解ではない | `gpu/outputs/` |

## 2. 合成と実データの分離
- `data/dev_worlds/` の全レコードは `source=synthetic_oracle` / `split=train_dev_synthetic_procedural`。実作品・実ゲーム映像・実教材・実 Web ページではない。
- FLEURS 実音声は「音声モデルのレイテンシ・VRAM・内容一致確認」のみに使用し、検索・追跡・世界モデルの合成評価と混在させていない。
- Stage2 独立パイロットは実フレーム＋自作イベント＋FLEURS 由来記述を含むが、封印評価ではなく探索的公開パイロット。
- 合成データでの結果を実作品性能として報告しない。

## 3. 禁止事項の遵守
- 有料 API 呼び出しなし（Qwen は Colab L4 上のオープンウェイト推論のみ、FLEURS tar は HF 公開 URL から直接取得）。
- 有料データセット・追加 CU 購入・GCP 追加課金なし。
- 既存 Android 本体・第一次研究・監査ブランチへの変更なし。
- Astra 封印テスト・正解・非公開素材へのアクセスなし。

## 4. 注意・制約
- FLEURS の音声・転写は公開 dev split であり、基盤モデルの事前学習汚染の完全な否定はできない。
- 人手アノテーション・第三者ライセンスレビューは未実施。本監査はリポジトリ内証跡と取得手順に基づく自己監査である。
