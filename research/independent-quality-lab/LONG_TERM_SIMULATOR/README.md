# LONG_TERM_SIMULATOR — 仮想時間による長時間・長期利用評価

## 実行

```powershell
cd research/independent-quality-lab
python LONG_TERM_SIMULATOR\run_longterm.py
# 特定コミットを再評価（例）
python LONG_TERM_SIMULATOR\run_longterm.py --new-ref <commit-sha>
```

- 既定では `results/evaluation_results.json` に記録された Phase 8（mid）と Phase 9（new）のコミットを評価し、結果を `results/longterm_results.json` に保存して `evaluation_results.json`・各種レポート・ダッシュボードデータへマージします。main（old）は純Javaの長期記憶クラスを持たないため N/A です。
- 単体のJava実行: `QualityHarness longterm <config.json> <out.json>`。共通プロファイル（NarrativeMemory / NarrativeRecall / StoryGraph / Predictions / ContextEngine / CoViewingDirector）を全refで、Phase 9拡張（MemoryArchive / CognitionEventBus / ApiCostGate / EmotionContinuity / BodyPresence / AudioFanout）を Phase 9 で実行します。

## 仮想時間と前提（`BENCHMARK_RUNNER/engawa_qa/longterm.py`）

| ホライズン | 仮想秒 | 稼働時間 | 構成 |
| --- | ---: | ---: | --- |
| 1h | 3,600 | 1h | 連続1セッション |
| 10h | 36,000 | 10h | 90分セッション×7 |
| 100h | 360,000 | 100h | 90分セッション×66 |
| 30d | 2,592,000 | 90h (3h/日) | 1日2セッション×30日 |
| 90d | 7,776,000 | 270h (3h/日) | 1日2セッション×90日 |
| 365d | 31,536,000 | 1095h (3h/日) | 1日2セッション×365日 |

- フレーム: 平均12秒間隔（300 frames/時間）。連続ホライズンでは最大 328,500 フレーム（365日）を ContextEngine/EventDetector に実際に通す。
- 記憶: 10 items/時間を MemoryArchive に追加（同一キーは製品が統合）、物語ノート 4/時間を NarrativeMemory.apply に適用。
- 想起: 各セッション終了時に3クエリを NarrativeMemory.context と MemoryArchive.search に実行（後片方の検索はアイテム増加に合わせて約24バッチ）。
- 発話: 12テンプレートを巡回させる**代理モデル**で15回/90分セッションを CoViewingDirector に通し、反復抑止を実測（実LLMの冗長性ではない）。
- APIゲート: 合成イベント列で ApiCostGate を全フレーム実行し、トークン推計×ApiUsage価格表で費用を推計（キャッシュヒット0、実請求ではない）。

## 測るもの / 測らないもの

| 区分 | 項目 |
| --- | --- |
| 実測（JVM・仮想時間） | 記憶・イベント・バス・アーカイブ・DB代理行の増加、想起/検索レイテンシ、想起ヒット率、他作品top1率、削除データ復活件数、最新記憶削除後の追加結果、反復抑止回数、キュー最大深さ/ドロップ、感情・身体モーション回数、JVMヒープ増（GC後・参考値） |
| 推計 | アーカイブRAM/インデックス容量（製品の推計式）、API費用（価格表・トークン推計）、30日換算 |
| 代理DB | 同スキーマ（entries / narrative / api_usage）のデスクトップSQLiteファイル容量。Android SQLiteの実測ではない |
| **未検証** | 実機発熱、電池消費、描画負荷(FPS/GPU)、ネイティブメモリ・PSS、実Android SQLite容量/起動時間、実機検索速度、実API費用・レイテンシ・品質、実映像/音声認識精度 |

## 主な確認結果（詳細は `results/longterm_results.json` と `REGRESSION_REPORT.md`）

- 記憶・イベント・検索対象はホライズンに沿って実際に増加する（重複キー統合後の一意件数で 365日 4,470件、物語イベント 6,007件）。
- 想起インデックスは 3,885件（5000上限内）。ただし保護作品だけで埋めると上限を超えるバグを F-003 として検出。
- 削除データの復活は 0件。ただし **最新記憶を削除して再読込すると次の新規追加が失敗**（F-002）し、長期シミュレーションでも再現。
- API費用は推計で 365日 約¥3,217（30日換算 約¥264、ASK 72.2回/時、LOCAL率75.9%）。人工イベント列に対する推計であり、実利用・実請求ではない。
- 実機で測れない項目はレポートとダッシュボードで常に「未検証」と表示。
