# 固定版の監査
開始時の origin/feature/phase11-research-integration は 1c91ef1 で指定版と一致。engawa/PHASE11_ANDROID_REPORT.md はコード先端を25355ecと記録。EMOTION_AND_ANIMATION_REPORT.md のPhase 9以後も継続感情と反射は実装済み。以下は engawa/app/src/main/java/dev/muse/plus のコード所見。

|領域|確認事項|統合上の扱い|
|---|---|---|
|BodyReflex、MuseOverlay:731–748|結果・音・変化・発話開始を拾い、異種450ms、同種1500ms、覗き2500msを制限。同じ勝敗画面のエッジ抑止あり。performに失敗するとgestureへ|同じ出来事を意味反応から再通知した場合に共通IDがない|
|BodyPresence、MuseOverlay:750–767|idle 7–13秒、観察1800ms、大反応4500ms、同種4200ms、肯定後30秒。最近の動作を記憶|既存候補を再利用。発話・静止・省電力を優先|
|BodyMotion:5–54|動作ごとにsin包絡、傾き、伸縮、耳、髪、反動。敗北直後350msの勝利fallback防止済み|短い加算姿勢と全身クリップを別にする|
|ViewingPosture:15–73|共同視聴800ms後に画面側20度、最大26度、会話後1500ms保持、260ms緩和、覗き900ms|画面のある側と正確な物体位置を区別|
|MascotTrack:38,75–94,141–181、Expansion|major最短160ms、非割込クリップ、パス変更時140msクロスフェード。majorが発話口形に優先する場合あり。performは拡張優先|口形を専有チャネルとして扱い競合を記録|
|WebpMascot:384–456|斜め姿勢はhasObliquePosesが必要。固定版のGit一覧にcoview_left/rightはない。瞬きは会話と非対応顔を除外。足元pivotで回転・等方ズーム。通常の一経路は72/38ms|欠けた斜め絵や関節を捏造しない。貼替を毎tickにしない|
|RuntimeBudget:27–102|FULL 38/84/160、LIGHT 66/132/250、MODERATE 100/200/333、SEVERE 132/333/500ms。節電時全400ms。回復保持60秒|60Hzは演算負荷試験のみ。描画の上限は既存側|
|Mood、MoodMath、MiruEmotionDynamics|長期10値の緩和、短期ラベル、valence/arousalの新.6旧.4と時間減衰|連続状態の供給元として扱う|
|Appraisal、EmotionContinuity|物語の対象と行為からFeeling、10軸の半減期3.5–24秒、緊張履歴と安堵、余韻あり|既存observeを利用し、再度ユーザーの感情を判定しない|
|AutonomyActions:188–290、MuseOverlay:2179,2319|発話、吹き出し、身振りにanimationHint、performDecisionからexpress。反射と別時刻に到達|根拠IDの発行は上流の責務|
|AnimationSpec|ユーザー定義16イベント、1–16フレーム、各100–2000ms、計10秒以内|内蔵の2種類のクリップ辞書と混同しない|

ASSET_LICENSE.mdには基本16＋拡張37の記載がある。実体は基本16＋拡張38の54定義。sadの重複で一意53。AutonomyPersona の2リストと一致。GitにWebP基本103、拡張56、別枠の背景5。catalog.pyが190フレーム参照と存在・時間を検査する。パスの存在検査であり画素の整合検査ではない。開始・終了には実パスを使用し推奨接続、意味、用途、避ける条件、反復制限は研究側の提案。

関連ブランチを読取参照。android-runtime-efficiency 73e3a1c のJVM代理測定と実機の分離、personality-conversation-lab 251edd1 の会話担当、dynamic-world-belief-lab 9d1a17d の証拠訂正、cognitive-intelligence-lab 6b18f76 の適応設定を入力境界にした。重みや封印データを使用しない。
