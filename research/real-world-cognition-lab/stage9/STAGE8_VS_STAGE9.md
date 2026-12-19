# Stage 8 vs Stage 9 定量比較（STAGE8_VS_STAGE9）

- Stage 8: `research/active-perception-stage8` 最終 `7b54684`（T4 16GB、主に Stage 8 最終レポート/CSV/JSON）。Stage 9: `research/stage9-integrated-perception`（L4 23GB、本ブランチ）。
- 比較原則: 同じ評価セット/同じ条件の数値を優先。条件が異なる場合は注記。**合成制御イベント・合成混合物・OCR proxy は人手GTではない**。教師イベントはモデル出力。

## 1. 視覚（重要イベント検出）
| 項目 | Stage 8 | Stage 9 | 判定 |
|---|---|---|---|
| 制御ベンチ（NEW5拡張、S8互換スタイル） | S8-CNN macro recall **.9889 / precision .9036**、R@3 .7778、良性 .0938 | S9-CNN（S8互換 Sintel 204クリップ）R **1.000 / P .9412**、R@3 .7708、良性 .0555 | 条件・被験体が一部異なる（新規映画 Sintel、held-out split）。Stage 9 は R/P 同水準～P 高 |
| S9 ランダムスタイル（scale/font/colour/position/opacity） | S8-CNN 凍結: R .4792 / P .4144 / 良性 .6019 | S9-CNN: **R .9583 / P .9684** / 良性 .0278 | **Stage 9 が大幅改善**（+47.9pt R、良性 −57.4pt） |
| hard corruption（JPEG/blur/dark/noise/low-res） | S8-CNN 凍結: R .4792 / P .3898 / 良性 .6667 | S9-CNN: **R .8958 / P 1.000** / R@3 .6041 | **Stage 9 が大幅改善**（ただし R@3 は低い） |
| ドメイン転移（Night/HGF、S8スタイル注入238クリップ） | S8-CNN: R .9911 / P .6727 / 良性 .4286 | S9-CNN: **R 1.000 / P .9106 / 良性 .0873**、S9-MobileNet R .9911/P .9823 | **Stage 9 が改善**（新規映画・同スタイル） |
| 実ゲームUI OCR-proxy（13動画 1,050フレーム、人手GTなし） | HGB8 AUROC .5838/AP .7167、S8-CNN AUROC .6674/AP .787、frame-diff .7074/AP .7957 | S9-CNN AUROC **.5194**、S9-CNN-HN .5090、S9-MobileNet .5342、S9-CNN-Distill .5556 | **Stage 9 は転移失敗**（S8-CNN・単純差分に劣る） |
| モデル規模/速度（参考） | S8-CNN 79,537 params / HGB8 200特徴45ms/frame（T4） | S9-CNN 482,329 params / 3.2–3.4ms/frame（L4統合実測）。S9-MobileNet 1.52M | 速度は GPU 差も含む。端末は未計測 |
| 部分蒸留 | 蒸留v2 TCN recall .5972（200特徴時系列） | DINOv2 軟蒸留は S8互換 precision .9057（base .9412）・良性 .0926（base .0555）と**悪化** | Stage 9 は蒸留不採用 |

## 2. 音響（ESC-50 / FSD50K）
| 項目 | Stage 8（Conformer-lite 597,706） | Stage 9（同アーキ、改善レシピ 8,000 steps） | 判定 |
|---|---|---|---|
| ESC clean top1 | .6275 | **.6913** | +6.4pt 改善 |
| ESC mix default macro-F1 | **.4368** | .4253 | やや低下 |
| ESC mix global-val-threshold macro-F1 | .4405 | **.4595** | +1.9pt 改善 |
| ESC events P / R / onset MAE | **.3962** / .5000 / .471s | .3511 / **.5222** / **.454s** | P 悪化、R・onset 改善 |
| 誤発火 / min | **20.08**（1.67/mix） | 25.56（2.13/mix） | **悪化** |
| FSD eval macro-F1 default / mAP | .1369 / .2356 | .1328 / **.2552** | mAP 改善 |
| FSD eval test_val macro-F1 / mAP | .1934 / .2356 | **.2057 / .2552** | 改善 |
| FSD mix val-thr macro-F1 | **.1211** | .1091 | 低下 |
| 校正 ECE top1（raw→cal）/ class（raw→cal） | .1311→.0434 / .0378→.0191 | **.0681→.0323 / .0365→.0148** | 改善 |
| 未知音 AUROC（max conf / prototype） | .6247 / — | **.6495 / .6996** | 改善（依然低い） |
| 教師 AST/CLAP/ens 再現 | clean .9187/.9463/.9587、mix F1 ens .6890 | clean .925/.945/.9537、mix val-thr ens .6471 | 同傾向（前処理差で完全一致せず） |
| Silero VAD | 未実施 | segment recall .025–.325（FSD speech+ESC bg）、背景誤検出 .2/min | 新規評価・低recall |

## 3. ASR・追跡・長編・Android
| 項目 | Stage 8 | Stage 9 | 判定 |
|---|---|---|---|
| ASR SenseVoice（FLEURS 64本/言語、SNR0） | ja .1066 / en .1291 / zh .1069（≥目標 .18達成） | **Stage 8 結果を再利用（新規ASR推論なし）**。台湾華語・自然会話・話者交代は未実施 | 変更なし（未実施項目を明記） |
| 追跡/ReID（MOT17 test11） | IDF1 .6241 / 再登場 .5625 / IDSW 62、clean ReID rank1 .7401 | **Stage 9 では再学習・再評価なし（Stage 8 を基準として固定）** | 変更なし |
| QA-520（Qwen3-VL-4B） | 2,410予測、frames32 .5692 / subs_only .4365 / frames32_subs .5635、question_only .3776（汚染 p=.0059） | **Stage 8 結果を再利用**（新規QA-520実行なし） | 変更なし |
| 教師構造化イベント | 171イベント（6動画31チャンク、字幕あり）、schema 1.0、grounding proxy .275 | **80イベント追加**（Sintel15min 18 + Night60min 62、frames-only、schema 80/80、3/15チャンク truncation） | 追加。grounding 低下（字幕なし）・因果/伏線ラベルなし |
| 長期叙事 QA（イベントDB） | 未実施 | 60s/15/30/60分窓: det what 1.0、order .333/.718/.727/.781、v4 what .99–1.0・棄却 1.0、未来漏洩 masked 0/60 vs leaky 60/60 | 新規（イベントDB検索の評価、人手GTではない） |
| Android 変換（量子化・parity・遅延） | CNN fp32 326,855B R1.0/P.90、dyn 101,317B .9375/.8947、static 114,970B .8958/.8421、audio fp32 2,425,977B ESC .4169、dyn 736,828B 54ms、static 815,969B .3998 | S9-CNN 482k・S9-MobileNet・S9音響生徒の ONNX FP32/FP16/dynINT8/staticINT8(QDQ) を変換・Colab VM CPU 計測（§`ANDROID_INTEGRATION_HANDOFF.md`） | 新モデルを変換。**実機は両Stageとも未検証** |
| ゲート/身体表現 | Phase 13 連携仕様・独立評価は既存（5f7cd87） | 独立合成2,500件で DISTILLED .8356 vs LEGACY .5616を再現。Stage 9 統合トレース写像では Phase13特徴欠損のため DISTILLED の important SPEAK **0.0**（機会損失1.0） | **条件付き**（SHADOW止まり、Phase13接続必須） |

## 4. 統合（15/30/60分、制御注入）
| 項目 | Stage 8（T4, offline） | Stage 9（L4, offline） |
|---|---|---|
| wall [s] | 168.4 / 310.8 / 552.4 | **46.3 / 83.2 / 145.1** |
| RTF | .1896 / .1727 / .1535 | **.0521 / .0462 / .0403** |
| 視覚 Recall | .2727 / .3750 / .4375 | **1.000 / 1.000 / 1.000** |
| 視覚 Precision（matched/total） | .080 / .120 / .1022 | **.6024 / .4062 / .5405** |
| 視覚 平均遅延 [s] | 3.67 / 3.28 / 2.33 | **0.36 / 0.46 / 0.45** |
| 視覚 strict onset R / P | 0/.208/.271 ; 0/.067/.035 | 1/1/.979 ; .133/.094/.123 |
| OCR Recall | 1.0/.875/1.0 | 1.0/.875/1.0 |
| 音響 Recall | 0/.25/.083 | 0/.167/.125 |
| 音響 window FA/min | 19.8/20.0/6.0 | **23.5/23.7/23.0（悪化）** |
| イベント総数 | 361/809/903 | **435/1,040/1,753** |
| v4 answerable / 棄却 | .417/.25/.417、.333/.5/.667 | .417/.167/.5、.333/.333/.333 |
| realtime（実時間計測） | wall 888/1800/3600s、drop 34/10/3、busy .15–.19 | **実時間計測なし**（離散イベントsim: sync drop .00113/0/0、async/adaptive 0、busy .04–.08） |
| 文脈圧縮（Compiled Context） | 未実施 | raw→compiled event reduction .73、dup reduction 1.0、token 約3.2–4.1倍減、retention .60（visual .986/OCR .958/audio .090）、QA .417/.167/.5、棄却 .50/.167/.333 |

## 5. 結論
- **Stage 9 の明確な前進**: 視覚イベント検出（recall 1.0、遅延 <0.5s、3.3ms/frame）、処理速度（3.6–3.8倍）、OCR 安定、音響 clean/校正/未知音/onset、重複削減（1.0）と文脈圧縮（3–4倍）、長期イベントDB検索、未来漏洩制御。
- **Stage 9 の未達・悪化**: 実ゲームUI転移（AUROC ~.52）、音響イベント precision/FA（25.6/min、統合23/min）、重要イベント保持率 .60、QA 棄却 .33、学習型融合/選択、DINOv2部分蒸留、VAD 低recall、Qwen2.5-VL OOM、ゲート DISTILLED の特徴欠損、Android実機未検証。
- **Stage 8 から継続する未達**: 追跡 IDF1/再登場/IDSW、音響イベント目標、長編字幕・音響の有意利得なし、教師イベント内容の人手検証なし、Android実機なし。Stage 9 は一部のみ再評価し、他は Stage 8 を基準として固定した。
