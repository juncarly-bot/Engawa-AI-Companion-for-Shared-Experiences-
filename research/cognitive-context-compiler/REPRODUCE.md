# 再実行
Linux、Python 3.12、Java 21（コンパイル対象17）、Git、Bash、curl、patch、sha256sum。指定研究ブランチのGitオブジェクトが必要。単一ブランチ・浅いcloneでは不足する。新規コピーで以下を実行する。

```bash
git clone --filter=blob:none --no-checkout -b research/cognitive-context-compiler https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-.git engawa-context
cd engawa-context
git sparse-checkout set --no-cone /research/cognitive-context-compiler/ /engawa/app/src/main/java/dev/muse/plus/EventTimeline.java /engawa/app/src/main/java/dev/muse/plus/ApiCostGate.java
git checkout research/cognitive-context-compiler
cd research/cognitive-context-compiler
sha256sum -c SHA256SUMS.txt
bash run.sh
git diff -- paired.csv stress.csv exclusions.csv dynamic.csv transport.csv
```

初回は公開LongMemEval Oracleを取得しSHA照合。javac がない環境では Maven Central の ECJ 3.38 を検証して使う。Gitの部分cloneは取得時にネットワークが必要。依存が手元にあれば .build/lme と .build/ecj.jar に置ける。Android SDK、APIキー、学習済みモデル、GPU不要。

data.py → phase.py → Java Bench → paired.py（score.pyも実行）→ Checks → audit.py → patch_test.sh → EnvelopeTest → Stress の順。実際の実行コマンドは run.sh。実行時にCSVを上書きするため配布時ハッシュの確認は先に実施。時間・GC後のヒープは再現一致の対象外。初回のA–G比較は56b7d48の中間記録。完成版の実行は本ブランチ先端を使う。

独立した検証worktreeで800dda2をチェックアウトしデータ取得から再実行。9 CSVのp95msとheapAfterGcBを除く全データ列が一致。暗黙のネットワーク通信を避けるため外部取得は入力・コンパイラ・Gitオブジェクトに限定した。
