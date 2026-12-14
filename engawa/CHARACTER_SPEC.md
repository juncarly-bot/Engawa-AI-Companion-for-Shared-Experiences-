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

## 個人用 WebP パック

提供された engawa-compose.zip（SHA-256 3fab0092130a42f5a5119d884866c8fca79be05e427fcb6f2f4e6911e814a68c）の EngawaAssets、EngawaAnimationLogic、EngawaMascot、EngawaAssetLoader から、パス解決、累積時間によるフレーム選択、足元を軸にした変形、視線合成を既存 View に移植。Compose ランタイムは追加しない。engawa-webp512.zip（SHA-256 c3731e8077ccc7fdff9d075f6ce0be5a2efd2ec7a3dff942a9aeefe2dd43717d）の manifest-light.json 内 sourceManifest.animations を使う。個人・非商用の試作専用。東北イタコは株式会社SSS LLCのキャラクター。提供者制作の非公式二次創作で、素材は再配布しない。

表情27、ポーズ38、レイヤー18をバックグラウンドで半解像度にデコード。互換別名20点は二重デコードしない。透過した同一キャンバスを使用し、通常時など一部の顔で瞳を合成。耳・髪は主に全身差分に含まれる。専用ポーズ中は独立した口の合成よりポーズを優先。通常の待機では既存の不規則なまばたきを使用。デバッグ情報では idle_alive を含む全16クリップを一巡できる。

音声と吹き出しの最短間隔は初期値で4分と2分。音声は許可された吹き出しの一部で、台詞・利用者の会話・集中状態を考慮する。既存の設定値は保持する。BodyMotion はこの間隔から独立して動く。推論時の感情候補に angry、scared、moved、shy、frustrated を追加。ゲームの独立行の勝敗語を RoundReaction が判定し、作品名が明示された場合に限り同じアプリと作品で連敗を数える。別アプリや作品、観察停止、20分超の結果間隔でリセット。曖昧な混在表示を勝敗として扱わない。文字が他の UI と一行に連結された場合は見逃しうる。画像や歓声だけで勝利を確定しない。

## 統合版の追加演技

Muse 提供 engawa-expression-expansion v1.0.0（SHA-256 c11c169959677a7efac8a6feb8cfef63e4f75f1af0f440f7f4118c1cf34c6ec6）。基本パックのステージ後に engawa 内で次を実行。ZIP はリポジトリの外に置く。

```sh
python3 tools/stage-expansion.py "$EXPANSION_ZIP" "$HOME/engawa-private"
./gradlew -PengawaPrivateAssets="$HOME/engawa-private" :app:testDebugUnitTest :app:lintDebug :app:assembleDebug
```

47ポーズ・9レイヤーを追加。37動作は extra/ 名前空間で分離し、既存の16動作を保持する。設定のデバッグ情報から全動作を試せる。追加定義の existing と expansion を解決し、各フェーズの時間、非割り込み指定、効果の重ね合わせを利用。人間向けの変形記述は近似的に振動・回転・伸縮・上下運動へ変換する。ループは有限で終了後に現在の生活行動へ戻る。熱いお茶など一部はプレビュー専用。楽曲の厳密なテンポ同期や全身ポーズ中の音素合成は行わない。

作品別の Appraisal による感情と強度を BodyMotion 経由で演技に反映。許可された作品文脈で連敗後の勝利、再登場への印象、疑問が解けたときの反応を選ぶ。音声と吹き出しの間隔は別々で、旧音声設定は秒に移行。素材と録音の配布条件は ../RIGHTS_AND_DISTRIBUTION.md を参照。

### 中断中の小物と斜め向き（feature/shared-life）
注目中に中断した行動の小物を残すため、cup 層は stage `watch_cup`、book 層は `watch_book` でも表示する（閉じた本・手元の湯のみの見た目は既存の層をそのまま使う）。共同鑑賞中の斜め向きは、専用の斜め向き素材（`poses/coview_left`・`poses/coview_right`）が存在する場合は `facing`（`front`・`screen`・`user`）に応じて直接切り替え、`View.setRotationY` による平面歪みを避ける。専用素材がないパックでは歪みを抑えた緩やかな傾きにフォールバックする。

### 高解像度化とアニメーション安定化（feature/visual-ui-overhaul）
- `WebpMascot` の `inSampleSize = 2`（256px 縮小デコード）を廃止し、RAM 上限付き `LruCache`（28 MB）＋非同期デコードで縁側は最大 1024px、常駐バッジは最大 512px の鮮明な表示と省メモリを両立。
- 動作切替時の急激なジャンプ・拡大縮小・呼吸との競合・枠外はみ出しを防ぐため、足元基準 `(512, 954)` での移動・回転・拡大の安全クランプとフレーム間指数減衰補間を導入。
- `layers/blink_overlay` による独立まばたき合成と発話・強表情時のまばたき調停を導入し、表情切替時の顔ズレを解消。


