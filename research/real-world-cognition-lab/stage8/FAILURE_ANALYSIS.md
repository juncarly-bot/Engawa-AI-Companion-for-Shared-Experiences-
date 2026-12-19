# Stage 8 失敗・限界分析（FAILURE_ANALYSIS）

- 対象: `research/real-world-cognition-lab/stage8/`（`research/active-perception-stage8`、起点 `3c7b114`）
- 原則: 未達・破綻・バグ・環境事故を隠さず記録し、修正できたものは修正後の数値と再現条件を併記する。合成・制御・代理評価と人手GT・実環境を混同しない。

## 1. 視覚的注意・重要イベント（Phase 2/3）
- **蒸留 v1 の崩壊**: 軽量時系列 MLP/TCN/GRU/Transformer への蒸留 v1 は低性能（TCN recall .1028、MLP macro recall .0056）。原因は (a) 200特徴のスケール未標準化、(b) 教師確率平均が弱い HGB8 に引っ張られた教師信号、(c) 学習クリップ 160 本のみ。(d) Transformer の位置埋め込み長不足と `isnan` 未定義エラーで初回実行が失敗。
  - 対策: v2（標準化 mean/std 保存、ハードイベント窓ラベル pos_weight 4、ソフト教師 0.3、OLD train 160 本を 128/32 に分割し閾値選択）→ TCN recall .103→.597、precision .799 に改善するも **S8-CNN（recall .9889 / precision .9036）に遠く及ばず**。OLD 映画 2 本・160 クリップの規模では 200 特徴からの時系列学習は不利。
- **S8-CNN と HGB8 のトレードオフ**: CNN は合成オーバーレイ検出に非常に強い（拡張 macro recall .9889、S7互換 .9852）が、**映画の scene cut proxy は F1 .3825 / FA .937 ep/min** と弱い（cut を学習で陽性扱いしているため良性 cut 誤発火 .556）。HGB8 は映画 proxy F1 .7108 / FA .408 ep/min だが拡張 recall .3750 と低い。Stage7 HGB7 再評価は proxy F1 .8128 / FA 1.773 ep/min。**「画素変化」と「意味的重要度」は用途依存**で単一モデルでは両立しない。
- **追加3作品（Sita 2Dアニメ / Night・HGF 実写）**: CNN recall .8988 / precision .7123 とオーバーレイ検出は転移するが、良性誤発火 .323（HGB8 .513）と実映像の自然変化に弱い。**実作品の自然イベント性能ではない**。
- **未達目標**: strict Recall@3（onset〜onset+2 の top-3 フレーム）は CNN .7778 で目標 .90 未達（持続イベントは onset 以降に上位フレームが来やすい定義上の厳しさがある）。全5目標の同時達成は未達。
- **能動的知覚シミュレーション（Phase 3）**:
  - 全5目標（Recall≥.85, Precision≥.80, 誤発火≤1/min, Recall@3≥.90, 選択率≤15%）を同時達成する動作点なし。固定6は Recall .9667/Precision .9886 だが選択率 16.7% で僅かに超過。固定7は選択率 14.3%（達成）だが Recall .8417 で .85 に僅かに不足。ActiveGaze は Recall .8611/Precision .9873 だが選択率 .161（>15%）で crop/OCR 呼び出し 0.56回/クリップ・推定処理 110.5ms と固定6の約3.5倍。
  - 既存 AdaptiveTurbo 忠実移植は base 3000ms が 2fps 換算で 16.7% 相当、映画選択率 18.6% で目標超過。静止バックオフは連続的な映画の動きで発動しにくい。
  - 領域クロップ/OCR 優先の領域ターゲティング精度@1 は .4306 と低く、**特徴量ヒューリスティックでは ROI 選択に不十分**。学習型ヒートマップ/OCR ROI 検出器が必要。
  - 映画 proxy cut recall は固定間隔でも低く（2Hz で .4026）、1フレーム参照の proxy cut を「観察フレーム上で捉える」設計自体が不向き。シーン境界は別途低コスト常時検出（ffmpeg scene等）が適切。
  - コスト・API 削減は推定値（低解像度観察 8ms・高解像度 120ms・114 tokens/frame 仮定）であり実機/実API計測ではない。HGB8 検出器ではポリシー性能が検出器性能に強く依存し Recall≤.20。

## 2. 追跡・ReID・シーングラフ（Phase 4）
- **Stage7 の dev 漏洩**: Stage7 ReID は dev 10/13 を含む6系列で学習、YOLO11s-FT も dev を含む。Stage8 は ReID を 02/04/05/09 のみで再学習（clean split）。未見 dev 10/13 の rank1 は .5673/.5678 と Stage7 公表の高値より大幅に低く、**Stage7 の dev 選択が楽観的だった**ことを定量的に確認。test11 rank1 は .7401（Stage7 6系列学習 .7494 から −0.9pt に留まる）。
- **検出器融合は追跡改善に直結しない**: fused (public FRCNN + YOLO11s-FT WBF) は test11 F1 .7912 / AP50 .7366 と単体を大きく上回るが、選択トラッカー combo_a の test11 IDF1 は **.6241（目標 .70 未達）**、再登場同ID率 **.5625（目標 .60 未達）**、IDSW 62（Stage6等価 60 から +2、Stage7 36 より多い）。dev IDF1 でも fused 構成 .4762 は S7風 public+s7_reid .4956 より低く、**検出精度と ID 一貫性の分離**が示された。
- **appearance 融合 (BoT-SORT 風)**: dev IDF1 .3546 と大幅に低く不採用。IDSW は減る（688 vs Stage6等価 864）が dev 選択では不利。
- **処理時間の未計測範囲**: トラッカー更新 0.3–0.6 ms/frame、YOLO11s-FT 16.6–17.3 ms/frame、ReID 埋め込み抽出は平均 65ms/frame 相当（3系列で約150秒）。合計 80–100ms/frame は T4 概算で、**画面取得（JPEGデコード）込みの通し計測・Android実機計測は未実施**。
- **動的シーングラフ**: 幾何ヒューリスティックのみで人手関係GTがなく **P/R 未評価**。`night`（暗い低解像度実写）は人物検出0でイベント0、2Dゲーム SuperTux は人物クラス誤検出（2Dスプライト/背景）でドメインギャップが顕著。`interacts_with` は4件のみ。near は成立時のみで継続区間・接近/離脱・状態変化は未実装。学校/映画の関係正解率はレビュー待ち（候補58件）。

## 3. 音響イベント（Phase 5）
- **教師**: ESC-50 混合 Macro-F1 は Stage7 再現 .6890（目標 .75 未達、同一レシピ・完全一致再現のため改善なし）。FSD50K は CC0/CC-BY のみ 5,576 クリップ（公式の約11%）・200クラス smeared ラベルのため AST .1345/CLAP .3255/ensemble .4704（val閾値, macro-F1）、mAP .5655 と低い。全 dev 40k 規模の学習には未達。
- **生徒 Conformer-lite MTL**: 初回実装は 250 クラス一括 BCE で ESC ヘッドが学習不足（val macro-F1 .145 崩壊）＋校正計算 IndexError。**ブランチ別損失（ESC/FSD）へ修正**し再学習して ESC clean top1 .6275 / macro-F1 .6106、混合 Macro-F1 .4606（global thr）、FSD eval macro-F1 .2212 / mAP .2356 まで回復。ただし **混合 Macro-F1 目標 .75・event P .396/R .500（目標 .70/.65）・onset .471s（目標 .40s）すべて未達**。Stage7 Conformer（P .4466/R .5175）から P は低下。
- **蒸留の代理性**: 教師のクリップ確率を「音源活動フレーム」へ割り当てた frame-level 蒸留は真の frame-level 教師出力ではなく代理。AST/CLAP は可変長フレーム SED に向かず、SED 教師やスライディング窓教師が必要。
- **未知音・校正**: 未知音 AUROC は max confidence .6247 / 負エントロピー .5652 で弱い（ESC既知 vs FSD未知は類似音を含む限界もある）。温度スケーリングで Top-1 ECE .1311→.0434、クラス別温度で .0378→.0191 と校正は改善したが macro-F1 目標には直結しない。
- **音響的手がかり**: FSD eval で Laughter F1 .245、Speech .306、Breathing .383、Cough .318、Screaming .298、**Sigh/Gasp/Crying/Whispering/Shout/Child_speech は recall 0**。**内心・感情の断定には使えない**。
- **ライセンス**: 生徒・教師ヘッドは ESC-50（CC BY-NC 4.0）由来のため非商用研究限定。Android 商用配布には ESC を除いた再学習が必要。

## 4. ASR・音声経路（Phase 5 ASR）
- FLEURS test は**読み上げ音声**であり自然会話ではない。日本語・中国語の映画音声/自然会話・話者交代・ダイアライゼーションは未実施。
- TOS 映画音声の WER は公式英字幕を参照した参考値（字幕は完全転記でなく BGM/重なりを含む）で、映画対話の厳密精度ではない。
- Stage7 の 16 本/言語は小さく楽観バイアスを含む可能性があり、新規64本で CER は上昇（例: SenseVoice ja clean .0536→.0869）。目標 SNR0 ≤.18 は SenseVoice で3言語達成（ja .1066 / en .1291 / zh .1069）だが Whisper は ja .1839 / zh .3278 で未達。
- 音声強調・分離は Stage7 の失敗（スペクトルサブ・Demucs が悪化）を受け再試行せず。ADA 型分離は未導入。ASR 経路と環境音経路を分離したため構造上は環境音を保持するが、spectral-sub を仮適用すると音響生徒の Top1 予測が 17.5% 変化（Top1一致率 .825）。正解ラベルでの保持率低下は未測定。
- SenseVoiceSmall の重みライセンスは ModelScope/HF モデルカードで商用配布時に再確認が必要（未確認事項）。HF ミラー `FunAudioLLM/SenseVoiceSmall` を使用（modelscope hub ダウンロードは環境で停止）。

## 5. 長編動画理解・教師蒸留・融合（Phase 6/7）
- **字幕・音響の単純付加は条件依存**: LVB QA-520 で frames32 .5692 → frames32_subs .5635（−0.58pt, p=.80）。字幕のみ .4365（−13.3pt）。一方 VMME 45問では理想字幕 +4.4pt、実ASR併用は −4.4pt、音響gated +2.2pt。いずれも有意差なし。Long-Video Teacher Lab の字幕 +17.78pt は再現されず、**字幕常時併記は入力トークン・レイテンシを約2倍にして利得が確認できない**。
- **実ASRは理想字幕の代用にならない**: frames32_subs_ideal .6222 → frames32_subs_asr .5778。ASR認識誤り・情報欠落。n=45でCI幅大（±13pt）。
- **事前学習汚染**: LVB 98問サブセットで question_only .3776（37/98）が偶然水準を大きく上回り、frames32（同98問）.5306 との差 −15.3pt（p=.0059）。ナラティブ16MCでも question_only .875 が frames32 .75 / +字幕 .812 / +イベント .833 を上回った。**絶対正解率・ナラティブ得点は映像理解能力の証明にならない**。
- **invalid 出力**: subs_only 15/520、question_only 4/98 で選択肢が返らない。映像条件は 1/520。長文脈テキスト条件で指示追従が崩れる。
- **教師イベントの内容精度**: スキーマ準拠は 171/171=1.0 だが字幕語彙 grounding proxy は 47/171=.275（Night .028）。dialogue 64 / scene 55 に偏り、audio_event 1・causal/foreshadow/prediction 0。**スキーマ準拠率だけでは内容正確性を評価できない**。171イベント中164が observed だが、その多くは字幕に直接対応せず、音声入力なしのため音響イベント抽出不可。人手GT検証は未実施（レビュー候補40件のみ）。
- **VMME fusion サブセット**: 計画24動画72問→実取得15動画45問に縮小、検出力不足。
- **融合シミュレーション**: subtitle_only/audio_only が visual_only より強い設定（subtitle_only F1 .64, recall 1.0）で、構築シミュレーションの前提が現実を代表しない可能性。naive concat は missing_audio で −17.4pt、noisy_audio で −19.5pt、cross-attention は missing_audio で −26.6pt。学習型 confidence_gated は clean でも visual+subtitle より −10.6pt と失敗。**小型の学習融合はこの規模・設計では有効でなかった**。人手マルチモーダルGTなし。
- **視覚蒸留 v2 の限界**: TCN recall .597 まで改善したが CNN .989 に遠く及ばず、200特徴時系列蒸留は Android 本命にならない。

## 6. Android 向け軽量化（Phase 8）
- **量子化・変換の実装バグ（修正済み）**: (a) ONNX Runtime の `quantize_static` 引数名は `calibrate_method`（`calibration_method` で TypeError→static INT8 が生成されなかった）、(b) `FrameCNN` の `adaptive_avg_pool2d((2,3))` は特徴マップ 7×12 で ONNX 非対応→固定境界の手動平均プールへ変更（PyTorchと厳密一致・parity 0.0）、(c) 可視ONNX出力はロジットのまま閾値評価してパリティが破綻→評価時 sigmoid 適用に修正、(d) audio static 校正入力の rank 不一致（[1,64,501]ではなく[1,1,64,501]を渡す）、(e) バンドルの pruned キー不一致、(f) fp16 GRU を CPU ORT で実行すると**ネイティブクラッシュでカーネル再起動**→fp16 は変換サイズ/opのみ記録（CPU未評価）。
- **量子化による劣化**: CNN fp32 recall 1.0/prec .90 → dynamic .9375/.8947、static .8958/.8421（−10.4pt recall）。音響 fp32 ESC .4169/FSD .1796 → static .3998/.1628（event F1 .287→.266, onset .566→.641s）。**static INT8 は Stage7 の F1 0.0 破綻から回復したが、無条件採用は不可**（劣化をモデル別に確認）。
- **動的 INT8 は遅い**: 音響 dynamic 54.0ms（fp32 9.1ms の約6倍）、CNN dynamic 3.49ms（fp32 0.77ms の約4.5倍）、TCN dynamic .54ms（fp32 .15ms）。**Stage7 の「動的INT8低速」問題は今回も再現**。static INT8 は速い（CNN 0.48ms、TCN .07ms）が精度低下。
- **v1蒸留 MLP/TCN 系は性能不足**: MLP recall .0056、TCN .1028、GRU .2250、Transformer .3833（いずれもCNNに大差）。QAT・プルーニング・TFLite を適用しても MLP は recall .108 以下。**視覚注意の実用候補は CNN のみ**。
- **fp16 は CPU 未評価**、Android GPU/NNAPI 実機検証なし。**Android実機・APK・実機レイテンシ/RAM/発熱は全て未実施**。Colab VM CPU の数値を実機性能として扱わない。
- **ライセンス**: 音響生徒・教師ヘッドは ESC-50 CC BY-NC 4.0 由来で非商用研究限定。ReID/YOLO は MOT17研究限定/AGPL。商用Android統合には再学習・ライセンス整理が必要。
- **重み再ロード検証の fixture 不整合（一部修正済み）**: `s8_verify_weights.py` の初回検証で (a) 音響生徒の FSD 期待値（`fsd_expected`）が別クリップのメルから計算されていた生成バグ→`gpu/s8_fix_audio_fixture.py` で同一メルから ESC/FSD 期待値を再計算し `audio_fixture.npz` を修正（検証 max diff 0.0 に改善）、(b) HGB8 のみ fixture 入力が小数5桁丸めのため木の閾値分岐が変わり max diff .0296 で fail（重み破損ではなく、再ロード後の `predict_proba` が pickle 保存時と同等であること自体は他モデルで確認、HGB8は閾値近傍サンプルの数値表現依存が残る）。最終検証: 7チェック中6 pass、HGB8のみ fail（.0296）。

## 7. 統合評価（Phase 9）
- **視覚注入イベント検出の低性能**: offline 3本で recall .2727 / .375 / .4375、precision .080 / .120 / .1022。640×360に描画したオーバーレイを160×90へ縮小した入力は学習時の合成オーバーレイ（160×90直接描画）とスケール・フォントが異なり、HGB8発火が遅延（平均検出遅延 2.33–3.67s、strict onset recall 0–.271）し、映画本来の自然変化でも多数誤発火（未一致検出 2.20–5.57/min、検出総数 50/75/372）。**合成学習データと実注入・実映像の分布ギャップ**と閾値 .38 の不整合。
- **音響イベントの高誤発火・低recall**: 5秒窓・top1閾値.475で、注入ESC（2.5s・SNR5dB）recall 0/.25/.0833 に対し window false alarms 19.80/20.00/5.98 per min、audio_event 192/389/234件（15/30/60分）。**閾値.475は映画BGM/環境音で頻繁に超え、注入音を識別できない**。on-hit latency 2.45–2.48s（5秒窓由来）。音響イベントが全体を圧迫し世界モデル向けイベントを汚染。
- **OCR字幕は良好だがイベント過多**: 字幕キーワードrecall 1.0/.875/1.0。ただし8秒毎OCRの変化を全イベント化し ocr_text_change 88/206/276件、誤読・映画内テキストも混入（例 "\\ ™~"）。反応候補の多くがOCR誤読でトリガー（reactions 95/194/329、5.48–6.47/min）。イベント総数 361/809/903（24–31/min）と過多で、**重要度選別・重複抑制・モダリティ別イベントレート制御が未実装**。
- **v4統合のハーネスバグ（修正済み）**: v4 は `modality=="text"` のイベントしか text を読まないため、当初 `ocr/vision/audio/asr` modality を渡して全質問 abstain（answerable 0）。`modality:"text"`＋モダリティ手がかり（`【映像】画面` 等）へ修正し、数字トークンを含む質問文（v4は数字が根拠テキストに全て含まれることを要求）を数字なしへ修正。修正後 answerable 正答 .25–.4167、unanswerable 棄却 .333–.667。ただし**キーワード含有判定は過大評価**（ASR中の "new" で "Notification? NEW MSG" を正答扱い）で、実際は証拠検索が偶発一致しているだけの例あり。逆に反応不能質問（天気予報・秘密の合言葉）にASR断片で答えてしまう誤回答も発生。**v4は意味理解・因果・予測の検証にはならない**。
- **Realtime（2fps実時間）の遅延・ドロップ**: 15分は wall 888.0s、compute busy .1868、max backlog 4.556s、**dropped_items 34**、RSS 4.26GB/VRAM 1.98GB（同一カーネル内の先行バッチ実行の影響を含む）。30分は wall 1800.0s、busy .1679、max backlog 1.675s、**dropped 10**、RSS 3.17GB/VRAM 1.07GB。60分は wall 3600.0s、busy .1504、max backlog 0.737s、**dropped 3**、RSS 4.28GB/VRAM 1.98GB。イベント列は3本ともofflineと同一（361/809/903件、決定的）。平均busyは15–19%なのに遅延が出るのは、**OCR（平均0.26–0.51s・p95 0.44–1.15s）とASR（約0.10s）が8–10秒毎に同時刻へ集中し、同期実行で単一フレーム予算0.5sを超えるため**（60分はOCRが相対的に軽くドロップ最少）。計算余力はあるが**重処理の分割・遅延起動・非同期ワーカー化が未実装**。
- **意味理解・耐性の未実施**: 状態変化・危険・目的・進行の意味的理解、因果・伏線・予測、矛盾検出ルール、モダリティ欠落時の世界状態整合性（欠落耐性）、実ライブキャプチャ・Android実機は**未実装/未評価**。統合試験は「注入イベント検出とv4検索」の範囲に留まる。

## 8. データ・環境・インフラ事故（重要な教訓）
- **LVB 字幕スキーマ不一致**: `s8_media_prep.py` 初版の `fmt_lvb_subs` が `{"timestamp","text"}` 形式を想定し、実際の LongVideoBench `subtitles.tar` JSON（`{"start","end","line"}`）で **212/212動画が字幕0セグメント**になった。`s8_fix_lvb_subs.py` で再パースして全212動画復旧（中央値 10,116 文字）。`s8_media_prep.py` も修正。**生ファイル形式の実物検証を先に行うべき**という教訓。
- **VMME 音声タグ形状バグ**: 音響生徒のフレーム出力 `[T,200]` をスカラー変換しようとして `TypeError: only 0-dimensional arrays...`、15動画のタグが空に。`s8_fix_vmme_tags.py` で clip-level max（`torch.sigmoid(...).max(dim=1)`）へ修正し再生成。
- **VMME fusion サブセット実数**: 当初計画 24動画・72問だったが、音声・字幕付きの公開ミラーで取得できたのは **15動画・45問**（short 36/medium 9、全動画音声・SRTあり）。`RESULTS` では実数のみ報告。
- **Qwen3-VL-4B fp16 ロード時のカーネルOOM**: `from_pretrained(..., dtype=float16).to("cuda")` は 12.7GB RAM 環境で bf16→fp16 変換＋CPU保持＋GPUコピーが重なり、"Loading weights 0/713" 中にカーネルが OOM 再起動。`device_map={"": "cuda"}, low_cpu_mem_usage=True` で GPU 直接ロードに変更し 36–88秒・VRAM 8.88GB で安定。**大規模VLMのロード方法は RAM ピークまで確認する**。
- **Colab セッション消失**: (a) 旧セッションとの競合（同一 `engawa-s8` に2クライアントが接続し、旧セッションが停止・移行を実施）、(b) T4 割当が usw1b2 のセッションが評価中（182予測時点）にサーバ側消失、(c) 移行後の asia-southeast1 T4 がアップロード停滞中に消失、(d) usw1b2 の再作成セッションは `colab upload` で 500（親ディレクトリ未作成が原因）、(e) 再作成 usw1b1 では親ディレクトリ作成後はアップロード成功。**セッションは予告なく消える前提で、進捗をローカルへ定期バックアップする**（評価予測は15–20分毎に pull）。失ったのは評価予測 182件（frames32）・VM内復元データ（ローカルに固定 media_meta、移行tar 509MB、ゲーム13本954MBを保全済みだったため再取得可能）。
- **Wikimedia HTTP 429**: 雲IPからの並列4本アクセスでゲーム動画が 429（`Too many requests`）。transcoded 480p は一部取得可。ローカル回線では13本すべて SHA256 一致で取得できた。**公開素材サイトへの並列アクセスは避け、逐次・間隔付きで取得し、IP差を考慮してローカル取得フォールバックを用意する**。
- **ゲーム動画の一部 transcode 使用**: 1回目VMで取得した `anarch`/`gigalomania` は 480p transcoded 版（元動画と SHA256/フレーム分布が異なる）。以降の再取得では原本を使用するか、使用版を明記する。
- **OpenCode セッション競合**: 旧 Stage 8 セッションが並行稼働し当セッションを侵入者とみなして移行・退避。ユーザー承認のうえ旧セッションを `tools.opencode.session.interrupt` で中断し、`engawa-s8-lead` を引き継いだ。旧セッションは自動 compaction 後に Android 独立監査へ再タスク化され Stage 8 への追加操作なし。**同一研究の多重セッションは GPU 予算・ファイル競合を生む**ため単一担当に統一。
