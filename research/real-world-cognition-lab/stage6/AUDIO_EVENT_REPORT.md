# Stage 6 重複音源・音響イベントレポート

実行: `gpu/s6_audio_event.py`（T4、v1/zero-shot）、`gpu/s6_audio_event2.py`（T4、v2）。結果: `results/audio_event_metrics_v1.json`, `results/audio_event_metrics_v2.json`。生音声はColab一時取得のみ（非コミット）。ESC-50由来重みは**CC BY-NC 4.0・非商用研究限定**。

## 1. データと実験設計
- ESC-50 2,000本（50クラス×40本、5秒、16kHz化）。**公式fold 1-3（1,200本）で学習、fold 4-5（800本）で独立評価**。クリーン実録音評価はfold4-5の800本。
- 重複音源評価: fold4-5のクリップ**のみ**から構築した人工混合285本。2音源=SNR −10/−5/0/5/10/20 dB（各35〜40本）＋3音源=60本（SNRランダム）。各音源はonset・duration・SNRを保持し、フレームラベル（25 fps=125フレーム）とクリップラベルを構成時に付与。実録音の多音源同時収録GTではなく**人工混合物**。
- 学習時はfold1-3からオンザフライで1音源25%／2音源／3音源を人工混合し、フレーム単位BCE（CRNN v2はpos_weight=3.0）。
- 比較: (a) CLAP zero-shot（`laion/clap-htsat-unfused`、ESC-50学習なし）、(b) CLAP埋め込み(512次元)＋学習多ラベルヘッド（MLP/線形、fold1-3のclean 1,200＋混合2,400で学習）、(c) 軽量CRNN（v1: 0.080Mパラメータ、450→800ステップ、T4 25.7秒）、(d) 改良CRNN v2（0.303M、2,200ステップ、T4 約65秒、双方向GRU・4段CNN）。

## 2. 結果（T4実測、fold4-5独立評価）
### 2.1 クリーン実録音（800本、50クラス）
| 方式 | パラメータ/重み | clean top1 | clean macro-F1 | clean mAP |
|---|---|---:|---:|---:|
| CLAP zero-shot（200本サブセット） | 約614MB backbone | .9300 | — | — |
| CLAP＋MLPヘッド | backbone＋144,178（0.58MB） | **.9575** | **.9473** | **.9826** |
| CLAP＋線形ヘッド | backbone＋25,650（0.10MB） | .9475 | .8454 | .9535 |
| CRNN v2 | 303,362（fp32 1.23MB / fp16 0.61MB） | .5425 | .4963 | .6376 |
| CRNN v1 | 79,890（fp32 0.33MB） | .1625 | .1377 | .2737 |

### 2.2 人工混合285本（2/3音源、50クラス多ラベル）
| 方式 | mix macro-F1 | mix mAP | 2音源 target top1: −10 / −5 / 0 / 5 / 10 / 20 dB |
|---|---:|---:|---|
| CLAP zero-shot | .0904 | .5660 | .229 / .371 / .300 / .500 / .600 / .629 |
| CLAP＋MLPヘッド | **.5848** | **.6898** | .371 / .486 / .325 / .575 / .750 / .857 |
| CLAP＋線形ヘッド | .2840 | .6208 | .286 / .457 / .300 / .575 / .725 / .800 |
| CRNN v2 | .4147 | .4543 | **.343** / .314 / .200 / .275 / .400 / .400 |
| CRNN v1 | .1207 | .2416 | .143 / .114 / .025 / .075 / .150 / .143 |

- **CLAP zero-shotの弱点を学習ヘッドで大幅改善**: 混合macro-F1 .090→**.585**、mAP .566→.690。SNR20のtarget top1 .63→.86。ただしSNR0付近（.30→.325）はまだ低く、**重複音源の分離・帰属は依然難しい**（重なり合う2音源のうち弱い方を当てる課題）。Stage5の重複SNR0 .4375（異なる混合条件・5クラス近傍評価）とは条件が異なるため直接比較は参考値。
- **CRNN v2は軽量でクリーン実録音 top1 .54・混合macro-F1 .415**。CLAP zero-shot（clean .93）には遠いが、Stage5の軽量イベント学習（v1 clean .163）から大きく改善。SNR−10のtarget top1 .343はCLAP zero-shot（.229）を上回るが、高SNR・cleanではCLAP/CLAPヘッドが優勢。
- **イベントレベル（connected segment, 閾値0.4, 最小2フレーム=80ms, IoU≥0.1でヒット）**:
  - CRNN v2: GT 630イベント中 hits 342、**event recall .5429**、precision .1856（予測1,843、誤発火1,478=5.19/混合物）、**onset MAE 0.465秒**。
  - CRNN v1: recall .2095、precision .1340、onset MAE .644秒。
  - Stage5のonset検出率 .0833（異なる厳しい定義）から、学習CRNNでは緩和定義のイベント再現率 .543 まで改善。ただし**誤発火が多くprecision .19は低い** — 実運用には後段のイベント統合・クラス別閾値・時間平滑化が必要。
- 推論コスト（T4）: CRNN v2 単発 **2.04ms/5秒クリップ**、batch16 0.58ms/clip、**RTF 0.00012**、ピークVRAM 1,430MB（学習込み）。CRNN v1は2.11ms/clip。CLAPはbackbone 614MB・ピークVRAM 1,027MBで端末向きでない（サーバ/研究用）。
- 圧縮: CRNN v2 state fp32 1.227MB → fp16概算 0.608MB。ONNX fp32 **1.216MB**（CPU 7.15ms/batch1）、動的INT8 **0.707MB**（CPU 46.99ms/batch1）。**GRUを含む動的INT8量子化はCPUで約6.6倍遅くなり実用的でない**（サイズは.58倍）。量子化はfp16またはONNX fp32を推奨。
- 保存重み: `weights/s6_audio_crnn_v1.pt`, `weights/s6_audio_crnn_v2.pt`, `weights/s6_audio_crnn_v2.onnx`, `weights/s6_audio_crnn_v2_int8.onnx`, `weights/s6_clap_linear_head.pt`。CLAP MLPヘッドは評価結果をJSONに記録したが、ダウンロード時のファイル名不一致（`clap_head_mlp.pt` vs 実際の`clap_mlp_head.pt`）で**重みファイルは未保存**（数値は実測、重みは再学習が必要）。

## 3. 限界・未実施
- 混合は人工混合物であり、実環境の多音源同時収録GT・残響・移動音源ではない。ラベルは構成時に付与。
- CLAPヘッドはクリップレベル（フレーム単位のonset検出なし）。CRNN v2はフレーム単位だがmAP .45・precision .19とイベント検出は発展途上。
- 未実施: AST/PANNs/BEATs等の音響イベント専用モデル、音源分離（Demucs等）を前段に置く構成、クラス別閾値・時間平滑化、実ゲーム/映画音声での評価、複数seed・ハイパラ探索。
- クラス不均衡（1クリップに1〜3イベント）とpos_weight=3.0が誤発火に影響している可能性。閾値0.4は未調整（テストで調整していない）。
