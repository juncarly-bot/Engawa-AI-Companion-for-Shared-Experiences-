# 長期記憶の統合とベンチマーク（Phase 9 item 2）

## 1. 既存実装との関係

- 既存 `StoryGraph` / `NarrativeMemory` / `NarrativeRecall` / `MemoryIndex`（BM25＋mem0 正規化） / `Bond` / `Predictions` / `Diary` は維持し、1,676 tick パリティと日記・人物・思い出タブの既存挙動を壊さない。
- Phase 9 で `MemoryArchive` / `MemorySalientIndex` を追加し、既存の `entries`（承認済み記憶）と `narrative` テーブルを**新規 DB スキーマなし**で拡張する。
- `Store.memoryArchive()` が初回に `entries` の memory 行を移行して gzip アーカイブへ保存する。`Store.delete(id)` / `deleteWorkEntries` はアーカイブの tombstone を即時書き込みし、アーカイブ・索引・再水和キャッシュ・再生成 blob のいずれからも削除済み情報が復活しない。
- `Item` は既存の `entries` 行（id/kind/body/source/weight/updated/confidence/disabled）を保持し、`work` / `person` / `media_ms` / `importance` / `valid_to` を追加フィールドとして持つ。移行時は既存 ID・本文・出所・重み・確信度・無効フラグを保ち、無効行は取得対象外とする。
- 日記 (`Diary.Book`) は既存どおり `entry:<id>` / `work:<key>` 参照で削除連鎖する。人物・作品は `work` / `person` フィルタと `entity:` サルトークンで分離し、別作品・別人物の記憶を混同しない。

## 2. Stage 3/4/5 から移植した考え方

| 研究成果 | 移植内容 |
|---|---|
| Stage 3 `MEMORY_REHYDRATION_REPORT` | アクティブ（上限 500 件、重要度・重み・確信度・user 加点で選抜）＋ archive salient 候補の top8 を再水和し、同じ BM25/重要度/新しさランキングへ戻して再評価。単純なスコア融合はしない |
| Stage 4 `LONG_TERM_MEMORY_REPORT` | gzip 非破壊アーカイブ（JSON→GZIP→Base64 を既存 `narrative` 行 `archive:blob` に保存）、salient-token 転置索引、質問時再水和、削除連鎖 |
| Stage 4/5 数値検索の失敗（`千`/`零` が bigram でスコア 0） | 単一漢数字・〇・アラビア数字・助数詞（人/個/回/話/章/円/秒/分/年/度/匹/枚/本/冊/時/歳/台/件/つ/割/倍/階/点/文字/羽/頭/着/杯/ページ）を正規化数値＋カウンタで完全一致索引。クエリに助数詞がある場合は同じ助数詞トークンを持つ文書だけを候補にする |
| Stage 5 `MEMORY_UPDATE_AND_REJECTION_REPORT` | 更新・訂正 (`correct`)、旧情報の失効 (`invalidate`)、類似イベント混同防止（salient 完全一致＋数値正規化＋作品/人物フィルタ）、削除 tombstone |
| Stage 5 削除の再出現 0 | `archive:tomb` に削除 ID を即時記録。blob 未再生成でもロード時に必ず除外し、flush で blob からも除去 |

## 3. ベンチマーク（JVM、Windows、`MemoryBenchmarkTest`）

合成データ: 作品 A の episode 行。1 件の対象（人物ミナ・重要度 95・`億` を含む）＋ `size-1` 件の通常行（重要度 40、数字を含む）。gzip 化した JSON を `archive:blob`、salient 索引をメモリに保持。**実機 RAM・ストレージ・起動時間ではない**。

| 件数 | 追加 ms | flush ms | 再読込 ms | 検索平均 µs | active | archive 行推定 bytes | 索引推定 bytes | 合計推定 RAM bytes | gzip+Base64 bytes | 削除後 |
|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| 1,000 | 15 | 17 | 38 | 64 | 1 | 201,780 | 228,320 | 430,100 | 16,720 | 999 |
| 10,000 | 154 | 170 | 318 | 118 | 1 | 2,037,782 | 2,316,324 | 4,354,106 | 164,372 | 9,999 |
| 50,000 | 330 | 681 | 915 | 37 | 1 | 10,277,782 | 11,756,324 | 22,034,106 | 820,524 | 49,999 |

- 検索は warmup 後の 20 回平均（µs）。別のコールド実行では 1,000 件で最大 25.2 ms、50,000 件で 624 µs だった。上の表は暖まった Gradle テスト実行の値（最大 406/1,410/284 µs）。
- ファイルは gzip 圧縮され、50,000 件で生の推定 RAM 22 MB に対し保存 blob は約 0.82 MB（Base64 込み、約 3.7%）。実機の SQLite 行サイズ・起動負荷は未計測。
- 検索は active 1 件＋salient 候補から 8 件を再水和する設計のため、active 500 件＋archive 50,000 件でも候補検索は索引の postings 参照のみで済む。`ramBytes` / `indexBytes` は Java オブジェクトと postings からの**推定値**であり、JVM ヒープ計測ではない。
- 再起動整合性: flush → 新 `MemoryArchive` で件数一致・対象検索一致・削除後は検索から除外を確認。

## 4. 機能テスト

- `MemoryArchiveTest`:
  - `千`（単一漢数字）→ `千山` を含む行を最上位、`1000円` との同値候補も含む。`零`、`三人`、`千円`、`1000円`、`港で別れ`、作品/人物フィルタによる混同防止。
  - active 500 件上限で追い出された `千年前` の行が archive から再水和され最上位になる。2 回目でキャッシュヒット。
  - gzip 再起動、削除 tombstone（未 flush でも新インスタンスで非表示、flush 後の blob に本文なし）、`markDeleted` による復活防止、`correct`/`invalidate`/`deleteWork`、`migrate` の既存行保持と無効行スキップ。
- `Phase9LongRunTest`: 30/60/120 分の仮想連続運転で archive 件数 3/6/12、検索最大 1,072/2,272/1,530 µs、例外なし。イベント bus は最大 434/445/445 件で容量 512 以下。
- `Store` 統合: `memoryArchive()` は既存行を移行して flush。削除系は tombstone を同期書き込み。既存の `Diary` 削除連鎖はそのまま（`entry:<id>` / `work:<key>`）。
- 未検証: Android 実機/エミュレーターの SQLite 実測、50,000 件の起動時間・電池、日記・人物・思い出タブの UI 操作での実機確認、実作品での長期更新・訂正の精度。
