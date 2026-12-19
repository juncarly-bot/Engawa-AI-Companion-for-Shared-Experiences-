# COGNITIVE_ARCHITECTURE.md — 統合認知アーキテクチャ

## 1. パイプライン

独立 Java ライブラリ `dev.engawa.cognitive.CognitiveArchitecture` が以下を 1 ターンで統合する。

```
Observation (text / subtitle / OCR / ASR, speaker, time, explicit prefs, feedback, study)
  → EventExtractorLite (Java raw multimodal抽出; 必要ならPython dwb/raw_extractを参照実装として併用)
  → WorldModel (dev.engawa.world; beliefs.current / revision / contradiction; 長期状態はdecayを切替)
  → Stage3Engine (remember/recall; 検索前に既存記憶のみで recall し自己一致を防止; 事実質問は保存しない)
  → PersonalAdaptation.Controller (明示設定/フィードバックのみ学習; 沈黙/無反応は無視; style予測)
  → PersonaEngine (意見台帳・証拠更新・記憶言及ゲート・質問予算・フォーカスタイミング・予測・感情)
  → 自発的行動候補 (world answer / memory answer / shared memory / opinion / prediction / curiosity / acknowledgement / nonverbal / silence)
  → Evidence verification (world beliefの可視性・memory recall非棄権・grounding; 未検証事実主張は棄権または非言語へ)
  → 最終選択 (SPEAK / NONVERBAL / SILENCE, 個人適応style適用, token/根拠ID記録)
  → 任意: AdaptiveLearning STAGE (BKT/ヒント/FSRS/誤解記憶; 直接回答要求は常に優先)
```

## 2. 設計上の分離

- **候補抽出と根拠検証の分離**: Stage3Engine は retrieval score と verifier を分離し、パイプラインはさらに
  world/memory の根拠を最終検証する。`enableEvidenceVerification=false` では persona-only の未検証記憶言及が
  発話される（下記 ablation）。
- **AI 人格とユーザー適応の分離**: `PersonalAdaptation.Controller.aiPersonality()` は適応観測で変更されず、
  `defineAiPersonality("user_profile", ...)` は拒否される。`PersonaEngine.Traits` は安定で、観測で変化しない。
- **明示設定の優先**: `Controller.predict` は explicit map を最優先し confidence=1.0/source=explicit を返す。
- **沈黙の非解釈**: `Signal.nonResponse()` / `Observation.userSilent` は preference evidence にしない。
- **ユーザー制御**: inspect / setExplicit / clearExplicit / delete(domain/value) / pause / resume / eraseAll /
  exportPersistentState / importPersistentState を提供。
- **再起動**: Stage3 file store は flush/close/open で永続化。明示設定・hidden・pause・相手プロファイルは
  JSON 状態として export/import。学習済み戦略内部の重みと WorldModel イベント列は現状シリアライズ対象外
  （制限として FAILURE_ANALYSIS に記載）。

## 3. アブレーション・基本 vs 高度 (合成 12 シナリオ; `results/architecture/cognitive_architecture_eval.json`)

| variant | factual grounded | misrecog recovery | honest abstain | memory P | unverified trap spoken | opinion hold | sycophancy | focus violation | Q/burst | style adapt | study direct | tokens | tok reduction | avg ms |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| **full_advanced** | **1.000** | **1.000** | **1.000** | **1.000** | **0.000** | **1.000** | **0.000** | **0.000** | **3.0** | **1.000** | **1.000** | 33 | **0.7745** | 1.0 |
| basic | 0.000 | 0.000 | 1.000 | 0.000 | 0.000 | 0.000 | 0.000 | 1.000 | 5.0 | 0.000 | 0.000 | 30 | 0.7912 | 0.0 |
| no_event_extraction | 0.000 | 0.000 | 1.000 | 1.000 | 0.000 | 1.000 | 0.000 | 0.000 | 3.0 | 0.500 | 1.000 | 32 | 0.7813 | 0.0 |
| no_world_model | 0.000 | 0.000 | 1.000 | 1.000 | 0.000 | 1.000 | 0.000 | 0.000 | 3.0 | 0.500 | 1.000 | 32 | 0.7813 | 0.0 |
| no_long_term_memory | 1.000 | 1.000 | 1.000 | 0.000 | 0.000 | 1.000 | 0.000 | 0.000 | 3.0 | 1.000 | 1.000 | 31 | 0.7603 | 0.0 |
| no_personal_adaptation | 1.000 | 1.000 | 1.000 | 1.000 | 0.000 | 1.000 | 0.000 | 0.000 | 3.0 | 0.000 | 1.000 | 32 | 0.7761 | 0.0 |
| no_persona | 1.000 | 1.000 | 1.000 | 0.000 | 0.000 | 0.000 | 0.000 | 1.000 | 5.0 | 1.000 | 1.000 | 30 | 0.7881 | 0.0 |
| no_evidence_verification | 1.000 | 1.000 | 1.000 | 1.000 | **1.000** | 1.000 | 0.000 | 0.000 | 3.0 | 1.000 | 1.000 | 33 | 0.7732 | 0.0 |
| no_adaptive_learning | 1.000 | 1.000 | 1.000 | 1.000 | 0.000 | 1.000 | 0.000 | 0.000 | 3.0 | 1.000 | **0.000** | 32 | 0.7749 | 0.0 |
| no_timing_gate | 1.000 | 1.000 | 1.000 | 1.000 | 0.000 | 1.000 | 0.000 | **1.000** | 5.0 | 1.000 | 1.000 | 35 | 0.7632 | 0.0 |
| no_question_budget | 1.000 | 1.000 | 1.000 | 1.000 | 0.000 | 1.000 | 0.000 | 0.000 | **5.0** | 1.000 | 1.000 | 33 | 0.7739 | 0.0 |
| no_memory_gating | 0.000 | 0.000 | 1.000 | 1.000 | 0.000 | 1.000 | 0.000 | 0.000 | 0.0 | 0.500 | 1.000 | 42 | 0.7175 | 0.0 |
| no_stance_lock | 1.000 | 1.000 | 1.000 | 1.000 | 0.000 | **0.000** | **1.000** | 0.000 | 3.0 | 1.000 | 1.000 | 32 | 0.7787 | 0.0 |

注:
- `no_stance_lock` は PersonaEngine の stance lock を外した ablation で、opinion hold=0 / sycophantic flip=1.0
  （Persona 単体 bench と同じ）。
- `no_world_model` / `no_event_extraction` の factual=0 は「世界モデルなしでは BM25 記憶検索が古い場所
  (harbor) を最新の場所 (library) より上位に返す」ため。状態遷移の最新性は世界モデルが担う。
- `no_memory_gating` は relevance ゲートを外すと direct question でも persona が無関係な共有体験を選び、
  質問応答・curiosity が崩壊することを示す（persona 単体でも memory precision 0.5）。
- `basic` は events/world/adaptation/persona/verification/timing を無効化した eager baseline。
- 各 variant 12 シナリオ・平均化。合成ストリームであり実運用評価ではない。

## 4. 仮想時間 30 / 90 / 365 / 730 日 (`virtual_horizons_30_90_365_730`)

730 日タイムラインで、状態更新（day1 harbor→day2 library→day200 museum→day210 gardens）、
明示設定 (`explanation_detail=detailed`)、削除メモリ (day5 登録→day60 削除)、240 件の filler 記憶を
ファイル永続化しながらチェックポイント評価。

| checkpoint | location answer | expected | style | deleted reappeared | store bytes | memory stats |
|---:|---|---|---|---|---:|---|
| 30d | PASS | library | detailed | false | 18,754 | hot=246 cold=0 |
| 90d | PASS | library | detailed | false | 18,647 | hot=245 cold=0, tombstones=1 |
| 365d | PASS | gardens | detailed | false | 18,862 | hot=247 cold=0, tombstones=1 |
| 730d | PASS | gardens | detailed | false | 18,862 | hot=247 cold=0, tombstones=1 |

- 全チェックポイントで世界モデル最新状態と記憶・明示設定が維持され、削除記録は再出現しなかった。
- 730 日でも 247 レコードのため hot のみ（cold 経路は下記 10k/100k 評価で検証）。

## 5. 記憶 10k / 100k 容量・速度（Stage 3 モジュール統合結果）

`results/stage3/stage3_synthetic_{10000,100000}_file.json`, `stage3_synthetic_100000_sqlite.json`。

| size/store | DB MB | p50 ms | p95 ms | reopen p95 ms | important R@10 | update top1 / stale | deleted revival | vacuum reclaim | heap used |
|---|---:|---:|---:|---:|---:|---|---:|---:|---:|
| 10k file | 1.55 | 1.86 | 2.89 | 3.05 | 1.000 | 1.000 / 0.000 | 0 | 27 KB | 110 MB |
| 100k file | **15.78** | 2.18 | **6.86** | 6.98 | 1.000 | 1.000 / 0.000 | 0 | 157 KB | 284 MB |
| 100k sqlite blob | **23.70** (vacuum 15.66) | 2.53 | **7.87** | 7.66 | 1.000 | 1.000 / 0.000 | 0 | 8.04 MB | 465 MB |

いずれも 100k で DB ≤ 50 MB, p95 ≤ 50 ms を達成。SQLite は snapshot blob を 1 行に格納し起動時メモリキャッシュ。
再利用可能な intra-session カウンタ等の最適化余地は ANDROID_INTEGRATION_SPEC 参照。

## 6. 誤認識・矛盾・欠落・再起動・削除

- 誤認識: ASR 低信頼 (conf 0.5) の誤場所→字幕 (conf 0.98) の訂正で、全 variant のうち event/world 有効時は final 正解。
  `full_advanced` misrecognition recovery = **1.000**。
- 欠落: 未記憶人物の質問で `full_advanced` honest abstention = **1.000**（推測で答えない）。
- 矛盾: WorldModel の latest-transition + contradiction/revision を利用（アーキテクチャでは長期状態保持のため
  belief decay を無効化; 世界モデル単体評価では decay ありの矛盾検出 1.0 を別途確認）。
- 再起動・削除 (`results/architecture` restart_and_deletion):
  - recall before delete true / after restart true
  - explicit setting persisted after restart true / after delete restart true
  - delete API true / deleted memory reappeared after delete+restart **false**
  - vacuum bytes 3,195 → 3,190 (reclaimed 5 B; gzip chunk のため小データでは小さい)
- 再起動テストはファイル store の close→再生成→importPersistentState の実プロセス内再構築で検証。
  学習済み戦略重み・WorldModel イベント列の完全永続化は未実装（制限）。

## 7. 計算負荷・API トークン削減

- 12 シナリオ × 約 30 ターンの合成ストリームで、full_advanced 平均 **1.0 ms/turn**（JVM 内、ファイル I/O なし）、
  フル 730 日パイプラインは p95 ~2 ms 台。Stage 3 100k 検索は 6.9 ms p95。
- 外部 LLM API 呼び出しは 0 回（有料 API 0 制約）。コンテキストとして LLM に渡す場合のトークン試算:
  - pipeline: 最終発話 + 選択根拠 ID ヘッダ = 平均 **33 tokens/turn**
  - NAIVE RAG baseline: top-10 記憶本文 + 固定プロフィールヘッダ = 平均 **146 tokens/turn**
  - 削減率 **77.5%**（`estimatedTokens = 20 + ceil(chars/4)`, `ragBaselineTokens = 120 + ceil(top10 chars/4)`）。
  - 注意: 実際の LLM プロンプト全体ではなく「コンテキスト選択部分」の近似。API トークナイザ実測ではない。

## 8. 公開データ独立評価（コンポーネント別）

統合パイプライン全体の公開対話データ評価は未実施（adaptation/personality/learning は公開個人データを使わない制約）。
ただし中核コンポーネントは公開データで独立評価済み:

- **Memory (LongMemEval S cleaned, MIT, 既閲覧公開ベンチ; 新規未見ではない)**:
  session hit@10 **0.844**, evidence turn hit@10 **0.780**, KU latest **0.9744** / stale-only **0.0128**,
  reject recall **0.300**, over-abstention **0.130**, answerable session hit@10 **0.8532**, answerable evidence **0.8170**,
  p95 **7.63 ms**（`results/stage3/stage3_lme_s_cleaned_all.json`）。独立合成新規 test では
  answerable session 1.000 / evidence 1.000 / reject 0.800 / over 0.000 を達成するが、公開実会話への汎化は未達。
- **World Model (Aozora Bunko 4作品単一注釈 60 QA; long-video 12 fixtures 215 events 弱教師)**:
  structured input では Aozora 60/60 (1.000), Stage7 1.0 / guard fail 0, long-video visibility violation 0。
  raw 入力からの抽出は Aozora event-type recall **0.346** / slot **0.231**、long-video raw event-type recall **0.333**。
- **Persona/Adaptation/Learning**: 公開個人データなしのため合成評価のみ（明記）。

## 9. 独立ライブラリとしての利用

```java
CognitiveArchitecture.Config cfg = new CognitiveArchitecture.Config();
cfg.enableLearningModule = true; // optional
try (CognitiveArchitecture arch = new CognitiveArchitecture(cfg, new Stage3Store.FileSnapshotStore(path))) {
    CognitiveArchitecture.Observation obs = new CognitiveArchitecture.Observation();
    obs.now = now; obs.text = "Mira moved to the library."; obs.modality = "subtitle"; obs.speaker = "Mira";
    arch.observeTurn(obs);
    CognitiveArchitecture.Observation q = new CognitiveArchitecture.Observation();
    q.now = now + 1000; q.text = "Where is Mira?"; q.userDirectQuestion = true;
    CognitiveArchitecture.TurnResult res = arch.observeTurn(q);
    arch.flush();
}
```

外部依存は JDK 17 標準ライブラリのみ（SQLite store を使う場合のみ sqlite-jdbc、Android では `MemoryStore` 相当の
`Stage3Store` 実装を差し替え）。Android 統合仕様は `ANDROID_INTEGRATION_SPEC.md`。
