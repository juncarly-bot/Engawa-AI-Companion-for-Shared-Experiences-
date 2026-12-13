# UI と生活システムの接続

統合ブランチで採用。縁側は tickHome と pauseHome、向きは angle と View.setRotationY を使う。予想の経緯は作品別に表示し、日記の出典は日記詳細で確認する。

## 原則

- 画面は `CompanionData` の静的メソッドだけを呼ぶ。エンジン（LifeEngine、NarrativeMemory、Predictions、Diary、LifeSupport）を直接触らない。
- 戻り値は文字列と数値だけの record。常駐が動いていればその最新の状態を、止まっていれば保存済みの状態を読む。
- メインスレッドから呼んでよい（1回あたり SQLite の読み込み数回）。AI もネットワークも呼ばない。
- 削除と訂正の連鎖（作品・記憶・会話の削除で日記の文も消える）は内部で行うので、画面側で追加の処理はいらない。

## 生活状態（縁側・常駐の共通）

| 呼び出し | 用途 |
|---|---|
| `CompanionData.tickHome(context)` → `LifeView` | 縁側が表示中に毎フレーム（目安 160 ms）呼ぶ。常駐が動いていなければ縁側が生活を進め、動いていれば読むだけ |
| `CompanionData.pauseHome(context)` | 縁側が背景に回ったとき。常駐が止まっていれば時計を止めて保存 |
| `CompanionData.life(context)` → `LifeView` | 進めずに読むだけ |

`LifeView` の項目：

| 項目 | 値 |
|---|---|
| action / label | idle・tea・read・rest・sleep・watch ／ 待機・お茶・読書・休憩・うたた寝・注目 |
| stage | 素材のフレームキー（hold、sip、read、page、bookmark、doze、watch など。LIFE_SYSTEM.md） |
| elapsed / progress / phase | 動作の経過 ms ／ 0〜1 ／ start・continue・end |
| prop | cup・book・""（中断中も手元に残る小物） |
| interrupted | 注目や会話のあとに再開する動作（"" なら無し） |
| expression | 表情キー（CharacterPack・WebpMascot と同じ） |
| mood | 気分の短い説明（Mood.label） |
| facing / angle | front・screen・user ／ 体の向きの角度（度。View.setRotationY 用。正負は画面の内容がある側） |
| reason | 判断の理由（デバッグ表示用） |

縁側と常駐は同じ LifeEngine と Mood を使う（`LifeHost`）。アプリを切り替えても、読みかけの本・飲みかけのお茶・気分はそのまま続く。

## 日記（思い出タブ）

| 呼び出し | 戻り値 |
|---|---|
| `diaryDays(context, limit)` | 新しい順の `DiaryDay` |
| `diary(context, "YYYY-MM-DD")` | 1日分、無ければ null |
| `searchDiary(context, query, limit)` | 一致した日 |
| `editDiary(context, date, body)` | 訂正（1〜4000字）。訂正した日は自動で書き直さない |
| `deleteDiary(context, date)` | その日を削除 |
| `writeToday(context)` | 今日ここまでの記録から書く。記録が無ければ null |

`DiaryDay`：date、body、edited、writtenBy（device・model・user）、written（時刻）、sources（文の元：`work:<作品>`、`entry:<記憶や会話の id>`、`pred:<予想 id>`、`life`）。

## 予想

| 呼び出し | 戻り値 |
|---|---|
| `predictions(context, workTitle または null, limit)` | 新しい順の `PredictionView` |
| `predictionHistory(context, id)` | その予想の考え直しの流れ（古い順、後の考え直しも含む） |

`PredictionView`：id、work、subject、expect、basis、confidence、status（open・hit・miss・partial・undecidable・revised）、statusLabel、position（「第2話 12:40」など）、made、settled、evidence、revises、revisedBy。考え直した古い予想は書き換えずに revised として残る。

## 生活サポート

| 呼び出し | 戻り値 |
|---|---|
| `day(context, null または "YYYY-MM-DD")` | `DaySummary`：分類別の分数（動画・ゲーム・SNS・音楽・読書・勉強・その他・不明）、勝敗、目標と達成、声かけ回数、今日は不要か、いつもより早く休めたか、段階、就寝の目安、使用状況アクセスの許可 |
| `snoozeToday(context)` | 「今日は声かけ不要」ボタン。話して伝えたのと同じ効果 |

段階（`lifeSupport` 0〜3）と就寝の目安（`bedHour` 21〜28）は従来の設定キーのまま。
