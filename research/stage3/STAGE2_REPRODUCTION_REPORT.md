# CPU再現記録

固定版33580f3を原本と実行コピーに分離した。実行環境は Linux、OpenJDK 21.0.13、ECJ 3.38（Java 17対象）、org.json 20240303、Python 3.12.14、NumPy 2.3.5、SciPy 1.17.0、scikit-learn 1.8.0、torch 2.7.1+cpu、sentence-transformers 5.1.2、transformers 4.57.3、tokenizers 0.22.1。元のWindows環境と異なる。結果は速度の比較には用いない。

|項目|保存値|独立確認|
|---|---:|---|
|Java FULL|86.4%|86.4072%、上位列2993/2993一致|
|M_v1_lex|88.6%|88.5779%、2933/2993一致|
|M_v1_dense|96.8%|96.7694%、2933/2993一致|
|P1_v2_no_decay_dense|98.0%|98.0249%、2993/2993一致|
|6作品Java|60.8%|作品等重み60.8%、問等重み161/272、上位列272/272一致|
|6作品M_v1_lex|85.3%|作品等重み85.3%、問等重み230/272、上位列272/272一致|
|独立M_v1_dense|保存JSONに行なし|追加CPU計測で作品等重み86.0%、問等重み85.3%|
|統制順序|88.8%|Mは533/600、Javaは256/600。先頭候補のみ|
|独立言い換え順序|33.3%|Mは7/21、Javaは4/21|
|教師キャプション|26.7%|保存GPU出力をCPU再索引して4/15。手付けでは9/15|
|視覚QA|30/30|保存した予測記号の再採点で30/30。規則だけでも同点|
|線形蒸留のソース除外|.235–.455|保存集計とラベル分布を確認。学習を伴う再実行はしていない|
|遅延＋欠落時割込み|41.7%|保存行で再計算できる。hash seed 0のCPU再実行は21.7%、0–9では5.0–50.0%|
|記憶圧縮|90日詳細53.03%|CPUで results/stage2_memory_retention.json 完全一致|

### 分母と統計

run_stage2_controlled.py:86–154 は正解IDが10件中どれかにあれば1。全2993問から順序600・正解なし70を分離した2323問についてseed平均。回答文の正答率ではない。開発2 seedを除き残り3つの平均はJava .851302、M辞書 .870887、M密 .967051、P1密 .980769。残りの質問文1381種類のうち244種類が開発側にもある。

run_stage2_independent.py:35–100 は通常問で最大6件2400バイトに全正解が入り指定誤答がないこと、順序は生順位の先頭。Java→M の作品差はレース+.245、遺跡+.239、料理+.356、カフェ+.289、数学+.340、FLEURS 0。平均+.24488、保存1万回95%区間[.13747,.32102]、6^6通りの復元抽出を全列挙した等尾区間[.13897,.32252]。差ゼロを除く5対が全部正、両側符号検定p=.0625。6種類からの復元抽出では未知の母集団を補えない。試行を増やしても作品数は増えない。

### 凍結記録

results/PRE_GPU_FREEZE.json と作業対象を改行補正して比較すると元の視覚QA・extra_intervalsのみ一致、records・queries・answers・MANIFESTは不一致。FREEZE_AMENDMENT.json のFLEURS訂正後のMANIFESTハッシュ、そこにある4ファイル、選択肢回転後QAはCRLFで一致した。元の凍結と改訂の両方を記録する。prepare_gpu_trial.py は teacher_outputs_existed_at_freeze を定数Falseで書く。ファイル照合だけでは事前登録時刻と独立性は認証できない。

### 再実行

このブランチの research/stage3 で実行。git fetch origin research/continuous-cognition-stage2 で対象コミットを参照可能にする。Python 3.12の独立環境、Java 21、bash、curl、tar、sha256sum が必要。ダウンロード先は公開配布元だけ。研究モデルを訓練しない。

~~~bash
python -m pip install numpy==2.3.5 scipy==1.17.0 scikit-learn==1.8.0 Pillow==13.0.0
bash reproduce.sh
# 密ベクトルも測定する場合
python -m pip install torch==2.7.1+cpu --index-url https://download.pytorch.org/whl/cpu
python -m pip install sentence-transformers==5.1.2 transformers==4.57.3 tokenizers==0.22.1 sentencepiece protobuf huggingface-hub==0.36.0
export RURI="$(mktemp -d)/ruri-v3-30m"
mkdir -p "$RURI/1_Pooling"
for f in model.safetensors modules.json config.json tokenizer.json tokenizer.model tokenizer_config.json special_tokens_map.json config_sentence_transformers.json 1_Pooling/config.json; do
  curl -fLsS "https://huggingface.co/cl-nagoya/ruri-v3-30m/resolve/24899e5de370b56d179604a007c0d727bf144504/$f" -o "$RURI/$f" || exit 1
done
bash reproduce.sh
~~~

RURI は絶対パスで名前に ruri を含める。比較用ラッパーの日本語検索prefix分岐に必要。重みのSHA-256は reproduce.sh で検証。dense.py は同じエンコーダで問い合わせをまとめて事前計算し、各検索にはその問い合わせだけを渡す。速度・オンライン性の証拠にはしない。audit.py は統制予測にseed列がないため保存ブロック順を使い問IDの整列を検証する。冒頭のFAILは旧凍結との比較で、最後のamended行が改訂照合。

GPUの新規推論には固定のQwen重み・処理系・許可された計算資源が必要。蒸留再採点にはfoldごとの予測列または学習許可が必要。全件fitの保存係数による訓練集合スコアは代用しない。Android呼出し比較には実際の WorkRef、認識遅延、端末内DB、最終提示ログが必要。今回はいずれも未実施。
