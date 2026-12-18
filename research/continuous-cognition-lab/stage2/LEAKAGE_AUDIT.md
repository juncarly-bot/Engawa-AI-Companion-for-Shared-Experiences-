# LEAKAGE_AUDIT — 入力分離・未来遮断・重複・作問順序の監査

## 1. 入力境界（qtype・正解・禁止根拠の遮断）
- `stage2/data/controlled_v2/seed*/` は `records.jsonl` / `queries.jsonl` / `answers.jsonl` の3ファイルに分離。
  - `queries.jsonl` のフィールドは `id,text,work,cap_pos,now_ms,top_k` のみ。
  - qtype・正解ID・誤答ID・期待意図・answer_span は `answers.jsonl` のみに存在し、検索器へ渡さない。
- 検索器 `stage2_memory.py` の `QueryInput` には qtype フィールド自体がなく、`OldB0` / `FilteredB0` / `JavaRecallStub` / `P1V2` / `M_v1` は `QueryInput` だけを受け取る。種別は `infer_intent(text)` により質問本文から推定。
- Java ハーネス `Stage2JavaRecallHarness` は `records.jsonl` と `queries.jsonl` のみを読み、`answers.jsonl` を開かない。
- 監査 A の probe（qtype を blind にすると P1 の36問すべて順位変化）は、Stage-2 実装では qtype を入力に持たないため原理的に再発しない。Stage-1 の `run_memory_eval.py` は変更せず残置（回帰参照用）。

## 2. 未来情報の物理遮断
- **Java**: `recorded_at <= query.now_ms` を満たすレコードだけをクエリ実行前に `NarrativeRecall.put` する逐次再生（`Stage2JavaRecallHarness`）。未来レコードは索引・IDF・平均長・entity集合に入らない。
- **M_v1 / P1_v2**: `_active_candidates` で `recorded_at > now_ms` と同一作品 `pos > cap_pos` を候補から除外し、`_active_bm25` が**候補集合のみ**で df・平均長・BM25を計算（全件索引→後段フィルタではない）。
- **実測**: `future_info` 質問で未来側レコードの本文・重要度・感情を改変して再構築し、過去候補の top10 順位一致率を測定 → Java / M_v1 / P1_v2 は **1.000**（不変）。OldB0 / B0_pos / `M_v1_no_time_diag` は 0.000。
- **未来違反の全候補検査**: 登録誤答IDだけでなく、top10に返った全レコードの `recorded_at/now_ms`・`pos/cap_pos` を検査。Java・M_v1・B0_recorded系は **0件**、OldB0は129件（seed42）、M_v1_no_time_diagは全問で未来違反。
- **残る注意**: Stage-2 統制クエリは「現在時点 now_ms」を明示的に持つが、観測到着の非同期性（ASR遅延・再接続）を実データで注入した検索再評価は未完了（一部は Autonomy の delayed_drop 条件で代理測定）。main spec の「訂正の追記と旧状態クローズ」は M_v1 の valid_to/recorded_at で扱うが、実データのストリーム順序保証は今後の課題。

## 3. 凍結・作問順序
- 独立スイートは `stage2/results/PRE_GPU_FREEZE_v1.json` に記録:
  - 凍結時刻 UTC: **2026-12-18 10:57:12**（L4教師出力生成前）。
  - `teacher_outputs_existed_at_freeze: false`。
  - `MANIFEST` SHA-256: `8e91b29f...`（v1）。
  - `teacher_visual_qa.jsonl` SHA-256: `ebacfe9c76885565673531bf0fa6d673a56cda46cc49075b6e53df235dc6ab67`。
- 教師出力は凍結後に生成（`gpu/l4_trial.log`, `gpu/outputs/metrics.json`）。**教師の観測結果を見て質問を修正したことはない**。
- **凍結後の修正（透明性のため記録）**: 重複監査(`duplicate_audit.py`)で FLEURS dev の発話テキスト重複を検出したため、FLEURS dev の重複行を除去して独立スイートを再凍結した（`MANIFEST_v1.json` と `PRE_GPU_FREEZE_v1.json` を保存）。
  - 変更は FLEURS dev のレコード/質問のみ。**視覚QA30問・フレーム画像・教師出力対象は一切変更していない**（`teacher_visual_qa.jsonl` のSHAは前述のとおり不変、フレーム30枚も不変）。
  - 教師出力は視覚QAフレームのみに対して生成しており、FLEURS テキスト質問の答えは教師出力に含まれない。したがって FLEURS 部分の質問変更が教師出力から漏れた可能性はない。
  - 修正後の MANIFEST: `03b6cc5f426afa32a27d5e3d3128ad1a4f53e308ff714a8bfc556fc929ad29e4`、records `5db65ab0...`、queries `0921efad...`、answers `85d8d5ad...`。

## 4. 重複検査結果（`results/duplicate_audit.json`）
| 項目 | 件数 | 対応 |
|---|---:|---|
| レコード本文の完全一致（修正後） | 1組 | 5作品に意図的に置いた同名別人テスト用 `yuki_cross`（同一文「ユウキとの約束は次のレースで果たす」）。**学習・評価間のリークではなく、同名別人の作品分離テスト用の対照**。学習プールには含めていない |
| 正規化後の重複 | 0 | — |
| 5-gram Jaccard ≥0.8 の近似重複 | 10組 | すべて上記 `yuki_cross` の組み合わせ |
| 同一質問文（正規化後、異なる作品ID） | 22組 | 「今の目標は？」等の定型質問が複数作品に存在（作品スコープ分離のテスト）。回答・根拠は作品ごとに別。学習には未使用 |
| 画像dHash距離≤6のペア | 370組 | 著者作成の単純UIフレーム（同作品内の類似レイアウト・平坦背景）が大半。**フレームは教師QA用の視覚入力であり、検索コーパスの本文/画像ベクトルとして学習には使っていない**。人手確認は未実施（要確認項目として残す） |
| FLEURS dev の元TSV内重複 | 検出済み | 正規化本文で一意化して使用 |
| 学習プールと独立スイートの重複 | なし（設計上） | 学習プールは controlled seeds 42/101/202 + ToS回帰素材のみ。independent_v2 の作品・質問は不使用 |

## 5. 教師出力と評価の分離
- 教師QA精度は `teacher_visual_qa.jsonl`（凍結済み30問）の正解と教師応答から算出。
- 教師キャプション（100区間）は検索用レコード `modality=teacher_visual` として**別途**追加し、正しい観測（oracle visual）を与えた検索と教師観測を与えた検索を分離評価（`evaluate_teacher_stage2.py`）。
- 教師出力を見て正解ラベルを変更・追加した処理はない。人手独立注釈（2名＋裁定、κ<.70ルール）は**未実施**であり、正解は著者作成スクリプト由来の単一著者ラベルであることを明記（自動生成ラベルを人手正解とは呼ばない）。

## 6. 残存リスク・未検証
- **人手独立注釈なし**: 本スイートの正解は自作スクリプトの設計値。第3者裁定・κ係数は未取得。主仕様の「別2名が独立付与」は未達。
- **AV専用質問の語彙重複**: 第1次と違い、本スイートでは質問を教師出力前に著者作成したが、著者と教師が同じ作品記述を参照しているわけではない（教師は画像のみ）。ただし教師が画像から同じ語を使う可能性は高く、AV改善率は上限寄り。独立した人手作問が次の課題。
- **画像ペアの人手確認未実施**、**64作品/32封印作品/1280問の目標未達**（探索6作品272問）。
- **Alice/ToS等の回帰素材**は独立スイートから除外し、学習プール/回帰専用に分離した。
