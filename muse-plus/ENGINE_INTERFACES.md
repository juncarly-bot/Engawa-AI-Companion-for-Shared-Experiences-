# エンジンの接続

| 入力と出力 | 実装 |
|---|---|
| 許可されたアプリのウィンドウ → 取得時刻・画像ハッシュ・文字・任意の画像 | ScreenAccess.Frame |
| 画面文字と時刻 → 同一アプリの有効な最近の文脈 | MediaTimeline |
| 画面文脈と記憶 → 検証済みの反応・活動分類 | Ai.Request、ObservationDecision |
| 出来事と日時 → 持続気分と短期表情 | Mood、MiruEmotionDynamics |
| 時刻、気分、活動、人格 → 行動と進行段階 | LifeEngine.Context、Action、Phase |
| 反応・生活行動・素材 → 常駐描画 | MuseOverlay、AnimationSpec、CharacterPack、Voice |
| 確認済みの記憶候補 → 保存・検索・編集・削除 | Store、ContextData |

LifeEngine はネットワークと Android UI に依存しません。CharacterProfile の嗜好を使い、気分と記憶の保存は Android 側が担当します。

## キャラクター側の接続契約

LifeEngine.stage() は現在の動作を素材パックのキーとして返します。保存用の文字列は LifeEngine が生成・復元し、Android 側が保存します。CharacterProfile は設定と Store.rows の承認済み共同体験から読み取ります。共同鑑賞からは既存の検証済み感情と活動分類を受け取り、認識処理や記憶の書き込みは各担当に委ねます。

### 音声と反応の拡張
ChatPanel は SpeechOutput.speak(text, offline, finished) と stop() を使用。実装は端末内限定指定を守り、発話受付に失敗した場合は false を返す。常駐側が Android Voice の開始・終了通知と解放を管理する。観察 JSON の emotion に任意値 funny を追加。従来と同じ確信度判定を通し、未定義値は無反応とする。
