# ANDROID_INTEGRATION_HANDOFF.md — Android 統合準備・移植仕様

- **状態:** 研究プロトタイプ + 純 Java 17 移植候補 + 統合設計。**製品 `engawa/` は未変更**。
- **前提:** 新規フラグはすべて既定 OFF。新規の大規模 DB、ネイティブライブラリ、端末内汎用 LLM、常駐 Python、外部 API 追加は禁止。既存 `SQLite` / `NarrativeMemory` / `WorldModel` / `OccAppraisal` / `EmbodiedBody` / `SpontaneousSpeechGate` を再利用する。
- **有料 API:** 追加 0 回。複雑な反省の DeepSeek 委譲は既存 `Ai` の同意・予算・`CallBudget` 経路のみを使う設計とし、本ラボではモックのみ検証。

## 1. 純 Java 17 移植候補（`android/src/dev/engawa/psm/`）

| ファイル | 役割 | 対応 Python |
|---|---|---|
| `MemoryCard.java` | L0–L6 enum、必須メタデータ（memoryId/eventId/timestamp/source/confidence/emotionalSalience/importance/novelty/retrievalCount/lastRetrievedAt/layer/text/userConfirmation/archived/forgotten/pinned/deletionGeneration）、クランプ、L6 ピン不変条件 | `schema.py` |
| `ForgettingPolicy.java` | hybrid adaptive retention（power-law + importance/emotion/confidence + bounded rehearsal）、層別 archive 判定、pinned 保護、`touch()` は retrievalCount のみ更新し confidence 不変 | `forgetting.py` |
| `DeletionGuard.java` | 単調増加 generation、tombstone（ID/event/本文 SHA-256 先頭 16 hex のみ保持、生本文は消去）、再投入・旧スナップショット replay 拒否 | `memory.py` 削除部 |
| `HumorGuard.java` | ハード安全状況ブロック、明示拒否（joke/topic 永続）、7 日クールダウン、14 日休止、NO_RESPONSE を unknown として扱い状態非変更、内輪ネタ状態機械の核、削除フック | `humor.py` |
| `BoundedEmotion.java` | 高速/低速 2 層 + tanh 飽和インパルス + 有界減衰、既存身体キュー語彙 (`tense`, `win`, `interesting`, `emotional_silence`, `surprise`, `curious_lean`, `rest`, `idle_alive`) | `emotion.py` bounded_ode |
| `PrototypeSelfTest.java` | 依存ゼロ自己テスト（25 checks） | `tests/test_core.py` の一部 |

**実行確認（実施済み）:**

```powershell
$OUT = "$env:LOCALAPPDATA\Temp\opencode\psm-java-classes"
New-Item -ItemType Directory -Force $OUT | Out-Null
$files = Get-ChildItem android\src -Recurse -Filter *.java | ForEach-Object FullName
javac -encoding UTF-8 -d $OUT $files
java -cp $OUT dev.engawa.psm.PrototypeSelfTest
# => ALL JAVA PROTOTYPE TESTS PASSED (25 checks)
```

- Android API 互換: `java.security.MessageDigest`, `java.util.*`, `java.lang.Math`, Java 17 switch/enum のみ。Android の `minSdk 34` / `compileSdk 35` で追加依存なし。
- 注意: これは研究用候補であり、完全な階層メモリエンジン・検索索引・統合・内省・人格・関係性は Python プロトタイプで検証した。Android 実装時は下記のとおり既存クラスへアダプタとして組み込む。

## 2. 既存 Engawa へのマッピング（新規 DB を作らない）

| ラボ層 / 機構 | 既存製品クラス（再利用） | 追加するもの（案） |
|---|---|---|
| L0 瞬間観察 / L1 作業記憶 | `ContextEngine`（リングバッファ、`SceneEvent`） | 永続化しない。必要なら件数上限のまま |
| L2 セッション記憶 | `StoryGraph` digest / `NarrativeMemory` | 既存 `Digest` に `retention_policy` 相当のメタのみ |
| L3 日常エピソード / L4 長期エピソード | `Store.entries`, `NarrativeMemory`, `StoryGraph`, `WorldModelSession` の `Ev` ログ | 既存 `MemoryArchive.Item` / narrative JSON に任意フィールド（`retrieval_count`, `last_retrieved_at`, `retention_policy`, `deletion_generation`, `user_confirmation`）を追加。旧 JSON は欠損値を既定値で読む |
| L5 意味・人物・価値観・好み | `StoryGraph` facts/entities, `Bond`, `KnowledgeCore`, `AdaptiveProfile` | 要約は既存 `MemoryArchive` の cold 詳細 + `StoryGraph` digest を再利用。別 DB テーブルを作らない |
| L6 明示ピン留め | `Store.entries`（新規 `pinned` メタまたは `priority` 予約値）+ `narrative` フラグ | `retention_policy=pinned` / `pinned=true`。自動忘却・要約によるアーカイブから除外。ユーザー明示削除は可能 |
| 階層検索 | `NarrativeRecall` + `MemoryIndex`（BM25）+ `MemorySalientIndex` | 既存 BM25 スコアに importance / emotional_salience / retention / layer_bonus / confirmation を加算。候補上限（例 500–1200）で 100k でも p95 目標を狙う。実機計測必須 |
| 統合・忘却 | `NarrativeMemory` の reindex / digest、`AutonomyMemory.evict`、`MemoryArchive` | 日次/週次の軽量ジョブ（既存 `saveNarrative`/worker 上）で重複統合・L5 gist・L4 digest・hybrid archive。削除は `MemoryArchive.delete` / `Store.clearEpoch` と同一世代で行う |
| 削除伝播 | `Store.delete`, `Store.deleteWorkEntries`, `Store.clearAll`, `clearEpoch`, `NarrativeMemory.forgetStoredText`, `WorldModelSession.forget*`, `AdaptiveProfile.forget*`, `KnowledgeGateway.forget*`, `Diary.Book.forget*`, `Predictions.forget*`, `AutonomyHost.forget*` | 新規 `HumorStore` / `ReflectionLedger` / `CharacterTasteLedger` を削除フックへ登録。tombstone と `deletion_generation` を既存 `narrative` 行（小さな JSON）へ保存し、ロード時に旧世代・削除 ID・削除本文ハッシュを除外 |
| ユーモア / 内輪ネタ | `SpontaneousSpeechGate`（発話判断）、`EmbodiedBody`（無言反応）、`PendingSpeechQueue`、`PersonalityLayer`（反復・安全）、`Dialogue`/`Prompts` | 新規オプトイン `HumorEngine`（Java 候補 `HumorGuard` を拡張）。候補は `source_memory_id` 必須（記憶由来の場合）。安全状況・明示拒否・humor_averse を最優先。無言ツッコミは既存 `EmbodiedBody` ID のみ（`tense`, `nod`, `curious_lean`, `surprise`, `emotional_silence` 等） |
| 構造化反省 | `WorldModelSession.deliberation`, `TruthMaintenanceLayer`, `NarrativeUnderstanding`, `ReflectionTiming`, `Predictions` | 既存 `Ev` ID を根拠 ID とする仮説台帳（支持/反証/確信度/状態/履歴）を追加。`availableMs <= now` を必須、反復評価は冪等、偶然は association 止まり、`Ai` 委譲はモック→同意時のみ既存 CallBudget 経由 |
| キャラクター独自嗜好 | `AutonomyPersona`（priors/seed interests）, `AutonomyOpinion`, `AutonomyInterest`, `StoryGraph` opinions, `AdaptiveProfile` | ユーザー嗜好（明示/観測）とキャラ嗜好（固定 baseline + 経験イベント）を別キーに。経験は小さな有界ステップ、ユーザー圧力は上限付き抵抗、削除時はイベントから再計算。`story:slow_burn` 等のトピック名はプロダクト用に再設計 |
| 多次元感情 | `OccAppraisal`, `Appraisal`, `Mood`, `EmotionContinuity`, `MiruEmotionDynamics` | 既定は既存 45 分指数減衰のまま。オプトインで fast/slow 有界モデルを追加し、`Appraisal.Feeling` / `Mood.event` / `EmbodiedBody` へ変換。数値は常にクランプ |
| 多次元関係性 | `Bond`, `AdaptiveProfile`, `LifeSupport`, `ReflectionTiming` | 単一好感度を追加しない。familiarity / topic_sharedness / humor_receptivity / conversational_closeness / comfort_with_silence を独立に保持。不在・利用減で減点しない。明示的境界（humor_averse、活動別頻度、no_proactive）を尊重。オフライン時も身体・記憶検索・考察は動作 |

## 3. 追加フラグ設計（すべて既定 OFF・独立に無効化可能）

| フラグ（例） | 既定 | 制御する範囲 |
|---|---|---|
| `personalityMemorySchema` | `false` | 統一メタデータ、L5 semantic consolidation、L4 digest、L6 pin（既存経路は不変） |
| `personalityAdaptiveForgetting` | `false` | hybrid adaptive archive（false なら既存の保持/アーカイブのみ） |
| `humorEngine` | `false` | 状況ユーモア候補生成（`humor_averse` 等の明示設定を常に優先） |
| `insideJokeMemory` | `false` | Callback / 内輪ネタ状態機械（`humorEngine` の上位） |
| `structuredReflection` | `false` | 仮説・証拠・反証・再評価台帳（既存 `WorldModelSession.deliberation` は維持） |
| `characterOwnTastes` | `false` | キャラ自身の嗜好進化・反迎合（ユーザー嗜好とは別キー） |
| `multiscaleEmotion` | `false` | 2 時定数/有界 ODE の追加感情層（既存 `OccAppraisal` は不変） |
| `relationshipDimensions` | `false` | 独立関係性次元と明示境界（`Bond` は維持） |

- すべて `SharedPreferences` 既定 false。release ビルドでは `SHADOW`/`DISTILLED` 同様に開発者設定以外から有効化しない。
- 削除・プライバシー設定・同意撤回・全削除時は、フラグに関係なく関連キャッシュ・台帳・tombstone を同期更新する。

## 4. 削除・保持の必須契約（Android 実装時）

1. `Store.delete(id)` / `deleteWork` / `clearAll` の既存連鎖に、新規の humor/refl. ledger/character taste キャッシュを追加する。`clearEpoch` を保存・遅延書き込みのガードに使う。
2. 各派生レコード（L5 gist、L4 digest、内輪ネタ、反省仮説の証拠、人格イベント）は元 `memory_id` / `event_id` を持ち、元が削除されたら同一トランザクションまたは同一 main-thread コミットで削除/再計算する。
3. tombstone には削除 ID・event ID・本文ハッシュ・`deletion_generation` のみ保存し、生本文は保存しない。ロード時に削除済み ID/本文ハッシュを再水和・復元しない（`MemoryArchive` の既存 tombstone と統合）。
4. `L6_PINNED` は自動忘却・要約アーカイブから除外するが、**ユーザー明示削除は例外なく削除**する。
5. 再起動・バックアップ復元・`MemoryArchive` 再生成・`WorldModelSession` replay の各経路で削除済みが復活しないことをテストする。

## 5. オフライン・費用・性能

- 新機構はすべて端末内 CPU で完結。API 呼び出しを追加しない（ユーモア生成・内省・検索・忘却はローカル）。
- 複雑な反省のみ `Ai.Request(task="reflect",...)` 等の既存同意・予算経路へ委譲可能。送信前に PII フィルタ・`CallBudget`・`shareContext` 同意・オフライン判定を必須とする。本ラボではモックのみ。
- 検索候補上限（500）と転置索引で 100k 記憶 p95 を狙う（最終実行の Python 研究値: 100k p50/p95/p99 = 19.9 / 23.0 / 164.1 ms、300k p95 5.5 ms、推定 storage 100k 約 35.3 MB / 300k 約 80.7 MB。実行負荷で変動する Python 推定値であり実機 PSS ではない）。実機 Java では別途計測する。

## 6. 段階的ロールアウトと実機 A/B

1. **Phase A（研究）:** 本ラボの純 Java 候補を既存クラスに依存しない単体テストで維持。製品未接続。
2. **Phase B（Shadow）:** フラグ OFF のまま、読み取り専用でハイブリッドスコア・ユーモア候補・反省仮説をログへ数値記録（発話・身体・保存を変更しない）。既存 `SpontaneousSpeechGate` の SHADOW と同様、debug の開発者設定のみ。
3. **Phase C（実機 A/B）:** Motorola edge 40 / Android 15 実機で、既存設定・同意・削除・バッテリー・PSS・CPU・発熱を計測。LEGACY と Shadow で判断・発話・API 呼び出し回数が同一であることを確認。その後、各フラグを個別にオプトイン有効化した限定 A/B を実施。
4. **Phase D（人間評価）:** ユーモアの面白さ・不快感・タイミング・関係性への影響は、自動指標ではなく人間評価プロトコル（盲検比較、倫理同意、中止基準）で評価する。合成指標だけで合格としない。
5. **実装前チェックリスト:**
   - [ ] 実機で削除→再起動→バックアップ復元→アーカイブ再生成の復活 0 件
   - [ ] 同意撤回・全削除で新規台帳/キャッシュ/ユーモア候補が全消去
   - [ ] 深刻相談・健康・秘密・喪失・緊迫でのユーモア 0 件（実機ログ）
   - [ ] 明示拒否後の同話題ユーモア 0 件
   - [ ] L6 ピン留めが自動忘却・統合で消えない／明示削除で消える
   - [ ] 100k 記憶検索 p95、PSS、CPU、バッテリー、発熱を実機計測
   - [ ] API 費用追加 0、オフライン動作、既存テスト全通過、lint 0 errors

## 7. 既知の未確定事項

- 本ラボの合成結果（Recalls, 不適切率 0 等）は実機・実ユーザーでの保証ではない。特に重要記憶 recall は合成プローブに対する値で、実データのノイズ・多言語・OCR 誤りを含まない。
- ユーモアの面白さと `humor_receptivity` の推定は未検証。明示設定を常に優先し、観測から過剰推定しない。
- `deletion_generation` を既存 `narrative` JSON のどこへ保存するか、既存の `MemoryArchive` tombstone 形式・マイグレーションとどう統合するかは実装設計時に決定する。
- 既存 Phase 14 統合 worktree は並行作業中で未検証。統合時は `integration/phase13-embodied-speech-gate` / Phase 14 の最新コミットを再取得し、`SpontaneousSpeechGateBridge` 等との競合を確認する。
