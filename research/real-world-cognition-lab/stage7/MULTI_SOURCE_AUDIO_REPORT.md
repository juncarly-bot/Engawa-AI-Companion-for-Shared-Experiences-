# Stage 7 多音源・音響イベントレポート（MULTI_SOURCE_AUDIO_REPORT）

実行: `gpu/s7_audio.py`（T4、学習170秒・教師埋め込み込み約17分）。結果: `results/audio_s7.json`。重み: `weights/s7_audio_conformer.pt`（2.32MB）, `weights/s7_audio_conformer_last.pt`, `weights/s7_audio_ast_head.pt`（0.84MB）, `weights/s7_audio_clap_head.pt`（0.58MB）。生音声は非コミット。**ESC-50由来の重み・教師はCC BY-NC 4.0・非商用研究限定**。

## 1. データ・分割（Stage6のprecision .186問題への対策）
- ESC-50 2,000本（50クラス、公式fold）。**学習=fold1-2（800実録音）**、**検証=fold3（400、Stage6学習に使用歴あり=開発用）**、**テスト=fold4-5（800実クリーン録音＋Stage6と同一seed607の人工混合285本）**。学習時の混合はfold1-2のみからオンザフライ生成（2,000混合を教師学習用に別途固定）。
- クリーン実録音と**人工混合物**（2音源SNR −10/−5/0/5/10/20dB、3音源60本、各音源のonset/duration/SNRを保持）を厳密に区別。**外部大規模音響データ（FSD50K/DESED/AudioSet/MUSAN等）は未使用**で、実学習クリップは800本（目標10,000クリップは未達）。教師（AST/CLAP）は公開AudioSet系事前学習モデルの凍結埋め込み。

## 2. 手法
- **教師1: AST**（`MIT/ast-finetuned-audioset-10-10-0.4593`、凍結768次元埋め込み）＋学習MLPヘッド（768→256→50、40エポック、fold1-2 clean800＋混合2000）。
- **教師2: CLAP**（`laion/clap-htsat-unfused`、凍結512次元）＋同型MLPヘッド。**アンサンブル**=AST/CLAP確率の等平均。閾値はfold3 valで校正（グローバル＋クラス別）。
- **フレーム単位生徒: Conformer-lite**（4段Conv 24/48/96/128→Linear128＋位置埋め込み→2層TransformerEncoder風ブロック（4ヘッド自己注意＋depthwise Conv＋GLU＋FFN）→50クラス、**571,906パラメータ**）。fold1-2オンザフライ混合（1/2/3音源）、SpecAugment（時間/周波数マスク）＋30%でガウス雑音SNR12-25dB、BCE pos_weight=2.0、4,200ステップbatch16・AdamW cosine・T4 170.3秒。
- **デコード校正（fold3 valのみで選択、テスト固定）**: 確率の移動平均smoothing∈{1,3,5}、hysteresis low∈{なし,.15,.25}、閾値∈{.2〜.7}のグリッドで「precision≥.70を満たす最大event F1、無ければ最大F1」を選択 → **smooth=3, hyst_low=.15, thr=.5**（val precision .451/recall .512/F1 .480）。クラス別閾値・Focal Loss・背景混合・複数教師frame蒸留は未実装（時間制約）。

## 3. 結果（ESC-50公式fold4-5、T4実測）
### 3.1 クリップレベル（マルチラベル50クラス、clean 800・人工混合285）
| モデル | パラメータ | clean top1 | clean macro-F1 | clean mAP | 混合 macro-F1（既定.5） | 混合 macro-F1（val校正） | 混合 mAP | 2音源target top1（−10/−5/0/5/10/20dB） |
|---|---:|---:|---:|---:|---:|---:|---:|---|
| AST＋MLPヘッド | backbone約86M＋head | .9187 | .8946 | .9667 | .6311 | .6677 | .7535 | .400/.400/.375/.675/.525/.800 |
| CLAP＋MLPヘッド | backbone約150M＋head | .9463 | .9257 | .9719 | .5519 | .6027 | .6678 | .314/.371/.300/.600/.725/.829 |
| **AST＋CLAPアンサンブル** | 2 backbone | **.9587** | .9236 | **.9810** | .6053 | **.6890** | **.7604** | .371/.400/.300/.700/.675/.857 |
| **Conformer-lite（生徒）** | **571,906**（2.32MB） | .6150 | .5821 | .6911 | .4703 | .4631（per-class .4641） | .5223 | .314/.257/.175/.400/.525/.400 |
- **目標「混合Macro-F1 ≥ .70」**: アンサンブルval校正 **.6890**（既定閾値.6053）で**わずかに未達**（-1.1pt）。Stage6のCLAP+MLP .5848から+10.4pt改善。SNR20 target top1 .857、SNR5 .70。**SNR0付近の重複帰属は.30のまま難しく**、低SNR(−10dB)も.37〜.40。
- 生徒Conformerは clean top1 **.615**（Stage6 CRNN v2 .5425→+7.3pt）、混合macro-F1 **.470**（.4147→+5.6pt）、混合mAP .522（.454→+6.8pt）。教師アンサンブルとの融合はvalで生徒重み0が最適となり不採用（教師教師の方が強い）。
### 3.2 イベントレベル（人工混合285本、630 GTイベント、IoU≥.1、最小2フレーム=80ms）
| デコード | 予測イベント | Hits | event Precision | event Recall | event F1 | 誤発火/混合物 | onset MAE [s] |
|---|---:|---:|---:|---:|---:|---:|---:|
| Conformer 既定（thr.4平滑なし） | 2,005 | 344 | .1716 | **.5460** | .2611 | 5.593 | .514 |
| **Conformer 校正（smooth3, hyst.15, thr.5）** | 730 | 326 | **.4466** | .5175 | **.4794** | **1.4175** | **.454** |
- **Stage6 CRNN v2（precision .1856 / recall .5429 / onset .465 / 誤発火5.19/混合）から、校正デコードでprecision .186→.447（2.4倍）、誤発火5.19→1.42/混合物へ大幅改善**。recallは.517（Stage6 .543からほぼ維持）、event F1 .261→.479。
- **目標（event precision ≥.70、recall ≥.65、onset MAE ≤.40s）は未達**（precision .447、recall .518、onset .454s）。precision-recall曲線は `audio_s7.json` の `student_conformer.event_pr_curve`（閾値.05〜.95の19点）に保存。閾値.05でrecall .875/precision .060、.95でprecision .293/recall .054。精度を上げるための全イベント無視は行っていない（全630 GTで評価）。
- 推論コスト: 単発 **3.444ms/5秒（T4）**、batch16 0.672ms/clip、**RTF 0.00013**、ピークVRAM 1,448MB（学習込み）。Stage6 CRNN v2 2.04msよりやや重いが軽量。
- 教師アンサンブルのload＋埋め込み抽出はAST 466s・CLAP 273s（HFダウンロード込み）。CLAP単独よりASTの混合macro-F1が高く（.631 vs .552）、アンサンブルが最良。

## 4. 限界・未実施
- 混合は**人工混合物**（fold4-5実録音同士）で、実同時収録の多音源GTではない。clean実録音での教師top1は高いが、混合での帰属（弱い音源の検出）は低い。
- 目標のprecision .70/recall .65/onset .40/mix macro-F1 .70は未達。Conformer生徒は教師と比べ性能差が大きく（clean .615 vs .959）、軽量ながら実用精度には追加学習・蒸留・複数教師frame蒸留・クラス別校正が必要。
- 未実施: BEATs・PANNs・YAMNet・大規模音響Transformerの比較、Conformerのより大規模学習、SpecAugment以外の拡張、frame-level教師蒸留、Focal Loss、背景音混合、decoder閾値のクラス別最適化・より細かいグリッド、FSD50K等の外部大規模学習、実ゲーム/映画音声でのテスト。
- Stage6のみ使用した波形CRNN等との完全同一土俵比較は、Stage6が2,000ステップCRNN v2のみのため限定的（Stage6の数値を参考値として併記）。
