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
- **長編動画・教師蒸留（Phase 6/7）**: <!-- PENDING_7 -->
- **Android 軽量化（Phase 8）**: <!-- PENDING_8 -->
- **統合評価（Phase 9）**: <!-- PENDING_9 -->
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

## 8. Phase 6: 信頼度付きマルチモーダル融合 <!-- PENDING_6 -->
## 9. Phase 7: 長編動画理解・教師イベント・蒸留 <!-- PENDING_7 -->
## 10. Phase 8: Android向け軽量化 <!-- PENDING_8 -->
## 11. Phase 9: 統合評価 <!-- PENDING_9 -->

## 12. 目標判定サマリー（計画時目標に対する結果）
（PENDING_FINAL_TABLE: 視覚/能動/追跡/音響/ASR/長編/Android/統合の達成・未達を一覧で確定）

## 13. ライセンス・漏洩・再現性
- 詳細 `LICENSE_AUDIT.md`, `DATA_LEAKAGE_AUDIT.md`, `REPRODUCE.md`, `DATASET_MANIFEST.json`。
- 研究限定の主要項目: MOT17 由来 ReID/追跡重み（研究・非商用）、YOLO11s/Ultralytics（AGPL-3.0）＋MOT17 FT重み、ESC-50（CC BY-NC 4.0）由来の音響生徒・教師ヘッド、LongVideoBench（CC-BY-NC-SA 4.0）、Video-MME（研究用）、SenseVoice 重みライセンス要確認。Stage8 視覚 CNN/HGB/時系列（Blender CC-BY + 合成）は比較的制約が軽いがコード/利用条件は研究用。
- 生メディア・Qwen/AST/CLAP/SenseVoice バックボーン等の大型事前学習重みはリポジトリ非保存（取得URL・ハッシュ・手順を記録）。保存した Stage8 自前重みはロード再検証・SHA256SUMS 対象。

## 14. 再現手順と成果物
- `REPRODUCE.md` に全Phaseのコマンド・環境・復元手順を記載。`gpu/*.py`（実行スクリプト）、`scripts/*.py`（集計・監査・検証）、`results/`（結果JSON/CSV/NPZ/fixture）、`weights/`（モデル重み）、`docs/`（EVENT_SCHEMA.json, v4_predict.py）。`results/SHA256SUMS.txt` に全ファイルのSHA256を記録（検証は `scripts/verify_deliverables_stage8.py --check`）。

## 15. 結論と次の研究課題
- （PENDING_FINAL_CONCLUSION）
