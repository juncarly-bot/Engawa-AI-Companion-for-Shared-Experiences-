# Android 統合引き渡し仕様（ANDROID_INTEGRATION_HANDOFF）

- 対象: Engawa Android（Motorola edge 40 / Android 14+ 想定）。**実機未接続・未検証**。本研究は Android 本体コードを変更していない。
- 統合ベース: `origin/integration/phase13-embodied-speech-gate-2` = `eb378c5`（`dev.engawa.policy.SpontaneousSpeechGate` / `dev.muse.plus.SpontaneousSpeechIntegration` / `OccAppraisal` / `CompanionMemory` / `MemoryRecord` / `EventTimeline` / `BodyEvidenceGate` / `RuntimeBudget` を含む）。
- 成果物: 本リポジトリ `research/personality-shared-memory-lab/`。小型モデルは `models/exported/*.json` と `*.tsv`、パリティ検証用 Java は `java/TinyLinearModel.java`。
- 制約: 新規 GPU 学習なし、有料 API 0、研究ブランチ全体のマージなし、PC 連携保留、VOICEVOX・端末内汎用 LLM・公開リリースなし。すべての新機能は**既定 OFF / SHADOW / オプトイン**から開始する。

## 1. 再利用する既存 Android 基盤（変更しない）

| 既存クラス / 基盤 | 役割 | 本研究との接続 |
|---|---|---|
| `dev.engawa.episodic.MemoryRecord` | 記憶レコード（Layer: SHORT_TERM/WORKING/EPISODIC/SEMANTIC/PERSON/SHARED_EXPERIENCE/UNRESOLVED/PREDICTION/EMOTIONAL、Provenance、importance、confidence、valence、arousal、emotion、repeatCount、accessCount、lastAccessAt、pinned、tags、supersedes/supersededBy、variants、status） | 本研究の記憶スキーマを既存フィールドへ対応づけ。新規の巨大 DB は作らない |
| `CompanionMemory` / `AndroidSqliteStore` / `MemoryStore` / `Stage2Text` / `GroundingVerifier` | 記憶永続化・検索・検証 | 記憶検索の本命。本研究の reranker は既存検索結果の再順位付けだけを担当 |
| `NarrativeMemory` / `NarrativeRecall` / `EventTimeline` / `CommonEvent` | 物語記憶・イベントタイムライン | 冗談・考察・内輪ネタの参照元 ID を既存イベント/記憶 ID に紐づける。二重イベント発行しない |
| `OccAppraisal` / `AutonomyEmotion` / `Appraisal` / `Mood` | OCC 感情・気分 | 本研究の OCC 数理モデルは既存 `OccAppraisal.Reading` の範囲で利用し、既存の感情表示を置き換えない |
| `SpontaneousSpeechGate`（`dev.engawa.policy`） / `SpontaneousSpeechIntegration` | 自発発話の 3 値判定（LEGACY 既定、SHADOW デバッグ限定、DISTILLED 製品非選択） | 本研究のゲート・ユーモア必要性判定・考察選択を接続する唯一の境界。`SpontaneousSpeechIntegration.features` の暫定特徴は、Stage 8 仕様 `feature/stage8-android-integration-spec` `71f58df` の契約で置換可能 |
| `ReflectionTiming` / `PendingSpeechQueue` / `ConversationGuard` / `StanceLedger` / `CoViewingDirector` | 発話タイミング・保留・依存/反復ガード・意見台帳 | ユーモア/内輪ネタ/考察の発話前に既存の安全・タイミング・重複ゲートを通す |
| `EmbodiedBody` / `BodyEvidenceGate` / `SpontaneousEmbodiedBridge` | 無言身体反応・重複防止 | ユーモア不要時の `SILENT_EMBODIED` ヒントを既存アニメーション ID にのみ写像 |
| `RuntimeBudget` / `AdaptiveTurbo` / `Store` | 実行予算・メモリ/電池制御・prefs/削除 | 新規推論は軽量（数 µs〜数百 µs 想定）のみ。重い埋め込み/大型 LLM は端末内で動かさない |
| `Store` の削除フック（作品/個別記憶/全削除/同意撤回） | 削除整合性 | 新規状態（内輪ネタ、関連リンク、派生要約、キャッシュ、未解決仮説）をすべて削除フックに登録する |

## 2. 本研究から Android へ渡すもの（すべて研究試作・条件付き）

| モジュール | 出力 | サイズ（実測） | 本研究の結果（合成） | 推奨状態 |
|---|---|---:|---|---|
| **Humor necessity / timing gate** | 確率（0..1）→ ユーモアを検討してよいか | 930 B JSON（14 特徴、int8 同梱） | accuracy .857 / macro-F1 .857 / AUC 1.0（n=21 test, 代理ラベル） | **オプトイン SHADOW のみ**。既定は既存ゲート |
| **Humor candidate selector** | 候補スコア（複数候補の順位） | 1,438 B JSON（25 特徴） | oracle 比 .9624、安全違反 0（決定論ガード後） | オプトイン。生成は外部 API に限定委譲可、端末は選択と安全ガード |
| **Memory reranker** | 既存検索候補の再順位スコア | 1,073 B JSON（16 特徴） | 合成 test: evidence hit@10 .9531 / session .9844 / p95 7.2ms（Python）。LoCoMo では lexical が意味を上回る | オプトイン。**float32 のまま**（int8 は最大誤差 .613 と大きい）。既存 Stage3 検索を置換しない |
| **Reflection selector** | 構造化考察候補のスコア | 827 B JSON（12 特徴） | proxy rubric .8536 / grounded 1.0（合成 test 24 群） | オプトイン。未来情報・根拠なし候補は決定論的に除外 |
| **In-memory joke / reflection state** | 内輪ネタ記録・仮説台帳（JSON 構造） | 1 記録 ~数百 B | 内輪ネタ 365 日 policy 比較、削除復活 0 | 実装候補。既存 `MemoryRecord.tags`/`variants`/`UNRESOLVED`/`PREDICTION` へ保存 |
| **OCC temporal model** | 感情残存・気分・関係距離・意見改訂 | 重みなし（数式） | 24h 残存率 .1857、迎合耐性 1.0、不在非拒絶 1.0（合成） | 数式パラメータのみ。既存 `OccAppraisal` の拡張候補 |
| **Forgetting / consolidation policy** | 重要度・感情・想起頻度・時間による保持優先度 | 重みなし（数式） | 重要 hit@10 1.0 / 削除保持 0（合成） | 実装候補。既存 `MemoryRecord` の importance/repeatCount/accessCount/pinned を活用 |

> 上記サイズは `models/exported/*.json` の実バイト。全モデル合計 **4,268 B**（4.3KB 未満）。モデル重みは APK 非同梱の研究成果物であり、実機性能・実会話品質は未検証。

## 3. 接続インターフェース案（他ブランチ実装に過度に依存しない）

### 3.1 記憶検索 reranker
```
入力: 既存検索が返した候補リスト（最大 K=40、各候補の既存スコア・セマンティック類似・語彙重複・
      work一致・entity一致・importance・confidence・recency・user由来・pinned・correction/preference/joke種別・superseded）
出力: 候補ごとのスコア（float）。上位10件を既存タイムライン/回答生成へ渡す。
欠損: 候補0件・特徴抽出不可は既存順位をそのまま返す（fail-open でなく「既存を維持」）。
停止/削除: 削除済み/SUPERSEDED は候補から除外。作品/個別/全削除でキャッシュをクリア。
```
- 既存の `Stage3Engine` 検索結果を**置き換えず**、追加の再順位付けとして呼ぶ。`GroundingVerifier` の棄権判定は別レイヤーとして維持（合成 test で reject recall .667 / over-abstention 0）。
- Android 推論: 重みは `models/exported/memory_reranker.json` 相当を Java の `TinyLinearModel` 形式（TSV/定数）に変換。14–16 回の乗算加算。**数 µs オーダー想定（実機未計測）**。

### 3.2 ユーモア判定・内輪ネタ選択
```
入力（Gate）: ユーザーのユーモア許容（明示設定/学習EMA）、苦痛・緊張、活動、会話中、関係距離、明示拒否フラグ。
出力: 0..1 の必要性/タイミング確率。閾値未満・安全ガード該当時はユーモア候補を作らない。
入力（Selector）: 候補タイプ one-hot、文脈キーワード重複、具体性、簡潔さ、コールバック適合、鮮度、過去使用回数、安全リスク。
出力: 各候補のスコア。最終選択は決定論的安全ガード通過後のみ。
状態: InsideJokeRecord（joke_id, source_memory_ids, recurring_situation, humor_type, first/last_used_at,
      usage_count, freshness, context_relevance, relationship_context, explicit_positive/negative_feedback,
      sensitivity, retirement_status）。Store の作品/記憶/全削除で連鎖削除。ユーザー明示拒否で即時停止。
```
- **明示拒否・削除・秘密は特徴量に入る前に API 呼び出しを止める**。沈黙・利用時間・会話継続を報酬にしない。否定 FB 後 30 日は同ジョークを休止（本研究の `topic_cooldown` 方針）。
- API 連携は `DeepSeekContextBridge` 等の既存境界に限定（本研究では 0 回）。端末内で関連記憶・許可タイプ・感情・発話理由・抑止話題を整理し、生成は必要時のみ外部へ。DeepSeek プロンプトへ秘密・削除記憶を渡さない。

### 3.3 考察・仮説・感情・意見
```
HypothesisRecord: hypothesis_id, claim, support_ids, counter_ids, confidence, prediction, deadline,
                  history, status (open/amended/retired), created_at, evidence ids.
規則: 根拠 ID は現在時刻以前のイベント/記憶のみ。未来 available_ms は参照不可。
     生成仮説は Provenance.AI_INFERRED とし、観測事実へ自動昇格しない。
     改訂時は履歴を残し、支持・反証・確信度を更新。
OpinionRecord: topic, stance(-1..1), confidence, evidence_ids, updated_at, history。
      ユーザー圧力のみでは改訂せず、新しい観測証拠がある場合のみ改訂。
      ユーザー好み（USER_STATED）と AI 意見（AI_INFERRED）を別ストア/別フィールドで管理。
Emotion/Mood: OCC 17 感情 + 半減期 + 気分 EMA。関係距離/trust は不在・無反応で罰しない。
```
- 既存 `TruthMaintenanceLayer` の根拠 ID / `Ev` と整合させる場合は、`HypothesisRecord.support_ids` に同一の event_id を入れ、`WorldModelSession` の prediction ledger と混同しない。未来情報拒否は `EventTimeline` の availableMs 規則を再利用する。
- 既存 `OccAppraisal` の `Reading` と `StanceLedger` を置き換えず、オプトインの拡張状態として保存する。

## 4. スレッド安全・状態管理・欠損・停止時

| 項目 | 契約 |
|---|---|
| スレッド | 小型線形モデルは**メインスレッドで µs 以下**（実測は CPU デスクトップのみ）。重い検索・埋め込み・教師生成はワーカー。UI スレッドで I/O・大型モデルを動かさない |
| 状態 | `SpontaneousSpeechGate` の shadow カウンタは `AtomicLong`（既存）。InsideJoke/Hypothesis/Opinion は Store 永続化（SQLite/JSON）とし、immutable snapshot を読み取り、更新は単一スレッドまたは synchronized |
| 欠損 | 入力 null・NaN・範囲外は 0/既定へ clamps。schema 不一致・破損 JSON は fail-closed（機能 OFF）で既存動作へフォールバック。新規状態が読めなくても既存会話・ゲートを止めない |
| 削除 | `Store` の作品/記憶/全削除・同意撤回・権限変更で、関連する InsideJoke/Hypothesis/Opinion/要約/キャッシュを削除し、削除済み ID を参照する派生物を無効化（復活 0 をテスト）。 |
| 停止 | サービス停止で推論・タイマー・保留を停止。再起動で永続状態のみ復元。未保存の処理中候補は破棄。 |
| プライバシー | 生の画面テキスト・ASR 文・秘密をログ/保存モデル特徴へ入れない。SHADOW は数値カウンタのみ。学習・評価は同意済み/合成データのみ。 |
| 実行予算 | `RuntimeBudget` の SEVERE/画面消灯/バックプレッシャー時は新規推論・選択をスキップ。既存 `CompanionPolicy`/`SpontaneousSpeechIntegration` の LEGACY 結果を維持。 |

## 5. 段階導入（既定 OFF）
1. **LEGACY（既定）**: 新機能は未接続。既存 `SpontaneousSpeechGate` LEGACY・`CompanionPolicy`・`EmbodiedBody` の挙動不変。
2. **SHADOW（デバッグ限定）**: 新モデルは数値スコアとカウンタのみ記録。判断・API・身体・記憶に使わない。特徴量は生テキストなし。
3. **OPT-IN 実験**: ユーザーが明示的に有効化した場合のみ、選抜した軽量モデル（ユーモア必要性/候補選択、記憶 reranker、反省選択）を段階的に使用。実機 30/60 分トライアル、削除・権限撤回・アプリ切替・画面消灯/復帰を完走。
4. **本番既定化**: 実機検証・人間評価・法務/ライセンス確認・既存回帰テスト成功まで**行わない**。

## 6. 競合予想ファイルと注意点
- `engawa/app/src/main/java/dev/muse/plus/SpontaneousSpeechIntegration.java`（特徴写像の置換は Stage 8 仕様と共同）
- `engawa/app/src/main/java/dev/engawa/policy/SpontaneousSpeechGate.java` / `SpontaneousSpeechGateWeights.java`（重み・API 変更は既存パリティテストと同時）
- `engawa/app/src/main/java/dev/muse/plus/MuseOverlay.java`, `MainActivity.java`, `AutonomyHost.java`, `Ai.java`（接続点、他ブランチと競合しやすい）
- `engawa/app/src/main/java/dev/muse/plus/CompanionMemory.java`, `NarrativeMemory.java`, `MemoryArchive.java`, `Store.java`, `dev/engawa/episodic/*`（記憶永続化・削除フック）
- `engawa/app/src/main/java/dev/muse/plus/OccAppraisal.java`, `PersonalityLayer.java`, `ConversationGuard.java`, `PendingSpeechQueue.java`, `ReflectionTiming.java`, `StanceLedger.java`
- `engawa/app/src/main/java/dev/muse/plus/RuntimeBudget.java`, `RuntimeFlags.java`
- `engawa/app/src/main/assets/`（研究重みはテスト・承認・ポリシー更新なしに置かない。既存 `Stage8AdoptionPolicyTest` 等の禁止トークンを尊重）
- **本研究の成果物は `research/personality-shared-memory-lab/` のみ**であり、上記ファイルは変更していない。

## 7. 実機検証・未実施項目
- Motorola edge 40 実機でのメモリ・電池・発熱・CPU 推論時間（小型線形・Java・SQLite 永続化）。
- 実再生音/実画面/実会話での記憶検索・ユーモア選択・内輪ネタ・考察・人格の有効性と邪魔さ。
- 実 LLM（DeepSeek）経由のプロンプト遵守・費用・キャッシュ・PII リダクション（本研究 0 回）。
- 実機 SQLite マイグレーション、破損復旧、再起動、削除伝播、権限撤回、長時間トライアル。
- 人間評価（`HUMAN_EVALUATION_PROTOCOL.md`）と、実機/実データでの棄権・reject 校正。
