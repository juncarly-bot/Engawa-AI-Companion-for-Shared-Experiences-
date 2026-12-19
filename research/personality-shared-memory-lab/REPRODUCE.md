# REPRODUCE.md — 再現手順

- **対象:** `research/personality-shared-memory-lab/`
- **想定環境:** Windows 11 / Python 3.15.2（3.10+ の標準ライブラリのみ、外部パッケージ不要）/ OpenJDK 17.0.20.1。CPU のみ。
- **外部通信:** 不要（ネットワーク・有料 API・クラウド GPU は一切使用しない）。Git の fetch/push 以外の通信なし。
- **所要時間:** 単体テスト約 1 秒、全実験スクリプト約 6 分（AMD Ryzen 5 8645HS、12 論理コア、Windows）。数値は実行環境・負荷で変動する（特に検索レイテンシと wall_seconds）。

## 0. 取得と移動

```powershell
# 既存 worktree の例（新しい環境では git worktree add -b research/personality-shared-memory-lab <path> 4e84057）
cd "C:\Users\junca\AppData\Local\Temp\opencode\personality-shared-memory-lab\research\personality-shared-memory-lab"
```

基点コミットは `4e840575fdbb6b5bd3e72ede9ccd37a805daac21`（`integration/phase13-embodied-speech-gate`）。本ラボは `research/personality-shared-memory-lab/` の追加のみで、製品 `engawa/` は変更しない。

## 1. 単体テスト（56 tests）

```powershell
python -X utf8 -m unittest discover -s tests -v
# Ran 56 tests ... OK
```

カバー範囲: schema/clamping、L0–L6 作業記憶とフラッシュ、索引検索と再想起確信度非増幅、重複排除、L5 意味 gist / L4 digest / 詳細分離、削除伝播・tombstone・復活拒否、明示ピン削除、訂正/上書き履歴、purge_text、忘却 6 数式・archive/rehydrate、忘却 11 方式比較の一部、ユーモア安全ゲート・15 型・内輪ネタ全ライフサイクル・沈黙 unknown・明示拒否・非捏造・削除フック、反省の未来拒否・偶然/因果分離・予測 hit/miss・自己訂正・冪等反復・削除再計算・モック委譲、人格の固定ベースライン・ユーザー嗜好分離・有界ドリフト・圧力抵抗・削除再計算・不一致指標、感情の有界性・NaN 防止・回復・複数時定数・身体キュー、関係性の独立次元・不在不変・明示境界・オフライン、統合シミュレーションの決定性・安全不変条件・アブレーション・長期プロファイル・容量ベンチマーク小規模。

## 2. 全実験（`results/` と CSV の再生成）

```powershell
$env:PYTHONPATH = "src"
python -X utf8 scripts/run_experiments.py
```

- 出力先: `results/*.json`, `results/examples_day30_90_365.md`, `MODEL_COMPARISON.csv`, `ABLATION_RESULTS.csv`, `FAILURE_CASES.json`, `data/DATASET_MANIFEST.json`
- 内容:
  1. コンポーネントシナリオ（統合、内輪ネタ、ユーモア、反省、感情、人格、関係性、忘却）
  2. 長期シミュレーション: 11 プロファイル × 6 期間（1/7/30/90/180/365 日）× dev seed 101 / eval seed 9201、加えて 30/90 日は dev 102 / eval 9202、3 年（1095 日）mixed を dev/eval 各 1 seed。合計 178 run、192,760 イベント。
  3. 容量ベンチマーク: 1,000 / 10,000 / 30,000 / 100,000 / 300,000 記憶（プランテッド重要記憶 200 件プローブ）
  4. モデル比較 A–F: 11 プロファイル × 90 日 × dev/eval = 132 run
  5. アブレーション: 11 設定 × 11 プロファイル × 30 日 × dev/eval = 242 run
  6. 集計・ターゲット検査・失敗事例・会話例生成
- **決定性:** 乱数はすべて `random.Random(seed)`。件数・recall・イベント数・状態は同一環境で再現する。壁時計時間・検索レイテンシ・p95 は負荷・GC・OS で変動する。
- **dev/eval 分割:** dev seed = 101, 102（設計・調整用）、eval seed = 9201, 9202（フリーズ後の評価用）。両方とも結果に開示している。合成データのみで個人データはない。

## 3. Java 17 純 Java 移植候補のセルフテスト（25 checks）

```powershell
$OUT = "$env:LOCALAPPDATA\Temp\opencode\psm-java-classes"
New-Item -ItemType Directory -Force $OUT | Out-Null
$files = Get-ChildItem android\src -Recurse -Filter *.java | ForEach-Object FullName
& "$env:JAVA_HOME\bin\javac.exe" -encoding UTF-8 -d $OUT $files
& "$env:JAVA_HOME\bin\java.exe" -cp $OUT dev.engawa.psm.PrototypeSelfTest
# => ALL JAVA PROTOTYPE TESTS PASSED (25 checks)
```

`JAVA_HOME` 未設定時は `C:\Program Files\Microsoft\jdk-17.0.20.101-hotspot` 等の JDK 17 を指定する。コンパイル生成物はリポジトリへコミットしない。

## 4. 主要結果の確認

- 総合サマリ: `results/summary.json`
- ターゲット検査: `results/summary.json` の `target_checks_eval_full`
- モデル比較: `MODEL_COMPARISON.csv`（dev/eval 別）
- アブレーション: `ABLATION_RESULTS.csv`
- 長期傾向: `results/long_term_summary.json`, `results/long_term_simulation.json`
- 容量: `results/capacity_benchmark.json`
- 会話例: `results/examples_day30_90_365.md`
- 失敗・限界: `FAILURE_CASES.json`
- 各機構: `results/*_eval.json`, `results/forgetting_benchmark.json`, `results/memory_consolidation.json`

## 5. チェックサム

```powershell
Get-FileHash -Algorithm SHA256 (Get-ChildItem -Recurse -File src,tests,scripts,android,results | Where-Object { $_.FullName -notmatch '__pycache__' })
# または SHA256SUMS.txt を生成・照合する
```

`SHA256SUMS.txt` は最終文書・結果コミット前に生成し、`python -X utf8 scripts/make_manifest.py`（存在する場合）または同等の手順で再生成できる。チェックサムは文書更新で変わるため、コミット後に `git log -1` のファイル一覧も参照すること。

## 6. 再現できない・実施していないもの

- **人間評価:** 0 名・0 評価。ユーモアの面白さ、不快感、関係性の質は未検証。`FINAL_REPORT.md` / `HUMOR_ENGINE_REPORT.md` の数値は自動指標のみ。
- **実機性能:** Android 実機での CPU/PSS/バッテリー/発熱/UI 応答は未計測。Python デスクトップ値は移植時の目安に過ぎない。
- **実 DeepSeek API:** 0 回。複雑な反省の委譲はプロセス内モックのみ。
- **実ユーザーデータ / 公開会話データ:** 使用していない。LongMemEval / LoCoMo 等のデータも未取得。
- **Phase 14 統合:** 並行作業中の別 worktree を触っていないため、Phase 14 とのマージ・実機検証は別作業。
