# EXISTING_SYSTEM_AUDIT.md — Engawa 既存機能の徹底監査（Phase 0）

- **監査日:** 2026-12-20
- **監査対象 worktree:** `research/personality-shared-memory-lab`（基点 `origin/integration/phase13-embodied-speech-gate` = `4e840575fdbb6b5bd3e72ede9ccd37a805daac21`）
- **参照した既存研究・統合:** Phase 11 (`feature/phase11-research-integration` / `1c91ef1`)、Phase 12 (`feature/phase12-personal-companion` / `b7cb0f6`)、Phase 13 (`feature/phase13-cognitive-companion` / `7058105`)、Phase 13 embodied speech gate (`4e84057`)、`research/episodic-memory-relationship` (`49727d0`)、`research/episodic-memory-stage2` (`785f42f`)、`research/personality-conversation-lab` (`251edd1`)、`research/cognitive-intelligence-lab` (`7f4e7ff`)、`research/dynamic-world-belief-lab` (`9d1a17d`)、`research/continuous-independent-audit` (`505e3eb`)、`feature/spontaneous-speech-policy-distillation` (`38d4ad5`)、Stage 8 (`7b54684`)。
- **Phase 14 統合版:** 並行作業中のローカル worktree `C:\Users\junca\AppData\Local\Temp\opencode\phase14`（ブランチ `integration/phase14-unified-companion`、HEAD `cfbde7e` = spontaneous speech gate adoption evaluation `5f7cd87` をマージ）が存在することを確認した。未コミット変更があり並行作業中のため **読取・変更とも行っていない**。本ラボの成果物は `4e84057` を基点に独立 worktree で追加した。
- **制約:** 既存製品コード・`main`・既存研究ブランチ・他 worktree は未変更。有料 API 0 回、GPU なし、個人データなし。

## 1. 監査方法

1. 製品ソース `engawa/app/src/main/java/dev/muse/plus/*.java`（170 ファイル）と `dev/engawa/*` のクラス Javadoc・主要メソッド・削除/忘却/想起/ユーモア関連キーワードを読み取り専用で走査した。
2. 既存レポート（`COGNITIVE_COMPANION_INTEGRATION.md`, `PERSONAL_ADAPTATION_INTEGRATION.md`, `PHASE13_EMBODIED_SPEECH_GATE_INTEGRATION.md`, `PHASE12_ANDROID_REPORT.md`, `MEMORY_RESEARCH.md`, `MEMORY_BENCHMARK.md`, `OSS_RESEARCH.md`）を突き合わせた。
3. 各機能を **A: 製品実装済み / B: 実装済みだが改善余地 / C: 研究試作のみ / D: 未実装 / E: 安全・品質上保留** に分類した。分類はコードの存在と既定フラグを基準にし、研究ラボの数値や実機未検証の品質を「製品実装済み」と過大評価しない。

## 2. 機能別分類

| 対象 | 分類 | 既存実装の要点（コード根拠） | 本ラボとの差分・扱い |
|---|---|---|---|
| `CompanionMemory`（Phase 10） | **A** | `dev.engawa.episodic` の `EpisodicMemoryEngine` を Android から利用。検索モード legacy / episodic / shadow、shadow 数値、`observeTurn`、`forgetWork`、`deleteMemory`、`promptContext`。既定は legacy 経路でオプトイン。 | 既存の長期記憶バックエンドは再実装しない。本ラボは階層・メタデータ・削除世代の評価モデルを提供し、Handoff で `CompanionMemory` の置換ではなく追加アダプタとして接続する。 |
| Episodic Memory 研究（`EpisodicMemoryEngine` Stage 1/2） | **A（一部）/ C（研究）** | Java 実装・SQLite snapshot・grounding・compaction・benchmark は既存研究ブランチ `785f42f` に存在。Phase 10 で一部製品接続。 | 検索エンジン本体は再利用対象。本ラボは「忘却・統合・内輪ネタ・自己考察」の上位層に限定。 |
| `NarrativeMemory` + `StoryGraph` | **A / B** | 作業記憶=`ContextEngine`、場面記憶=digest、エピソード=StoryGraph events、意味=facts/entities+Store rows、関係=`Bond`/opinions。retract/invalidate/correct、作品単位 `deleteWork`、`forgetStoredText`、再インデックス。 | 層は暗黙的に分散しており、全レコード共通の `memory_id/event_id/retrieval_count/last_retrieved_at/retention_policy/deletion_generation` スキーマは無い。本ラボの明示スキーマ L0–L6 が差分。 |
| `NarrativeRecall` / `MemoryIndex` / `MemorySalientIndex` / `MemoryRank` | **A / B** | BM25（mem0 の sigmoid normalize 参考）+ entity boost + work 一致 + importance/emotion/recency + 直近想起ペナルティ、予算配分、桁/助数詞 salient 索引。 | 想起スコアは既に高い。本ラボは retrieval_count を自己想起で confidence に反映させない明示契約と、100k/300k の候補上限付き検索を追加検証。 |
| `MemoryArchive` | **A** | gzip archive、salient index、selective rehydration、correct/invalidate、削除 tombstone、`markDeleted`、migration。50,000 件 benchmark は研究段階の数値。 | 物理削除/tombstone は既存。本ラボは「優先度低下（accessibility）」「アーカイブ」「物理削除」を明確に分離し、全階層への削除伝播をモデル化。 |
| `WorldModelSession`（Phase 11） | **A / B** | `dev.engawa.world.WorldModel` full をラップ。Ev ログ永続化、belief/causal/foresight/prediction、`deliberation()`、`drainHighlights()`、`retractEvidence`、`forgetWork`/`forgetText`、将来イベント除外。 | 考察は既存の定型テンプレート寄り。本ラボは構造化仮説・支持/反証・再評価・予測訂正・誤り認識・モック委譲を追加検証（製品未接続）。 |
| `TruthMaintenanceLayer`（Phase 13） | **A（オプトイン）** | JTMS/ATMS-lite、support/out-justification、fixpoint、代替保持、矛盾/解消、bi-temporal `holdsAt`、immutable prediction ledger、retract。`cognitiveCompanion` 既定 false 配下。 | 本ラボの Reflection はこれを置換せず、既存の Ev ID を根拠 ID に使う前提。推論の自己反復で確信度が上がらないことを明示テスト。 |
| `NarrativeUnderstanding`（Phase 13） | **A（オプトイン）** | 未解決の謎/伏線、goal、goal conflict、緊張、回収、未来 `availableMs > now` 非表示、reaction。 | 本ラボでは「未解決の疑問を保持し新根拠で再評価」の汎用エンジンとして独立検証。 |
| `OccAppraisal`（Phase 13） | **A（オプトイン）/ B** | 17 OCC 感情、期待差、agency、人物評価、共有履歴、規範、payoff/prediction/correction、半減期 45 分の指数減衰、`Appraisal.Feeling` 変換。 | 単一指数減衰。本ラボは指数 / 複数時定数 / 有界 ODE を比較し、相互作用・余韻・長期回復・有界性を検証。 |
| `AdaptiveProfile` + `PersonalAdaptationPort`（Phase 12） | **A（オプトイン）/ B** | `PersonalAdaptation.Controller` + EMA、明示優先、沈黙/無反応を学習しない、未知は棄権、hash-chain journal/rollback、pause、inspect/correct/delete/forget domain、削除時再計算。`adaptationEnabled` 既定 false。 | 既存の個人適応は維持。本ラボは「キャラクター自身の嗜好」と「ユーザーの好み」の分離、反迎合、価値観ドリフト上限を追加検証。 |
| `ReflectionTiming`（Phase 11） | **A** | 発話/再生音/緊迫/吹き出し/省電力中の抑制、最小間隔、同一対象の反復間隔、ウィンドウ内回数上限。Pure Java。 | 既存ゲートは再利用対象。本ラボは「何を考察するか」の中身と根拠・未来漏洩の検証に集中。 |
| `SpontaneousSpeechGateBridge` + `SpontaneousSpeechGate` | **A（LEGACY 既定 / SHADOW 開発者のみ）/ B / E** | 627 パラメータ蒸留ゲート、LEGACY/SHADOW、debug 限定開発者 pref、数値カウンタのみ、特徴量の一部は近似。DISTILLED は製品設定から選択不可。`SILENT_EMBODIED` ヒント→既存 animation ID 写像。 | 既存の安全設計を踏襲。本ラボのユーモアも「言わない選択肢」と安全ゲートを必須にし、DISTILLED 自動有効化は保留。 |
| `EmbodiedBody`（Phase 12） | **A（オプトイン）** | 53 既存 animation ID、Mode OFF/B/HYBRID、競合調停、evidence gate、lip-sync 保護、stop/switch/resume/correct/clear、RuntimeBudget、afterglow。未検証の独自表現はしない。 | 新規素材・新規 animation は追加しない。ユーモアの無言ツッコミも既存 ID のみに写像する設計。 |
| 自律人格エンジン v3（`AutonomyEngine` / `AutonomyHost` / `AutonomyMemory` / `AutonomyOpinion` / `AutonomyInterest` / `AutonomyEmotion` / `AutonomyActions` / `AutonomyState` / `AutonomyPersona`） | **A / B** | M1–M10 の観測・興味・記憶・意見・感情・行動・状態永続化。`AutonomyMemory` はハイブリッド検索、証拠 ID 付き insight、utility eviction、reflection 条件。`AutonomyOpinion` は Bayesian evidence ledger と REVISED 履歴。`AutonomyPersona` は seed interests/priors。 | 記憶・意見・興味の基盤は既存。ユーモア生成/内輪ネタ状態機械、明示的拒否記憶、キャラ固有嗜好の進化・一貫性指標は未実装。 |
| `Diary` / `Diary.Book` | **A** | 出来事・感想・予想から grounded 日記を構成。検索・修正・削除・source 連動 forget・`rewritePrompt` の grounded 検査。 | 再実装しない。本ラボの Reflection/人格進化が日記生成を汚染しないことを Handoff で接続。 |
| `Predictions` / `PredictionJudge` / `NarrativeLink` | **A** | 予想・根拠・結果・修正履歴・答え合わせ、`forgetScope` / `forgetText`、Brier/校正研究。 | 既存 prediction ledger を維持。本ラボでは予測→結果→自己訂正の構造化評価を追加。 |
| 記憶整理・削除・移行（`Store`, `LegacyMemoryMigrator`, `SettingsMigration`, `clearEpoch`） | **A / B** | `clearEpoch` による遅延書き込み拒否、`delete(id)`/`deleteWork` で entries/archive/narrative/diary/adaptation/world model/autonomy/knowledge/predictions/embodiments へ連動、tombstone、migration。 | 削除整合性は製品の強み。本ラボでは「削除世代 + tombstone + 派生/要約/ユーモア/人格/内省/キャッシュへの伝播」を明示モデル化し、復活 0 をテスト。 |
| ユーモア・内輪ネタ・Callback | **D** | 製品に独立したユーモア候補・型・安全ゲート・内輪ネタ状態機械・明示拒否記憶・鮮度/反復制御は見当たらない（`joke` は発話 intent 名として存在）。 | 本ラボの最重要新規領域。`schema`/`humor` モジュールで 15 種、状態機械、反復/休止/復活/廃止、拒否、沈黙を unknown 扱いで実装。 |
| 階層型記憶の統一レコードスキーマ L0–L6 | **D / B** | 層は `ContextEngine`/`StoryGraph`/`AutonomyMemory`/`Store` に分散し、L6 明示ピンや `retention_policy`/`deletion_generation` を全記憶で統一保持しない。 | 研究プロトタイプ `schema.py` で全必須フィールドを統一。Android では新規 DB を作らず既存行へのメタデータ追加で対応する設計を Handoff に記載。 |
| 忘却モデル比較・適応的忘却 | **B / C** | `AutonomyMemory.evict` の utility 忘却、StoryGraph digest prune、AutonomyInterest の power-law retention、OccAppraisal の指数減衰はあるが、固定/FIFO/LRU/LFU/指数/べき乗/重要度/感情/再想起/要約/適応の統一比較とハイブリッド方針は無い。 | `forgetting.py` で 11 方式を同一合成データで比較し、hybrid adaptive を提案。 |
| 構造化された自発考察（仮説・反証・再評価・モック委譲） | **B / C** | `WorldModelSession.deliberation` と `TruthMaintenanceLayer` はあるが、仮説ごとの支持/反証重み・具体性指標・反復考察での確信度非増幅・偶然を因果にしない検査・モック API 委譲は未整備。 | `reflection.py` で実装・検証。DeepSeek はモックのみ、実 API なし。 |
| キャラクター独自の好み・人格進化 | **B / C** | `AutonomyPersona` の seed interests、`AutonomyOpinion` の Bayesian ledger、`AutonomyInterest`、`Bond`、`AdaptiveProfile` に部品はあるが、ユーザー嗜好とキャラ嗜好の別名前空間、経験による有界ドリフト、反迎合、価値観崩壊検出、削除時再計算は体系的でない。 | `personality.py` で character baseline/own opinions/user model を分離。 |
| 多次元関係性・生活適応 | **B** | `Bond` + `AdaptiveProfile` + `LifeSupport` + `ReflectionTiming`。不在を拒絶と解釈しない設計は既存だが、ユーモア受容傾向を含む独立次元・明示的生活境界・単一好感度禁止のテストモデルは無い。 | `relationship.py` で独立 5 次元 + 明示嗜好 + 不在不変 + オフライン可用性を検証。 |
| 長期共同生活シミュレーション（30/90/365 日、1k–300k、11 プロファイル、A–F 比較、アブレーション） | **C / D** | 既存研究に個別シミュレータ（personality-conversation-lab 425 シナリオ、episodic stage2 等）はあるが、記憶×ユーモア×内省×人格×感情×関係を同じ枠組みで 365 日・複数プロファイル・アブレーション比較したものは無い。 | `simulation.py` + `scripts/run_experiments.py` で実施。合成データのみ、人間評価なしを明記。 |
| 新規機構の Android 実装 | **D（一部 C）** | なし。 | `android/src/dev/engawa/psm/` に純 Java 17 の移植候補 5 クラス + 自己テスト（25 checks）を追加。製品未接続。 |

## 3. 再実装しない既存機能（再利用・接続対象）

- 記憶の永続化・SQLite・archive/tombstone は `Store` / `NarrativeMemory` / `MemoryArchive` / `CompanionMemory` を再利用する。
- 検索は `NarrativeRecall` / `MemoryIndex` / `MemorySalientIndex` を土台にし、本ラボの階層スコアは追加特徴として渡す。
- 世界モデル・根拠維持・物語理解は `WorldModelSession` / `TruthMaintenanceLayer` / `NarrativeUnderstanding` を維持し、本ラボの `ReflectionEngine` はその上で仮説評価の構造を提供する。
- 感情は `OccAppraisal` / `Appraisal` / `Mood` / `MiruEmotionDynamics` を維持し、本ラボの有界 ODE はオプトインの拡張として比較する。
- 個人適応は `AdaptiveProfile` / `PersonalAdaptationPort` を維持し、明示設定優先・沈黙学習なし・削除再計算の契約を継承する。
- 身体表現は `EmbodiedBody` の既存 53 animation ID のみを使い、新規素材は追加しない。
- 自発発話は `SpontaneousSpeechGate` の LEGACY 既定/SHADOW 数値のみを維持し、DISTILLED は製品設定から有効化しない。

## 4. 本ラボが新規に埋める差分（研究プロトタイプ）

1. L0–L6 と必須メタデータを持つ統一 `MemoryRecord`、ordinal working memory、索引付き検索、階層的統合（重複統合・L5 意味要約・L4 daily digest・詳細/要約分離）。
2. 忘却 11 方式の比較と hybrid adaptive スコア、再想起の確信度非増幅・上限付き accessibility、archive と物理削除の分離。
3. 15 種のユーモア分類、候補属性、ハード安全ゲート、反復/鮮度/休止/復活/廃止の内輪ネタ状態機械、明示拒否の永続記憶、沈黙=unknown、根拠記憶必須の非捏造。
4. 構造化仮説・支持/反証・確信度の冪等再評価・予測的中/失敗・自己訂正・偶然を因果にしない検査・未来イベント拒否・モック委譲。
5. キャラクター自身の嗜好とユーザー嗜好の分離、経験に基づく有界ドリフト、ユーザー圧力への抵抗（反迎合）、削除時の event-sourced 再計算。
6. 指数 / 複数時定数 / 有界 ODE の感情ダイナミクス比較、数値発散・永久固定の防止、既存身体キュー語彙への写像。
7. 多次元関係性・明示的生活境界・不在不変・罪悪感/依存/排他性の非生成、オフライン軽量機能。
8. 11 プロファイル × 1–365 日（+1095 日プローブ）× dev/eval seed の合成長期シミュレーション、A–F 比較、10 アブレーション、容量 1k–300k 検索ベンチマーク、失敗事例、Android 純 Java 移植候補。

## 5. 監査上の注意（品質・安全性）

- 本ラボの数値はすべて **合成データ / モック / デスクトップ Python** の結果であり、実ユーザー・実機・人間評価ではない。既存製品の実機未検証事項（Motorola edge 40、実 DeepSeek API、Graph Memory の目標未達、DISTILLED 自動化保留）を引き継ぐ。
- 既存製品の削除・tombstone 実装は強固だが、新規ユーモア候補・内省仮説・人格イベントは追加キャッシュになり得るため、Handoff では既存 `Store.delete` / `deleteWork` / `clearAll` / `clearEpoch` へフックし、`deletion_generation` で復活を禁止することを必須条件とした。
- 既存 Phase 14 worktree は並行作業中のため未参照コミットとして扱い、本ラボの成果を自動的に製品へ混ぜない。
