# BENCHMARK_RUNNER — 独立評価ランナー

## 構成

```
run_benchmark.py                 一括実行CLI（ref解決→静的解析→Javaビルド/実行→集計→比較→レポート/ダッシュボード）
engawa_qa/
  config.py                      対象ref既定値・能力定義・証拠区分・発見問題カタログ(F-xxx)
  refs.py                        git ref解決・Phase10有無の確認・git archive展開・スナップショットhash
  static_analysis.py             Manifest/XML/Javaの静的プライバシー・安定性チェック
  java_runner.py                 製品純Javaサブセットのコンパイル（Android依存はアダプタで除外）とハーネス実行
  quality.py                     probe正規化・能力別スコア・バージョン比較・失敗ケース集約
  proxy_eval.py                  固定候補への会話品質代理評価（実LLMなし）
  longterm.py                    長期シミュレーション結果の整理・SQLite DB容量代理
  reporting.py                   evaluation_results.json / FAILURE_CASES.json / MODEL_COMPARISON.csv / 各Markdown / ダッシュボードデータ
  SCENARIO_CONTRACT.md           シナリオイベント契約
java/dev/muse/plus/
  LegacyHarness.java             main等でも動く反射ベースのベースラインプローブ
  QualityHarness.java            Phase 8/9共通プローブ + シナリオプレイヤー + 長期シミュレーション
  Phase9Ext.java                 Phase 9追加クラス専用プローブ（Phase 9 refでのみコンパイル）
tests/test_runner.py             自己テスト（unittest）
tests/run_tests.py               自己テスト実行 + results/regression_tests.json 出力
```

## 実行

```powershell
python BENCHMARK_RUNNER\run_benchmark.py [--old-ref REF] [--mid-ref REF|none] [--new-ref REF] [--skip-longterm] [--workdir DIR]
python BENCHMARK_RUNNER\tests\run_tests.py
```

主なオプション: `--new-ref <commit-sha|branch>` で任意の新コミットを同じ固定条件で再評価可能。`--skip-longterm` で約45秒、長期込みで約3分。

## コンパイル・アダプタ方針（製品コード無変更）

- 対象refの `engawa/app/src/main` を `git archive` で一時ディレクトリへ展開し、そこから読み取り専用でコンパイルする。リポジトリの製品ファイルには触れない。
- Android SDK に依存するクラス（`Store`, `PlaybackWords`, `CharacterPack`, `AnimationSpec` 等）は JVM コンパイルから除外し、必要な最小限のコンパイル用スタブ（`PlaybackWords.Result`）と `CharacterProfile` の `configured(Store)` メソッド除去コピーだけをハーネス側で用いる。それ以外は対象refの製品ソースそのもの。
- 依存 jar は `org.json` のみ。Gradle キャッシュに無ければ Maven Central から SHA-256 固定 (`3cf6cd...414ed`) で取得。
- 全ハーネスはパッケージ `dev.muse.plus` に置き、ネットワークアクセスを行わない。

## 出力（`results/` と lab ルート）

- `results/evaluation_results.json`: 全データ（環境、refs、能力別スコア・全probeケース、シナリオ集計+明細、長期、比較、失敗、代理評価、自己テスト）
- `results/dashboard_data.json`, `DASHBOARD/data/dashboard_data.js`, `DASHBOARD/data/evaluation_results.json`
- `results/build_logs.json`, `results/proxy_quality_results.json`, `results/scenario_aggregate.json`, `results/longterm_results.json`, `results/regression_tests.json`
- ルート: `REGRESSION_REPORT.md`, `PRIVACY_TEST_REPORT.md`, `FAILURE_CASES.json`, `MODEL_COMPARISON.csv`

## 証拠区分

`measured_jvm`（対象refの製品コードをJVMで実行）、`measured_jvm+proxy_ground_truth`（QA作成の正解ラベル付き）、`static_analysis`（パターン検査）、`proxy`（固定候補ルーブリック）、`estimate`（価格表・仮想時間）、`measured_jvm_virtual_time`、`proxy_db`、`device_unverified`。レポート・ダッシュボード・CSVで常に区分を表示する。
