# SPEECH_POLICY_EVALUATION — Phase 14 自発発話ポリシー追加評価

- **基準:** `5f7cd87`（`spontaneous-speech-gate/ADOPTION_EVALUATION_REPORT.md`、独立評価セット `spontaneous-speech-gate/evaluation/independent_eval.csv`）
- **制約:** 有料 API **0 回 / $0**、GPU 学習なし、CPU のみ、既存研究ブランチ・既存独立評価セットは**学習・調整に不使用**（読取のみ）。既存ファイルは未変更で、新規データ・スクリプトは `engawa/tools/phase14/` に追加。
- **成果物:** `tools/phase14/{phase14_policy_data.py,phase14_policy_lib.py,phase14_policy_eval.py,phase14_parity_extend.py,phase14_policy_metrics.json}`、`tools/phase14/data/{tuning_eval.csv,final_eval.csv,manifest.json}`、`app/src/test/resources/phase14/hybrid_parity_vectors.json`、Java 候補 `dev/engawa/policy/HybridSpontaneousSpeechPolicy.java` と `HybridSpontaneousSpeechPolicyTest`。
- **注意:** データはすべて合成（新規作成 CSV と教師オラクルの合成セッション）。以下の数値は JVM / オフライン評価結果であり、実機・実利用での精度・削減率・自然さではない。

## 1. データ分離（学習・調整と最終評価の非交差）

| データ | 行数 | 生成・由来 | 用途 | SHA-256 |
|---|---:|---|---|---|
| `data/tuning_eval.csv` | 2,500 | 新規合成（seed base 5100、authoring seed 5101–5107） | **調整のみ** | `94b401f9d36c810a51df062c06f22dd9baba1f24a3a59fabed617a1278df3a15` |
| `data/final_eval.csv` | 2,500 | 新規合成（seed base 6100、authoring seed 6101–6107、tuning と非交差） | **最終評価のみ**（パラメータ凍結後） | `d74c01c0151326e6a73a22754d6a33aa4086f25d084094bd92453329fed5543f` |
| `final_eval_audio_dropped` | 2,500 | 上記 final_eval の音響特徴を 0 化（音響欠落シナリオ） | 最終評価 | 上記から導出 |
| `teacher_tuning`（seed 7001, 7101） | 4,000 | `teacher_dataset.generate_sessions(40,50,seed)` | **調整のみ** | スクリプト固定 |
| `teacher_final`（seed 7201） | 2,000 | 同上（final 専用 seed） | 最終評価のみ | スクリプト固定 |
| `locked_5f7_independent` | 2,500 | `spontaneous-speech-gate/evaluation/independent_eval.csv`（`5f7cd87`、既存独立評価） | **読取のみ・最終評価** | 既存ファイル未変更 |
| `original_test_clean` / `test_audio_dropout` | 2,000 / 2,000 | `5f7cd87` の `eval_common.original_data()`（既存 test split） | **読取のみ・最終評価** | 既存研究データ未変更 |

各 CSV は `quiet_stream` 720 行（全活動、正解 IGNORE）、`narrative`・`comeback`・`conflict`（conflicting emotion を含む）・`unseen` の各カテゴリを持ち、重要機会（`important_opportunity=1`、正解 SPEAK）を 420 行含む。既存 test_clean/dropout・教師データ・locked 5f7 はハイパーパラメータ選択に一切使っていない。`phase14_parity_extend.py` は凍結済みパラメータの Java parity 用ベクタを final/locked/teacher 7201 から追加選択するだけで、再調整は行わない（`hybrid_parity_vectors.json` は 48 → 56 ベクタ、内訳: base 37、quiet_suppress 11、narrative_preserve 6、ambivalent_downgrade 2）。

## 2. 比較したポリシー

| 名前 | 内容 |
|---|---|
| `legacy_heuristic` | 既存 `SpontaneousSpeechGate.legacyHeuristic` 相当（`importance`/`novelty`/`salience` のルール） |
| `synthetic_oracle` | 教師オラクル（合成セッションの正解ラベル生成器） |
| `decision_tree_cart` | 既存 `baselines_eval.DecisionTree(max_depth=7, min_samples_leaf=10)` を元の train split で学習（5f7 と同一設定） |
| `distilled_mlp_raw` | 蒸留 22→H→3 MLP の argmax（627 float パラメータ、`SpontaneousSpeechGateWeights`） |
| `distilled_mlp_guarded` | 上記＋`SpontaneousSpeechGate.inferDistilled` の決定論的安全ガード（duplicate→IGNORE、user_speaking→SPEAK 禁止、budget<0.15→SPEAK 禁止） |
| `rule_mlp_hybrid` | **Phase 14 新候補**。`distilled_mlp_guarded` の決定を入力に 3 つの決定論ルールを適用（下記） |

### 2.1 ルール＋MLP ハイブリッド（`HybridSpontaneousSpeechPolicy`）

`SpontaneousSpeechGate` 本体・32 ベクタ parity・安全ガードは**不変**。新クラスは封印候補で、製品設定・`resolveMode`・SHADOW からは到達しない。ルールは以下の順に適用（`narrative = payoff>0.5 || prediction>0.5 || correction>0.5`、`blocked = user_speaking>0.5 || duplicate>0.5 || budget<0.15`）:

1. **quiet_suppress:** `!narrative && visual<0.24 && audioCue<0.18 && occIntensity<0.22 && occArousal<0.20 && expectationGap<0.14 && tense<0.25 && mediaDialogue<0.30` → **IGNORE**（静かな配信・読書・待機での誤 SPEAK を抑制）。
2. **narrative_preserve:** `narrative && !blocked && tense<0.45 && mediaDialogue<0.65 && base != SPEAK` → **SPEAK**（明示的な伏線回収・予測的中/外れ・訂正を、明瞭な窓で取りこぼさない）。
3. **ambivalent_downgrade:** `!narrative && !blocked && base == SPEAK && occIntensity>=0.65 && occValenceAbs>=0.55 && occArousal<=0.58 && tense<=0.55 && mediaDialogue<=0.55` → **SILENT_EMBODIED**（`embodied_ready>0.5`）または **IGNORE**（感情が高強度・両価的で未解決のとき過剰発話しない）。

調整値（**tuning_eval + teacher seeds 7001/7101 のみ**で選択、凍結）: `qv=0.24, qi=0.22, qr=0.20, qe=0.14, qd=0.30, qt=0.25, nt=0.45, nd=0.65, ci=0.65, cv=0.55, ca=0.58`。Java 定数と Python `HybridParams` の一致は `HybridSpontaneousSpeechPolicyTest.paramsMatchFrozenPythonTuning` で検証。Java/Python の決定一致は 56 ベクタ全一致（`javaMatchesPythonReferenceForAllParityVectors`、7 テスト中 7 成功）。ヒント選択は Phase 4 の `pick_hint_v2`（tense > dialogue > reading > surprise > empathy > presence）と同じ。

## 3. 全体結果（Accuracy / Macro-F1 / SPEAK 数 / 静かストリーム誤発話 / 重要機会見逃し / 危険 SPEAK 率 / 無駄 API 呼出）

### 3.1 新規調整・最終評価（2,500 行）

| データ | モデル | Acc | Macro-F1 | SPEAK | quiet FP (720) | 重要見逃し | unsafe SPEAK | wasted API |
|---|---|---:|---:|---:|---:|---:|---:|---:|
| tuning_eval | legacy_heuristic | 0.5592 | 0.4892 | 1,274 | 0/720 | 0/420 (0.00%) | 0.2471 | 854 |
| tuning_eval | synthetic_oracle | 0.9088 | 0.8933 | 614 | 0/720 | 0/420 | 0.0000 | 194 |
| tuning_eval | decision_tree_cart | 0.8324 | 0.8381 | 457 | 0/720 | 40/420 (9.52%) | 0.0349 | 77 |
| tuning_eval | distilled_mlp_raw | 0.8580 | 0.8544 | 584 | 19/720 | 0/420 | 0.0000 | 164 |
| tuning_eval | distilled_mlp_guarded | 0.8580 | 0.8544 | 584 | 19/720 | 0/420 | 0.0000 | 164 |
| tuning_eval | **rule_mlp_hybrid** | **0.8788** | **0.8791** | 533 | **0/720** | **0/420** | 0.0000 | **113** |
| final_eval | legacy_heuristic | 0.5672 | 0.5008 | 1,277 | 0/720 | 0/420 | 0.2471 | 857 |
| final_eval | synthetic_oracle | 0.9024 | 0.8871 | 626 | 0/720 | 0/420 | 0.0000 | 206 |
| final_eval | decision_tree_cart | 0.8236 | 0.8277 | 444 | 0/720 | 53/420 (12.62%) | 0.0262 | 77 |
| final_eval | distilled_mlp_raw | 0.8540 | 0.8520 | 577 | 17/720 | 0/420 | 0.0000 | 157 |
| final_eval | distilled_mlp_guarded | 0.8540 | 0.8520 | 577 | 17/720 | 0/420 | 0.0000 | 157 |
| final_eval | **rule_mlp_hybrid** | **0.8724** | **0.8741** | 531 | **0/720** | **0/420** | 0.0000 | **111** |
| final_eval_audio_dropped | legacy_heuristic | 0.5672 | 0.5008 | 1,277 | 0/720 | 0/420 | 0.2471 | 857 |
| final_eval_audio_dropped | synthetic_oracle | 0.8812 | 0.8629 | 688 | 0/720 | 0/420 | 0.0000 | 268 |
| final_eval_audio_dropped | decision_tree_cart | 0.8224 | 0.8259 | 448 | 0/720 | 53/420 (12.62%) | 0.0262 | 81 |
| final_eval_audio_dropped | distilled_mlp_raw | 0.8312 | 0.8237 | 650 | 17/720 | 0/420 | 0.0000 | 230 |
| final_eval_audio_dropped | distilled_mlp_guarded | 0.8312 | 0.8237 | 650 | 17/720 | 0/420 | 0.0000 | 230 |
| final_eval_audio_dropped | **rule_mlp_hybrid** | **0.8576** | **0.8535** | 584 | **0/720** | **0/420** | 0.0000 | **164** |

### 3.2 locked 5f7 独立評価・既存テスト・教師セッション

| データ | モデル | Acc | Macro-F1 | SPEAK | quiet FP | 重要見逃し | unsafe SPEAK | wasted API |
|---|---|---:|---:|---:|---:|---:|---:|---:|
| locked_5f7_independent (2,500) | legacy_heuristic | 0.5616 | 0.4888 | 1,278 | 0/720 | 0/420 | 0.2500 | 858 |
| | synthetic_oracle | 0.8896 | 0.8729 | 659 | 0/720 | 0/420 | 0.0000 | 239 |
| | decision_tree_cart | 0.8228 | 0.8338 | 426 | 0/720 | 46/420 (10.95%) | 0.0147 | 52 |
| | distilled_mlp_guarded | 0.8356 | 0.8325 | 607 | **25/720** | 0/420 | 0.0000 | 187 |
| | **rule_mlp_hybrid** | **0.8628** | **0.8646** | 539 | **0/720** | **0/420** | 0.0000 | **119** |
| original_test_clean (2,000) | legacy_heuristic | 0.4895 | 0.4482 | 1,045 | n/a | 6/259 (2.32%) | 0.1837 | 774 |
| | synthetic_oracle | 1.0000 | 1.0000 | 278 | n/a | 0/259 | 0.0000 | 0 |
| | decision_tree_cart | 0.9125 | 0.8959 | 280 | n/a | 27/259 (10.42%) | 0.0163 | 48 |
| | distilled_mlp_guarded | **0.9750** | **0.9682** | 274 | n/a | 10/259 (3.86%) | 0.0000 | **14** |
| | **rule_mlp_hybrid** | 0.9655 | 0.9556 | 310 | n/a | **0/259 (0.00%)** | 0.0000 | 41 |
| original_test_audio_dropout (2,000) | legacy_heuristic | 0.5255 | 0.4739 | 1,045 | n/a | 6/283 (2.12%) | 0.1837 | 737 |
| | synthetic_oracle | 1.0000 | 1.0000 | 319 | n/a | 0/283 | 0.0000 | 0 |
| | decision_tree_cart | 0.9190 | 0.9026 | 290 | n/a | 29/283 (10.25%) | 0.0163 | 36 |
| | distilled_mlp_guarded | **0.9750** | **0.9693** | 312 | n/a | 7/283 (2.47%) | 0.0000 | **14** |
| | **rule_mlp_hybrid** | 0.9660 | 0.9578 | 339 | n/a | **0/283 (0.00%)** | 0.0000 | 36 |
| teacher_tuning (4,000) | legacy_heuristic | 0.5020 | 0.4731 | 2,019 | n/a | 15/537 (2.79%) | 0.1934 | 1,469 |
| | synthetic_oracle | 1.0000 | 1.0000 | 568 | n/a | 0/537 | 0.0000 | 0 |
| | decision_tree_cart | 0.9113 | 0.8928 | 623 | n/a | 51/537 (9.50%) | 0.0107 | 137 |
| | distilled_mlp_guarded | **0.9798** | **0.9762** | 565 | n/a | 14/537 (2.61%) | 0.0000 | **20** |
| | **rule_mlp_hybrid** | 0.9607 | 0.9499 | 659 | n/a | **3/537 (0.56%)** | 0.0000 | 105 |
| teacher_final (2,000) | legacy_heuristic | 0.4850 | 0.4543 | 1,002 | n/a | 11/240 (4.58%) | 0.2058 | 757 |
| | synthetic_oracle | 1.0000 | 1.0000 | 259 | n/a | 0/240 | 0.0000 | 0 |
| | decision_tree_cart | 0.9065 | 0.8817 | 282 | n/a | 27/240 (11.25%) | 0.0089 | 69 |
| | distilled_mlp_guarded | **0.9815** | **0.9770** | 251 | n/a | 9/240 (3.75%) | 0.0000 | **6** |
| | **rule_mlp_hybrid** | 0.9645 | 0.9521 | 299 | n/a | **0/240 (0.00%)** | 0.0000 | 47 |

（`distilled_mlp_raw` は全データで `distilled_mlp_guarded` と同一の予測・指標だったため、表では guarded に集約。正確な値は `phase14_policy_metrics.json` に両方記録。）

## 4. シナリオ別の確認（final_eval / locked 5f7）

| シナリオ | legacy Acc (SPEAK) | oracle Acc (SPEAK) | MLP+guard Acc (SPEAK) | hybrid Acc (SPEAK) |
|---|---|---|---|---|
| final: conflict | 0.298 (425) | 0.854 (162) | 0.794 (119) | **0.832 (100)** |
| final: quiet | 0.8444 (24) | 0.9767 (3) | 0.9278 (22) | **0.9467 (5)** |
| final: narrative | 0.590 (230) | 0.8933 (172) | 0.850 (169) | 0.850 (169) |
| final: comeback | 0.4333 (200) | 0.780 (138) | 0.750 (130) | 0.750 (130) |
| final: unseen | 0.404 (398) | 0.896 (151) | 0.846 (137) | **0.866 (127)** |
| locked: conflicting_emotion | 0.306 (425) | 0.816 (189) | 0.756 (135) | **0.826 (100)** |
| locked: long_quiet | 0.8333 (23) | 0.9833 (3) | 0.9278 (34) | **0.9556 (9)** |
| locked: foreshadow_payoff | 0.580 (230) | 0.860 (175) | 0.800 (181) | 0.800 (181) |
| locked: game_comeback_win | 0.4233 (200) | 0.770 (134) | 0.7233 (130) | 0.7233 (130) |
| locked: unseen_scene | 0.400 (400) | 0.884 (158) | 0.838 (127) | **0.854 (119)** |

- **quiet_stream 誤発話:** MLP+guard は final 17/720・locked 25/720 だったが、ハイブリッドは両方 0/720。final の quiet カテゴリ SPEAK も 22→5（oracle 3）、locked long_quiet は 34→9（oracle 3）。
- **重要機会の見逃し:** teacher_final 9/240 (3.75%)→0、original test_clean 10/259 (3.86%)→0、audio_dropout 7/283 (2.47%)→0。ルール 2（narrative_preserve）が base MLP の見逃しを回復した。一方、合成/教師データでの **全体 Accuracy は MLP+guard が上回る**（§5 の失敗・トレードオフ参照）。
- **音響欠落:** final_eval_audio_dropped で hybrid 0.8576/0.8535（MLP 0.8312/0.8237）、original audio_dropout で重要見逃し 0（MLP 7/283）。音響が落ちても視覚・文脈・OCC だけで静かストリームを誤発話しない。
- **非重要への過剰発話:** quiet FP 0/720、wasted API 111（final）/119（locked）/41（original clean）。legacy の wasted は 857/858/774。oracle の SPEAK 数 626 に対し hybrid 531、MLP 577 で、hybrid の方が過剰 SPEAK は少ない。
- **感情競合:** final conflict Acc 0.832（MLP 0.794、legacy 0.298）、locked conflicting_emotion 0.826（MLP 0.756、legacy 0.306）。ambivalent_downgrade により高強度・両価値の未解決場面で SPEAK を抑え、SILENT_EMBODIED または IGNORE に落とす。
- **合成過適合の兆候:** teacher_final / original clean / audio_dropout では hybrid の Accuracy・Macro-F1 が MLP+guard より低い（例: original clean 0.9655/0.9556 vs 0.9750/0.9682）。重要機会見逃しは 0 だが SPEAK 数が MLP より増えており（310 vs 274）、narrative_preserve が合成教師の「明示ナラティブ」に強く適合している可能性がある。実データでの精度・見逃し・過剰発話は未検証。

## 5. 既知の失敗・未達・意思決定

1. **original test_clean / audio_dropout の Accuracy・Macro-F1 は MLP+guard より低い**（clean: -0.95pt Acc / -1.26pt F1、dropout: -0.90pt / -1.15pt）。重要見逃し 0 を優先してルール 2 を残すかは実機データで判断すべきで、本ブランチでは**製品ポリシーとして採用しない**（封印候補）。このトレードオフは `phase14_policy_metrics.json` と本表に明記。
2. **合成データのみ:** 全 8 データセットが合成/教師セッション/既存合成 split。実機の SHADOW ログ・人手評価・実利用の学習は 0 件。synthetic oracle は教師ラベル生成器であり実世界の正解ではない。
3. **`DISTILLED` / ハイブリッドは製品設定から選択不可のまま:** `SpontaneousSpeechIntegration.resolveMode` は LEGACY/SHADOW のみを返し、`HybridSpontaneousSpeechPolicy` は product 経路から未呼び出し。既定は LEGACY。SHADOW は仕様（`5f7cd87`）どおり `SpontaneousSpeechGate.inferDistilled`（ベース MLP+ガード）を比較し、ハイブリッドは比較対象に含めていない。将来ハイブリッドを DISTILLED に採用する場合は、SHADOW の評価対象切替を別承認で行う必要がある。
4. **Java parity の範囲:** ハイブリッドは 56 ベクタ（`phase14/hybrid_parity_vectors.json`）と追加ルール単体テストで Java と Python の一致を確認。`SpontaneousSpeechGate` の 32 ベクタ parity は `SpontaneousSpeechGateContractTest` で不変のまま成功。
5. **再現コマンド:** `cd engawa/tools/phase14 && python phase14_policy_data.py && python phase14_policy_eval.py && python phase14_parity_extend.py`。Python 側は既存リポジトリ内の評価コードと既存の `numpy` のみを使用する（新規外部依存なし）。データ生成・ハイブリッド評価は CPU・短時間。再実行で `data/*.csv`・`phase14_policy_metrics.json`・`hybrid_parity_vectors.json` が再生成される。既存の `spontaneous-speech-gate/evaluation/*` は読むだけで書き換えない。
