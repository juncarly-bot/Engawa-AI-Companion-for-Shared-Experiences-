# Stage 8 視覚的注意・重要イベント検出レポート（VISUAL_ATTENTION_REPORT）

- 実行: `gpu/s8_visual.py`（Colab T4、1,194秒）、結果: `results/visual/visual_results.json`, `visual_tradeoff.csv`, `visual_clips.json`, `visual_eval_data.npz`
- 重み: `weights/visual/s8_vis_hgb.pkl` / `s8_vis_hgb.json` (HGB ツリーJSON 1.69MB)、`s8_vis_cnn.pt` (79,537 params, 331KB)、`s8_vis_mlp.pt` (158,401)、`s8_vis_tcn.pt` (62,849)、`s8_vis_gru.pt` (51,137)、`s8_vis_transformer.pt` (83,969)
- **重要**: 制御イベントは実映画フレーム上への**プログラム合成オーバーレイ/モーション**（合成アニメーションイベント）であり人手意味ラベルではない。映画カット参照は ffmpeg scene>0.25 の**機械proxy**。両者を混同しない。

## 1. プロトコル
- 学習: OLD映画 bbb, tos（各14スタート×17イベント=476クリップ）+ 映画ベースフレーム（カットproxy）。校正: OLD映画 ed（10スタート×17=170クリップ、閾値選択のみ）。**テスト: NEW5本** sintel/spring/cosmos/spritefright/agent327（各9スタート×17=765クリップ、映画 5,888フレーム）。追加ドメイン評価: Sita（2Dアニメ）/ Night・HGF（実写対話）の各7ウィンドウ×17=357クリップ（学習・校正不使用）。合計 1,768クリップ。
- 重要イベント8種: `notification`（右上通知、5フレーム）、`notif_left`（左上通知）、`badge`（小アイコンバッジ）、`popup`（+100 ポップアップ）、`subtitle`（字幕出現・持続）、`subtitle_change`（字幕差し替え）、`hud_change`（HPバー変化）、`hud_number`（スコア数値変化）。Stage7互換サブセットは notification / subtitle / hud_change。
- 良性9種: `pan`, `zoom`, `scroll`（Stage7互換）、`flash`, `fade`, `blur`, `wipe`, `cut`（別作品フレームへの切替）, `natural`（無加工）。**cut は学習で proxyカットを陽性としているため、重要イベントとしては良性扱いだがモデルが反応し得る**（結果の解釈で分離）。
- 特徴量: Stage7 80特徴（14基本信号×4文脈 + 8追加×3、Stage7と同一定義）を S7-HGB7 JSON 評価用に再計算。Stage8 は 200特徴（50信号×4文脈: 領域別差分、bbox形状・位置、HF/Laplacian変化、上下/四隅エッジ変化、pan補正、flow、SSIM、dHash、MobileNet埋め込み距離、色・輝度変化等）。CNN 入力: 96×54×4（現在/前グレー、sqrt差分、エッジ差分）。
- S7-HGB7 はコミット済み JSON を読み込み、再生成ベンチ上で評価（Stage7 報告値 .4389 は Stage7 自身のクリップ集合に対する値であり、本再生成では S7互換サブセット recall .7111 / 拡張8種 macro .3528。追加の小変化・通知種でStage7モデルの弱さが明確）。

## 2. 結果（閾値はすべて OLD ed で選択、NEW はテストのみ）

| モデル | 拡張 重要macro Recall | Event Precision | Recall@3 | 良性macro誤発火率 | NEW映画 proxy F1 | NEW映画 選択率 | NEW映画 FA ep/min | 追加3作品 Recall / Precision |
|---|---:|---:|---:|---:|---:|---:|---:|---:|
| S7-HGB7 (JSON再評価) | .3528 | .4568 | .7028 | .3728 | .8128 | .060 | 1.773 | .4107 / .3651 |
| S8-HGB（200特徴, 260本） | .3750 | .7988 | .7917 | .0839 | .7108 | .032 | 0.408 | .5536 / .4895 |
| **S8-CNN（差分マップCNN, 79.6k）** | **.9889** | **.9036** | .7778 | .0938 | .3825 | .026 | 0.937 | **.8988 / .7123** |
| S8-MLP（v1蒸留, 158k） | .0056 | .0800 | .3583 | .0568 | .4806 | .093? | 0.876 | .2143 / .3529 |
| S8-TCN（v1蒸留, 62.8k） | .1028 | .5692 | .6500 | .0691 | .5026 | – | 0.999 | .5238 / .4757 |
| S8-GRU（v1蒸留, 51.1k） | .2250 | .4821 | .3333 | .2148 | .5894 | – | 1.100 | .5357 / .4327 |
| S8-Transformer（v1蒸留, 84k） | .3833 | .5750 | .8333 | .2519 | .5506 | – | 0.632 | .5952 / .4386 |

（NEW映画 選択率は CNN 2.6%、HGB8 3.2%。v1蒸留モデルの詳細は `visual_results.json`。蒸留v1は特徴量スケール未標準化・教師ソフト平均が弱HGBに引っ張られたため低性能であり、後述の v2 で再検証。）

- **Stage7互換サブセット**（notification/subtitle/hud_change vs pan/zoom/scroll、135重要クリップ）:
  - S7-HGB7: macro recall **.7111**、precision **.9057**、良性誤発火率 .0741、Recall@3 .9408。
  - **S8-CNN: recall .9852、precision .9925、良性誤発火率 .0074、Recall@3 .7555**（callback は strict onset 10..12 の top-3 フレーム基準）。
  - S8-HGB8: recall .5630、precision 1.000、良性誤発火率 0。
  - 参考: Stage7 元報告の HGB7 important macro recall は .4389（3種、Stage7の元クリップ集合）。Stage8 の再生成 S7互換ベンチでは .7111 であり、クリップ開始位置・ffmpeg版の差で絶対値は変動する。Stage7の .4389 を直接の同一条件比較に使わず、同一再生成ベンチ内の比較を正本とする。
- **イベント種別 recall（S8-CNN）**: notification .978 / notif_left 1.000 / badge .956 / popup 1.000 / subtitle 1.000 / subtitle_change 1.000 / hud_change .978 / hud_number 1.000。小さい popup・badge・数値変化も捉える。S7-HGB7 は notification .644 / subtitle .889 / hud_change .600 だが notif_left .178 / badge .111 / popup .067 / subtitle_change .222 / hud_number .111。
- **良性の内訳（S8-CNN）**: pan .022, zoom 0, scroll 0, flash .111, fade .133, blur 0, wipe .022, **cut .556**, natural 0。CNN の良性macro .094 の大半は cut（映画の scene cut を学習で陽性としているため）。S8-HGB8 は cut .533 を除くと pan/zoom/scroll/natural 0、flash .111、wipe .089。cut を除いた良性 macro 誤発火率は CNN 約 .036、HGB8 .027。
- **映画 proxy（ffmpeg scene>0.25）**: CNN はオーバーレイ検出特化のため scene cut proxy F1 は .3825（recall .30、precision .56、FA .937 ep/min）と低い。HGB8 は F1 .7108（P .845/R .627、FA .408 ep/min、選択率 3.2%）。Stage7 HGB7 は F1 .8128 だが FA 1.773 ep/min と高い。**「同じ画素変化」でも意味的重要度は用途で異なる**ことが定量的に示された: オーバーレイ/UI変化は CNN、映画カットは Stage7型大域的変化特徴が強い。
- **追加ドメイン（Sita 2Dアニメ / Night・HGF 実写）**: CNN は recall .8988 / precision .7123（Sita .857、Night .839、HGF 1.000）と合成オーバーレイ検出は他ドメインに転移。HGB8 は .5536/.4895。ただし良性誤発火率は CNN .323（cut .556等）・HGB8 .513 と高く、実映像の自然な大変化を重要イベントと誤認しやすい。**実作品の自然イベントでの性能ではない**。
- **閾値トレードオフ**（`visual_tradeoff.csv`、NEWスイープ）: S8-CNN は閾値 .3〜.8 で recall .994→.989 とほぼ安定、precision .732→.899、film FA 2.96→.94 ep/min、選択率 7.4%→2.6%。HGB8 は閾値 .3 で recall .431/precision .799、.38 で .375/.799。詳細は CSV。

## 3. 目標判定（Phase 2）
| 目標 | 最良の同時達成候補 | 結果 | 判定 |
|---|---|---|---|
| 重要イベント Recall ≥ .85 | S8-CNN (thr .81) **.9889**（S7互換 .9852） | 制御拡張ベンチ・合成イベント | **達成（制御ベンチ）** |
| Precision ≥ .80 | **.9036** | 同上 | **達成（制御ベンチ）** |
| 誤発火 ≤ 1回/分 | NEW映画 proxy FA **0.408 ep/min** (HGB8) / **0.937 ep/min** (CNN) / Stage7互換良性は CNN で .0074（cut含む拡張良性は .0938） | 機械proxy・合成良性 | **達成（測定範囲）** |
| 重要対象 Recall@3 ≥ .90 | CNN .7778（S7互換 .7555）、v1 Transformer .8333 | strict top-3 onset window | **未達** |
| 平均選択フレーム率 ≤ 15% | CNN/HGB8 の映画フレーム選択率 2.6% / 3.2%（ただし能動観察の選択率は別: Phase 3参照） | モデル発火率 vs 観察サンプリング率の区別が必要 | 映画発火率は達成、能動サンプリングは Phase 3 で未達の動作点あり |
| 同時達成 | CNN は Recall/Precision/FA/発火率は満たすが Recall@3 .778 が未達。HGB7は映画 proxy F1高だが Recall/FA未達 | — | **全同時達成は未達（Recall@3）** |

- Recall@3 の .90 未達は「上位3フレームが厳密に onset〜onset+2 に入るか」という厳しい定義（持続イベントでは onset 以降の後半フレームが上位に来やすく、イベント検出自体はできている）。代替定義（トップ3がイベント持続窓内）や能動確認を入れると改善する余地があるが、事前定義の strict 指標では未達と報告する。
- 計算量: CNN 79.6k params・入力 4×54×96（fp32 331KB、INT8後述）。特徴抽出不要で Android 向き。HGB は 200特徴抽出（MobileNet+flow）が必要でサイズも1.7MB。S8-CNN が精度・サイズ・前処理のバランスで最良。T4 推論は GPU バッチで軽量（Android変換後 CPU 遅延は Phase 8 参照）。

## 4. 蒸留 v2（特徴標準化 + ハードラベル + OLD val 分割）
- v1 生徒の失敗を受け、学習特徴の標準化（mean/std を保存）、ハードイベント窓ラベル（pos_weight 4）+ ソフト教師 0.3、OLD train クリップ 160本を 128/32 に分割して閾値選択、NEW クリップ/映画で評価する v2 を追加実験（`gpu/s8_visual_distill_v2.py` → `results/visual/visual_distill_v2.json`、重み `weights/visual/s8_vis_*_v2.pt`）。
- v2 結果（閾値は OLD val 32本で選択、NEW765クリップ/ NEW5映画でテスト）:

| v2 モデル | OLD val閾値 | 持続窓 Recall | Event Precision | Recall@3 | strict onset窓 Recall | NEW映画 proxy F1 | 選択率 | パラメータ |
|---|---:|---:|---:|---:|---:|---:|---:|---:|
| MLP v2 | .925 | .2028 | .9365 | .5333 | .1639 | .0239 | .060 | 158,401 |
| TCN v2 | .75 | **.5972** | .7991 | .8278 | .5194 | .0228 | .051 | 62,849 |
| GRU v2 | .575 | .3389 | .8898 | .6972 | .2917 | .0295 | .038 | 51,137 |
| Transformer v2 | .625 | .4056 | .8323 | .8361 | .3583 | .0276 | .039 | 96,257 |

- v2 は v1 より大幅に改善（TCN recall .103→.597、Transformer .383→.406、precision も .80〜.94 へ）したが、**S8-CNN（recall .989/precision .904）には遠く及ばない**。特徴標準化の効果は確認できたが、OLD train クリップ160本のみの学習ではCNNの表現力（差分画像から直接矩形・テキスト形状を学ぶ）に勝てない。映画 proxy F1 は閾値が val クリップ向けに高く（.575〜.925）、ほぼ発火しないため低い（閾値再校正すれば上がるが、val 選択の原則を守りそのまま報告）。
- 結論: 軽量蒸留の最良候補は「CNN（79.6k params・差分画像入力）を直接量子化/小型化する」ことであり、200特徴時系列モデルへの蒸留は補助的知見に留まる。Android 変換は CNN と v1/v2 時系列モデルの両方を評価する。

## 5. 失敗・限界
- v1 蒸留 MLP/TCN/GRU/Transformer は低 recall（特徴スケール未処理、教師ラベルの質）。v2 で改善を試みるが、CNN 自体が 79.6k と十分小さく、Android 超軽量候補としては CNN が本命。
- 制御イベントは合成であり、実映画の自然な「重要シーン」（例: 感情的高まり、伏線の回収）の検出性能ではない。cut を良性に含むため拡張 precision は保守的。
- NEW映画5本は Stage7 と同一の評価映画であり、Stage8 の学習には未使用だが「完全に新規な作品」ではない。追加3作品はクリップ単位のみで映画全体の proxy 評価は未実施。Sita は音声なし transcode。
- 閾値校正に使った ed は Stage7 で学習に使われた映画（Stage7 HGB 学習は OLD3本）。Stage8 の新規モデル（HGB8/CNN/生徒）は ed を学習に使っていないが、Stage7 モデル再評価では ed は既知。
- S7-HGB7 JSON の再評価は特徴再計算の数値誤差・ffmpeg/ライブラリ版差の影響を受ける。Stage7 元数値は JSON 記録としてのみ扱う。
