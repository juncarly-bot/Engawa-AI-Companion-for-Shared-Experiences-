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

## 5. 長編動画理解・教師蒸留（Phase 6/7）
（本節は長編評価・教師イベント・融合結果の確定後に追記）

## 6. Android 向け軽量化（Phase 8）
（本節は `s8_android.py` 完了後に追記。Stage7 の失敗: static INT8 F1 0.0（ランダム入力校正）、動的 INT8 大幅遅延、QAT は PyTorch CPU バックエンド不在で失敗、10/25/50MB バンドルが同一構成。）

## 7. 統合評価（Phase 9）
（本節は 15/30/60分 offline/realtime 完了後に追記）

## 8. データ・環境・インフラ事故（重要な教訓）
- **LVB 字幕スキーマ不一致**: `s8_media_prep.py` 初版の `fmt_lvb_subs` が `{"timestamp","text"}` 形式を想定し、実際の LongVideoBench `subtitles.tar` JSON（`{"start","end","line"}`）で **212/212動画が字幕0セグメント**になった。`s8_fix_lvb_subs.py` で再パースして全212動画復旧（中央値 10,116 文字）。`s8_media_prep.py` も修正。**生ファイル形式の実物検証を先に行うべき**という教訓。
- **VMME 音声タグ形状バグ**: 音響生徒のフレーム出力 `[T,200]` をスカラー変換しようとして `TypeError: only 0-dimensional arrays...`、15動画のタグが空に。`s8_fix_vmme_tags.py` で clip-level max（`torch.sigmoid(...).max(dim=1)`）へ修正し再生成。
- **VMME fusion サブセット実数**: 当初計画 24動画・72問だったが、音声・字幕付きの公開ミラーで取得できたのは **15動画・45問**（short 36/medium 9、全動画音声・SRTあり）。`RESULTS` では実数のみ報告。
- **Qwen3-VL-4B fp16 ロード時のカーネルOOM**: `from_pretrained(..., dtype=float16).to("cuda")` は 12.7GB RAM 環境で bf16→fp16 変換＋CPU保持＋GPUコピーが重なり、"Loading weights 0/713" 中にカーネルが OOM 再起動。`device_map={"": "cuda"}, low_cpu_mem_usage=True` で GPU 直接ロードに変更し 36–88秒・VRAM 8.88GB で安定。**大規模VLMのロード方法は RAM ピークまで確認する**。
- **Colab セッション消失**: (a) 旧セッションとの競合（同一 `engawa-s8` に2クライアントが接続し、旧セッションが停止・移行を実施）、(b) T4 割当が usw1b2 のセッションが評価中（182予測時点）にサーバ側消失、(c) 移行後の asia-southeast1 T4 がアップロード停滞中に消失、(d) usw1b2 の再作成セッションは `colab upload` で 500（親ディレクトリ未作成が原因）、(e) 再作成 usw1b1 では親ディレクトリ作成後はアップロード成功。**セッションは予告なく消える前提で、進捗をローカルへ定期バックアップする**（評価予測は15–20分毎に pull）。失ったのは評価予測 182件（frames32）・VM内復元データ（ローカルに固定 media_meta、移行tar 509MB、ゲーム13本954MBを保全済みだったため再取得可能）。
- **Wikimedia HTTP 429**: 雲IPからの並列4本アクセスでゲーム動画が 429（`Too many requests`）。transcoded 480p は一部取得可。ローカル回線では13本すべて SHA256 一致で取得できた。**公開素材サイトへの並列アクセスは避け、逐次・間隔付きで取得し、IP差を考慮してローカル取得フォールバックを用意する**。
- **ゲーム動画の一部 transcode 使用**: 1回目VMで取得した `anarch`/`gigalomania` は 480p transcoded 版（元動画と SHA256/フレーム分布が異なる）。以降の再取得では原本を使用するか、使用版を明記する。
- **OpenCode セッション競合**: 旧 Stage 8 セッションが並行稼働し当セッションを侵入者とみなして移行・退避。ユーザー承認のうえ旧セッションを `tools.opencode.session.interrupt` で中断し、`engawa-s8-lead` を引き継いだ。旧セッションは自動 compaction 後に Android 独立監査へ再タスク化され Stage 8 への追加操作なし。**同一研究の多重セッションは GPU 予算・ファイル競合を生む**ため単一担当に統一。
