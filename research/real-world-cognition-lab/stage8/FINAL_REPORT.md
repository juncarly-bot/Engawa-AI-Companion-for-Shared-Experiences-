# Stage 8 最終報告（FINAL_REPORT）
## Engawa Perception & Multimodal Learning Laboratory — Active Perception, Temporal Scene Understanding & Reliable Multimodal Learning

- 実施日: 2026-12-19 / ブランチ `research/active-perception-stage8`（起点 `3c7b11402918d754f870baec31c1290b8d9d4330`）
- 保存先: `research/real-world-cognition-lab/stage8/`
- 参考（重複実行せず引継ぎ）: Stage 7 `research/multimodal-stage7`（考察・監査）、Long-Video Teacher Lab `669436f`（長編教師QA結果）、`research/episodic-memory-relationship` `49727d0`、`research/personality-conversation-lab` `251edd1`
- GPU: Colab T4（旧 `engawa-s8` → 複数回のセッション消失を経て `engawa-s8-lead`）。開始残高 **112.42 CU**（10:39 JST）、追加消費上限 **35 CU**、最低予備 **28 CU**。詳細は `CU_USAGE.md`。
- 区分の原則: 実データ / 合成・制御イベント / 代理評価 / 構築シミュレーション / 未検証・未実施を各節で明記。人手GTと機械proxyを混同しない。有料API 0、Astra封印データ未アクセス、生メディアはリポジトリ非保存。

---

## 0. エグゼクティブサマリー
- Stage7 の弱点（独立追跡 IDF1 .5323 / 再登場 .440、Conformer-lite P .4466 / onset .454s、重要イベント recall .4389、ASR 小標本）を受け、**データ・分割・評価・軽量モデル・Android変換・統合**を一貫して再構築した。
- **視覚（Phase 2）**: 200特徴 HGB8、差分画像 CNN（79.6k params）、時系列 MLP/TCN/GRU/Transformer と蒸留 v1/v2 を同一制御ベンチ（1,768クリップ）で比較。**S8-CNN が拡張重要8種 macro recall .9889 / precision .9036** を達成（S7互換 .9852/.9925）。一方、strict Recall@3 .7778 は目標 .90 未達、映画 scene proxy は CNN F1 .3825 で HGB8 .7108 に劣り、用途依存のトレードオフを定量化。v2 蒸留は TCN recall .597 まで改善するも CNN に遠く及ばず。
- **能動的知覚（Phase 3、シミュレーション）**: 固定間隔/差分トリガ/AdaptiveTurbo忠実移植/ActiveGaze を比較。全5目標同時達成は未達（固定7は選択率14.3%だが recall .842、固定6/ActiveGazeは recall .86–.97だが選択率16%前後）。領域クロップ選択精度@1は .4306 で学習型ROIが必要。
- **追跡・ReID（Phase 4）**: dev漏洩を除去した clean ReID（02/04/05/09 学習）で test11 rank1 .7401（Stage7 .7494 と同等）、dev 10/13 は .567/.568 と Stage7 公表値の楽観性を確認。融合検出器は test11 F1 .7912/AP50 .7366 と改善するも、選択トラッカーは **test11 IDF1 .6241（目標 .70 未達）/ 再登場 .5625（目標 .60 未達）/ IDSW 62**。Stage6等価 .5874/再登場 .303 から改善。
- **音響（Phase 5）**: ESC-50 教師数値は Stage7 と完全一致再現（ensemble 混合 Macro-F1 .6890）。FSD50K 5,576実録音（CC0/CC-BYのみ）で教師 ensemble macro-F1 .4704 / mAP .5655。マルチタスク Conformer-lite（597k params, 250出力）はブランチ別損失修正後、ESC clean top1 .6275 / 混合 macro-F1 .4606 / event P .3962・R .5000・onset .471s、FSD eval macro-F1 .2212 / mAP .2356。温度校正で Top-1 ECE .1311→.0434。いずれも目標（.75 / P .70 / R .65 / onset .40s）未達。未知音AUROC .625、弱い音響的手がかりの内心断定は不採用。
- **ASR（Phase 5）**: Stage7非重複 FLEURS 64本/言語×3言語で SenseVoiceSmall vs Whisper-small を再評価。SenseVoice は SNR0 CER ja **.1066** / en WER **.1291** / zh CER **.1069** で目標 ≤.18 を3言語達成（Whisper は en のみ）。読み上げ音声であり自然会話・話者交代は未実施。ASR経路と環境音経路を分離。
- **長編動画・教師蒸留（Phase 6/7）**: Long-Video Lab 136/136 と整合する Qwen3-VL-4B fp16 の新規評価基盤で 2,410予測を完走。QA-520 は frames32 **.5692**（296/520）が最良で subs_only .4365 / frames32+subs .5635（字幕付加の利得なし）。ablation 98問で question_only **.3776**（有意な汚染シグナル p=.0059）。VMME 45問は frames32 .5778・理想字幕+4.4pt・実ASR −4.4pt・音響gated .6444 でいずれも有意差なし。教師イベント171件は Common Event v1 スキーマ 1.0 準拠だが字幕 grounding proxy **.275** と内容未検証。ナラティブMC は question_only .875 が frames32 .75 を上回り汚染で能力証拠に使えない。項目6融合シミュレーションは clean で naive .3734 / cross-attn .4008、音響欠落時 naive .1849・cross .0935 と崩壊し、gated が .359 を維持（人工的制御シミュレーション）。ゲームUI proxy は **HGB8 零ショット AUROC .5838 と frame-diff .7075 に転移せず**、OCR数値変化は上端530/下端532に集中（11タイトル13動画1,050フレーム、OCR proxy）。
- **Android 軽量化（Phase 8）**: 視覚5種＋音響生徒について ONNX FP32/FP16/動的INT8/静的INT8（実特徴校正）、TFLite FP32/動的/fullINT8（視覚MLP）、50%プルーニング、QAT（FX/STE）を一括変換・現物検証。**S8-CNN fp32 326,855B で recall 1.0 / prec .90 / parity 0 が本命**。静的INT8は実特徴校正で破綻を解消（CNN .8958、Stage7失敗の原因解消）、動的INT8はサイズ1/3だが約4.5–6倍遅く不採用、FP16 GRUは CPU ORT 非対応。音響生徒 fp32 2.43MB・ESCマクロF1 .4169（INT8で軽度劣化）で static/dynamic を比較実測。3バンドルは **1.39MB(5) / 7.27MB(13) / 20.90MB(30)** で全てサイズ目標達成・構成差別化。ただし測定点は Colab CPU で、**APK統合・Android実機・NNAPI/XNNPACK・熱/バッテリーは未実施**。
- **統合評価（Phase 9）**: 15/30/60分の映画連続ストリームに制御イベント（視覚オーバーレイ・ESC音響・字幕）を注入し、offline 3本（wall 168/311/552s、RTF .190/.173/.154、ドロップ0）と realtime 3本（2fps実時間ペーシング）を完走。OCR 字幕 recall .875–1.0、視覚注入 recall .27–.44/precision .08–.12、音響 recall 0–.25/誤発火6–20/min、イベント24–31/min と過多、v4 answerable 正答 .25–.42（キーワード判定は過大評価気味）・unanswerable 棄却 .33–.67。realtime は計算 busy 2割弱ながら重いOCR/ASRでフレーム予算超過・ドロップが発生。**意味理解・因果・予測・矛盾検出・欠落耐性・実ライブ/実機は未実施であり、目標未達を明記**。
- 主要な未達・事故は `FAILURE_ANALYSIS.md` に集約（v1蒸留崩壊、strict Recall@3、追跡目標、音響目標、LVB字幕スキーマバグ、VMMEタグ形状バグ、Qwen fp16 CPUロードOOM、Colabセッション消失、Wikimedia 429、旧セッション競合）。

---

## 1. Phase 0: Stage 7 / 長編ラボ再監査（`BASELINE_AUDIT.md`）
- Stage7 `results/SHA256SUMS.txt` **157/157一致**、Long-Video Lab **136/136一致**。主要指標12チェックすべて再計算一致（HGB7 macro recall .4389、追跡 test11 IDF1 .5323 / 再登場 .440 / IDSW 36、Conformer P .4466 / R .5175 / onset .454s、ensemble混合 .6890、SenseVoice ja SNR0 .0786、v4 reject micro .9858 等）。
- Long-Video Lab の字幕効果 **+17.78pt**（frames32 .4889 → +字幕 .6667）、音響タグ **−2.22pt**（.4889→.4667）を生データから再計算確認。Qwen2.5-3B 側も −6.7pt。
- 漏洩監査: Stage7 ReID/YOLO FT は dev 10/13 を学習に含み楽観的 → Stage8 は clean split で修正。Stage7 MLP重み消失は復元不能（記録値のみ正本）。量子化破綻（static INT8 F1 0.0、QAT backend不在）の原因を記録し Stage8 で実特徴校正・タスク精度検証を必須化。
- 旧OpenCode GPUセッションとの競合・引継ぎは `PROGRESS.md` / `FAILURE_ANALYSIS.md` 参照。

## 2. Phase 1: 評価データ改善（`DATASET_MANIFEST.json`, `LICENSE_AUDIT.md`, `DATA_LEAKAGE_AUDIT.md`）
- **実映像19作品**: Blender 11 + Sita Sings the Blues（2Dアニメ, CC0表示/CC BY-SA原作品） + Night of the Living Dead / His Girl Friday / The General / Plan 9（PD実写） + NASA 3。合計 543.7分、3.67GB、SHA256・URL・ライセンス記録。`sita`/`nasa_oceans` は音声なし。
- **実ゲーム11タイトル・13動画**: Wikimedia Commons（GPL/CC BY/CC BY-SA/PDをAPI取得）、40.8分・0.95GB。Stage7 5タイトル + 新規 Xonotic/OpenArena/Tux Racer/Red Eclipse/Gigalomania/Anarch。
- **FSD50K 5,576実録音クリップ**（CC0 2,789 + CC-BY 3.0 2,787のみ、12.68時間、4.03GB、200クラス smeared）。非商用NC・Sampling+は不取得。
- **QA-520**: LongVideoBench val（CC-BY-NC-SA 4.0）から Long-Video Teacher Lab 使用15動画IDを除外した **212動画・520問**（duration group 10分以下229 / 10–60分291、全動画字幕あり）。動画13.98GB・53.67hはエフェメラルVMのみ。
- **VMME fusion サブセット**: 当初計画24動画72問 → 音声・字幕付き実取得 **15動画・45問**（short 36 / medium 9、全動画音声・SRTあり）。
- ドメイン分離: 学習 bbb/tos(+合成)、校正 ed、テスト NEW5（sintel/spring/cosmos/spritefright/agent327）、追加ドメイン Sita/Night/HGF。ReID train 02/04/05/09、dev 10/13、test 11。

## 3. Phase 2: 視覚注意・重要イベント（`VISUAL_ATTENTION_REPORT.md`）
- 17種制御イベント（重要8 + 良性9）1,768クリップ。重要 macro recall / precision / 良性誤発火 / Recall@3 / film proxy。
- **S8-CNN**: recall **.9889** / precision **.9036** / 良性macro .0938（cut .556含む；cut除き約 .036）/ S7互換 recall .9852・precision .9925 / NEW映画 proxy F1 .3825・FA .937 ep/min・選択率2.6%。追加3作品 recall .8988 / precision .7123（良性誤発火 .323）。
- **S8-HGB8**: recall .3750 / precision .7988 / NEW映画 proxy F1 **.7108** / FA .408 ep/min / 選択率3.2%。追加3作品 .5536/.4895。
- **S7-HGB7 再評価**: .3528 / .4568 / proxy F1 .8128 / FA 1.773 ep/min。
- 蒸留 v1 は崩壊（TCN recall .1028 等）、v2 で TCN .5972 / precision .7991 / Recall@3 .8278（MLP .2028、GRU .3389、Transformer .4056）。**CNN が最良軽量候補**。
- 判定: Recall/Precision/FA（制御ベンチ）は CNN 達成、strict Recall@3（.7778<.90）と全目標同時達成は未達。

## 4. Phase 3: 能動的知覚シミュレーション（`ACTIVE_PERCEPTION_REPORT.md`）
- 固定1/2/4/6/7/8/16、frame_diff_trigger、AdaptiveTurbo忠実移植、S8-ActiveGaze（検出器 S8-CNN 主、HGB8 参考）。閾値は OLD ed のみ。
- 結果（CNN）: 固定6 recall .9667/precision .9886/選択率16.7%、固定7 recall .8417/precision .9902/選択率14.3%、ActiveGaze recall .8611/precision .9873/選択率16.1%/crop 0.56回/推定110.5ms、AdaptiveTurbo recall .9667/precision .9858/映画選択率18.6%、差分トリガ .9667/.9858/選択率16.0%。
- 推定API削減（フレーム数比）: 固定6 83.3%、ActiveGaze 77.6%、AdaptiveTurbo 74.0%。**全5目標同時達成なし**。領域ROI精度 .4306、proxy cut recall 低（2Hz .4026）。コストは推定。

## 5. Phase 4: 追跡・ReID・シーングラフ（`OBJECT_TRACKING_REPORT.md`, `TEMPORAL_SCENE_GRAPH_REPORT.md`）
- clean ReID（MobileNetV3-small, BNNeck 128, 13,028 crops/266 IDs, 02/04/05/09）：test11 rank1 **.7401** / mAP .5593、dev10 .5673/.3334、dev13 .5678/.3377。
- 検出器 test11: public_frcnn F1 .7349/AP50 .6059、yolo11s_ft F1 .6999/.6291（dev漏洩注記）、**fused FRCNN+YOLO F1 .7912 / AP50 .7366 / detA .6546**。
- S8Tracker combo_a（fused + clean ReID + CMC + vel_damp .6 + gallery5 + score_low .1、dev選択）：**test11 IDF1 .6241 / MOTA .6313 / IDSW 62 / 再登場同ID .5625 / detA .6578 / HOTA近似 .641**。Stage6等価 .5874/60/.303、S7風(public+s7) IDF1 .6257（参考）。
- 処理: 検出16.6–17.3ms/frame、トラッカー0.3–0.6ms/frame、ReID埋め込み平均約65ms/frame相当（T4概算、画面取得込み/実機未計測）。
- シーングラフ: night/sintel/0ad_test/supertux 各90秒、221イベント（observed 189 / inferred 32）、レビュー候補58件。**関係GTなし・P/R未評価**。night は人物検出0、ゲームは人物誤検出、interacts_with 4件のみ。
- 判定: IDF1≥.70 / 再登場≥.60 / IDSW 50%削減 いずれも未達（再登場 +.123、IDF1 +.092 vs Stage7 は改善）。

## 6. Phase 5: 音響イベント（`AUDIO_EVENT_REPORT.md`）
- 教師再現: ESC clean top1 AST .9187 / CLAP .9463 / ensemble .9587、混合 Macro-F1 default .6053 / val閾値 .6890（Stage7 完全一致）。
- FSD教師: test macro-F1 val閾値 **.4704**（per-class .4842）、mAP **.5655**、実録音混合400本 val閾値 .2331 / mAP .3683。
- 生徒 Conformer-lite MTL（597,706 params, 250出力）: ESC clean top1 .6275 / macro .6106、混合 macro-F1 default .4368 / global .4405 / per-class .4606、event P **.3962** / R **.5000** / onset **.471s**、FSD eval macro-F1 .2212 / mAP .2356、混合400 .1211。T4 CPU?推論4.919ms/5秒、RTF .00014（T4実測）。
- 校正: Top-1 ECE .1311→.0434（温度T=.6101）、クラス別温度で .0378→.0191。未知音AUROC .6247（max conf）。音響的手がかりは弱く（Sigh等 recall 0）、内心断定に不使用。
- 判定: 混合macro≥.75 / P≥.70 / R≥.65 / onset≤.40s すべて未達。Stage7比 clean/混合は改善も event P はやや低下。

## 7. Phase 5 ASR（`SPEECH_RECOGNITION_REPORT.md`）
- FLEURS test 新規64本/言語（Stage7非重複）: SenseVoice ja clean .0869 / snr5 .0898 / snr0 .1066 / realnoise0 .1474、en .0956/.1057/.1291/.2032、zh .0819/.0920/.1069/.1637。Whisper-small ja .1354/.1556/.1839/.2412、en .0658/.0924/.1304/.2361、zh .2491/.3043/.3278/.3427。
- TOS英語映画35区間（参考値）: Whisper WER .1503（.279s/区間）、SenseVoice .1715（.085s/区間）。
- レイテンシ: SenseVoice 0.100–0.114s/clip、Whisper 0.546–0.901s/clip（T4）。
- 環境音保持: ASR強調なしの経路分離。spectral-subを仮適用すると音響生徒 Top1一致率 .825（17.5%変化）。
- 判定: ja/en/zh SNR0 ≤.18 は SenseVoice で達成。自然会話・映画 ja/zh・話者交代は未実施（未達/未実施）。

## 8. Phase 6: 信頼度付きマルチモーダル融合（`MULTIMODAL_FUSION_REPORT.md`）
- **VMME 45問 VLM融合**: frames32 .5778 / 理想字幕併用 .6222 / 実ASR併用 .5778 / 実音響タグ .6222 / gated音響 .6444 / ランダム低信頼音響 .6222（主要差すべて非有意）。実ASRは理想字幕の代替にならない。音響タグは悪化させず、gated が最高だが45問では有意差なし。
- **表現レベル融合シミュレーション**（実モデル出力: S8-HGB8視覚確率＋領域証拠 subtitle信号＋音響生徒ESC確率、train646/test765、構築シミュレーション）: clean F1 は visual_only .3491 / subtitle_only .6400 / audio_only .6356 / visual+subtitle .3590 / naive3 .3734 / confidence_gated .2530 / cross_attention .4008 / confidence_threshold_audio .3170。missing_audio では naive .1849・cross_attn .0935 と崩壊、score-level threshold は .3590 を維持。noisy_audio でも naive .1642 / cross .1773 / threshold .2062（vs .3590）。 contradictory_audio は naive .3362 / cross .3632。**単純連結・小型注意融合はモダリティ欠落/ノイズに脆弱、学習型ゲートはこの規模・設計では改善せず、信頼度付きフォールバックが頑健だが clean 性能は落ちる**。構築シミュレーションであり人手マルチモーダルGTではない。
## 9. Phase 7: 長編動画理解・教師イベント・蒸留（`LONG_VIDEO_UNDERSTANDING_REPORT.md`, `TEACHER_DISTILLATION_REPORT.md`）
- **QA-520（LongVideoBench val、Long-Video Lab除外212動画、全520問、Qwen3-VL-4B fp16 greedy T4）**: frames32 **.5692** [95%CI .5263–.6111] / subs_only .4365 / frames32_subs .5635（字幕追加 −0.58pt, McNemar p=.80）。98問ablation: frames16 .5204 / frames64 .5510 / frames32_time .5408 / adaptive32 .5408、**question_only .3776**（同98問 frames32 .5306 との差 −15.3pt, p=.0059）→ 事前学習汚染シグナル。duration 600s .6201 vs 3600s .5292、L1 .598 vs L2 .542。invalid: subs_only 15/520, question_only 4/98, 映像条件1。平均レイテンシ: frames32 3.18s（3,847 tok, visual 3,620）/ frames64 6.59s / frames32_subs 5.84s / subs_only 2.22s / question_only 0.19s。
- **VMME fusion 45問（15動画）**: frames32 .5778 / subs_only_ideal .5333 / frames32_subs_ideal .6222 / asr_only .5333 / frames32_subs_asr .5778 / +audio_raw .6222 / +audio_gated .6444 / +audio_random .6222（主要比較すべて有意差なし）。実ASRは理想字幕の代わりにならない（−4.4pt）。音響タグは悪化せず、gated で +2.2pt だが非有意。
- **教師イベント抽出（6動画31チャンク: LVB 4本 + TOS + Night 0–30min、約88.9分）**: 171イベント（dialogue 64 / scene 55 / person 31 / action 14 / relation 3 / state_change 3 / audio_event 1、observed 165 / inferred 6、1.2–1.95 events/min）。**スキーマ準拠 171/171=1.0（自前・Common Event v1投影とも）** だが、字幕語彙一致による内容 grounding proxy は **47/171=.275**（Night .028）に留まり、**スキーマ準拠≠内容正確**。JSONL 63KB→zlib 12.6KB。レビュー候補40件を分離。教師出力は蒸留ラベルとして直接使用せず、人手検証が必要。
- **ナラティブ評価（AI作問16MC+4自由記述、汚染対照）**: frames32 .750 / +字幕 .812 / +イベント .833（12問）/ **question_only .875** → 映像条件が知識のみ対照を下回る。**能力証明には使えない**（汚染・作問バイアス）。自由記述 keyword は frames32 0/4、字幕 2/4。
- **視覚蒸留 v1/v2**: v2 TCN recall .5972/precision .7991 まで改善するも S8-CNN（.9889/.9036）に遠く及ばず。200特徴時系列蒸留より CNN 直接量子化が本命。
## 10. Phase 8: Android向け軽量化（`ANDROID_MODEL_HANDOFF.md`）
- 環境: Colab VM **CPU**（ONNX Runtime CPU EP / TFLite interpreter / PyTorch）。**Android実機・APKなし**。全変換で held-out タスク精度を実測、パリティ検証、SHA256・ライセンス・op・fixture 記録。
- **視覚 S8-CNN（79,537 params, 閾値 .81, 36 NEWクリップ）**: fp32 ONNX 326,855B recall **1.000**/precision **.900**（parity 0.0）、dynamic INT8 101,317B .9375/.8947（3.5ms CPU、fp32 0.77ms より遅い）、static INT8 QDQ（実特徴80本校正）114,970B **.8958/.8421**（0.48ms、最速）。**Stage7 の static INT8 破綻（F1 0.0）は実特徴校正で解消**（CNN は −10.4pt recall）。fp16 172,933B（CPU未評価）。
- 視覚時系列（v1蒸留、参考）: TCN fp32 .1028/.5692 → static .175/.5575、GRU fp32 .225/.4821 → static 同等、Transformer .3833/.575 → static .7889/.4965、MLP fp32 .0056/.08 → static .0139/.1667。**v1蒸留MLP/TCN系は性能が低く採用候補は CNN**。
- **MLP 追加検証**: 50%プルーニング+FT fp32 641,560B recall .0667/prec .5217、static 183,146B .1083/.5342。QAT: torch FX-QAT 成功（.0306/.3235: Stage7のCPU backend不在を解消）、STE fake-quant 成功（.10/.5373）。TFLite（Keras再実装、sigmoid出力、parity 1e-6）: fp32 635,732B .0056/.08、dynamic INT8 162,920B .0056/.069、full INT8 164,760B .0083/.1034。
- **音響 Conformer-lite（250クラス、597,706 params）**: fp32 ONNX 2,425,977B ESC macro-F1 .4169 / FSD .1796 / event F1 .2873 / onset .566s、CPU 9.08ms/5s。dynamic INT8 736,828B ESC .4176/FSD .1789 だが **54.0ms（約6倍遅い）**。static INT8 815,969B ESC .3998/FSD .1628 / event F1 .2655 / onset .641s、9.38ms。**fp32 推奨、次点 static INT8、dynamic INT8 は遅く不採用**。fp16 1,249,777B（CPU未評価）。
- **バンドル**: ultra_light 1,459,823B（1.392MB, 5ファイル）、standard 7,626,028B（7.273MB, 13）、high_accuracy 21,918,674B（20.903MB, 30）。全て目標内・構成差別化（Stage7の同一構成問題を解消）。fixtures は `results/android/fixtures_s8.json`（視覚6種・音響3種、sigmoid後期待値）。イベント出力は Common Event v1（`docs/EVENT_SCHEMA.json`）に準拠し、Android移植手順・前処理・閾値・ライセンス注意を `ANDROID_MODEL_HANDOFF.md` に記載。
- 判定: サイズ・タスク精度・遅延・パリティ・量子化前後を実測し比較完了（Colab CPUのみ）。**Android実機レイテンシ/RAM/APK統合は未実施**。
## 11. Phase 9: 統合評価（`END_TO_END_REPORT.md`）
- 15分 Sintel / 30分 His Girl Friday 先頭 / 60分 Night of the Living Dead 先頭の 2fps 連続ストリームに視覚オーバーレイ（notification/subtitle_change/hud_change）と ESC 音響イベント（2.5s, SNR5dB）を注入し、フレーム取得→視覚特徴+HGB8→YOLO人物+IoU追跡→OCR（8秒毎）→SenseVoice ASR（10秒毎）→Conformer音響生徒（5秒窓2.5秒毎）→構造化イベント→メモリ→保留v4（スクリプト18問）→反応候補を接続。
- **Offline**（wall 168.4 / 310.8 / 552.4s、10.55 / 11.58 / 13.03 fps、RTF .1896/.1727/.1535、compute busy ~.99、ドロップ0、RSS 3.1–3.4GB、VRAM 1.07GB）: 視覚注入 recall .2727/.375/.4375・precision .08/.12/.102（strict onset recall 0/.208/.271、平均遅延 3.67/3.28/2.33s）、OCR字幕 recall 1.0/.875/1.0、音響 recall 0/.25/.0833・window誤発火 19.8/20.0/6.0 per min、イベント総数 361/809/903（24–31/minと過多）、v4 answerable正答 .4167/.25/.4167・unanswerable棄却 .333/.50/.667、反応 6.42/6.47/5.48 per min。ステージ平均: visual 45–48ms/frame、OCR 271–513ms/call（p95最大1.54s）、ASR 107–112ms/10s、音響生徒 4.7–4.9ms、YOLO 14ms/2frame、tracking .01–.04ms。
- **Realtime**（2fps実時間ペーシング、計3本完走）: 15分 wall 888.0s・busy .1868・max backlog 4.556s・**dropped 34**、30分 wall 1800.0s・busy .1679・max backlog 1.675s・**dropped 10**、60分 wall 3600.0s・busy .1504・max backlog 0.737s・**dropped 3**。イベント出力は3本ともofflineと同一（361/809/903件、決定的）。平均busyは15–19%と余力があるが、OCR（平均0.26–0.51s・p95 0.44–1.15s）等の重処理がフレーム処理と同期実行され単一フレーム予算0.5sを超えると遅延・ドロップを生む。詳細は `END_TO_END_REPORT.md`。
- **判定**: パイプライン接続・offline/realtime計測・注入イベントGT評価を実施したが、**視覚注入検出・音響イベント検出・イベント重要度選別・v4証拠検索・意味理解（状態/危険/目的/進行/因果/予測）・矛盾/欠落耐性は重大な未達**。v4ハーネスのmodality/数字トークンバグを修正（answerable 0→.25–.42）。キーワード一致評価の限界、ASR偶然一致による誤回答、OCR誤読トリガーの反応過多を記録。

## 12. 目標判定サマリー（計画時目標に対する結果）
| 領域 | 目標 | 結果（実測） | 判定 |
|---|---|---|---|
| 視覚 重要イベント | Recall≥.85 | S8-CNN 拡張 macro **.9889**（S7互換 .9852） | 達成（合成制御ベンチ） |
| 視覚 重要イベント | Precision≥.80 | S8-CNN **.9036** | 達成（合成制御ベンチ） |
| 視覚 誤発火 | ≤1/min | NEW映画 proxy HGB8 .408 / CNN .937 ep/min（制御） | 達成（測定範囲） |
| 視覚 Recall@3 | ≥.90 | CNN .7778 / Transformer v1 .8333; v2 TCN .8278、Transformer v2 .8361 | 未達 |
| 視覚 選択率 | ≤15% | 映画発火率 CNN 2.6% / HGB8 3.2% だが能動サンプリング固定6=16.7%、ActiveGaze=16.1%、固定7=14.3% | 部分（同時達成なし） |
| 能動的知覚 | 5目標同時 | 固定7 Recall .842/選択率14.3%、固定6 .967/16.7%、ActiveGaze .861/16.1%、ROI精度 .431 | 未達 |
| 追跡 IDF1 | ≥.70 (test11) | 選択 combo_a **.6241**（Stage7 .5323 +.092） | 未達 |
| 追跡 再登場 | ≥.60 | **.5625**（Stage7 .440 +.123） | 未達 |
| 追跡 IDSW | 50%削減 | 62（Stage6等価60） | 未達 |
| 検出器 | — | fused test11 F1 **.7912** / AP50 **.7366** | 改善達成 |
| ReID clean | — | test11 rank1 **.7401** / mAP .5593; dev 10/13 .567/.568 | Stage7漏洩を除去 |
| 音響 混合 Macro-F1 | ≥.75 | 教師 .6890 / 生徒 .4606（global）/ .4606 | 未達 |
| 音響 イベントP / R | ≥.70 / ≥.65 | 生徒 .3962 / .5000 | 未達 |
| 音響 onset MAE | ≤.40s | .471s | 未達 |
| 音響 校正 | ECE改善 | Top-1 ECE .1311→.0434、クラス別 .0378→.0191 | 達成 |
| 音響 未知音 | 実用検出 | AUROC .6247 | 未達 |
| ASR SenseVoice | ja SNR0 CER≤.18（独立） | ja .1066 / en .1291 / zh .1069（FLEURS新規64本、読上） | 達成（読上音声） |
| ASR 自然会話・話者交代 | 検証 | 未実施 | 未実施 |
| 環境音保持 | 経路分離 | ASR強調なし（構造上保持）。spectral-subで音響Top1の17.5%変化 | 分離設計 |
| 長編 QA-520 | 520問独立評価 | 2,410予測完了（frames32 .5692、subs併用 .5635、question_only .3776） | 実施（字幕利得なし・汚染あり） |
| 長編 寄与比較 | 画像・字幕・音響 | LVB字幕 −0.6pt、VMME理想字幕 +4.4pt/実ASR −4.4pt/音響gated +2.2pt（非有意） | 実施（有意利得なし） |
| 教師イベント | スキーマ・内容 | 171/171=1.0 準拠、grounding proxy .275、レビュー候補40 | スキーマ達成・内容未検証 |
| ナラティブ | 対照付き | question_only .875 > frames32 .75 | 汚染により不可 |
| Android 変換 | 量子化前後・parity・遅延 | fp32/dyn/static/fp16 ONNX・TFLite・QAT・pruning 実測、static INT8破綻解消（CNN .8958） | 達成（Colab CPU） |
| Android バンドル | ≤5/15/30MB | 1.392MB(5) / 7.273MB(13) / 20.903MB(30) 全て達成・構成差別化 | 達成 |
| Android 実機 | APK・実機 | 未実施 | 未実施 |
| 統合 15/30/60分 | offline+realtime | offline 3本完走（wall 168/311/552s、RTF .154–.190、ドロップ0）。realtime 3本完走（wall 888/1800/3600s、RTF 1.0、busy .150–.187、ドロップ 34/10/3） | 計測完了・検出精度は重大未達 |
| 統合 意味的捕捉 | 高捕捉・低誤発火 | 視覚R .27–.44/P .08–.12、音響R 0–.25/誤発火6–20/min、OCR .875–1.0、イベント24–31/min | 未達 |
| 個人適応 | Few-shot等 | Stage8計画外（次段階） | 未実施 |

## 13. ライセンス・漏洩・再現性
- 詳細 `LICENSE_AUDIT.md`, `DATA_LEAKAGE_AUDIT.md`, `REPRODUCE.md`, `DATASET_MANIFEST.json`。
- 研究限定の主要項目: MOT17 由来 ReID/追跡重み（研究・非商用）、YOLO11s/Ultralytics（AGPL-3.0）＋MOT17 FT重み、ESC-50（CC BY-NC 4.0）由来の音響生徒・教師ヘッド、LongVideoBench（CC-BY-NC-SA 4.0）、Video-MME（研究用）、SenseVoice 重みライセンス要確認。Stage8 視覚 CNN/HGB/時系列（Blender CC-BY + 合成）は比較的制約が軽いがコード/利用条件は研究用。
- 生メディア・Qwen/AST/CLAP/SenseVoice バックボーン等の大型事前学習重みはリポジトリ非保存（取得URL・ハッシュ・手順を記録）。保存した Stage8 自前重みはロード再検証・SHA256SUMS 対象。

## 14. 再現手順と成果物
- `REPRODUCE.md` に全Phaseのコマンド・環境・復元手順を記載。`gpu/*.py`（実行スクリプト）、`scripts/*.py`（集計・監査・検証）、`results/`（結果JSON/CSV/NPZ/fixture）、`weights/`（モデル重み）、`docs/`（EVENT_SCHEMA.json, v4_predict.py）。`results/SHA256SUMS.txt` に全ファイルのSHA256を記録（検証は `scripts/verify_deliverables_stage8.py --check`）。

## 15. 結論と次の研究課題
- **達成したこと**: Stage7 の監査・データ分離を土台に、実映像19作品・実ゲーム11タイトル13動画・FSD50K 5,576実録音・QA-520・VMME 45問の評価基盤を構築。制御ベンチで S8-CNN が視覚重要イベント recall .9889/precision .9036（合成）を達成し、clean-split ReID で Stage7 dev の楽観性を摘発、融合検出器・S8Tracker で test11 を改善（IDF1 .6241、再登場 .5625）。音響は Stage7 教師を完全再現し FSD50K 実録音・マルチタスク生徒・校正・未知音を評価。ASR は非重複 FLEURS 64本/言語で SenseVoice が3言語 SNR0≤.18 を達成。長編は Qwen3-VL-4B で 2,410予測（QA-520/ablation/VMME融合）を完走し、字幕・ASR・音響タグの単純付加に有意な利得がないこと、question_only 汚染（.3776、ナラティブ .875）を検出。教師イベントはスキーマ1.0だが grounding .275 と内容未検証を明示。Android は ONNX/TFLite/QAT/pruning の変換別タスク精度・parity・遅延を実測し、static INT8 破綻を実特徴校正で解消しつつ動的INT8の低速と劣化を確認、3バンドル（1.39/7.27/20.90MB）を構築。統合は 15/30/60分 offline/realtime を最後まで計測し、ボトルネック（OCR・視覚特徴・イベント過多・低精度検出）を定量化。
- **未達・残課題（優先順）**: (1) 視覚重要イベントの実映像・注入スケール不変なドメイン適合検出器（ROIヒートマップ/HUD検出・OCR ROI学習）と閾値校正、(2) 音響イベント検出の精密化（誤発火6–20/minの抑制、SED教師、クラス別校正）、(3) イベント重要度選別・重複統合・矛盾検出・モダリティ欠落耐性を備えた世界モデル向けイベント層と v4 の構造化証拠検証、(4) 追跡 IDF1/再登場/IDSW の目標達成と実ゲーム/アニメのドメイン適合、(5) 長編の内容正確性を人手アノテーションで評価し、字幕・音響タグの条件付き利用を設計、(6) Android実機（NNAPI/XNNPACK）でのレイテンシ・RAM・発熱・APK統合と ESC-50 非依存の商用可能音響モデル再学習、(7) 個人適応（Few-shot/Prototype、ユーザー画面・作品への適応、ロールバック、誤フィードバック耐性）は次段階の研究課題。
- **運用上の教訓**: 重み・評価予測の即時保存とローカルバックアップ、長寿命execでのセッション維持、生ファイル形式の実物検証（字幕JSON・音声タグ形状・fixture）、CPU RAMピークを考慮したGPU直接ロード、公開素材サイトへの配慮ある逐次取得、単一GPU担当セッションの徹底。詳細は `FAILURE_ANALYSIS.md`・`CU_USAGE.md`・`PROGRESS.md`。
