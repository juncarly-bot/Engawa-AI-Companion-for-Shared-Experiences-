# Stage 3 教師ラベル品質レポート（Phase 8）

## 1. 実施内容
- スクリプト: `scripts/prep_stage3_gpu_inputs.py`（入力生成）、`gpu/stage3_teacher_labels_v2.py`（L4 実行）、`scripts/run_teacher_quality_distill.py`（監査・蒸留）。
- 入力: `data/teacher_quality_items.jsonl` 500 件 = Stage2 既存ユニーク 314 件（`old`）＋ Stage3 合成開発コーパス 16 ジャンルから抽出した 186 件（`new`）。
- モデル: `Qwen3-VL-8B-Instruct`、bf16、`device_map={"":0}`、greedy、max_new_tokens=100。L4 1 セッション。
- 改善プロンプト v2 の要点:
  - `importance` 0-100（物語/ゲーム状態・目標・関係・危険・伏線・結果・重要数値を高く、日常移動・環境説明・定型 UI を低く）
  - `emotion` 0-100
  - `reaction`: `silent / gesture / short_comment / question / recall / abstain`（情報不足なら abstain）
  - `remember`: **後で役立つ永続的事実のみ true**（人物同一性・目標・約束・手がかり・伏線・結果・明示的嗜好）。挨拶・環境説明・一時的 UI・定型観測は false。
  - `confidence` 0-100 を追加。
- 出力: `gpu/outputs/stage3_teacher_labels_v2.jsonl`（500 行）、`gpu/outputs/stage3_teacher_v2_metrics.json`、`gpu/l4_teacher_v2.log`。
- **人手ゴールドは存在しない**。したがって教師の正解率・誤り率は測定不能であり、以下は v1-v2 一致・分布・バイアス変化の監査である。

## 2. 実行コスト・速度（L4 実測）
| 指標 | 値 |
|---|---|
| 有効 JSON / 全件 | **500 / 500（1.000）** |
| 平均レイテンシ / p95 | **1.84 秒/件 / 1.92 秒** |
| トークン速度 | 13.99 tok/s |
| ピーク割当 VRAM | 16,830.8 MB |
| モデルロード | 81.9 秒 |
| 総実行時間（500 件＋ロード） | 1,007.1 秒（16.8 分） |

- Stage2 v1（別プロンプト・254 件 710.1 秒 = 2.47 秒/件、14.88 tok/s）と比較し、v2 は短い JSON 出力のため約 25% 高速。JSON 妥当率も 100%。

## 3. ラベル分布
| グループ | n | remember=true | importance 平均 | confidence 平均 | reaction 分布 |
|---|---|---|---|---|---|
| old314（Stage2 既存） | 314 | **.5096** | 36.74 | 73.57 | silent 186, short_comment 114, abstain 1, question 9, gesture 1, recall 3 |
| new186（合成多様） | 186 | **.2796** | 34.06 | 76.48 | silent 153, short_comment 32, question 1 |
| 全体 | 500 | .4240 | — | — | silent 339, short_comment 146, question 10, recall 3, gesture 1, abstain 1 |

## 4. v1 vs v2 比較（共通 314 件）
| 指標 | v1 | v2 | 変化・一致 |
|---|---|---|---|
| remember=true 率 | **.9299** | **.5096** | −42.0pt（過剰バイアス低減） |
| remember 一致率 / Cohen κ | — | — | .5732 / **.1322** |
| 非 silent 率 | .7006 | .4058（abstain 除外） | −29.5pt |
| reaction 一致率 / Cohen κ（abstain 除外） | — | — | .6613 / **.3701** |
| v2 abstain 率 | — | .0032（1 件） | — |
| importance Spearman 相関 | — | — | .559 |

- **v1 の最大の問題は remember=true が 93.0% と過剰**だったこと。v2 は 51.0% に下げ、多様な合成観測では 28.0% まで下がった。プロンプト改善は狙い通り remember バイアスを大きく低減した。
- 一方で v1-v2 の一致は κ .13（remember）／.37（reaction）と低く、プロンプト変更で判断基準が大きく変わったことを示す。どちらが正しいかを人手ゴールドなしで決めることはできない。
- `abstain` は 500 件中 1 件のみで、保留基準はまだ十分機能していない（データの多くが自己完結的な観測文のため）。
- v2 の信頼度平均は 73.6〜76.5 と高めで、十分に較正されているとは言えない（ゴールドなしのため ECE は算出不能）。

## 5. 知見
- v2 プロンプトは JSON 妥当性 100%・速度・remember 率の妥当化で改善。**教師ラベルの過剰 remember バイアスは Stage2 の重大な問題であり、v2 で緩和された**。
- ただし v2 が「正しい」保証はなく、v1/v2 の不一致の大きさは、教師出力をそのまま正解として蒸留・評価することの危険を示す。
- 500 件の範囲では 5000〜15000 件への拡張判断は保留（Phase 8 の条件「改善確認後のみ拡張」に対して、改善は確認できたが人手検証・OOD 汎化が弱いため大規模拡張は見送り）。

## 6. 未実施・限界
- 人手ゴールド評価・複数アノテータ一致度は未実施。
- 5000〜15000 件のラベル拡張は未実施。
- 教師出力はモデル生成であり、実作品の真の重要度・記憶価値を保証しない。
