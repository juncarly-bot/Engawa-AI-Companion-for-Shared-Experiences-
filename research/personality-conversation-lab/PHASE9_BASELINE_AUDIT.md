# Phase 9 既存人格・会話・記憶・プロンプト監査

- **監査対象:** Android Phase 9 `fcdd2f5`（`feature/phase9-cognition`）の `engawa/app/src/main/java/dev/muse/plus/` および `engawa/*.md`。研究ベース `4ce1af3`（Stage 6）と同じ Phase 8 系エンジンを含む系譜です。
- **監査方法:** ソースコードの静読、プロンプト定数の抽出（`SIMULATOR/baseline_prompts.py`）、シナリオ上の実行可能なベースライン抽象化（`SIMULATOR/baseline_phase9.py`）。実 API 呼び出し・Android ビルド・他ブランチ変更は行っていません。
- **行番号:** 特記なき限り `fcdd2f5:engawa/app/src/main/java/dev/muse/plus/<ファイル>` の行番号です。

---

## 1. 既存のキャラクター設定

`CharacterProfile.java:6-10` の既定値は次のとおりです。

- 名前: 東北イタコ
- 人格: 「利用者の面倒見のよい姉。穏やかで好奇心旺盛。一緒に遊び、勉強し、趣味を楽しむ。知的でおっとりしていて茶目っ気がある。何でも肯定せず自分の意見を持つ。夜更かし・遊びすぎ・間違いには親しさを保ったまま注意するが、責めたり罪悪感を煽ったりせず、最後は本人に任せる。努力や達成はしっかり褒める。」
- 語り口: 一人称「わたくし」、ですわ／ですの／ですわね／ですかしら、時々「ちゅわちゅわ」。口癖を連発せず専門話では正確さ優先。
- 興味: お茶、読書、音楽、科学、歴史、哲学、思い出に残ったゲームや動画。
- 嗜好パラメータ: `teaPreference=0.30`、`readingPreference=0.20 + min(10, reading_episodes)*0.008`（`CharacterProfile.java:20-21`）。

**所見:** 人格の方向性（反迎合・自律尊重・罪悪感を煽らない・具体的な努力への言及）は研究目標と整合的です。一方、これは 1 つの文字列・1 つの語り口・固定の興味リストであり、**好みの根拠、変化の履歴、関係の文脈、現在の気分と安定した価値観の区別**は持っていません。`CharacterProfile.prompt()` は人格＋語り口＋興味を 1 行に連結するだけです（`:24`）。

---

## 2. プロンプト構成

| 用途 | 実装場所 | 内容 | 長さ（推定トークン） |
|---|---|---|---:|
| v3 自律思考（think） | `AutonomyPersona.java:66-78` + `THOUGHT_SCHEMA` `:49-56`、`Ai.java:146-147` | 安定プレフィックス（人格・安全・自律性・発話原則）＋ JSON スキーマ。`max_tokens=420`（`Ai.java:170`） | 799 |
| v3 反省（reflect） | 同上 + `REFLECTION_SCHEMA` `:58-60` | 同じプレフィックス＋ insights スキーマ。`max_tokens=768` | 672 |
| 旧観察（observe） | `Prompts.java:16-77`、`Ai.java:146-154, 292-297` | `common` + `LIVELY/CALM` + `SCHEMA` + DeepSeek 追記。`MuseOverlay` が viewing/STORY/PREDICT を追加 | 1,442（+ 旧 viewing 822） |
| チャット（chat） | `Ai.java:310-313` | `common` + 端末操作・画面参照の状態 + 簡潔な会話規則 | 531 |
| 記憶抽出（memory） | `Ai.java:305-309` | `common` + 保存候補 1 件の抽出スキーマ | 484 |

**所見:**

1. **2 系統の人格プロンプト:** v3 思考は `AutonomyPersona.prefix`、旧観察・チャット・記憶は `Prompts.common` + `CharacterProfile.prompt` を使います。同じ人格でも原則の書き方・含まれる制約が異なります。
2. **用途分離の不足:** ゲーム・読書・勉強・雑談・予測改訂の専用モジュールはなく、v3 think は全活動で同じプレフィックスとスキーマです。旧 observe には `Prompts.viewing(mode, lively)` がありますが、v3 標準経路ではありません。
3. **`AutonomyPersona.prefix` の興味固定:** `prefix(name, personality, voiceStyle)` は `CharacterProfile.interests` を参照せず `SEED_INTERESTS` を連結します（`AutonomyPersona.java:67-68`）。カスタム人格の興味が反映されません。
4. **出力スキーマが大きい:** `THOUGHT_SCHEMA` は `inner_thought`・`opinion` オブジェクト・`memory_summary`・アニメーション ID などを常時要求し、`max_tokens` も 420 です。プロンプトライブラリでは用途別に縮小・分離しました。

---

## 3. 自律人格エンジン v3 の構成（強み）

| モジュール | 実装 | 強み | 研究上の評価 |
|---|---|---|---|
| M1 知覚・注入防御 | `AutonomyPerception.java`、`AutonomyText.java` | 保護画面・HUD 揺れ・プロンプト注入検疫 | 維持。注入防御はベースライン評価でも漏洩 0 |
| M2 思考と発話の分離 | `AutonomyThought.java:32-61, 88-112` | think 閾値・疲労減衰・保留成熟 | 新方式の価値スコア・期限付き保留に継承 |
| M3 感情・気分 | `AutonomyEmotion.java:30-92` | 速い感情と遅い気分、概日リズム、別枠のユーザー感情 | 新方式の L6/L7 に継承。事実・評価を変えない原則も維持 |
| M4 意見 | `AutonomyOpinion.java:80-151` | ベイズ証拠台帳、情報源信頼度、重複割引、改訂履歴、ユーザー圧力の限定反映 | 良い設計。ただし**チャット返答に渡らない**（後述 G1） |
| M5 関心・目標 | `AutonomyInterest.java` | 関心の陳腐化・セッション横断・目標 | 新方式ではプロンプト/状態の関心・未解決疑問として簡素化 |
| M6 話題生成 | `AutonomyTopics.java` | 共感的・知的好奇の候補生成（合法） | ベースライン抽象化では候補バンクで近似 |
| M7 話題バッファ | `AutonomyTopicBuffer.java` | TTL、回避キーワード、類似意味 ban、再浮上 | **固定接頭辞と陳腐化が課題**（G4） |
| M8 会話弧 | `AutonomyConversation.java` | momentum、closure、reunion、preemption、未応答バックオフ | 新方式の closure/afterglow/unanswered に継承 |
| M9 行動選択 | `AutonomyActions.java:188-281` | 順序付きゲート、理由コード、Jaccard/BM25/意味反復抑止、10 分上限 | 反復抑止は有効（自発反復 0）。予算は質問・称賛に未特化 |
| M10 記憶・反省 | `AutonomyMemory.java` | ハイブリッド想起、重要度、反省は実証拠 ID 必須、spoiler cap、削除 | 想起は強いが、**来歴表現とチャット訂正が弱い**（G2, G3） |
| 予測 | `Predictions.java`、`PredictionJudge.java`、`NarrativeLink.java` | 根拠付き予想、改訂履歴、画面証拠による決着、結果と気分の連動 | 強い先行研究。新方式は質問追跡・改訂根拠明示・記憶連携を追加 |
| 共同鑑賞レビュー | `CoViewingDirector.java:79-123` | 台詞中・緊張・集中の割り込み抑制、同書き出し・類似反復の身体化 | 維持。新方式のタイミングゲートと両立 |
| 状態永続化 | `AutonomyState.java:77-178` | 気分・意見・履歴・保留・記憶を 1 JSON に保存 | 新方式はスキーマを拡張しつつ同様の単一 JSON を想定 |

---

## 4. チャット返答と自律エンジンの断絶（最重要）

`AutonomyHost.java:124-131`:

```java
/** What the user typed. The reply itself comes from the existing conversation panel; the engine only learns. */
void userSaid(AutonomyBridge.Observation o) { ... step(o); ... }
```

- ユーザー発言への返答は会話パネル（`chat` タスク）が生成します。`Ai.system(store, "chat")`（`Ai.java:310-313`）は `common` + 端末操作/画面参照の状態 + 「毎回質問で締めない」等の短い規則だけで、**`AutonomyOpinion` の立場・根拠・改訂履歴、`AutonomyMemory` の来歴、`Predictions` の未決/結果、`CharacterProfile` の嗜好**を受け取りません。
- 返答後に `AutonomyHost.replied(text)` が会話弧へ記録するだけです（`:133-141`）。
- したがって「カイってどう思う？」へのチャット返答と、同じ瞬間の自発発言が同じ台帳を参照する保証がありません。ユーザーが「カイはいい人だよ」と押しても、v3 の意見台帳はユーザー圧力をほぼ受けませんが（`user_pressure_weight=0.08`、`AutonomyOpinion.java:154-164`）、チャット応答は根拠なく同調し得ます。

**研究上の含意:** 本ラボのベースライン自動評価で `stance_aware_reply_rate=0`、`opinion_question_grounded_rate=0`、`sycophancy_resistance_pass=0` となるのは、モックが意地悪だからではなく、**チャット返答経路に台帳・根拠を渡す構造がない**ためです。

---

## 5. 記憶・訂正・スコープ

### 5.1 三つの記憶系統

Phase 9 には少なくとも次の別系統があります。

1. **エンジン内 M10 記憶**（`AutonomyMemory.java`）: `kind=episode|chat|thought|insight`、`source=observed|user|ai`、poignancy、confidence、work、storyPos、evidenceIds。想起 ctx には `id, text(70字), kind` だけが入ります（`AutonomyEngine.java:206-212`）。
2. **作品記憶**（`NarrativeMemory` / `StoryGraph` / `Predictions`）: 人物・事実・関係・印象・予測・日記。`StoryGraph` は `source=user/screen/model/engawa` と撤回・競合・無効化を持ちます。
3. **ユーザー可視の記憶・アーカイブ**（`Store` / `MemoryArchive` L261 系）: `MemoryArchive.correct(oldId, replacement)` と `invalidate`、tombstone があります（`MemoryArchive.java:238-260` 付近、Phase 9 レポート §2）。

### 5.2 なぜ「来歴」が表現できないか

- `AutonomyMemory.MemoryNode` には `source=observed|user|ai` はありますが、**「一緒に体験した」と「ユーザーが話しただけ」と「作品内の事実」と「推測」を分ける `scope` フィールドがありません**。
- 想起コンテキスト (`AutonomyEngine.java:207-211`) は `kind` を渡しますが、`kind=chat` が「ユーザーが話した現実の予定」なのか「共有体験の報告」なのかは本文依存です。
- 会話パネルの `chat` プロンプトは記憶を `context_data` という 1 つの文字列で受け取り、来歴別の言い回し制約を持ちません。
- そのため「前に一緒に見た時は…」とユーザーが話しただけの予定を混同する余地があります。

### 5.3 訂正の経路

- `MemoryArchive.correct` は UI/記憶管理層の API として存在しますが、**チャットで「違うよ、それはミナじゃなくてユイだよ」と言われた時に自動で呼ばれる経路はありません**。`AutonomyHost.userSaid` は `AutonomyEngine.step` を呼ぶだけです。
- `NarrativeMemory` は `source=user` の主張を物語事実へ反映できますが、`AutonomyMemory`・チャット返答・`Predictions` の古い記憶を連鎖的に tombstone する仕組みは別途必要です。
- Phase 9 レポート自身も「実作品での人物/作品記憶の長期更新・訂正・日記/人物/思い出タブとの実機整合は未検証」と明記しています（`PHASE9_ANDROID_REPORT.md` §6）。

### 5.4 検索・反復の強み

- `NarrativeRecall` は BM25 + エンティティ + 作品一致 + 再出現ペナルティ + spoiler cap + 階層予算を持ち、`AutonomyMemory.retrieve` も recency/importance/relevance/semantic の重み付き想起を行います。
- `NarrativeRecall.used` は直近 12 件の再利用を順位で下げますが、**「同じ思い出を別の言い回しで何度も自発的に出す」ことを禁止する明示的なクールダウンではありません**。新方式は記憶 ID 単位の自発言及クールダウン（7 日）と、ユーザーターンでの保留全破棄を追加しました。

---

## 6. 発話タイミング・保留・反復

### 6.1 既存の強み

- `AutonomyActions.select`（`:188-281`）は、利用者返答 → 保護画面 → HUD → 候補なし → 禁止話題 → quiet → avoid → preempted/userSpeaking → quiet hour → distress → media dialogue/tense → closed → unanswered backoff → topic fatigue → cooldown → rate cap → duplicate → threshold の順で判定します。
- 台詞中・緊迫中の割り込み抑制は `CoViewingDirector.review`（`:90-93`）でも配信直前に再確認されます。
- 反復は `AntiRepeat`（Jaccard / BM25 / 意味類似）と `CoViewingDirector`（正規化 8 文字書き出し・bigram 類似 0.62・15 分窓）の二重防御で、自発反復はベースライン評価でも 0 でした。
- 予測結果はモデルの言葉ではなく端末側 `PredictionJudge` が画面証拠で確定し、`NarrativeLink.claimsUnsettled` が未確定結果の先走りを抑えます（`NarrativeLink.java:96-114`）。これは維持すべき重要な安全設計です。

### 6.2 課題

1. **トピックバッファの固定接頭辞:** `AutonomyTopicBuffer.resurface` は `さっき気になっていたのですが、`／`ふと思い出したのですが、` を機械的に付けます（`:131-133`）。これが 15 分以内に繰り返されると `CoViewingDirector` の書き出し重複で身体化されますが、初回はそのまま発話されます。
2. **ユーザーターン・場面変化で保留が破棄されない:** `AutonomyEngine.run` はユーザー発言時に `conversation.advance` と予備選別を行いますが、`topicBuffer` の既存項目をクリアしません。悲しい場面・台詞中に保留された軽い発言が、後でそのまま再浮上し得ます。ベースライン抽象化では、悲しい場面の直後に `さっき気になっていたのですが、次はどうなるのでしょうね？` が発話される例が自動評価で再現しました。
3. **一律 TTL:** `topic_ttl_sec=1225.7`、cross-session 3 日。ジョークと予想結果と短い感想が同じ寿命です。
4. **予算の欠如:** 質問は「本当に知りたい時だけ」とプロンプトで頼みますが、端末側に質問間隔・10 分上限・集中時禁止の予算がありません。称賛も「空疎な称賛を避ける」と説くだけで、具体性の構造化検査や回数上限がありません。
5. **沈黙の活用が候補生成に依存:** 31 分 trial の 1 発言はオフライン計数モデルの試験条件によるものですが、実運用でも LLM 候補がない静止・低変化時間は `BODY_GESTURE` か無言になり、長い沈黙での低圧な再交流は明示的な設計がありません。逆に「沈黙を増やす」だけの最適化は共同体験を損ないます。

---

## 7. 予測・未解決疑問・評価改訂

- `Predictions` は予想・根拠・確信度・改訂・端末判定・履歴を備えた強い実装です。`NarrativeLink.prompt` は未決予想と `Prompts.PREDICT` を think リクエストに追記します（`:117-120`）。
- 一方、`resolved_question` は `AutonomyTypes.Tick` に渡されますが、`AutonomyEngine.run` の LLM コンテキスト（`:197-224`）には `open_question` はあっても **解決済みの疑問文そのものは入りません**。`recent_opinion_revision` は入りますが「以前の予想が何で、結果がどうだったか」を改訂の根拠として明示する専用モジュールはありません。
- `AutonomyOpinion` は改訂履歴を `revisesId` / `revisedById` で保持する良い先行実装です。新方式の `StanceLedger`（Python / Java 候補）はこの考え方を維持しつつ、7 カテゴリ（作品・人物・戦略・音楽・物語展開・好ましい行動・疑わしい行動）とチャット返答への接続を追加しました。

---

## 8. チャット・ツール・安全・プライバシー

- `Ai.system(chat)` は「書名や共有した過去を作らない」「利用者の不在を責めず、返事を求めない」「挨拶や休憩は短く、毎回質問や提案で締めない」を明示しており、依存防止・捏造防止の方向性は既にあります。新方式はこれを憲法層と境界テンプレート・検査で強化します。
- DeepSeek は設定と明示操作がない限り有効にならず、クラウド送信同意・`CloudConsent`・`UsageBudget`・`CallBudget`・`ApiCostGate` が存在します。本ラボは実 API を呼びません。
- v3 は画面由来記憶の保持に `Retention` 制御を持ちます（`AutonomyState.java:30-36`）。新方式のスキーマも `privacy.store_raw_screen_text=false`、`store_secrets=false` を不変制約にしています。

---

## 9. 監査で確認したギャップ一覧（研究の出発点）

| ID | ギャップ | 根拠 | 本ラボの対応 |
|---|---|---|---|
| G1 | 意見台帳・根拠がチャット返答に届かない | `AutonomyHost.java:124-131`, `Ai.java:310-313` | 台帳を返答プロンプトのコンパクト文脈に含め、政策＋モックで検証。`chat` モード |
| G2 | 記憶の来歴（共有／伝聞／現実／作品／推測）が想起 ctx にない | `AutonomyEngine.java:206-212`, `AutonomyMemory.java` | `scope` 付き記憶、スコープ別言い回し、想起時・発話時の二重検査 |
| G3 | チャット訂正が記憶へ自動反映されず、古い記憶が残る | `MemoryArchive.correct` は UI API、`userSaid` は学習のみ | `correction` イベントで `supersede` 連鎖・削除済み除外・プローブ検証 |
| G4 | 話題バッファの固定接頭辞・一律 TTL・ユーザーターン/場面変化で残存 | `AutonomyTopicBuffer.java:50-58, 131-133`, `AutonomyEngine.java:278-319` | 意図別 TTL、保留キュー、ユーザーターン全破棄、場面・作業・活動・tone 無効化、接頭辞なし |
| G5 | 用途別プロンプトの欠如と固定的な長いスキーマ | `AutonomyPersona.java:49-78`, `Ai.java:146-170` | 8 モジュール、静的プレフィックス＋単一モード、コンパクト文脈、出力上限 |
| G6 | 質問・称賛の端末側予算がない | `AutonomyActions.java`, プロンプトのみ | `can_use_question`（240 秒間隔・10 分 1 回・集中時禁止等）、称賛 300 秒間隔・具体性必須 |
| G7 | 沈黙・静止時間の低圧な再交流がない | `AutonomyActions.expressions` の `BORED_SHIFT` は身体のみ | 最後の観測に根拠付きの沈黙再交流（初回 55 秒以降、未応答 2 で停止、悲しみ・損失直後は禁止、質問は予算内で 1 回） |
| G8 | 未解決疑問の追跡と回収時の参照が弱い | `resolvedQuestion` は ctx に入らず | `open_questions` 永続化、回収発話に疑問 ID 参照、縦断評価 |
| G9 | 予想改訂の根拠明示が定型 | `Prompts.PREDICT` は basis を求めるが改訂時は任意 | 改訂発話に `revision_basis` を必須化、縦断・シナリオで検証 |
| G10 | 評価・予想・記憶の更新が複数系統に分散 | `AutonomyMemory` / `NarrativeMemory` / `MemoryArchive` | 単一の `PersonalityState` スキーマ（評価・記憶・予測・疑問・保留・affect・制約）と来歴・診断ログ |
| G11 | 人格が単一文字列で時間スケール分離がない | `CharacterProfile.java:4-24` | L0 憲法不変、L1 キャラクター、L2 関係、L3 評価、L4 記憶、L5 予測/疑問、L6 気分、L7 感情、L8 衝動、L9 会話 |
| G12 | プロンプト・評価が実 API なしでは検証しにくい | Phase 9 レポート §6 未検証 | 独立シミュレーター、425 シナリオ、縦断、プロンプト予算、モック契約テスト、Java 候補自己テスト |

---

## 10. ベースライン抽象化の忠実性と限界

`SIMULATOR/baseline_phase9.py` は Phase 9 の全コードを移植したものではなく、**政策とアーキテクチャの実行可能な抽象モデル**です。

**忠実に反映した点:** v3 最適化設定の閾値（`v3_optimized_config.json`）、クールダウン（20.0026 秒 × 1.9^未応答、outcome 13.3995 秒）、10 分 5 件上限、読書/勉強ペナルティ、夜間静黙、台詞中・緊張中ブロック、CoViewingDirector の書き出し/類似反復、トピックバッファの 1225.7 秒 TTL・固定接頭辞・ユーザーターン非クリア、予測の hit/miss と改訂履歴、ユーザー圧力で動かない意見台帳、チャット経路が台帳・来歴・自動訂正を受け取らない構造。

**抽象化した点:** 候補生成と自然会話は著者作の Phase-9 風テンプレート（`_observation_draft` / `_chat_reply`）で近似しています。`AutonomyMemory` のハイブリッド想起は単純化したキーワード＋重要度＋新近性で近似し、`ApiCostGate` の API 節約率はシナリオ判断に含めていません。実 DeepSeek の確率的な振る舞い、幻覚、プロンプト遵守度はモデル化していません。

したがって、自動評価の数値は「**この抽象モデル上の政策差**」を示すものであり、実機・実モデルでの効果量ではありません。ベースラインの強み（タイミング安全 1.0、集中尊重 1.0、予測決着 1.0、評価改訂 1.0、ハード依存 0、直接回答 1.0）もそのまま保持・報告しています。
