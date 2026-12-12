# キャラクター

初期人格は東北イタコ風の落ち着いた、知的で茶目っ気のある会話相手です。一人称は「わたくし」で、お茶、読書、音楽、科学、歴史、哲学を好みます。人格、口調と生活行動の嗜好は CharacterProfile にあり、名前と会話設定は設定画面で編集できます。

制作済みの画像は揃えたキャンバスの透過 PNG として ZIP に入れます。従来の expressions に加え、`relaxed`、`tea`、`read` を利用できます。生活用の animations イベントは `tea`、`read`、`rest`、`sleep` です。素材がなければ組み込みの表情文字で動作します。

任意の `layers` に `blink`、`talk_small`、`talk_large` の PNG を指定すると、選択中の表情に目と口を重ねられます。レイヤーは表情と同じ幅・高さの透過キャンバスで作り、変更箇所を既存の目や口に重ねてください。通常の目は blink の表示中に隠れます。

タップは会話、ダブルタップは短い反応、ドラッグは位置変更です。左右に短く往復するとなでる反応が起き、キャラクターは元の表示位置に戻ります。長押しメニューから、なでる、左右の端への移動、常駐停止を選べます。

## 分割素材を作る

ZIP 直下に以下の manifest.json と、参照した PNG を置きます。すべて同じ寸法で足元と顔の中心を揃えます。使わない部品はキーごと省略できます。

```json
{
  "expressions":{"idle":"neutral.png","happy":"smile.png","sad":"sad.png"},
  "layers":{
    "body":"body.png","face":"face.png","eyes":"eyes.png","blink":"closed.png",
    "hair":"hair.png","ears":"ears.png","hands":"hands.png","cup":"cup.png",
    "book":"book.png","accessory":"ribbon.png",
    "talk_small":"small.png","talk_large":"large.png"
  }
}
```

奥から身体、表情、顔、目、髪、耳、本または湯のみ、手、小物、まぶた、口の順です。表情は身体に重ねる差分とし、顔には表情を覆う塗りを入れないでください。目は左右に移動するため、余白を残します。通常の口を描く場合は発話差分で隠れるようにします。全身 PNG だけを使う従来方式では layers を省略します。

MovingLayer は視線、髪と耳の揺れ、悲しいときの耳の傾き、手と湯のみの上下、本の傾きを合成します。ページやしおり自体の絵は read のアニメーションで補います。animations は定義済みイベントに対する表情列で、funny も指定できます。実行コードや新しい行動規則は読み込みません。

「キャラクターの詳細」で話し方、興味、嗜好、動き、読み上げ音量を調整します。長押しで一時非表示にできます。口パクは Android TTS の開始・終了とタイマーによる近似です。日本語の端末内音声を優先し、声質は端末のエンジンに依存します。専用音声モデルや再配布条件未確認の東北イタコ画像は同梱しません。素材未導入時は表情文字と全体の動きのみ確認できます。

## Muse 素材受け渡し契約（統合認知版）

動作指示は BodyMotion.Cue。event は意味、previous は直近15秒内に採用した動作、start は elapsedRealtime、duration はミリ秒、intensity と arousal は 0〜1、reflex は軽い身振りを表す。観測の確信度とキャラクターの興奮度は別々に扱う。強く喜んでも観測事実の確信度は増えない。

- 既存 ZIP の manifest.json の expressions と layers はそのまま利用できる。全 PNG のキャンバス、足元、顔と関節の座標をそろえる。透過 PNG の body、face、eyes、hair、ears、hands、cup、book、accessory、blink、talk_small、talk_large に対応。まばたき中は目を置き換える。口は別トラック。顔や背景を二重に焼き込まない。
- animations の追加キーは glance（視線）、nod（相づち）、music（揺れ）、loss（悔しさ）、celebrate（強い喜び）、focus（予約）。既存の win、pet、funny、surprise、sad、interesting、sleep、tea、read、rest も有効。各シーケンスは1〜16フレーム、登録済み表情だけを参照する。例は既存の manifest に統合する。
- 動作の意味が同じなら素材差し替えだけで対応できる。新しい動詞には AnimationSpec の許可リストと動作の割当が必要。素材からコードは実行しない。今回の配布に新規のキャラクター画像・音声は含めない。

```json
{
  "expressions":{"idle":"idle.png","happy":"happy.png","think":"think.png"},
  "animations":{
    "glance":[{"expression":"think","ms":380},{"expression":"idle","ms":240}],
    "celebrate":[{"expression":"happy","ms":620},{"expression":"idle","ms":220}]
  }
}
```

### 動作の重ね方と確認

GestureAnimation は足元寄りを原点に回転、左右の移動、跳躍、伸縮を描画時に合成する。MovingLayer は視線、耳、髪を部位別に動かす。呼吸と gdx-ai の stage は進行を続ける。独立レイヤーがなければ全体の動作と既存の表情差分のみ。別ウィンドウを追加しない。既存の休息時移動は維持。歩行の新規実装、拍ごとの正確な同期、完成素材での当たり判定や見栄えは今後の確認項目。

「設定」→「キャラクターの詳細」で「小さな身振りの頻度」「身体の動きの大きさ」「感情表現の強さ」を調整。頻度0で軽い身振りを止められる。振幅0は追加の身体変換を止め、呼吸や通常表情は維持する。デバッグのゲーム勝利、敗北、面白い場面、視線、うなずき、音楽に揺れるで素材を確認できる。常駐中に実行する。感情テストは実際に気分を更新するので比較時は初期状態をそろえる。
