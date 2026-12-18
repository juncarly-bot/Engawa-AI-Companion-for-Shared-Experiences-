# 再現手順（REPRODUCE）

## 0. 前提

- ブランチ: `research/episodic-memory-relationship`（基準 `feature/phase9-cognition` `19bef4615dfadc61d0ce61494bfcbe2c0b885066`）
- 必須: Python 3.10 以上（標準ライブラリのみ）、JDK 17（`javac` / `java`）
- 任意: なし（sqlite-jdbc 3.46.1.3、slf4j-api/nop 2.0.16、LongMemEval-cleaned、青空文庫 HTML は `scripts/run_benchmarks.py` が一時ディレクトリへ自動取得し、SHA-256 を固定値と照合する）
- 一時ディレクトリの既定: `%TEMP%/opencode/episodic-run`（Windows）または `/tmp/opencode/episodic-run`。生データ・依存 jar・コンパイル済みクラスはここに置かれ、**リポジトリにはコミットされない**。
- 有料 API・外部 LLM 呼び出しは 0 回。ネットワークは依存 jar・公開データの取得のみ。

## 1. 一括実行（推奨）

リポジトリのルート（worktree）で:

```powershell
# テスト + 合成本計測（full 5 seeds × 10k/100k）+ B0 比較 + アブレーション + 公開実データ
python research\episodic-memory-relationship\scripts\run_benchmarks.py --only all `
  --work "$env:TEMP\opencode\episodic-run" --deps "$env:TEMP\opencode\episodic-deps" `
  --results research\episodic-memory-relationship\results
```

個別に実行する場合:

```powershell
python research\episodic-memory-relationship\scripts\run_benchmarks.py --only tests
python research\episodic-memory-relationship\scripts\run_benchmarks.py --only full
python research\episodic-memory-relationship\scripts\run_benchmarks.py --only baseline
python research\episodic-memory-relationship\scripts\run_benchmarks.py --only ablations
python research\episodic-memory-relationship\scripts\run_benchmarks.py --only public
python research\episodic-memory-relationship\scripts\summarize.py   # 比較表・集計 Markdown/CSV を再生成
python research\episodic-memory-relationship\scripts\update_checksums.py  # SHA256SUMS.txt を再生成
```

- `run_benchmarks.py` は工程ごとに JVM を起動し直す（`-Xmx1400m`）ため、ヒープと SQLite ページキャッシュが測定間でリセットされる。レイテンシ計測は CPU 競合を避けるため**逐次実行**すること。
- 実行順序の目安（この研究での実測時間は概ね 25〜40 分、マシン性能に依存）: tests（数秒）→ full（5 seeds × 2 sizes、約 5〜7 分）→ baseline（約 5〜10 分）→ ablations（約 5 分）→ public（LongMemEval S/oracle で約 5〜10 分）。

## 2. 手動でコンパイル・実行する場合

```powershell
$root = "research\episodic-memory-relationship"
$deps = "$env:TEMP\opencode\episodic-deps"
$work = "$env:TEMP\opencode\episodic-run"
# 1) 依存 jar は scripts/run_benchmarks.py の ensure_deps と同じ URL / SHA-256 で取得
# 2) コンパイル
javac -encoding UTF-8 -d "$work\classes" (Get-ChildItem "$root\java\src","$root\java\test","$root\java\bench" -Recurse -Filter *.java | % FullName)
$cp = "$work\classes;$deps\sqlite-jdbc-3.46.1.3.jar;$deps\slf4j-api-2.0.16.jar;$deps\slf4j-nop-2.0.16.jar"
# 3) テスト（24 件）
java "-Dfile.encoding=UTF-8" "-Dstdout.encoding=UTF-8" -cp $cp dev.engawa.episodic.TestSuite "$work\tests"
# 4) 合成ベンチマーク（1 例: full, seed 42, 10000 件）
java "-Dfile.encoding=UTF-8" "-Dstdout.encoding=UTF-8" -Xmx1400m -cp $cp dev.engawa.episodic.SyntheticBenchmark `
  --variant full --seeds 42 --sizes 10000 --store sqlite --out "$root\results\synthetic" --work "$work\bench_work\manual"
# 5) B0 比較
java "-Dfile.encoding=UTF-8" "-Dstdout.encoding=UTF-8" -Xmx1400m -cp $cp dev.engawa.episodic.SyntheticBenchmark `
  --variant baseline --seeds 42 --sizes 10000 --store sqlite --out "$root\results\synthetic" --work "$work\bench_work\manual"
```

## 3. 公開実データ評価

```powershell
python "$root\scripts\prepare_longmemeval.py" --out "$work\public"
python "$root\scripts\prepare_public_books.py" --out "$work\public"
java "-Dfile.encoding=UTF-8" "-Dstdout.encoding=UTF-8" -Xmx1400m -cp $cp dev.engawa.episodic.PublicBenchmark `
  --dataset longmemeval_s_cleaned --data "$work\public\longmemeval_s_cleaned.jsonl" `
  --out "$root\results\public" --store sqlite --work "$work\public_work"
java ... --dataset longmemeval_oracle --data "$work\public\longmemeval_oracle.jsonl" ...
java ... --dataset aozora_books --data "$work\public\aozora_chunks.jsonl" ...
```

- `--limit 20` で先頭 20 問だけのスモーク実行が可能。`--no-baseline` で B0 比較を省略可能。
- 公開データの SHA-256・取得元・ライセンスは `results/public/longmemeval_manifest.json`、`aozora_manifest.json` と `LICENSE_AUDIT.md` を参照。

## 4. 乱数・決定性

- 合成データ: `seed` ごとに `SyntheticGenerator` が決定的に生成（`java.util.Random(seed * 1_000_003 + 17)`）。マージ・削除の順序は `(at, seq)` で固定。
- 公開データ: LongMemEval revision `98d7416…`、青空文庫 HTML の SHA-256 を固定。青空文庫クエリ選択 seed は 4201。
- レイテンシ・RSS・ヒープは実行環境依存。数値は同一マシン・同一 JVM 設定での比較のみ有効。

## 5. 既知の再現注意（実際に起きた問題）

- PowerShell の `Out-File` / `>` は UTF-16LE(BOM) になる。Java へ渡すソースや JSON は UTF-8 (BOM なし) で保存すること（`BenchUtil.write` は UTF-8）。
- PowerShell で `java -Dfile.encoding=UTF-8` を渡すと `-D` が分割されることがある。`"-Dfile.encoding=UTF-8"` のように引用する。
- テストの SQLite DB は実行ごとに新しいディレクトリへ作られる（`run-<timestamp>`）。同じ DB ファイルを再利用すると前回データが残る。
- ベンチマークの `work` ディレクトリに残った DB は各実行の終了時に削除されるが、異常終了時は手動で `bench_*.db*` と `lme_*.db*` を削除する。
- メモリが少ない環境では `all_hot`（100k）は実行しない（`run_benchmarks.py` は 10k のみ実行）。`-Xmx1400m` を推奨。
- 公開実データ評価の `PublicBenchmark` は 1 問ごとに SQLite DB を作り直すため、LongMemEval S cleaned はやや時間がかかる。
