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

## イベント駆動の観察（feature/companion-intelligence）

| 入力と出力 | 実装 |
|---|---|
| フレーム・再生音・認識結果の差分 → 種類・重要度・確信度・観測/推測付きの出来事 | EventDetector、SceneEvent |
| 出来事・利用者発話・活動・情報源 → 状況（新規性、割り込み状態、10分の発言回数、AI 用の要約） | ContextEngine.Situation |
| 状況・上限・過去の共同体験 → AI を呼ぶか、端末内の行動 | CompanionPolicy.gate、CallBudget |
| 検証済みの AI 提案・状況・設定 → 発話／短い反応／質問／表情／記憶／待機／何もしない | CompanionPolicy.decide |
| 判断の入力・スコア・結果・費用 → 開発者向け記録 | DecisionTrace、MuseOverlay.debugReport |
| 記憶の種類・出所・確信度・無効化 → 層の表示と想起の順位 | MemoryRank、Store.related |

上記のクラスは Android と org.json に依存せず、時刻を引数で受け取ります。MuseOverlay は SystemClock.uptimeMillis を共通の時計として渡し、UI・保存・AI 呼び出しを担当します。Ai.Request、ObservationDecision の JSON 形式、SpeechOutput、共同体験候補の確認手順は変更していません。SQLite は v2（confidence、disabled 列）です。

## 統合認知の受け渡し

- PlaybackService → YamNet.push → AcousticEvents.Hit(category,at,duration,score)。時刻は uptimeMillis、音源は許可済み再生 UID。null は分類失敗、空リストは候補なし。短時間の弱い笑い・拍手は視線のみ。分類スコアは未校正。候補を履歴やモデル用の文脈へ渡すには audioContext が必要。
- ScreenAccess.Frame.lower は OCR 失敗時 null、正常で下部行なしなら空文字。従来の5引数構築も可能。Cognition は同一アプリ・作品名の短期的な観測関連を保持し、ContextEngine は SceneEvent を集約する。両者はメインスレッド専用。前者には判断や通信の権限がない。
- CompanionPolicy.dispatchGate が AI 呼び出し直前の条件を適用。返答時に再度 snapshot を取り decide が発話と表情を裁定。表情から Mood、LifeEngine、BodyMotion、CharacterPack に渡す。生の出力から動作名やファイル名を解決しない。
- BodyMotion.choose の null は新しい動作を入れない決定。Cue.at は同じ時刻で再現可能な Pose を返す。tilt、ear、hair は度、lean、rise は dp、stretch と gaze は比率。経過時間は elapsedRealtime。音響と比較するときは別時計を混ぜない。

## 物語記憶（feature/narrative-memory）

| 入力と出力 | 実装 |
|---|---|
| 作品設定・画面の再生位置・壁時計 → 作品と物語上の位置、未観測区間 | NarrativeMemory.bind、StoryGraph.advance |
| 観察応答の story（未信頼）＋その観察の画面文字と認識文 → 検証済みの事実・出来事・疑問・伏線・印象 | StoryNote.parse、NarrativeMemory.apply、StoryGraph.assertFact |
| 問い合わせ・作品・位置 → 想起（発話はしない）と予算内の文脈 | NarrativeMemory.context、NarrativeRecall.search/budget |
| 利用者の送信文 → 利用者の感想、好みの証拠 | NarrativeMemory.userComment、Bond |
| 作品の永続化 | Store.narrative()（v3 narrative 表）、Store.like（第2段の候補） |

これらは Android に依存しない（Store を除く）。ObservationDecision の既存フィールドは変更せず、story は ObservationDecision.story(raw) で別に検証する。物語記憶が無効のときは ViewingSession の従来経路が使われる。

## 予想・日記・生活サポート（feature/daily-life）

| 入力と出力 | 実装 |
|---|---|
| 観察応答の predict / check（未信頼）→ 検証済みの予想、端末が決めた結果と感情 | Predictions.guess / checks、NarrativeMemory.predict / apply(…, checks) / observeApp / round / takeSettled |
| 予想の一覧（UI 用） | NarrativeMemory.predictions().all()（Prediction の status・expect・basis・confidence・pos・made・evidence）、summary() |
| UsageStatsManager の前面アプリ区間と画面の点灯 → 分類別の利用時間 | UsageReader.read → LifeSupport.use / screen |
| 利用時間・時刻・設定・本人の発言 → 声かけ 1 件（種類・段階・分類・分数） | LifeSupport.check、userSaid、round。Nudge は文を持たない |
| 声かけ・予想の結果・日記の材料 → 人格の言葉と表情 | PersonaLines.nudge / prediction / diary*（判断と口調を分離） |
| 日記の取得・検索・訂正・削除（UI 用） | Diary.Book.days(limit) / get(date) / search(q, limit) / edit(date, body) / delete(date) / index(limit)。Entry は date・body・items（kind・ref・line）・edited・by |
| 元の記録の削除 → 日記の文の削除 | Diary.Book.forgetSource / forgetSources / forgetEvent（Store.delete、Store.deleteWorkEntries(title, key) から自動） |
| 一日の利用状況（UI 用） | LifeSupport.minutes(day) / rounds(day) / goal(day) / goalReached(day) / summary(now)。常駐中は MuseOverlay.active.wellbeing() |

Predictions、LifeSupport、Diary、PersonaLines は Android と AI に依存せず、時刻を引数で受け取ります。保存は既存の narrative 表（"predictions"、"diary:YYYY-MM-DD"）と設定（"wellbeing"）で、DB スキーマは変更していません。日記の任意の書き直しだけが MuseOverlay.polishDiary から Ai.run を1日1回まで呼びます。

## 共同生活と UI への接続（feature/shared-life）

| 入力と出力 | 実装 |
|---|---|
| 縁側・常駐 → 同じ生活と気分 | LifeHost.life / mood / posture（1プロセスに1つ）、save、tickHome、pauseHome |
| 共同鑑賞・会話・画面の変化 → 体の向きと角度 | ViewingPosture.tick(now, Input(coViewing, talking, screenSide))、attend、facing、angle |
| 中断中の行動 → 小物・進み・再開する動作 | LifeEngine.prop / progress / interrupted |
| UI（Astra）への読み出しと操作 | CompanionData（生活・日記・予想と考え直しの履歴・一日の利用状況）。詳細は ASTRA_INTERFACE.md |
| 予想の考え直し | Predictions.Guess.revises、Prediction.revises / revisedBy、Status.REVISED、Predictions.history |
| 声かけへの返答・生活の傾向 | LifeSupport.userSaid（「あと10分」）、usualLateMinute、earlierThanUsual、snooze |

## 意味による答え合わせ（feature/judgement-and-stability）

| 入力と出力 | 実装 |
|---|---|
| 文 → 出来事の枠（人物・種類・相手・物・否定・未遂・台詞） | PredictionJudge.frames |
| 予想と観測の枠 → 的中・外れ・部分・決めない、規則、決め手の文 | PredictionJudge.judge / judgeFrames / compare |
| AI の check（result と evidence）→ 画面で確かめた結果 | PredictionJudge.grounded、Predictions.checks（値は "hit" または "hit:引用文"） |
| 判定の規則 | Prediction.rule（JSON "ru"）、CompanionData.PredictionView.rule |

## Phase 8：知覚タイミング・身体反応・共同鑑賞・研究モジュール接続

| 入力と出力 | 実装 |
| --- | --- |
| 250 ms 音声ブロック・VAD 発話の区間 → 実デコード遅延/欠落/バーストの数値 | AudioPipelineStats（REAL_DECODE / PSEUDO_LOAD を区別）、PlaybackService、PlaybackWords.Result(startMs,endMs,decodedAtMs,decodeMs) |
| 音声区間と映像観察時刻 → 最近接映像との距離・符号付きずれ | AudioVideoClock.nearestPoint / nearestSpan / distanceToSpan（uptimeMillis の単一時計） |
| 画面変化・音響カテゴリ・発話開始・感情 → 意味理解前の即時身体反応 | BodyReflex（出力は ALL_ANIMATIONS の ID と BodyMotion イベント。発話・記憶・API なし） |
| 共同鑑賞の体の向き・覗き込み・振り向き | ViewingPosture.tick / attend / peek、MuseOverlay.applyPosture → WebpMascot.setFacing（coview_left/right） |
| 動作クリップの切替・不自然な遷移の抑制 | MascotTrack.perform/trigger の最小滞在、MascotTrack.previousPath/transitionBlend → WebpMascot.draw の短いクロスフェード |
| v3 の発言判断 → 共同鑑賞向けの身体優先・反復抑制・割り込み防止・記憶利用の確認 | CoViewingDirector（AutonomyHost.step の決定後。研究版の engine/設定/パリティは変更しない） |
| 研究モジュールの接続・検証・同意ゲート | PerceptionBackend（Availability / Verification / ModuleInfo）、PerceptionBackends.apply（fail-closed）、既定は NOT_IMPLEMENTED |
| 製品性能試験の数値 | Phase7Metrics（MediaStore 経由）、CoViewingProductDeviceTest（API 回数 0・費用 0 のオフライン試験）、レポート |

- `AudioPipelineStats` の `evidence=real_decode`（SenseVoice 実デコード）と `evidence=pseudo_load`（合成遅延の並列処理試験）はレポートで混ぜません。
- `CoViewingDirector` は `Context(userReply)` のとき決定を変更しません。翻訳・言い換えではなく、身体表現で十分な発言の抑制・反復と割り込みの防止・共有記憶に基づく発言の通過だけを行います。
- 研究モジュールの契約・実機検証手順は [RESEARCH_INTEGRATION.md](RESEARCH_INTEGRATION.md) を参照。未検証の研究モデルは自動採用しません。

