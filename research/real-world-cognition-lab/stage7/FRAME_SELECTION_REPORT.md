# Stage 7 画面変化・フレーム選択レポート（FRAME_SELECTION_REPORT）

実行: `gpu/s7_frame.py`（T4/Colab、`frame_s7.json` 等）、JSON木エクスポート修正 `fix_frame_export.py`、蒸留MLP重み復元 `scripts/recover_frame_mlp_stage7.py`、Android軽量化・ONNX再エクスポート `gpu/s7_android.py`（結果統合 `scripts/apply_android_results_stage7.py`）。結果: `results/frame_s7.json`, `results/frame_hgb_stage6_features_56.json`, `results/frame_hgb_stage7_features_80.json`, `results/frame_fixture.json`, `results/frame_distill_data.npz`, `results/frame_films_meta.json`, `results/frame_mlp80_recovery.json`, `results/android_lightweight_s7.json`。軽量モデル: `weights/s7_frame_mlp80.pt`（復元重み）, `weights/s7_frame_mlp80.onnx`, `weights/s7_frame_mlp80_int8.onnx`, `weights/s7_frame_mlp80_pruned50.pt`, `weights/android/frame_mlp80_*`（Android変換は `DISTILLATION_REPORT.md` / `ANDROID_MODEL_HANDOFF.md`）。生動画は非コミット（Colab一時）。

## 1. 独立評価の設計（Stage6の循環評価を改善）
- **学習OLD映画3本（Stage6と同じ）**: Big Buck Bunny（596s, CC-BY-3.0）、Tears of Steel（734s, CC-BY-3.0）、Elephants Dream（654s, CC-BY-2.5）。合計 **33.07分**、2fps・160×90で3,969フレーム。参照カットはffmpeg `scene>0.25`（**機械支援proxy、人手GTでない**）: 122/119/83件。
- **新規独立NEW映画5本（Stage7で初使用、学習・閾値選択に不使用）**: Sintel（888s, CC-BY-3.0, 96カット参照）、Spring（464s, CC-BY-4.0, 37）、Cosmos Laundromat: First Cycle（731s, CC-BY-4.0, 51）、Sprite Fright（630s, CC-BY-4.0, 39）、Agent 327: Operation Barbershop（232s, CC-BY-4.0, 31）。合計 **49.07分**、5,888フレーム。ライセンスは `LICENSE_AUDIT.md`、出典は `frame_films_meta.json`。Stage6の「3本・同一ffmpeg参照」から、**未見5本への独立評価**に拡張。
- 参照が依然ffmpeg scene>0.25の機械proxyである点はStage6と同じ（**人手カットGTは取得できず未実施**）。したがって以下のF1は「人手カット正解」ではなく「ffmpeg参照への一致度」。特徴量にヒストグラム/SSIM/MAE等を含むため参照と同系シグナルの循環性は残る。
- **制御イベントGT（合成注入、正確なonsetラベル）**: NEW映画から自然カットのない12秒クリップ60本を抽出し、6種のイベントを合成注入: **重要イベント**=通知バナー表示（notification、5フレーム）/字幕変更（subtitle、以降保持）/HUD風HPバー変化（hud_change、6フレーム）、**非対象の単純画素変化**=パン・ズーム・スクロール（各7フレーム）。学習側はOLD映画の45クリップに同様に注入。合成オーバーレイ/幾何変換であり人手アノテーションではない。

## 2. モデル
| モデル | 特徴量 | 学習データ | 出力 |
|---|---|---|---|
| Stage6特徴HGB（再学習） | 56次元（14シグナル×[現在,max1,max2,diff]） | OLD映画3本のみ（fF1最適閾値 .070） | カット確率 |
| **Stage7特徴HGB** | 80次元（上記＋8構造シグナル×[現在,max1,diff]: changed_frac, top/bottom change, top/bottom edge change, corner change, pan_residual_ratio, flow_coherence） | OLD映画フレーム＋OLD合成クリップ（重要=陽性onset/良性=陰性、sample weight 3/2） | イベント確率（閾値 .28、OLD映画F1＋0.5×OLD合成recallで選択） |
| 蒸留MLP | 80次元→64→32→1（**7,297パラメータ**） | OLD映画＋OLD合成（HGB7ソフト確率＋ハードラベル、60エポック） | 蒸留確率（閾値 .38） |

## 3. 結果（新規独立NEW映画5本、フレーム単位・2fps）
| モデル | 平均F1 | Precision | Recall | 非参照誤発火/min | 閾値 | 映画別F1（sintel / spring / cosmos / spritefright / agent327） |
|---|---:|---:|---:|---:|---:|---|
| Stage6特徴HGB（56次元） | **.8913** | .8361 | **.9562** | 1.018 | .070 | .914 / .878 / .839 / .914 / .912 |
| **Stage7 HGB（80次元）** | .8779 | .8608 | .8987 | **.798** | .28 | .898 / .861 / .860 / .865 / .906 |
| 蒸留MLP（7,297パラメータ） | .8057 | **.8807** | .7597 | **.550** | .38 | .758 / .854 / .760 / .849 / .808 |
- **目標「独立評価F1 ≥ .85」**: HGB6 .891・HGB7 .878で達成（ただし参照はffmpeg proxy、映画はアニメ/オープンムービー5本）。Stage6のproxy-F1 .914（OLD映画内leave-one-film-out）と同水準を**未見NEW映画で確認**。
- **目標「誤発火 ≤ 1回/分」**: HGB7 **.798/min**で達成、蒸留MLP .550/min、HGB6 1.018/minはわずかに未達。ただし「非参照」はffmpeg参照が無いフレームであり、人手の真の誤発火ではない。
- 蒸留MLPは80特徴→7,297パラメータでHGB7のF1 .878→.806（-7.2pt）、誤発火は.798→.55/minへ低下。軽量・省メモリの代替としては一定の実用性があるが、精度優先なら木モデルJSON（1.25MB）が良い。**注**: この蒸留MLPのNEW映画指標は元の`gpu/s7_frame.py`実行の学習済みモデル（メモリ内）による実測値。後述のとおり出力重みは復元再学習版のため、NEW映画での再評価は行えていない（蒸留valで検証）。
- 推論コスト（復元重みのAndroid再評価）: ORT CPUで**200行バッチ呼び出しあたり fp32 0.062ms / 動的INT8 0.067ms**（Colab VM CPU、呼び出しオーバーヘッド支配的。1行あたり実効はごく小さい）、ONNX fp32 **30,284B**、動的INT8 **12,278B**、fp16 16,298B、state fp32概算29,188B。蒸留val 1,121行でのF1は fp32 .8136（P .906/R .739、parity 1.2e-7）、動的INT8 .7748（最大絶対差.850と外れ値大）、静的INT8は**.0（キャリブレーション不備で不適）**、プルーニング50%（3,137params、fp32 13,340B/int8 7,207B）は再学習後 .7517（P .667/R .862）。詳細は `DISTILLATION_REPORT.md`。
- **蒸留MLP重みの消失と復元（重要な失敗と是正）**: 元の`s7_frame.py`では学習・NEW映画評価（`MLP80 NEW`ログ: F1 .8057）の後、ONNX export検証の`torch.sigmoid(mcpu(...)).numpy()`が`requires_grad`エラーとなり、**`torch.save(mcpu.state_dict())`より前に例外終了**した。その後`fix_frame_export.py`が既存の`/content/s7_outputs/frame_mlp80.pt`（未学習に近い古いチェックポイント。蒸留val F1 .035、ほぼ定数出力）を優先ロードして保存・fixture化したため、初回Android評価はこの不良重みで行われた。NEW映画の特徴量はカーネル内メモリのみで保存されず、カーネル再起動で元の学習済み重みは消失した。そこで`scripts/recover_frame_mlp_stage7.py`により、保存済み`results/frame_distill_data.npz`（7,479行）へ`gpu/s7_frame.py`と同一のアーキテクチャ・損失・最適化・seed 11・60エポック・batch 256をCPUで適用して決定的に再学習し、`weights/s7_frame_mlp80.pt`を復元した（2.6秒、蒸留val F1 **.8136**/P .906/R .739、元のNEW映画F1 .806と整合）。`frame_s7.json`の`models.distilled_mlp_80`は元のNEW映画指標を保持しつつ、`export`・`mlp_fixture`・`weights_recovery`を復元重み＋最終Android結果で更新した。

## 4. 制御イベントGT（重要イベント vs 単純画素変化、NEW映画60クリップ）
| モデル | notification recall | subtitle recall | hud_change recall | 重要macro recall | 良性 パン/ズーム/スクロール 誤発火クリップ率 |
|---|---:|---:|---:|---:|---|
| Stage6特徴HGB | .017 | .017 | .000 | **.011** | .050 / .033 / .033 |
| Stage7 HGB | .367 | **.550** | .400 | **.439** | .067 / .017 / .033 |
| 蒸留MLP | .133 | .067 | .000 | .067 | .033 / .033 / .050 |
- Stage6特徴HGBは通知・字幕・HUD変化をほとんど検出できない（カット検出器であって意味的変化の検出器ではない）。Stage7 HGBは80特徴＋合成注入学習で重要macro recallを.011→**.439**へ改善し、良性モーションでの誤発火クリップ率は最大.067（フレーム単位.2〜1.2%）に抑えた。
- **目標「重要イベントRecall ≥ .90」は未達（.439）**。小さなオーバーレイ（数%面積）はカット特徴の上位に届きにくく、また字幕/HUDの静止状態と変化の持続を区別する時系列設計が不足している。Stage7結果は「フレーム単位イベント検出の研究試作」段階であり、意味的イベント（実通知・実字幕・ゲームHUD変化）の人手正解評価は未実施。

## 5. Android移植用成果物（詳細は ANDROID_MODEL_HANDOFF.md / android_lightweight_s7.json）
- **HGB決定木JSON**: `frame_hgb_stage7_features_80.json`（220本・1,246,802B、sklearn `_predictors`の葉値/閾値/左右/欠損方向を平坦化）と `frame_hgb_stage6_features_56.json`（180本・649,172B）。`frame_fixture.json`に40入力×80特徴と期待確率（HGB7閾値.28、HGB6閾値.07）を保存し、**JSON走査実装とsklearnの最大絶対差は0.0（HGB7）／8.5e-22（HGB6）**を確認。`s7_integrated.py`でも同JSONで推論。
- **特徴量仕様**: `frame_fixture.json` の `feature_names`（80次元: 14シグナル×4文脈＋8シグナル×3文脈）と `s7_frame.py` の `SIG_NAMES`/`EXTRA_NAMES`/`extract_signals` に定義。入力は160×90 RGBを[0,1]化、2fps。正規化は行わない（生の差分/比率/距離）。しきい値は.28（HGB7）、.07（HGB6）、.38（MLP）。
- **小型NN蒸留**: `weights/s7_frame_mlp80.onnx`（Sigmoid出力・**dynamic batch**・30,284B）＋`weights/s7_frame_mlp80_int8.onnx`（12,278B）。復元重みからAndroidフェーズで再エクスポートし、fixture（`frame_s7.json`の`mlp_fixture`＝蒸留データX[:8]の入力と復元重みの期待確率、`frame_fixture.json`＝HGB6/HGB7の40入力×各特徴と期待確率）を更新。Android用の量子化・TFLite・プルーニング・fixtureは`weights/android/`に保存（`android_lightweight_s7.json`の`fixtures.frame_mlp80`）。HGB7 JSONのパリティは0.0、MLP ONNX fp32のtorchパリティは1.2e-7。
- **重要イベント分離の未達・限界**: ffmpeg参照は人手GTでない、映画5本はアニメ/オープンムービーに偏る、制御イベントは合成、閾値はOLDのみで選択、を明記。HGBの決定木JSONは1.25MBとやや大きく、軽量Java推論の実機性能・ONNX木変換は未検証（MLP蒸留ONNXが軽量代替）。
