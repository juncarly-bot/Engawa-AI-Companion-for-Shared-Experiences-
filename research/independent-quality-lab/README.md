# Engawa Independent Quality Lab

Engawa（AI Companion for Shared Experiences）の**独立品質評価ラボ**です。Android開発担当・認知研究担当の報告を無条件に信用せず、固定された人工入力で製品コードを実際に実行し、旧バージョンと新バージョンを同じ条件で比較します。

- ブランチ: `research/independent-quality-lab`（専用 worktree `Engawa-quality-lab`）
- 保存先: `research/independent-quality-lab/`
- **製品コード・既存テスト・既存研究結果は無変更**
- **Astra 封印評価データへのアクセスなし／有料APIの追加利用 0 回／実在の個人情報・認証情報は不使用**
- 評価入力はすべて**人工データ**（架空の作品・人物・アプリ・パッケージ名・発言）

## まず読むもの

| ファイル | 内容 |
| --- | --- |
| [`FINAL_REPORT.md`](FINAL_REPORT.md) | 統合最終報告（結論・スコア・問題・推奨アクション） |
| [`REGRESSION_REPORT.md`](REGRESSION_REPORT.md) | main → Phase 8 → Phase 9 の回帰・比較（自動生成） |
| [`PRIVACY_TEST_REPORT.md`](PRIVACY_TEST_REPORT.md) | プライバシー・安定性の検証（自動生成） |
| [`FAILURE_CASES.json`](FAILURE_CASES.json) | 発見した 15 件の問題（再現手順・重大度・影響範囲・修正候補） |
| [`MODEL_COMPARISON.csv`](MODEL_COMPARISON.csv) | バージョン×能力の比較 CSV |
| [`QUALITY_EVALUATION_PLAN.md`](QUALITY_EVALUATION_PLAN.md) | 評価計画・設計・証拠区分・限界 |
| [`REPRODUCE.md`](REPRODUCE.md) | 再現手順・固定コミット・新コミット再評価 |
| [`DASHBOARD/index.html`](DASHBOARD/index.html) | 独立ローカル HTML ダッシュボード（そのまま開ける） |

## 評価対象（2026-12-19 時点）

| 役割 | ref | commit |
| --- | --- | --- |
| old | `origin/main` | `99254f90809bb7996c06c012f4e167086fa59078` |
| mid | `origin/feature/perception-integration` | `6a400593aa6a7aabf8feabbd052acbb0195c93e9` |
| new | `origin/feature/phase9-cognition` | `19bef4615dfadc61d0ce61494bfcbe2c0b885066`（コードは `fcdd2f5` と同一） |

> タスクで参照指定された **Android Phase 10 はリポジトリに存在しません**（全ブランチ・履歴・タグを確認、`F-019`）。最新の開発系統である Phase 9 を新バージョンとして比較しました。Phase 10 が公開されれば `--new-ref` で即再評価できます。

## クイックスタート

```powershell
cd research\independent-quality-lab
$env:PYTHONIOENCODING = "utf-8"

# シナリオ検証 + 自己テスト + 一括評価（長期込み約3〜4分、--skip-longterm で約45秒）
.\run_all.ps1
# 任意の新コミットを同じ条件で再評価
.\run_all.ps1 -NewRef <commit-sha>
```

個別コマンドは [`REPRODUCE.md`](REPRODUCE.md) を参照。

## 何を評価するか（11領域 + 会話品質）

視覚認識 ／ 音声認識 ／ 時間同期 ／ 自発的発言 ／ 長期記憶 ／ 人格 ／ 感情 ／ 非言語反応 ／ API使用量 ／ プライバシー ／ アプリの安定性 ／ 会話品質

- **BENCHMARK_RUNNER/**: 一括ランナー。対象 ref を `git archive` で一時展開し、製品の純Javaコードを JVM で実行（45 probe・約1,050チェック）。反射ベースの `LegacyHarness`、共通 `QualityHarness`、Phase 9専用 `Phase9Ext`。シナリオプレイヤーと長期シミュレーションも含む。
- **SCENARIOS/**: 人工シナリオ **561 件**（18必須トピック + 複合、構造シグネチャ 561/561 一意、ペイロード重複 0）。
- **LONG_TERM_SIMULATOR/**: 仮想時間 1h / 10h / 100h / 30d / 90d / 365d。記憶・イベントを実際に増加。DB容量は同スキーマのデスクトップ SQLite による代理計測。
- **DASHBOARD/**: 独立ローカル HTML。`results/evaluation_results.json` を読み込んで更新可能。人間評価用ブラインド比較画面付き。
- **HUMAN_EVALUATION/**: アンケート・比較プロトコル・固定候補12件。
- **GITHUB_ACTIONS/**: 統合候補 YAML（`.github/workflows/` の外・手動 `workflow_dispatch` のみ。既存 workflow 未変更・自動実行なし）。
- **results/**: 全評価データ JSON（`evaluation_results.json` など）。

## 証拠区分

| 区分 | 意味 |
| --- | --- |
| 実測 (JVM) | 対象refの製品コードを人工入力で実行した結果（実機性能ではない） |
| 実測+QA正解 | QAが作成した人工正解ラベル付き（実ゲーム/実字幕の精度ではない） |
| 静的解析 | Manifest / XML / Java のパターン検査 |
| 代理 | 固定候補へのルーブリック（実LLMなし） |
| 推計 | 価格表・仮想時間による費用・容量推計 |
| 代理DB | 同スキーマのデスクトップ SQLite（Android SQLiteではない） |
| 未検証 | 実機発熱・電池・描画・実音声/映像認識・実API費用/品質・Astra封印評価 等 |

## 主な結果（要約）

- Phase 9 の純Java部品は固定人工入力で高い合格率（時間同期・自発発言・感情・非言語反応・API使用量・安定性は 100%）。シナリオ 561/561 完了、応答 540/540、保留遵守 164/164、想起 571/571、未捕捉例外 0。
- 一方で **15 件の問題**を検出（高3・中6・低4・情報2）。重大: `AudioEchoGuard` 発話タイムアウト不具合 (F-001)、最新記憶削除後の再起動で追加失敗 (F-002)、通常アプリ一括許可の除外漏れ (F-007)。
- 長期（仮想365日）: 物語イベント 6,007、一意記憶 4,470、想起index 3,885、アーカイブ検索平均 5.0 ms（JVM）、DB代理 16.0 MB、JVMヒープ増 21.5 MB、削除復活 0、最新削除後追加 -1（F-002）、推定API費用 約¥264/30日（推計）。
- 未検証: 実機発熱・電池・描画負荷、実音声/映像認識、実 DeepSeek API の品質・費用、実 Android SQLite、Astra 封印評価、既存 Gradle テスト実行、Phase 10。

詳細は [`FINAL_REPORT.md`](FINAL_REPORT.md)。
