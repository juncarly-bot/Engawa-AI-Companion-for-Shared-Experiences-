# ACADEMIC_SURVEY.md — 認知科学・記憶・ユーモア・人格・感情の学術調査

- **調査日:** 2026-12-20 / **制約:** CPU・オフライン実装。有料 API 0。外部データ・個人データなし。
- **証拠の区別:** 本ドキュメントでは、[理論] 確立された理論的枠組み、[実証] 査読研究で繰り返し観測された知見、[実装仮説] 本ラボが設計・検証する工学的近似、を明示的に分ける。本ラボの数値（`results/`）はすべて後者の [実装仮説] を合成データで検査したものであり、人間の主観評価や実ユーザーでの効果を証明しない。
- **文献確認方法:** 既存リポジトリの調査メモ（`engawa/MEMORY_RESEARCH.md`, `engawa/OSS_RESEARCH.md` 等）と公開論文の既知の書誌情報に基づく。オンライン書誌検索・論文PDFの再取得は行っていないため、巻号ページ等の細部は原典を参照すること。

## 1. 記憶の分類と階層化

### 1.1 理論

- **[理論] 多重貯蔵モデル / 作業記憶:** Atkinson & Shiffrin (1968) の感覚・短期・長期の区分、Baddeley & Hitch (1974) の作業記憶（中央実行系・音韻ループ・視空間スケッチパッド・エピソードバッファ）。本ラボの L0（瞬間観察）/ L1（作業記憶）/ L2（セッション）は、持続時間と容量が異なる短期層を明示する設計に対応する。
- **[理論] エピソード記憶と意味記憶:** Tulving (1972, 1983) の区分。エピソードは時空間文脈付きの個人体験、意味記憶は文脈から脱文脈化した事実・概念。本ラボの L3/L4（エピソード）→ L5（意味・人物・価値観）の統合はこの区分を実装仮説へ翻訳したもの。
- **[理論] 自伝的記憶の自己記憶システム:** Conway & Pleydell-Pearce (2000) は自伝的記憶を「自己と目標」に適合するように階層的に構成され、検索時に再構成されると論じた。Bartlett (1932) の図式（schema）理論、Loftus & Palmer (1974) の事後情報による歪み、Schacter (1999) の記憶の七つの罪（transience, absent-mindedness, blocking, misattribution, suggestibility, bias, persistence）は、記憶が固定記録ではなく検索・再構成過程であることを示す [実証]。
- **[実装仮説] 本ラボ:** L0–L6 の明示層、`event_id`/`memory_id`/`source`/`supporting_evidence`/`contradiction`/`deletion_generation` を持つ統一レコード。観測・ユーザー発言・AI 意見・推測・予測・要約を別ソースとして保持し、要約は必ず元レコード ID の支持証拠を持つ。想起は `retrieval_count` と文脈リンクを増やすが、**根拠のない確信度上昇を起こさない**（自己想起の確信度非増幅）。L5 要約は支持証拠の最小/最大から上限付き確信度を計算し、ユーザー確認なしに事実化しない。

### 1.2 記憶固定・再固定・忘却

- **[理論] 記憶固定 (consolidation):** McGaugh (2000) は情動的覚醒が扁桃体を介して記憶固定を調節することを示した [実証]。睡眠・休息中の固定の詳細は議論が続く。
- **[理論] 再固定 (reconsolidation):** Nader, Schafe & LeDoux (2000) は想起後に薬理学的阻害で恐怖記憶が減弱することを示した。ただし人間の治療的応用や「想起のたびに記憶が書き換わる」単純モデルには方法論的議論・再現性の論争がある（[理論/議論]）。本ラボは「想起のたびに事実を書き換える」危険な解釈を採らず、**検索時の文脈リンク追加とアクセシビリティ更新のみ**を許し、内容・確信度・真偽は新しい外部証拠または明示訂正でのみ変更する [実装仮説]。
- **[理論] 忘却曲線:** Ebbinghaus (1885) の対数/指数型の忘却曲線。Wixted & Ebbesen (1991) は保持率が time のべき乗則に従うことを示唆するデータを整理した [実証/モデル比較]。Anderson & Schooler (1991) は検索確率を環境統計の合理的適応として説明した [理論]。
- **[理論] 利用性と検索強度:** Bjork & Bjork (1992) の New Theory of Disuse は「storage strength（学習の累積）」と「retrieval strength（現在の検索しやすさ）」を区別する。本ラボの `confidence` / `supporting_evidence`（根拠の強さ）と `accessibility` / `retrieval_count`（想起のしやすさ）の分離はこの理論に対応する [理論→実装仮説]。ただし本ラボの再想起ブーストは学習科学の厳密な spacing モデルではなく、上限付きの工学的近似である。
- **[実証] 間隔効果:** Cepeda et al. (2006) のメタ分析は分散学習（spacing）が同一総学習時間の集中学習より長期保持に有効であることを示す。本ラボは「想起間隔が空くほど検索強度が上がる」完全な教育スケジューラは実装せず、想起回数に対する対数上限ブーストと 7 日クールダウン、内輪ネタの休止・復活にこの考え方を部分的に反映した。
- **[実証] 検索誘導性忘却:** Anderson, Bjork & Bjork (1994) は競合項目の反復検索が未検索関連項目の想起を低下させることを示した。本ラボでは関連想起ペナルティを限定的に扱い、忘却を「物理削除」ではなく「優先度低下」「アーカイブ」「明示削除（tombstone）」に分ける。
- **[実装仮説] 採用した忘却モデル:** 指数減衰（OCC の 45 分半減期、一般的忘却）、べき乗則、重要度依存、感情依存、再想起ブースト、階層的要約、適応的ハイブリッドを同じ合成プランテッドデータで比較した。固定 TTL/FIFO/LRU/LFU は容量・時間ベースの対照群。詳細は `FORGETTING_MODEL_REPORT.md`。

### 1.3 記憶の検索・統合・誤り

- **[理論] 活性化拡散:** Collins & Loftus (1975) の意味ネットワーク活性化。検索はクエリとリンク（related_memories）の局所活性として近似できる。
- **[理論] スキーマと再構成:** 図式は符号化・検索・想起をバイアスし、詳細を省略して抽象的印象を残す。本ラボの「細部（エピソード原レコード）と抽象的印象（L5 意味要約・L4 daily digest）」の分離は、原詳細を cold archive に保持しつつ検索は要約を優先する設計へ翻訳した [実装仮説]。
- **[実証] 誤情報効果:** Loftus & Palmer (1974) などは事後情報が想起内容を変えることを示す。本ラボは「未確認の推測を L5 へ自動昇格させない」「ユーザー明示訂正を contradiction + supersedes で記録し旧事実を履歴に残す」「削除は派生・要約・引用まで伝播させ tombstone で復活を禁じる」ことで、誤情報・削除漏れのリスクを抑える設計とした。
- **[実装仮説] 支持証拠とヒューマン・イン・ザ・ループ:** 自動統合はエピソード→意味の昇格を条件付き（同じ fact/pref タグが 2 件以上、または daily digest は L3 の 3 件以上）に限定し、確信度を過大にしない。ユーザー確認（`user_confirmation`）と `L6_PINNED` は自動忘却の対象外。

## 2. ユーモア・語用論・内輪ネタ

### 2.1 理論と実証

- **[理論] 不一致解消理論:** Suls (1972), Shultz (1976) はユーモアが「予想との不一致」と「その解消」から生じるとする。Ritchie (2004) は計算的ユーモア生成のための明示的モデル（Joke Generator / 意味表現）を論じた。本ラボでは予想外れ（prediction miss）や深刻な口調と内容のギャップ（serious_gap）を候補タイプに含めるが、自動生成テキストの面白さを保証しない。
- **[理論] 良性違反理論 (Benign Violation Theory):** McGraw & Warren (2010) は「規範・期待・安全への違反」が同時に「良性（無害・遠い・許容可能）」と評価される時にユーモアが生じるとする。本ラボの安全ゲートは「違反が良性と解釈できない状況（深刻な相談、強い落ち込み、健康問題、秘密、喪失、緊迫シーン）」で笑いを禁止する設計と整合する。
- **[理論] 一般言語学的ユーモア理論 (GTVH):** Attardo & Raskin (1991) は言語・物語・対象・状況・論理機構・技巧などの知識資源でジョークを記述する。本ラボの `HumorCandidate` の属性（humor_type, trigger, shared_context, source_memory, freshness, repetition_count, last_used, sensitivity, confidence, relationship_context, expected_relevance, emotional_compatibility, delivery_timing）は GTVH の完全な実装ではなく、工学的な候補フィルタ [実装仮説]。
- **[実証/理論] 会話的ユーモア・語用論:** Norrick (2003) は会話におけるユーモアが共同構築・連鎖・繰り返し（repetition）を通じて関係を形成することを論じた。Dynel (2009) は会話的ユーモアの種類と機能を整理した。Clark & Brennan (1991) の共通基盤 (common ground) は、内輪ネタが「共有された過去の経験」を参照できるという前提に対応する [理論]。
- **[実証] Humor Styles:** Martin et al. (2003) の Humor Styles Questionnaire は自己高揚的・関係促進的・攻撃的・自己没価的の 4 スタイルと well-being の関連を測定する個人差尺度。本ラボは質問紙尺度の再現ではなく、ユーザーごとの humor_averse / 受容傾向を関係性の独立次元として近似する [実装仮説]。
- **[実証] 皮肉検出・計算的ユーモア:** sarcasm detection は文脈・話者意図・共有知識を要し、単語一致の分類器は脆弱である（文献レビューで繰り返し指摘）。本ラボは皮肉の自動生成・自動判定を主力にせず、`irony` を型として列挙しつつ明示的拒否と安全ゲートを優先する。
- **[設計仮説] Callback Humor / Inside Joke:** 過去の共同経験を再参照する callback と、関係内でのみ通じる inside joke は、語用論・会話分析で記述されるが、本ラボが扱うような「状態遷移（初回→共有→定着→過剰使用→休止→復活→廃止）＋鮮度＋反復＋明示拒否」の統一的な計算モデルは確立標準ではない。これは本ラボの [設計仮説] であり、合成シミュレーションと単体テストで内部整合性を検証したに過ぎない。実際の面白さ・関係への効果は人間評価が必要である。

### 2.2 安全・倫理

- **[実証/設計原則]** ユーモアの失敗は関係ダメージ・再 traumatization になり得る。本ラボは「ジョークを言わない選択肢」を常に持ち、深刻な相談・強い苦痛・健康・秘密・喪失・緊迫シーン・ユーザー発話中をハードブロックし、明示的拒否を永続記憶し、沈黙を成功/失敗のどちらにも数えない。ユーモアを最適化してエンゲージメントや依存を高める目的関数は持たない。

## 3. 人格・感情・関係性

### 3.1 人格

- **[理論/実証] Big Five:** Costa & McCrae (1992), Goldberg (1990) の五因子（開放性・誠実性・外向性・協調性・神経症傾向）。本ラボの 6 特性（curiosity, warmth, playfulness, directness, conscientiousness, openness）は Big Five の完全な測定ではなく、キャラクター制御用の [実装仮説]。
- **[実証] 人格の安定と変化:** 成人の人格は短期的には比較的安定し、長期的・成人期後期には変化し得る（Roberts & DelVecchio 2000 のメタ分析、Bleidorn 2015 のレビュー等）。本ラボは固定コア特性からのドリフト上限（±0.30）、1 経験あたりの小さなステップ（≤0.06）、ユーザー圧力への抵抗（合計 ≤0.04）で「急変・過剰適応・価値観崩壊」を抑える設計とした。
- **[理論] 自己と物語的自己:** McAdams (2001) の物語的自己同一性。本ラボでは経験を event-sourced に保持し、削除時は残存証拠から再計算することで、削除された記憶が人格へ残存影響しないようにした。
- **[実装仮説] キャラクター独自の嗜好:** ユーザーの好み（明示・観測）とキャラクター自身の嗜好（baseline + 経験による限定的更新）を別名前空間にし、ユーザー発言でキャラの嗜好を上書きしない。意見の相違（disagreement）を許容し、無条件同調（sycophancy）を測定する。

### 3.2 感情

- **[理論] OCC モデル:** Ortony, Clore & Collins (1988) は出来事・行為・対象の評価から感情を導出する。既存 Engawa の `OccAppraisal`（Phase 13）は 17 感情・期待差・agency・人物評価・共有履歴・規範・半減期 45 分の指数減衰を実装済み。本ラボはこれを置換せず、減衰・相互作用・余韻のモデル比較を行う。
- **[理論] PAD / 次元モデル:** Mehrabian & Russell (1974) の Pleasure-Arousal-Dominance、Russell (1980) の circumplex。本ラボでは valence/arousal の慢性的気分を高速感情と別時定数で扱う近似を用いる。
- **[理論] Affective Computing:** Picard (1997) が提唱した、感情の認識・表出・モデル化。本ラボでは身体反応への写像を既存 `EmbodiedBody` の animation 語彙（tense, win, interesting, emotional_silence, surprise, curious_lean, rest, idle_alive）に限定した。
- **[実証] Emotion Dynamics:** Kuppens et al. (2010) は感情の時間的変化（強度・慣性・変動性・回復）を個人差として整理した。Hollenstein (2015) は感情ダイナミクスの時系列モデルをレビューした。本ラボは指数減衰・複数時定数（fast/slow）・有界 ODE の 3 モデルを、有界性・回復・余韻・数値安定性で比較する [実装仮説]。臨床的・個人差診断への利用は行わない。

## 4. AI エージェント・記憶・ベンチマーク（2023–2025）

- **Generative Agents（Park et al., 2023, UIST）:** 記憶ストリーム、recency/importance/relevance による検索、反省（reflection）と計画。Engawa の既存 `AutonomyMemory`/`NarrativeRecall` が着想元として参照済み（`engawa/MEMORY_RESEARCH.md`）。本ラボは反省を構造化仮説・証拠・反証・再評価に拡張した。
- **Mem0（2025, arXiv:2504.19413）:** 本番向け長期記憶層。既存 Engawa は Apache-2.0 のコードを参考に BM25 正規化等を移植済み（`MEMORY_RESEARCH.md`）。本ラボは追加のコード移植をしていない。
- **Letta / MemGPT（Packer et al., 2023, arXiv:2310.08560）:** OS のページングに類比した記憶階層・自己編集。既存 Engawa は固定ブロックの予算配分のみ採用済み。本ラボは「明示的削除・ピン留め・階層」を研究テーマに含めるが、自己書き換えによる事実汚染を避けるため自動自己編集は採用しない。
- **RAPTOR（Sarthi et al., 2024, ICLR）:** 再帰的要約木と collapsed tree 検索。既存 Engawa は抽出型要約のみ採用（要約の要約を避ける）。本ラボの L4 digest/L5 gist も原レコード ID を保持する設計。
- **A-MEM（Xu et al., 2025, arXiv:2502.12110）:** Zettelkasten 的な動的リンク・進化。既存 Engawa はリンクの 1 段展開のみオプション採用し、近傍自動書き換えは不採用。本ラボも recall 時の自動書き換えを採らない。
- **MemoryBank（Zhong et al., 2024, AAAI）:** Ebbinghaus 忘却曲線に基づく記憶更新・要約。本ラボの忘却モデル比較の対照として重要だが、実装は参照せず独自に数式化。
- **HippoRAG（Gutiérrez et al., 2024, arXiv:2405.14831）:** 海馬索引に着想を得た KG + Personalized PageRank 検索。本ラボはグラフ DB/PageRank を採用せず、軽量な転置索引と層別スコアで Android 単体を前提にした。
- **LongMemEval（Wu et al., 2024/2025, arXiv:2410.10813）:** 長期会話記憶の能力（情報抽出・multi-session reasoning・時間推論・知識更新・棄権）を測るベンチマーク。本ラボは独自の合成シナリオとプランテッド検索プローブを用い、公開データは取り込んでいない。
- **LoCoMo（Maharana et al., 2024, ACL）:** 長期会話・イベント要約・マルチモーダル対話のベンチマーク。既存 episodic-memory-stage2 研究が参照。本ラボは未使用。

## 5. 理論・実証・実装仮説の対応表

| 領域 | 理論的根拠 | 実証済みの知見 | 本ラボの実装仮説（合成で検査） | 未検証・留保 |
|---|---|---|---|---|
| 記憶階層 | 多重貯蔵、Tulving、Conway | 作業記憶容量、検索時の再構成、誤情報効果 | L0–L6 統一スキーマと明示的ピン留め | 実ユーザーでの層境界・保持期間の妥当性 |
| 忘却 | Ebbinghaus、Bjork & Bjork、ACT-R 系 | べき乗則、spacing effect、検索誘導性忘却 | hybrid adaptive (power-law + importance + emotion + confidence + bounded rehearsal) | 実データでのパラメータ校正、Android 実機負荷 |
| 統合 | 図式、RAPTOR、Mem0/MemGPT | 要約は詳細を落とすが抽象を保持し得る | 2 回以上の根拠で L5 gist、3 件以上で L4 digest、原 ID 保持、冷 archive | 誤った一般化・過剰要約の長期的影響 |
| ユーモア | 不一致解消、BVT、GTVH、会話的ユーモア | 安全・関係文脈・反復が評価を左右 | 15 型、ハード安全ゲート、反復/休止/復活/廃止、拒否記憶、沈黙 unknown | 面白さ・タイミング・関係効果の人間評価 |
| 内輪ネタ | 共通基盤、callback | 反復は結束にもマンネリにもなる | 状態機械 + 7 日クールダウン + 30 日窓上限 + 休止後復活 | 実会話での最適頻度・個人差 |
| 自発考察 | 自己記憶システム、推論 | 反復だけでは精度は上がらない | 構造化証拠/反証、冪等再評価、未来除外、偶然と因果の分離 | 実 DeepSeek 委譲品質、幻覚率 |
| 人格進化 | Big Five、安定と変化 | 短期的安定・長期的変化 | 固定コア + 有界ドリフト + 反迎合 + event sourcing | 実ユーザーでの受容性、倫理的影響 |
| 感情 | OCC、PAD、emotion dynamics | 感情は減衰・慣性・相互作用する | 3 モデル比較、有界 ODE、既存身体語彙 | 実機での表出タイミング、個人差 |
| 関係性 | 共通基盤、関係維持 | 不在は必ずしも拒絶ではない | 独立 5 次元、不在不変、明示境界、罪悪感非生成 | 長期実利用での関係指標の妥当性 |

## 6. 参考文献（主要）

- Anderson, J. R., & Schooler, L. J. (1991). Reflections of the environment in memory. *Psychological Science*.
- Anderson, M. C., Bjork, R. A., & Bjork, E. L. (1994). Remembering can cause forgetting. *Psychological Science*.
- Attardo, S., & Raskin, V. (1991). Script theory revis(it)ed: Joke similarity and joke representation model. *Humor*.
- Baddeley, A. D., & Hitch, G. (1974). Working memory. *Psychology of Learning and Motivation*.
- Bartlett, F. C. (1932). *Remembering*.
- Bjork, R. A., & Bjork, E. L. (1992). A new theory of disuse and an old theory of stimulus fluctuation.
- Cepeda, N. J., et al. (2006). Distributed practice in verbal recall tasks: A review and quantitative synthesis. *Psychological Bulletin*.
- Clark, H. H., & Brennan, S. E. (1991). Grounding in communication.
- Collins, A. M., & Loftus, E. F. (1975). A spreading-activation theory of semantic processing. *Psychological Review*.
- Conway, M. A., & Pleydell-Pearce, C. W. (2000). The construction of autobiographical memories in the self-memory system. *Psychological Review*.
- Costa, P. T., & McCrae, R. R. (1992). *NEO PI-R*.
- Dynel, M. (2009). *Humorous garden-paths: A pragmatic-cognitive study*.
- Ebbinghaus, H. (1885). *Über das Gedächtnis*.
- Goldberg, L. R. (1990). An alternative "description of personality": The Big-Five factor structure. *JPSP*.
- Hollenstein, T. (2015). This time, it's real: Affective flexibility, dynamic processes and the way they are studied. *Emotion Review*.
- Kuppens, P., Oravecz, Z., & Tuerlinckx, F. (2010). Feelings change: Accounting for individual differences in the temporal dynamics of affect. *JPSP*.
- Loftus, E. F., & Palmer, J. C. (1974). Reconstruction of automobile destruction. *Journal of Verbal Learning and Verbal Behavior*.
- Maharana, A., et al. (2024). Evaluating very long-term conversational memory of LLM agents (LoCoMo). *ACL*.
- Martin, R. A., et al. (2003). Individual differences in uses of humor and their relation to psychological well-being: Development of the Humor Styles Questionnaire. *Journal of Research in Personality*.
- McAdams, D. P. (2001). The psychology of life stories. *Review of General Psychology*.
- McGaugh, J. L. (2000). Memory—a century of consolidation. *Science*.
- McGraw, A. P., & Warren, C. (2010). Benign violations: Making immoral behavior funny. *Psychological Science*.
- Mehrabian, A., & Russell, J. A. (1974). *An approach to environmental psychology*.
- Nader, K., Schafe, G. E., & LeDoux, J. E. (2000). The labile nature of consolidation theory. *Nature Reviews Neuroscience*.
- Norrick, N. R. (2003). Issues in conversational joking. *Journal of Pragmatics*.
- Ortony, A., Clore, G. L., & Collins, A. (1988). *The cognitive structure of emotions*.
- Packer, C., et al. (2023). MemGPT: Towards LLMs as operating systems. arXiv:2310.08560.
- Park, J. S., et al. (2023). Generative agents: Interactive simulacra of human behavior. *UIST*.
- Picard, R. W. (1997). *Affective computing*.
- Ritchie, G. (2004). *The linguistic analysis of jokes*.
- Russell, J. A. (1980). A circumplex model of affect. *JPSP*.
- Schacter, D. L. (1999). The seven sins of memory. *American Psychologist*.
- Shultz, T. R. (1976). A cognitive-developmental analysis of humour.
- Suls, J. M. (1972). A two-stage model for the appreciation of jokes and cartoons.
- Tulving, E. (1972). Episodic and semantic memory; Tulving (1983) *Elements of episodic memory*.
- Wixted, J. T., & Ebbesen, E. B. (1991). On the form of forgetting. *Psychological Science*.
- Wu, D., et al. (2024/2025). LongMemEval: Benchmarking chat assistants on long-term interactive memory. arXiv:2410.10813.
- Xu, W., et al. (2025). A-MEM: Agentic memory for LLM agents. arXiv:2502.12110.
- Zhong, W., et al. (2024). MemoryBank: Enhancing large language models with long-term memory. *AAAI*.
- Sarthi, P., et al. (2024). RAPTOR: Recursive abstractive processing for tree-organized retrieval. *ICLR*.
- Gutiérrez, B. J., et al. (2024). HippoRAG: Neurobiologically inspired long-term memory for large language models. arXiv:2405.14831.
- Mem0 (2025). Building production-ready AI agents with scalable long-term memory. arXiv:2504.19413（実装ライセンスはリポジトリで確認）。
