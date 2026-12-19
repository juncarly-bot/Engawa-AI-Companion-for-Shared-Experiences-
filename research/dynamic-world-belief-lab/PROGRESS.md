# 進捗（PROGRESS）

- ブランチ: `research/dynamic-world-belief-lab`（worktree `Engawa-dynamic-world-lab`）
- 起点: `19bef4615dfadc61d0ce61494bfcbe2c0b885066`（Phase 9 `feature/phase9-cognition`）
- 状態: **研究完了（コミット・push 済み。Android 本体未統合）**
- 研究コンテンツコミット: `1f5669032fcc10eff976e651900b0e05d5c132c0`（メタデータコミットで `COMMIT_METADATA.json`・チェックサムを確定）

## タイムライン（2026-12-19, JST）

| 時刻 | 作業 |
|---|---|
| 11:0x | `19bef46` から独立 worktree・ブランチ作成。Stage 7 (`3c7b114`)・長編動画 (`669436f`) の参照データを SHA-256 付きで複製。 |
| 11:1x–11:3x | 青空文庫 4 作品（蜘蛛の糸・藪の中・走れメロス・注文の多い料理店）の原典を一時ディレクトリへ取得・読解し、構造化イベント 125 件・QA 60 問を作成。 |
| 11:2x–11:5x | Python ライブラリ `dwb/` 実装、合成世界生成器 `bench/synth_world.py`（dev 40 / test 30、3,780 問）、評価ハーネス（合成・Stage7・Aozora・長編動画）、可視化ツール実装。 |
| 11:5x–12:09 | 初回実験で時間遡及バグ・校正過適合・選択肢判定バグ等を発見し修正（`FAILURE_ANALYSIS.md` §2）。 |
| 12:09–12:10 | Java コア 9 クラス・TestSuite 44 件・ParityCheck 実装、可視化デモ生成。 |
| 11:56–12:09 | 最終一括実行 `scripts/run_all.py`（781.1 秒）: 合成 dev/test 全バリアント、Stage 7、Aozora、長編動画、Java テスト + パリティ、可視化デモ。全リーク 0。 |
| 12:1x | スキーマ検証・レポート生成・ドキュメント作成・検証・チェックサム・コミット・push。 |

## 完了項目

- [x] 独立 worktree / ブランチ（既存研究・Android 本体・main 未変更）
- [x] 動的シーングラフ（ノード 7 種、関係 17 種、有効期間・信頼度・観測元・根拠 ID）
- [x] 信念更新 7 手法の比較実装（ルール、ベイズ、時間減衰、複数仮説、証拠グラフ、矛盾解消、校正）+ 統合 full + 因果ガード無効アブレーション
- [x] 同一 root 派生証拠の重複加算防止（状態・因果・予測のすべてで独立集合選択）
- [x] 因果推論（時間先行との区別、ゴール、複数原因、間接、共通原因、反証、必要/十分条件、暗黙候補、保留、交絡ガード）
- [x] 伏線・予測（質問登録、未解決保持、回収検索、予測台帳・改訂・答え合わせ・誤り記憶、時相安全）
- [x] 自発的考察（5 種別 × 3 チャネル、spoiler_safe）
- [x] 合成 3,780 問（>1000）、Stage 7 840 問、青空文庫 4 作品 60 問、長編動画 12 fixture 215 イベント
- [x] 言い換え・誤認識・矛盾・未来欠落・ジャンル汎化（未見 `historical` + 青空文庫 4 ジャンル）
- [x] 指標（状態 Acc、因果 P/R、Brier、ECE、矛盾検出率、回復時間、未来リーク、伏線 R@10、棄権 P/R、CPU/RAM/容量）
- [x] 循環評価防止（隠れ生成世界 gold、dev 校正、外部固定ベンチ、三重リーク監査）
- [x] Java コア（JDK 標準ライブラリのみ）、テスト 44/44、Python/Java パリティ全一致
- [x] 可視化ツール + デモ HTML 3 種
- [x] スキーマ JSON 5 種 + 意味検証（エラー 0）
- [x] ドキュメント（README、RESEARCH_PLAN、FINAL_REPORT、METHOD、EVENT_SCHEMA、BENCHMARK_RESULTS、FAILURE_ANALYSIS、ANDROID_INTEGRATION_SPEC、REPRODUCE、LICENSE_AUDIT、DATA_LEAKAGE_AUDIT、VISUALIZATION、PROGRESS、RESEARCH_STATE、COMMIT_METADATA）
- [x] SHA256SUMS（ルート + results）、検証レポート
- [x] コミット・`origin research/dynamic-world-belief-lab` へ push

## 未完了・未検証（次段階）

- [ ] Android 実機・エミュレーターでの統合（`engawa/` 未変更）
- [ ] 実画面 OCR / ASR / 字幕からのイベント生成品質と、そのノイズ下での評価
- [ ] 英語長編動画テキストからの状態・関係抽出、日本語パーサ・校正器の Java 移植
- [ ] 実ユーザー会話・人手評価、介入的因果推論、実映像の人手意味 GT
- [ ] 長期セッションでの SQLite 永続化・アーカイブ・電池/発熱計測

## 再開用コマンド

```powershell
cd research\dynamic-world-belief-lab
python -X utf8 scripts\update_checksums.py --check
python -X utf8 scripts\verify_deliverables.py
python -X utf8 scripts\run_java_tests.py
python -X utf8 scripts\run_all.py          # 約 13 分で全結果を再生成
```
