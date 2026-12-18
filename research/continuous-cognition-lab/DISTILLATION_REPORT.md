# DISTILLATION_REPORT — 選択的蒸留と軽量ゲート（Phase 7）

## 0. 結論
- L4上の教師 `Qwen3-VL-8B-Instruct` に、Tears of Steelの字幕76行＋GPU映像観測52＋日本語化音声観測8の**136項目**を採点させ、`speak_or_silent`（silent / gesture / short_comment / question / recall）等の教師ラベルを得た（136/136、`gpu/outputs/teacher_labels.jsonl`）。
- 純Javaで再現可能な**文字n-gramハッシュ256次元＋手作り特徴33次元＝289次元**のテキスト特徴から、「非silent反応を選ぶか」を5分割×5 seed（25 fold）で蒸留比較した。
- **ロジスティック回帰が Macro-F1 0.792±0.054 / Accuracy 0.797 / AUC 0.825 / 推論13.72 µs/サンプル（ホストCPU）/ 重みJSON 2,964 bytes** で、ルールベース（Macro-F1 0.359 / Accuracy 0.426）を大きく上回った。GBDT（0.786、271.7 KB）・MLP（0.789、319.3 KB）・決定木（0.725、5.2 KB）は同等以下のF1でサイズが大きい。**線形モデルを研究成果物として採用候補**とする。
- ただし n=136・1映画・代理教師ラベル・同一出典内CVであり、**Android製品投入の根拠には不十分**（研究用プロトタイプ）。人による自然さラベル、複数作品、実機での電池・遅延評価が必須。

## 1. 教師ラベル生成（L4実測）
| 項目 | 実測値 |
|---|---|
| モデル | `Qwen/Qwen3-VL-8B-Instruct`（Apache-2.0、bf16、テキストのみ） |
| 読込時間 | 53.8 s |
| 入力 | 136項目（字幕76、映像観測52、音声観測8） |
| 処理完了 | 136/136 |
| 生成時間 平均 / p95 | 2.44 s / 2.56 s per item |
| 出力速度 | 14.85 tok/s |
| ピークVRAM | 16,794.7 MB |
| ラベル分布 | short_comment 63、silent 58、question 10、recall 3、gesture 2（非silent 78/136＝57.4%） |
| importance | 平均55.6、範囲0〜90 |
| remember=true | 115/136（84.6%） |
- 教師プロンプト: 観測記録を提示し、`{"importance":0-100,"emotion":0-100,"speak_or_silent":"silent|gesture|short_comment|question|recall","remember":true|false}` のみをJSONで回答。
- 付随処理: Qwen2-Audioの生キャプション（中国語混在）8件を、同じQwen3-VLのテキスト生成で日本語へ翻訳・整形（`audio_obs_ja.jsonl`）。
- 教師ラベルの偏り: 字幕の非silent率84%に対し映像観測19%。`remember=true` 84.6%は過剰記憶バイアス。**教師出力を事実・正解としてそのまま使わない**。

## 2. 学生モデル比較（5-fold × 5 seed = 25 folds、n=136、正例78）
| モデル | Macro-F1 平均±標準偏差 | Accuracy | ROC-AUC | 推論 latency（ホストCPU/1件） | モデルサイズ |
|---|---:|---:|---:|---:|---:|
| ルールベース（キーワード・記号・数字） | 0.359 | 0.426 | — | 0.5 µs | 0 bytes |
| **ロジスティック回帰（C=0.5, balanced）** | **0.792 ± 0.054** | **0.797** | 0.825 | **13.72 µs** | **2,964 bytes（JSON重み）** |
| 決定木（max_depth=3, balanced） | 0.725 ± 0.070 | 0.732 | 0.717 | 10.37 µs | 5,159 bytes |
| GBDT（80木, depth=2, lr=0.05） | 0.786 ± 0.074 | 0.791 | **0.877** | 19.77 µs | 271,678 bytes |
| 軽量MLP（hidden=32, alpha=0.01） | 0.789 ± 0.063 | 0.796 | 0.821 | 16.79 µs | 319,301 bytes |
- 小型Transformerはn=136では過学習リスクが高く、純Java再現・軽量性の観点でも不利なため**未実行（研究候補外）**。
- INT8量子化は線形モデルが既に2,964 bytesのJSONで十分小さく、量子化の利得がほぼないため**未実施**（研究候補）。既存Perception LabのTFLite INT8（15.6 KB、ESC-50 CC-BY-NC由来・研究限定）は今回再利用していない。
- 25 foldの標準偏差は各fold予測のばらつき。同一映画内の分割なので外部妥当性は低い。

## 3. エクスポートした純Java再現可能モデル
- ファイル: `results/distilled_speak_gate_linear_weights.json`（2,964 bytes）
- 形式:
```json
{
  "model": "LogisticRegression",
  "feature_dim": 289,
  "hash_dim": 256,
  "lexicon": ["メモリ", "上書き", "完了", ... 25語],
  "coef": [289個の浮動小数],
  "intercept": 1個の浮動小数
}
```
- 特徴量（`scripts/run_distill_eval.py` の `featurize` と同一順序）:
  1. 256次元: 入力テキストの文字unigram＋隣接bigramそれぞれについて `MD5(UTF-8文字列)` の先頭8 hexを整数化し `% 256` のビンへカウント加算。全文字数で割る。
  2. 33次元: `[文字数/100, 「！」「!」数, 「？」「?」数, 数字列の個数, kind==visual, kind==audio, kind==subtitle, pos_ms/1000/734, LEXICON25語の出現回数]`。
- 推論（Java疑似コード）:
```java
double z = intercept;
for (int i = 0; i < 289; i++) z += coef[i] * f[i];
boolean react = z >= 0.0; // sigmoid(z) >= 0.5
```
- Androidでは `java.security.MessageDigest("MD5")` でハッシュ再現可能だが、次回はMD5依存を避け、単純な多項式ハッシュへ置換して重みを再学習するのが望ましい（研究候補）。
- 教師由来出力のみを使用し、DeepSeek API出力・有料API出力は蒸留に使っていない。教師モデルはApache-2.0で蒸留禁止条項なし（`LICENSE_AUDIT.md`）。

## 4. 失敗・限界・採用判定
| 項目 | 判定 |
|---|---|
| 線形ゲート（2.9KB、教師非silent予測） | **研究候補（有望）**。ただしToS 136項目・代理教師ラベルのみ。Android採用は追加データ・実機検証後 |
| GBDT / MLP | 性能は線形と同等、サイズ約100倍。**採用非推奨（現時点）** |
| 決定木 | 小さいがF1 0.725で線形に劣る。**採用非推奨** |
| 小型Transformer | 未実行（データ不足・過学習リスク） |
| 教師の `remember` ラベル | 84.6%がtrueで過剰。そのまま使用**非推奨** |
| 教師の音声キャプション | 言語混在・文脈誤認あり。日本語化しても**事実として保存しない** |
| 既存蒸留TFLite（Perception Lab） | ESC-50 CC-BY-NC・単一ゲーム学習のため**製品採用不可（研究限定）**を維持 |

## 5. Androidへの引き継ぎ
- 使うなら「字幕・観測テキストから非言語反応/発話候補を出す補助ゲート」として、既存の `AutonomyEngine` 判断を置き換えずに併用する。重要イベントの最終判断・API呼び出し・記憶保存は既存のルール・同意・予算・型分離を主とする。
- 実機ではモデルファイル読み込み・特徴抽出（日本語1文あたり数百文字）・推論を含めた latency/RAM を計測する。本研究の13.72 µsはホストPythonの行列演算のみで、Android実機値ではない。
- 学習・評価コードと重みJSONは `scripts/run_distill_eval.py`, `results/distill_eval.json`, `results/distilled_speak_gate_linear_weights.json` に保存済み。
