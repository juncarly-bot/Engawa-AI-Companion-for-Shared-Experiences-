# 再現方法
Linux、Git履歴（固定版を含む）、Bash、Python 3.12、Java 21、curl、patch、sha256sum。既存作業と別のコピーで実行する。プレビューだけなら preview.html と preview-data.js を同一フォルダに置いて開く。任意の素材は一つの使用許諾済みフォルダに限る。

```sh
git clone --filter=blob:none --no-checkout -b research/embodied-intelligence-lab https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-.git engawa-lab
cd engawa-lab
git sparse-checkout set --no-cone research/embodied-intelligence-lab engawa/app/src/main/java/dev/muse/plus engawa/app/src/main/assets/engawa/manifest-light.json engawa/app/src/main/assets/engawa/expansion/manifest-expansion.json
git checkout research/embodied-intelligence-lab
cd research/embodied-intelligence-lab
sha256sum -c SHA256SUMS.txt
bash run.sh perf
bash patch_test.sh
git diff -- MODEL_COMPARISON.csv probes.csv static.csv activity.csv isolation.csv
```

run.sh は初回に Maven Central の JSON-java、javac がなければ ECJ を取得しSHA-256を固定照合する。事前配置は .build/json.jar と .build/ecj.jar。prepare.py は PowerManager の3定数と実ソースからの抜粋を生成。実測はECJ。perfを省くと短編と静止試験のみ。CSVとJSは上書きされ、性能値のハッシュ一致は期待しない。pre_guard 系は保存した旧測定。入力はタブ区切りの場面名、活動、イベント列。イベントは ms:種別:意味候補:感情:左右:上下:許容ID をセミコロンで区切る。- は集計対象外。

任意のUI試験は chromium が PATH にあり Python の playwright が使える環境で python3 preview_test.py。ループバックで一時配信しGPU無効で検査する。手動比較は NONVERBAL_BEHAVIOR_REPORT を参照。

単体配布版 Engawa-preview.html は同じシナリオをgzipで埋め込んだオフライン版。DecompressionStream 対応ブラウザで開く。検証環境は file URL が禁止のため python3 -m http.server 8000 --bind 127.0.0.1 相当のローカル配信で再生確認した。再実験後の表示は preview.html を使用する。
