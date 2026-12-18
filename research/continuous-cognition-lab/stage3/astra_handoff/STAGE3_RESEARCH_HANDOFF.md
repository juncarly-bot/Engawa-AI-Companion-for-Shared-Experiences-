# 研究担当への公開契約 v1

Python 3.12。research/stage3 を作業場所にする。interface.py の serve(predict) で標準入力と標準出力を UTF-8 JSONL に接続する。1行が独立した問い合わせで、別行から状態を引き継がない。学習、ネットワーク、ファイル探索、ログへの入力保存は禁止。実運用では評価側が1問ごとに隔離環境をリセットする。

入力例

    {"qid":"r","text":"壁の色は？","now_ms":500,"cap_ms":400,"events":[{"id":"e","available_ms":300,"media_ms":200,"modality":"text","text":"白い壁"}]}

出力例

    {"qid":"r","answer":"白","ids":["e"]}

answer は短い文字列。保留は null と空配列。根拠は提示されたIDから最大6件。IDは参照専用。時刻はms。音画は modality が png または wav のとき text にbase64。まず python interface.py で全保留の疎通を確認する。開発例と採点は後続コミットで追加する。

提出はコード、設定、重み、依存ロック、推論コマンド、各SHA-256を一式で固定する。封印評価は独立担当が実行し集計のみ返す。封印素材・問題・正解の取得は不要。人手評価、AI代理評価、機械正誤は別集計。
