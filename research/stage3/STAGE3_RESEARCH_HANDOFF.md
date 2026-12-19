# 研究担当への公開契約 v1

Python 3.12。research/stage3 を作業場所にする。interface.py の serve(predict) で標準入力と標準出力を UTF-8 JSONL に接続する。1行が独立した問い合わせで、別行から状態を引き継がない。学習、ネットワーク、ファイル探索、ログへの入力保存は禁止。実運用では評価側が1問ごとに隔離環境をリセットする。

入力例

    {"qid":"r","text":"壁の色は？","now_ms":500,"cap_ms":400,"events":[{"id":"e","available_ms":300,"media_ms":200,"modality":"text","text":"白い壁"}]}

出力例

    {"qid":"r","answer":"白","ids":["e"]}

answer は短い文字列。保留は null と空配列。根拠は提示されたIDから最大6件。IDは参照専用。時刻はms。音画は modality が png または wav のとき text にbase64。まず python interface.py で全保留の疎通を確認する。開発例と採点は下記を参照。

提出はコード、設定、重み、依存ロック、推論コマンド、各SHA-256を一式で固定する。封印評価は独立担当が実行し集計のみ返す。封印素材・問題・正解の取得は不要。人手評価、AI代理評価、機械正誤は別集計。

## 公開版の使い方

まず [採点手順](STAGE3_SCORING_GUIDE.md) に従い、合成8件の sample から開始する。次に実画像と音声を加えた dev を構築する。元素材のキャッシュや正解ファイルはモデルに渡さない。質問とイベント以外を参照しない形で実行する。公開開発456問は方式のデバッグ専用。学習用のデータセットや封印テストとして使わない。

1. 最初に Java NarrativeMemory.context の最終提示を再生するアダプタを、研究用の別ブランチで構築する。Java検索器単体とは別に報告する。
2. Mの話数存在とJavaの視聴境界について probes.py の2反例を回帰試験に加える。意見の話者、訂正前後、削除を別々に確認する。
3. 引用なしの順序、音画不一致、速度制約下の非言語反応を優先する。感情・興味・提案の判断にユーザーの明示的拒否を優先し、停止後の旧世代の送信や再生を許さない。
4. 正式提出物は freeze.py で受領確認する。現在の公開サンプルは母集団の推定に使えない。研究側から評価者へは凍結した提出物だけを渡す。最終開封は [評価運用](STAGE3_EVALUATION_PROTOCOL.md) と独立した保存環境が必要。

資料は [独立監査](STAGE2_INDEPENDENT_AUDIT.md)、[CPU再現](STAGE2_REPRODUCTION_REPORT.md)、[失敗例](STAGE2_FAILURE_ANALYSIS.md)、[仕様](STAGE3_BENCHMARK_SPEC.md)、[データ監査](STAGE3_DATASET_AUDIT.md)、[重複・変形](STAGE3_LEAKAGE_TEST.md)、[人手比較](STAGE3_HUMAN_EVAL_GUIDE.md)、[進捗](progress.json)。
