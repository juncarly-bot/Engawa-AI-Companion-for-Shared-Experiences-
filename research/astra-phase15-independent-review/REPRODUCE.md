# CPU再現

Gitで refs.txt の対象コミットが読める状態にし、本ディレクトリで実行。Linux、Python 3.12.14、NumPy 2.3.5、SQLite FTS5、OpenJDK 21、Java17ターゲット。約3GiB以上の空きRAM推奨。事前にMaven Centralのorg.eclipse.jdt:ecj:3.38.0 と org.json:json:20240303 を下記の名前で配置。モデル取得・学習不要。

~~~sh
set -eu
sha256sum -c SHA256SUMS.txt
mkdir -p .build
echo '97c566b120009c203a2fc8b291f4a9adbc171cf1ccb70f06f6b4e1828c00ce8e  .build/ecj.jar
3cf6cd6892e32e2b4c1c39e0f52f5248a2f5b37646fdfbb79a66b46b618414ed  .build/json.jar' | sha256sum -c -
python3 freeze.py | diff - FROZEN.txt
bash extract.sh
PYTHONHASHSEED=0 python3 evaluate.py
python3 contrast.py
python3 verify.py > audit.json
python3 scale.py > .build/new-scale.csv
git diff -- .
~~~

parity.txtの元ベクトル失敗は意図して残す。extract.shは当該照合だけ非ゼロを許し、コピーで再計算する。regenerated.txtは成功必須。verify.pyは凍結ハッシュ・LoCoMo整数復元・SQLite境界・行再集計。audit.jsonのrerankerは全件/回答可能/上位10成功/正しい保留。results.jsonのpersonaは平均絶対値/経験方向一致人数。privacy.txt はLegacy.java末尾の合成形式順。SCALE.csvは単独測定を保存、時間・RSSは変動する。元研究全試行の再生成、モデル取得、Android製品ビルドは行わない。
