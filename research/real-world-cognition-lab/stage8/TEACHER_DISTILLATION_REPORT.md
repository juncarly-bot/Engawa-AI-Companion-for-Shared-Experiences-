# Stage 8 教師蒸留・ナラティブ評価レポート（TEACHER_DISTILLATION_REPORT）

対象: (A) Phase 2 視覚蒸留 v1/v2、(B) Phase 7 Qwen3-VL-4B による長編動画構造化イベント抽出、(C) AI作問ナラティブ評価（汚染対照付き）。
関連: `LONG_VIDEO_UNDERSTANDING_REPORT.md`（QA-520・VMME QA）、`AUDIO_EVENT_REPORT.md`（frame-level音響蒸留）、`VISUAL_ATTENTION_REPORT.md`。

## A. 視覚注意の軽量蒸留（v1/v2）
- データ: OLD映画 bbb/tos の200特徴シーケンス（学習クリップ160本）＋教師アンサンブル（S8-HGB+S8-CNN）確率。評価は NEW5映画クリップ765本/映画5本（テストのみ）。
- **v1（失敗）**: 標準化なし・ソフト教師依存 → MLP macro recall .0056 / precision .0800、TCN .1028 / .5692、GRU .2250 / .4821、Transformer .3833 / .5750。特徴スケール未処理と弱い教師（HGB8 単体寄り）が原因。
- **v2（修正後）**: 特徴標準化(mean/std保存)、ハードイベント窓ラベル(pos_weight 4)+ソフト教師0.3、OLD train 128/val 32 分割で閾値選択（`results/visual/visual_distill_v2.json`）。

| v2モデル | OLD val閾値 | 持続窓 Recall | Event Precision | Recall@3 | strict onset Recall | NEW映画 proxy F1 | 選択率 | params |
|---|---:|---:|---:|---:|---:|---:|---:|---:|
| MLP v2 | .925 | .2028 | .9365 | .5333 | .1639 | .0239 | .060 | 158,401 |
| TCN v2 | .75 | **.5972** | .7991 | .8278 | .5194 | .0228 | .051 | 62,849 |
| GRU v2 | .575 | .3389 | .8898 | .6972 | .2917 | .0295 | .038 | 51,137 |
| Transformer v2 | .625 | .4056 | .8323 | .8361 | .3583 | .0276 | .039 | 96,257 |

- v2 は v1 から大幅改善（TCN recall .103→.597、precision .799）したが **S8-CNN（recall .9889 / precision .9036, 79.6k params・差分画像入力）に遠く及ばない**。OLD映画2本・160クリップのみでは200特徴時系列モデルの表現力・データが不足。NEW映画 proxy は val 閾値が高くほぼ発火せず低い（閾値再校正はしていない）。
- 結論: Android 向け軽量候補は **差分画像 S8-CNN を直接量子化/小型化** するのが本命。200特徴時系列蒸留は補助的知見。

## B. 教師 Qwen3-VL-4B による長編イベント抽出
- 実行: `gpu/s8_teacher_events.py`（T4、Qwen3-VL-4B-Instruct fp16、チャンク5分・最大8フレーム/チャンク・最大8イベント・max_new_tokens 650・数値秒絶対時刻指定、温度0）。全体 1,422.6 秒（イベント抽出＋ナラティブ）。チャンク毎キャッシュで中断再開対応。
- 対象6動画（計約88.9分、31チャンク）: LVB から duration クラス別に4本（5.1 / 15.1 / 25.2 / 45.8分、公開字幕付き） + Tears of Steel（12.2分、公式英字幕） + Night of the Living Dead 0–30分（archive.org ASR字幕、人手未検証）。
- 出力: `results/teacher/teacher_events_s8.json`, `teacher_events_all.jsonl`（171イベント）, `teacher_event_review_candidates.csv`（40件、pending_human_review）。

| 動画 | 種別 | 分 | chunks | events | events/min | observed/inferred | subtitle文字 | JSONL bytes | zlib bytes | 字幕根拠proxy |
|---|---|---:|---:|---:|---:|---|---:|---:|---:|---:|
| 6qLYX6bzsl4 | LVB | 5.1 | 2 | 10 | 1.95 | 10/0 | 310 | 3,110 | 725 | 5/10 (.50) |
| PCPQToF10IM | LVB | 15.1 | 4 | 19 | 1.26 | 19/0 | 15,024 | 6,824 | 1,662 | 11/19 (.58) |
| ClYmTkGTGYg | LVB | 25.2 | 6 | 32 | 1.27 | 28/4 | 15,021 | 11,827 | 2,289 | 7/32 (.22) |
| 571nruSayeo | LVB | 45.8 | 10 | 55 | 1.20 | 54/1 | 15,014 | 22,087 | 4,133 | 15/55 (.27) |
| tos | 映画 | 12.2 | 3 | 19 | 1.55 | 19/0 | 2,472 | 6,411 | 1,237 | 8/19 (.42) |
| night | 映画(0-30m) | 30.0 | 6 | 36 | 1.20 | 35/1 | 14,986 | 12,866 | 2,521 | 1/36 (.03) |
| **合計** | — | 88.9 | 31 | **171** | 1.20–1.95 | **165/6** | 62,827 | 63,130 | 12,567 | **47/171 (.275)** |

- **種別**: dialogue 64 / scene 55 / person 31 / action 14 / relation 3 / state_change 3 / audio_event 1。**audio_event 1件のみ**（映像フレーム中心のプロンプトで音声入力なしのため）。causal / foreshadow / prediction は0件（映像＋字幕からの自発抽出では出にくい）。
- **スキーマ検証**: 自前スキーマ 171/171 = **1.0**、Common Event v1 投影（`docs/EVENT_SCHEMA.json` で `jsonschema` 検証）171/171 = **1.0**（`state` observed/inferred、`available_ms` 等を付与）。**スキーマ準拠は完全だが内容の正しさを保証しない**。
- **内容の代理評価（字幕根拠proxy）**: イベント記述の内容語がイベント時刻±5秒の字幕に出現するかで測ると **47/171 = .275** にとどまる。LVB 後半動画で .22–.27、Night は .03（ASR字幕の質が低く不一致）。これは「イベント記述の多くが字幕に直接対応しない（映像由来の記述や言い換え、幻覚の可能性）」ことを示す。**教師イベントを正解ラベルとして生徒蒸留に使う前に、人手検証が必要**。40件のレビュー候補CSVを分離出力済み（Stage8内で人手確認は未実施）。
- **圧縮**: イベントJSONL 63,130B → zlib 12,567B（字幕文字数 62,827 に対し約0.20）。1イベントあたり平均約73B(zlib)。イベント表現は字幕よりはるかに小さいが、6動画で171イベント（~1.2–1.95/min）と情報量は限定的で、重要イベントの見落とし評価は人手GTなしでは未測定。

## C. ナラティブ評価（AI作問16 MC + 4自由記述、汚染対照付き）
- 著名な公開映画（Tears of Steel / Night of the Living Dead / Sintel）について、AIが作問した16問MC（因果・人物関係・時系列・伏線・予測・矛盾・重要イベント）+自由記述4問。**AI作問であり人手GTではない**。条件: frames32 / frames32+字幕 / frames32+字幕+教師イベント / question_only（映像・字幕なし）＋自由記述は frames32 / frames32+字幕。Sintel には教師イベント未抽出のため frames32_subs_events は不適用（12問）。
- 結果（`results/teacher/narrative_s8.json`）:

| 条件 | MC正解/n | 正解率 | 自由記述 keyword_ok |
|---|---:|---:|---:|
| frames32 | 12/16 | .750 | 0/4 (.00) |
| frames32_subs | 13/16 | .812 | 2/4 (.50) |
| frames32_subs_events | 10/12 | .833 | — |
| **question_only（知識のみ対照）** | **14/16** | **.875** | — |

- **question_only .875 が映像・字幕条件（.75–.83）を上回る**。これは Long-Video Lab の汚染警告と整合的で、**本ナラティブ得点は映像理解能力を測れていない（事前学習の作品記憶・作問バイアスを含む）**。能力の証明には使えない。予測・伏線問題はどの条件でも高正解（question_only も 1.0）で、映画のあらすじ知識で解ける設問だった。時系列問題のみ frames32 .333 → 字幕 .667 → イベント 1.0 と変化したが n=3 で偶然の範囲を出ない。
- 自由記述 keyword 基準（キーワード含有）は frames32 0/4、字幕付き 2/4 と低い（内容の正しさではなく語の出現で測る粗い指標）。
- **結論**: ナラティブ評価は探索的記録に留め、Stage8 の能力主張は QA-520（question_only 対照付き）と制御イベント評価に限定する。教師イベントの内容精度・長編の因果/伏線/予測理解の本格評価は、人手アノテーション付きデータで次段階に行う必要がある。
