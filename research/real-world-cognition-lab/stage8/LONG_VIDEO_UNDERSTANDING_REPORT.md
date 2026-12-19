# Stage 8 長編動画理解レポート（LONG_VIDEO_UNDERSTANDING_REPORT）

- 実行: `gpu/s8_longvideo_prep.py`（データ取得）→ `gpu/s8_media_prep.py`（64フレーム・字幕・VMME ASR/OCR/音声タグ）→ `gpu/s8_fix_lvb_subs.py` / `gpu/s8_fix_vmme_tags.py`（バグ修正）→ `gpu/s8_longvideo_eval.py`（Colab T4、Qwen3-VL-4B-Instruct fp16）。
- 結果: `results/longvideo/eval_predictions.json`（生予測2,410件）, `eval_summary.json`, `model_info.json`, `longvideo_summary.json`, `longvideo_paired_comparisons.csv`。
- モデル: `Qwen/Qwen3-VL-4B-Instruct`（Apache-2.0、fp16、T4 15GB、VRAM 8.88GB、`device_map={"": "cuda"}` + `low_cpu_mem_usage=True`）。
- **区分**: ベンチマークは公開データ（LongVideoBench validation: CC-BY-NC-SA 4.0 研究用、Video-MME: 研究用公開評価セット）。**教師出力・評価は自動モデル応答であり実環境の人手判定ではない**。プロンプトは全条件で単一プロンプト（few-shot・質問別チューニングなし、温度0・greedy、max_new_tokens=12、選択肢誤答は不正解）。

## 1. データとプロトコル
- **QA-520**: LongVideoBench validation の公開注釈・動画・字幕から、Long-Video Teacher Lab（`669436f`）が使用した15動画IDを除外。212動画・**520問**（duration_group 600s枠 229問 / 3600s枠 291問、全212動画に字幕あり、字幕中央値 10,116文字）。動画合計13.98GB・53.67時間はエフェメラルVMのみ（`results/longvideo_prep/qa520_video_meta.json` にSHA256）。
- **VMME fusion**: Video-MME 公開評価セットから音声・SRT付き **15動画・45問**（short 36 / medium 9、11タスク種）。当初計画24動画72問→実取得15動画45問（`results/longvideo_prep/vmme_fusion_questions.json`）。ASR（SenseVoiceSmall）、OCR（Tesseract）、音声タグ（Stage8音響生徒 FSD 200クラス、30秒ブロック top-3・信頼度付き）を実測生成（`results/longvideo_prep/media_meta.json`）。
- 条件:
  - LVB main（520問）: `frames32`（64フレームから32枚等間隔）, `subs_only`（公開字幕テキストのみ）, `frames32_subs`（両方）。
  - LVB ablation（520問から層化抽出した98問、prompt/指標とも評価専用）: `frames16`, `frames64`, `frames32_time`（時刻付き）, `adaptive32`（フレーム差分ピーク上位＋等間隔補完）, `question_only`（映像・字幕なし＝事前学習汚染対照）。
  - VMME（45問）: `frames32`, `subs_only_ideal`（公式SRT）, `frames32_subs_ideal`, `asr_only`（実ASR）, `frames32_subs_asr`, `+audio_raw`（実音響タグ）, `+audio_gated`（信頼度≥0.5ゲート）, `+audio_random`（矛盾・ランダム低信頼タグ対照）。
- 予測は10件毎にVMへ逐次保存（resumable）。Colabセッション消失を跨いでローカルPullバックアップ（40秒毎）から複数回resumeし、**2,410/2,410件を完了**した（総GPU実行 約114.5分＋中断・復旧時間）。

## 2. LVB QA-520 結果（正解率、Wilson 95% CI）

| 条件 | 正解/ n | 正解率 | 95% CI | invalid | 平均入力トークン | 平均レイテンシ (T4) |
|---|---:|---:|---|---:|---:|---:|
| frames32（全520） | 296/520 | **.5692** | [.5263, .6111] | 1 | 3,847（visual 3,620） | 3.18 s |
| subs_only（全520） | 227/520 | .4365 | [.3945, .4795] | 15 | 3,833 | 2.22 s |
| frames32_subs（全520） | 293/520 | .5635 | [.5205, .6055] | 1 | 7,518（visual 3,620） | 5.84 s |
| frames16（98問） | 51/98 | .5204 | [.4226, .6167] | 1 | 2,028 | 1.45 s |
| frames64（98問） | 54/98 | .5510 | [.4525, .6457] | 0 | 7,596 | 6.59 s |
| frames32_time（98問） | 53/98 | .5408 | [.4425, .6361] | 1 | 4,169 | 3.20 s |
| adaptive32（98問） | 53/98 | .5408 | [.4425, .6361] | 1 | 3,894 | 3.04 s |
| question_only（98問対照） | 37/98 | **.3776** | [.2879, .4764] | 4 | 185 | 0.19 s |

- 98問サブセット内の frames32 は 52/98 = .5306。**question_only は .3776 で偶然水準（5択 .20 前後）を明確に上回る**（frames32 との差 −15.3pt、McNemar exact p=.0059、4問invalid含む）。Qwen3-VL-4B の事前学習に類似問題・作品知識が含まれる汚染シグナルがあり、**絶対正解率は映像理解能力だけを反映しない**（アブレーション差の解釈も汚染の影響を受け得る）。
- **フレーム数・時間情報・adaptive**: 98問サブセットで frames16 .5204 / frames32 .5306 / frames64 .5510 / frames32_time .5408 / adaptive32 .5408。いずれも frames32 との差は有意でなく（p≥.79）、**32フレームから64フレームへの倍増や時刻付与・adaptive選択の利得は確認できず**。レイテンシは frames32 3.18s → frames64 6.59s と倍増するため、コスト対効果では32フレームが妥当。
- **字幕効果（LVB）**: subs_only .4365 は frames32 より −13.3pt（p<.001）。frames32_subs .5635 は frames32 とほぼ同等（−0.58pt、p=.80）。**Long-Video Lab の VMME 45問で見られた字幕 +17.78pt の効果は、QA-520 の長編・視覚依存質問では再現されなかった**。QA-520 の質問は画面内の視覚変化・時系列・対象追跡・カウント等、フレーム観察が必須で字幕だけでは不足。字幕追加は入力トークン 3,847→7,518・レイテンシ 3.18→5.84s とほぼ倍増するため、**常時字幕併記は cost-effective でない**。
- **難易度構造**: duration_group 600s枠 .6201 vs 3600s枠 .5292（frames32）。level は L1-Perception .598（149/249）> L2-Relation .542（147/271）。質問カテゴリは SOS .722（39/54）〜 TAA .391（9/23）・SSS .393（11/28）・TOS .394（13/33）とばらつきが大きい。トピックは Cooking/News/Travel が ~.66–.70、History/Life-Vlogs が ~.44–.47。
- **invalid 出力**: subs_only で 15/520（2.9%）、question_only で 4/98 が選択肢を返さず不正解扱い。映像条件（frames32/subs込み）は 1/520 のみ。長文脈テキスト条件で指示追従が僅かに崩れる。

## 3. VMME fusion 45問結果

| 条件 | 正解/45 | 正解率 | invalid | 平均入力トークン | 平均レイテンシ |
|---|---:|---:|---:|---:|---:|
| frames32 | 26/45 | .5778 | 0 | 3,748 | 2.91 s |
| subs_only_ideal | 24/45 | .5333 | 1 | 1,325 | 0.76 s |
| frames32_subs_ideal | 28/45 | .6222 | 0 | 4,973 | 3.73 s |
| asr_only（実ASR） | 24/45 | .5333 | 0 | 434 | 0.28 s |
| frames32_subs_asr | 26/45 | .5778 | 0 | 4,082 | 3.12 s |
| frames32_subs_ideal_audio_raw（実音響タグ） | 28/45 | .6222 | 0 | 5,147 | 3.87 s |
| frames32_subs_ideal_audio_gated（≥0.5ゲート） | 29/45 | **.6444** | 0 | 5,153 | 3.87 s |
| frames32_subs_ideal_audio_random（矛盾・ランダム低信頼タグ） | 28/45 | .6222 | 0 | 5,146 | 3.86 s |

- n=45 と小さく、主要ペアはいずれも統計的有意差なし（McNemar exact: ideal字幕 +4.4pt p=.625、字幕+ASR vs frames .00 p=1.0、音響gated +2.2pt p=1.0、gated vs random +2.2pt p=1.0、asr_only vs subs_only_ideal 0pt p=1.0）。
- **実ASRは理想的字幕を置換できない**: frames32_subs_ideal .6222 → frames32_subs_asr .5778（−4.4pt）。ASRテキストは字幕より短く認識誤りを含み、Long-Video Lab の理想字幕効果（+17.8pt）は実ASRでは得られない。
- **音響タグ**: 実音響タグ（raw）は悪化させず（.6222 同等）、ゲートで +2.2pt（29/45）だが有意でない。矛盾・ランダム低信頼タグ対照でも変化なし（.6222）。Long-Video Lab で観測された音響タグ −2.22pt の悪化は、今回の音響生徒（FSD 200クラス・30秒ブロック top-3・信頼度付き）＋本プロンプトでは再現されなかった。**ただし45問では検出力が低く、「音響タグが有効」とも言えない**。
- レイテンシ: 映像32フレームは約2.9–3.9s/問、ASRのみ .28s、字幕のみ .76s。

## 4. 判定と限界
| 目標 | 結果 | 判定 |
|---|---|---|
| 独立QA 520問（Long-Video Lab除外動画）での評価 | 520問×3条件 + 98問×5条件 + VMME45問×8条件＝2,410予測完了 | **実施達成** |
| 字幕・画像・音響の寄与比較 | LVB: 字幕追加 −0.6pt（n.s.）/字幕のみ −13.3pt。VMME: 理想字幕 +4.4pt（n.s.）、実ASR −4.4pt、音響gated +2.2pt（n.s.、raw/random同等） | **実施・単純加算の有効性は不支持** |
| 事前学習汚染の対照 | question_only .3776 vs frames32（同98問）.5306（p=.0059） | **汚染シグナル検出（絶対値解釈に注意）** |
| スキーマ準拠率だけでない内容正確性 | 本レポートは選択肢QAの正答率＋教師イベントは根拠プロキシ・人手レビュー候補で評価（`TEACHER_DISTILLATION_REPORT.md`） | 一部（人手GTなし） |
| 長編の因果・伏線・予測理解 | QA-520の質問カテゴリ別正解率とイベント抽出で限定的に観察。人手GTによる因果・伏線評価は未実施 | **未達/限定的** |

- **限界**: 単一VLM（Qwen3-VL-4B fp16）・単一プロンプト・greedy・選択肢QAのみ。人間の長編理解（因果・伏線・予測）の直接評価ではない。VMME 45問はCI幅±13pt程度で有意差検出が困難。Qwen3-VL-4B の事前学習汚染（question_only .378）を排除できない。字幕は公開字幕（LVB）・公式SRT（VMME）、ASR/OCR/音響タグは自動生成で誤りを含む。レイテンシはT4 GPU実測でありAndroid実機ではない。
- **ユーザー向け示唆**: 長編QAでは「32フレーム視覚」を基本とし、字幕・ASR・音響タグは条件付きで追加（コスト増・有意な利得は未確認）。コストを抑えるならフレーム16〜32、字幕は必要時のみ。イベント抽出による圧縮は次節（教師蒸留）を参照。
