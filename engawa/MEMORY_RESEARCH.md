# 長期記憶・物語理解の技術調査と採否（feature/narrative-memory）

既存フレームワークは導入していない。各技術から必要な処理だけを Java と SQLite へ移植し、既存方式との比較で改善が確認できたものだけを既定で有効にした。調査日は 2026-12-12。コードの移植箇所は各クラス冒頭のコメントにも記載している。

## 調査対象

| 技術 | 固定版 | ライセンス | 読んだ箇所 | Engawa での扱い | 採否 |
|---|---|---|---|---|---|
| [mem0](https://github.com/mem0ai/mem0/tree/50d6f4435b39a94fcc410fc25b45e237849d3bc5) | 50d6f44（ts-v3.3.1 以降） | Apache-2.0 | mem0/configs/prompts.py の DEFAULT_UPDATE_MEMORY_PROMPT（ADD/UPDATE/DELETE/NONE）と ADDITIVE_EXTRACTION_PROMPT、mem0/memory/main.py の md5 による完全一致の重複排除と _search_vector_store、mem0/utils/scoring.py の get_bm25_params・normalize_bm25・ENTITY_BOOST_WEIGHT=0.5 | MemoryIndex に BM25 のシグモイド正規化（クエリ語数で中点を変える）を移植。StoryGraph.assertFact は ADD/UPDATE/NONE を構造化入力の規則で決める（追加のモデル呼び出しなし）。DELETE は削除ではなく INVALIDATE/RETRACT に置換。同じ場面の同文は完全一致で統合。エンティティ加点 0.5 は作品内の人物 ID 一致に限定 | 採用（BM25 正規化、完全一致統合、エンティティ加点） |
| [Graphiti](https://github.com/getzep/graphiti/tree/d34b01a4c3931ee320ced9ac72756075f970d3d1) | d34b01a | Apache-2.0 | graphiti_core/utils/maintenance/edge_operations.py resolve_edge_contradictions（新しい事実の valid_at で古い辺に invalid_at と expired_at を設定） | StoryGraph.Fact に validFrom/invalidAt（物語上の位置）と recordedAt/expiredAt（壁時計）を持たせた二重の時間軸。変化しうる関係（関係・所属・状態・居場所など）は後の事実で閉じ、不変の関係（正体・本名・血縁・出身）は強い証拠で誤認として取り消す。グラフ DB は使わず作品ごとに 1 行の JSON を SQLite に保存 | 採用 |
| [Letta / MemGPT](https://github.com/letta-ai/letta/tree/1131535716e8a31c9a437f8695e25ac98f203a24)（[arXiv:2310.08560](https://arxiv.org/abs/2310.08560)） | タグ 0.16.8 = 1131535 | Apache-2.0 | letta/constants.py の CORE_MEMORY_*_CHAR_LIMIT と SUMMARIZATION_TRIGGER_MULTIPLIER=0.9 | NarrativeRecall.budget：固定ブロック（作品・位置・主要人物と事実・未解決の疑問）、想起ブロック、関係性ブロックに上限を持たせ、合計の 90% を超える想起から落とす。モデルが記憶を書き換えるツールは導入しない | 採用 |
| [RAPTOR](https://github.com/parthsarthi03/raptor/tree/7da1d48a7e1d7dec61a63c9d9aae84e2dfaa5767)（[arXiv:2401.18059](https://arxiv.org/abs/2401.18059)） | 7da1d48 | MIT | 論文の木構造要約と collapsed tree 検索 | 出来事→場面（5分）→話→作品の要約を作る。要約は抽出型で、常に残っている元の出来事から作り直し、元の ID を保持する（要約の要約をしないので内容が変わらない） | 要約は採用（固定ブロックの前話要点と再開時の復元に使用）。collapsed tree 検索は不採用（下表で改善なし、遅延増） |
| [A-MEM](https://github.com/agiresearch/A-mem/tree/ceffb860f0712bbae97b184d440df62bc910ca8d) | ceffb86 | MIT | agentic_memory/memory_system.py の links、find_related_memories_raw の1段展開、evolution による近傍の書き換え | 作品・人物・因果のリンクを端末内で作り、上位結果から1段だけ展開するオプション。近傍の自動書き換え（evolution）は確認済みの事実を失う恐れがあるため移植しない | 不採用（オプションとして残す。下表で改善なし） |
| [N.E.K.O.](https://github.com/Project-N-E-K-O/N.E.K.O/tree/da21be76fbdf4ae3d85483d32d722679314ed382) | da21be7 | Apache-2.0 | docs/design/memory-evidence-rfc.md（正負の証拠を別の半減期 30/180 日で減衰）、.agent/skills/memory-system/SKILL.md と references/facts-pipeline.md（利用者が関与した内容だけを記憶、角色自身の発言を証拠にしない、不可逆な破棄は完全一致のみ） | Bond：好みの推測は利用者の発言だけを証拠にし、3件以上かつ2日以上で初めて「推測」として表示。Engawa の発言は証拠にならず、StoryGraph でも未確認扱い | 採用 |
| [Generative Agents](https://github.com/joonspk-research/generative_agents/tree/fe05a71d3e4ed7d10bf68aa4eda6dd995ec070f4) | fe05a71 | Apache-2.0 | reverie/.../retrieve.py の recency・importance・relevance の加重和 | 想起スコアに重要度・感情・新しさ（半減期30日）・確信度を加算 | 採用 |
| [Project AIRI](https://github.com/moeru-ai/airi/tree/5d6f9a0c65c7afc520624bd0dc3eb1aba8bc9308) | 5d6f9a0 | MIT | docs/ai/adr/2026-10-10-skills-automations-and-memory.md、packages/stage-ui/src/stores/memory.ts（索引＋1事実1件、削除の墓標、一般化は利用者承認）。packages/memory-pgvector は空の雛形 | 設計参考。共有記憶の変更は利用者承認という既存方針と一致。ベクトル DB は採用しない | 参考のみ |
| [Miru](https://github.com/kiyotakali/Miru/tree/cbea20b436a255e3cd26d952aaf952c003990b65) | cbea20b | Apache-2.0 | memory.py（Markdown 索引、日誌の剪定、部分一致検索） | 既存の Miru 感情モデル（MiruEmotionDynamics）に物語の出来事を valence として渡すだけ。記憶方式は移植しない | 感情連携のみ |
| [LongMemEval](https://github.com/xiaowu0162/LongMemEval/tree/9e0b455f4ef0e2ab8f2e582289761153549043fc) | 9e0b455 | MIT | README の question_type と _abs、src/retrieval/eval_utils.py の recall_any@k と NDCG@k | NarrativeBench の設問種別と指標の定義に使用。公開データは Hugging Face からの取得が作業環境のプロキシで拒否され未使用 | 評価基準として参照 |

## 検索基盤：SQLite の全文検索

Android の SQLite は FTS3/FTS4 を含むが、FTS5 は保証されていない。FTS4 には BM25 も日本語の分かち書きもない。ホストの SQLite 3.40.0 で `tools/memory_fts_bench.py` を実行した（同じ人工データ、文字 bigram を事前に分かち書き）。

| 行数 | 方式 | 投入 ms | p50 ms | p95 ms | hit@4 | DB MB |
|---:|---|---:|---:|---:|---:|---:|
| 1,000 | LIKE | 1 | 0.12 | 0.15 | 1.00 | 0.1 |
| 1,000 | FTS4 + matchinfo BM25 | 59 | 4.31 | 4.85 | 1.00 | 0.2 |
| 1,000 | FTS5 bm25() | 22 | 0.79 | 0.85 | 1.00 | 0.2 |
| 10,000 | LIKE | 9 | 1.07 | 1.12 | 1.00 | 0.6 |
| 10,000 | FTS4 + matchinfo BM25 | 228 | 42.73 | 47.19 | 1.00 | 1.7 |
| 10,000 | FTS5 bm25() | 224 | 6.95 | 7.49 | 1.00 | 1.6 |
| 100,000 | LIKE | 94 | 8.44 | 12.54 | 0.79 | 5.9 |
| 100,000 | FTS4 + matchinfo BM25 | 2,300 | 438.55 | 474.43 | 1.00 | 17.0 |
| 100,000 | FTS5 bm25() | 2,362 | 71.71 | 78.48 | 1.00 | 16.4 |

Java の索引（MemoryIndex、JVM、Xeon 8488C）は次の通り。`NarrativeBench.loadAndLatency`、100,000 件は `ENGAWA_BENCH=1` で実行。

| 行数 | 方式 | ヒープ | p50 ms | p95 ms | hit@4 |
|---:|---|---:|---:|---:|---:|
| 1,000 | 全件を索引 | 1.7 MB | 0.56 | 0.87 | 1.00 |
| 10,000 | 全件を索引 | 22.9 MB | 7.76 | 11.22 | 1.00 |
| 100,000 | 全件を索引 | 237.6 MB | 86.80 | 116.55 | 1.00 |
| 10,000 | 5,000 件まで＋LIKE の第2段（採用） | 12.0 MB | 6.80 | 13.80 | 1.00 |
| 100,000 | 5,000 件まで＋LIKE の第2段（採用） | 22.3 MB | 9.92 | 15.78 | 1.00 |

Android 15 エミュレーター（x86_64、GitHub Actions、`NarrativeTest.ftsCapabilitiesAndIndexLatency`）の実測：SQLite 3.44.3、FTS3 あり、FTS4 あり、**FTS5 なし**。Java 索引 5,000 件の投入 153 ms、検索 p50 4.3 ms・p95 18.6 ms。第2段の LIKE（20,000 行）p50 4.8 ms・p95 8.4 ms、30/30 件で対象を取得。

判断：
- FTS5 は速いが Android 標準で使える保証がなく、追加ライブラリ（独自 SQLite のバンドル）は APK と保守の負担に見合わない。FTS4 は 100,000 件で BM25 順位付けが遅い。
- 採用：メモリ上の BM25 索引を 5,000 件に制限（視聴中の作品は追い出さない）し、上位結果が問い合わせの最長語を含まない場合だけ SQLite の LIKE で候補を最大200件取り、Java で順位付ける。端末上の FTS モジュールの有無と LIKE の遅延は `NarrativeTest.ftsCapabilitiesAndIndexLatency` が記録する。
- LIKE の 100,000 件 0.79 は AND 条件で取りこぼした例を含む。第2段は AND の後に OR で再試行する。

## ベクトル検索

追加しない。言い換えだけで問い合わせる10問（2,000件の妨害記録）で、文字 bigram 検索は recall@4 0.90、1位 0.60 だった（`NarrativeBench.paraphraseGap`）。人物名が手掛かりとして効いており、残る差は1位の順位にとどまる。端末内の埋め込みモデル（例 100 MB 級）を追加して改善を測る価値はあるが、この作業環境ではモデルを取得できず実測していない。

## 比較実験（検索のみ、LLM の回答精度とは分離）

`NarrativeBench.ablation`：6作品×12話、各話8場面の人工データ（種 11）。本番と同じ書き込み経路（bind → apply）で投入し、232問を評価。B0 は既存の `MemoryRank`（`Rules.relevance` の語一致）。各行は前の行に1つずつ処理を足したもの。

| 方式 | recall@4 | precision@4 | nDCG@4 | MRR | 人物混同 | 古い事実が上位 | ネタバレ | µs/検索 | tokens/検索 |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| B0 既存 | 0.458 | 0.115 | 0.329 | 0.285 | 0.125 | 0.563 | 0.750 | 4,500 | 52.3 |
| + BM25 n-gram（mem0 正規化） | 0.745 | 0.188 | 0.592 | 0.541 | 0.000 | 0.375 | 0.875 | 367 | 57.1 |
| + エンティティ加点（mem0） | 0.750 | 0.189 | 0.609 | 0.561 | 0.000 | 0.375 | 0.875 | 179 | 57.0 |
| + 時間的妥当性・ネタバレ上限（Graphiti） | 0.755 | 0.192 | 0.617 | 0.571 | 0.000 | 0.000 | 0.000 | 171 | 56.4 |
| + 階層要約の検索（RAPTOR） | 0.755 | 0.192 | 0.617 | 0.571 | 0.000 | 0.000 | 0.000 | 300 | 56.4 |
| + リンク展開（A-MEM） | 0.755 | 0.192 | 0.617 | 0.571 | 0.000 | 0.000 | 0.000 | 205 | 56.4 |
| 採用構成（Graphiti まで＋スコアの相対正規化） | 0.759 | 0.190 | 0.624 | 0.578 | 0.000 | 0.000 | 0.000 | 142 | 56.2 |

設問種別ごとの recall@4（上表と同じ列順、B0 → 採用構成）：単一場面 0.50→0.72、複数話 0.30→0.86、別名のみ 0.25→0.75、同名の別作品 0.42→0.71、最新の関係 1.00→1.00、時点を指定した関係 0.82→0.82。ネタバレ（第4話を見直し中に第10話の重要場面が上位）0.75→0.00。

その他の結果（同じ実行）：
- 重複：同じ場面を2回観測した184件はすべて1件に統合（重複保存 0）。
- 誤記録：画面に無い語を「observed」と主張した79件は、すべて推測として保存（観測扱い 0）。
- 回答抑制：見ていない第6話について、固定ブロックに「第6話は一緒に見ていない」が入る（検索自体は似た記録を返すため、抑制はプロンプト側で行う。LongMemEval も検索評価では abstention を除外している）。
- 文脈復元：保存と再読込で6作品すべての記録が一致。
- 相対正規化：BM25 の正規化だけでは長いクエリで値が飽和し、10,000件で hit@4 が 0.76 に落ちた。クエリ内の最大値で割った値と半々で混ぜて 1.00 に回復したため採用。
- RAPTOR の検索と A-MEM の展開は、この設問では改善がなく遅延だけ増えたため既定で無効。要約そのものは固定ブロックと再開時の文脈に使う。

## 指定シナリオ（模擬試験）

`NarrativeScenarioTest`（JVM、模擬の観察応答と仮想時計）。

| # | シナリオ | 確認内容 |
|---|---|---|
| 1 | 2時間の映画 | 5分目の重要な出来事を1時間56分目に想起。古い雑多な出来事は圧縮され、文脈は 700 トークン以内 |
| 2 | 12話の連続作品 | 味方→敵（第7話）→味方（第11話）。第8話時点では敵、第12話時点では味方。古い関係は削除せず期間付きで保持。裏切りで信頼の印象が下がり原因が残る |
| 3 | 中断と翌日再開 | 24時間の空白を未観測の視聴と誤認しない。前回位置・未解決の疑問・前の場面を復元 |
| 4 | 30日前の共同体験 | 2,000件の中から関連する承認済みの記憶を上位4件で想起。AI の推測と表示 |
| 5 | 同名の別人物・別作品 | 作品 B の文脈に作品 A のユウキの事実が入らない。「男」は別々の未特定人物。修飾なしの名前が2人に当たる場合は同一視しない |
| 6 | 誤認識の訂正 | 推測「スパイ」を後の観測「刑事」で取り消し。利用者が確認した事実は推測で上書きされない |
| 7 | 未観測の場面 | 第3〜4話の欠落を記録。画面に無い語の「観測」は推測に格下げ |
| 8 | 感想の区別 | 利用者の感想と Engawa の感想を別ラベルで想起。Engawa の発言は好みの証拠にならない |
| 9 | ネタバレ防止 | 第10話まで見た後に第3話を見直すと、第9話の正体判明が文脈に入らない |
| 10 | 3時間の共同体験 | 1,080 フレーム中 AI 呼び出し 120 回（上限 40 回/時）、文脈 平均191・最大205 トークン、保存 19,925 バイト、1回の端末内処理 最大約 2.5 ms（JVM） |

## 未検証・制約

- 実モデルが story を正しく書けるか、実際の映画・アニメ・ゲームでの人物抽出の精度は未検証。内蔵 Qwen の観察は出力上限が 176 トークンのため story を要求していない。
- 物語上の位置は、画面に「12:34 / 45:00」のような再生位置があればそれを使い、無ければ観察した時間の積算で推定する。シーク操作は位置表示が無いと追えない。
- 印象と好みは端末内の語の規則による。皮肉や否定の複雑な表現は誤ることがある。表示はすべて推測として扱う。
- LongMemEval の公開データでの評価、端末内の埋め込みモデルとの比較、Motorola edge 40 実機の測定は未実施。
