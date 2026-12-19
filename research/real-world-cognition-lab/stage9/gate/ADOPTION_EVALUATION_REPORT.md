# 自発発話ゲート蒸留 採用候補評価報告書

- **ブランチ:** `feature/spontaneous-speech-policy-distillation`（push 先: `origin/feature/spontaneous-speech-policy-distillation`）
- **基点:** `b7cb0f6`（Phase 12 `phase12-embodied-eval-20261219`）
- **既存成果コミット:** `d7722e3`（627-param 蒸留 MLP + Java/Android 移植 + 24h ベンチ）、`38d4ad5`（DeepSeekContextBridge / task prompts）
- **本評価・文書:** 上記に追加するコミット（本レポート、`INTEGRATION_HANDOFF.md`、`SHADOW_EVALUATION_SPEC.md`、`REPRODUCE.md`、`evaluation/` 一式）
- **位置づけ:** **採用候補として保存**。既定動作・Android 本体・`main`・並行開発ブランチは変更していない。既存 `Mode.LEGACY` を維持し、実機/人手評価前の標準有効化は行わない。
- **制約遵守:** GPU 学習なし。有料 API 呼び出し **0 回・$0**。追加評価はすべて CPU・オフライン・合成データ。
- **参照コミット確認（作業開始時）:** `main`=`4a61653`、`feature/phase12-personal-companion`=`b7cb0f6`、`feature/phase13-cognitive-companion`=`7058105`、`research/active-perception-stage8`=`20198ca`。これらは未変更。

---

## 0. 結論サマリー

1. **蒸留 MLP は採用候補として成立するが、標準有効化は保留。** 学習・推論は CPU のみ、モデルは 627 float32（約 2.51 KB 生値、Java 生成クラス 8.5 KB）、Java/Python 数値一致 32/32（最大確率差 3.6e-6）、24h 仮想ベンチで p50 1.30〜2.30 µs（実行ごとに変動）。既存 Java テストは全通過。
2. **ニューラルネットワークの利点は「相手次第」で実質的に確認できたが、万能ではない。**
   - 線形蒸留（69p）・学習ルールリスト・既存ルール（Legacy）に対しては、同一生成分布・独立評価の両方で明確に優位（独立評価 Macro-F1 **0.8325** vs 線形 0.5246 / ルールリスト 0.6651 / Legacy 0.4888）。
   - 決定木（CART、103 ノード/52 葉）に対しては、独立評価で **Accuracy は +1.28pt（0.8356 vs 0.8228）**、**重要機会の見逃し 0% vs 10.95%**、**ECE 0.0912 vs 0.1104** で優位だが、**Macro-F1 は 0.8325 vs 0.8338 でわずかに劣る**。合成オラクル（0.8896 / 0.8729）にも独立評価で劣る。
   - したがって「MLP が常に最良」とは言えない。利点は **非線形境界の近似・校正された確率出力・重要機会の保持・少数パラメータで再学習可能なこと**。決定木は解釈性と独立評価 Macro-F1 で競合的。
3. **評価の過大推定を確認。** 元の `eval_report.json` の `test_clean`（0.9750 Acc / 0.9682 F1）は、教師オラクルと同一生成関数・同一ラベルの分布内補間であり、独立作者評価では **0.8356 / 0.8325（Acc −13.94pt、Macro-F1 −13.57pt）** に低下。ラベルは `test_clean` の 100% が教師オラクルと一致、独立評価は 88.96% 一致。**行単位の重複は 0** で、過大推定は「生成規則・ラベル関数の共有」によるもの。
4. **独立評価データ（合成・作者作）2,500 件を作成。** 未知場面 500、感情競合 500、長時間静穏 900、伏線回収 300、ゲーム逆転勝利 300。重要機会 420 件を明示。`teacher_oracle` は import しない別生成器。
5. **無言身体反応は「そのまま流すと過多・反復過剰」。** 生の SILENT_EMBODIED 判定は 1,002/2,500（40.1%、5 秒間隔単純換算で 48.1 回/10 分）。同一ヒント 30 秒以内 947 件、最長同一連続 181。提示側フィルタ（20 秒間隔＋同一ヒント 60 秒ロック）を仮適用すると 142 件（85.8% 削減、6.82 回/10 分）まで下がる。**EmbodiedBody の調停・キューに直接つなぐだけでは不十分で、提示前の簡易ガードが必要**。
6. **重要会話機会の喪失率。** 独立評価の重要 420 件では MLP の見逃し **0%**（Legacy も 0% だが過剰発話 1,278 回 vs MLP 607 回、発話量 −52.5%）。一方、元の同一生成分布 `test_clean` では MLP の重要機会見逃し **3.86%（10/259）** で Legacy の **2.32%（6/259）** より **1.54pt 悪化**（音響欠落時も 2.47% vs 2.12% で +0.35pt）。この小さな悪化は隠さず記録する。
7. **API 費用は「ゲート対象の自発呼び出し」だけ削減。** 24h 仮想ベンチのゲート対象呼び出しは 12,178 → 2,051 回（**−83.2%**）、`test_clean` 1,045→274 回（−73.8%）、独立評価 1,278→607 回（−52.5%）。公式価格表と仮定トークンでの 24h ゲート分削減は **$1.47〜$1.63/peak（約 ¥221〜¥244）** だが、実 API 請求ではない。**非ゲート呼び出し（ユーザー起点チャット・明示操作）は 0% 削減**。総請求額削減率は実トラフィック比が無いため断定しない。
8. **統合インターフェースと SHADOW 仕様を確定文書化。** `INTEGRATION_HANDOFF.md`（Phase 13 / Stage 8 / EmbodiedBody 接続、入出力・状態・スレッド・欠損・停止・競合ファイル）と `SHADOW_EVALUATION_SPEC.md`（許可リスト・最小化・保持期間・検証器）。SHADOW は観測のみで既存挙動を変えず、返却された `embodiedHint` も **SHADOW では絶対に身体へ反映しない** 契約。
9. **未検証:** Motorola edge 40 実機、実マイク/画面/音響からの特徴抽出遅延、実 EmbodiedBody 提示との統合動作、電池・発熱・APK 容量増、実 SHADOW データ収集、人手による自然さ/うるささ評価、実 DeepSeek 請求・キャッシュ率。すべて未実施であり、完了扱いにしない。

---

## 1. 追加作業と成果物

| 作業 | 成果物 | 状態 |
|---|---|---|
| 1. 専用ブランチへ push | 初回 `38d4ad5` までを `origin/feature/spontaneous-speech-policy-distillation` へ push。追加評価・文書コミットも同ブランチへ通常 push（force push なし） | 完了 |
| 2. 合成オラクル・決定木・ルール・MLP 比較 | `evaluation/baselines_eval.py`, `evaluation/comparison_report.json` | 完了（CPU） |
| 3. 生成規則共有のリーク監査 | `evaluation/leakage_audit.py`, `evaluation/leakage_audit.json` | 完了 |
| 4. 独立評価データ作成 | `evaluation/independent_data.py`, `evaluation/independent_eval.csv`（2,500 行）, `independent_eval_manifest.json`（SHA-256 `cf95e747…`） | 完了 |
| 5. 無言身体反応の評価 | `evaluation/silent_body_eval.py`, `evaluation/silent_body_report.json` | 完了（合成シミュレーション） |
| 6. 重要会話機会の喪失率 | `evaluation/opportunity_loss_eval.py`, `evaluation/opportunity_loss_report.json` | 完了 |
| 7. 統合インターフェース確定 | `INTEGRATION_HANDOFF.md` | 完了（文書・契約） |
| 8. SHADOW 実機データ仕様 | `SHADOW_EVALUATION_SPEC.md`, `evaluation/shadow_event_schema.json`, `evaluation/shadow_spec_validate.py` | 完了（仕様・検証器） |
| 9. API 費用の分離推定 | `evaluation/api_cost_estimate.py`, `evaluation/api_cost_report.json` | 完了（推定） |
| 10. 最終報告・再現・引き継ぎ | 本文書, `REPRODUCE.md`, `INTEGRATION_HANDOFF.md`, `SHADOW_EVALUATION_SPEC.md`, 更新 `README.md` | 完了 |

既存研究コミットの成果物（`distill.py`, `teacher_dataset.py`, `features.py`, `weights.json`, `android/SpontaneousSpeechGate*.java`, `DeepSeekContextBridge*.java` 等）は変更していない。`evaluation/` と文書のみ追加した（`README.md` に追記）。

---

## 2. モデル・ベースライン比較（作業 2）

### 2.1 比較条件

- 学習: 元の `generate_sessions(120, 50, seed=101, audio_dropout=0.12)` 由来の 6,000 行、検証 1,500 行のみ。独立評価は学習・閾値選択に不使用。
- 比較対象:
  - **Synthetic oracleそのもの**: 教師ラベル生成関数 `teacher_oracle`（22 特徴の解析的区分線形＋softmax）。学習不要だがラベル生成器そのもの。
  - **Legacy heuristic**: 既存 `CompanionPolicy.gate` 近似（`features.legacy_companion_policy_gate`）。
  - **Distilled linear (69p)**: 既存 `DistilledLinear` と同一ハイパーパラメータ。
  - **Decision tree (CART, Gini)**: 純 NumPy 実装（オフライン評価専用）。`max_depth` {3,5,7,9} × `min_samples_leaf` {10,20,40} を検証で選択 → **depth=7, min_leaf=10、103 ノード/52 葉**（検証 Macro-F1 0.8993）。葉は訓練クラス頻度。
  - **Rule-based (threshold decision list)**: 純 NumPy 実装。特徴量 >= 閾値（訓練分位 25 点）の 1〜3 条件結合ルールを貪欲学習、既定 IGNORE。`max_rules` {8,12,16} × `target_precision` {0.65,0.75,0.85,0.92} を検証で選択 → **max_rules=8/class, target_precision=0.65、計 10 ルール（計 24 条件）**（検証 Macro-F1 0.7334）。
  - **Distilled MLP + Guard (627p)**: 既存 `weights.json`（22→24 ReLU→3、温度 0.5、決定的安全ガード）。
- 注: **scikit-learn は環境に無く、新規依存も追加していない**。決定木・ルールリストは比較のためだけに NumPy で再実装（Android には載せない）。

### 2.2 同一生成分布（元の評価）と独立評価の比較

| 分割 | モデル | Accuracy | Macro-F1 | ECE | SPEAK 回数 | 重要機会見逃し | 安全違反率 |
|---|---|---:|---:|---:|---:|---:|---:|
| `test_clean` (2,000) | Synthetic oracle | 1.0000 | 1.0000 | — | 278 | 0.00% | 0.00% |
| | Legacy heuristic | 0.4895 | 0.4482 | — | 1,045 | 2.32% | 18.37% |
| | Linear 69p | 0.6870 | 0.4991 | 0.1528 | 18 | 96.53% | 2.09% |
| | Decision tree (CART) | 0.9125 | 0.8959 | 0.0163 | 280 | 10.42% | 1.63% |
| | Rule list (10 rules) | 0.7695 | 0.7207 | 0.0154 | 233 | 43.63% | 8.84% |
| | **Distilled MLP + Guard** | **0.9750** | **0.9682** | 0.0544 | 274 | 3.86% | **0.00%** |
| `test_audio_dropout` (2,000) | MLP + Guard | 0.9750 | 0.9693 | 0.0525 | 312 | 2.47% | 0.00% |
| | Decision tree | 0.9190 | 0.9026 | 0.0248 | 290 | 10.25% | 1.63% |
| | Rule list | 0.7690 | 0.7254 | 0.0362 | 233 | 44.17% | 8.84% |
| `test_adversarial_edge` (600) | Oracle / Tree / MLP+Guard | 1.0000 | 1.0000 | — / 0.0300 / 0.0019 | 100 | 0.00% | 0.00% |
| | Legacy / Linear / Rule | 0.3333 / 0.6667 / 0.5000 | 0.2667 / 0.2963 / 0.2500 | — | 400 / 100 / 200 | — | 33.33% / 33.33% / 66.67% |
| **独立作者評価 (2,500)** | Synthetic oracle | **0.8896** | **0.8729** | — | 659 | 0.00% | 0.00% |
| | Legacy heuristic | 0.5616 | 0.4888 | — | 1,278 | 0.00% | 25.00% |
| | Linear 69p | 0.6964 | 0.5246 | 0.1951 | 11 | 97.86% | 0.59% |
| | Decision tree (CART) | 0.8228 | **0.8338** | 0.1104 | 426 | 10.95% | 1.47% |
| | Rule list (10 rules) | 0.7120 | 0.6651 | 0.0964 | 384 | 54.29% | 33.53% |
| | **Distilled MLP + Guard** | **0.8356** | 0.8325 | **0.0912** | 607 | **0.00%** | **0.00%** |

- 重要機会見逃しは `test_clean` / `test_audio_dropout` では教師理由が `speak_foreshadow_payoff` / `speak_prediction_outcome` / `speak_truth_correction` の SPEAK 行、独立評価では作者が `important_opportunity=1` とした 420 行。
- **MLP の優位が明確な相手:** 線形（独立 Macro-F1 +0.308）、ルールリスト（+0.167）、Legacy（+0.344）。非線形な特徴交互作用（例: narrative trigger × silence pressure × recency/load）を 627 パラメータで近似できる点が実質的利点。
- **決定木との比較（正直な評価）:** 同一生成分布では MLP が Accuracy +6.25pt / Macro-F1 +7.23pt。独立評価では Accuracy +1.28pt、重要機会見逃し 0% vs 10.95%、ECE 0.0912 vs 0.1104 で MLP が上回るが、Macro-F1 は **0.8325 vs 0.8338** で決定木がわずかに上回る。カテゴリ別では伏線回収（MLP 0.800 vs 木 0.833）、ゲーム逆転勝利（0.723 vs 0.727）で木が上回り、感情競合（0.756 vs 0.754）・未知場面（0.838 vs 0.836）で MLP がわずかに上回る。決定木は 52 葉で解釈可能、MLP は確率分布を滑らかに出し再学習しやすい。
- **合成オラクルとの比較:** オラクルは自分自身のラベルに対して定義上 1.000。独立評価でも MLP より高い（0.8896/0.8729 vs 0.8356/0.8325）。つまり蒸留 MLP は「オラクルを超えた」のではなく、オラクルを軽量近似したもの。オラクル自体は合成設計式であり実人データの正解ではないが、独立評価の作者意図にはより整合している。
- **Guard の効き:** 評価 3 分割＋独立の計 7,100 行（学習・検証を含む全 9,500 行でも同様）では MLP の生予測がすでに安全制約を満たし、ガードによる予測変更は 0 件だった。一方、一様乱数 200,000 行の OOD ストレス（seed 123）では生 MLP の安全違反 SPEAK が **38 件**、ガードが **1,974 件**の予測を補正し、安全違反を **0 件**にした。決定木・ルールリストはガード無しで独立評価の安全違反率が 1.47% / 33.53% であり、MLP の学習済み安全境界＋決定的ガードの組み合わせが有効。

### 2.3 パラメータ・サイズ・レイテンシ

| モデル | サイズ・複雑さ | 備考 |
|---|---|---|
| Synthetic oracle | 22 特徴の解析式、閾値・重み多数 | 学習不要だがラベル生成器そのもの |
| Legacy heuristic | 学習パラメータ 0、固定閾値 | 実質 2 特徴＋活動フラグのみ |
| Linear 69p | 69 float32（22×3＋3） | 独立 Macro-F1 0.5246 |
| Decision tree | 103 ノード（52 葉、51 分割） | 葉確率込みで約 258 数値（概算） |
| Rule list | 10 ルール（計 24 条件、閾値候補 295） | 解釈可能、独立 Macro-F1 0.6651 |
| **Distilled MLP** | **627 float32 = 2,508 bytes**（JSON 表現 19.5 KB、Java 生成クラス 8.5 KB） | 既存 Java 推論 p50 1.30〜2.30 µs / p95 4.60 µs（24h ベンチ、実行ごとに変動）、Python→Java 一致 32/32 |

---

## 3. 生成規則共有による過大推定の監査（作業 3）

### 3.1 何が共有されているか

- `distill.py` は **train / val / test_clean をすべて同じ `generate_sessions()`**（活動 4 種・regime 4 種・同一特徴範囲、seed 違いのみ）で生成し、**すべて `teacher_oracle` のラベル**を使う。
- `test_audio_dropout` は同一 `test_clean` の音響列を 0 にした再評価で、ラベルも同じオラクルから再計算。
- `test_adversarial_edge` は「オラクルの分岐条件に当たる特徴範囲」を手書きした 600 件で、ラベルも同じオラクル。したがって MLP/木/オラクルが 1.000 を取るのは**生成器への適合テスト**であり、未知環境の頑健性ではない。
- `noise_stress_report.json` は入力をノイズ付与するが、ラベルは**ノイズ前のオラクル出力のまま**。特徴摂動への応答を見ているに過ぎない。
- 行単位リークは無い: 2 桁丸めでの完全重複は train-test **0**、train-independent **0**（seed 違いのため）。

### 3.2 定量結果（`evaluation/leakage_audit.json`）

| 指標 | `test_clean` vs train | 独立作者 vs train |
|---|---:|---:|
| 特徴量の平均 \|標準化平均差 (SMD)\| | 0.0760 | **0.3520** |
| 最大 \|SMD\| | 0.3875 | **1.9923**（`utterance_load_10m`） |
| train の [min,max] 内に入る割合（平均） | 0.9999 | 0.9890 |
| 最近傍 train との L2 中央値 | 0.4212 | **0.5387** |
| 最近傍が L2 ≤ 0.50 の割合 | 65.95% | 43.32% |
| 活動フラグが「なし/複数」の割合 | 20.0% | **48.6%**（未知場面カテゴリでは 100%） |
| ラベル = teacher_oracle の割合 | **100.0%** | 88.96% |

- 独立評価の方が分布は確かに離れている（SMD 平均 4.6 倍、最大 SMD 1.99、未知/複数活動フラグ 48.6%）が、min–max 範囲内にはほぼ入る（0.989）。つまり「範囲外の外挿」ではなく**範囲内の組み合わせ・境界・相関の変化**で性能が落ちる。
- **過大推定の大きさ（同一生成 → 独立）:**
  - Distilled MLP: Acc **0.9750 → 0.8356（−13.94pt）**、Macro-F1 **0.9682 → 0.8325（−13.57pt）**
  - CART: Acc 0.9125 → 0.8228（−8.97pt）、Macro-F1 0.8959 → 0.8338（−6.21pt）
  - Rule list: Acc 0.7695 → 0.7120（−5.75pt）、Macro-F1 0.7207 → 0.6651（−5.56pt）
  - Oracle: Acc 1.0000 → 0.8896（−11.04pt）、Macro-F1 1.0000 → 0.8729（−12.71pt）
  - Legacy / Linear は独立評価で逆に上がる（Legacy +7.21pt、Linear +0.94pt）。これは両者が同一分布で特に弱く、独立評価のクラス事前分布（SPEAK 16.8% vs 13.9%、SILENT 36.8% vs 50.4%）が変わったためで、汎化の証拠ではない。
- **ノイズ評価の監査:** 同一生成分布では σ=0.05/0.10/0.15 で Macro-F1 0.9538/0.9157/0.8787。同じノイズを独立評価（作者ラベル）に与えると 0.8305/0.8162/0.8061。元のノイズ耐性数値は「教師ラベル自身への摂動」であり、実センサーノイズ下の人間評価ではない。
- **結論:** `eval_report.json` の 0.975 / 0.968 を実運用期待値として引用してはならない。独立評価 0.836 / 0.833 も作者作の合成データに対する値であり、実機・人手ラベルの性能ではない。**標準有効化の判断には SHADOW 実機データが必要**。

---

## 4. 独立評価データ（作業 4）

- ファイル: `evaluation/independent_eval.csv`（2,500 行、UTF-8）、マニフェスト `evaluation/independent_eval_manifest.json`、SHA-256 `cf95e7473b6a73da7e1b150c881eefa5f4d6016858b0c40263d67c3981cc5cf8`（再生成で一致確認）。
- 生成器 `evaluation/independent_data.py` は `teacher_dataset` を import せず、`teacher_oracle` を呼ばない。ラベルはシナリオ作者の意図として明示的に付与。**それでも合成データであり、実ユーザー/実機データではない。**
- カテゴリ内訳:

| カテゴリ | 行数 | 主なシナリオ | 重点評価点 |
|---|---:|---|---|
| `unseen_scene` | 500 | 未知活動の静穏/新規視覚/明確な物語手掛かり/音楽ライブ風/複数活動フラグ混合 | 学習に無い活動・フラグ組合せでの過剰発話/過小反応 |
| `conflicting_emotion` | 500 | 解決の無い両価感情、明確な物語解決を伴う両価感情、読書没入、緊張/会話中、安全ブロック | 感情強度が高くても緊迫/会話中は黙る、明確な回収は話す |
| `long_quiet` | 900 | 720 件の連続静穏ストリーム（5 秒仮定で 60 分相当）＋穏やかな手掛かり 90＋静かな読書共感 90 | 長時間の静寂で不要な発話/身体反応を出さない |
| `foreshadow_payoff` | 300 | 低視覚・高物語の伏線回収（クリア窓/読書中/緊張中/ユーザー発話中/重複/予算切れ） | 地味な映像でも伏線回収は話す、ただし緊迫・発話中は黙る |
| `game_comeback_win` | 300 | 逆転勝利の明確な祝福窓/直近発話・発話過多/ユーザー発話中/緊張継続/重複・予算切れ | 高覚醒の逆転勝利で適切に話す/窓が無ければ身体反応 |

- ラベル分布: IGNORE 1,159（46.4%） / SILENT_EMBODIED 921（36.8%） / SPEAK 420（16.8%）。`important_opportunity=1` は 420 件（全 SPEAK 期待行）。
- 利用上の注意: 作者 1 名（評価エージェント）の設計に依存する。オラクル一致率 88.96% は「完全に別ルール」ではないことを示す。独立評価の数値も**合成・作者ラベル**として扱う。

### カテゴリ別 Accuracy（MLP+Guard と主要ベースライン）

| カテゴリ | Oracle | MLP+Guard | CART | Rule list | Legacy | Linear |
|---|---:|---:|---:|---:|---:|---:|
| unseen_scene | 0.8840 | **0.8380** | 0.8360 | 0.7380 | 0.4000 | 0.6660 |
| conflicting_emotion | 0.8160 | **0.7560** | 0.7540 | 0.6360 | 0.3060 | 0.5540 |
| long_quiet | 0.9833 | 0.9278 | 0.8822 | 0.9489 | 0.8333 | 0.9722 |
| foreshadow_payoff | 0.8600 | 0.8000 | **0.8333** | 0.3633 | 0.5800 | 0.3567 |
| game_comeback_win | 0.7700 | 0.7233 | **0.7267** | 0.4333 | 0.4233 | 0.4967 |

- 残存不良: `long_quiet` の純静穏ストリーム 720 件で MLP が **SPEAK を 25 件（3.47%）** 誤発火（Oracle/Legacy は 0）。`long_quiet` カテゴリ全体では IGNORE 714 / SILENT 152 / SPEAK 34（本来 SPEAK 期待 0）。学習分布に近い静穏域の直後でも OOD な組合せ（例: `activity_video=1`, `embodied_ready=0`, 低イベント特徴）で発話確率が高くなる症例を確認した。これは実機導入前に修正・追加学習・SHADOW 確認が必要な欠陥。

---

## 5. 無言の身体反応評価（作業 5、`evaluation/silent_body_report.json`）

前提: 独立評価 2,500 行を「5 秒ごとに 1 回ゲート評価」と仮定したオフラインシミュレーション。ヒント→クリップ対応は **提案**（Phase 12 `EmbodiedBody` 既存 ID: `ATTENTIVE_TENSE`→`tense`(750ms)、`NOD_LISTENING`→`nod`(1100ms)、`QUIET_EMPATHY`→`emotional_silence`(3800ms)、`SURPRISE_GLANCE`→`curious_lean`(3050ms)、`COOLDOWN_PRESENCE`→`idle_alive`(3130ms)）。**Android 実装・実 `EmbodiedBody` 試験は未実施。**

### 5.1 頻度・反復

- 生の SILENT_EMBODIED 判定: **1,002 / 2,500 = 40.08%**。5 秒間隔の単純換算で **48.1 回/10 分（4.8 回/分）**。仮に全件を連続再生した場合のクリップ時間合計は 3,048.8 秒（評価ストリーム 12,500 秒の 24.4%）。
- ヒント内訳: `SURPRISE_GLANCE` 365（36.4%）、`COOLDOWN_PRESENCE` 292（29.1%）、`QUIET_EMPATHY` 250（25.0%）、`ATTENTIVE_TENSE` 94（9.4%）、`NOD_LISTENING` **1**（0.1%）。
  - `NOD_LISTENING` がほぼ出ないのは `pickEmbodiedHint` が `expectation_gap > .55 || occ_arousal > .70` を `media_dialogue` より先に判定するため。会話中の身体反応が「驚きの視線」に寄る設計上の偏り。
- 反復（生のまま）: 隣接 SILENT 間で同一ヒント **699 ペア**、同一ヒントが 30 秒以内に再出現 **947 件**（SILENT 全体の 94.5%）、60 秒以内 **977 件**、最長同一ヒント連続 **181 回**。そのまま提示すると過剰反復になる。
- 提示フィルタ感度（ゲート・EmbodiedBody は変更しないシミュレーション）:

| フィルタ（最小間隔 / 同一ヒントロック） | 受理数 | 10 分あたり | 生比削減 | 受理ヒント内訳 |
|---|---:|---:|---:|---|
| 生（フィルタなし） | 1,002 | 48.10 | 0% | SURPRISE 365, COOLDOWN 292, QUIET 250, TENSE 94, NOD 1 |
| light 8 秒 / 30 秒 | 257 | 12.34 | 74.35% | COOLDOWN 80, QUIET 60, SURPRISE 90, TENSE 27 |
| **moderate 20 秒 / 60 秒（推奨初期値）** | **142** | **6.82** | **85.83%** | 詳細は report 参照 |
| strict 30 秒 / 120 秒 | 81 | 3.89 | 91.92% | 詳細は report 参照 |

- 注: 実機では `EmbodiedBody` の `MAX_QUEUE=4`、`BodyEvidenceGate` 30 秒重複、`RuntimeBudget`、発話口形優先がさらに作用する。ただし本評価では未統合のため、**ゲート出力を直接 EmbodiedBody に流す設計は不採用**とし、`INTEGRATION_HANDOFF.md` で提示前フィルタ（最低 20 秒/60 秒）と実機検証を必須にする。

### 5.2 場面との整合性

- SILENT 予測のうち期待 SILENT 行でヒント許容集合と一致: **730 / 797 = 91.59%**。
- カテゴリ別整合率: `unseen_scene` 227/227（100%）、`conflicting_emotion` **191/253（75.49%）**、`long_quiet` 140/140（100%）、`foreshadow_payoff` 65/70（92.86%）、`game_comeback_win` 107/107（100%）。
- 不一致の主因: `ambivalent_reading_focus` で `SURPRISE_GLANCE` 32 件、`ambivalent_tense_or_dialogue` で `SURPRISE_GLANCE` 30 件（緊張/会話/読書文脈より期待差・覚醒の優先判定が勝つ）。`pickEmbodiedHint` の優先順位見直し候補。
- SILENT 予測のうち期待が SILENT でない行: **期待 SPEAK 0 件**、**期待 IGNORE 205 件**（EmbodiedBody 準備未完了 `embodied_ready=0` や期待 IGNORE シーンでの反応）。過剰な身体反応は 205 件（SILENT 全体の 20.5%）。
- 長時間静穏: `quiet_stream` 720 件では SILENT **0 件**（良好）だが SPEAK **25 件**の誤発火。`long_quiet` カテゴリ全体では SILENT 152 件（うち 140 件が期待 SILENT と整合）＋SPEAK 34 件。

### 5.3 感情強度（特徴量からの代理指標）

- 代理指標: `0.40*occ_intensity + 0.30*occ_arousal + 0.30*max(occ_valence_abs, expectation_gap)`（**人手の感情評定ではない**）。

| 予測クラス | n | 平均 | 中央値 | p10 | p90 |
|---|---:|---:|---:|---:|---:|
| IGNORE | 891 | 0.1377 | 0.0722 | 0.0407 | 0.2306 |
| SILENT_EMBODIED | 1,002 | 0.5751 | 0.6427 | 0.2620 | 0.8234 |
| SPEAK | 607 | 0.6608 | 0.6886 | 0.5203 | 0.8374 |

- ヒント別 SILENT 平均: `ATTENTIVE_TENSE` 0.7695、`SURPRISE_GLANCE` 0.7517、`NOD_LISTENING` 0.6972（n=1）、`QUIET_EMPATHY` 0.4321、`COOLDOWN_PRESENCE` 0.4138。
- SILENT のうち強度 <0.25 が 75 件（7.5%）、≥0.65 が 494 件（49.3%）。強度は IGNORE より明確に高く、SPEAK に次ぐ中間〜高域を担う。ただし低強度 SILENT も一定数あり、`embodied_ready` 無視の反応と合わせて抑制設計が必要。

---

## 6. 発話削減による重要会話機会の喪失率（作業 6、`evaluation/opportunity_loss_report.json`）

| 評価セット | 重要機会数 | モデル | SPEAK 回数 | 重要見逃し | 見逃し率 | 見逃し先 |
|---|---:|---|---:|---:|---:|---|
| `test_clean` | 259 | Legacy | 1,045 | 6 | 2.32% | SILENT 4 / IGNORE 2 |
| | | **MLP+Guard** | 274 | **10** | **3.86%** | SILENT 10 / IGNORE 0 |
| | | Oracle | 278 | 0 | 0.00% | — |
| | | CART | 280 | 27 | 10.42% | — |
| | | Rule list | 233 | 113 | 43.63% | — |
| | | Linear | 18 | 250 | 96.53% | — |
| `test_audio_dropout` | 283 | Legacy | 1,045 | 6 | 2.12% | SILENT 4 / IGNORE 2 |
| | | **MLP+Guard** | 312 | 7 | 2.47% | SILENT 7 / IGNORE 0 |
| | | CART | 290 | 29 | 10.25% | — |
| | | Rule list | 233 | 125 | 44.17% | — |
| **独立作者評価** | **420** | Legacy | 1,278 | 0 | 0.00% | 過剰発話 858（話したうち 67.1%） |
| | | **MLP+Guard** | 607 | **0** | **0.00%** | 過剰発話 187（話したうち 30.8%） |
| | | CART | 426 | 46 | 10.95% | — |
| | | Rule list | 384 | 228 | 54.29% | — |
| | | Oracle | 659 | 0 | 0.00% | 過剰発話 239（36.3%） |

- **独立評価での発話量:** Legacy 1,278 → MLP 607 で **−52.5%**、重要 420 件の見逃しは両者 0。ただし MLP も 607 回話しており、期待 SPEAK 420 件に対して **187 件（30.8%）が非重要行への過剰発話**。Legacy（858/1,278 = 67.1%）より改善したが無視できない。
- **同一生成分布での正直な悪化:** `test_clean` で MLP は Legacy より **4 件多く重要機会を逃した**（3.86% vs 2.32%、+1.54pt）。`test_audio_dropout` でも +1 件（2.47% vs 2.12%、+0.35pt）。MLP は発話量を 73.8%（1,045→274）削減したが、重要な伏線/予測/訂正の一部を SILENT_EMBODIED に回している。会話機会を絶対視するならSHADOWで見逃し監査が必要。
- **カテゴリ別（独立評価、重要機会見逃し率）:** MLP は全カテゴリ 0%。CART は未知場面 17.0% / 感情競合 4.0% / 伏線回収 16.43% / 逆転勝利 2.5%。ルールリストは未知場面 56.0% / 伏線回収 91.43% / その他大。MLP の重要機会保持は相対的に強いが、過剰発話と長静穏の誤発話が残る。

---

## 7. 統合インターフェース（作業 7）

詳細は **`INTEGRATION_HANDOFF.md`**。要点:

- 接続点: Phase 13 統合ブランチでは `CompanionPolicy.gate` の直前（DeepSeek 呼び出し前）に配置。`Mode.LEGACY`（既定）/ `Mode.SHADOW`（開発者設定のみ）/ `Mode.DISTILLED`（実機・人手検証後のみ）。
- 入力: `SpontaneousSpeechGate.Features` 22 特徴。Stage 8（視覚・シーン遷移・音響・音響有無・メディア会話）、Phase 13（OCC 強度/覚醒/価値絶対値/期待差・伏線回収・予測・訂正）、共同鑑賞文脈（ユーザー発話・緊張・活動種別・直近発話経過・10 分発話数）、安全/予算（身体準備・重複・予算）。由来と欠損時フォールバック（0 埋め、捏造禁止、NaN/範囲外は統合アダプタで 0〜1 にクランプ）を表で確定。
- 出力: `Outcome(decision, probs, reasonCode, embodiedHint, mode, guardTriggered)`。`SPEAK` のみ `DeepSeekContextBridge.buildPlan` へ。`SILENT_EMBODIED` は `EmbodiedHint` を提示前フィルタ（推奨 20 秒/60 秒）経由で `EmbodiedBody.event()` に渡す。`SHADOW` は既存 decision を返し、**ヒント・理由・確率は記録専用で身体/API に反映しない**。
- 状態・スレッド: `Features`/`Outcome` 不変、`inferDistilled` はローカル配列のみでステートレス（任意スレッド可）。SHADOW カウンタは `AtomicLong` だが JVM 全体で共有されるため、セッション開始/終了で `resetShadowCounters()` を呼ぶ規約。入力収集と EmbodiedBody 投入は単一オーナースレッド（既存 overlay メインスレッド）で順序保証。
- 停止・同意撤回・削除: 停止/同意撤回/画面終了/全削除で モードを LEGACY に戻し、保留中の API/身体イベントを破棄、カウンタをリセット。SHADOW データも削除。
- 競合ファイル: `CompanionPolicy.java`, `MuseOverlay.java`, `MainActivity.java`（フラグUI追加時）, `CognitiveCompanion*.java`, `WorldModelSession.java`, `ApiCostGate.java`, `RuntimeFlags.java`, `BodyEvidenceGate.java`, `EmbodiedBody.java` 等。Android 本体は本ブランチで未変更。

---

## 8. SHADOW 実機評価データ仕様（作業 8）

詳細は **`SHADOW_EVALUATION_SPEC.md`**、機械可読スキーマ `evaluation/shadow_event_schema.json`、検証器 `evaluation/shadow_spec_validate.py`。

- **目的:** 実機で既存挙動を一切変えず、LEGACY と蒸留の判定一致率、回避 API 数、危険な差（LEGACY SPEAK→蒸留非SPEAK の見逃し候補、蒸留 SPEAK→LEGACY 非SPEAK の過剰発話候補）を数値で収集する。
- **保存禁止:** 生画面・スクリーンショット、OCR/字幕/台詞、音声 PCM/波形、書き起こし、アプリ名/ウィンドウ名、ユーザーID/アカウント/端末識別子、位置情報、プロンプト・API 応答、API キー、連絡先、クリップボード。
- **保存許可（最小化）:** `schema_version`, `gate_mode=SHADOW`, ランダム 16 hex のセッション ID（再起動/停止/拒否でローテーション）、`seq`、5 秒バケット相対時刻、粗い活動種別 5 値、LEGACY/蒸留の 3 値 decision、API 呼び出し有無、`avoided_api`、ヒント enum、ガード発火 bool、理由カテゴリ enum、信頼度 10 分位、特徴グループ有無ビット。拡張診断時のみ 22 特徴を **0.1 刻み 0..10** に量子化して保存（`diagnostic_capture_level=extended`）。それ以外は `features_q` 禁止。
- **保存場所・保持:** アプリ内部ストレージのみ、既定最小レベル、最大 2,000 件または 1 MB のリングバッファ、7 日で自動削除、明示エクスポート時のみ共有。クラウド自動送信なし。
- **検証:** 検証器が許可リスト外キー・自由文字列・不整合（`avoided_api` と API フラグ、ヒントと decision の対応、拡張時の `features_q` 22 個）を拒否。テストで `raw_screen` 等の混入拒否を確認。

---

## 9. API 費用の分離推定（作業 9、`evaluation/api_cost_report.json`）

- 価格表: Phase 13 `engawa/.../ApiUsage.java` に記録された `deepseek-flash`（2026-12-16 確認）peak: cache-hit $0.006 / miss $0.30 / output $1.20 per 1M tokens、off-peak は半額。為替は同ファイルの暫定 ¥150/USD。**実 API 呼び出し 0 回・$0。すべて推定。**
- **対象の分離:**
  - **ゲート対象（削減対象）:** 自発発話ゲート通過後に DeepSeek を呼ぶ proactive 呼び出し（Phase 9 `ApiCostGate` と同じ経路、Phase 13 の `AutonomyHost.model().think` 系）。
  - **ゲート対象外:** ユーザーが明示的に開始した会話パネル/音声ターン、明示操作/ツール、その他 API 経路（`API_COST_REPORT.md` に「ユーザーターンは `ApiCostGate` 対象外」と記録）。**ゲートによる削減は 0 件・0%**。

### 9.1 ゲート対象呼び出し回数と推定削減額

| ベンチマーク（合成） | Legacy ゲート SPEAK | 蒸留ゲート SPEAK | 削減率 | Phase12 モック chat プロファイル peak / off-peak | Bridge 短プロンプト推定 peak / off-peak |
|---|---:|---:|---:|---:|---:|
| 24h 仮想（Java、5 秒×17,280） | 12,178 | 2,051 | **−83.2%** | **$1.470 / $0.735**（¥220.5 / ¥110.3） | **$1.628 / $0.814**（¥244.2 / ¥122.1） |
| `test_clean` 2,000 イベント | 1,045 | 274 | −73.8% | $0.112 / $0.056（¥16.8 / ¥8.4） | $0.127 / $0.064（¥19.0 / ¥9.5） |
| 独立作者 2,500 イベント | 1,278 | 607 | −52.5% | $0.097 / $0.049（¥14.6 / ¥7.3） | $0.105 / $0.053（¥15.8 / ¥7.9） |

- プロファイル仮定:
  - **Phase12 モック chat:** 1 呼び出し入力 1,226 tokens・キャッシュヒット率 0.8214・出力 61.2 tokens（Phase 12 のループバック評価の平均。ピーク単価で $0.00014517/呼び出し、off-peak $0.00007259）。
  - **Bridge 短プロンプト推定:** 入力 400 tokens・キャッシュヒット 0.8214・出力は FAST 64 / DELIBERATE 120 を経路比で加重（DELIBERATE 率: `test_clean` 95.99%、独立 84.18%、平均 90.08% を使用）→ 平均約 114.4 tokens。ピーク $0.00016074/呼び出し（off-peak $0.00008037）。**入力 400 tokens は推定値**（`DeepSeekContextBridge` は不変システムプロンプト＋最大約 224 字の JSON）。実トークン・実キャッシュ率は未測定。
- **非ゲート呼び出しを含めた総費用:** 非ゲートは 0% 削減。仮に 24h ゲート対象 Legacy 12,178 回・蒸留 2,051 回とし、同一呼び出し単価で非ゲート呼び出しを 0/100/500/2,000/10,000 回/日と仮定すると、総呼び出し削減率は **83.2% / 82.5% / 79.9% / 71.4% / 45.7%**（`api_cost_report.json` の表）。**非ゲートとゲートの実比率・実トークン単価が不明なため、総請求額の削減率は断定しない。**
- **注意:** 24h 仮想ベンチはランダム特徴ストリームであり実 1 日の利用ではない。`test_clean` と独立評価の単価はイベント数基準。確定費用は実 API 承認後の SHADOW/実測が必要。

---

## 10. 検証・再現性・オープンソース/ライセンス

- **Python:** `python evaluation/run_all.py` で 6 スクリプト（独立データ、比較、リーク監査、無音身体、機会喪失、API 費用）が完走（約 10 秒、CPU のみ）。`python -m unittest discover -s evaluation -p "test_*.py" -v` → **6 tests OK**（失敗 0・スキップ 0）。検証内容: 独立データ非オラクル性、Legacy ベクトル一致、安全不変条件、過大推定再現、価格計算、SHADOW 検証器。
- **Java（OpenJDK 17.0.20.1）:** `javac -encoding UTF-8 -d android/.build android/*.java` 成功。`DeepSeekContextBridgeTest` 成功（PII 4 種除去、prefix 同一、FAST/DELIBERATE、JSON 224/130 字）。`SpontaneousSpeechGateTest` 成功（Python/Java parity **32/32 完全一致**、最大確率差 `0.0000036`、安全不変条件、SHADOW カウンタ、24h ベンチ **p50=1.30〜2.30 µs / p95=4.60 µs**（実行ごとに変動。p99 実測例 21.90〜27.00 µs）、legacy 12,178→2,051、SILENT 12,801、violations 0）。既存 `distill.py` 再実行で `weights.json` / `java_parity_vectors.json` / `SpontaneousSpeechGateWeights.java` の SHA-256 が不変であることを確認（`eval_report.json` は `python_single_infer_us` のみ変動）。`stress_eval.py` 再実行で `noise_stress_report.json` がビット一致。
- **未実行:** Android Gradle ビルド・CI・実機/エミュレーターインストール・Android 上の統合テスト・有料 API。Android 本体を変更しない制約のため、統合ブランチ側で実施する。
- **オープンソース技術の採用・不採用:**
  - 採用（オフライン評価のみ）: Python 3.15 標準ライブラリ（`unittest`, `json`, `csv`, `hashlib`）と **NumPy 2.5.5**（BSD-3-Clause、ローカル評価のみ。Android には非同梱）。既存 Java は外部依存ゼロ・標準ライブラリのみ。
  - 自作再実装: CART 決定木、閾値ルールリスト（アルゴリズムは古典的手法。特定 OSS のコードコピーではない。評価専用で Android 非搭載）。
  - 不採用: scikit-learn（環境に無く、新規依存・ライセンス確認・セットアップを避けるため不採用）、TensorFlow/ONNX Runtime 等（627 パラメータの行列演算に不要、APK 容量・依存増を避ける）、外部辞書/学習済み重み（新規ライセンスなし）。
  - ライセンス上の注意: 追加したコード・データはこのリポジトリの既存方針に従う合成物で、第三者素材・モデル重み・有料 API は追加していない。既存の `ASSET_LICENSE.md` / `THIRD_PARTY_NOTICES.md` は未変更。`ApiUsage.java` の価格表は既存コードの記録を参照した。NumPy は開発環境ツールであり APK に含まれない。
- **再現手順:** `REPRODUCE.md` 参照（コマンド、環境、SHA-256、Java/Python テスト、注意点）。

---

## 11. 残存不具合・未検証・次の判断

### 残存不具合・リスク
1. **MLP の OOD 誤発話:** `quiet_stream` 720 件で 25 件（3.47%）の SPEAK 誤発火。`long_quiet` 全体で 34 件。学習分布の静穏域と異なる組合せで発話確率が高くなる。
2. **重要機会の小幅悪化:** 同一生成分布で Legacy 比 +1.54pt（`test_clean`）/ +0.35pt（音響欠落）。独立評価では 0% 見逃しだが、過剰発話 187/607 件（30.8%）が残る。
3. **無言身体反応の過多・反復:** 生の SILENT 40.1%、同一ヒント 30 秒以内 94.5%、`NOD_LISTENING` が 0.1% しか出ない。提示前フィルタ（20 秒/60 秒で 6.82 回/10 分）を入れても実機での体感・うるささは未評価。`pickEmbodiedHint` の優先順位は感情競合・読書場面で不一致（整合率 75.5%）。
4. **評価の合成依存:** 独立評価も作者 1 名の合成データ。オラクルが MLP より高い（0.8896 vs 0.8356）ため、実人間の期待行動との差は不明。`test_clean` の数値を実性能として引用しないこと。
5. **インターフェース未実装:** Stage 8/Phase 13/EmbodiedBody との実配線、SHADOW 収集、提示フィルタ、入力サニタイズは文書契約のみ。Android 本体は未変更。
6. **グローバルカウンタ:** `SpontaneousSpeechGate` の SHADOW カウンタは static `AtomicLong`。複数セッション/テストで共有されるため reset 漏れに注意。
7. **SHADOW のヒント取扱い:** `evaluate(..., SHADOW, legacy)` の戻り値 `Outcome` は `decision=legacy` だが `embodiedHint` には蒸留側ヒントが入る。**SHADOW でヒントを身体に流すと既存挙動が変わる**ため、統合側で `mode==DISTILLED` のときだけ身体へ反映する。
8. **入力検証:** Java ゲートは NaN/範囲外を内部でクランプしない。統合アダプタで `0..1` クランプ・非有限→0 を必須とする。
9. **API 費用:** すべて推定。実トークン、実際の prefix-cache ヒット率、非ゲート比率、実請求額は未測定。

### 未検証（実機・人手）
- Motorola edge 40 での実 `Stage 8` 出力（S8-CNN/HGB8/音響）・Phase 13 認知イベントからの 22 特徴生成レイテンシと欠損挙動。
- 実 `EmbodiedBody`（Mode B/HYBRID、WebP 実描画、口形優先）との接続、提示前フィルタ後の体感頻度・反復・口形影響。
- 電池、発熱、PSS/メモリ、APK サイズ増（推定数 KB）、長時間セッション安定性。
- 実 SHADOW データ収集（仕様は本ブランチで定義済みだがデータ 0 件）。実人間による自然さ・うるささ・重要機会の主観評価。
- 実 DeepSeek API の課金・レイテンシ・品質（0 回・$0）。

### 推奨する次の統合手順（要約）
1. 統合ブランチで `INTEGRATION_HANDOFF.md` に従い `Mode.LEGACY` のまま接続（挙動不変）。
2. 開発者設定のみ `Mode.SHADOW` を有効化し、`SHADOW_EVALUATION_SPEC.md` の最小スキーマで実機データを収集（生画面/音声なし）。
3. 実機で `visual_event_score`・`media_dialogue`・`audio_available` 等の由来が機能するか、欠損時 0 埋めで過剰発話が増えないか、SHADOW の一致率・回避 API・見逃し候補を監査。
4. 問題（特に静穏時の誤発話、重要機会見逃し）を追加学習またはルール見直しで修正し、独立評価と SHADOW で再検証。その後にのみ `DISTILLED` を段階オプトイン（標準有効化は別判断）。
5. 本ブランチの作業はここで停止し、新規研究は自動開始しない。

---

## 12. 完了条件チェック（並行開発・品質保証指示への回答）

| 項目 | 状態 |
|---|---|
| 最終コミット・push 先 | 本ブランチ `feature/spontaneous-speech-policy-distillation` を `origin` へ push（`d7722e3`, `38d4ad5` + 追加評価・文書コミット。詳細は最終報告/`git log`）。force push なし、既存タグ未変更。 |
| 実装済み機能 | 既存成果の保存＋評価一式（独立データ 2,500 行、比較・リーク・無音身体・機会喪失・API 費用の各スクリプト/レポート、SHADOW スキーマ/検証器、統合引き継ぎ・再現文書）。Android 本体は未変更。 |
| テスト成功・失敗・未実施件数 | Python unittest **6 成功 / 0 失敗 / 0 スキップ**。Java テスト **2 プログラム全通過**（Gate parity 32/32・安全・SHADOW・24h ベンチ、Bridge）。評価スクリプト 6 本すべて成功。Android/実機テスト・実 API テストは **未実施**（0 件）。 |
| 性能測定結果 | Java 推論 p50 1.30〜2.30 µs / p95 4.60 µs（24h ベンチ、実行ごとに変動）。独立評価 MLP Acc 0.8356 / Macro-F1 0.8325 / ECE 0.0912。同一生成分布 0.9750 / 0.9682 から低下（過大推定）。詳細は §2〜§9。 |
| 残存不具合 | 静穏時誤発話 25/720、同一生成分布の重要機会見逃し +1.54pt、無言身体反応の過多・反復・ヒント優先順位、合成評価依存、SHADOW ヒント誤用リスク、入力検証・グローバルカウンタ注意（§11）。 |
| 他ブランチとの統合手順 | `INTEGRATION_HANDOFF.md`（Mode.LEGACY 既定→SHADOW→検証後 DISTILLED、特徴マッピング、競合ファイル、停止/削除フック、テスト観点）。 |
| OSS 採用・不採用理由・ライセンス | §10 の通り。NumPy は評価のみ（BSD-3）、Android 追加依存なし、scikit-learn/ONNX 不採用、第三者素材追加なし。 |
| 実機検証が必要な項目 | Stage8/Phase13 実特徴抽出、実 EmbodiedBody 連携・提示フィルタ、電力/発熱/メモリ/APK、実 SHADOW 収集、人手評価、実 DeepSeek 費用/品質（§11）。 |
