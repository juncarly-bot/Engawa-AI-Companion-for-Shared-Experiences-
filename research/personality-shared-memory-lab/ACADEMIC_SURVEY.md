# 学術・技術調査（ACADEMIC_SURVEY）

- 調査日: 2026-12-20。URL は本文中に明記。書誌・ライセンスは GitHub / Hugging Face / ACL Anthology / arXiv API へのアクセスで確認した範囲。**個別論文の全実験を再現したものではなく、設計に使える知見と制約の整理**である。
- 有料 API 0、学術論文著者への追加データ要求なし。公開プレプリント・公開リポジトリ・モデルカードのみ参照。

## 1. 記憶管理・忘却・統合

| 研究 / 実装 | 出典 | ライセンス | 本ラボの要点 | 採用・不採用 |
|---|---|---|---|---|
| **MemoryBank** (2023) | arXiv:2305.10250 https://arxiv.org/abs/2305.10250 | 論文は公開プレプリント | Ebbinghaus 型の時間減衰、想起による強化、重要度・感情・再想起を考慮する記憶管理を提唱。 | **設計参考（採用候補）**。忘却方針 `recall_reinforced` / `importance_decay` / `emotion_decay` の設計に反映。 |
| **Mem0** (2025) | arXiv:2504.19413 https://arxiv.org/abs/2504.19413 ; https://github.com/mem0ai/mem0 | GitHub **Apache-2.0** | 長期対話向けの抽出・要約・更新を伴う記憶層。クラウド/外部 LLM 依存の運用が前提。 | **設計参考のみ**。常駐大型 LLM・外部依存を避ける Android 方針では直接採用しない。 |
| **A-MEM** (2025) | arXiv:2502.12110 https://arxiv.org/abs/2502.12110 ; https://github.com/agiresearch/A-mem | GitHub **MIT** | 記憶同士の関連リンク・動的な記憶進化・来歴付き更新。Zettelkasten 的構造。 | **部分採用候補**（`source_ids` / 関連 ID / 改訂履歴の軽量メタデータ）。巨大グラフ DB は不採用。 |
| **MemGPT** (2023) / **Letta** | arXiv:2310.08560 https://arxiv.org/abs/2310.08560 ; https://github.com/letta-ai/letta | GitHub **Apache-2.0** | 階層的な仮想コンテキスト（即時/外部記憶）と、モデル自身が記憶を読み書きする OS 型設計。 | **設計参考**。Android 常駐の自己編集型エージェントは採用せず、既存の EventTimeline/CompanionMemory の役割分担を優先。 |
| **RAPTOR** (2024) | arXiv:2401.18059 https://arxiv.org/abs/2401.18059 | 論文は公開プレプリント | 再帰的要約とツリー構築で、異なる抽象度の検索を可能にする。長文書 RAG 向け。 | **階層スキーマと要約依存管理のみ採用候補**。小規模会話記憶での再帰クラスタリング・要約生成は本研究ではテンプレート検証に留め、コスト・誤要約リスクのため既定不採用。 |
| **Generative Agents** (2023) | arXiv:2304.03442 https://arxiv.org/abs/2304.03442 | 論文は公開プレプリント（コードは別途確認） | 記憶ストリーム（observation/reflection/plan）、重要度・recency・relevance による想起、内省の階層化。25 エージェントの Smallville シミュレーション。 | **設計参考**。本研究の観察→考察仮説→予測の構造と長期シミュレーションの設計に反映。生成された内省を事実扱いしない制約を追加。 |

## 2. 意味検索・埋め込み・蒸留

| 技術 | 出典 | ライセンス | 知見 | 本ラボの判断 |
|---|---|---|---|---|
| **Qwen3 Embedding** (0.6B/4B/8B) | https://qwenlm.github.io/blog/qwen3-embedding/ ; Hugging Face `Qwen/Qwen3-Embedding-0.6B` | モデルカード **Apache-2.0**（0.6B を API で確認） | 多言語埋め込みと reranker 系列。0.6B でも safetensors 約 1.19GB、4B/8B はさらに大。 | **教師・評価候補**。Android 同梱は容量超過。本研究では A100 未割当のため実行せず、model2vec で代用検証。 |
| **BGE-M3** | https://github.com/FlagOpen/FlagEmbedding ; `BAAI/bge-m3` | FlagEmbedding **MIT**; BGE-M3 モデルカード **MIT** | 多言語・多粒度・多機能検索。100 言語超・8192 token 対応。重みサイズ大（約 2GB 級）。 | **外部検索/教師候補**。端末内 5–30MB 候補にはならない。API なしでは本研究未実行。 |
| **Sentence Transformers distillation** | https://sbert.net/examples/cross_encoder/training/distillation/README.html | ライブラリ Apache-2.0 | 大型 cross-encoder のスコアを小型 bi-encoder/学生へ蒸留する。 | **将来の教師→小型埋め込み蒸留の設計参考**。本研究は軽量 linear/MLP 蒸留と model2vec 特徴のみ。 |
| **model2vec** `minishlab/potion-multilingual-128M` | Hugging Face `minishlab/potion-multilingual-128M` | モデルカード **MIT** | 静的埋め込み（トークン重み平均）。CPU 推論が非常に速い。safetensors **512,361,560 B**、256 次元。 | **CPU 評価用に使用**（一時キャッシュのみ、非同梱）。512MB は APK 5–30MB 目標を超え、LoCoMo でも語彙検索を上回らなかったため**Android 採用不採用**。 |
| BM25 / SQLite FTS5 / RRF | SQLite 標準、RRF は社群標準 | SQLite public domain | 字句検索＋順位融合。日本語は char bigram 前処理が有効。 | **既存 Java Stage3** が 100k p95 7.87ms。Python FTS5 は 100k p95 203ms で性能不足（FAILURE_CASES）。 |
| **LongMemEval** | arXiv:2410.10813 https://arxiv.org/abs/2410.10813 ; https://github.com/xiaowu0162/LongMemEval ; HF `xiaowu0162/longmemeval-cleaned` | GitHub **MIT**、cleaned データセット **MIT** | 長期対話記憶の 5 能力（情報抽出、複数セッション推論、時間推論、知識更新、棄権）を評価。500 問 S split。 | **公開評価参照**。S cleaned は 277MB。既存 Engawa Stage3 は既閲覧の S cleaned で session .844/evidence .780/reject .300。本研究では再実行せず、サイズ・閲覧履歴を明記。 |
| **LoCoMo** | arXiv:2402.17753 https://arxiv.org/abs/2402.17753 ; https://github.com/snap-research/LoCoMo ; HF `mteb/LoCoMo` | **CC BY-NC 4.0**（GitHub LICENSE.txt、HF タグ） | 長期会話（10 会話、最大 35 セッション）と 5 種質問（単一ホップ、時間、複数ホップ、常識、adversarial）。 | **公開評価に使用（研究・非商用）**。生データ非同梱、10 会話 1,986 問の検索のみ評価。英語データのため日本語会話の証明ではない。 |
| **PersonaMem** | arXiv:2504.14225 https://arxiv.org/abs/2504.14225 ; https://github.com/bowen-upenn/PersonaMem | コード **MIT**; HF `PersonaMem-v1` MIT / `v2` CC-BY-4.0 / `v3` CC-BY-NC-4.0 | 動的なユーザープロファイル・個人適応を大規模評価。バージョンでデータライセンスが異なる。 | **設計参考・評価プロトコル候補**。本研究では実行せず、ライセンス差を記録。多言語・日本語への拡張は未検証。 |

## 3. ユーモア・会話研究

| 研究 | 出典 | 知見 | 本ラボへの反映 |
|---|---|---|---|
| **Why Do We Laugh? Annotation and Taxonomy Generation for Laughable Contexts in Spontaneous Text Conversation** (IWSDS 2025) | https://aclanthology.org/2025.iwsds-1.34/ | 自発テキスト会話における「笑える文脈」の注釈・分類辞書を構築。笑いの多面性と文脈依存性を示す。 | 単発のジョーク生成でなく、**文脈・会話者・タイミングを含む判定**を分離。日本語会話のラフ分類を参考に、ユーモア判定と生成を分離した。 |
| **Assessing the Capabilities of LLMs in Humor: A Multi-dimensional Analysis of Oogiri Generation and Evaluation** (2025) | arXiv:2511.09133 https://arxiv.org/abs/2511.09133 | 日本語大喜利生成・評価を多次元で分析。単一指標の限界、評価者・モデル依存、多次元評価の必要性。 | ユーモア評価軸を多次元化（意外性・関連性・根拠・共感・簡潔さ・安全等）。複数評価器と順序入替の必要性を `HUMOR_ENGINE_REPORT.md` / `HUMAN_EVALUATION_PROTOCOL.md` に反映。 |
| **Chumor 2.0: Towards Better Benchmarking Chinese Humor Understanding from (Ruo Zhi Ba)** (ACL Findings 2025) | https://aclanthology.org/2025.findings-acl.1122/ | 中国語の文化的ニュアンスを含むユーモア理解ベンチマーク。英語中心評価の限界。 | 多言語（英語・中国語）評価の重要性を明記。本研究は日本語テンプレート中心で、多言語ユーモアは未検証・将来課題。 |
| 古典理論: **Incongruity-Resolution Theory**, **Benign Violation Theory** (McGraw & Warren), **Pragmatics / Common Ground**, **Callback Humor**, **Humor Styles**, **Sarcasm / Irony** | 一般に公開された学術文献・教科書的理論（個別 URL は割愛） | 笑いは「予想外れ＋解決」「脅威が benign と評価されること」「共有知識・関係性・文脈」に依存。皮肉・からかいは関係距離と安全条件に敏感。 | 候補タイプ 11 種（状況ツッコミ、軽いからかい、自虐、皮肉、言葉遊び、比喩、コールバック、内輪ネタ、意見掛け合い、非言語、静観等）と安全ガード（苦痛・緊張・明示拒否・秘密で禁止）の設計に利用。 |

### ユーモア研究から得た設計原則
1. **「面白い文を生成する能力」と「今それを言うべきか」を分離**する（本研究の Gate / Selector / Callback の 3 層）。
2. **コールバック（内輪ネタ）は長期記憶の正確な検索と鮮度管理に依存**する。単発ジョークベンチと長期共同体験ユーモアを混同しない。
3. **評価は多次元・複数評価器・順序入替・人間評価が必要**。合成ルーブリックや単一 LLM 審判の点数を人間の面白さと扱わない。
4. **安全・プライバシーは決定論的ガードを優先**し、削除・秘密・明示拒否を生成前に遮断する。

## 4. 学術知見の限界と本研究の未実施項目

- 本調査は公開プレプリント・GitHub/HF API のメタデータ確認に基づく**文献サーベイ**であり、各論文の追試ではない。
- Qwen3 Embedding / BGE-M3 / Qwen3-14B/32B / Gemma 3 27B などの大規模モデルは A100 割当拒否（Stage 9 L4 セッション稼働中）のため実行していない。CPU 公開小モデル（Qwen3-0.6B/1.7B）でパイロットのみ実施。
- LongMemEval の再実行、PersonaMem の実行、LoCoMo の回答生成・人間評価は未実施。
- 本ラボのユーモア・内輪ネタ・考察・人格シミュレーションはすべて合成データ/テンプレート/代理評価であり、実会話・実ユーザーでの有効性は証明していない。
