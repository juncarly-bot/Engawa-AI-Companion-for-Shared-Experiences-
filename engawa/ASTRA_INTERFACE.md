# UI（Astra）とのデータ接続：提案

状態：**PR #9（integration/veranda-shared-life、00bfac1）で Astra が実装に使用。照合結果は末尾**。UI の改修は Astra が担当し、こちらは UI を持たないデータ接続だけを用意した。名前と形は合意まで変更できる。実装は `CompanionData`（入口）と `LifeHost`（生活状態の共有）。

## 原則

- 画面は `CompanionData` の静的メソッドだけを呼ぶ。エンジン（LifeEngine、NarrativeMemory、Predictions、Diary、LifeSupport）を直接触らない。
- 戻り値は文字列と数値だけの record。常駐が動いていればその最新の状態を、止まっていれば保存済みの状態を読む。
- メインスレッドから呼んでよい（1回あたり SQLite の読み込み数回）。AI もネットワークも呼ばない。
- 削除と訂正の連鎖（作品・記憶・会話の削除で日記の文も消える）は内部で行うので、画面側で追加の処理はいらない。

## 生活状態（縁側・常駐の共通）

| 呼び出し | 用途 |
|---|---|
| `CompanionData.tickHome(context)` → `LifeView` | 縁側が表示中に毎フレーム（目安 160 ms）呼ぶ。常駐が直近1秒に生活を進めていれば読むだけ、そうでなければ（常駐なし・会話パネルを開いている・止まっている）縁側が進める。呼ばれている間、常駐は共同鑑賞の向きをとらない（facing は front） |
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

`PredictionView`：id、work、subject、expect、basis、confidence、status（open・hit・miss・partial・undecidable・revised）、statusLabel、position（「第2話 12:40」など）、made、settled、evidence、revises、revisedBy、rule。考え直した古い予想は書き換えずに revised として残る。

rule は判定の理由で、決着していなければ ""。値は「同じ出来事」「反対の出来事」「起きなかったと明示」「別の人物が同じことをした」「相手が違う」「相手側が勝った」「モデルの判定と画面が一致」「画面の文によりモデルの判定を訂正」「語の一致」（意味で読めない予想だけ）。evidence は決め手になった画面の文。

## 生活サポート

| 呼び出し | 戻り値 |
|---|---|
| `day(context, null または "YYYY-MM-DD")` | `DaySummary`（下表） |
| `snoozeToday(context)` | 「今日は声かけ不要」ボタン。話して伝えたのと同じ効果 |

`DaySummary` の項目：

| 項目 | 値 |
|---|---|
| day | "YYYY-MM-DD"（午前4時で日が変わる） |
| minutes | 分類名 → 分（動画・ゲーム・SNS・音楽・読書・勉強・その他・不明。1分未満は含まない） |
| won / lost | ゲームの勝敗表示の回数 |
| goalMinutes / goalReached | 本人が言った目標（分、無ければ 0）と達成 |
| nudges / snoozed | その日の声かけ回数／「今日は不要」 |
| earlierThanUsual | いつもより30分以上早く使い終えた夜 |
| level / bedHour | 設定の段階（0〜3）と就寝の目安（21〜28時） |
| usageAccess | 使用状況へのアクセスが許可されているか |

段階（`lifeSupport` 0〜3）と就寝の目安（`bedHour` 21〜28）は従来の設定キーのまま。どの画面から変えても、常駐は設定の変更を受けて集計の周期を組み直す（両方オフなら集計しない）。

## PR #7（feature/engawa-veranda）との結合

PR #7 の DiaryPort と Veranda はこの接続とそのまま組み合わせられる。結合時に必要なのは次の2点だけ。

1. MainActivity の縁側は、`localLife = new LifeEngine(...)` と `localMood = new Mood(this)` の代わりに `LifeHost.life(this)` と `LifeHost.mood(this)` を Veranda に渡す。常駐と同じ生活・気分になり、保存済みの `lifeState` からも復元される（今の localLife は復元されず、常駐と別の生活になる）。データ全削除では `localLife=null` の代わりに `LifeHost.reset()`。
2. `MainActivity.diarySource` には次の DiaryPort を渡す（Diary.Book と同じ削除の連鎖・訂正の保持が効く）。

```java
DiaryPort port = new DiaryPort() {
    public List<Day> days(int limit) {
        var out = new java.util.ArrayList<Day>();
        for (var d : CompanionData.diaryDays(MainActivity.this, limit)) out.add(new Day(d.date(), d.body(), d.writtenBy()));
        return out;
    }
    public boolean edit(String date, String text) { return CompanionData.editDiary(MainActivity.this, date, text); }
    public void delete(String date) { CompanionData.deleteDiary(MainActivity.this, date); }
};
```

`MuseOverlay.routine()`（PR #7）と `LifeHost.life()` は同じ engine を返すので、どちらを使ってもよい。

## Astra に確認したいこと

1. 縁側の描画周期で `tickHome` を呼ぶ形でよいか（コールバック登録の方がよければ用意する）。
2. 斜め向きは今は `angle` を View.setRotationY に使っている。縁側の構図で別の表現（左右反転、専用の素材）を使うなら facing だけ見ればよい。
3. 思い出タブで日記の文と元の記録を結びつけて表示するか（sources で可能）。
4. 予想の一覧を思い出タブに出すか、作品ごとの画面に出すか。

## PR #9 との照合（feature/judgement-and-stability）

PR #9 の 00bfac1 を、この接続と突き合わせた。呼び出しの名前と型はすべて一致し、`AstraInterfaceTest` で文書とコードの一致を毎回確かめるようにした。食い違い・注意点は次のとおり。

| 項目 | 状態 |
|---|---|
| 縁側の生活の進行 | 縁側を開くと常駐の表示が隠れる（`homeVisible`）。常駐の表情更新が止まる場合でも縁側が生活を進めるよう、`tickHome` は「常駐が直近1秒に進めたか」で判断するようにした（以前は常駐の有無だけで判断し、止まることがあった） |
| 縁側での向き | 常駐が最後に共同鑑賞していた向き（20度）が縁側に残ることがあった。縁側の表示中は常駐が共同鑑賞の向きをとらないようにした |
| `PredictionView.rule` | 追加（読み出しのみなので PR #9 のコードはそのまま動く） |
| `DaySummary` | 項目名を文書に追記（内容は変更なし） |
| `LifeHost.owns` | PR #9 が追加。こちらでは追加していない（マージ時の重複を避けるため） |
| 予想の一覧の作品指定 | `predictions(context, g.title, …)` は作品キー（`StoryGraph.normalize(title)`）で照合しており、PR #9 の呼び方で正しく絞り込める |

