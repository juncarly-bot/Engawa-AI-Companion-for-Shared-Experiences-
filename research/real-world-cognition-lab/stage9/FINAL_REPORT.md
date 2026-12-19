# Stage 9 最終報告（FINAL_REPORT）
## Engawa Stage 9 — Integrated Perception, Temporal Cognition & Open-Source Knowledge Distillation

- 実施日: 2026-12-20 / ブランチ `research/stage9-integrated-perception`（起点 `origin/main` 4a61653、参照 Stage 8 最終 `7b54684`）
- 作業ディレクトリ: `research/real-world-cognition-lab/stage9/`。主要成果物は同ディレクトリ配下、`results/SHA256SUMS.txt` に全ファイル SHA256 を記録。
- 参照ブランチ（変更なし）: Stage 8 `7b54684`、Android統合仕様 `71f58df`、Phase 12 `b7cb0f6`、Phase 13 `7058105`、SpontaneousSpeechGate `38d4ad5`、Phase 13統合 `4e84057`、独立監査 `505e3eb`、speech gate 最終 `5f7cd87`（新規取得）。
- GPU: **Colab L4**（23,034 MiB VRAM / 12 vCPU / RAM 56.9GB / 252.9GB disk、Python 3.13、torch 2.14.1+cu130）。A100 要求は HTTP 503（容量不足）で L4 にフォールバック。当方レート 2.73 CU/hr、開始残高 **95.47 CU**、終了残高 **90.09 CU**（総消費 5.38 CU、追加上限65 CU・最低予備30 CU内）。GPUセッションは停止済み、`sessions` 空。
- 区分の原則: 実データ / 合成・制御注入イベント / 代理評価（OCR-proxy 等）/ 構築シミュレーション / 未検証・未実施を各節で明記。**教師モデル出力・合成注入・OCR proxy を人手GTとして扱わない**。有料API 0、Astra封印データ未使用、生メディアはリポジトリ非保存。

---

## 0. エグゼクティブサマリー
- **視覚（Phase 3）は大きく改善**: S9-CNN（482,329 params, 7ch 90×160, 領域プーリング）は、実映画 Sintel の held-out 制御注入テスト（S9ランダムスタイル、12開始点×17種=204クリップ、重要96/良性108）で **macro Recall .9583 [.898,.984] / Precision .9684 [.911,.989] / recall@3 .7291 / 良性trigger .0278**。Stage 8 S8-CNN 凍結は同テストで R .4792 / P .4144 / 良性 .602。hard corruption（JPEG/blur/dark/noise/lowres）でも R .8958 / P 1.000。Night/HGF の新規映画注入（S8スタイル238クリップ）でも R 1.000 / P .9106。一方、**実ゲームUI OCR-proxy（13動画1,050フレーム、人手GTなし）では AUROC .5194–.5556 と転移失敗**（frame-diff .7074、S8-CNN .6674 に劣る）。DINOv2 部分蒸留と hard-negative mining は改善せず（precision/良性 trigger 悪化）。
- **音響（Phase 4）は部分的改善とイベント検出の悪化**: Conformer-lite（597,706 params, 8,000 steps, mixup .30, FSD背景混合 .35, AST+CLAP 軟蒸留）で ESC clean top1 **.6913**（Stage 8 .6275）、mix global-threshold macro-F1 **.4595**（.4405）、FSD eval mAP **.2552**（.2356）、ECE top1 **.0681→.0323**（class .0365→.0148）、未知音 AUROC **.6495**（prototype .6996）。しかし **イベント precision .3511（Stage 8 .3962）、誤発火 25.56/min（20.08）** で悪化し、統合パイプラインでは閾値 .325 により window false alarms **23.5/min**・音響イベント 233/439/900 を生んだ。目標（macro-F1≥.75 / P≥.70 / R≥.65 / FA≤1/min / onset≤.40s）は未達。Silero VAD は構築混合物で segment recall .025–.325 と低かった。
- **教師比較（Phase 2）**: 埋め込み変化（CLIP/SigLIP/DINOv2/VideoMAE）は重要 vs 良性の AUROC .17–.41 と識別不能（良性の動きの方が変化大）。Qwen3-VL-4B は 51クリップで detection acc .902 / important recall .792 / benign specificity 1.0 / type acc .375 / latency 2.74s / VRAM 9.01GB。Qwen3-VL-2B は benign specificity 0.0（全件 important 判定）。Qwen2.5-VL-3B は CUDA OOM で比較未完了。
- **統合（Phase 9→10）**: L4 offline で 15/30/60分を完走（wall 46.3/83.2/145.1s、38.4/43.3/49.6 fps、RTF .052/.046/.040、Stage 8 比 3.6–3.8倍高速）。視覚注入 recall **1.000/1.000/1.000**（Stage 8 .27–.44）、平均検出遅延 **0.36/0.46/0.45s**（2.3–3.7s）、visual stage **3.2–3.4ms/frame**（45ms）。OCR 字幕 recall 1.0/.875/1.0。一方、視覚 precision（matched/total）は .60/.41/.54、strict onset precision .13/.09/.12、総イベント数 435/1,040/1,753 と過多。v4 answerable 正答 .417/.167/.500、棄却 .333/.333/.333。
- **融合・Context Compiler（Phase 6）**: Compiled Context は重複削減率 **1.00**（目標 .70 達成）、イベント削減 .73、推定文脈トークンを約 3.2–4.1 倍削減（18,491/47,739/77,551 → 5,753/11,651/20,238）。視覚保持 .986・OCR字幕保持 .958 だが **音響保持 .090 のため重要イベント保持率は平均 .608（目標 .90 未達）**。v4 QA は answerable を維持したが正答 .3611・棄却 .3333 で目標未達。学習型ロジスティック選択は 15分データで過学習し不採用。単純矛盾ルールは自然の重複音響ラベルを 100% 競合と誤判定し使用不可。
- **非同期スケジューラ（Phase 5、シミュレーション）**: 実測レイテンシに基づく離散イベント sim で sync_fixed2 は 15分のみ drop 0.113%（目標0.1%を僅かに超過）、async_bounded と adaptive_event_driven は全タイムライン 0.0%。**シミュレーションであり Android 実機・実時間計測ではない**。
- **長期叙事（Phase 7）**: Qwen3-VL-4B frames-only で Sintel 15min 18 + Night 60min 62 = **80イベント追加**（schema 80/80、15チャンク中3で truncation）。イベントDB評価（既存171+新規80）で det reasoner の時刻検索 1.0・時系列順序 .333（60s 窓）→ .781（60min 窓）、v4 時刻検索 .99–1.0・棄却 1.0、未来情報マスク 0/60 回答 vs leaky 対照 60/60 回答。**これはイベントDB検索の評価であり映像理解・因果推論の証明ではない**。
- **自発発話ゲート（Phase 8）**: 独立合成 2,500件の再現で DISTILLED accuracy **.8356** / macro-F1 .8325 / unsafe SPEAK 0.0（LEGACY .5616/.4888）。しかし Stage 9 統合トレース写像では Phase 13 認知特徴・user_speaking・scene_transition が欠損（0固定）のため DISTILLED は important フレーム SPEAK 率 **0.0**（API 削減1.0＝全抑制、機会損失1.0）。**DISTILLED は Phase13 接続まで有効化不可**、LEGACY デフォルト＋SHADOW 記録を推奨。
- **Android proxy（Phase 9）**: S9-CNN FP32 ONNX 1,943,040B, CPU 0.82ms/frame, subset F1 .9895/AUROC .9938。static INT8 533,908B/0.97ms/F1 .9792（候補）、dynamic INT8 524,781B は 6.8ms と遅く parity .192。MobileNet FP32 6.09MB/0.93ms だが量子化で recall 崩壊。**音響生徒は FP32 2.43MB/3.96ms のみ採用（dyn/static INT8 は出力破綻）**。**Android 実機・APK・NNAPI/XNNPACK は未検証**。
- **最終目標判定（`results/phase10/final_eval_s9.json`）**: 12目標中 **達成5（視覚Recall、視覚Precision、OCR字幕Recall、重複削減率、リアルタイム処理落ち〔sim〕）/ 部分1（音響 onset MAE）/ 未達6（音響 Recall・Precision・FA/min、重要イベント保持率、QA正答、QA棄却）**、参考1（hard Recall）。未達を明記する。

---

## 1. Phase 0 — Stage 8 再監査・HGB8 完全精度化
- Stage 8 最終 `7b54684` の成果物・重みを参照。`research/.../stage8` の SHA256SUMS 184エントリは前段で検証済み。Stage 9 では `baseline_stage8/` に主要 JSON/CSV/教師イベントをコピーして基準固定。
- **HGB8 fixture の再検証**: Stage 8 `visual_fixture.json` は入力 X8 を小数5桁丸めで保存しており、再ロード HGB8 の期待値差 **0.0296**（閾値1e-4で fail）。L4 で Sintel 映画から同じ 8 クリップ（start=792、8重要イベント）を完全精度で再計算すると、特徴量が丸め fixture と最大 **0.0030** ずれ、HGB8 出力差は **0.0544**。**Stage 8 記録値は L4 のフレームデコード/torch 実行系でビット再現できない**（重み破損ではない）。
- **canonical full-precision fixture 構築**: 生 uint8 フレーム `(8,24,90,160,3)` + 完全精度 float32 特徴量 `(8,24,200)` + 期待 HGB8 出力 `(8,24)` を保存（`fixtures/s9_visual_fixture_full.npz`, 4,094,017B）。再ロード・再計算差 **0.0**（`results/phase0/phase0_fullfixture_verification.json`, reload_pass true）。これでプラットフォーム差に依存しない検証が可能になった。

## 2. Phase 1 — オープンソース技術調査（`OSS_TECHNOLOGY_SURVEY.md`）
- 視覚: DINOv2 (Apache-2.0), CLIP (コードMIT/重み要確認), SigLIP (Apache-2.0), MobileNetV3 (BSD-3/ImageNet), MobileViT (ライセンス確認要), EfficientNet, YOLO11 (AGPL-3.0), RT-DETR/YOLOX (Apache-2.0)。
- 動画/VLM: Qwen3-VL-4B/2B (Apache-2.0), Qwen2.5-VL-3B (qwen-research=研究限定), VideoMAE/TimeSformer (重み CC-BY-NC-4.0)。
- 追跡: ByteTrack/BoT-SORT (MIT) は設計参考、Stage 8 clean ReID を継承。OCR: Tesseract (Apache-2.0) 継続、PaddleOCR/RapidOCR (Apache-2.0) は Android handoff 候補、ML Kit はプロプライエタリで比較外。
- 音響: AST (BSD-3), CLAP (Apache-2.0), YAMNet (Apache-2.0), PANNs (MIT)/BEATs (MITコード) は導入優先度低、Silero VAD (MIT)。ASR: SenseVoiceSmall (コードMIT/重み model-license 要確認), Whisper (MIT), sherpa-onnx (Apache-2.0)。
- コンパニオン/推論: Project AIRI (MIT) は設計参考のみ。ONNX Runtime (MIT), LiteRT (Apache-2.0), ncnn (BSD-3)。
- 選抜方針: 教師は Qwen3-VL-4B + AST/CLAP (+比較で CLIP/SigLIP/DINOv2/VideoMAE/Qwen3-VL-2B)。生徒は映画+合成オーバーレイの軽量CNN＋改良Conformer。直接利用は Tesseract、Silero VAD、SenseVoice、ONNX Runtime/LiteRT。重み・コード・データのライセンスを `LICENSE_AUDIT.md` に分離記録。

## 3. Phase 2 — 大規模教師モデル比較（`TEACHER_DISTILLATION_REPORT.md`）
- **視覚埋め込み変化教師**（Sintel 102クリップ val68調整）: CLIP ViT-B/32・SigLIP-base・DINOv2-small・VideoMAE-base は recall 1.0/1.0/1.0/.771 だが benign trigger 1.0/1.0/1.0/.870、clip AUROC（important vs benign） .364/.172/.233/.409。**変化量は重要度と無関係**。
- **VLM 教師**（51クリップ、4フレーム、JSON出力）: Qwen3-VL-4B valid .9804 / detection acc **.902** / important recall .792 / benign specificity **1.0** / type acc .375 / 説明 proxy .922 / Brier .093 / latency 2.744s / VRAM 9.01GB。Qwen3-VL-2B valid .9216 / det acc .4706 / recall 1.0 / specificity **0.0** / type .458 / latency 2.406s。Qwen2.5-VL-3B はロード時 CUDA OOM（21.94/22.03GiB）で未完了。**4B はイベント検出・棄却の教師候補だが型分類は弱く、小標本**。
- **音響教師**（ESC mix 285, FSD eval 2,300）: AST/CLAP/ensemble の ESC clean top1 .925/.945/.9537、mix val-thr macro-F1 .632/.5833/.6471、FSD mAP .2603/.4681/.4717。ensemble が最良だが FSD default macro-F1 は .08 と低く閾値校正必須。
- **採否**: Qwen3-VL-4B・AST・CLAP は教師採用。埋め込み変化教師・Qwen3-VL-2B・DINOv2部分蒸留は不採用。VideoMAE/PANNs/BEATs は研究限定/導入コストで調査のみ。Qwen2.5-VL-3B は研究限定かつ OOM で未完了。

## 4. Phase 3 — 視覚認識の改善と部分蒸留
- データ: 実映画 2fps 160×90。train bbb/tos/ed 935クリップ（S8互換+S9ランダムスタイル、45%にJPEG/blur/dark/noise/downsample）、val spring/cosmos/spritefright/agent327 748クリップ、test Sintel 204×3（S8互換/S9スタイル/hard）、追加で Night/HGF 238クリップ（S8スタイル）と実ゲーム13動画1,050フレーム（Stage 8 OCR数値変化 proxy）。
- 比較モデル: 凍結 S8-CNN（80k params）/S8-HGB8（200特徴）、**S9-CNN-v2（482,329 params, 7ch: cur RGB+prev RGB+diff, 4段stride2 conv×2 + 2×3領域プーリング+max+avg, head 96）**、S9-CNN-HN（hard negative mining 4 epoch）、S9-MobileNet（ImageNet MobileNetV3-small 1,519,025 params, 4ch）、S9-CNN+DINOv2-small 部分蒸留（train陰性フレームに変化スコア軟目標）。
- 結果（テスト）:
| モデル | Sintel S8互換 R/P | Sintel S9 R/P | hard R/P | 良性 trigger(S9) | 備考 |
|---|---|---|---|---|---|
| S9-CNN | 1.000 / .9412 | **.9583 / .9684** | .8958 / 1.000 | .0278 | 最終採用 |
| S9-CNN-HN | 1.000 / .9412 | .9271 / .9674 | .8854 / 1.000 | .0278 | recall 低下 |
| S9-MobileNet | .9792 / .9691 | .9688 / .9588 | .9792 / 1.000 | .0370 | 1.52M params、hard 強い |
| S9-CNN-Distill | 1.000 / .9057 | .9583 / .9684 | .8854 / 1.000 | .0278 | S8互換 precision/良性悪化 |
| S8-CNN 凍結 | 1.000 / .5783 | .4792 / .4144 | .4792 / .3898 | .6019 | — |
| S8-HGB8 凍結（S8のみ） | .5312 / .7612 | — | — | — | 45ms/frame |
- ドメイン転移（Night/HGF 238クリップ S8スタイル）: S9-CNN R 1.000/P .9106/良性 .0873、HN R1.0/P .9655/良性 .0317、MobileNet R .9911/P .9823/良性 .0159、S8-CNN R .9911/P .6727/良性 .4286。
- 実ゲームUI OCR-proxy（AUROC）: frame-diff .7074 > S8-CNN .6674 > S8-HGB8 .5838 > S9-CNN-Distill .5556 > S9-MobileNet .5342 > S9-CNN .5194。**合成オーバーレイ学習は実ゲームUI UI変化へ転移しなかった**（S9-CNN は合成ベンチで高精度でも未知ドメインは偶然水準）。
- 部分蒸留の結論: DINOv2 陰性軟蒸留は精度・良性 trigger を悪化させ不採用。**能力別の有効な蒸留は得られず、S9-CNN の直接学習（多様な合成スタイル+corruption）が最も有効**。教師全体の丸ごと蒸留は行わず、Android向けには S9-CNN を本命とする。

## 5. Phase 4 — 音響認識の改善、ASR/VAD
- データ: ESC-50 folds1-2 train(800)/fold3 val(400)/folds4-5 test(800)、seed607 test mixtures 285（2源SNR -10..20 + 3源60）、seed608 val 300、seed909 train 2,000。FSD50K CC0/CC-BY 5,576（dev 3,276→val400/train2,876, eval 2,300, real mix 400）。すべて実録音ベースの合成混合物/多ラベル、連続実ストリームGTではない。
- 教師・生徒:
  - AST/CLAP embedding + MLP head（Stage 8 再現）→ 教師 ensemble（ESC clean .9537, mix val-thr .6471, FSD mAP .4717）。
  - 生徒 Conformer-lite 250出力（597,706 params）。Stage 9 レシピ: 8,000 steps, batch16, lr2e-3 cosine, SpecAugment, noise, **mixup p=.30**, **FSD背景混合 p=.35（-10〜-18dB）**, AST+CLAPフレームsoft蒸留（0.7 ESC, 0.4 FSD）+ hard labels。
  - 結果: ESC clean top1 **.6913**、mix default .4253 / mix global .4595 / per-class .4507、events precision **.3511** / recall **.5222** / onset **.454s** / FA **25.56/min**、FSD test default macro .1328 / mAP .2552 / val-thr macro .2057、mix val-thr .1091、ECE top1 .0681→.0323（T=.7302）/ class mix .0365→.0148、未知音 AUROC maxconf .6495 / entropy .5811 / proto cosine .6996。CPU/GPU 推論 3.7ms/clip（L4）。
  - Stage 8 レシピ再計算（同一関数・同一分割）: mix default .4368 / global .4405 / events P .3962 / R .5000 / onset .471s / FSD mAP .2357 / test_val .1934。**clean・校正・未知音・onset・mAP は改善したが、mix default・イベント precision・FA は悪化**。
- **ASR**: Stage 8 の非重複 FLEURS 64本/言語（ja/en/zh）の SenseVoiceSmall 評価（SNR0 CER ja .1066 / en .1291 / zh .1069 ≤ .18、Whisper 比較）を基準として保持し、Stage 9 では新規 ASR 推論・台湾華語・自然会話・話者交代は実施せず（未実施を明記）。環境音経路分離は Stage 8 設計を継承（spectral-sub による音響 Top1 変化 17.5%）。
- **Silero VAD**（新規）: FSD50K speech + ESC-50 背景の構築混合物（各SNR 40本）で segment recall .025（SNR10）/.25（5）/.325（0）/.275（-5）、onset MAE .56–.82s、offset .61–1.52s、背景のみ 30本で 0.2 segments/min。**FSDの多様・短い発話と閾値0.5では会話区間検出として不十分**。

## 6. Phase 5 — 非同期待機・リアルタイム処理（シミュレーション）
- `scripts/s9_async_sim.py` が `results/integrated/detail_*_offline.json` の実測 stage レイテンシ標本（visual_s9 / ocr / asr / audio）をサービス時間として 2fps 到着キューを離散イベント sim。
- sync_fixed2（同期・Stage8方式）: 15min frame drop **0.00113（0.113%）**、max lag .635s、busy .0521。30/60min drop 0 / 0、busy .045/.039。
- async_bounded（OCR/ASR cap1, audio cap2, stale破棄, frame threadは視覚のみ）: 全タイムライン **drop 0.0**、max lag 0。busy .051/.045/.039。
- adaptive_event_driven（イベント時OCR追加優先）: drop 0.0、busy .082/.079/.068、queue drops 0。
- **シミュレーション限定**。S9 visual 3ms 化により同期でも大半は予算内だが、15分は OCR 遅延で 0.1% 目標を僅かに超過。Android CPU 実機では別評価が必要。Stage 8 の実時間実測（wall 888/1800/3600s、drop 34/10/3）とは条件が異なるため混同しない。

## 7. Phase 6 — 視聴覚融合・重要イベント選別・Context Compiler
- Stage 9 統合トレースの生検出候補（視覚2fpsフレーム毎、音響2.5秒毎、OCR、ASR）を入力に、confidence gate / ルール重複統合 / Gated Fusion / Temporal Attention / 学習ロジスティック / **Gated Context Compiler** を比較（`scripts/s9_fusion_compiler.py`, `results/phase6/fusion_compiler_s9.{json,csv}`）。
- raw: 689/1,705/2,852 イベント（18.5k/47.7k/77.6k tokens）。Compiled Context: **207/409/757** イベント、**event reduction .731**、**duplicate reduction 1.00**、tokens 5,753/11,651/20,238（約3.2–4.1倍減）、false alarm 6.89/4.93/6.67 per min。
- **重要イベント保持率（注入GT 194件）: .5769/.6071/.6161（pooled .6082 [.538,.674]）で目標 .90 未達**。内訳: visual .9861、OCR subtitle .9583、**audio .0903**（音響検出 recall の低さが支配的）。重複削減率 1.0 は目標 .70 達成。
- v4 QA（スクリプト18問×3タイムライン）: compiled answerable 正答 .4167/.1667/.500（pooled 13/36=.3611）、unanswerable 棄却 .50/.167/.333（pooled 6/18=.3333）。raw/gated も answerable は同値、棄却は gated .333/.333/.167。**圧縮は answerable を落とさなかったが、廃棄率・正答率とも目標未達**。キーワード採点は過大評価し得る（ASR中の "new" 等）。
- 手法別: rule_dedup/gated_fusion 保持 .577–.625、temporal_attention 保持 .339–.402、learned logistic（15min の正例7.0%、242クラスタで学習）は 30/60min で保持 .286/.214・OCR 0 と過学習で不採用。
- 矛盾: 構築矛盾80件はルール検出1.0だが、自然の重複高確信度音響ラベルを 100%（31/31、31/31、96/96 ペア）誤競合判定。**単純なクラス不一致ルールは使えない**。同一ソース追跡・再観察・保留設計が必要。
- 教訓: 視覚・OCR は選別で保持できるが、**音響イベントの検出不足と誤発火が全体のボトルネック**。イベント型（通知/HUD/字幕）の分類・訂正可能性・矛盾の源別追跡は未実装。

## 8. Phase 7 — 長時間の物語・因果理解
- **公開ベンチマーク**: Stage 8 の QA-520（LongVideoBench、212動画/520問、Qwen3-VL-4B fp16）予測 2,410件と VMME 45問（15動画）を基準として再利用（再実行せず）。frames32 .5692 / subs_only .4365 / frames32_subs .5635、question_only .3776 汚染（p=.0059）。Stage 9 で新規の長期動画ベンチは追加せず、代わりに構造化イベントDB上の時系列・物語評価と教師イベント追加を実施。
- **Stage 9 新規教師イベント**（Qwen3-VL-4B fp16, frames-only, 5分チャンク×最大8イベント, 字幕なし）: Sintel 15min 18イベント + Night 60min 62イベント = **80イベント**、schema 80/80、全て observed、type 内訳 scene 31 / person 32 / action 8 / dialogue 3 / state_change 5 / relation 1。**15チャンク中3（Sintel全3）が max_new_tokens 650 で truncation**。grounding proxy は字幕なしのため未計算、因果・伏線・予測・音声イベントは0件。
- **イベントDB叙事評価**（`scripts/s9_narrative_eval.py`, 既存171+新規80イベント、人手GTではない）:
  - 文脈窓 60s / 15min / 30min / 60min で、決定論的イベント reasoner の what_at_time は全窓 1.0（窓内イベントのみ）、temporal_order は 60s .333（n=3） / 15min .718（n=103） / 30min .727（n=117） / 60min .781（n=123）。abstain（存在しない質問）は全窓 1.0。
  - v4 predictor は時刻付きイベント文脈で what_at_time .99–1.0、abstain 1.0（temporal order は数値・引用要件のため v4 対象外）。
  - **未来漏洩防止**: 未来イベント質問60件を cutoff 時刻の available_ms マスク下で評価→ 60/60 棄却（回答0）。同じ質問を全イベント（leaky）で与えると 60/60 回答可能→**評価系は available_ms マスクが必須**。
- **限界**: 検索・時刻順序・棄却の評価であり、因果・伏線回収・人物関係・目的・期待外れの理解精度を測るGTは存在しない。Qwen3-VL-4B のframes-onlyイベントは字幕なし・truncation で内容検証不十分。**短期クリップ vs 15/30/60分の「理解精度」比較は、Stage 8 QA-520（長編）と本イベントDB評価（検索/順序）を分離して提示するに留まる**。

## 9. Phase 8 — 自発発話・身体表現統合
- `gate/`（commit 5f7cd87 の `spontaneous-speech-gate/`）を取得し、627パラメータの 3-way MLP（IGNORE/SILENT_EMBODIED/SPEAK）+ safety guard を NumPy で再現。22特徴の Stage 9 写像と実測/近似/欠損を `SPEECH_GATE_INTEGRATION.md` に明記。
- (A) 独立合成シナリオ2,500件: LEGACY acc .5616 / macro-F1 .4888 / unsafe SPEAK .034、DISTILLED raw/guarded **.8356 / .8325 / 0.0**。カテゴリ別 guarded: long_quiet .9278、unseen_scene .838、conflicting_emotion .756、foreshadow_payoff .800、game_comeback_win .723。
- (B) Stage 9 トレース写像シミュレーション（mock API、有料API 0）: Phase 13 認知特徴・`user_speaking`・`scene_transition` が欠損0固定のため、**DISTILLED は important フレーム SPEAK 率 0.000（3タイムラインとも）、API 削減率1.0＝全抑制、機会損失1.0**。LEGACY は important SPEAK 率 .106/.038/.023、API 2.905/1.433/.717 calls/min、誤検出視覚フレームの非IGNORE率 .954/.921/.894、Embodied 反応 .743/.867/.900 per min（事前フィルタで 242/794/1262 棄却）。DISTILLED の Embodied 反応は LEGACY よりやや多く（reduction −.09〜−.27）。
- 採否: ゲート数値モデル・guard・SHADOW/LEGACY・Embodied 事前フィルタは維持。**DISTILLED は Phase 13 認知層・VAD/ユーザー発話・scene_transition の実測接続と再評価まで無効（LEGACY デフォルト、SHADOW でログ）**。誤検出伝播は上流の知覚校正で抑える。

## 10. Phase 9 — 軽量化・Android 移植準備（`ANDROID_INTEGRATION_HANDOFF.md`）
- S9-CNN / S9-MobileNet / S9 音響生徒を ONNX FP32/FP16/dynINT8/staticINT8(QDQ, 実特徴校正) に変換し、Colab L4 VM CPU で計測。
  - **S9-CNN**: FP32 1,943,040B, 0.819ms/frame, parity .00106, subset (102クリップ) P1.0/R.9792/F1 .9895/AUROC .9938。static INT8 533,908B, 0.974ms, parity .139 (task F1 .9792/AUROC .9946) — 条件付き候補。dyn INT8 524,781B, **6.818ms**（遅い）, parity .192 — 不採用。FP16 989,318B 変換のみ。
  - **S9-MobileNet**: FP32 6.09MB, 0.930ms, P1.0/R.9167/AUROC .9996。dyn/static INT8 は recall .4167/.1042 と劣化 — 不採用。
  - **S9-Audio**: FP32 2,425,964B, 3.963ms/window, parity .0002 — **FP32 のみ採用**。dyn/static INT8 は parity .89 かつ subset top1/F1 0.0 に破綻 — 校正・export 再設計まで不採用。FP16 1,249,805B 変換のみ。
- 統合推定負荷: モデル合計 約4.4MB（S9-CNN+音響+gate）、S9-CNN 0.82ms/frame + 音響 3.96ms/2.5s。OCR/ASR（Tesseract 178–265ms/8s、SenseVoice 85ms/10s L4 GPU）が依然重い。Android 実機（Motorola edge 40）、APK、NNAPI/XNNPACK、発熱/RAM、Java パリティは未検証。フォールバック・重複排除・RuntimeBudget 配置案・ライセンス注意（音響は ESC-50 非商用）を handoff に記載。

## 11. Phase 10 — 最終統合評価と目標判定（`results/phase10/final_eval_s9.json`）
- 独立テスト/固定評価: 視覚は Sintel S9スタイル制御注入（204クリップ、重要96/良性108）、音響は ESC-50 seed607 混合285（630 GTイベント）、OCR/イベント保持/QA は3タイムライン注入、リアルタイムは実測レイテンシ sim。**すべて制御/合成GTまたはproxyであり、実ユーザー・実ゲーム・実機GTではない**。
| 目標 | 目標値 | Stage 9 実測 | 95%CI / n | 判定 |
|---|---|---:|---|---|
| 視覚重要イベント Recall | ≥.80 | **.9583** | [.8977,.9837] n=96 | **達成**（制御注入） |
| 視覚重要イベント Precision | ≥.75 | **.9684** | [.9112,.9892] n=95 | **達成**（制御注入） |
| 音響イベント Recall | ≥.65 | .5222 | [.4832,.5610] n=630 | **未達** |
| 音響イベント Precision | ≥.70 | .3511 | [.3212,.3822] n=937 | **未達** |
| 音響誤発火 | ≤1/min | 25.558 | n=285mix | **未達** |
| 音響 onset MAE | ≤.40s | .454 | n=630 | **部分達成** |
| OCR字幕 Recall | ≥.95 | **.9643** | [.8229,.9937] n=28 | **達成**（30分は.875） |
| 重要イベント保持率（compiled） | ≥.90 | .6082 | [.5381,.6742] n=194 | **未達**（audio .090律速） |
| 重複イベント削減率 | ≥.70 | **1.000** | n=3 | **達成** |
| 回答可能QA正答率 | ≥.70 | .3611 | [.2248,.5243] n=36 | **未達**（v4 keyword proxy） |
| 情報不足時回答保留率 | ≥.85 | .3333 | [.1628,.5625] n=18 | **未達** |
| リアルタイム処理落ち | <.1% | **0.0%**（async_bounded sim） | n=3 | **達成（シミュレーション）**。sync 15分は .113% |
- 参考: hard corruption 視覚 Recall .8958（目標外）、ゲームUI OCR-proxy AUROC .5194（担当モデル）、Qwen2.5-VL 比較 OOM、Silero VAD 低 recall、台湾華語ASR・自然会話・話者交代未実施、Android実機未検証。
- 不確実性: 標本数は視覚204クリップ（重要96）、音響285mix/630イベント、OCR 28、QA 36/18、保持194。CIは Wilson。合成・制御のため外部妥当性は限定的。

## 12. ライセンス・プライバシー・再現性
- 詳細 `LICENSE_AUDIT.md`。ESC-50 CC BY-NC 4.0（音響生徒研究限定）、VideoMAE/Qwen2.5-VL/TimeSformer は研究限定（Qwen2.5は未使用完了）、Qwen3-VL/DINOv2/SigLIP/CLAP/Silero/ONNX Runtime は Apache/MIT 等、AST BSD-3、SenseVoice/FunASR 重み model-license 要確認、Tesseract Apache-2.0。MOT17/YOLO は Stage 8 参照のみで Stage 9 新規学習なし。
- データプライバシー: 公開映画/公開音声/合成のみ、ユーザー実データなし、有料API送信0、ゲート評価は合成又は数値特徴写像。生メディア非保存（ゲーム評価用 1,050フレームの派生 npz のみ評価fixtureとして保存、出所は Stage 8 manifest）。
- 再現: `REPRODUCE.md`。全コード `gpu/`・`scripts/`、結果 `results/`、重み `weights/`、fixture `fixtures/`、テスト `tests/test_stage9_artifacts.py`。`scripts/verify_deliverables_stage9.py` で全ファイル SHA256 を `results/SHA256SUMS.txt` に生成・検証。
- GPU使用: `CU_USAGE.md`。A100 503→L4、終了残高 90.09 CU、消費 5.38 CU（うち当方 L4 約5.3 CU + 一時的に並行した他担当 CPU セッション分を含む残高差; 当方L4レート2.73/hr、他担当CPU 0.08/hrは停止せず）。予算上限65 CU・予備30 CUを大きく下回る消費。GPU不要のローカル作業中はセッション停止、終了時も停止済み（Active 0、sessions空）。

## 13. 結論と次の研究課題
- **達成・採用**: 制御注入条件下で S9-CNN が視覚イベント検出の Recall/Precision 目標を達成し、Stage 8 比で検出遅延 5–8倍改善・処理速度 3.6–3.8倍改善・イベント重複削減 1.0・文脈トークン 3–4倍削減を実現。OCR字幕 recall .964。音響は clean/校正/未知音/onset/mAP を改善。Context Compiler と未来漏洩マスク、イベントDB検索の基盤を構築。ゲート独立合成評価を再現し DISTILLED の高い potential と Phase13 接続必須を明確化。
- **未達・残課題（優先順）**:
  1. **音響イベント検出の実用化**: クラス別閾値・ヒステリシス・背景/BGM モデリング・on-device 向け軽量 SED・イベント precision/FA 校正。現行閾値 .325 は統合で 23/min の誤発火。
  2. **視覚の実ゲームUI・実配信画面への転移**: 合成オーバーレイ学習は実ゲーム OCR-proxy に転移せず（AUROC ~.52）。実画面 UI データ、ROI/OCR 統合、フレーム間差分ベースラインの再評価。
  3. **イベント重要度選別・型分類・矛盾/訂正・欠落耐性**: 視覚イベント型分類、音響-字幕-画面の源別矛盾検出、再観察・保留、モダリティ欠落耐性、学習型融合の再設計。
  4. **QA・棄却・長編物語理解**: v4 の keyword 依存から脱却し、固有名詞・時系列・因果・伏線の評価GT（人手検証）を整備。長編公開ベンチの新規評価と未来情報リーク防止の標準化。
  5. **SpontaneousSpeechGate**: Phase 13 認知層・VAD・scene_transition の実測接続、SHADOW 実ログ、誤検出伝播の抑制。
  6. **Android 実機**: Motorola edge 40 での NNAPI/XNNPACK ベンチ、発熱/RAM/電力、APK 統合、Java/ONNX パリティ、ESC-50 非依存音響モデル再学習、SenseVoice 重みライセンス確認。
  7. **数学・物理教材・中国語・英語字幕共同鑑賞・ASR/OCR/映像の矛盾訂正・長期記憶連携** は Stage 9 計画外/未実施であり次段階。
- **教訓**: 合成ベンチの高精度だけでは実ドメイン（ゲーム/実画面/連続音響）に転移しない。教師の「変化量」や小型VLMの汎化を過信せず、予測時間・VRAM・校正・タスク精度を実測セットで確認する。量子化はモデル更新ごとに再測定（今回 audio/ MobileNet で破綻）。GPUセッション停止・バックアップ・SHA256・段階的commit/pushを継続する。
