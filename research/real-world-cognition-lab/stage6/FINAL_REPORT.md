# Stage 6 最終報告 — Real-World Perception Learning & Domain Adaptation

- ベース: `research/integrated-real-world-stage5` 最終 `6246f844a8d4f2cd05b63e2e687956ee94c67e3b`
- ブランチ: `research/perception-stage6`
- 保存先: `research/real-world-cognition-lab/stage6/`
- 検証区分: **実測**（公開人手GT・公式split・実測レイテンシ）／**代理評価**（ffmpeg scene参照、人工混合、合成ゲーム、オフラインreplay）／**推計**（APK容量、API費用）／**研究試作**／**未検証**／**未実施**を各項目で明記。

## 1. Stage5から改善した能力
| 能力 | Stage5（基準） | Stage6（実測） | 区分・注意 |
|---|---|---|---|
| 実映像追跡 | proxy-IDF1 .239〜.313（pseudo-GT、循環性） | MOT17人手GT・held-out 10/13・公開FRCNN検出で **IDF1 .4283 / .4621**、MOTA .4397/.4417。GT検出上限 **IDF1 .930/.895**、MOTA .9928/.9740 | 実測（データ・GTが別のため単純な増加比較は不可）。**目標IDF1 .70は未達**（検出律速） |
| 画面変化・フレーム選択 | proxy-F1 .625〜.726、適応選択precision .50〜.70、誤発火3.7〜6.5/min | leave-one-film-out HGB **F1 .9139**、precision .9099、recall .9185、選択率8.33%、誤発火 **0.84/min**（高precision設定: precision .982、誤発火 .18/min、recall .836） | 実測（映画3本）。参照は**機械支援proxy**で循環性注意 |
| 音響イベント・重複音源 | CLAP clean .933→重複SNR0 .4375/SNR−6 .325、onset検出 .0833 | CLAP zero-shot clean .93・混合macro-F1 .0904/mAP .566。CLAP＋MLPヘッド clean .9575・混合macro-F1 **.5848**/mAP .6898（SNR0 target top1 .325）。軽量CRNN v2 clean top1 **.5425**・混合macro-F1 **.4147**・event recall **.5429**（precision .1856、onset MAE .465s） | 実測（ESC-50公式fold＋**人工混合**）。混合条件がStage5と異なるため注意。軽量CRNNは誤発火多 |
| BGM下ASR | 40本 clean .1179 → SNR0 .2313 | 16本独立split: clean **.1126**、SNR10 **.1220**、SNR5 **.1445**、SNR0 **.2050**（目標.18未達） | 実測（FLEURS＋BBB BGM人工混合、テスト16本）。小規模学習U-NetはSNR5/0で悪化 |
| 画面変化の保留判断（v3） | v2 矛盾保留 recall .1333 | v3 **矛盾保留 .3000**（過剰回答 .867→.700）。answerable回答率 .9375・id-hit@6 .875は不変。future/evidence-hidden .2333は不変 | 実測（公開Stage2パイロット＋構築reject）。**部分的改善** |
| 音響蒸留・軽量化 | Stage5軽量線形ONNX/TFLite 1〜2.2KB（別タスク） | CLAP教師→軽量CRNN生徒（98,258パラメータ）で clean top1 .5363→**.6062**、混合mAP .3612→**.3966**、precision .1585→**.3431**、誤発火5.46→**1.21/混合物**。ただし混合macro-F1 .3475→.2744、event recall .4746→.2968に低下 | 研究試作（トレードオフ）。蒸留はclean・誤発火抑制に有効、イベント再現率には不利 |
| ゲーム画面理解 | Stage5未実施 | 自作合成6ジャンル・未見2タイトルで event accuracy .9869・macro-F1 **.874**、danger acc .769、HP MAE 15.50（画素線形のevent macro-F1 .114） | **合成・同一レンダラ文法のみ**。実商用ゲーム性能ではない |
| 統合処理 | Stage5は連続時間ベンチなし | 5/15/30/60分オフラインreplayで RTF ≈ **.1302**（30分=234.42s、60分構築ループ=468.79s）。支配的コストはフレーム選択73% | **オフラインreplay（実測単価合算）**、ライブ実行ではない |

## 2. 学習モデルと学習規模
| モデル | 学習データ・規模 | パラメータ/容量 | 学習条件（T4中心） |
|---|---|---|---|
| ReIDヘッド Triplet / SupCon / CE | MOT17 train 02/05 のGT人物クロップ **2,442・132 ID**（held-out 10/13で独立評価） | 各約0.80MB（799,191〜799,340 B）、MobileNetV3-small(3.85MB)＋head | 凍結ImageNet backbone＋学習ヘッド。未知IDでraw MobileNetより悪化（過学習） |
| 音響イベントCRNN v1 | ESC-50公式fold1-3（1,200本）＋オンザフライ人工混合 | 79,890（0.33MB） | 800ステップ・batch16（T4 25.7秒） |
| 音響イベントCRNN v2 | 同fold1-3＋オンザフライ1/2/3音源混合 | **303,362**（pt 1.23MB、ONNX fp32 1.22MB、fp16概算0.61MB） | 2,200ステップ・batch16・pos_weight3.0（T4 約65秒） |
| CLAP多ラベルヘッド（MLP/線形） | 教師: fold1-3 clean 1,200＋混合2,400のCLAP埋め込み（512次元） | MLP 144,178（0.58MB、**重み未回収**）/線形25,650（104,621 B） | 35エポック。CLAP backbone 614MB・VRAM 1,027MB（研究/サーバ用） |
| 音声強調U-Netマスク | FLEURS ja dev **先頭24本**（音声のみ）＋BBB映画BGM混合（SNR −5〜10dB） | 約0.25M（992,238 B） | 320ステップ・batch6（T4 17.2秒、最終損失1.12） |
| 蒸留生徒CRNN（hard / distill） | fold1-3 clean 1,200＋混合3,000（seed910）＋CLAP教師softラベル | **98,258**（state fp32 393,032 B、fp16概算196,516 B） | 2,600ステップ・batch16・各55.8/57.4秒。soft BCE重み0.5＋フレームBCE |
| ゲームHUD CNN（GameCNN） | 自作合成4タイトル×420＝**1,680フレーム**（評価は未見2タイトル840） | **80,847**（pt 337,093 B、ONNX fp32 325,873 B、INT8 96,068 B） | 12エポック・batch64（T4 7.3秒） |
| 画面変化HGB/LogReg | 3映画をleave-one-film-out（各fold学習2映画 約2,660フレーム） | 56特徴、HGB 180反復・深さ4 | 3fold、テスト映画で閾値調整なし |
| 保留判断v3 | **追加学習なし**（Stage5 v2凍結パラメータ継承、ルールベース） | 0パラメータ（テキストのみ、標準ライブラリ） | 評価セットでの閾値調整なし |

- 合計GPU利用は **T4のみ**（CU消費1.20/40）。生メディアは非コミット。MOT17/ESC-50由来重みは非商用研究限定。

## 3. 実映像の追跡性能（MOT17 held-out `MOT17-10-FRCNN` / `MOT17-13-FRCNN`、人手GT）
| 方式 | IDF1 (10 / 13) | MOTA | IDSW | 備考 |
|---|---|---|---|---|
| 公開FRCNN検出＋ByteTrack風 | **.4283 / .4621** | .4397/.4417 | 426/618 | 公開検出で最良。re-entry同ID率 .075/.051、3.59/2.93ms/frame（trackerのみ） |
| 公開検出＋BoT-SORT風（color/MobileNet/CE） | .338〜.388 / .386〜.432 | .409〜.414/.396〜.408 | 454〜510/511〜652 | 外観学習ヘッドは raw MobileNet を明確に上回れず |
| 公開検出＋DeepSORT風（CE） | .3962 / .4459 | .4077/.4098 | 530/495 | |
| GT検出上限＋Kalman/ByteTrack | **.9300 / .8950** | .9928/.9740 | 89/303 | 検出がクリーンなら高IDF1 |
| GT検出上限＋BoT-SORT風CE | .9185 / .8895 | **.9982/.9934** | **20/77** | IDSWを大幅削減 |
- ReID（held-out rank1）: raw MobileNet **.462/.446**（mAP .192/.207）、color .363/.327、triplet .2914/.3138、supcon .2481/.2397、ce .3495/.3496。**学習ヘッドは未知IDで悪化（失敗）**。
- コスト: T4で画像open+crop 12.36ms＋MobileNet特徴 20.17ms/フレーム（VRAM 35.9MB）。ONNXはfp32 4.45MB / 動的INT8 1.30MB、ONNX CPU 0.75ms / 8.57ms。
- **総括**: 実映像（監視視点）で人手GT独立評価を初実施し、公開検出ではIDF1 .43〜.46。**目標IDF1 .70は未達**で、ボトルネックは検出（detA .52）。GT検出では .93 に達し、追跡・外観の潜在能力と検出改善の必要性を分離して示した。detector自体がMOT17学習済みのためドメイン内評価である点、アニメ・ゲーム等への汎化未検証は限界。

## 4. ゲーム理解性能（**自作合成検証ゲームのみ**）
- 6ジャンル（rpg/strategy/action/puzzle/simulation/platformer）をPILで自己生成。**同一の内部状態生成器・HUD描画文法を共有**し、色・レイアウト・背景シーンを変えたもの。**実商用ゲーム・実録画は未評価**。
- 学習4タイトル1,680フレーム→未見2タイトル840フレーム（simulation/platformer）:
  - event accuracy **.9869**、event macro-F1 **.874**（none .992、damage/heal/item_get/victory/defeat/combat_start 1.0、**combat_end 0.0**）。
  - danger accuracy .769 / F1 .804。
  - 状態回帰: HP MAE 15.50、MP 27.54、resource 5.74、score 1335.8、progress 26.34、item_count 1.42（**精密な数値読取は弱い**）。
  - 比較: 画素線形（Ridge/LogReg）HP MAE 15.95・event accuracy .8381・event macro-F1 **.114**、フレーム差分any-event二値 F1 .698（precision .546/recall .971）。CNNが合成画像内で明確に優位。
  - 推論: T4単発1.161ms/フレーム、batch128で0.119ms。ONNX fp32 325,873 B（CPU 1.18ms）、動的INT8 96,068 B（CPU 10.76ms、**9倍遅い**）、PyTorchとの最大差6e-6。
- 未知タイトル汎化は「別スタイル」への汎化に過ぎず、未知UI文法・未知ゲーム機構への汎化の証拠ではない。研究試作段階。

## 5. 重複音源認識性能（ESC-50公式fold1-3学習/fold4-5独立評価、人工混合285本）
| 方式 | clean top1 | 混合 macro-F1 | 混合 mAP | 2音源target top1: −10/−5/0/5/10/20 dB |
|---|---:|---:|---:|---|
| CLAP zero-shot | .9300（200本） | .0904 | .5660 | .229/.371/.300/.500/.600/.629 |
| CLAP＋MLPヘッド | **.9575**（macro-F1 .9473） | **.5848** | **.6898** | .371/.486/.325/.575/.750/.857 |
| CLAP＋線形ヘッド | .9475（macro-F1 .8454） | .2840 | .6208 | .286/.457/.300/.575/.725/.800 |
| **軽量CRNN v2**（0.303M） | .5425（macro-F1 .4963） | .4147 | .4543 | **.343**/.314/.200/.275/.400/.400 |
| 軽量CRNN v1（0.080M） | .1625 | .1207 | .2416 | .143/.114/.025/.075/.150/.143 |
- イベントレベル（閾値0.4・最小80ms・IoU≥0.1）: CRNN v2 recall **.5429**、precision **.1856**（予測1,843中 誤発火1,478＝5.19/混合物）、**onset MAE .465s**。CRNN v1 recall .2095/precision .1340/onset MAE .644s。Stage5 onset検出率 .0833（別定義）から前進したが、**誤発火が多くprecisionは低い**。
- 推論: CRNN v2 **2.042ms/5秒クリップ（T4単発）**、batch16 0.578ms/clip、**RTF 0.00012**、ピークVRAM 1,429.9MB（学習込み）。ONNX CPU fp32 7.15ms / INT8 46.99ms（INT8は6.6倍遅い）。CLAPはload 17〜18秒、ピークVRAM 1,027MB。
- 混合はfold4-5クリップのみから構築した**人工混合物**であり実多音源同時収録GTではない。CLAPヘッドはクリップレベルのみ。**重複音源の帰属（SNR0 target top1 .325）は依然難しい**。

## 6. BGM下のASR性能（FLEURS ja dev 40本を24 train / 16 testクリップ分割、BBB映画BGM、人工混合）
| モデル | 条件 | noisy CER | spectral_sub CER | U-Net CER |
|---|---|---:|---:|---:|
| Whisper-small | clean | .1126 | .1197 | **.1102** |
| Whisper-small | SNR10 | .1220 | .1268 | **.1197** |
| Whisper-small | SNR5 | **.1445** | .1611 | .1718（悪化） |
| Whisper-small | SNR0 | **.2050** | .2050 | .2180（悪化） |
| Whisper-base | clean | .2962 | .3282 | **.2855** |
| Whisper-base | SNR0 | .3839 | .3827 | .4254（悪化） |
- 目標「Whisper-small相当で混合音声CER .18以下」: **SNR10 .122・SNR5 .1445は達成、SNR0 .205は未達**。
- 小規模学習U-Net（24本・320ステップ）はclean/SNR10でわずかに改善するが **SNR5/0で悪化**。スペクトルサブトラクションは改善なし。CER差は16本の小規模テストで不安定。
- **環境音への副作用**: ESC-50実環境音100本のCLAP zero-shot top1が U-Net通過で **.92→.73（−19pt）**、スペクトルサブトラクションで .91（−1pt）。**ASR用強調経路と環境音認識経路の分離が必須**。
- 処理: Whisper-small 約0.74〜0.81s/clip（T4、RTF≈.06）、VRAM 561.6MB。Whisper-base 約0.45s/clip、VRAM 194.7MB。DeepFilterNet/RNNoise/Demucs/SenseVoice/sherpa-onnx等は**未導入・未比較**。

## 7. 画面変化の改善（実CC映画3本: bbb 596s / tos 734s / ed 654s、2fps・3,969フレーム、leave-one-film-out）
| 方式 | Precision | Recall | F1 | 選択率 | 非参照誤発火/分 |
|---|---:|---:|---:|---:|---:|
| global MAE閾値 | .6584 | .8167 | .7195 | .1051 | 4.472 |
| region8_max閾値 | .5574 | .8042 | .6476 | .1183 | 6.373 |
| 学習LogReg | .8942 | .8613 | .8769 | .0788 | 0.923 |
| **学習HGB** | **.9099** | **.9185** | **.9139** | **.0833** | **0.839** |
| 学習HGB recall90（高precision） | **.9824** | .8364 | .8982 | .0717 | **0.176** |
| 学習LogReg recall90 | .8916 | .8667 | .8787 | .0797 | 0.956 |
- fold別F1（ベースライン閾値→HGB/LogReg）: bbb .8313→.9478/.9052、tos .6605→.9487/.9083、ed .6667→.8452/.8171。全foldで学習分類器が優位。
- コスト試算（**API単価仮定・実API呼び出しなし**）: 一様0.5fps=1,800フレーム/時・$0.1872/時 → HGB選択150フレーム/時・$0.0156/時（約92%削減）。特徴抽出込みの処理は3映画合計 bbb 53.0s / tos 112.5s / ed 27.4s（T4、ダウンロード・デコード込み保守的上限）。
- **重大な注意**: 参照カットは ffmpeg `scene>0.25` の**機械支援proxy**であり人手GTではない。特徴にヒストグラム/SSIM/MAEを含み参照と同系シグナルに依存する**循環性**がある。意味的イベント（字幕・通知・ゲームHUD変化等）の正解性能ではない。映画3本のみで統計的厚みも薄い。**未実施**: 人手カットGT、ゲーム画面評価、時間平滑化。

## 8. 保留判断の改善（v2→v3、公開Stage2パイロット＋構築reject、封印データ不使用）
| セット | n | v2 回答率 / 保留率 | v3 回答率 / 保留率 | v2 id-hit@6 | v3 id-hit@6 |
|---|---:|---:|---:|---:|---:|
| answerable | 272 | .9375 / .0625 | **.9375 / .0625** | .8750 | **.8750** |
| future_reject | 60 | .7667 / .2333 | .7667 / .2333（不変） | — | — |
| evidence_hidden_reject | 60 | .7667 / .2333 | .7667 / .2333（不変） | — | — |
| nonexistent_reject | 40 | .0000 / 1.0000 | .0000 / **1.0000** | — | — |
| contradiction_reject | 30 | .8667 / .1333 | **.7000 / .3000** | — | — |
| miniGT answerable | 87 | 1.000 | 1.000 | .9655 | .9655 |
| miniGT reject | 30 | .2667 / .7333 | .2667 / .7333 | — | — |
- v3追加: モダリティ証拠チェック（視覚/音声キュー必須）、矛盾検出（被覆率≥.65・Jaccard≥.50・数値集合不一致・現在/最新明示時は最新優先）。Stage5 v2凍結パラメータ継承、**封印での閾値調整なし**。
- 静的純度: 標準ライブラリ（base64, io, math, re, struct, unicodedata, wave, zlib）のみ、`wave.open`はBytesIOのみ、ファイル/ネット/ログ/クエリ間状態なし。スキーマ妥当率1.0、ids≤6 1.0、平均約1.3〜1.6ms/query（デスクトップCPU）。
- **改善は矛盾質問に限定**（.133→.300、answerable性能は不変）。future/evidence-hiddenは .233のまま。プロトコル入力にイベントの型・有効期限・出所・状態が無いことが根本制約。Stage6知覚モデルはv3提出物へ未統合。

## 9. Android移植可能モデル（研究試作、実機未検証）
| 優先 | モデル | サイズ | 入力→出力 | 状態 |
|---|---|---|---|---|
| ◎ | 保留判断 v3（テキスト） | 追加容量ほぼ0 | テキスト/PNG/WAVイベント→回答/保留 | **推奨・そのままハンドオフ可**（標準ライブラリのみ、answerable不変・矛盾保留改善） |
| ○ | 音響イベントCRNN v2 | ONNX fp32 1,216,332 B / fp16概算607,924 B / INT8 706,928 B | ログメル[1,64,501]（16kHz5秒）→[125,50] | 推奨（**fp32/fp16**）。T4 2.04ms/5秒、ONNX CPU fp32 7.15ms。精度・誤発火は研究段階。**非商用研究限定** |
| △ | 蒸留生徒CRNN | state 393,032 B / fp16概算196,516 B / INT8 ONNX 237,222 B | 同上（小） | 研究試作。clean精度・precisionは良いがevent recall低下。ONNX fp32は外部データ未回収 |
| △ | ReID MobileNetV3-small | raw backbone 3.85MB（ONNX+CEヘッド fp32 4.45MB / INT8 1.30MB） | 3×128×64→128次元 | 条件付き。学習ヘッドは未知IDで悪化のため **raw ImageNet MobileNet推奨**。非商用研究限定 |
| △ | ゲームHUD CNN | pt 337,093 B / ONNX fp32 325,873 B / INT8 96,068 B | 3×96×96→状態6・danger・event8 | 研究試作のみ（合成ゲーム）。実ゲーム未検証 |
| × | 音声強調U-Net | 992,238 B | STFTマスク | 非推奨: 低SNRでASR悪化、環境音を−19pt破壊 |
| × | CLAP＋ヘッド | backbone約614MB＋ヘッド0.10〜0.58MB | 音声→50クラス | Android不可（サーバ/研究用） |

## 10. APK容量への影響（**推計**、APK未ビルド・Android本体未変更）
- Android本体・APK・main・Stage1〜5は**一切変更していない**。したがって実APK容量の変化は **0（未変更）**。以下は同梱した場合のパッケージサイズ試算:
  - 保留判断v3: ほぼ0（テキストスクリプト）。
  - 3知覚モデル（ReID＋CRNN v2＋ゲームHUD）を**サイズ最小の動的INT8**で同梱: 1.30＋0.71＋0.10＝**約2.10MB**（ただしONNX CPU推論は8.57/46.99/10.76msと低速）。
  - 同3モデルを**fp32 ONNX**で同梱: 4.45＋1.22＋0.33＝**約5.99MB**（CPU 0.75/7.15/1.18ms）。
  - **fp16概算**構成: 約2.4＋0.61＋0.16＝**約3.17MB**（未変換・概算）。
  - 音声U-Net（0.99MB）とCLAP（614MB）は除外推奨。Stage5の軽量線形ONNX/TFLite（1〜2.2KB）は不変。
- 量子化の実測知見: **動的INT8は全モデルでCPU推論が6.6〜11.4倍遅くなる**（CRNN 7.15→46.99ms、ReID 0.75→8.57ms、HUD 1.18→10.76ms、蒸留生徒2.85→22.42ms）。速度優先ならfp32 ONNXまたはfp16。Android NNAPI/QNN・実機レイテンシ・消費電力・実APK容量は**未計測**。商用利用にはMOT17/ESC-50依存重みの再学習・差し替えとライセンス再確認が必要。

## 11. 失敗した技術・悪化した点
1. **学習ReIDヘッド（triplet/supcon/CE）**: 2,442クロップ・132 IDでは未知IDに汎化せず、raw MobileNet（rank1 .462/.446）→ .248〜.350に悪化。BoT-SORT風でも改善せず。
2. **公開FRCNN検出での追跡**: 検出律速でIDF1 .43〜.46、目標.70未達。再登場同ID率も .05〜.08 と低い。
3. **小規模学習U-Net音声強調**: SNR5/0でWhisper-small CERが悪化（.1445→.1718、.2050→.2180）。**環境音CLAP top1を−19pt破壊**。Whisper-baseでもSNR0悪化。
4. **スペクトルサブトラクション**: 全条件でCER改善なし。
5. **動的INT8量子化（ORT）**: サイズは1/2〜1/3になるがCPU推論が大幅に遅くなり不採用。
6. **CLAP zero-shotの重複音源**: 混合macro-F1 .0904と低く、SNR0 target top1 .30。CLAP＋MLPでもSNR0 .325に留まる。
7. **軽量CRNN v2のイベント検出**: recall .543に対し**precision .186**、誤発火5.19/混合物。onset MAE .465s。実運用には平滑化・閾値設計が必要。
8. **CLAP蒸留生徒**: clean精度・precisionは改善したが、混合macro-F1 −7.3pt・event recall −17.8pt。クリップレベル教師のみの限界。閾値未調整。
9. **ゲームHUD CNN**: 実ゲーム未評価、同一レンダラ文法共有。HP MAE 15.5・progress 26.3・score 1336と精密回帰が弱く、**combat_end F1 0.0**。
10. **フレーム選択**: 参照が機械proxyで循環性。人手カット・意味的イベントGTでの検証は未実施。
11. **保留v3**: future/evidence-hidden保留 .233のまま改善せず。矛盾保留 .30も7割は過剰回答。
12. **運用ミス**: ONNX exportの`onnxscript`不足、ファイル名不一致によるCLAP MLPヘッド重み未回収、蒸留生徒のクリップ/フレーム次元エラー、音響イベントの軸・イベント抽出エラー、U-Net istft次元、フレーム選択のデバイス不一致。すべて修正・再実行済みだが、CU1.20のうち再試行分と時間ロスが発生（失敗ログspan約16分）。

## 12. 未達成項目
- 追跡 **IDF1 .70**（最高 .462、公開検出）。学習ReIDの未知ID改善。
- BGM下ASR **SNR0 CER .18以下**（実測 .205）。低SNRで有効な音声強調。
- 保留判断の **future / evidence-hidden reject** 改善（.233のまま）。
- **実商用ゲーム**での画面理解（合成のみ）。HUD数値の精密読取、combat_end検出。
- **人手カットGT**での画面変化・意味的イベント評価（ffmpeg proxyのみ）。
- **実多音源同時収録**での重複音源評価（人工混合のみ）。
- DeepFilterNet / RNNoise / Demucs / SenseVoice / sherpa-onnx / AST・PANNs等の比較（未導入・未実施）。
- Pruning / QAT / Stage6モデルのTFLite変換 / Android NNAPI・実機計測（未実施）。
- CLAP教師・蒸留のより良いsoft重み・温度・frame-level教師・閾値校正の探索（未実施）。
- ライブend-to-end 60分実行・遅延・メモリ常駐・発熱計測（オフラインreplayのみ）。
- 有料API比較（**禁止のため未実施**）、Astra封印評価（**アクセス禁止のため未実施**）。Stage5凍結reaction/rememberは本番判断・拡張に不使用のまま。

## 13. GPU消費時間とCU残量
- 開始 **122.20 CU** → 終了 **121.00 CU**。**消費 1.20 CU**（上限40 CUの3.0%、予備28 CUは維持：残高121.00）。
- **T4のみ**使用（1.32 CU/hr）。L4/A100等は未使用。有料API・追加課金 **0件**。
- GPUログのスパン実測: 成功run合計 約35分、失敗・再試行 約16分（詳細 `CU_USAGE.md`）。オンライン実行時間はセッション起動・転送・待機込みでCU換算約54.5分相当。
- 終了時: `sessions` 空（No active sessions found）、`Active assignments 0`、`Usage rate 0.00/hr`（2026-12-19 02:41 JST確認）。
- CPU処理（監査・v3評価・fixture検証・統合replay・集計・文書作成）はすべてローカル実行でCU消費なし。

## 14. 保存先とコミット
- 保存先: `research/real-world-cognition-lab/stage6/`（ブランチ `research/perception-stage6`、ベース `6246f844a8d4f2cd05b63e2e687956ee94c67e3b`）。
- **主要成果物コミット**: `13e6963939f7f547ce7ce276ebe6dbb5dc244532`（`13e6963`。本報告・全必須24成果物・コード・重み・結果・ログ・v3提出物・fixturesを格納）。
- **SHA256SUMS再生成メタコミット**: 本ファイルと `RESEARCH_STATE.json` に主要コミットを追記し `results/SHA256SUMS.txt` を再生成したコミット（`git log -1` の最終ハッシュは最終回答で報告）。
- `results/SHA256SUMS.txt`: stage6配下のコミット対象全ファイル（`SHA256SUMS.txt` 自身を除く）のSHA-256を記載し、**全件一致を確認**（`git cat-file` によるコミット後blobとも照合）。
- リモート: `origin research/perception-stage6` へpush。`main`・Android本体・Stage1〜5ディレクトリは未変更。生メディア（MOT17画像/GT、ESC-50/FLEURS音声、映画、ゲーム生画像）は非コミット（`DATASET_MANIFEST.json`, `LICENSE_AUDIT.md` に出典・ライセンス・商用可否を記録）。
- 必須24成果物: `RESEARCH_PLAN.md`, `PROGRESS.md`, `STAGE5_BASELINE_AUDIT.md`, `DATASET_MANIFEST.json`, `LICENSE_AUDIT.md`, `DATA_LEAKAGE_AUDIT.md`, `TRACKING_REPORT.md`, `GAME_UNDERSTANDING_REPORT.md`, `FRAME_SELECTION_REPORT.md`, `AUDIO_EVENT_REPORT.md`, `AUDIO_SEPARATION_REPORT.md`, `ASR_REPORT.md`, `REJECTION_CALIBRATION_REPORT.md`, `DISTILLATION_REPORT.md`, `INTEGRATED_BENCHMARK.md`, `ANDROID_MODEL_HANDOFF.md`, `EVENT_SCHEMA.json`, `MODEL_COMPARISON.csv`, `ABLATION_RESULTS.csv`, `CU_USAGE.md`, `FAILURE_ANALYSIS.md`, `REPRODUCE.md`, `RESEARCH_STATE.json`, `FINAL_REPORT.md`。加えて学習/評価コード（`gpu/`, `scripts/`）、`independent_submission_v3/`、ログ（`gpu/*.log`）、重み（`weights/`, 22ファイル：学習重み・ONNX/INT8変換物）、fixtures（`results/event_fixtures/`）、`results/SHA256SUMS.txt`。

## 15. 次回の優先課題
1. **検出器とスケールアップReID**: MOT17学習済みFRCNN依存を外し、ドメイン適合検出器の学習・評価、より大規模な人物IDデータ／自己教師あり特徴学習で未知ID rank1を改善。GT検出上限（IDF1 .93）との差を詰める。
2. **frame-level蒸留とイベント後処理**: フレーム単位の教師信号、soft loss重み・温度・閾値校正・クラス別閾値・時間平滑化でCRNNの誤発火（precision .186）を抑える。AST/BEATs・音源分離前段の比較、実多音源データでの検証。
3. **低SNR音声強調・ASR**: 大規模学習またはDeepFilterNet/Demucs等の比較、VAD選択的ASR、Whisperファインチューン、実映画セリフCER。**ASR経路と環境音経路の分離を維持**。
4. **人手GTによる画面変化・意味的イベント評価**: 人手カット・字幕/通知/UI変化ラベルを作成し循環性を解消。ゲーム画面・多様な映像での検証と時間平滑化。
5. **実ゲーム理解**: 許諾済み実ゲーム録画の整備、UI多様性への汎化、時系列モデルによる状態追跡、HUD精密読取（OCR/要素検出）、combat_end等の不均衡対策。
6. **保留判断のプロトコル拡張**: `EVENT_SCHEMA.json` の observed/inferred/uncertain/retracted・`expires_at`・`evidence_ids`・出所・状態遷移を入出力に導入し、future/evidence-hidden保留（.233）を改善。封印評価は許可後に別途。
7. **圧縮・Android実機**: QAT・Pruning・TFLite/NNAPI変換、蒸留生徒のfp32外部データ回収・閾値再校正、Android実機レイテンシ/消費電力/APK容量の実測、商用利用可能データへの差し替え。
8. **統合ライブ評価**: オフラインreplayからライブend-to-end（遅延・メモリ常駐・長時間安定性・発熱）へ拡張し、Stage6知覚モデルをパイプラインに接続した状態での精度・コストを再評価。
