# 失敗分析・改善記録（悪化した手法も含む）

数値は特に断らない限り **合成 dev seed 42 のデスクトップ JVM 実測**（Windows, JDK 17.0.20.1, SQLite 3.46.1.3, `-Xmx1400m`）。最終的な 5 seeds 結果・公開実データ結果は `FINAL_REPORT.md` と `results/` を参照。

## 1. 実装・評価のバグと修正（時系列）

| # | 症状（実測） | 原因 | 修正 | 修正後（dev） |
|---|---|---|---|---|
| 1 | JSON の整数が Double に化ける（テスト失敗） | `dec ? Double.parseDouble(raw) : Long.parseLong(raw)` の二項数値昇格 | `if (dec)` で分岐 | テスト合格 |
| 2 | 統合・予測・自発的想起クエリが全件 `no_matching_memory`（pool 1 件でも 0 ヒット） | `DocProfile.content` から `lex:` 接頭辞トークンを消していたため content coverage が常に 0 | content を削除しない | 該当テスト合格 |
| 3 | 非存在クエリ・無関係コンテキストで誤記憶（h1 false_memory 13.1%、abstain 回答率 41.7%、自発無関係誤発火 66.7%、scope_trap 回答率 100%） | `entity:`/作品名/人物名の salient 一致だけでスコアが閾値を超え、coverage の hard gate が「matched=0」のみだった | salient スコアから entity/lex を除外、content coverage の hard gate（`minCoverageGate=0.22`、4 トークン以上は最低 2 トークン） | false_memory 0.0%、abstain 100%、自発無関係誤発火 0.0% |
| 4 | 好み更新クエリ「今の紅茶の好みは？」等が `no_matching_memory`（update_current top10 0.67〜0.75） | 記憶「紅茶は苦手」とクエリ「紅茶の好み」で bigram が一致しない（の/が/はの助詞差）。単漢字トピック「猫」はさらに不一致 | particle-skipped bigram（`s:猫好` 等）を追加、`pref:` slot の文書プロファイルに仮想トークン「の好み」を追加（B0 は Phase 9 の bigram のまま） | update_current top10 1.00、履歴想起 1.00 |
| 5 | 10k で p95 141ms（目標 50ms 超過）、100k で p95 340ms | (a) 共通トークンばかりのクエリで df 上限超過トークンを 6 個 fallback し巨大 posting を走査、(b) `cold_meta` 起点の join が `(work=? OR work='')` で全 cold_meta を走査、(c) 候補 ID ごとの `getColdMeta` 呼び出しとトークン df の個別 SQL | (a) 上限超過時は cold 検索をスキップ、(b) token_id 直接参照＋`CROSS JOIN` で join 順固定、(c) token 統計を 1 SQL に集約し、postings 検索結果に `chunk_id` を含める | 10k p95 4.0ms、100k p95 9.9ms（d730, dev） |
| 6 | 話題候補 hit@3 が 0.4〜0.8 | 汎用語（「話」「盛り上がった」等）だけで関連度が 1.0 に飽和し、古い無関係 shared 記憶が上位へ。話題クエリ間で mention ledger を共有していたため、前のクエリの提案が次の gold をクールダウンさせていた | スコープ実体を関連度トークンから除外、分母を全コンテキストトークンに変更、スコープ外は relevance≥0.30 を要求、評価では `resetMentionLedger()` でクエリごとに分離（同一クエリ内の連続呼び出し重複は 0 を維持） | 話題 hit@3 1.00、重複言及 0 |
| 7 | 削除再出現が h365 で 4 件と誤報告 | ベンチの `isDeletedHit` が将来削除予定のマーカーまで検査し、まだ削除されていない類似レコード（同じ場所・品物）を「再出現」と誤判定 | その時点までに削除済みのマーカーだけを渡す | 削除再出現 0（全 horizon・全 seed、再起動後も 0） |
| 8 | B0 が 100k で 13,292 件しか保持せず比較が不公平 | filler テキストの組合せが周期的で、Phase 9 B0 の完全一致 dedup が大量に重複統合していた | filler に一意の記録番号を付与し、100k 件がすべて別行になるよう修正 | B0 も 100k 件中 99,916 件を保持して比較 |
| 9 | 更新クエリの一部が h90 で gold 不一致 | horizon ちょうど（day 90）の更新イベントを ingest 済みなのに、クエリ gold は 0.15 日前の状態を参照していた | クエリ生成の slot 状態を「H 以下のイベント」から決定 | update_current top10 1.00 |

## 2. 悪化・不採用とした手法と理由

| 手法 | 結果・理由 | 判定 |
|---|---|---|
| 実体（作品名・人物名）salient を強い関連シグナルとして加点 | 非存在クエリ・作品違いクエリでも entity だけで高スコアになり誤記憶率 13.1% | **不採用**（entity は scope/小さな加点のみ、関連は content coverage で判定） |
| 共通トークンの posting を無制限に cold 検索へ流す fallback | 100k で p95 340ms、10k でも 141ms | **不採用**（df 上限を超えるトークンのみのクエリは cold を見ず、hot と再水和済み候補で判定） |
| 助詞を単純除去した前処理 | 語中の「の・は・が」まで壊す恐れ（例: はなし、ともだち、やま） | **不採用**。助詞の前後 1 文字だけを結ぶ `s:` bigram を追加（元の bigram は保持） |
| 数値・助数詞・スコープ・否定を無視した近類似統合 | 「3人」と「4人」、「千円」と「千年前」、別作品の同名人物、肯定/否定が統合される危険（`TestSuite.consolidationGuards` で拒否を確認） | **不採用**（数値/助数詞/否定/スコープ/provenance が異なる場合は統合しない） |
| AI 推測によるユーザー確認済み slot の上書き | `setPreference` で AI 推測が user-stated を上書きする設計は誤記憶に直結 | **不採用**（権威順位で拒否し `conflict:` 行として隔離、ユーザー確認で `USER_CONFIRMED` へ昇格） |
| 訂正時の旧行物理削除（履歴なし） | 好み変化・状態変化の履歴質問に答えられない。一方、誤り訂正（retract）と状態更新（supersede）の区別がないと誤情報が履歴に残る | **不採用**。状態更新は SUPERSEDED（履歴から想起可）、誤り訂正は RETRACTED（既定・履歴とも除外）、削除は物理削除＋tombstone |
| 全件を in-memory hot に保持（all-hot / B0 型） | 下記アブレーション参照。RAM が大きく、件数増加でヒープ・GC・p95 が悪化 | **不採用**（hot 768 ＋ cold 再水和を採用） |
| 密ベクトル埋め込み・LLM による記憶要約/書き換え | 端末内汎用 LLM 不採用・有料 API 不使用の制約。学習済み埋め込みモデルの追加は APK 容量と未検証リスクが大きい | 今回**未実施**（関連研究の段階で見送り） |

## 3. 性能デバッグの詳細（100k, dev seed 42, d730）

| 段階 | p95 ms | 主なボトルネック |
|---|---:|---|
| 初期実装 | 339.99 | `coldSql` 累積 102.2s。`cold_meta` 起点 join がグローバル filler（work=''）を含め数万行を走査し、各 memory の全 posting を `idx_postings_memory` で参照 |
| `CROSS JOIN` で join 順固定・token_id 直接参照・token 統計 1 クエリ化 | 9.93 | coldSql 累積は最終結果参照。chunk 再水和は LRU キャッシュでヒット率が高い |
| 最終的なタイミング内訳 | 最終結果参照 | `results/synthetic/synthetic_full_s42_n100000.json` の `stats.cold_*_ms`, `hot_pool_ms`, `score_ms` |

- 10k / 100k ともに、品質指標（重要記憶 Recall@10、誤記憶率、旧情報誤採用率、削除再出現）は SQL 最適化の前後で不変だった。最適化は検索候補の絞り方と join 順のみを変更し、最終スコア式は変えていない。

## 4. アブレーション・B0 比較・公開実データの失敗

### 4.1 アブレーションで確認した失敗（seed 42、d730、実測）

| 無効化した要素 | 観測された失敗 | 数値 |
|---|---|---|
| 再水和（`hot_only`） | 古い重要記憶・数値・同姓同名・順序ペアが cold から戻らない。DB は full と同じ 248MB を書くのに活用されない | 100k d730 で重要記憶 Recall@10 **0.251**、数値/同姓同名/順序 **0.000**（h30 で既に important 0.798）。p95 は 1.81ms に見えるが、ただ cold を見ていないだけ |
| slot 上書き（`no_slot`、統合も無効） | 旧好み・旧事実が active のまま残り、現在質問に旧値が混入。履歴と現在の区別が崩壊 | 旧情報誤採用率 d90 0.111 → d365 0.474 → d730 **0.700**、誤記憶率 0.084、更新 top10 0.950。旧行と新行が両方返る |
| counter 制約＋scope ガード（`no_counter_scope`） | 「3人」に「4人」「3回」、W0 のユウキに W1 のユウキが混入。スコープ条件が SQL の絞り込みにも効かなくなり遅くなる | 誤記憶率 0.081〜0.106、p95 10.71→**21.24ms**（100k d730）。`wrong_scope_hit_rate` と distractor hit が増加 |
| 棄権（`no_abstention`） | 非存在クエリ・無関係コンテキストで必ず何か返す。自発的想起の誤発火が多発 | 誤記憶率 0.062〜**0.192**、非存在クエリ棄権率 0.083（12 問中 1 問のみ偶然棄権）、自発無関係誤発火 **0.750** |
| 統合（`no_merge`） | 品質への影響はほぼなし。重複観測が別行のまま残る（cold 9,220 vs 9,180、DB 248.6 vs 248.4MB） | 重要 Recall 1.000、誤記憶率 0.000、p95 10.14ms（full 10.71ms）。統合は recall の主要因ではなく、重複整理・反復/重要度更新・削除連鎖のための機能 |
| salient 単独無効化（`no_salient`） | 合成クエリではほぼ無影響（h7 の順序ペアのみ 0.80）。数値以外の内容語と counter 制約が残るため | 重要 Recall 1.000、数値 Recall 1.000、p95 9.54ms。**ただし** ユニットテストの単一漢数字クエリ（「千」「零」「千円」）は salient なしでは一致しない |
| tier なし（`all_hot`、10k） | 品質は同等だが RAM・レイテンシが大幅悪化。100k は `-Xmx1400m` では実行不能見込み | d730 で heap **150MB**（full 31MB）、RSS **581MB**（full 201MB）、p95 **22.26ms**（full 4.39ms）。DB は 11.0MB（full 27.2MB） |

### 4.2 B0（Phase 9 相当）が失敗した点（d730、5 seeds 平均）

- 100k で重要記憶 Recall@10 **0.926**（目標 95% 未達）。active 500 件＋salient 上位 8 件の再水和では、salient 語を含まない/弱いクエリの古い記憶に届かない。
- 誤記憶率 **0.060**（目標 2% 未達）。棄権・coverage ゲート・counter/scope 混入対策がないため、非存在クエリ 11/12 に回答し、無関係コンテキストで 70% 発火する。
- 履歴想起 **0.000**（slot 更新で旧行を delete するため）。更新 top10 も 0.850。
- メモリ: heap 507MB / RSS 1,435MB（full は 120MB / 544MB）。p95 23.3ms（full 10.9ms）。
- B0 が優位な点: ディスク上の gzip blob は 3.65MB と小さい（ただし全件をメモリに保持）。また合成の数値・助数詞クエリは B0 でも Recall@10 1.000（salient 数値索引を Phase 9 から継承しているため）。10k では B0 の重要 Recall 0.981 と比較的高く、**小規模・salient 豊富なクエリでは Phase 9 設計でもある程度機能する**ことも確認した。

### 4.3 公開実データ（LongMemEval-cleaned）で失敗した点（zero-shot）

- **B0 に retrieval で負けた**: S cleaned の answerable session hit@10 は full **0.932** vs B0 **0.960**、evidence turn hit@10 は **0.811** vs **0.881**。oracle では full 0.940 vs B0 0.996（full の過剰棄権 28/470 が主因）。合成で B0 に大差をつけた設計が英語会話の言い換え質問では優位に転じなかった。**合成ベンチマークの限界を示す重要な負の結果**。
- **過剰棄権（oracle 5.96%）**: `gpt4_f2262a51`「How many different doctors did I visit?」、`gpt4_a56e767c`「How many movie festivals that I attended?」、`00ca467f`「How many doctor's appointments did I go to in March?」、`gpt4_372c3eed`「How many years in total did I spend in formal education?」、`830ce83f`「Where did Rachel move to after her recent relocation?」など。原因は英語の語形変化（doctors/doctor、attended/attend、festivals/festival、appointments/appointment）を bigram/単語トークナイザが正規化せず、content coverage の hard gate とスコア閾値で全候補が落ちるため。B0 は棄権しないので単に何か返して当たる。
- **single-session-preference が弱い**: S cleaned で session hit@10 0.70、evidence turn hit@10 0.40、oracle では回答可能 30 問中 8 問（26.7%）を過剰棄権。「Can you recommend resources…」のような依頼と、過去の好み発言（例: Adobe Premiere Pro を好む）の語彙がほとんど重ならない。語彙検索の限界であり、意図分類・同義語展開・埋め込みが必要。
- **棄権質問（情報不足）を全く棄権できない**: S cleaned 0/30、oracle 3/30。棄権質問の haystack には「近いが前提が欠けた」会話が含まれ、表層語彙は強く一致する（例: `gpt4_70e84552_abs`「Which task did I complete first, fixing the fence or purchasing three cows from Peter?」は fencing の記憶が top に来る）。質問の前提を記憶と照合する仕組み（claim-level verification / NLI / LLM）がないため、coverage やスコア閾値では棄権できない。
- **multi-session の全 answer session 被覆が低い**: S cleaned の `all_answer_sessions_hit@10` は 0.792（multi-session 単独 0.587）。top-10 が 1 セッション内の複数ターンで埋まりやすく、10 件の枠を複数セッションへ分散する制御がない。knowledge-update の最新セッション命中は 0.962 と高いが stale-only が 2.6%（B0 1.3%）残る。
- レイテンシは full が大幅に速い: S cleaned p95 4.44ms（B0 39.27ms）、oracle 0.73ms（B0 3.46ms）。ただし S cleaned の 1 問あたり投入は平均 171ms（500 ターン、SQLite）で、B0 より重い処理（SQLite 永続化・プロファイル構築）を行っている。

### 4.4 公開実データ（青空文庫）で確認した点

- full: 98 問中 Recall@10 98/98、Recall@1 0.969、MRR 0.981。number 53 問は Recall@1 0.943（3 問が 2 位以下）、katakana 45 問は Recall@1 1.000。
- B0: Recall@10 98/98、Recall@1 0.949、MRR 0.971、p95 1.63ms（full 14.95ms、p99 102.8ms）。B0 は active 0 件（importance 55・person なし）で salient top-8 再水和のみのため非常に速く、一意な数値・カタカナ検索では full と同等の Recall@10。full の優位は top1/MRR と、active 768 件の汎用検索・スコープ・棄権を持つ汎用性にある。小規模・一意語検索という条件では full の優位は限定的であり、レイテンシ面では劣る。
- p99 102.8ms の単発スパイク（cold チャンク再水和＋GC と推定）は p95 目標には影響しないが、max のばらつきとして記録。

### 4.5 未実施・改善候補（未検証）

- 英語の語形正規化（軽量ステマー/レンマ）と IDF 重み付き coverage（希少語 1 語の一致を高く評価）で過剰棄権を減らす余地。ただし公開データを見た後の変更になるため、zero-shot 結果とは分離して評価すべき（未実施）。
- 検索結果のセッション多様性制約（同一セッション最大 k 件）で multi-session 被覆・KU 最新セッション・evidence turn を改善する余地（未実施）。
- 推薦・好み質問への意図別ルート、同義語/埋め込み検索、前提検証による棄権は未実施（端末内汎用 LLM 不採用・有料 API なしの制約下では、小型埋め込みモデルのライセンス・容量・実機検証が別途必要）。
- 統合の効果が合成で小さいため、より現実的な重複観測ストリーム（同一場面の連続フレーム）での評価、および Android 実機での `AndroidSqliteStore` 実装・計測が次の課題。
