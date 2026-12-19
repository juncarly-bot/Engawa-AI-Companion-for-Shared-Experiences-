# Stage 9 教師モデル比較・知識蒸留レポート（TEACHER_DISTILLATION_REPORT）

- 区分: 教師出力・埋め込みはモデル出力/特徴量であり、人手GTではない。評価クリップ/混合物は制御注入または合成。ライセンスは `LICENSE_AUDIT.md` 参照。
- 生データ: `results/phase2/teachers_visual_s9.json`、`results/phase4/audio_s9.json`、`results/phase7/teacher_events_s9_summary.json`、`results/phase3/visual_s9_results.json`。

## 1. 視覚・動画教師の比較（Stage 9 制御サブセット: Sintel, S9 randomized style, 102クリップ=重要48/良性54）
### 1.1 埋め込み変化教師（val 68クリップで閾値調整、test 102クリップ）
| 教師 | 次元 | test Recall | test Precision | benign trigger | clip AUROC（important vs benign） | メモ |
|---|---:|---:|---:|---:|---:|---|
| CLIP ViT-B/32（MIT/重み要確認） | 768 | 1.000 | .4706 | 1.000 | .3638 | 変化量は良性の動きにも大きく反応 |
| SigLIP-base（Apache-2.0） | 768 | 1.000 | .4706 | 1.000 | .1717 | 同上 |
| DINOv2-small（Apache-2.0） | 384 | 1.000 | .4706 | 1.000 | .2334 | 同上 |
| VideoMAE-base（CC-BY-NC-4.0、2区間） | — | .7709 | .4405 | .870 | .4093 | 同上 |
- いずれも val F1 .64 で閾値が低く設定され、良性クリップをほぼ全件発火。**汎用埋め込みの「変化量」はUIイベントの重要度と結びつかず、教師としても検出器としても不適**。ただし DINOv2 は陰性フレームの軟蒸留教師として別途試した（§3）。
- サイズ/速度の目安: 埋め込み計算は L4 で CLIP/SigLIP 約20秒（val+test 4,080フレーム）、DINOv2-small 9.4秒、VideoMAE 19.5秒。端末非搭載。

### 1.2 生成 VLM 教師（51クリップ=重要24/良性27、4フレーム/クリップ、JSON出力指示）
| モデル（ライセンス） | JSON valid | Detection acc | 重要 Recall | 良性 Specificity | イベント種別 acc | 説明 keyword proxy | 確信度平均 / Brier | 平均レイテンシ | ロード時間 / VRAM |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| **Qwen3-VL-4B-Instruct**（Apache-2.0, 4.44B） | .9804 | **.9020** | .7917 | **1.000** | .375 | .9216 | .9516 / .0926 | 2.744 s（p95 3.025） | 34.4s / 9.01GB |
| Qwen3-VL-2B-Instruct（Apache-2.0, 2.13B） | .9216 | .4706 | 1.000 | **.000** | .4583 | .5686 | .9500 / .4790 | 2.406 s（p95 2.717） | 22.1s / 9.01GB |
| Qwen2.5-VL-3B-Instruct（qwen-research） | — | — | — | — | — | — | — | — | **CUDA OOM（21.94GB/22.03GiB）で失敗** |
- **Qwen3-VL-4B は検出・棄却（良性Specificity 1.0）に強い**が、8種のイベント型分類は .375 と弱い（通知/ポップアップ/字幕/HUDの細分類は苦手）。説明キーワード proxy は .92 だが短い説明文の自動proxy。
- **Qwen3-VL-2B は良性も全て important と判定**（Specificity 0.0）し、ゲート/選別には使えない。小型化には別途微調整が必要。
- Qwen2.5-VL-3B は研究限定ライセンスでもあり、連続ロードで OOM。再起動+単独ロードで再試行可能だが優先度を下げ未完了（失敗として記録）。
- 51クリップの小標本であり、信頼区間は広い（§Phase 2 JSON の accuracy は参考値）。教師の説明・因果・不確実性の正しさは別途の人手検証が必要。

## 2. 音響教師の比較（ESC-50 seed607 テスト混合物285、FSD50K eval 2,300）
| 教師ヘッド | ESC clean top1 | ESC mix default macro-F1 / mAP | ESC mix val閾値 macro-F1 | FSD eval default macro-F1 / mAP |
|---|---:|---:|---:|---:|
| AST（BSD-3-Clause, 86.6M） | .9250 | .5034 / .7108 | .6320 | .0463 / .2603 |
| CLAP（Apache-2.0） | .9450 | .4970 / .6459 | .5833 | .1831 / .4681 |
| AST+CLAP ensemble | **.9537** | .5068 / .7251 | **.6471**（閾値 .225） | .0797（default）/ mAP **.4717** |
- 教師は Stage 8 の再現実装（埋め込み: AST 768次元, CLAP 512次元; MLPヘッド 256 hidden, 40 epoch）。Stage 8 の集計値（ensemble clean .9587/mix val .6890）と近いが、クラス順/評価分割/ヘッド再学習の差異で完全一致しない（Stage 9 内部で同一条件に揃えた比較）。
- AST/CLAP 教師は個人の内心断定には使わず（弱い音響手がかり）、イベント検出・ラベル蒸留用の教師候補。FSD の default 閾値は低く、クラス順位（mAP）は良いが macro-F1 は低い。
- 教師埋め込みキャッシュは `content/s9_work/audio_s9/emb_*.npz`（VMのみ）。Stage 9 生徒は AST+CLAP ensemble のフレーム単位 soft 出力を蒸留に使用。

## 3. 知識蒸留の結果（能力別部分蒸留）
### 3.1 視覚: S9-CNN-v2（482,329 params, 7ch 90×160, 領域プーリング）と部分蒸留
| モデル | Sintel S8互換 R / P | Sintel S9スタイル R / P | hard R / P | 良性 trigger（S9） | 備考 |
|---|---|---|---|---|---|
| S9-CNN base（8 epoch, 合成データのみ） | 1.000 / **.9412** | **.9583 / .9684** | .8958 / 1.000 | .0278 | 最終採用 |
| S9-CNN + DINOv2-small 部分蒸留（陰性フレーム軟目標） | 1.000 / .9057 | .9583 / .9684 | .8854 / 1.000 | .0278 | **S8スタイル precision・良性 trigger が悪化（.0926）** |
| S9-CNN + hard-negative mining | 1.000 / .9412 | .9271 / .9674 | .8854 / 1.000 | .0278 | recall 低下 |
| S9-MobileNet（ImageNet事前学習, 1.52M） | .9792 / .9691 | .9688 / .9588 | .9792 / 1.000 | .0370 | hard/R@3 良好だが3.15倍パラメータ |
| 参考: S8-CNN 凍結 | 1.000 / .5783 | .4792 / .4144 | .4792 / .3898 | .6019 | Stage 8 モデルのゼロショット |
| 参考: S8-HGB8 凍結（S8スタイルのみ） | .5312 / .7612 | — | — | — | 200特徴、45ms/frame |
- **部分蒸留は有効でなかった**: DINOv2 の陰性フレーム変化スコアを軟目標にすると、学習済み CNN は良性の自然変化に敏感になり precision/良性 trigger が悪化。教師全体の蒸留ではなく、少量の能力別蒸留（変化検出の補助）はこの設計では効果なし。
- **有効だったもの**: ランダムスタイル・多解像度・圧縮/ぼかし/暗所/ノイズ拡張の合成データによる小型CNNの直接学習（S9-CNN）。約482k paramsで Stage 8 HGB8 の 45ms/frame → 3.3ms/frame、S9スタイル recall .958、S8互換 precision .94。
- ドメイン転移（night/hgf 238クリップ、S8スタイル注入）: S9-CNN R 1.0 / P .9106 / benign .0873、S9-CNN-HN R 1.0 / P .9655 / benign .0317、S9-MobileNet R .9911 / P .9823 / benign .0159。**新しい映画への汎化は良好**。
- 実ゲームUI OCR-proxy（13動画1,050フレーム）: S9-CNN AUROC .5194、S9-CNN-Distill .5556、S9-MobileNet .5342、S8-CNN .6674、frame-diff .7074。**合成オーバーレイ学習は実ゲームUIに転移しなかった**（蒸留の有無に関わらず）。

### 3.2 音響: Conformer-lite 多タスク生徒（597,706 params, 250出力）の改善レシピ
- Stage 9 レシピ: 8,000 steps, batch16, lr 2e-3 cosine, mixup p=.30, FSD背景混合 p=.35, SpecAugment + noise p=.30, AST+CLAPフレームsoft蒸留（ESC/FSD重み .7/.4）。教師ヘッドは ESC/FSD で再学習。
- 結果（テスト）: ESC clean top1 **.6913**（Stage 8 .6275）、ESC mix default .4253（.4368）、mix global-val-thr **.4595**（.4405）、per-class .4507（.4368）、FSD test default .1328/.1371 macro-F1・mAP **.2552**（.2356）、test_val macro .2057（.1934）、FSD mix_val .1091（.1211）。
- イベント: precision **.3511**（Stage 8 .3962）、recall .5222（.5000）、onset **.454s**（.471s）、false alarms 25.56/min（20.08/min）。**clean/校正/未知音/onset/mAP は改善したが、イベント precision と誤発火は悪化**。
- 校正: Top-1 ECE .0681→.0323（温度 .7302）、テスト mix clip ECE .0365→.0148（クラス別温度）。未知音 AUROC max confidence .6495 / neg entropy .5811 / prototype cosine .6996（Stage 8 .6247）。
- **教訓**: 教師 soft label + mixup/背景混合は表現・校正・マップを改善するが、val の clip macro-F1 目的で選んだ全体閾値 .325 はイベント precision を悪化させた。イベント検出にはクラス別閾値・ヒステリシス・最小継続時間・背景モデリングの追加が必要。Stage 9 統合では閾値 .325 で音響イベントが過剰発生した。

## 4. 大規模教師による構造化イベント生成（Phase 7）
- Stage 8 教師イベント（Qwen3-VL-4B, 6動画31チャンク, 字幕あり・5分チャンク最大8イベント）: 171イベント、schema 1.0、grounding proxy .275、observed 165/inferred 6（`baseline_stage8/teacher_events_all.jsonl`）。
- **Stage 9 新規教師イベント**（Qwen3-VL-4B fp16, **フレームのみ・字幕なし**、Sintel 15min 3チャンク + Night 60min 12チャンク、5分毎最大8イベント、max_new_tokens 650）: **80イベント**（Sintel 18: scene 9/state_change 3/action 2/dialogue 2/person 2、Night 62: person 30/scene 22/action 6/dialogue 1/relation 1/state_change 2）、schema_ok 80/80、全 observed、`elapsed 461.9s`、VRAM peak 23.29GB。**15チャンク中3（Sintel 全3）が new_tokens=650 の truncation で、不完全JSON配列から正規表現救済したイベントを含む**。因果/foreshadow/prediction/audio_event は 0 件（フレームのみ教師の限界）。`results/phase7/teacher_events_s9.jsonl` / `teacher_events_s9_summary.json` 参照。教師出力は人手検証前の仮ラベルであり、蒸留ラベルとして無条件使用しない。
- 教師の因果・伏線・予測ラベルは自動検証GTが存在せず、件数とスキーマのみ報告する（§`FAILURE_ANALYSIS.md`）。

## 5. 採否結論
- **採用（教師・研究限定）**: Qwen3-VL-4B（構造化イベント生成・VLM検出比較）、AST/CLAP 教師（音響蒸留）。
- **採用（生徒）**: S9-CNN 482k（視覚本命、Android候補）、S9-Conformer-lite 597k（音響、ただし閾値校正・イベント精度改善が条件）、S9-MobileNet（精度重視の比較候補、サイズ3.15倍）。
- **不採用**: 埋め込み変化教師（CLIP/SigLIP/DINOv2/VideoMAE）の単独検出、DINOv2 軟蒸留、hard-negative mining 重み付け、Qwen3-VL-2B 単独、学習型イベント選択（Phase 6）。
- **条件付き/未完了**: Qwen2.5-VL-3B（OOM で比較未完了、qwen-research ライセンス）、VideoMAE（NC 研究限定）。
