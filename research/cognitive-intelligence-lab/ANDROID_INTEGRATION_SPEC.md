# ANDROID_INTEGRATION_SPEC.md — Android 統合仕様（本体は未変更）

前提: 本ブランチでは `engawa/` (Android 本体) を一切変更していない。以下は別ブランチで統合する際の仕様と
検証チェックリストであり、Android 実機・エミュレータ検証は未実施である。

## 1. 移植対象（独立 Java ライブラリ）

| モジュール | パッケージ | 依存 | Android 移植方針 |
|---|---|---|---|
| Stage 3 memory | `dev.engawa.cognitive.memory` | JDK 17 標準 + 任意で `Stage3Store` 実装 | `Stage3Engine`/`Stage3Verifier`/`Stage3Text` はそのまま。`Stage3Store` は Android 用 `SQLiteDatabase` 実装（単一 BLOB テーブル `stage3_segment`) または `FileSnapshotStore` を `context.getFilesDir()` で使用。`SqliteSnapshotStore` は JDBC 依存のためデスクトップ専用。 |
| World model | `dev.engawa.world` (+ `EventExtractorLite`) | JDK 標準のみ | そのまま。Python `dwb` は研究評価用で端末搭載不要。 |
| Personal adaptation | `dev.engawa.cognitive.adapt` | JDK 標準のみ | そのまま。`Controller.exportUserSettings/importUserSettings` を SharedPreferences 等に保存。 |
| Persona | `dev.engawa.cognitive.persona` | JDK 標準のみ | そのまま。`Traits` は設定、意見台帳は必要なら JSON 永続化（未実装）。 |
| Learning | `dev.engawa.cognitive.learn` | JDK 標準のみ | 任意モジュール（study mode 有効時のみロード可）。 |
| Architecture | `dev.engawa.cognitive` | 上記すべて | そのまま。Kotlin から呼び出し可能。 |

Android 本体の既存 Phase 9/10 の MemoryArchive/StanceLedger/ConversationGuard と競合する場合は、
`Stage3Engine`/`PersonaEngine` を置き換えるのではなくブリッジ（同じ Observation を流す）から段階導入する。

## 2. 永続化・削除・再起動の要件

1. `Stage3Engine.flush()` は `Stage3Store.writeSnapshot` を呼ぶ。Android 実装では一時ファイル→atomic rename を推奨。
2. 削除:
   - `delete(id, now)` は tombstone を永続化し、recall で除外。snapshot に tombstones が入る。
   - `vacuum()` で tombstone 済み/retracted を物理除去し再エンコード。Android では低優先度バックグラウンドで実行。
   - ID は単調増加で再利用しない。再起動後も削除済み記憶が復活しないことをテスト（`Stage3MemoryTest` の
     file/sqlite 両テスト同等を端末でも実施）。
3. ユーザー制御: 個人適応は inspect / correct (setExplicit) / delete / pause / eraseAll を UI から呼べるようにする。
4. 明示設定・pause・hidden は再起動後も復元。学習済み適応重み・WorldModel イベント列・意見台帳の永続化は
   現状未実装（必要なら `exportPersistentState` を拡張し JSON 化）。

## 3. 性能・容量（デスクトップ CPU 実測。端末値ではない）

- 100k 記憶: file store **15.78 MB**, SQLite blob **23.70 MB**（vacuum後 16.42 MB）。
  p95 検索 **6.9–7.9 ms**、reopen p95 **7.0–7.7 ms**（Windows 11, JDK 17, 12 threads）。
- 端末では CPU/IO が遅いため、以下を必ず実測すること:
  - コールドスタート（snapshot 読込＋初期化）
  - 100k 検索 p95（JVM warmup 後 30 回以上）≤ 50 ms（目標）
  - DB サイズ ≤ 50 MB（目標）
  - heap / RSS（参考: デスクトップで 100k heap used ~284 MB file / ~465 MB sqlite。Android では要注意）
  - `hotLimit=800`, `chunkSize=64`, `chunkCacheLimit=48` が既定。低メモリ端末では `hotLimit` を下げ、
    `chunkCacheLimit` と `coldCandidateLimit` を調整。heap 削減には cold postings の配列共有化が必要。
- SQLite を使う場合: テーブルは `stage3_segment(id INTEGER PRIMARY KEY CHECK(id=1), data BLOB NOT NULL)` のみ。
  `PRAGMA journal_mode=DELETE`, 書き込み後 `VACUUM` を任意実行。WAL を残さない。

## 4. 音声・字幕・OCR・ASR 取り込み

- `Observation.modality` に `"text" | "subtitle" | "ocr" | "asr"` を設定。`confidence` に入力信頼度（0..1）。
- `Stage3Engine` は modality に応じて importance を低下（ASR/OCR は 45）、confidence を記録。
- `EventExtractorLite` は ASR filler 除去・字幕タイムスタンプ/話者 prefix 除去・OCR `[OCR]` と改行結合を行う。
  高精度抽出が必要なら研究用 Python `dwb/raw_extract.py` の規則を Kotlin に移植可能。
- 低信頼 ASR 誤認識の後に高信頼字幕が来る場合、WorldModel は latest transition を採用する
  （`CognitiveArchitecture` では安定状態維持のため `world.beliefs.decay=false` に設定。元の世界モデル単体は
  decay ありで評価済み）。
- 沈黙・無反応は `Observation.userSilent=true` / `Signal.nonResponse(...)`。適応・人格はこれを好意/拒絶と解釈しない。

## 5. API 概要

```kotlin
val cfg = CognitiveArchitecture.Config()
cfg.enableLearningModule = true // optional study companion
val store = Stage3Store.FileSnapshotStore(File(filesDir, "memory.seg"))
val arch = CognitiveArchitecture(cfg, store)
val obs = CognitiveArchitecture.Observation().apply { now=...; text="..."; modality="subtitle"; speaker="Mira" }
val res = arch.observeTurn(obs)
// res.channel: SPEAK / NONVERBAL / SILENCE; res.type: WORLD_ANSWER / MEMORY_ANSWER / SHARED_MEMORY / ...
arch.close() // flush + close memory
```

## 6. 予算・安全契約

- 有料 API 0。CPU のみ。外部埋め込みモデルなし（hash 埋め込み + lexical）。
- ユーザー適応は `PersonalAdaptation.Controller` 経由に限定し、`aiPersonality` と分離。
- 明示設定 (`explicitDomain/explicitValue`) は常に学習推定より優先。`delete` は UI から即時反映。
- 学習支援は任意。ユーザーが答えを直接求めた場合は `userAsksDirectAnswer=true` で必ず直接回答を返す
  （`StagedHintPolicy` / `CognitiveArchitecture` で拒否 0 をテスト）。学習方針で回答を拒否しない。

## 7. 統合前チェックリスト（未実施）

- [ ] Android 実機/エミュレータで Stage3 file/SQLite アダプタの 27+ contract tests 相当を実行
- [ ] 100k データで DB サイズ・p95・heap・コールドスタート実測
- [ ] 30/90/365/730 日仮想時間テストを端末上で実行（電池・熱・メモリ）
- [ ] プロセス kill 後の再起動・削除・明示設定復元を実測
- [ ] Kotlin からのスレッド安全性確認（現在 `Stage3Engine`/`CognitiveArchitecture` は synchronized）
- [ ] 既存 Android Phase 10 `MemoryArchive` とのデータ移行方針決定（未実装）
- [ ] 端末内 SQLite の JSON1/BLOB 制限確認（本設計は単一 BLOB なので依存小）
