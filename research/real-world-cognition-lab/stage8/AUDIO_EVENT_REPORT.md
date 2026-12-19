# Stage 8 音響イベントレポート（AUDIO_EVENT_REPORT）

- 実行: `gpu/s8_audio.py`（Colab T4、再実行含む 468 秒；初回は埋め込み抽出に 2,171 秒）、結果: `results/audio/audio_s8.json`, `audio_eval_data.npz`, `audio_fixture.npz`, `audio_probs_summary.npz`
- 重み: `weights/audio/s8_audio_student_mtl.pt` (2.43MB, 597,706 params, 250出力)、教師ヘッド `s8_audio_{ast,clap}_head_{esc,fsd}.pt`
- **区分**: 実録音=ESC-50 2,000クリップ（CC BY-NC 4.0、非商用研究限定）+ FSD50K 5,576クリップ（CC0/CC-BY 3.0 のみ、実録音12.68時間）。混合285/300/400本は実録音の**人工混合**（同時収録GTではない）。教師ラベルは人間ラベル（ESC-50/FSD50K公式）だが、教師モデルの予測を人手GTとは扱わない。

## 1. データと分割
- **ESC-50**: folds1-2 train 800 / fold3 val 400（閾値・デコード校正・早期選択）/ folds4-5 test 800。Stage7/6と同一の混合条件を再現: test 285混合（2音源 SNR -10/-5/0/5/10/20 dB 各35/35/40/40/40/35本 + 3音源60本、seed 607）、val 300混合（seed 608）、train 2,000混合（seed 909、オンライン生成）。枠組みは Stage8 で 5s=125フレーム（25 fps フレーム出力）。
- **FSD50K**: 公式 dev/eval（Freesound uploader 非重複）。dev 3,276 を seed808 で train 2,876 / val 400 に分割、eval 2,300 はテストのみ。公式 `labels/dev.csv`/`labels/eval.csv` の **smeared 200クラス**（AudioSet ontology 由来、階層上位へ伝播したラベル）を使用。eval から seed818 で実録音2源混合400本を構築（テストのみ）。ライセンスは CC0 1.0 (2,789) / CC-BY 3.0 (2,787)、NC・Sampling+は不取得。

## 2. 教師モデル（AST + CLAP 埋め込み → MLP ヘッド）
- **Stage7 再現性**: ESC-50 教師を同レシピ（40 epochs, seed0）で再学習した結果、Stage7 の数値を**完全一致**で再現:
  - clean top1: AST **.9187** / CLAP **.9463** / ensemble **.9587**（macro-F1 .9236, mAP .981）。
  - 混合285 Macro-F1（default / val閾値 .30）: AST .6311 / **.6677**、CLAP .5519 / **.6027**、**ensemble .6053 / .6890**（mAP .7604）。
  - これは Stage7 の数値（.6677/.6027/.6890）と小数第4位まで一致し、環境・実装の再現性を確認。
- **FSD50K 200クラス教師**（train 2,876 clean、40 epochs）:
  - AST: test default macro-F1 .1345 / mAP .4151、val閾値 .3288。
  - CLAP: test default .3255 / mAP .5610、val閾値 .4845。
  - **ensemble**: test default macro-F1 .2092、**val閾値 .4704**（per-class val閾値 .4842）、**mAP .5655**；実録音混合400本 default .0613 / val閾値 **.2331**（mAP .3683）。
  - smeared ラベルのため上位概念（Music等）を含み macro-F1 は低く出やすい。mAP .5655 は 2,876学習クリップ・200クラスとしては妥当な研究試作水準だが、大規模学習（FSD50K全dev 40k）には未達。

## 3. 軽量生徒モデル（Conformer-lite マルチタスク 250出力: ESC50 + FSD200）
- 学習: 6,000 steps（batch 16、T4 292.8 秒）、ESC混合70% + FSD実録音30%。ハードラベル BCE（pos_weight 2）+ **教師ソフト確率を各音源の活動フレームへ割当てる frame-level 蒸留**（ESC側は教師アンサンブルのソースクリップ確率、FSD側は教師アンサンブルのクリップ確率を全フレームへ）。分岐別損失に修正（初回実装は250クラス一括損失でESCヘッドが学習不足になったため、ESC/FSDブランチ別の損失へ修正して再学習。初回の失敗は `FAILURE_ANALYSIS.md` に記録）。
- パラメータ 597,706 / 単一 T4 推論 4.919 ms/5秒、batch16 0.688 ms/clip、RTF .00014（**T4実測、Android実機ではない**）。

| 指標 | 生徒 MTL | Stage7 Conformer | 教師 ensemble | 目標 |
|---|---:|---:|---:|---:|
| ESC clean top1 | **.6275** | .6150 | .9587 (ens) | — |
| ESC clean macro-F1 | **.6106** | .5821 | .9236 | — |
| 混合285 Macro-F1（default / global thr / per-class val） | .4368 / .4405 / **.4606** | .4703 / – / .4631 | .6053 / **.6890** | ≥.75 |
| イベント P（calibrated decode） | **.3962** | .4466 | – | ≥.70 |
| イベント R | **.5000** | .5175 | – | ≥.65 |
| onset MAE | **.471 s** | .454 s | – | ≤.40 s |
| 誤発火/混合 | 1.674 | 1.4175 | – | — |
| 2音源 target top1（-10/-5/0/5/10/20 dB） | .286/.286/.175/.275/.575/.457 | .314/.257/.175/.300/.675/.714 | .371/.400/.300/.700/.675/.857 | — |
| FSD eval macro-F1（default / val閾値 / per-class） | .1369 / .1934 / **.2212** | — | .2092 / **.4704** / .4842 | — |
| FSD eval mAP | .2356 | — | **.5655** | — |
| FSD 実録音混合400 macro-F1（default / val閾値） | .0647 / .1211 | — | .0613 / **.2331** | — |

- デコード校正（val混合300のみ）: `use_perclass=True, smooth=1, hyst_low=0.2, thr=0.55, onset_shift_s=0.12` を選択（val event F1 .4957）。test は固定デコードで1回評価。
- **判定**: 混合Macro-F1（生徒 .46 / 教師 .689 vs 目標 .75）、軽量イベント P .396/R .500（目標 .70/.65）、onset .471s（目標 .40s）はいずれも**未達**。Stage7比では clean top1/macro-F1 は改善したが、混合・イベント検出は同水準〜やや低下。**FSD実録音での生徒性能は教師（mAP .566）から大きく乖離**しており、5,576実録音の規模を生徒のマルチタスク容量・学習ステップ・共有トランクで活かしきれていない。

## 4. クラス別信頼度校正・未知音・音響的手がかり
- **Top-1 信頼度 ECE**（ESC clean test 800）: 生 .1311 → 温度スケーリング（T=.6101, val clean で fit）後 **.0434**。
- **クラス別温度スケーリング**（混合 test のクラス別クリップ確率、val混合で fit）: ECE .0378 → **.0191**、温度範囲 [.375, 1.16]。default 閾値での macro-F1 は .4368 のまま（確率校正であり閾値再校正は別）。
- **未知音保留 AUROC**: ESC既知（folds4-5 clean 800）vs FSD未知（eval 2,300、ESC 50クラスヘッドで採点）— max confidence **.6247**、負エントロピー .5652（既知平均信頼度 .759 vs 未知 .683）。**弱く、実用的な未知検出器には未達**。FSDクリップには ESC 類似音（speech等）が含まれるため完全な未知集合ではない限界もある。
- **音響的手がかりクラス**（FSD eval、per-class val閾値）: Laughter P .190/R .346/F1 .245、Speech P .274/R .347/F1 .306、Breathing P .346/R .429/F1 .383、Cough P .250/R .435/F1 .318、Screaming P .292/R .304/F1 .298。**Sigh / Gasp / Crying_and_sobbing / Whispering / Shout / Child_speech は recall 0**。これらは弱い音響的手がかりに過ぎず、**人間の内心（感情・意図）を断定する用途には使えない**。

## 5. 失敗・限界・教訓
- 初回の生徒学習はブランチ別損失にしておらず val macro-F1 .145 と崩壊（250出力一括 BCE で ESC 50クラスが FSD 200クラスに希釈）。損失を分岐別にして再学習し .461 まで回復。**マルチタスク損失の重み設計が重要**。
- 生徒の frame-level 蒸留は「教師のクリップ確率をソース活動フレームへ割当てる」代理であり、教師の真の frame-level 出力ではない。AST/CLAP は可変長フレーム教師に向かないため、真の frame-level 教師（スライディング窓推論やSED教師）が次の課題。
- 教師 ensemble の混合 Macro-F1 .689 は Stage7 から改善せず（同一レシピ再現のため）、目標 .75 にはクラス別校正・背景学習・大規模データでの教師改善が必要。
- FSD50K は CC0/CC-BY のみ5,576クリップ（公式dev/evalの約11%）に限定。200クラスには不足で、mAP も教師 .566 / 生徒 .236 と低い。
- クラス別キャリブレーションは ECE を半減以下に改善したが、未知検出・マクロF1の目標には直結しなかった。
- Android実機・TFLite/ONNX変換後の音響精度は Phase 8 の `ANDROID_MODEL_HANDOFF.md` を参照（Colab VM CPU のみ）。
