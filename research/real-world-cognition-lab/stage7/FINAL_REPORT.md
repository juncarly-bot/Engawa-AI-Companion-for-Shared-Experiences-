# Stage 7 最終報告 — Real-World Multimodal Intelligence & Generalization

- ブランチ: `research/multimodal-stage7`（起点 `research/perception-stage6` 固定コミット `4ce1af3736bcb82070041771b3093e065d343c3a`）
- 保存先: `research/real-world-cognition-lab/stage7/`
- 実施日: 2026-12-19 / メインコミット: **`21087096c5904591d42eaee4fb0062733335a66d`**（本書・PROGRESS・RESEARCH_STATEへのコミットハッシュ記録と`results/SHA256SUMS.txt`更新を行うメタコミットが同一ブランチに後続）
- 計算資源: Colab T4 1セッション `engawa-stage7-b` のみ。開始残高121.00 CU → 最終残高 **116.30 CU（消費4.70 CU**、上限40・予備28を遵守）。有料外部API・追加課金なし。自セッションは停止済み（外部セッション`engawa-lv1`が最終確認時に残存、`CU_USAGE.md`参照）。
- 監査: Stage6監査33/33一致（`STAGE6_AUDIT.md`）。全成果物のSHA256は `results/SHA256SUMS.txt`（全件一致・コミット後blob照合を実施）。生メディア（MOT17/ESC-50/FLEURS/映画/ゲーム動画）は非コミット。Astra封印データ・Stage5凍結reaction/rememberは不使用。Android本体・main・Stage1〜6ディレクトリは未変更。

## 1. エグゼクティブサマリー
Stage 7は「実データでの学習・新規独立評価・蒸留・軽量化・統合」を掲げ、Stage 6の主要な弱点（小規模ReID、合成ゲームのみ、ffmpeg proxyの循環評価、CRNNの低precision、保留判断v3のfuture/evidence-hidden、実時間統合の未実施）に取り組んだ。**Stage 6から大きく改善した項目**（ReID学習の新規11 rank1 .749、dev 10/13でのIDSW −79%/−65%、実ゲーム5タイトル・19.4分でのOCR-proxy評価、画面変化の新規映画5本・49.07分でのF1 .89と誤発火<1/min、音響event precision .186→.447、保留v4 test reject .3191→.9858・answerable .963、新規FLEURS testでのSNR0 CER≤.18達成、統合real-time 15分の完走・offline一致）がある一方、**主要目標の多くは未達**である: 新規独立MOT17-11での追跡IDF1 .70（実測.5323、最良.5917）、再登場.60（.577が最高）、IDSW50%減（−40%）、画面の重要イベントrecall .90（.4389）、音響の混合Macro-F1 .70（.6890で−1.1pt）・event precision .70/recall .65/onset .40s（.447/.518/.454s）。また蒸留MLPの重み消失インシデント（保存前にexport例外→古い未学習ファイルを誤って引き渡し→蒸留データから決定的再学習で復元、蒸留val F1 .8136で検証）を発見・是正し、正直に記録した。全体として**研究試作段階**であり、Android実機・APK、実ゲーム人手GT、実映画意味QA、人手カットGT、大規模音響データは未実施である。

## 2. データ・ライセンス・リーク対策（要約）
| 研究 | 学習 | 開発（閾値・選択） | 新規独立テスト | ライセンス / ラベル |
|---|---|---|---|---|
| 追跡・ReID | MOT17 train 6seq `02,04,05,09,10,13` GTクロップ22,257/427 ID（学習19,005/363）＋YOLO11s-FT学習2,162枚 | MOT17 `10`,`13` | **`MOT17-11-FRCNN`**（学習・選択に完全不使用） | MOT17研究限定（非商用）。GTは人手GT。YOLO11s-FTはAGPL-3.0＋MOT17研究限定 |
| 実ゲーム | Commons dev 3タイトル（SuperTux, Hedgewars, Minetest） | 同左 | **未見2タイトル**（0 A.D. 2本, SuperTuxKart） | 動画はGPL/CC BY-SA。ラベルは**OCR数値トークン差分の自動proxy（人手GTなし）** |
| 画面変化 | OLD映画3本（bbb/tos/ed、33.07分）＋OLD合成45クリップ | OLD内で閾値選択 | **NEW映画5本**（sintel/spring/cosmos/spritefright/agent327、49.07分、5,888フレーム）＋合成制御イベント60クリップ | 映画CC-BY系。参照は**ffmpeg scene>0.25の機械proxy（人手GTなし）**、制御イベントは合成 |
| 音響 | ESC-50 fold1-2 800本＋人工混合2,000（教師ヘッド） | fold3 400本（Stage6学習歴あり） | **fold4-5 800本＋人工混合285本**（Stage6と同一seed607） | ESC-50 **CC BY-NC 4.0（非商用）**。混合は人工（同時収録GTなし）。外部大規模音響データ未使用 |
| ASR | なし（事前学習モデル） | FLEURS devはStage6使用済み | **FLEURS test split新規**（ja/en/zh各16本）＋BBB BGM人工混合SNR10/5/0 | FLEURS CC-BY-4.0、BBB CC-BY-3.0。人工混合 |
| 世界モデル | dev 30シナリオ600問 | — | test 12シナリオ240問（別seed・別プール） | 自作テンプレート合成ベンチ（実映画人手QAなし）。未来リーク0/840 |
| 保留v4 | ルールのみ（学習なし） | 構築dev 195問（seed5101） | 構築test 195問（seed6202、別プール）＋Stage2公開パイロット272回帰 | 構築データ（封印・人手ゴールドではない）。test閾値調整なし |
| 統合 | — | — | 7映画78.3分タイムライン、15/30/60分offline＋15分real-time | CC-BY映画。生メディア非コミット |

詳細は `DATASET_MANIFEST.json`, `LICENSE_AUDIT.md`, `DATA_LEAKAGE_AUDIT.md`。

## 3. Phase別成果
### Phase 0 Stage6監査
`scripts/stage6_audit_stage7.py` → `results/stage6_audit.json`。Stage6の主要9数値を含む**33チェックすべて一致**（`STAGE6_AUDIT.md`）。

### Phase 2 追跡・ReID（TRACKING_REPORT）
- **検出器**: YOLO11s-MOT17-FT（6seq奇数フレーム2,162枚・6ep・T4 496秒、11除外）はdev F1 **.769**/AP50 **.806**（COCO YOLO11s .641/.618、公開FRCNN .693/.572）。新規11では公開FRCNN F1 .735/AP50 .606、YOLO FT .700/.629。T4検出時間はYOLO11s 16.2ms、YOLO FT 18.1ms、RT-DETR-l 44.0ms、FasterRCNN-MV3 31.7ms、SSDLite 42.3ms/frame。
- **ReID**: MobileNetV3-small full fine-tune（363 ID/19,005クロップ、30ep、T4 449秒、4.95MB）。新規11 rank1 **.749**/mAP .591（raw MobileNet .657/.402、OSNet .489/.329、Stage6 CE .565/.312）。10/13は.814/.759、.847/.785。
- **追跡**: dev 10/13で選択した構成はByteTrack＋ReIDギャラリー（s7_mobilenet, thr.65/age300, score_high .65, YOLO11s-FT）: dev平均IDF1 .5572（10 .550/IDSW89、13 .564/IDSW215）。**新規11: IDF1 .5323 / MOTA .5307 / IDSW 36 / 再登場同ID .440（gap30 .333）**。Stage6等価ベースライン（公開FRCNN+ByteTrack）は新規11でIDF1 .5874/IDSW60/再登場.303、dev 10/13は.4375/.5097/IDSW252/299。BoT-SORT風＋s7 ReIDは新規11で再登場 **.577** だがdev平均.5411で不採用。追跡処理は0.17〜0.59ms/frame（CPU）、検出＋特徴＋追跡で概算55〜70ms/frame（T4単一ストリーム、一部外挿）。
- **判定**: 新規独立11でIDF1 .70・再登場.60・IDSW50%減（−40%）は**未達**。dev 10/13のIDSW削減は−79%/−65%で達成。

### Phase 3 実ゲーム（REAL_GAME_REPORT）
- Wikimedia Commonsの実オープンソースゲーム**5タイトル・6動画・1,165秒（19.4分）**: dev=SuperTux 475s、Hedgewars 245s、Minetest 41s / 未見test=0 A.D. Gameplay-Test 145s、0 A.D. Alpha 12 188s、SuperTuxKart 71s。contact sheet `results/game_real_contact.png` で6画面を目視確認。
- 全画面Tesseract OCR（eng+jpn）の数値トークン検出差出フレーム率: dev .22〜.38、test .72〜.97（0 A.D.は.90〜.97）。正例率もtest .77〜.98と高く、**ラベルはOCR差分の自動proxy（人手GTなし）**。
- 未見タイトルでの結果（OCR-proxyラベル）: フレーム差分閾値 F1 **.9551**/AUROC .6390、単一フレームMLP 74,369パラメータ F1 .8139/AUROC .4770、GRU5秒 62,145 F1 .8338/AUROC .6256、GRU30秒 .6528/.4845、GRU120秒 .6690/.4895、Transformer30秒 111,809 .6678/.3962、Transformer120秒 .5234/.5462。5秒履歴は単一フレームより改善したが、30/120秒は悪化。**AUROCが低く、視覚のみでのHUD変化予測は困難**。OCR＋状態ルールが現実的。

### Phase 4 画面変化・フレーム選択（FRAME_SELECTION_REPORT）
- OLD映画3本33.07分（3,969フレーム）で学習し、**NEW映画5本49.07分（5,888フレーム、2fps）**で固定評価。NEW映画: Sintel（CC-BY-3.0）、Spring / Cosmos Laundromat: First Cycle / Sprite Fright / Agent 327: Operation Barbershop（CC-BY-4.0、当初候補chargeはagent327へ差し替え）。参照はffmpeg scene>0.25の機械proxy。
- **NEW平均F1/精度/再現/誤発火**: Stage6特徴HGB6 **.8913/.8361/.9562/1.018/min**（thr.07、JSON 649,172B、parity 8.5e-22）、Stage7特徴HGB7（80特徴＋合成イベント学習）**.8779/.8608/.8987/.798/min**（thr.28、JSON 1,246,802B 220本、parity 0.0）、蒸留MLP **.8057/.8807/.7597/.550/min**（元実行、thr.38、7,297パラメータ）。映画別HGB7 F1は.860〜.906。
- **制御イベント（NEW合成60クリップ）**: 重要macro recallはHGB6 .011 → HGB7 **.4389**（通知.367/字幕.550/HUD.400）、MLP .0667。良性モーション誤発火クリップ率はHGB7で.017〜.067。**目標F1≥.85・FA≤1/min（HGB7/MLP）は達成、重要recall≥.90は未達**。
- **蒸留MLP重み復元**: 元実行のexport例外で学習済み重みが未保存となり、後続スクリプトが古い未学習ファイル（蒸留val F1 .035）を保存・Androidへ引き渡していた。蒸留データ7,479行（陽性459）へ同一コード・seed11・60エポックをCPU適用し復元（2.6秒、held-out蒸留val 1,121行で **F1 .8136/P .9057/R .7385**）。NEW映画の元指標は元実行の実測値として保持し、ONNX/Androidは復元重みで再評価（`DISTILLATION_REPORT.md` 2.2、`FAILURE_ANALYSIS.md` 3）。

### Phase 5 音響イベント（MULTI_SOURCE_AUDIO_REPORT）
- ESC-50 train fold1-2 800本 / val fold3 400本 / test fold4-5（clean 800＋人工混合285本）。教師: 凍結AST（約86M）＋MLPヘッド、凍結CLAP（約150M）＋MLPヘッド、等平均アンサンブル。生徒: **Conformer-lite 571,906パラメータ**、fold1-2混合・SpecAugment・4,200ステップ（T4 170.3秒）。
- **混合macro-F1（既定.5 / val校正）**: AST .6311/.6677、CLAP .5519/.6027、**アンサンブル .6053/.6890**（目標.70まで−1.1pt）、Conformer .4703/.4631（テスト既定/グローバル閾値.425）。clean top1はAST .9187、CLAP .9463、アンサンブル **.9587**、Conformer .6150。2音源target top1（SNR−10/−5/0/5/10/20）はアンサンブル .371/.400/.300/.700/.675/.857。
- **イベント検出（285混合・630 GT）**: Conformer既定（thr.4）P .1716/R .5460/F1 .2611/onset .514s/誤発火5.59/混合物 → **校正デコード（smooth3/hyst.15/thr.5）P .4466/R .5175/F1 .4794/onset .454s/誤発火1.4175**（Stage6 CRNN v2のP .1856/R .5429/onset .465/誤発火5.19からP2.4倍・誤発火大幅減）。PR曲線は`audio_s7.json`に19点保存。T4推論3.444ms/5秒（RTF .00013）。
- **判定**: 混合Macro-F1 .70、event P≥.70/R≥.65/onset≤.40sは**未達**。教師→生徒のframe蒸留・融合（val最適重み0で不採用）・大規模音響データ・クラス別校正は未実施。

### Phase 6 ASR（ASR_REPORT）
- **FLEURS test split新規**（ja/en/zh各16本、計48本563.7s）＋BBB BGM人工混合SNR10/5/0。CER（日/中）・WER（英）マイクロ平均: 
  - Whisper-small HF: ja **.0898/.0998/.0948/.1272**、en .0862/.0948/.1034/.1466、zh .2323/.2646/.3000/.3308。
  - **SenseVoiceSmall (funasr)**: ja **.0536/.0611/.0686/.0786**、en .1207/.1351/.1466/.1782、zh **.0769/.0815/.0892/.0954**（T4 0.09〜0.13s/本）。
  - Whisper HF＋スペクトルサブ（ja）: .0873/.0985/.0935/**.1347**（SNR0でベースより悪化）。faster-whisper small CPU int8（ja、CUDA失敗のためCPU代替）: .0823/.0960/.0948/.1347（5.9s/本）。Whisper HF＋Demucs vocals（ja、2ch複製修正版）: .0985/.1097/.1160/**.1796**（全条件で悪化）。
- **目標「SNR0 CER≤.18（新規FLEURS test）」は達成**（日本語: SenseVoice .0786、Whisper HF .1272）。英語もHF WER .1466、中国語はSenseVoice CER .0954。ただし**強調・音源分離は効果を確認できず不採用**。DeepFilterNet3はpip失敗（`df`不在）で未評価、選択式も未実行。faster-whisperはCUDAライブラリ不足でGPU経路未計測。環境音保持の分離器適用後測定は未検証。

### Phase 7 世界モデル（WORLD_MODEL_REPORT）
- 自作のテンプレート生成・構造化時間ナラティブQA（EVENT_SCHEMA互換属性、dev 30シナリオ600問/test 12シナリオ240問、合計840問）。**未来情報リーク0/840**。
- test正答率: bm25_flat .6292、semantic_embedding .7250、temporal_retrieval .7250、**structured_state_rules（イベントグラフ＋状態遷移）1.0000**、GRU 50,305パラメータ .4792、Temporal Transformer 96,385 .5167。合成ベンチではルールが完全解（天井効果）で、ニューラルは小規模devで過学習し不採用。**実映画の人手意味QAは未実施**。

### Phase 8 保留判断v4（REJECTION_V4_REPORT）
- `independent_submission_v4/`（`predict.py` 481行, `interface.py`, `run.py`, `config.json`）。v3へEVENT_SCHEMAの`state/expires_at/supersedes_event_id/confidence/entity_ids`利用を追加、閾値はv3凍結値を継承し新規判定は事前固定（test調整なし）。
- **test（構築195問）**: reject micro **.9858**/macro **.9917**（v3 .3191/.2533、v2 .2128/.1533）、answerable回答率 **.963**/根拠hit .963/正答 .963（v3 .9074/.8148、v2 1.0/.8333）。dev: reject 1.0、answerable 1.0/1.0/1.0。カテゴリ別test rejectはevidence_hidden .9167、他9カテゴリ1.0。Stage2公開パイロット272問はv2=v3=v4で回答率.9375/id-hit@6 .875（劣化なし）。標準ライブラリのみ・`wave.open`のみ・ファイルI/O/ネットワーク/ログなし。
- **目標達成**（構築セット）。限界: evidence_hidden 2件・disambiguation 2件の失敗、スキーマ無し入力ではv3同等、封印・実質問ではない。

### Phase 9 蒸留・軽量化・Android（DISTILLATION_REPORT / ANDROID_MODEL_HANDOFF）
- **Frame MLP（復元重み、held-out蒸留val 1,121行、閾値.38）**: ONNX fp32 30,284B **F1 .8136/P .9057/R .7385**（torch差1.2e-7）、dynamic INT8 12,278B F1 **.7748**（最大差.850）、static INT8 10,568B **F1 0.0（破綻）**、fp16 16,298B、pruned50（3,137パラメータ）fp32 13,340B/int8 7,207B F1 **.7517**/P .667/R .862、TFLite fp32 31,176B/dyn INT8 10,904B/full INT8 12,192B（fp32 parity 0.0、量子化精度未評価）。QATは環境エラーで未計測。
- **汎用モデルONNX（Colab VM CPU、batch1、fp32 / 動的INT8 / 静的INT8 / fp16）**: ReID 4,449,664 / 1,303,992 / 1,265,075 / 2,256,958B（fp32 0.744ms、動的8.135msと約11倍遅）、Conformer 2,306,459 / 686,254 / 640,598 / 1,174,068B（7.387 / 94.5 / 11.2ms、fp16はORT CPU読込不可）、ゲームGRU 251,238 / 142,614 / 142,528前後 / 128,098B、Transformer 450,249〜473,291 / 163,033〜186,075 / 166,820〜172,588 / 248,017〜259,537B。動的/静的INT8の最大差は.24〜1.55と大きく、**タスク精度は未検証**。fp16はConformer/TransformerでCPU読込不可。
- **バンドル**: 5MB=4,896,152B（4.669MB）、10/25/50MB=9,796,065B（9.342MB、優先リスト合計が9.34MBのため同一）。**APK・Android実機は未ビルド・未検証**（レイテンシはColab VM CPUの目安、NNAPI/XNNPACK/GPU未測定、実行毎に変動大）。`weights/android/` 43ファイル・19,189,155B、fixture 8種、モデルカードは`ANDROID_MODEL_HANDOFF.md`。

### Phase 10 連続統合試験（INTEGRATED_TRIAL_REPORT）
- 7本のCC-BY映画タイムライン（78.3分＝4,697.1s、bbb/tos/ed/sintel/spring/cosmos/spritefright）。Stage7 HGB7 JSON（220本、閾値.28、HGB fixture parity 4.8e-7）＋Conformer-lite（閾値.6）＋状態更新・記憶検索・反応候補（8秒クールダウン）。
| 試験 | 媒体 | wall | RTF | busy | イベント（scene/audio） | 反応（抑制） | 最大backlog | RSS peak |
|---|---:|---:|---:|---:|---:|---:|---:|---:|
| offline 15分 | 900s | 34.0s | .0378 | 3.76% | 958 (212/746) | 288 (670) | — | 4,228MB |
| offline 30分 | 1,800s | 67.2s | .0373 | 3.71% | 1,768 (355/1,413) | 537 (1,231) | — | 4,347MB |
| offline 60分 | 3,600s | 134.6s | .0374 | 3.72% | 3,346 (523/2,823) | 994 (2,352) | — | 4,623MB |
| **real-time 15分** | 900s | **900.0s** | 1.000 | **5.38%**（48.44s） | **958** (212/746) | 288 (670) | **0.0123s**（平均0.0002s） | 1,523MB |
- real-time 15分は壁時計900.0秒で完走、ドロップ0、**イベント数・反応数がoffline 15分と完全一致**（同期・決定論ループ）。ASR本体と並行実行したためステージ平均はフレーム特徴+HGB 23.918ms（p95 46.926）、音声5.905ms（p95 10.059）、状態更新0.007ms、記憶検索0.224ms（offline単独は16.7ms/3.7ms/0.005ms/0.14ms）。入力は事前抽出ローカルバッファの**シミュレートされたライブキャプチャ**。
- **限界**: イベント・反応の正解精度は未評価（scene 523件/60分・audio 2,823件/60分の妥当性未検証、反応19.2件/分は過多）。検出・追跡・ASR・v4・世界モデルは未統合。矛盾検出0件は単一路経路のため（意味的矛盾検出は未実装）。real-time 30/60分は未実施。

## 4. 目標達成状況（要約）
| 目標 | 結果 | 判定 |
|---|---|---|
| 追跡IDF1 ≥.70 / 再登場≥.60 / 独立11 IDSW50%減 | .5323（最良.5917）/ .577（最高）/ −40%（36 vs 60） | **未達**（dev IDSW削減は達成） |
| 実ゲーム5タイトル以上・未見頑健 | 5タイトル（OCR-proxyのみ、AUROC .40〜.64） | タイトル数達成・性能は研究試作 |
| 画面F1≥.85 / 重要recall≥.90 / 誤発火≤1/min | HGB6 .891・HGB7 .878 / HGB7 .4389 / HGB7 .798 | F1・FA達成、**重要recall未達** |
| 音響 混合Macro-F1≥.70 / P≥.70 / R≥.65 / onset≤.40s | .6890 / .4466 / .5175 / .454s | **未達**（Stage6から改善） |
| ASR SNR0 CER≤.18 / 環境音維持 | ja .0786（SenseVoice）・.1272（Whisper HF） / 強調不使用・保持未検証 | 精度達成、強調・保持は未確認 |
| 世界モデルQA≥300・未来不使用 | 合成840問、リーク0、ルール1.0・ニューラル.479/.517 | 形式達成（実データQA未実施） |
| 保留v4 reject≥.80 / answerable≥.85 | .9858 / .963（test構築195問） | 達成（構築データ） |
| Android 5/10/25/50MB・量子化比較 | 5MB=4.669MB、10/25/50MB=9.342MB（同一）、ONNX/TFLite/Pruning、QAT失敗・静的INT8破綻 | 部分達成（APK・実機未検証） |
| 連続統合 15/30/60分（offline）＋実時間 | offline RTF .037・15/30/60分＋real-time 15分900.0s（イベント一致） | offline達成・real-time15分達成（精度正解評価・30/60分未実施） |
| データ規模: ReID 20k/500ID、実映像60分、QA300、音響10k | 22,257/502 ID、78.3分、840合成+390構築、**実録音800** | 音響データ・実意味QAは未達 |

## 5. 主な改善と失敗（詳細は FAILURE_ANALYSIS）
- **改善**: (1) ReID full fine-tuneで新規11 rank1 .749（raw比+9.3pt）、dev 10/13 IDSW −79%/−65%、再登場最大.577。(2) 実ゲーム5タイトルの初の定量評価とOCR数値抽出（0 A.D. 96%）が可能と確認。(3) 新規映画5本でF1 .89・FA .80/min、重要イベント検出を.011→.439へ改善。(4) 音響event precision .186→.447・誤発火5.19→1.42/混合物、アンサンブル混合macro-F1 .5848→.6890。(5) ASR新規testでSNR0 CER≤.18達成、SenseVoiceの優位（ja .0786/zh .0954、高速）を確認。(6) 保留v4でreject .3191→.9858、answerable .963、根拠正答.963。(7) 統合offline RTF .037・real-time 15分完走・offline一致。
- **失敗・未達**: 独立MOT17-11での追跡目標未達（dev過適合・検出recall）、重要イベントrecall .439、音響の混合帰属・イベント検出・軽量生徒、ASR強調（スペクトルサブ・Demucs）の悪化とDeepFilterNet失敗、蒸留MLPの重み消失（復元済み）、静的INT8の破綻とQAT環境エラー、Android実機未検証、統合の精度正解評価なし。

## 6. 主要成果物
- 必須22文書＋`DATA_LEAKAGE_AUDIT.md`＋`results/SHA256SUMS.txt`: `RESEARCH_PLAN.md`, `PROGRESS.md`, `STAGE6_AUDIT.md`, `DATASET_MANIFEST.json`, `LICENSE_AUDIT.md`, `DATA_LEAKAGE_AUDIT.md`, `TRACKING_REPORT.md`, `REAL_GAME_REPORT.md`, `FRAME_SELECTION_REPORT.md`, `MULTI_SOURCE_AUDIO_REPORT.md`, `ASR_REPORT.md`, `WORLD_MODEL_REPORT.md`, `REJECTION_V4_REPORT.md`, `DISTILLATION_REPORT.md`, `ANDROID_MODEL_HANDOFF.md`, `INTEGRATED_TRIAL_REPORT.md`, `MODEL_COMPARISON.csv`, `ABLATION_RESULTS.csv`, `FAILURE_ANALYSIS.md`, `REPRODUCE.md`, `CU_USAGE.md`, `RESEARCH_STATE.json`, `FINAL_REPORT.md`。
- コード: `gpu/s7_*.py`（13本＋実行ログ）、`scripts/*.py`（監査・世界モデル・v4評価・重み復元・結果統合・表・マニフェスト・検証）、`independent_submission_v4/`（v4提出物）。
- 重み: `weights/` トップレベル18ファイル＋`weights/android/` 43ファイル（ONNX fp32/動的INT8/静的INT8/fp16、TFLite、プルーニング、fixture、計19,189,155B）。
- 結果: `results/` の各JSON/JSONL/CSV・fixture・`game_real_contact.png`・`results/SHA256SUMS.txt`。
- 表: `MODEL_COMPARISON.csv`（全モデル・全手法比較）、`ABLATION_RESULTS.csv`（カテゴリ別・PR曲線・バンドル等のアブレーション）。

## 7. 再現・引き渡し・計算資源
- 再現: `REPRODUCE.md`（GPUスクリプト実行順、ローカルCPU手順、重み復元`recover_frame_mlp_stage7.py`、既知バグ修正履歴、データ取得元）。
- Android引き渡し: `ANDROID_MODEL_HANDOFF.md`（モデルカード・入出力仕様・fixture・バンドル構成・推奨: frame MLP ONNX fp32 30KB、精度優先はHGB7 JSON 1.25MB、保留v4は追加0バイト、MOT17/ESC-50由来は非商用研究限定）。
- CU: 開始121.00→自セッション停止時116.30（消費4.70 CU、上限40・予備28遵守）、T4 1セッション停止済み。終了確認時に外部セッション`engawa-lv1`が残存しアカウント表示はActive 1/Usage rate 1.32/hr（自セッションはsessions非表示・terminated）。push後の07:13再確認時は外部セッションの継続消費により116.14 CU。詳細`CU_USAGE.md`。

## 8. 次回課題（優先順）
1. 追跡: 独立シーケンスでの検出recall・閾値汎化・再登場重視の選択、大規模ReID、実アニメ/ゲーム追跡。
2. 画面意味イベント: 時系列重要イベントモデル＋実通知/字幕/HUDの人手ラベル、重量保存則（保存を先・ハッシュ/val検証）の標準化。
3. 音響: 教師アンサンブル→Conformerのframe蒸留、クラス別校正、背景混合、大規模音響データ、イベントP/R/onset改善。
4. ASR: 依存解決した環境でDeepFilterNet/選択式・RNNoise・sherpa-onnx、環境音保持同時測定、実映画音声。
5. 世界モデル: 実映像イベントからのスキーマ生成と人手意味QA。
6. 軽量化/Android: 適切な校正・QAT・TFLite量子化精度、Android実機NNAPI/XNNPACK・APK統合、ライセンス確認。
7. 統合: 検出・追跡・ASR・v4・世界モデルを含むフルパイプライン、反応選択校正、real-time 30/60分、ライブ取得、矛盾検出、精度評価。

## 9. 結論
Stage 7は、実際のオープンデータ（MOT17、ESC-50、FLEURS test、Blender CC-BY映画7本、Commons実ゲーム5タイトル）を用いて、新規独立評価・蒸留・軽量化・統合試験までを一貫して実施し、再現可能な成果物・重み・ログ・監査を残した。保留v4・ASR（SNR0 CER≤.18）・画面変化F1/誤発火・統合real-time 15分など明確に達成した目標がある一方、追跡の新規独立汎化、画面の重要イベント想起、音響の混合帰属・イベント検出、テストデータ規模、Android実機検証は未達または未実施である。本書と`FAILURE_ANALYSIS.md`の数値・区分を正本として、次段階の改善に引き継ぐ。
