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

## 旧版 23a88bc

PlaybackService が共有許可と AudioRecord を所有し、停止・対象変更で世代を更新します。SoundWindow.Cue は1秒の信号特徴、PlaybackWords は任意の端末内認識です。MuseOverlay.sound / words に生 PCM は渡しません。MediaTimeline.cue / sounds は音響情報、point / journey は経緯を扱います。reset・cut・別アプリの bind で破棄します。従来の Ai.Request、SQLite、共同体験候補の保存操作、SpeechOutput の契約は変更しません。

Voice の onRangeStart は対応 TTS が返した文字範囲を口の開きに使用します。未対応時は時間ベースです。音素解析や振幅の計測ではありません。日本語音声はユーザー端末の TTS を利用します。

## 再生音と発話の分離

- PlaybackService → PhraseBuffer → PlaybackWords → OfflineRecognizer。スレッドを1本に限定し、停止後の応答は世代と許可を再確認。認識器は一時停止時に解放します。SoundWindow は音量変化と既知タグを扱います。
- MediaTimeline は取得時刻を管理し、ViewingSession はユーザー指定の作品と場面要約を扱います。Store.related はタイトルなしの共同体験を自動補完しません。DBスキーマは変更していません。
- SpeechTiming が待つ・吹き出し・発声を選びます。前回の発言間隔、評価、重複判定は MuseOverlay 側で先に適用します。自動発声を手動の読み上げと区別して停止します。
- SpeechOutput の既存契約を維持し Voice が Android TTS または ItakoVoice に委譲。Prosody は既に生成された表現から話速、抑揚、音量、間を調整します。独立した笑い声や呼吸音の素材はありません。TTS は文字範囲またはタイマー、VOICEVOX は再生バッファの振幅から口の開きを近似します。効果には素材パックの口差分が必要です。
