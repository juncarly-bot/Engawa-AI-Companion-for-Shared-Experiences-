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

## feature/shared-audio

PlaybackService が共有許可と AudioRecord を所有し、停止・対象変更で世代を更新します。SoundWindow.Cue は1秒の信号特徴、PlaybackWords は任意の端末内認識です。MuseOverlay.sound / words に生 PCM は渡しません。MediaTimeline.cue / sounds は音響情報、point / journey は経緯を扱います。reset・cut・別アプリの bind で破棄します。従来の Ai.Request、SQLite、共同体験候補の保存操作、SpeechOutput の契約は変更しません。

Voice の onRangeStart は対応 TTS が返した文字範囲を口の開きに使用します。未対応時は時間ベースです。音素解析や振幅の計測ではありません。日本語音声はユーザー端末の TTS を利用します。
