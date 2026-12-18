# Stage 6 蒸留・圧縮レポート

実行: `gpu/s6_distill_audio.py`（T4）、ほか各export（`s6_audio_event2.py`, `s6_export_reid.py`, `s6_export_game.py`）。結果: `results/audio_distill_metrics.json`, `results/audio_event_metrics_v2.json`, `results/reid_export.json`, `results/game_export.json`。重み: `weights/`。

## 1. 蒸留実験（音響イベント: CLAP教師 → 軽量CRNN生徒）
- **教師**: `laion/clap-htsat-unfused`＋MLP多ラベルヘッド（144,178パラメータ、0.577MB）。ESC-50公式fold1-3のクリーン1,200本＋人工混合2,400本で学習（35エポック）。教師のテスト性能（fold4-5）: clean top1 **.955**・macro-F1 .9448・mAP .9818、混合285本 macro-F1 **.5863**・mAP .6897、2音源target top1 SNR −10/−5/0/5/10/20 = .343/.486/.325/.550/.725/.857。
- **生徒**: 小型CRNN（4段Conv＋BiGRU、**98,258パラメータ**、state fp32 393,032 B／fp16概算 196,516 B）。学習データはfold1-3のクリーン1,200本＋混合3,000本（seed 910）。2,600ステップ・batch16（T4で約56〜57秒）。**同一アーキテクチャ・同一データ・同一ステップ数**で2条件を比較:
  - `hard`: フレームラベルBCEのみ（pos_weight=3.0）
  - `distill`: フレームラベルBCE＋**0.5×クリップレベルsoft BCE**（教師のシグモイド出力を教師信号、生徒のクリップ表現は時間方向maxプール）
- テストはfold4-5のクリーン800本＋混合285本（v2と同一の決定的混合）。

### 結果（T4実測、fold4-5独立評価）
| 指標 | 教師 CLAP+MLP | 生徒 hard | 生徒 distill | distill − hard |
|---|---:|---:|---:|---:|
| clean top1 | .9550 | .5363 | **.6062** | **+0.0699** |
| clean macro-F1 | .9448 | .5017 | **.5449** | +0.0432 |
| clean mAP | .9818 | .5707 | **.6317** | +0.0610 |
| 混合 macro-F1 | .5863 | **.3475** | .2744 | **−0.0731** |
| 混合 mAP | .6897 | .3612 | **.3966** | +0.0354 |
| event recall | — | **.4746** | .2968 | **−0.1778** |
| event precision | — | .1585 | **.3431** | **+0.1846** |
| 誤発火/混合物 | — | 5.460 | **1.214** | −4.246 |
| onset MAE [s] | — | .562 | .616 | +0.054 |
| 単発レイテンシ [ms/5s, T4] | 教師は614MB backbone | 2.293 | 1.932 | −0.36 |
| 学習時間 [s] | — | 55.8 | 57.4 | — |

- **clean条件では蒸留が明確に改善**（top1 +7.0pt、macro-F1 +4.3pt、mAP +6.1pt）。混合でもmAPは+3.5pt、precisionは.159→**.343**、誤発火は5.46→**1.21/混合物**へ大幅減。
- **一方、混合macro-F1は−7.3pt、イベントrecallは−17.8ptと悪化**。教師はクリップレベルのみでフレーム局在情報を持たず、soft目標が確率を中間値へ引き付けるため、閾値0.5でのイベント検出が減った（precision寄りにシフト）。閾値は未調整であり、閾値を下げればrecallは回復する可能性があるが、テストでの閾値調整は行っていない。
- 生徒2条件とも、CRNN v2（0.303M・2,200ステップ、clean top1 .5425/混合macro-F1 .4147、イベントrecall .5429）を総合的に上回らない。**CLAP蒸留は「フリーな改善」ではなく、用途依存のトレードオフ**（クリップ分類・誤発火抑制には有効、フレーム単位イベント検出には不利）。soft loss重み・閾値・温度・frame-level教師の検証は未実施。

## 2. 圧縮・変換の実測一覧
| モデル | パラメータ | PT / state | ONNX fp32 | ONNX 動的INT8 | fp16概算 | ONNX CPU単発 (fp32 / INT8) | T4単発 |
|---|---:|---:|---:|---:|---:|---|---|
| 音響CRNN v2 | 303,362 | 1,227,044 B | 1,216,332 B | 706,928 B | 607,924 B | 7.15ms / **46.99ms** | 2.042ms/5s |
| 蒸留生徒 CRNN（distill） | 98,258 | 406,156 B（state 393,032 B） | 43,364 B＋外部データ391,232 B＝**434,596 B**※ | 237,222 B | 196,516 B | 2.85ms / **22.42ms** | 1.932ms/5s |
| ReID MobileNetV3-small＋CEヘッド | backbone＋head | backbone 3,846,757 B＋head 799,191 B | 4,449,060 B | 1,298,946 B | 約2.4MB概算 | 0.75ms / **8.57ms** | 20.17ms特徴抽出（別途open+crop 12.36ms） |
| ゲームHUD CNN | 80,847 | 337,093 B（state 323,388 B） | 325,873 B | 96,068 B | 161,694 B | 1.18ms / **10.76ms** | 1.161ms |
| 音声強調U-Net | 約0.25M | 992,238 B | 未実施 | 未実施 | 未実施 | — | Whisperの一部 |
| CLAP線形ヘッド | 25,650 | 104,621 B | — | — | — | — | backbone 614MB |
| 教師 CLAP＋MLPヘッド | backbone＋144,178 | backbone約614MB＋ヘッド0.577MB | — | — | — | — | 研究/サーバ用 |
| Stage5凍結の軽量線形（reaction/remember） | — | — | 1〜2.2KB（Stage5実績） | — | — | — | 本Stage6では未変更・本番不使用 |

※蒸留生徒のONNX fp32は外部データ形式で出力され、メイン`.onnx` 43,364 Bのみ回収（391,232 Bの`.onnx.data`は未回収）。合計サイズは434,596 B。INT8 ONNX 237,222 Bは単体で保存済み。ONNX CPU値はColab VM上での実測で**Android実機ではない**。

## 3. 知見
- **動的INT8は全モデルでCPU推論を悪化**させた（CRNN 6.6倍、蒸留生徒 7.9倍、ReID 11.4倍、HUD 9.1倍遅い）。サイズはおおむね1/2〜1/3（蒸留生徒INT8はfp32合計の55%）に減るが、CPU実行では速度を優先して**fp32 ONNXまたはfp16**を使うべき。GRU/Conv混在モデルへのORT動的INT8の限界。
- 蒸留生徒ONNX（INT8含む）は2.85ms（INT8 22.4ms）とCPUでも軽量だが、精度面のトレードオフと、fp32 ONNXの外部データ未回収に注意。
- **Pruning（構造的・非構造的）、量子化aware training（QAT）、TFLite変換・TFLite INT8、Android NNAPI/QNN変換はStage6では未実施**（時間・検証環境の制約）。Stage5のTFLite変換実績は軽量線形のみ。
- Stage5で重み凍結したreaction/rememberモデルは本番判断・データ拡張・蒸留のいずれにも使用していない（Stage6で変更なし）。
- ライセンス: ESC-50由来（CRNN/生徒/CLAPヘッド）は**CC BY-NC 4.0・非商用研究限定**。MOT17由来（ReID）は非商用研究限定。FLEURS＋BBB由来（U-Net）はCC-BY系の出典表示対象。ゲームHUDは自己作成。商用化には再学習・差し替えが必要。
- 保存重み: `weights/s6_audio_crnn_v1.pt`, `s6_audio_crnn_v2.pt/.onnx/_int8.onnx`, `s6_audio_student_hard.pt`, `s6_audio_student_distill.pt`, `s6_audio_student_distilled.onnx`（外部データ欠）, `s6_audio_student_distilled_int8.onnx`, `s6_reid_head_{triplet,supcon,ce}.pt`, `s6_reid_mobilenetv3_{triplet,supcon,ce}{,_int8}.onnx`, `s6_game_hud_cnn.pt/.onnx/_int8.onnx`, `s6_speech_unet.pt`, `s6_clap_linear_head.pt`。
