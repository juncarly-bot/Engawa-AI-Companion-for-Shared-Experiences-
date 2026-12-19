# MEMORY_CONSOLIDATION_REPORT.md — 階層型記憶と統合

## 1. 設計

- **L0 瞬間観察 / L1 作業記憶:** `HierarchicalMemory.working`（上限 64、既定では永続化しない）。`flush_working` で L2 セッション要約へ折りたたみ、元 ID を `supporting_evidence` に保持。
- **L2 セッション / L3 日常エピソード / L4 長期エピソード / L5 意味 / L6 明示ピン:** `MemoryRecord`（`schema.py`）が全必須フィールド（memory_id, event_id, timestamp, source, confidence, emotional_salience, importance, novelty, retrieval_count, last_retrieved_at, related_memories, supporting_evidence, contradiction, user_confirmation, retention_policy, deletion_generation）を保持。`source` で観測・ユーザー発言・ユーザー確認・AI 意見・推測・予測・要約を区別する。
- **統合 (`consolidate`):**
  1. 同じ `work/person/fact|pref` タグの反復（2 件以上）から L5 意味 gist を作成。要約は値 + 件数のみで、`supporting_evidence` に全元 ID、`user_confirmation` は元に確認済みがある場合のみ。確信度は事実ソース最大 + 0.03（上限 0.98）。
  2. 同一バケットの高類似（Jaccard ≥ 0.86）レコードを重複統合。ただし `humor_label` が異なる共有体験や確認状態が異なるものは統合しない。
  3. 同日の L3 エピソード 3 件以上から L4 daily digest を作成（最大 6 件の上位を 48 字に切り詰めて連結、元 ID を保持）。元エピソードは `archived=True` / `merged_into=digest` として cold 保持し、既定検索から外す。**要約の要約はせず、原詳細は削除しない。**
- **検索:** 転置索引（CJK bigram + 英数字単語）+ BM25 風 IDF/正規化 + 重要度・感情・確信度・保持スコア・層ボーナス（L5=0.46, L6=0.40）・確認ボーナス・AI 推測ペナルティ。候補上限 500 で 100k 以上でも有界。
- **想起と再固定の安全規則:** `retrieve` は `retrieval_count` / `last_retrieved_at` / `accessibility` のみ更新し、`confidence` は変更しない。`reconstruct` は文脈リンクを追加するが確信度を上げない（`archived_check_inflation` で confidence_delta=0 を確認）。
- **削除伝播:** `delete(memory_id)` は世代を +1 し、参照（supporting_evidence / derived_from / related / supersedes / merged_into）や同一本文を含む派生 L4/L5 を BFS で連鎖削除、索引・working・イベント/本文ハッシュ索引から除去、tombstone（ID/event/generation/本文ハッシュのみ、生本文なし）を保存する。以後の同一 ID・event ID・同一本文の再投入は拒否。`correct` は旧事実を矛盾履歴として残しつつ新事実を追加し、旧事実を既定検索から除外。`purge_text` は本文一致を削除する。

## 2. 合成統合ベンチマーク（`results/memory_consolidation.json`）

| 指標 | 値 |
|---|---|
| 入力 fact レコード | 72 |
| 入力 episode レコード | 200 |
| 重複追加試行 / 抑制 | 20 / 20 |
| 統合前 レコード / active / index terms | 272 / 272 / 77 |
| 統合後 レコード / active / index terms | 286 / 86 / 72 |
| 作成 L5 semantic / L4 digest | 6 / 8 |
| 保存された cold 詳細 episode | 200 |
| semantic probe recall | 1 |
| active レコード比 | 0.3162 |
| 推定 storage bytes 比 | 1.038 |

- **解釈:** cold archive に原詳細を保持したまま gist を追加するため、推定総 bytes は 1.038 倍に増える（詳細を捨てない設計）。一方で既定検索対象の active レコードは 272 → 86（0.3162 倍）に減り、L5 gist が probe で上位に返る（recall 1）。
- **注意:** このベンチマークはプランテッド合成データのみ。実データでの gist 誤り・重複統合の妥当性は未検証。memory storage bytes は Python 推定値で Android SQLite 実測ではない。

## 3. 長期シミュレーションでの意味記憶

- mixed 365 日 run の Day 30/90/365 スナップショットで L5 意味記憶が生成され（`results/examples_snapshots.json`）、日次 digest と併存する。詳細は `LONG_TERM_SIMULATION_REPORT.md` / `results/examples_day30_90_365.md`。
- **未解決:** 誤った要約の長期蓄積、同一エンティティの名寄せ、言語別 tokenizer・OCR ノイズ、実機 SQLite の行サイズ・起動負荷。
