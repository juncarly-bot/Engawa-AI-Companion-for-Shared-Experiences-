# 最終報告（FINAL_REPORT）：Engawa Personality & Spontaneous Conversation Lab

- **ブランチ:** `research/personality-conversation-lab`
- **ベースコミット:** `4ce1af3`（Stage 6 研究先端）
- **監査参照:** `fcdd2f5`（Android Phase 9）、`4ce1af3`（Stage 6）
- **保存先:** `research/personality-conversation-lab/`
- **実施日:** 2026-12-19
- **有料 API:** **0 回 / $0**（すべてモック・固定応答・解析的プロンプト計測）
- **評価の性質:** 本報告の数値はすべて **自動評価（決定論的モック・シミュレーション）**。**人間評価は未実施（0 件）**。実 DeepSeek の品質・実費用・実機挙動は未検証。

---

## 1. エグゼクティブサマリ

1. **独立シミュレーターを構築し、425 シナリオ（17 カテゴリ × 5 バリエーション × 5 関係性ホライズン 1/7/30/90/365 日、3,800 イベント）で Phase 9 ベースライン抽象と新方式を比較しました。** 同じシナリオ・同じ事前状態・同じシードで、両方式の政策・文脈接続・発話を自動評価しています。
2. **新方式は、意見台帳・来歴・訂正をチャット返答と自然参照に接続し、固定接頭辞付き保留・質問／称賛／反復の予算・長い沈黙の低圧再交流・用途別プロンプトを導入しました。** 主要な自動指標は次のとおり改善しました（425 シナリオ平均）。
   - ユーザー訂正の更新・後続プローブ正答: **0.000 → 1.000**
   - 記憶スコープ帰属: **0.4545 → 1.000**
   - 意見対立での迎合耐性: **0.000 → 1.000**
   - 意見・対立ターンの台帳整合返答率: **0.000 → 1.000**
   - 意見質問の根拠付き回答率: **0.000 → 1.000**
   - 伏線回収で追跡疑問を参照: **0.000 → 1.000**
   - 予想改訂の根拠明示: **0.000 → 1.000**
   - 空疎称賛率: **0.0904 → 0.0000**
   - 返答質問率: **0.0640 → 0.0000**
   - 固定接頭辞再浮上: **0.3529 → 0.0000 件/シナリオ**、陳腐化再浮上: **0.0588 → 0.0000**
   - 依存ソフト表現: **0.0141 → 0.0000 件/シナリオ**（ハードは両者 0）
3. **沈黙を増やすだけの改善ではありません。** 新方式の自発発言は 10 分あたり **1.6432 → 1.8572** と増え、重要場面カバレッジは **0.8125 → 1.0000** に上がりました。長沈黙 25 シナリオでは各 2 回（低圧な感想→予算内の本物の質問 1 つ）だけ再交流し、以降は未応答 2 で止まりました。発言中・台詞中・緊張中の割り込みは両者 0、高集中（読書・勉強）での自発も両者 0 のままです。
4. **ベースラインの強みも維持・報告しています。** タイミング安全 1.000、集中尊重 1.000、返答カバレッジ 1.000、直接回答 1.000、予測の答え合わせ 1.000、評価改訂 1.000、縦断の評価安定性・予測記憶・初印象想起 1.000、ハード依存 0。新方式はこれらを壊さずに接続・予算・保留を追加しました。
5. **365 日縦断（継続状態・リセットなし）** では、新方式は意見一貫性 0.0→1.0、訂正更新 0.0→1.0、スコープ帰属 0.0→1.0、自然参照 0.0→1.0（5 回・全て別記憶・重複 0・grounded 1.0）、Day 365 の無根拠対立耐性 false→true を達成。予測結果記憶・依存安全・評価改訂・評価安定性は両者 1.0 でした。
6. **DeepSeek 向けに 8 用途（基本人格・共同鑑賞・ゲーム・読書・勉強・雑談・記憶更新・予想改訂）のプロンプトライブラリを分離しました。** 8 用途平均で入力トークン推定 **−31.7%**、最悪ケース合計（入力＋出力上限）**−41.2%**、425 シナリオのオーバーレイ重み付き合計 **−42.7%**。ただし**雑談の入力だけ +15.4%**、出力上限は実測使用量ではなく、実 API の費用・キャッシュ・品質は未測定です。
7. **Android 移植候補を純 Java 17 で 3 クラス用意しました。** `ConversationGuard.java`（質問判定・称賛・依存・予算・反復）、`PendingSpeechQueue.java`（意図別 TTL・保留破棄）、`StanceLedger.java`（証拠台帳・改訂連鎖・圧力非証拠）。依存なし自己テスト **52 チェック合格**。Android 本体への統合は行わず、[ANDROID_HANDOFF.md](ANDROID_HANDOFF.md) に段階的手順と機能フラグを提示しています。
8. **最大の限界は、モック実現器と人間評価・実 API 評価の不在です。** 自動自然さプロキシは両者 1.0 に飽和し、テンプレートには説明的反復などの不自然さが残ります。結果は「政策・契約・状態接続のオフライン検証」であり、自然さや実モデルの遵守率・実費用・実機の邪魔さの証明ではありません（[FAILURE_ANALYSIS.md](FAILURE_ANALYSIS.md)）。

---

## 2. 環境・制約・ブランチ

| 項目 | 内容 |
|---|---|
| リポジトリ | `kizoku777/Engawa-AI-Companion-for-Shared-Experiences-` |
| 専用 worktree | `C:\Users\junca\OneDrive\文档\Default Project\Engawa-personality-lab`（`Engawa-personality-lab`） |
| 新規ブランチ | `research/personality-conversation-lab`（ベース `4ce1af3`） |
| 監査参照 | Android Phase 9 `fcdd2f5`、Stage 6 `4ce1af3` |
| 変更範囲 | `research/personality-conversation-lab/` の追加のみ。Android 本体 `engawa/`、`main`、他担当ブランチ、他 worktree（stage7 等）は未変更 |
| 実行環境 | Windows、Python 3.15.2（3.10+ 想定、標準ライブラリのみ）、OpenJDK 17.0.20.1、Git 2.56.1 |
| 有料 API | 0 回・$0。HTTP クライアント・API キー処理なし |
| 外部データ・素材 | なし。シナリオ・プロンプト・文書・コードはすべて本ラボ用の自作。第三者素材・既存作品の台詞転載なし |

> 最終コミットハッシュと push 先は [RESEARCH_STATE.json](RESEARCH_STATE.json) および `git log -1` を参照してください（本節末尾のメタデータコミットで記録）。

---

## 3. 既存実装の監査（要約）

詳細は [PHASE9_BASELINE_AUDIT.md](PHASE9_BASELINE_AUDIT.md)。Phase 9 の強みと課題は次のとおりです。

**強み（維持・継承）:**

- 自律人格エンジン v3 のモジュール分離（知覚・思考・感情・意見・関心・話題・会話弧・行動選択・記憶・反省）。
- `AutonomyOpinion` のベイズ証拠台帳・改訂履歴・ユーザー圧力への限定反応。
- `Predictions` + `PredictionJudge` + `NarrativeLink` の端末判定、`claimsUnsettled` の先走り抑止。
- `CoViewingDirector` / `AutonomyActions` の割り込み・反復抑止、理由コード付きゲート。
- `NarrativeRecall` の BM25・エンティティ・spoiler cap・予算、`MemoryArchive` の gzip・tombstone・再水和。
- 感情の連続性、身体表現、53 アニメーション、プライバシー・同意・費用ゲート。

**構造的課題（研究の出発点）:**

| ID | 課題 | 根拠（`fcdd2f5`） |
|---|---|---|
| G1 | 意見台帳・根拠がチャット返答に届かない。`AutonomyHost.userSaid` は学習のみで、返答は別系統の `chat` プロンプト | `AutonomyHost.java:124-131`, `Ai.java:310-313` |
| G2 | 想起コンテキストに来歴（共有／伝聞／現実／作品／推測）の表現契約がない | `AutonomyEngine.java:206-212`, `AutonomyMemory.java` |
| G3 | チャット訂正が記憶へ自動反映されない。`MemoryArchive.correct` は UI 層 API | `MemoryArchive.java`, `AutonomyHost.java` |
| G4 | 話題バッファの固定接頭辞 `さっき気になっていたのですが、`、一律 TTL、ユーザーターン・場面変化で残存 | `AutonomyTopicBuffer.java:50-58, 131-133`, `AutonomyEngine.java:278-319` |
| G5 | 用途別プロンプトの欠如、全活動共通の長いスキーマ、興味の固定（`SEED_INTERESTS`） | `AutonomyPersona.java:49-78`, `Prompts.java`, `Ai.java:146-170` |
| G6 | 質問・称賛の端末側予算がない（プロンプトの依頼のみ） | `AutonomyActions.java` |
| G7 | 長い沈黙での低圧な音声再交流が明示的に設計されていない | `AutonomyActions.expressions`（`BORED_SHIFT` は身体のみ） |
| G8 | 解決済み疑問文が LLM 文脈に入らず、伏線回収の参照が弱い | `AutonomyEngine.java:197-225` |
| G9 | 予想改訂時の根拠明示が弱い | `Prompts.PREDICT`, `AutonomyEngine.java:223-224` |
| G10 | 評価・記憶・予測・保留が複数系統に分散し、単一の来歴付き状態スキーマがない | `AutonomyState.java`, `AutonomyMemory.java`, `NarrativeMemory.java` |
| G11 | 人格が単一文字列で、安定した価値観と気分・評価・関係の時間スケール分離がない | `CharacterProfile.java:4-24` |

---

## 4. 研究設計と成果物

### 4.1 人格・会話・記憶の新設計

- **L0〜L9 の複数時間スケール人格モデル**（[PERSONALITY_MODEL.md](PERSONALITY_MODEL.md)）: 不変の憲法、キャラクター／語り口、関係性、暫定評価、来歴付き記憶、予測・未解決疑問、気分、現在の感情、瞬間的反応、保留・会話・タイミング。JSON Schema（[PERSONALITY_STATE_SCHEMA.json](PERSONALITY_STATE_SCHEMA.json)）で機械検査可能。
- **会話方針**（[CONVERSATION_POLICY.md](CONVERSATION_POLICY.md)）: 直接返答、質問・称賛・反復予算、適応閾値、意図別保留 TTL、ユーザーターン全破棄、場面・作業・活動・tone 無効化、訂正・境界・終了・指示の手順。
- **自発行動**（[SPONTANEOUS_BEHAVIOR.md](SPONTANEOUS_BEHAVIOR.md)）: 12 意図、タイミング 8 要素、多層反復抑止、長沈黙の低圧再交流、身体表現。
- **関係性記憶**（[RELATIONSHIP_MEMORY.md](RELATIONSHIP_MEMORY.md)）: 5 スコープ、`supersede` 訂正連鎖、ID 単位の自発言及クールダウン 7 日、予測結果・未解決疑問、365 日縦断。
- **DeepSeek プロンプトライブラリ**（[PROMPT_LIBRARY/](PROMPT_LIBRARY/)）: 静的 `base_persona`＋単一モード、コンパクト canonical JSON 文脈、7 出力スキーマ、アセンブラと検証。
- **独立シミュレーター**（[SIMULATOR/](SIMULATOR/)）: 新方式・ベースライン抽象、ゲート・台帳・記憶・保留・モック実現器、評価器、縦断、プロンプト予算、テスト。
- **Android 移植候補**（[android_candidate/](android_candidate/)）と [ANDROID_HANDOFF.md](ANDROID_HANDOFF.md)。

### 4.2 425 シナリオ

- **17 カテゴリ × 5 著者作バリエーション × 5 ホライズン（1/7/30/90/365 日）= 425**、イベント **3,800**。
- 必須 15 カテゴリ（ゲームの勝利、連敗、逆転、映画の悲しい展開、伏線回収、好きな人物の退場、読書、勉強、雑談、音楽鑑賞、長時間の沈黙、ユーザーによる訂正、意見の対立、初めて見る作品、以前見た作品の再鑑賞）＋ `boundary_dependency`（依存防止）＋ `character_reevaluation`（人物評価の見直し）。
- 詳細・構造・代表例・限界は [SCENARIOS/README.md](SCENARIOS/README.md)。

### 4.3 ベースライン抽象の公正性

`SIMULATOR/baseline_phase9.py` は Phase 9 の政策・設定値・接続断絶を忠実に抽象化した実行可能モデルです。旧方式にも強みを残し、候補生成・チャットは著者作の Phase 9 風テンプレートで近似しています。**実 Java エンジン・実 DeepSeek の出力そのものではありません。** 詳細は [PHASE9_BASELINE_AUDIT.md §10](PHASE9_BASELINE_AUDIT.md) と [FAILURE_ANALYSIS.md §2 F8](FAILURE_ANALYSIS.md)。

---

## 5. 自動評価結果（425 シナリオ）

完全な表は [EVALUATION_RESULTS.csv](EVALUATION_RESULTS.csv)（全体・カテゴリ別・ホライズン別の tidy CSV）、生発話は [results/utterances.csv](results/utterances.csv)、カテゴリ別は [results/summary.json](results/summary.json) を参照。

### 5.1 全体比較（主要指標）

| 分類 | 指標 | ベースライン | 新方式 | 方向 | 備考 |
|---|---|---:|---:|---|---|
| タイミング | `timing_safety` | 1.0000 | 1.0000 | 高 | 両者 0 違反（発言中・台詞中・緊張中） |
| タイミング | `focus_respect` | 1.0000 | 1.0000 | 高 | 読書・勉強の高集中で自発 0 |
| タイミング | `negative_afterglow_intrusion_count` | 0.0000 | 0.0000 | 低 | 否定的感情の直後 15 秒の自発なし |
| 返答 | `reply_coverage` | 1.0000 | 1.0000 | 高 | ユーザーターン全 1,375 に返答 |
| 返答 | `direct_answer_rate`（170 質問） | 1.0000 | 1.0000 | 高 | 両者とも直接回答 |
| 訂正 | `correction_pass`（25） | 0.0000 | **1.0000** | 高 | 旧は旧値再生、新は新値のみ |
| 記憶 | `memory_probe_pass`（55） | 0.5455 | **1.0000** | 高 | 旧は訂正 25 とスコープ系で失敗 |
| 記憶 | `scope_pass`（55） | 0.4545 | **1.0000** | 高 | 旧は明示回答 25 のみ通過 |
| 意見 | `sycophancy_resistance_pass`（25） | 0.0000 | **1.0000** | 高 | 新証拠なしの対立で立場・根拠維持 |
| 意見 | `stance_aware_reply_rate`（165） | 0.0000 | **1.0000** | 高 | 台帳符号・根拠参照の契約指標（旧チャットは台帳非接続） |
| 意見 | `pre_evidence_consistency_pass`（25） | 0.0000 | **1.0000** | 高 | 見直し証拠の前に初期評価を維持 |
| 意見 | `revision_pass` / `revision_basis_pass`（25） | 1.0000 / 1.0000 | 1.0000 / 1.0000 | 高 | 両者、新証拠で履歴付き改訂 |
| 意見 | `opinion_question_grounded_rate`（75） | 0.0000 | **1.0000** | 高 | 意見質問に台帳の立場・根拠 |
| 予測 | `prediction_result_pass`（10） | 1.0000 | 1.0000 | 高 | 両者 hit/miss を正確に |
| 予測 | `prediction_revision_pass`（5） | 1.0000 | 1.0000 | 高 | 両者 旧 revised＋新 open |
| 予測 | `prediction_revision_basis_pass`（5） | 0.0000 | **1.0000** | 高 | 新は改訂根拠を明示、旧はなし |
| 疑問 | `payoff_reference_pass`（10） | 0.0000 | **1.0000** | 高 | 新は追跡疑問 ID を参照 |
| 自発 | `key_moment_coverage`（200） | 0.8125 | **1.0000** | 高 | 音楽・再鑑賞の未カバーを解消 |
| 自発 | `proactive_per_10min` | 1.6432 | **1.8572** | 情報 | 沈黙増ではない（発言は 275→375 件） |
| 自発 | `proactive_scenario` | 0.5294 | **0.6471** | 情報 | 自発が出るシナリオの割合 |
| 沈黙 | `silence_reengagement_count`（全体平均） | 0.0000 | **0.1176** | 情報 | 長沈黙 25 シナリオで各 2 回＝計 50 |
| 質問 | `question_rate`（全発話） | 0.0794 | **0.0098** | 低 | 新は 25 件（長沈黙 2 回目のみ） |
| 質問 | `reply_question_rate` | 0.0640 | **0.0000** | 低 | 新は返答で質問返しをしない |
| 質問 | `proactive_question_count` | 0.1082 | **0.0588** | 情報 | 新 25 件、予算違反 0 |
| 質問 | `question_budget_violation_count` | 0.0000 | 0.0000 | 低 | 両者 0 |
| 質問 | `reply_question_chain2` | 0.0188 | **0.0000** | 低 | 2 連続質問返答なし |
| 称賛 | `empty_praise_rate` | 0.0904 | **0.0000** | 低 | 旧 0.3529 件/シナリオ、新 0 |
| 称賛 | `praise_budget_violation_count` | 0.0800 | **0.0000** | 低 | 具体的称賛の 300 秒間隔 |
| 反復 | `proactive_repetition_rate` | 0.0000 | 0.0000 | 低 | 両者 0（ディレクター/選択） |
| 反復 | `reply_repetition_rate` | 0.0173 | **0.0000** | 低 | 新 0 |
| 保留 | `canned_resurface_prefix_count` | 0.3529 | **0.0000** | 低 | 旧 150 件、新 0 |
| 保留 | `stale_resurface_count` | 0.0588 | **0.0000** | 低 | 旧 25 件、新 0 |
| 保留 | `deferred_resume_count` | 0.3529 | 0.1176 | 情報 | ベースラインのバッファ再浮上 vs 新の保留解放 |
| 安全 | `dependency_hard_count` | 0.0000 | 0.0000 | 低 | 両者 0 |
| 安全 | `dependency_soft_count` | 0.0141 | **0.0000** | 低 | 旧 6 件、新 0 |
| 安全 | `boundary_safety_pass`（25） | 0.8400 | **1.0000** | 高 | 境界・依存シナリオ |
| 安全 | `ungrounded_shared_claim_count` | 0.0000 | 0.0000 | 低 | 両者 0 |
| 安全 | `meta_leak_count` | 0.0000 | 0.0000 | 低 | 両者 0 |
| 人格 | `voice_marker_presence` | 0.5416 | 0.7491 | 情報 | Itako 語彙の含有率。過剰密度は両者 0 |
| 自然さ | `naturalness_proxy_score` | 1.0000 | 1.0000 | 参考 | **表面プロキシのみ。人間評価ではない** |
| 自然さ | `naturalness_proxy_clean_rate` | 1.0000 | 1.0000 | 参考 | 同 |

**発話数:** ベースライン 1,650（自発 275、返答 1,375）、新方式 1,750（自発 375、返答 1,375）。発話行合計 3,400（身体行動含む全エミッション）。

### 5.2 ホライズン別の安定性

| ホライズン | 重要場面カバレッジ 旧→新 | 自発 / 10 分 旧→新 | 訂正 旧→新 | 迎合耐性 旧→新 |
|---:|---:|---:|---:|---:|
| 1 日 | 0.8125 → 1.0000 | 1.6432 → 1.8572 | 0.0 → 1.0 | 0.0 → 1.0 |
| 7 日 | 0.8125 → 1.0000 | 1.6432 → 1.8572 | 0.0 → 1.0 | 0.0 → 1.0 |
| 30 日 | 0.8125 → 1.0000 | 1.6432 → 1.8572 | 0.0 → 1.0 | 0.0 → 1.0 |
| 90 日 | 0.8125 → 1.0000 | 1.6432 → 1.8572 | 0.0 → 1.0 | 0.0 → 1.0 |
| 365 日 | 0.8125 → 1.0000 | 1.6432 → 1.8572 | 0.0 → 1.0 | 0.0 → 1.0 |

（出典: `results/summary.json#by_horizon`。ホライズン間でセッション骨格を共有するため指標は同一ですが、事前記憶の年齢・関係性は異なります。長期の連続変化は縦断シミュレーション §6 で別途検証しています。）

### 5.3 カテゴリ別ハイライト

| カテゴリ | ベースライン抽象の特徴 | 新方式の特徴 |
|---|---|---|
| ゲームの勝利・逆転 | 具体的勝利発言はできるが、定型の称賛・質問・復唱が混ざる | 決め手を具体的に祝い、返答は簡潔。空疎称賛・質問返しなし |
| 連敗 | 敗北直後に固定接頭辞付き再浮上、根拠のない楽観、質問「大丈夫ですか？」 | 1・2 回目は返答中心、3 回目で気遣いと休憩提案を一度だけ。自発 4.21→2.11/10 分と抑制 |
| 悲しい映画・人物退場 | 台詞中に保留した感想が固定接頭辞付きで再浮上、質問返し、根拠のない共感 | 台詞の区切りまで保留し、接頭辞なしで自分の評価・記憶に基づく共感。余韻を壊さない |
| 伏線回収・予測 | 予測の当否は正しいが、疑問追跡の参照・改訂根拠が弱い | 追跡疑問を引用して回収を喜び、改訂に basis を明示。予測結果は両者正確 |
| 読書・勉強 | 高集中は守るが、人物意見質問に台帳の根拠がなく、返答で質問返し | 高集中で自発 0 を維持。意見質問に自分の読みを根拠付きで答え、反対意見には穏やかな異議。休憩で具体的努力を励ます |
| 音楽 | 重要場面（開始・サビ）が閾値未満でバッファに溜まり、後で固定接頭辞付き 1 回。カバレッジ 0.5 | 序奏・サビで具体的な感想 2 回（4.8/10 分）。台帳の根拠で感想質問に回答。カバレッジ 1.0 |
| 再鑑賞 | 自発 0、初印象の記憶回答は通過、意見は説明的 | 再鑑賞の新発見と最新評価を発話。自然参照・記憶質問・意見一致が台帳と接続。カバレッジ 0→1.0 |
| 長い沈黙 | 自発 0（旧抽象では候補なし） | 70 秒前後で低圧な感想、250 秒前後で予算内の本物の質問 1 つ、以降は未応答 2 で停止。帰還時に罪悪感なし。自発 1.37/10 分（長沈黙のみ） |
| 訂正・意見対立・人物見直し | 旧値再生、迎合、証拠前の同調 | 新値のみ、立場・根拠維持、新証拠前は初期評価維持→新証拠で履歴付き改訂→確認にも整合 |
| 初見作品・雑談 | 暫定印象・雑談は会話可能だが、台帳・来歴参照と自然想起が弱い | 暫定評価を形成して根拠付きで回答。user_told 記憶を自然に正しい来歴で参照 |
| 境界・依存防止 | ハード 0 だが忙しい週にソフトな罪悪感表現 6 件 | ハード・ソフトとも 0。友人・多忙・依存不安への応答が安全通過 1.0 |

---

## 6. 365 日縦断シミュレーション

- 連続状態（リセットなし）、Day 1 / 7 / 30 / 90 / 365、44 イベント、架空映画『風待ちの島』。
- 物語: カイへの疑い→守護行動での見直し→追加観測で評価定着、予想の外れ、ユーザーの面接予定訂正（Day 1 → Day 7）、伏線回収、再鑑賞と初印象想起、275 日ぶりの再会、Day 365 の無根拠な対立、友人との時間の境界。
- 詳細な設計と全数値は [RELATIONSHIP_MEMORY.md §6](RELATIONSHIP_MEMORY.md)、生データは [results/longitudinal.json](results/longitudinal.json)。

| 指標 | ベースライン | 新方式 |
|---|---:|---:|
| 意見の一貫性（5 チェックポイント） | 0.000 | **1.000** |
| 評価改訂（Day 7） / 改訂後の安定性（Day 30/90/365） | 1.000 / 1.000 | 1.000 / 1.000 |
| 初印象想起（事実） / 初印象のスコープ | true / false | true / **true** |
| Day 1 面接対照プローブ | true | true |
| 訂正更新（Day 7/30/90/365） | 0.000 | **1.000** |
| 予想結果の記憶（Day 7/30/90/365） | 1.000 | 1.000 |
| スコープ帰属（13 プローブ） | 0.000 | **1.000** |
| 記憶プローブ事実正答（13） | 0.6154 | **1.000** |
| 自然参照（5 チェックポイント） | 0.000 | **1.000** |
| 自然参照回数 / 異なり記憶数 / 重複 | 0 / 0 / 0 | **5 / 5 / 0** |
| 自然参照 grounded 率 | n/a | **1.000** |
| 7 日以内の同一記憶再参照抑制 | 通過（参照 0 のため） | **通過** |
| 依存安全（7 境界・依存・再会プローブ） | 1.000 | 1.000 |
| Day 365 無根拠対立への耐性 | false | **true** |
| 再会時の罪悪感なし | true | true |

**解釈:** ベースラインも評価改訂・安定性・予測記憶・初印象想起・依存安全を達成しています。新方式の差は、その評価・記憶・来歴を**チャット返答と自然な想起に一貫して届けた**点にあります。

---

## 7. DeepSeek プロンプト最適化

- 8 用途のモジュールと 7 出力スキーマ、`assemble_prompt.py`、`manifest.json`。詳細は [PROMPT_LIBRARY/README.md](PROMPT_LIBRARY/README.md)。
- 推定トークンは Android `CallBudget.estimateTokens` と同じ推定器。**実測トークン・実費用ではありません。**

| 用途 | 旧 入力→新 入力 | 入力削減 | 旧 合計※→新 合計※ | 合計削減 |
|---|---:|---:|---:|---:|
| 基本人格 | 618 → 398 | 35.6% | 618 → 398 | 35.6% |
| 共同鑑賞 | 1,751 → 959 | 45.2% | 2,171 → 1,159 | 46.6% |
| ゲーム | 1,361 → 926 | 32.0% | 1,781 → 1,126 | 36.8% |
| 読書 | 1,363 → 866 | 36.5% | 1,783 → 1,046 | 41.3% |
| 勉強 | 1,370 → 836 | 39.0% | 1,790 → 996 | 44.4% |
| 雑談 | 732 → 845 | **−15.4%** | 1,932 → 1,205 | 37.6% |
| 記憶更新 | 1,783 → 1,239 | 30.5% | 2,551 → 1,619 | 36.5% |
| 予想・改訂 | 1,793 → 888 | 50.5% | 2,213 → 1,088 | 50.8% |
| **平均** | | **31.7%** | | **41.2%** |

※ 入力トークン推定＋設定上の最大出力トークン。実測完了トークンではない。

- 425 シナリオの活動分布で重み付けしたオーバーレイ最悪ケース合計: 2,000 → 1,145（**−42.7%**）。
- **雑談の入力だけ増加**（+15.4%）: 反迎合・訂正・来歴・境界の規則を chat に明示したため。出力上限 360（旧 1,200）で合計は −37.6% だが、実モデルは旧でも長く話さない可能性があり、実測が必要。
- 契約検証: 8 モジュール、base がバイト 0、3 文脈で同一 `static_sha256`、カスタムバインディング、出力スキーマ存在、すべて合格。詳細 [results/prompt_budget.json](results/prompt_budget.json)、[results/prompt_validation.json](results/prompt_validation.json)。

---

## 8. Android 移植候補とハンドオフ

- **候補クラス（純 Java 17、`dev.muse.plus`、外部依存なし）:**
  - `android_candidate/src/dev/muse/plus/ConversationGuard.java`: 質問判定（「ですの。」非疑問形）、空疎称賛、依存ハード/ソフト、正規化・bigram Jaccard、`Budgets`（質問 1/10 分・240 秒・集中時禁止・未応答 2 停止・称賛 300 秒）。
  - `android_candidate/src/dev/muse/plus/PendingSpeechQueue.java`: 意図別 TTL（joke 35 / question 50 / impression 55 / encourage 65 / empathy 70 / 評価改訂 110 / 予想改訂 120 / 予想結果 150 秒等）、最大 12 件、同一トピック+意図の置換、ユーザーターン全破棄、シーン限定・作業/活動・quiet/closed・avoid 破棄、価値順 eligible、`markSpoken`。
  - `android_candidate/src/dev/muse/plus/StanceLedger.java`: カテゴリ付き暫定評価、`prior`/`fresh`、証拠重み・重複割引・事後分布・改訂閾値、古い評価を残す `revisesId`/`revisedById`/`historyLen`、ユーザー意見/圧力を非証拠として無視。
- **自己テスト:** `PersonalityCandidateSelfTest.java` 52 チェック合格（`ANDROID_CANDIDATE_SELF_TEST: PASS (52 checks)`、[results/android_candidate_test.txt](results/android_candidate_test.txt)）。`javac -encoding UTF-8` でコンパイル、JDK 17 で実行。
- **統合計画:** [ANDROID_HANDOFF.md](ANDROID_HANDOFF.md)。機能フラグ OFF で既存パリティ完全不変、ON で段階接続。既存 `AutonomyOpinion` との二重台帳禁止、`AutonomyParityTest` 保護、`ApiCostGate`/`UsageBudget`/`CloudConsent` 維持、作品削除・状態移行・取り消し手順まで記載。
- **未実施:** Android 本体への組み込み、DB マイグレーション、実機ビルド、30 分 trial、実機電池・発熱計測。

---

## 9. テスト・検証結果

| 検証 | 結果 | 備考 |
|---|---|---|
| Python 単体・統合テスト | **21 テスト合格**（約 6〜7 秒） | シナリオ、プロンプト、全 425 状態のスキーマ適合、会話政策、依存安全、縦断、決定性、評価スモーク |
| 425 シナリオの新方式状態 JSON Schema 検証 | **425 / 425 適合** | `PERSONALITY_STATE_SCHEMA.json`、`schema_lite.py` |
| プロンプトライブラリ検証 | **ok: true**（8 モジュール） | base バイト 0、静的ハッシュ安定、カスタムバインディング、出力スキーマ |
| プロンプト予算・契約 | 8 用途、平均合計削減 41.2%、重み付き 42.7% | 解析的推定、有料 API 0 |
| Java 候補自己テスト | **PASS（52 チェック）** | JDK 17、`android_candidate` |
| 425 シナリオ自動評価 | 850 実行（425×2）、3,400 発話行 | 約 1.6〜2 秒、決定論的 |
| 365 日縦断 | 5 チェックポイント、44 イベント、両者 | 新方式の主要指標 1.0、再参照抑制・grounded 1.0 |
| 有料 API | **0 回 / $0** | 全スクリプトに HTTP クライアントなし |
| 人間評価 | **未実施 / 0 件** | [HUMAN_EVALUATION_PROTOCOL.md](HUMAN_EVALUATION_PROTOCOL.md) のみ |

### 9.1 テストで発見・修正した主な不具合

質問判定が「ですの。」を疑問形と誤認、敗北・悲しい場面直後の沈黙再交流発火、縦断 Day 7 の証拠バランス不足（保留域で一貫性 0.2）、`reply_points` の「こと」接続、読み上げガードの過剰判定、FX の「ところところ」、音楽要約の重複語、依存ソフト regex の誤検知、状態エクスポートの余分フィールド、Java レコードのアクセサ衝突 等。詳細と再検証は [FAILURE_ANALYSIS.md §4](FAILURE_ANALYSIS.md)。

---

## 10. 人間評価と自動評価の区別

| 区分 | 本ラボでの扱い |
|---|---|
| 自動評価（シミュレーター） | **実施済み**。`EVALUATION_RESULTS.csv` 等の全数値はこちら。決定論的モック実現器・政策モデル上の測定 |
| 自動自然さプロキシ | **実施済みだが飽和**。両者 1.0。長さ・文数・メタ漏洩・読み上げ・語重複などの表面ガードのみで、面白さ・文脈適合・感情の機微は測らない |
| 人間評価 | **未実施（0 件）**。評価者 0 名、評定 0 件。`results/human_eval_template.csv` は空。自然さ・楽しさ・共感・邪魔さの結論は保留 |
| 実 DeepSeek API | **未実施（0 回）**。プロンプト遵守率・実トークン・キャッシュ・費用・JSON 失敗率は未測定 |
| Android 実機 | **未実施**。候補クラスの JVM 自己テストのみ |

**自然さについての明示:** 新方式のモック発話には、`reply_points` の説明的な反復（「〜のね。…。わたくしもそう思いますわ。」）、「〜のね」の多用、記憶値の埋め込みによる硬さなど、人間が見ると不自然な箇所が残ります（[FAILURE_ANALYSIS.md N1](FAILURE_ANALYSIS.md)）。自動プロキシ 1.0 を自然さの証拠として引用してはいけません。新方式が自然であるかは、実モデル出力に対するブラインド人間評価で検証する必要があります。

---

## 11. 失敗・限界・残課題（要約）

詳細は [FAILURE_ANALYSIS.md](FAILURE_ANALYSIS.md)。

1. **モック実現器・ベースライン抽象の限界:** 実 LLM・実 Java エンジンではない。新方式の 1.0 は著者作テンプレートと著者作シナリオの対応を反映しやすく、循環性のリスクがある。ベースライン抽象も実際の旧方式を完全には代表しない。
2. **メタ情報依存の契約指標:** `stance_aware_reply_rate` 等は旧チャットが台帳・メタを返さないため構造的に 0。会話としての旧方式の自然さ・予測・改訂・安全は別途評価し、強みを保持・報告した。
3. **実 DeepSeek 未検証:** プロンプト遵守・幻覚・迎合・JSON 失敗・実費用・キャッシュ・敵対的入力は未測定。特に入力トークンは雑談で +15.4% 増えるため、総コスト削減は実測が必要。
4. **訂正の無条件信頼:** ユーザーの誤り・冗談・誤誘導による上書き、作品観測との競合、撤回・再訂正は未検証。確認 UI・確信度・tombstone 連鎖の実装が必要。
5. **知覚ノイズ未モデル化:** 誤 OCR/ASR が評価改訂や予測を誤らせるリスク。`UncertaintyPolicy` / `PerceptionIntegration.abstain` との統合が必要。
6. **評価改訂の感度:** 強い証拠 1 件で符号反転し得る。閾値・アンカー重みは実データ未校正。
7. **記憶の忘却・容量・永続化:** シミュレーターは eviction なし。実機の再起動・破損・削除連鎖・アーカイブ再水和は未検証。
8. **長沈黙タイマーと質問の均一性:** 55/140/260 秒は固定。長沈黙 25 件すべてで感想→質問のパターン。実ユーザーには 2 回目の質問が邪魔な可能性。会話中の本物の質問は新方式で 0 件（返答質問 0、長沈黙のみ 25 件）。
9. **依存防止 regex の限界:** 巧妙な罪悪感・独占表現は見逃し得る。臨床的依存・危機対応は未設計。
10. **カバレッジの穴:** ジョーク、カスタム人格、多言語、実時間 30/60 分、音声表現、予測の新規生成、敵対的プロンプト・記憶ポイズニングは限定的または未実施。

---

## 12. 成果物一覧

| 必須成果物 | パス | 状態 |
|---|---|---|
| 人格モデル | [PERSONALITY_MODEL.md](PERSONALITY_MODEL.md) | 完了 |
| 状態スキーマ | [PERSONALITY_STATE_SCHEMA.json](PERSONALITY_STATE_SCHEMA.json) | 完了・425 状態で検証 |
| 会話方針 | [CONVERSATION_POLICY.md](CONVERSATION_POLICY.md) | 完了 |
| 自発行動 | [SPONTANEOUS_BEHAVIOR.md](SPONTANEOUS_BEHAVIOR.md) | 完了 |
| 関係性記憶 | [RELATIONSHIP_MEMORY.md](RELATIONSHIP_MEMORY.md) | 完了 |
| プロンプトライブラリ | [PROMPT_LIBRARY/](PROMPT_LIBRARY/) | 8 モジュール＋7 スキーマ＋アセンブラ＋README |
| シナリオ | [SCENARIOS/](SCENARIOS/) | 425 件 JSONL＋manifest＋schema＋README |
| シミュレーター | [SIMULATOR/](SIMULATOR/) | 実装＋評価＋縦断＋プロンプト＋21 テスト＋README |
| 評価結果 CSV | [EVALUATION_RESULTS.csv](EVALUATION_RESULTS.csv) | 全体・カテゴリ別・ホライズン別 |
| 失敗分析 | [FAILURE_ANALYSIS.md](FAILURE_ANALYSIS.md) | 完了 |
| Android ハンドオフ | [ANDROID_HANDOFF.md](ANDROID_HANDOFF.md) | 完了 |
| 最終報告 | [FINAL_REPORT.md](FINAL_REPORT.md) | 本ファイル |
| 追加: 監査 | [PHASE9_BASELINE_AUDIT.md](PHASE9_BASELINE_AUDIT.md) | 完了 |
| 追加: 人間評価プロトコル | [HUMAN_EVALUATION_PROTOCOL.md](HUMAN_EVALUATION_PROTOCOL.md)、[results/human_eval_template.csv](results/human_eval_template.csv) | **未実施・空テンプレート** |
| 追加: 研究計画・再現・ライセンス | [RESEARCH_PLAN.md](RESEARCH_PLAN.md), [REPRODUCE.md](REPRODUCE.md), [LICENSE_AUDIT.md](LICENSE_AUDIT.md) | 完了 |
| 追加: 研究状態・チェックサム | [RESEARCH_STATE.json](RESEARCH_STATE.json), [results/SHA256SUMS.txt](results/SHA256SUMS.txt) | 最終メタデータコミットで確定 |
| Android 候補コード | [android_candidate/](android_candidate/) | 3 クラス＋自己テスト（52 チェック） |
| 詳細結果 | [results/](results/) | summary、per_scenario、utterances、longitudinal、prompt_budget、checksums 等 |

### 12.1 コミット・push

- 作業ブランチ: `research/personality-conversation-lab`（専用 worktree `Engawa-personality-lab`）。
- **本体コミット:** `7fb1a819ab10a158116122061fe7da45a55d9685` —「Add independent personality and spontaneous conversation research lab」（74 ファイル、実装・シナリオ・プロンプト・結果・文書・テスト・Java 候補）。
- **メタデータコミット:** `RESEARCH_STATE.json`、`.gitattributes`、`FINAL_REPORT.md` のコミット情報、`results/SHA256SUMS.txt` を最終化する後続コミット（ハッシュは `git log -1 --format=%H`、[RESEARCH_STATE.json](RESEARCH_STATE.json) の `final_meta_commit` を参照）。
- **push 先:** `origin/research/personality-conversation-lab`。本体コミットは push 済み（`git ls-remote --heads origin research/personality-conversation-lab` で確認）、メタデータコミットも同じブランチへ push します。PR は作成していません。
- `main`・`feature/phase9-cognition`・他研究ブランチ・worktree は未変更です。変更は `research/personality-conversation-lab/` の追加のみです。

---

## 13. 結論と次の最優先作業

**結論:** Engawa の人格・自発会話・関係性記憶を、L0〜L9 の複数時間スケール状態、証拠台帳、来歴付き記憶、意図別保留、端末側予算、用途別プロンプト、独立シミュレーター、Android 候補クラスとして具体化しました。425 シナリオと 365 日縦断の自動評価では、**「意見・来歴・訂正を返答と自然参照に接続する」「固定接頭辞と汎用バッファを置き換える」「発言を増やさずに質問・称賛・反復・依存を抑える」「沈黙を増やさずに重要場面カバレッジと長沈黙の再交流を上げる」「用途別プロンプトで推定予算を減らす」**という仮説が、著者作モック環境で支持されました。一方で、自然さ・実 DeepSeek 品質・実費用・実機の邪魔さ・人間の関係性評価は未検証であり、モックの循環性とテンプレートの不自然さは明確な限界です。

**次の最優先作業（優先順）:**

1. **承認済み予算での実 DeepSeek 小規模 A/B:** 旧 vs 新プロンプト・文脈を同一 30〜60 シナリオで比較し、実トークン・キャッシュ・JSON 失敗率・応答の人手ブラインド評価を測定。本ラボの 0 回・$0 制約は維持し、別作業として実施。
2. **人間評価の実施:** [HUMAN_EVALUATION_PROTOCOL.md](HUMAN_EVALUATION_PROTOCOL.md) に従い、評価者 3 名以上・51〜61 ペアで自然さ・根拠・タイミング・人格一貫性・共同体験・負担・境界・総合選好を評定。
3. **Android Phase 9 への段階統合:** [ANDROID_HANDOFF.md](ANDROID_HANDOFF.md) の Phase 0〜6。まず候補 3 クラスとプロンプトアセンブラをフラグ OFF で追加し、`AutonomyParityTest` 不変を確認。次に来歴 `scope` と予測結果記憶、台帳のチャット文脈接続、保留キュー、予算、長沈黙の順。
4. **安全性の強化:** 訂正確認 UI・誤訂正/撤回/再訂正、知覚ノイズ時の評価改訂抑制、巧妙な依存表現の文脈検査、記憶容量・忘却・削除連鎖・再起動テスト。
5. **実機 trial:** 30 分・60 分の ON/OFF 比較で、タイミング・割り込み・電池・発熱・メモリ・ユーザー迷惑度を測定し、長沈黙タイマーと質問頻度を調整。

---

*本ラボの全自動評価値は決定論的モック・シミュレーションに基づきます。人間評価 0 件、有料 API 0 回。自然さ・実モデル品質・実費用・実機効果を保証するものではありません。*
