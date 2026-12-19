# EMOTION_APPRAISAL_REPORT.md — OCC / Appraisal 理論に基づく感情理解エンジン（Priority 4）

対象コード:
- `java/src/dev/engawa/cognitive/emotion/AppraisalInput.java`
- `java/src/dev/engawa/cognitive/emotion/EmotionReading.java`
- `java/src/dev/engawa/cognitive/emotion/EmotionModel.java`
- `java/src/dev/engawa/cognitive/emotion/OccAppraisalEngine.java`
- `java/src/dev/engawa/cognitive/emotion/LegacyMiruBaseline.java`（既存 Android baseline の **research re-implementation**）
- `java/src/dev/engawa/cognitive/emotion/AndroidExpressionMapper.java`（Android 接続 **spec のみ**）
- `java/test/dev/engawa/cognitive/emotion/EmotionAppraisalTest.java`
- `java/bench/dev/engawa/cognitive/emotion/EmotionAppraisalBenchmark.java`
- `results/emotion/emotion_eval.json`, `results/emotion/android_mapping.json`

> **重要な断り書き**: 評価はすべて **合成シナリオ 30 件** のみ。実ユーザー、実会話、実感情ラベル、被験者データは一切使っていない。
> 正解ラベル（dominant emotion / target intensity）は OCC・Appraisal 理論から設計した **設計ラベル** であり、人間の感情の ground truth ではない。
> Android アプリ（`engawa/`）は **読むだけで一切変更していない**。`LegacyMiruBaseline` は既存 Android ソースの挙動を研究用に純 Java で再実装した比較基準であり、Android 実機コードではない。

---

## 1. 目的と設計原則

Priority 4 の狙いは「出来事の理解（appraisal）から感情を導く」こと。既存 Engawa の感情は
`MiruEmotionDynamics`（valence/arousal の EMA + 時間減衰）と `Appraisal`（正規表現で 1 つの cue を拾い、1 つの Feeling を返す）という
**edge-cue 型** であり、以下の問いに答えられない:

- 期待していた良い結果が外れたのか（disappointment）、恐れていた悪い結果が回避されたのか（relief）といった **expectation contrast**
- 同じ行為でも、好き・信頼している相手と嫌い・警戒している相手で gratitude / anger / relief が変わるか（relationship sensitivity）
- 過去の共有体験が現在の感情を強めるか（shared history）
- 伏線の回収や予測の hit/miss が感情と驚きをどう変えるか（foreshadow / prediction）

新エンジンは次の原則で設計した:

1. **Facts と Feelings の分離**: `AppraisalInput` は観測事実と appraisal 変数のみを持ち、`OccAppraisalEngine.appraise()` は入力を **読むだけ**。
   出力 `EmotionReading` は感情強度・valence・arousal・confidence・説明であり、観測事実や fact confidence を書き換える経路を持たない。
   （テスト `facts_and_confidences_never_mutated` で入力の facts / factConfidences / map identity が不変であることを確認）
2. **説明可能性**: 各 reading は 17 感情の intensity、dominant、runner-up、margin、valence、arousal、confidence、core affect、
   contributing factors（寄与した appraisal 変数の文字列リスト）、説明文を返す。
3. **Virtual time のみ**: wall clock を使わず、呼び出し側が渡す `now`（ミリ秒）だけで半減期減衰と continuity を計算する。
4. **決定論**: 乱数なし。同じ入力・同じ時刻からは常に同じ reading。
5. **純 Java / 外部依存なし**（JDK 17）。JSON 出力は lab 既存の `dev.engawa.world.Json` を使用。

---

## 2. 理論的基盤（正確な範囲で）

- **OCC model**（Ortony, Clore & Collins, 1988, *The Cognitive Structure of Emotions*）:
  感情は「出来事（events）」「行為者による行動（agents' actions）」「対象（objects）」の 3 つの appraisal から生じる。
  - 出来事: 望ましさ（desirability）→ **joy / distress**。将来の見込み（prospect）→ **hope / fear**。
    見込みの確認・反証 → **satisfaction / disappointment / relief / fear-confirmed**。
  - 行為者の行動: 称賛可能性（praiseworthiness）→ 自分の行為なら **pride / shame**、他人の行為なら **admiration / reproach**。
  - 複合感情（OCC の compound emotions）: **gratitude** は「望ましい出来事」＋「他者の称賛に値する行為」、**anger** は「望ましくない出来事」＋「他者の非難に値する行為」。
  - 対象: 好ましさ（appealingness）→ **love / hate**。
  - OCC は surprise を基本感情に含めない。本実装でも surprise は「驚き」という短寿命の認知―感情状態として別扱いし、係数を低く・半減期を極端に短くしている。
- **Appraisal theory**（Roseman 1984/1991, Smith & Ellsworth 1985, Scherer 1984/2001, Lazarus 1991, Frijda 1986 など）:
  感情は状況の評価次元（goal relevance、expectation/probability、agency、norm compatibility、controllability/coping potential、novelty）のパターンで決まる。
  本実装はこれらの次元を `AppraisalInput` のフィールドとして明示し、各感情強度への写像を単純な数式で表現した **research reference** である。
  心理測定尺度や被験者検証を経たモデルではない。

---

## 3. API とデータ構造

```java
AppraisalInput in = new AppraisalInput().id("relief_feared_avoided")
        .goal(0.9).desire(0.4).expect(-0.8, 0.8).control(0.5, 0.5)
        .otherAction("Aoi", "user", 0.9, 0.9)   // 任意: 行為者 appraisal
        .relation(0.8, 0.8, 0.0, 0.0)           // liking, trust, wary, priorAnger
        .history("trip", 0.9, 0.7)              // 共有体験 (label, valence, weight)
        .foreshadowPayoff(0.8, 0.8)             // 伏線と回収
        .prediction("hit", 0.8, 0.9)            // "hit" | "miss" | "none"
        .fact("weather", "rain", 0.83);         // 観測事実（engine は読まない）

OccAppraisalEngine engine = OccAppraisalEngine.full();      // または ablation(name, config)
EmotionReading r = engine.appraise(in, 1_700_000_000_000L);
// r.dominant, r.intensity, r.valence, r.arousal, r.confidence, r.coreAffect,
// r.emotions (17), r.explanation, r.contributingFactors
EmotionReading later = engine.snapshot(now + 20 * 60_000L);  // 新規イベントなしで減衰状態を読む
```

### 3.1 `AppraisalInput` の主なフィールド

| 区分 | フィールド | 意味 |
|---|---|---|
| well-being | `outcomeObserved`, `goalRelevance` (0..1), `desirability` (-1..+1) | 観測済みか（false は prospect）、目標関連性、結果の望ましさ |
| expectation | `expectedDesirability` (-1..+1), `expectationProbability` (0..1) | 事前に期待/恐れていた結果の価と主観確率（P=0 で contrast 無効） |
| appraisal | `controllability`, `coping`, `novelty`, `evidenceConfidence` (0..1) | 統制可能性、対処可能性、新規性、証拠信頼度（confidence のみに影響） |
| agency | `agentAction`, `agent`（"self" か他者名）, `patient`, `actionValence`, `normCompatibility`, `praiseworthiness`（NaN なら前 2 者から導出） | 行為者・対象・行為の価・規範適合・称賛可能性 |
| relationship | `liking`, `trust` (-1..+1), `wary`, `priorAnger` (0..1), `objectSalience` (0..1) | 出来事前の対人評価 |
| shared history | `sharedHistory`（`SharedExperience(label, valence, weight)` のリスト） | 重み付き平均 H と mass `min(1, Σw/2)` に集約 |
| foreshadow | `foreshadowActive`, `foreshadowResolved`, `foreshadowValence`, `foreshadowPayoffValence` | 伏線の未回収（hope/fear を維持）と回収（payoff） |
| prediction | `predictionStatus`（none/hit/miss）, `predictionValence`, `predictionConfidence` | 予測の的中・外れシグナル |
| facts | `facts`, `factConfidences` | 観測事実と確信度。**engine は一切書き込まない** |

### 3.2 出力 `EmotionReading`

- 17 感情（固定順 = tie-break 順）: `joy, distress, hope, fear, satisfaction, disappointment, relief, fear_confirmed, gratitude, anger, pride, shame, admiration, reproach, love, hate, surprise`
- `dominant`: 最大強度の感情。最大強度 < `0.08` なら `"neutral"`（`neutral=true`）
- `intensity` = 最大感情強度（0..1）、`margin` = 最大 − 2 位、`runnerUp`
- `valence`（-1..+1）= 重み付き (positive mass − negative mass) / max(0.15, positive + negative)。
  重み: joy 1.0, hope .7, satisfaction .9, relief .9, gratitude .8, pride .8, admiration .6, love .9 /
  distress 1.0, fear .7, disappointment .9, fear_confirmed .9, anger .85, shame .85, reproach .6, hate .9。surprise は valence 重み 0。
- `arousal`（0..1）= `.12 + .33|valence| + .40 surprise + .30 min(1, fear+anger+fear_confirmed+0.5 hate) + .12 min(1, joy+relief+hope+pride+gratitude)`
- `confidence`（0..1）: neutral なら `0.08 + 0.22(1 − max/0.08)`。それ以外は
  `evidenceConfidence × (0.35 + 0.65 × margin/max) × min(1, max/0.35)`（証拠信頼度 × 明確さ × 強度）。
- `coreAffect`: `pleasant_activated / pleasant_deactivated / unpleasant_activated / unpleasant_deactivated / neutral`（valence ±0.15, arousal 0.45 境界）。

---

## 4. 感情計算モデル（`OccAppraisalEngine`）

記号: `g`=goalRelevance（clamp 0..1）, `d`=desirability（clamp −1..+1）, `pos=max(0,d)`, `neg=max(0,−d)`,
`ctrl`=controllability, `coping`, `novelty`, `E`=expectedDesirability, `P`=expectationProbability, `expOn = P > 0`（ablation で false）。

### 4.1 Well-being（観測イベント）

```
joy_base      = 0.85 · pos · g · (0.85 + 0.15·coping)
distress_base = 0.85 · neg · g · (1.15 − 0.35·coping)
```

### 4.2 Prospect（未観測イベント `outcomeObserved=false`）

```
hope = 0.85 · P · max(0,E) · g · (0.75 + 0.25·coping)
fear = 0.85 · P · max(0,−E) · g · (1.25 − 0.45·ctrl) · (1.10 − 0.20·coping)
```

### 4.3 Expectation contrast（観測済み + `expOn`）

| 事前期待 | 確認 | 反証 |
|---|---|---|
| `E > 0`（hope） | `satisfaction = 0.80 · (P·E·g) · clamp01(d / max(0.25,E)) · (0.80 + 0.20·coping)` | `disappointment = 1.00 · (P·E·g) · clamp01((E−d) / max(0.25,E)) · (1.10 − 0.20·coping)` |
| `E < 0`（fear） | `fear_confirmed = 0.95 · (P·|E|·g·(1.25 − 0.45·ctrl)) · clamp01(−d / max(0.25,−E))` | `relief = 1.25 · (P·|E|·g·(1.25 − 0.45·ctrl)) · clamp01((d−E) / max(0.25, 1−E))` |

期待通りの結果では raw な joy / distress を `(1 − 0.40·P)` 倍して抑え、satisfaction / fear_confirmed に主役を移す。
例: 期待していた良い結果が外れた場合は disappointment、恐れていた悪い結果が回避された場合は relief。

### 4.4 Surprise

```
unexpected = clamp01(|d − E| · P_eff + novelty · (1 − 0.40·P_eff))    // P_eff = expOn ? P : 0
surprise  += 0.45 · unexpected · (0.60 + 0.40·g)
```

OCC が surprise を基本感情に置かないことに合わせ、係数 0.45 と短い半減期（20 秒）で「解決感情（relief 等）より主役になりにくい」設計。

### 4.5 Attribution（行為者の行動）

`pw` = praiseworthiness（未指定なら `0.5·actionValence + 0.5·normCompatibility`）。`praise = max(0,pw)`, `blame = max(0,−pw)`。

- **自分（agent = "self"）**:
  `pride = 0.90 · praise · g · (0.70 + 0.30·coping)`、`shame = 0.90 · blame · g · (1.10 − 0.30·coping)`
- **他者**:
  - `expectedPraise = clamp01(0.50 + 0.50·(0.5·liking + 0.5·trust − 0.5·wary))`、`contrast = |pw − expectedPraise|`
  - `admiration = 0.50 · praise · (0.75 + 0.25·contrast + 0.20·novelty)`、`reproach = 0.50 · blame · (同)`
  - `gratitude = 1.05 · praise · pos · (0.55 + 0.45·warmth)`、`anger = 1.20 · blame · neg · (0.55 + 0.45·grudge)`
  - blame がある場合 `distress *= (1 − 0.35·blame)`（怒りが説明する分だけ素の不快を減らす）
  - relief が存在する場合 `relief *= (0.80 + 0.25·warmth + 0.10·praise)`（助けてくれた相手への安堵の増幅）

### 4.6 Relationship / shared history / object appraisal

```
warmth = clamp01(0.50 + 0.35·liking + 0.25·trust − 0.30·wary + 0.30·max(0,H)·hMass − 0.10·priorAnger)
grudge = clamp01(0.25 − 0.20·liking + 0.20·wary + 0.30·priorAnger + 0.35·max(0,−H)·hMass − 0.10·trust)
love = 0.90 · objectSalience · (0.10 + 0.75·warmth)
hate = 0.90 · objectSalience · (0.10 + 0.75·grudge)
```

`H` = 共有体験の重み付き平均 valence（−1..+1）、`hMass = min(1, Σweight / 2)`。
共有体験は `warmth / grudge` 経由で gratitude / anger / love / hate を変えるほか、直接 `joy += 0.25·hMass·max(0,H)·g`、
`distress += 0.25·hMass·max(0,−H)·g` の resonance を持つ。ablation で relationship を切ると
`warmth=0.5, grudge=0.3, expectedPraise=0.5` の定数になり、love/hate は 0 になる。

### 4.7 Foreshadow / prediction シグナル（`useForeshadowPrediction`）

- 未回収 foreshadow: `valence>0` → `hope += 0.45·valence·g`、`valence<0` → `fear += 0.45·|valence|·g·(1.10 − 0.10·ctrl)`
- 回収済み foreshadow（promised `fv`、payoff `pv`）:
  - `surprise += 0.30·clamp01(0.30 + 0.50·|pv−fv|)·(0.60+0.40·g)`
  - `pv>0` → `joy += 0.35·pv·g`、`pv<0` → `distress += 0.35·|pv|·g`
  - `fv>0`: payoff が正なら `satisfaction += 0.50·fv·clamp01(pv/max(0.25,fv))`、負なら `disappointment += 0.50·fv·clamp01(−pv/max(0.25,fv))`
  - `fv<0`: payoff が負なら `fear_confirmed += 0.50·|fv|·clamp01(−pv/max(0.25,|fv|))`、正なら `relief += 0.50·|fv|·clamp01(pv/0.50)`
- prediction（観測イベントのみ）: `hit` かつ `pv>0` → `satisfaction += 0.35·pc·pv`, `joy += 0.20·pc·pv·g`。
  `hit` かつ `pv<0` → `fear_confirmed += 0.35·pc·|pv|`, `distress += 0.20·pc·|pv|·g`。
  `miss` かつ `pv>0` → `disappointment += 0.35·pc·pv`, `surprise += 0.25·pc·pv·(0.60+0.40·g)`。
  `miss` かつ `pv<0` → `relief += 0.35·pc·|pv|`, `surprise += 0.25·pc·|pv|·(0.60+0.40·g)`。

すべての感情は合成後に `[0,1]` へ clamp。係数は理論的符号と順序を優先した **手設定の研究用初期値** であり、学習・最適化されたものではない。

### 4.8 Continuity と半減期（virtual time, ms）

イベント適用時: `decay(now)`（各感情 `level *= 0.5^(elapsed / halfLife)`、0.0005 未満は 0）→ `level[i] = clamp01(level[i] + target[i])`。
`snapshot(now)` は新規イベントを加えず減衰後の状態だけを返す。

| 感情 | 半減期 | 感情 | 半減期 |
|---|---:|---|---:|
| surprise | 20 秒 | gratitude | 25 分 |
| relief | 8 分 | distress / anger | 30 分 |
| satisfaction / fear_confirmed | 12 分 | pride / shame | 40 分 |
| hope / fear / disappointment | 15 分 | love / hate | 12 時間 |
| joy / admiration / reproach | 20 分 | | |

### 4.9 Ablation 設定（`OccAppraisalEngine.Config`）

| 名前 | 無効化するもの |
|---|---|
| `ablate_no_expectation_contrast` | prospect (hope/fear)、satisfaction / disappointment / relief / fear_confirmed、期待に基づく surprise と raw joy/distress 抑制 |
| `ablate_no_relationship` | liking/trust/wary/priorAnger の効果、love/hate（warmth/grudge/expectedPraise を定数化） |
| `ablate_no_shared_history` | 共有体験の warmth/grudge/love/hate への寄与と direct resonance |
| `ablate_no_foreshadow_prediction` | foreshadow と prediction hit/miss による加算 |

---

## 5. Legacy baseline（既存 Engawa 感情モデルの研究用再実装）

`LegacyMiruBaseline` は **Android アプリを変更せず**、以下の read-only ソースのロジックを純 Java で再実装した比較基準。
Android 実機コードとの完全な一致は単体テストで数式レベル（減衰・更新）だけ確認しており、アプリ全体の挙動再現ではない。

| Android 参照ファイル（read-only） | 参照箇所 | 再実装した内容 |
|---|---|---|
| `engawa/app/src/main/java/dev/muse/plus/MiruEmotionDynamics.java` | L9–L31（定数 L10、`decay` L13–L20、`update` L22–L27、`round3` L28） | `NEW_WEIGHT=.6`, `OLD_WEIGHT=.4`, `RESTING_AROUSAL=.2`、6 分未満は減衰なし、以降 `0.9^(elapsed hours, cap 24*365)`、valence/arousal を 3 桁丸め |
| `engawa/app/src/main/java/dev/muse/plus/Appraisal.java` | L16–L36（`Feeling.valence()/arousal()`）、L52–L110（cue 抽出） | BETRAY/HARM で trust 高なら disappointed、常に angry、KIND で grudge 高なら surprise  else win(喜び)、BAD/GOOD/RECONCILE の cue、outcome retract の surprise、resolved question の relief(.4) |
| `engawa/app/src/main/java/dev/muse/plus/Mood.java` | L52–L99 | cue ごとの target valence/arousal 表（win (−.7, .65) 相当など）を `MiruEmotionDynamics.update` に渡す |

`LegacyMiruBaseline` の OCC 語彙への対応（research choice）: win→joy、sad/loss→distress、angry→anger、disappointed→disappointment、
surprise→surprise、worry/scared→fear、interesting(hope)→hope、relief→relief。**satisfaction / fear_confirmed / gratitude / pride / shame /
admiration / reproach / love / hate の語彙・仕組みは持たない**。期待対比（P と E）、共有体験、foreshadow、prediction hit/miss も使わない。
そのため新モデルと同じ 17 感情語彙で採点すると、well-being と prospect は当てるが expectation contrast 以降はほぼ落とす（実測は §6）。

`EmotionAppraisalTest` で再実装の数式を検証:
- 6 分未満は状態不変（`d5.valence()==0.8`, `arousal()==0.6`, `updatedAt` 不変）
- 60 分後: valence `0.8×0.9=0.72`、arousal `0.2+(0.6−0.2)×0.9=0.56`
- 120 分後: `0.8×0.81=0.648`、arousal `0.2+0.4×0.81=0.524`（丸め誤差内）
- update: 直前状態 (0.4, 0.5) を 60 分後に更新し target (0.9, 0.8) → valence `0.6×0.9+0.4×0.36=0.684`、arousal `0.6×0.8+0.4×0.47=0.668`

---

## 6. 合成評価（`results/emotion/emotion_eval.json`）

- スイート: 30 シナリオ（6 カテゴリ: well_being 4、prospect 2、expectation_contrast 6、attribution 8、foreshadow 6、prediction 4）
- 乱数 seed: **不要**（決定論的式、シナリオは `EmotionAppraisalBenchmark.java` に固定）
- 目標: dominant emotion（設計ラベル）、expected emotion の top-2 recall、intensity の target 値（設計上の ordinal 目標）に対する MAE と band 一致率（low <0.30 / medium 0.30–0.60 / high ≥0.60）、期待・関係・共有履歴・伏線/予測の probe 通過率、decay テスト、latency。
- Latency: 15,000 回 warm-up 後 20,000 回の `appraise` を `System.nanoTime()` で計測（JVM/マシン依存）。

### 6.1 モデル別サマリ（実測値）

| model | dominant acc | top-2 recall | intensity MAE | band acc | mean conf | expectation probe | relationship probe | history probe | foreshadow/pred probe | decay | latency (ns/op) |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---|---:|
| **occ_appraisal_full** | **1.0000** (30/30) | **1.0000** | **0.0190** | **1.0000** | .5751 | **9/9** | **6/6** | **4/4** | **9/9** | pass | 31420.61 |
| ablate_no_expectation_contrast | .7333 (22/30) | .7333 | .0724 | .8000 | .5637 | 1/9 | 5/6 | 4/4 | 9/9 | pass | 19522.81 |
| ablate_no_relationship | .9333 (28/30) | .9333 | .0589 | .9333 | .5497 | 9/9 | 0/6 | 1/4 | 9/9 | pass | 16654.64 |
| ablate_no_shared_history | 1.0000 (30/30) | 1.0000 | .0220 | 1.0000 | .5755 | 9/9 | 6/6 | 1/4 | 9/9 | pass | 21219.01 |
| ablate_no_foreshadow_prediction | .6667 (20/30) | .6667 | .1099 | .8000 | .4654 | 9/9 | 6/6 | 4/4 | 0/9 | pass | 18766.44 |
| legacy_miru_cue_baseline | .2333 (7/30) | .2333 | .2468 | .5000 | .6411 | 3/9 | 1/6 | 0/4 | 0/9 | pass | 11757.86 |

Latency は実行ごとに変動する（同一 JSON 内の実測値）。フル OCC は寄与因子の文字列生成・17 感情の評価のため legacy の約 2.7 倍（31.4µs vs 11.8µs）。
もっとも 20,000 回で 628.4ms であり、1 イベントあたり数十 µs は対話用途で問題にならない規模（ただし組み込み Android では要実測）。

### 6.2 カテゴリ別 dominant 正解数（`full / no-expectation / no-relationship / no-history / no-foreshadow / legacy`）

| category | n | full | no-exp | no-rel | no-hist | no-fp | legacy |
|---|---:|---:|---:|---:|---:|---:|---:|
| well_being | 4 | 4 | 4 | 4 | 4 | 4 | 4 |
| prospect | 2 | 2 | 0 | 2 | 2 | 2 | 2 |
| expectation_contrast | 6 | 6 | 0 | 6 | 6 | 6 | 0 |
| attribution | 8 | 8 | 8 | 6 | 8 | 8 | 1（anger のみ） |
| foreshadow | 6 | 6 | 6 | 6 | 6 | 0 | 0 |
| prediction | 4 | 4 | 4 | 4 | 4 | 0 | 0 |

- **no_expectation_contrast**: prospect と expectation_contrast が全滅（hope/fear は neutral 化、satisfaction→joy、relief→joy、fear_confirmed→distress 等）。expectation probe は 1/9（`no_expectation_no_contrast_emotions` のみ通過）。
- **no_relationship**: love/hate シナリオ 2 件が落ち（love→joy、hate→neutral）、relationship probe 0/6。gratitude/anger/relief の liked vs disliked 差は 0 になる。
- **no_shared_history**: 基本 30 シナリオの dominant は変わらないが、history probe が 1/4 に低下（`positive_history_boosts_love` のみ relationship の liking/trust 差で通過、resonance・gratitude/anger 増幅は消失）。
- **no_foreshadow_prediction**: foreshadow 6 件 + prediction 4 件が neutral 化、fp probe 0/9。
- **legacy**: well_being 4/4・prospect 2/2・attribution の anger 1 件のみ。expectation 対比・foreshadow・prediction は仕組みがなく 0。relationship probe 1/6 は `anger_disliked_gt_neutral` のみ通過（trust/anger 印象を anger 強度に使うため）。gratitude/love/hate は語彙自体がない。

### 6.3 probe の内訳（full が何を保証しているか）

**Expectation effect（9/9）**: `prospective_hope_dominant`, `prospective_fear_dominant`, `satisfaction_over_joy`, `disappointment_over_distress`,
`relief_over_joy_and_fear_confirmed`, `fear_confirmed_over_distress`, `same_outcome_relief_vs_joy`（d=+0.4 で期待なし→joy、恐れ回避→relief）,
`expected_good_attenuates_raw_joy`, `no_expectation_no_contrast_emotions`。

**Relationship sensitivity（6/6）**: `gratitude_liked_gt_disliked`（+0.05 超）, `gratitude_liked_gt_neutral`, `anger_disliked_gt_liked`（+0.05 超）,
`anger_disliked_gt_neutral`, `relief_liked_gt_disliked`（+0.03 超）, `love_positive_and_hate_negative`。

**Shared history（4/4）**: `positive_history_boosts_gratitude`（+0.04 超）, `negative_history_boosts_anger`（+0.04 超）,
`positive_history_boosts_love`（+0.02 超）, `history_resonance_adds_joy`（>0.05 かつ履歴なしより大）。

**Foreshadow / prediction（9/9）**: payoff positive→satisfaction、subverted→disappointment、foreboding confirmed→fear_confirmed、
foreboding averted→relief、unresolved dread→fear、prediction hit+→satisfaction、miss+→disappointment、hit−→fear_confirmed、miss−→relief。

### 6.4 Decay / continuity の実測（full）

| 指標 | 値 |
|---|---:|
| joy 初期（goal .9, desire .8, coping .6） | 0.5753 |
| joy 20 秒後 | 0.5687 |
| joy 20 分後（半減期） | 0.2876（≈ 0.5×） |
| joy 40 分後 | 0.1438（≈ 0.25×） |
| surprise 初期（goal .25, E=.8, P=.8, d=−.8） | 0.3150 |
| surprise 20 秒後（半減期） | 0.1575 |
| surprise 2 分後 | 0.0049（ほぼ消失） |
| 5 分後に追加イベント（joy→distress）時の joy residue | 0.4838（distress が dominant、continuity 成立） |

テストではさらに、prospective fear→5 分後に relief イベントで fear residue と relief が併存すること、`reset()` で全消去されることも確認。

Legacy decay（`decay_test`）: valence 初期 0.473 → 70 分後 0.418（`0.473×0.9^(70/60)` と一致）→ 130 分後 0.376（さらに ×0.9）。
6 分未満は不変。legacy は半減期型ではなく「6 分のデッドゾーン + 1 時間ごとに 0.9 倍」という既存 Android 則。

### 6.5 シナリオ別結果（full と legacy の比較、抜粋ではなく全 30 件）

full は全 30 件で設計 dominant と一致。legacy の predicted を併記する（— は full と同じではなく legacy の予測）。

| # | scenario | target | full predicted (intensity / target) | legacy predicted |
|---:|---|---|---|---|
| 1 | joy_positive | joy | joy .5753 / .55 | joy |
| 2 | distress_negative | distress | distress .6395 / .65 | distress |
| 3 | joy_mild_desirability | joy | joy .2557 / .25 | joy |
| 4 | neutral_no_signal | neutral | neutral .0428 / .05 | neutral |
| 5 | hope_prospect | hope | hope .4406 / .40 | hope |
| 6 | fear_prospect | fear | fear .5907 / .55 | fear |
| 7 | satisfaction_hoped_confirmed | satisfaction | satisfaction .4147 / .45 | joy |
| 8 | disappointment_hoped_fails | disappointment | disappointment .5760 / .55 | distress |
| 9 | relief_feared_avoided | relief | relief .4920 / .52 | joy |
| 10 | fear_confirmed_feared_occurs | fear_confirmed | fear_confirmed .5609 / .58 | distress |
| 11 | surprise_goal_irrelevant_bad | surprise | surprise .3150 / .32 | distress |
| 12 | surprise_goal_irrelevant_good | surprise | surprise .3150 / .32 | joy |
| 13 | gratitude_other_praiseworthy | gratitude | gratitude .5127 / .54 | joy |
| 14 | anger_other_blameworthy | anger | anger .5009 / .56 | **anger** |
| 15 | pride_self_praiseworthy | pride | pride .6634 / .66 | joy |
| 16 | shame_self_blameworthy | shame | shame .7363 / .70 | anger |
| 17 | admiration_disliked_agent_good_deed | admiration | admiration .4857 / .50 | surprise |
| 18 | reproach_trusted_agent_bad_deed | reproach | reproach .5580 / .46 | disappointment |
| 19 | love_positive_relationship | love | love .7650 / .72 | neutral |
| 20 | hate_negative_relationship | hate | hate .7046 / .70 | neutral |
| 21 | foreshadow_positive_payoff | satisfaction | satisfaction .4000 / .40 | neutral |
| 22 | foreshadow_positive_subverted | disappointment | disappointment .4000 / .40 | neutral |
| 23 | foreshadow_foreboding_confirmed | fear_confirmed | fear_confirmed .4000 / .40 | neutral |
| 24 | foreshadow_foreboding_averted | relief | relief .4000 / .40 | neutral |
| 25 | foreshadow_unresolved_dread | fear | fear .3402 / .32 | neutral |
| 26 | foreshadow_unresolved_hope | hope | hope .3240 / .32 | neutral |
| 27 | prediction_hit_positive | satisfaction | satisfaction .2520 / .25 | joy |
| 28 | prediction_miss_positive | disappointment | disappointment .2520 / .25 | neutral |
| 29 | prediction_hit_negative | fear_confirmed | fear_confirmed .2520 / .25 | distress |
| 30 | prediction_miss_negative | relief | relief .2520 / .25 | neutral |

補足（正直な観察）:
- 30/30 は「OCC から設計したラベルを同じ OCC 式が再現した」内部整合性の結果であり、予測妥当性の証拠ではない。
- ただし **delta の符号と順序**（例: 期待ありの良い結果で raw joy が下がり satisfaction が立つ、liked の方が gratitude が高い、negative history で anger が上がる）は
  ablation と probe で分離できており、単なるラベル暗記ではない。
- full の mean confidence は .5751 と控えめ（例: `gratitude_other_praiseworthy` は gratitude .5127 に対し joy .4953 で margin が小さく conf .3348、
  その結果 Android mapper では idle fallback になる）。過信しない設計が confidence に出ている。

---

## 7. Android 接続仕様（`results/emotion/android_mapping.json`）

`AndroidExpressionMapper` は研究用 spec 実装。**Android への直接編集は行っていない**。`describeMapping()` が JSON を生成し、benchmark が
`results/emotion/android_mapping.json` に書き出す。`schema = engawa.emotion.android_mapping.v1`。

### 7.1 カテゴリ（8 種）と反応・既存 Android cue の対応（spec）

| category | body reaction / animation | 既存 Mood.event cue 候補 | EmotionContinuity expression 候補 |
|---|---|---|---|
| `idle` | resting posture, natural blink, no added gesture / `idle_loop` | （なし） | `idle` |
| `brighten` | chest lifts, eyes brighten, small smile, light bounce / `brighten_bounce` | `win` / `funny` | `happy` |
| `tense_hold` | shoulders raise, posture freezes, guarded micro-pause / `tense_hold_still` | `worry` / `angry` | `worry` |
| `relieved_soft` | exhale, shoulders drop, slow blink, softened smile / `relieved_exhale` | `relief` | `relaxed` |
| `surprised_flinch` | brief backward flinch, widened eyes, short freeze / `surprised_flinch` | `surprise` | `surprise` |
| `attentive_lean` | lean forward, head tilt, steady gaze / `attentive_lean_in` | `interesting` | `think` |
| `withdraw` | turn shoulders away, lower gaze, close posture, shorter reply / `withdraw_turn` | `sad` / `disappointed`（またはなし） | `sad` |
| `comfort` | gentle self-soothing posture, soft gaze, slower breathing, warm low tone / `comfort_soften` | `moved` / `relief`（soft） | `relaxed` |

（cue 候補・expression 候補は既存 `Mood.java` L52–L137、`EmotionContinuity.java` L149–L160 の名称を参照した **提案** であり、実装変更ではない）

### 7.2 Fallback / tie-break / cooldown

- **Safe fallback**: `reading == null` または `neutral == true` または `confidence < 0.35` または `intensity < 0.12` → `idle`（rule `low_confidence_or_neutral_fallback`）。
  ルールに一致しない場合も `idle`（`no_rule_matched_idle`）。
- **Tie-break / precedence**: 下記ルールを厳密に order 1→8 で評価し、最初に一致したものを採用。cooldown 中のルールは suppress して次のルールへ fall-through。
- **Cooldown**: カテゴリ別 `cooldown_until[category] = now + cooldown_ms`。suppress 回数を `suppressed_by_cooldown` に記録。

| order | rule id | category | 条件（要約） | cooldown |
|---:|---|---|---|---:|
| 1 | `surprised_flinch_high_surprise` | surprised_flinch | (surprise ≥ .50 かつ arousal ≥ .28) または (dominant=surprise かつ intensity ≥ .40) | 1800 ms |
| 2 | `withdraw_hate_shame_or_reproach` | withdraw | hate ≥ .40 または shame ≥ .40 または (dominant ∈ {hate, shame, reproach} かつ intensity ≥ .35) | 5000 ms |
| 3 | `tense_hold_fear_anger_or_fear_confirmed` | tense_hold | fear ≥ .35 または anger ≥ .40 または dominant ∈ {anger, fear} または (dominant=fear_confirmed かつ intensity ≥ .45) | 3000 ms |
| 4 | `comfort_distress_disappointment_fear_confirmed` | comfort | dominant ∈ {distress, disappointment, fear_confirmed} かつ intensity ≥ .30 | 4000 ms |
| 5 | `relieved_soft_relief_or_satisfaction` | relieved_soft | (relief ≥ .30 または dominant=satisfaction) かつ valence ≥ .10 | 2500 ms |
| 6 | `attentive_lean_hope_admiration_or_mild_surprise` | attentive_lean | hope ≥ .30 または admiration ≥ .35 または (dominant=surprise かつ intensity < .45) | 2000 ms |
| 7 | `brighten_positive_emotion` | brighten | (dominant ∈ {joy, love, pride, gratitude, admiration, satisfaction, hope} かつ intensity ≥ .25 かつ valence > .15) または joy ≥ .25 | 2000 ms |
| 8 | `withdraw_negative_high_arousal_safety_net` | withdraw | valence ≤ −.25 かつ arousal ≥ .45 かつ intensity ≥ .30 | 5000 ms |

### 7.3 合成シナリオ 30 件に対する mapping 検証（実測）

- カテゴリ分布: `brighten` 4、`comfort` 4、`idle` 7、`attentive_lean` 5、`tense_hold` 3、`relieved_soft` 4、`withdraw` 3、`surprised_flinch` 0。
- fallback 7 件: `neutral_no_signal`（neutral）、`gratitude_other_praiseworthy`（conf .3348 < .35）、`anger_other_blameworthy`（conf .3218）、
  `prediction_hit_positive`（conf .3317）、`prediction_hit_negative`（conf .3257）、`prediction_miss_positive`（`no_rule_matched_idle`、intensity .252 < .30 でどのルールにも当たらない）、
  `prediction_miss_negative`（同）。
- `surprised_flinch` は 30 件では発火しなかった（シナリオの surprise は goal 低関連の .315 で `attentive_lean` に流れた）。別途テスト `mapper_surprised_flinch` で
  novelty=1.0, goal=.9（surprise .432、dominant=surprise、intensity ≥ .40）→ `surprised_flinch` を確認。
- cooldown probe: t0 `brighten/brighten_positive_emotion` → t+500ms `idle/no_rule_matched_idle`（suppress 1 回）→ t+2100ms `brighten/brighten_positive_emotion`。
- 設計上の含意: confidence が低いため gratitude / anger や弱い prediction hit は idle に落ちる。感情を検出しても **確信が弱ければ動かさない** 安全側の挙動。

### 7.4 既存 Android への統合ポイント（spec のみ、変更なし）

- `MiruEmotionDynamics.java`: 既存 valence/arousal EMA はそのまま維持し、OCC は shadow mode で並走。category ごとの推奨 valence/arousal を
  `Mood.event(event, valence, arousal, intensity)` に渡す設計にできるが、本ラボでは未実装。
- `Appraisal.java`: 既存 edge-cue `Feeling` 抽出はフォールバックとして残す。OCC の reading と食い違う場合のログ比較用。
- `EmotionContinuity.java`: `expression()` の候補（§7.1 の continuity expression）とぶつからないよう、feature flag で切替可能にする。
- `Mood.java`: `Mood.event(...)` の呼び出し箇所は 1 箇所ではないため、adapter レイヤで `android_mood_cue` を解決する。
- **禁止事項**: emotion reading を理由に `StoryGraph` の事実・確信度を書き換えない。ユーザー可視の感情表現はあくまで演出であり、低確信時は idle に落とす。
- ロールアウト: (1) shadow log で legacy と比較 → (2) 低リスクの `brighten` / `relieved_soft` のみ有効化 → (3) `tense_hold` / `withdraw` は cooldown と併用。
  `surprised_flinch` は閾値が辛いので、実機では閾値再調整が必要。

---

## 8. 限界（Limitations）

1. **合成のみ**: 30 シナリオ、0 人の人間参加者。accuracy 1.000 は「設計した OCC 写像の内部整合性」の確認であり、感情認識精度ではない。
2. **ラベルの循環性**: シナリオの target dominant / intensity は同じ理論から著者が設定。独立した人手ラベルや既存の感情コーパスでの検証は行っていない。
3. **係数は手設定**: すべての係数・半減期・閾値は解釈可能性のための初期値。学習・キャリブレーション・被験者実験は未実施。
4. **legacy baseline の忠実性**: 研究用再実装であり、Android 実機の全経路（`Mood` の 10 次元状態、`EmotionContinuity`、`MiruEmotionDynamics` の永続化）を完全再現したものではない。
   数式レベルの一致は MiruEmotionDynamics の decay/update のみテスト済み。
5. **AppraisalInput のスキーマ**: 現実の出来事からこの入力をどう抽出するか（テキスト→appraisal 変数）は本ラボの範囲外。別モジュール（抽出・world model）からの入力前提。
6. **感情語彙**: OCC の全 22 感情ペアを網羅せず、17 語彙に圧縮（例: remorse, gratification, gloating は個別語彙にしていない）。
7. **mapper の閾値**: 合成シナリオでの発火確認のみ。実機アニメーションのタイミング・cooldown は調整が必要。`surprised_flinch` は 30 件で 0 発火。
8. **Latency**: JVM の JIT 状態・マシン負荷で変動。ベンチマークは単一スレッド、Android 実機計測ではない。

---

## 9. 再現コマンド（PowerShell, research root から）

```powershell
$root = "C:\Users\junca\OneDrive\文档\Default Project\Engawa-cognitive-intelligence-lab\research\cognitive-intelligence-lab"
$deps = "$env:LOCALAPPDATA\Temp\opencode\episodic\deps"
$cp = "$deps\sqlite-jdbc-3.46.1.3.jar;$deps\slf4j-api-2.0.16.jar;$deps\slf4j-nop-2.0.16.jar"
$classes = "$env:LOCALAPPDATA\Temp\opencode\subagent-b-all"
$files = Get-ChildItem "$root\java\src","$root\java\bench","$root\java\test" -Recurse -Filter *.java | % FullName
javac -encoding UTF-8 -cp $cp -d $classes $files
Set-Location $root
java -Dfile.encoding=UTF-8 -cp "$classes;$cp" dev.engawa.cognitive.emotion.EmotionAppraisalTest
# -> == EMOTION TESTS passed=92 failed=0 ==
java -Dfile.encoding=UTF-8 -cp "$classes;$cp" dev.engawa.cognitive.emotion.EmotionAppraisalBenchmark
# -> results/emotion/emotion_eval.json と results/emotion/android_mapping.json を再生成
```

（最小構成で自分のファイルだけコンパイルする場合は `java/src/dev/engawa/cognitive/emotion/*.java`、`java/src/dev/engawa/world/Json.java`、
`java/test/dev/engawa/cognitive/emotion/EmotionAppraisalTest.java`、`java/bench/dev/engawa/cognitive/emotion/EmotionAppraisalBenchmark.java` を指定。）

テスト内訳: `EmotionAppraisalTest` **92 checks / 92 passed / 0 failed**（well-being/appraisal 変数、prospect、expectation contrast、surprise、decay/continuity、
relationship、shared history、attribution、foreshadow/prediction、出力スキーマ・facts 不変性・決定論、legacy Miru 数式・挙動、Android mapper の各領域をカバー）。
既存 `AdaptationTest` は **96/96** のまま通過（既存ファイル未変更）。
