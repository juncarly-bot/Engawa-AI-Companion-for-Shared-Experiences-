# 記憶検索レポート（MEMORY_RETRIEVAL_REPORT）

- 実行: `scripts/run_cpu_experiments.py`, `scripts/eval_locomo.py`。CPU のみ、有料 API 0。
- 区分: 合成日本語データ（自作 12 ペルソナ・254 記録・160 クエリ）、公開データ（LoCoMo 英語・1,986 問、CC BY-NC 4.0 研究用）、デスクトップ性能ベンチ（Python/SQLite、Android 実機ではない）。

## 1. 合成日本語長期記憶ベンチマーク
- 記憶 254 件、クエリ 160 件（persona 単位で dev/test 分離: dev 6 ペルソナ / test 6 ペルソナ）。
- 埋め込み: `model2vec_potion_multilingual_128M`（256 次元、256 次元正規化）。索引に model2vec 重量モデルはテスト用のみ（512MB、Android 非同梱）。
- 棄権カバレッジ閾値は dev で選択し test に固定。禁止 ID（削除・旧事実）の上位10混入率は全手法 0。

| 手法 | dev選択cov | session hit@10 | evidence hit@10 | answerable hit@1 | reject recall | over-abstention | forbidden leak | test p95 ms |
|---|---|---|---|---|---|---|---|---|
| A_current_engawa_proxy | 0.2000 | 0.8594 | 0.8594 | 0.4688 | 0.6667 | 0.0312 | 0.0000 | 2.7090 |
| B_bm25_fts | 0.2000 | 0.8594 | 0.8594 | 0.4688 | 0.6667 | 0.0312 | 0.0000 | 5.9160 |
| C_semantic | 0.2000 | 0.9688 | 0.9219 | 0.5156 | 0.8333 | 0.1094 | 0.0000 | 0.3370 |
| D_hybrid_rrf | 0.2000 | 0.8750 | 0.8750 | 0.4844 | 0.6667 | 0.0469 | 0.0000 | 2.9870 |
| G_time_person_evidence_fusion | 0.2000 | 0.9688 | 0.9062 | 0.2188 | 0.7222 | 0.2812 | 0.0000 | 3.0730 |
| F_distilled_reranker | 0.1000 | 0.9844 | 0.9531 | 0.3906 | 0.6667 | 0.0000 | 0.0000 | 5.7190 |
| E_oracle_upper_bound_diagnostic（診断・非実装） | - | 1.0000 | 1.0000 | 1.0000 | - | - | 0.0000 | 0.0020 |

- **注意**: `A_current_engawa_proxy` は既存 Stage 3 の字句検索・session 集約・salience/recency を Python で近似したもの。既存 Android 実装の数値ではない。`F_distilled_reranker` は dev の候補プール（1404 候補）で学習したロジスティック回帰（合成ラベル）。`E_oracle` は gold を使う上限診断であり実装手法ではない。
- 結果: 意味検索（C）は字句（A/B）より evidence hit@10 が 0.8594→0.9219 に改善。蒸留 reranker（F）は session 0.9844 / evidence 0.9531 と最も高い検索精度だが、answerable hit@1 は 0.3906、reject recall 0.6667 と棄権側は課題が残る。G（時間・人物・証拠融合の簡易版）は over-abstention が 0.2812 と悪化した。
- テストは 160 問・合成テンプレートで小さく、単一 seed。信頼区間・人手評価は未実施。

## 2. 公開 LoCoMo（英語、研究・非商用 CC BY-NC 4.0）
- 生データ `locomo10.json` は一時領域のみ、リポジトリ非同梱。10 会話・1986 問のうち gold evidence が会話中に存在する 1977 問（cat 5 adversarial 等の unanswerable は evidence 集計から除外）。
- 同一の語彙 BM25（FTS5）/ model2vec 意味/L RRF ハイブリッドで検索のみ評価（回答生成なし）。

| 指標 | 語彙 BM25 | 意味 model2vec | ハイブリッド RRF |
|---|---|---|---|
| evidence hit@10 | 0.4568 | 0.3500 | 0.4588 |
| evidence hit@1 | 0.2064 | 0.1512 | 0.2221 |
| session hit@10 | 0.6995 | 0.6146 | 0.7001 |

- カテゴリ別（hit@10 / session@10）:
| カテゴリ | n | lex hit@10 | sem hit@10 | hyb hit@10 | lex session | hyb session |
|---|---|---|---|---|---|---|
| 1 | 281 | 0.4733 | 0.3879 | 0.5018 | 0.8719 | 0.8719 |
| 2 | 320 | 0.6375 | 0.5531 | 0.6438 | 0.8594 | 0.8812 |
| 3 | 89 | 0.3708 | 0.2697 | 0.3596 | 0.7753 | 0.7303 |
| 4 | 841 | 0.6338 | 0.4542 | 0.6278 | 0.9441 | 0.9417 |

- **解釈**: LoCoMo では字句検索が意味検索を上回り、model2vec 256 次元（512MB 重量）はこの英語会話データで採用根拠にならなかった。ハイブリッドは僅差で lexical を上回るが、大幅改善はない。既存 Stage3 の LongMemEval 公開結果（既閲覧: session .844 / evidence .780 / reject .300 / over-abstention .130）は参考値として監査し、本ラボでは再実行していない（S cleaned 277MB のため）。

## 3. 100k 規模ベンチマーク（デスクトップ CPU、Python/SQLite FTS5 + numpy ドット積）
| 記憶数 | embed index s | FTS insert s | FTS p95 ms | semantic p95 ms | hybrid p95 ms | embed matrix MB | SQLite FTS bytes | 削除リーク FTS/sem |
|---|---|---|---|---|---|---|---|---|
| 1000 | 4.668 | 0.41 | 2.769 | 0.672 | 4.251 | 0.98 | 319488 | False/False |
| 10000 | 0.082 | 4.699 | 18.558 | 1.562 | 20.884 | 9.77 | 2752512 | False/False |
| 30000 | 0.253 | 12.304 | 52.486 | 3.035 | 54.547 | 29.3 | 8224768 | False/False |
| 100000 | 0.977 | 48.008 | 202.766 | 6.13 | 187.59 | 97.66 | 27389952 | False/False |

- 100k で意味検索 p95 は **6.13 ms**（目標 ≤50ms 達成）だが、これは 97.66MB の埋め込み行列と 512MB の重量埋め込みモデルを前提とし Android 同梱には不向き。FTS5 字句検索は 100k で p95 **202.766 ms** と目標未達（Python/SQLite の OR クエリ性能限界）。ハイブリッドも FTS を含むため **187.59 ms** で未達。
- 既存 Stage3 の Java compact store は 100k で file 6.86ms / SQLite 7.87ms（desktop JVM, heap 284–465MB）を記録しており、本 Python 近似より遥かに速い。**Android では既存 Stage3 の Java 実装を再利用すべきで、本 Python FTS5 実装を製品採用しない**。
- 削除・再起動テスト（別途 SQLite ファイル）: 削除 ID [1, 2] は FTS・意味検索・再オープン後すべて非表示、復活 **0**。

## 4. 限界・未検証
- 合成ベンチは小さくテンプレート語彙の重なりが高い（飽和バイアス）。LoCoMo は英語のみ・回答生成なし・カテゴリ 5 の完全評価なし。
- Android 実機・SQLite 実機・実機メモリは未検証。model2vec は Android 非搭載。既存 Stage3 の 100k 実測と混同しない。
