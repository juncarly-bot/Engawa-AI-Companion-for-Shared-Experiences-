# PERSONAL_ADAPTATION_REPORT.md — 個人適応システム

対象: `java/src/dev/engawa/cognitive/adapt/PersonalAdaptation.java`,
`java/bench/dev/engawa/cognitive/adapt/AdaptationBenchmark.java`,
`java/test/dev/engawa/cognitive/adapt/AdaptationTest.java`, `results/adaptation/adaptation_eval.json`。
すべて **合成ユーザー・合成インタラクション**（実ユーザー・個人情報なし）。

## 1. 学習対象と実装

| 学習対象 | 実装 |
|---|---|
| 好きな作品・ジャンル / 興味 | categorical preference domain (`favorite_genre`, `humor_style`, etc.) |
| 会話頻度の好み | domain `conversation_frequency`。明示設定のみ優先。無反応は証拠にしない |
| 得意・不得意 | adaptive learning module (BKT/IRT) 側で扱う（ADAPTIVE_LEARNING_REPORT） |
| ユーモア / 集中時の接し方 / 感情表現 / 説明の詳しさ | `humor_style`, `focus_interaction`, `emotional_expression`, `explanation_detail` domains + contextual bandit (focus/busy/evening/casual features) |
| 明示的訂正 | `Controller.setExplicit` / `Signal.explicit` / `correction` → 常に learned estimate を上書き (confidence 1.0, source=explicit) |

## 2. 手法比較（8 戦略）

1. `rule_based`: 重み付き多数決、最小証拠 1.0。
2. `bayesian_profile`: Dirichlet 事前 + 重み付き観測、posterior MAP、証拠量 < 2.0 または top P < .55 で棄権。
3. `confidence_weighted`: 情報源重み (direct 1.0, implicit 0.4, feedback 0.8) × 信頼度の重み付き票。
4. `ema`: 逐次 EMA (α=0.25) で忘却。
5. `time_decay`: 半減期 90 日の指数的減衰重み付き多数決。
6. `adwin_bayesian`: 簡易 ADWIN 風（最近/過去半分の重み付き支持率差を Hoeffding 風閾値
   `sqrt(ln(4n/delta)/(2m))` で検定し、変化検出時に古い半分を破棄）＋ window 内 Bayesian MAP。
   完全な ADWIN2 ではなく simplified two-window 版であることを明記。
7. `contextual_bandit_linucb`: 腕別リッジ回帰 LinUCB（context = [1, focus, busy, evening, casual]）。
8. `discounted_linear_thompson`: Discounted Linear Thompson Sampling（γ=0.98, prior λI を保持して減衰、
   Thompson sampling は Cholesky）。再現性のため乱数 seed 固定。

全戦略を `Controller` でラップし、以下を強制:
- 明示設定の常時優先（`predict` は explicit を最優先）
- 非応答/沈黙 (`nonresponse`, `silence`, `ignore`) は戦略に渡さずカウントのみ
- pause 中は observe を無視
- delete(domain/value) で該当値を隠し、explicit も削除
- inspect で explicit / hidden / paused / strategy 状態 / 監査ログ / AI 人格を返す
- AI 人格 `aiPersonality` は観測で変更されず、`user_profile` キー書き込みを拒否

## 3. 評価結果（`results/adaptation/adaptation_eval.json`）

### 3.1 静的 6 ドメイン・30 ユーザー・120 日（各ユーザー毎日 direct/implicit/noise/nonresponse）

| strategy | answered accuracy | coverage | multiclass Brier | nonresponse ignored |
|---|---:|---:|---:|---:|
| rule_based | 1.000 | .9622 | .0107 | 全件 |
| bayesian_profile | 1.000 | .8667 | .0633 | 全件 |
| confidence_weighted | 1.000 | .9172 | .0102 | 全件 |
| ema | 1.000 | .9856 | .0175 | 全件 |
| time_decay | 1.000 | .9528 | .0110 | 全件 |
| adwin_bayesian | 1.000 | .9300 | .0587 | 全件 |
| contextual_bandit_linucb | .9994 | .9700 | .0464 | 全件 |
| discounted_linear_thompson | .9950 | .9972 | .0523 | 全件 |

- 静的信号が十分多いため answered accuracy は飽和。差は coverage と Brier（confidence 校正）に出る。
- Bayesian/ADWIN は最小証拠・posterior 閾値のため初期棄権が多い（coverage .87-.93）。

### 3.2 365 日ドリフト（day 90 と day 240 に真の嗜好が変化、明示なし）

| strategy | accuracy late (day 320-365) | mean recovery days | abstention first 14 days |
|---|---:|---:|---:|
| **ema** | **1.000** | **8.0** | .625 |
| **adwin_bayesian** | **1.000** | 60.0 | 1.000 |
| time_decay | .0435 | 70.7 | .625 |
| rule_based | .000 | 76.0 | .625 |
| bayesian_profile | .000 | 81.3 | 1.000 |
| confidence_weighted | .000 | 81.3 | 1.000 |
| contextual_bandit_linucb | .000 | 76.0 | .625 |
| discounted_linear_thompson | .000 | 70.7 | .500 |

- 明示訂正なしの正の証拠だけのストリームでは、忘却機構のない手法は旧嗜好に固定される。
- EMA が最速（8 日）。ADWIN 風は window 検出後 1.0 になるが、証拠が疎（~0.16 signal/day）なため検出に約 2 か月。
- Contextual bandit / DLTS は「良い腕だけ正のフィードバック」では旧腕の平均が残り、文脈なしではドリフトに弱い
  （負のフィードバックやオフポリシーな探索データが必要）。これは bandit の現実的限界として報告する。

### 3.3 文脈的嗜み（humor_style, 420 日, focus/busy/evening/casual 文脈 × 腕 3）

| strategy | contextual accuracy (4 eval contexts) |
|---|---:|
| **contextual_bandit_linucb** | **1.000** |
| **discounted_linear_thompson** | **1.000** |
| その他 6 戦略（文脈無視） | .250 |

- 文脈を考慮しない戦略は 4 文脈中 1 つしか当てられない。文脈特徴を入れた LinUCB / DLTS は 1.000。

### 3.4 安全契約（全 8 戦略で同一）

- 明示設定後の遵守率: **1.000**（explicit override、clear 後は学習へ復帰）
- 明示設定なしの反応が 40 回 nonresponse のみの新規ドメイン: 全戦略で予測棄権、nonresponse 誤学習 **0**
- pause 中の observe 無視、delete 後の値非表示、inspect の全項目、AI 人格不変（`user_profile` 書込拒否）
  → `AdaptationTest` **96/96 pass**（8 戦略 × 各契約 + DLTS 再現性 + ADWIN 変化検出 + 明示/削除）。

## 4. ユーザー制御・提言

- **採用候補**: `Controller` + `confidence_weighted`/`ema`/`time_decay`/`adwin_bayesian` をドメイン別に選択。
  安定嗜好は `bayesian_profile`（低 coverage だが保守的）、変化しやすい嗜好は `ema`、文脈依存の対人スタイルは
  `contextual_bandit_linucb`/`DLTS`。この routing は将来の課題（本ラボでは単一戦略比較）。
- **明示優先・削除・停止・検査**は全戦略で保証。UI には `inspect` の learned + explicit と audit を表示すること。
- **禁止事項の実装**: 沈黙・無反応は好意/拒絶のどちらにも数えない。AI 人格とユーザーモデルを別オブジェクトに分離。
- **万能推測の抑制**: 証拠不足で abstain（Bayesian/confidence/ADWIN は coverage を下げて過信を防ぐ）。
  閾値は目的別（例: 返答スタイルは早期学習、繊細な話題は証拠 2 以上）。
- **未課題**: 実ユーザーでの評価（プライバシー制約で実施せず）、戦略のハイパーパラメータ自動選択のための
  dev/test 分離（本評価は合成のみ、test/private なし）、戦略状態のプロセス再起動永続化（明示設定のみ永続化対応）。
