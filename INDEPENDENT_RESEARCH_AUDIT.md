# Engawa 第一次研究 独立監査意見

**第二次研究への移行を推奨する。Androidへの優越性、未知作品での性能、常時稼働への採用判断は保留する。** 最大の問題は比較の出発点にある。seed 42 の上位10件に正解が入る割合は、B0 に作品と進行位置の制約を足すだけで 355/464 から 413/464 に上がった。保存された統合版 P1 は 429/464。差74件のうち58件がこの操作だけで縮まる。残る16件をモデル固有の効果とは識別できない。

## 監査境界

Git の各先端を固定。起点 b88d60d236e7fd860a1dcf4aadbba1b3400243d6。変更は本監査の文書だけ。

|ブランチ|先端|照合した対象|
|---|---|---|
|main|448f320|旧 MuseOverlay、Mood、LifeEngine と別置き autonomous-engine|
|feature/phase8-memory|7b798e6|NarrativeMemory、Predictions、検索と永続化|
|research/perception-lab|3058970|engawa ツリーが 7b798e6 と同一。知覚データ生成、蒸留、保存値|
|feature/perception-integration|3887832|観測統合、停止制御、実行経路|
|research/continuous-cognition-lab|b88d60d|engawa が 3887832 と同一。research/perception-lab が 3058970 と同一。今回の研究コード、ラベル、結果|

## 信用の境界

* **信用できる**　固定された合成問題での B0 と単純 BM25 の順位差、同一映画の保存イベントに対する動作列、教師の反応有無を近似する線形分類器の行分割成績。いずれも条件付きの回帰試験として利用可能。
* **信用できない解釈**　「現行Androidより19ポイント改善」「未来情報の影響ゼロ」「割込みゼロ」「伏線を理解した」「教師一致率がユーザー満足度を表す」。比較入力、採点単位、未来参照のいずれかが結論を支えない。数値の捏造を示す所見ではない。
* **追加検証が必要**　独立作品での音画統合、未知人物の再同定、言い換え、実時間での予想訂正、削除後の派生記憶、長期の自発想起、発熱・電力・ネット断。グラフと密ベクトルは外した構成も候補に残す。

## 独立再実行

Linux CPU、Python 3.12、scikit-learn 1.8.0。研究ディレクトリを別に複製し既存結果を保全。OPENBLAS_NUM_THREADS と OMP_NUM_THREADS は各1。初回の hash seed は環境既定。次のコマンドは複製内で実行する。

~~~bash
python scripts/run_memory_eval.py --seeds 42,101,202,303,404
python scripts/run_forgetting_eval.py
python scripts/run_distill_eval.py
# 別途 research/perception-lab で
python -m pytest -q tests
~~~

|対象|保存値 → CPU再測定|判断|
|---|---|---|
|統制 Hit@10 平均|B0 .73762 → .73762、C2 .86027 → .86027、P1_no_dense .83445 → .83231|11構成×5 seed。埋め込みなしの integrated 行を完全版と混同しない|
|忘却 Hit@10|非圧縮 .8358 → .8366、30日再測定 .5400、90日 .5033|経過時間を模擬。日常使用の追跡ではない|
|反応 macro F1|ロジスティック .791781 → .791781|GBDT は不一致、再測定 .784871。速度・サイズも環境依存|
|知覚単体|5件合格|Python 内の期待値検査。Javaとの同時比較はない|
|実素材の top10 順序完全一致|B0 517/517、P1_no_dense 512/517|保存済み suite を直接読込。詳細は妥当性報告|
|行動|139イベントから両方式の全 action 配列一致|配布元字幕は HTTP 403。保存イベントから再開|

results/SHA256SUMS.txt は15件中4件がそのまま一致し11件は LF を CRLF に戻すと一致した。原データの真正性までは保証しない。run_memory_eval.py:269,306 は all_detail を構築しても JSON に書かない。統制の保存値は seed 別集計まで。実素材には details がある。再現手順の記述と区別する。

sentence-transformers 未導入で ruri 本体の再推論は未実施。GPU教師、実機、規模別速度の追試、有料API利用は行っていない。保存された完全版には再集計とコード監査を適用した。第二次研究でロックファイル、モデル revision、全問の候補順位とタイムスタンプを保存する。

## 引継ぎ

[比較の検証と再実験コード](BENCHMARK_VALIDITY_REPORT.md) → [Androidの経路](COGNITIVE_ARCHITECTURE_REVIEW.md) → [第二次研究の実施仕様](RESEARCH_STAGE2_SPEC.md) → [移植判断](ANDROID_INTEGRATION_PRIORITIES.md)。最初の判断点は同一入力で現行Javaを上回るか。独立テストを開く前に決める。
