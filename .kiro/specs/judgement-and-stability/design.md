# 設計：判定の精度と安定性

- 答え合わせ：`PredictionJudge`（Android・AI に依存しない）。設計と評価は `engawa/PREDICTION_JUDGE.md`。`Predictions.observe` は、予想が32種類の出来事のどれかなら意味で、そうでなければ語の規則で判定する（語の規則は台詞と未遂の文を使わない）。観察1回につき画面の文を一度だけ枠に読み替え、未決の予想すべてで使う。
- AI の判定：`check` に `evidence`（決め手の文）を求める。端末は、その文が今の画面にあり人物を含むときだけ読み、端末の規則で判定し直す。
- 予想の受け付け：疑問（「どう〜か」）、自分の台詞の言い直し、意味の上ですでに起きたことの言い直しを退ける。
- 評価：`tools/eval/PredictionEval.java` と `tools/eval/predictions/*.json`。CI は `[prediction-eval]` で 4B と 2B を実行する。
- 単体テスト：CharacterPack のビットマップキャッシュを内部クラスに分け、マニフェストの検証が Android 実行環境を要しないようにした。
- 定期処理：`MuseOverlay.dailyInterval`（3分／6分／30分／停止）。設定は SharedPreferences の変更通知で即時に反映する。
- 日記の連鎖削除：`Diary.Book.candidates` が元の参照や作品名を含む行だけを解析する。
- Astra：`LifeHost.overlayTicked` と `homeVisible` で、縁側と常駐のどちらが生活を進めるかを決める。`AstraInterfaceTest` で ASTRA_INTERFACE.md とコードを照合する。
