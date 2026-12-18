# 認知アーキテクチャの実装監査

基準は 3887832 と b88d60d 共通の engawa/app/src/main/java/dev/muse/plus。実装済みは呼出し経路を確認できる範囲を示す。実機での品質保証は含まない。main 448f320 の MuseOverlay は Mood と LifeEngine を使い、同じ場所に AutonomyEngine、NarrativeRecall、Predictions はない。main の機能として下表を一括計上しない。

## 観測から反応まで

1. ScreenAccess の文字・下部テキスト・画面ハッシュ・VisualStats、PlaybackService 系の音量・YAMNet 候補・Silero VAD・認識文が MuseOverlay に集まる。VAD は発声区間の手掛かりで、感情の正解ではない。MuseOverlay:1209–1295 は直近10秒の認識文を許容する。急な場面転換では古い音声との誤結合を試験すべきである。
2. MuseOverlay:1596–1613 は文字と音声の conflict を先に検査し、許可時は storyLink.frame で物語記憶と予想を更新、続いて packetFor と autonomy.observe に渡す。PerceptionPacket の refine は PerceptionBackend.NOT_IMPLEMENTED という拡張点。研究モデルが稼働している根拠にはならない。PerceptionFeed は表示用履歴32件。
3. AutonomyBridge から AutonomyEngine.run:101–150 へ。知覚、観測・会話の記憶、条件付き振り返り、興味と感情の更新。163–205 で思考強度、記憶検索、興味や意見に由来する話題、モデル呼出しの可否を決める。AutonomyHost.cloudAllowed は共有設定等を確認し、DeepSeek の画像添付には別の同意が関わる。
4. AutonomyActions.select（Engine:280）と反復制御を通り、MuseOverlay.performDecision:1760以降で気分、アニメーション、発話へ反映する。PerceptionIntegration:17–56 は矛盾時の発話抑止・身振りへの置換、記憶の信頼度条件を定義する。物語更新が packetFor より先なので、後段の閾値だけで全書込みの安全を保証できない。実際の逸脱有無は要計測。
5. 物語側は NarrativeMemory と StoryGraph が作品・進行位置・人物・未解決事項を保持し、NarrativeRecall と長い履歴の検索を使う。Store:148–170 の SQLite narrative 表に保存。人格側 AutonomyMemory は生成時に1200を渡す別経路。Store の通常記憶4件、物語検索6件、人格の話題想起は相互に代替できない。MuseOverlay:1940–2110 にも文脈挿入、note 反映、予想登録経路がある。各モードを分けてログ化する。

## 能力別の境界

|能力|判定|コード上の証拠と限界|
|---|---|---|
|未知ゲームの状況理解|部分実装|AutonomyPerception の cue、Cognition と画面変化、ゲームのラウンド判定。未知ルールを学ぶ能力は研究段階|
|物体・人物の画面追跡|未実装（汎用の連続ID追跡）|ハッシュ、人物名や別名はある。遮蔽後の同一物体を座標とIDで結ぶ経路は確認できない|
|因果理解|研究段階|出来事とリンクを保持できる。時間的隣接から原因を区別する反事実評価はない|
|ユーザーの目的・意図|部分実装|会話、興味、未解決の話題が候補に影響する。人格の activeGoals をユーザーの操作目的と同一視しない|
|映像と音声の統合|部分実装|packet、矛盾抑止、字幕と音響候補。同期した話者と物体への帰属は未検証|
|長時間文脈|実装済み（保存・再検索）|NarrativeMemory:183,519–522、Store、Diary。容量制限と再起動をまたぐ根拠保持率は未測定|
|伏線の記憶と回収|部分実装|NarrativeMemory:387以降の未解決項目と語彙一致による解決。暗示の意味的対応は不明|
|予想の修正・答え合わせ|実装済み（明示的な予想）|NarrativeMemory:274–324 の observe、expire、round、revises、証拠と感情。曖昧な結末での校正は不明|
|感情の継続性|実装済み（セッション内状態）|AutonomyEmotion.update、振り返りと発話後の変化、Mood への変換。長期の一貫性は要評価|
|共同体験から自発想起|部分実装|再会、memory.retrieve、topicGen、takeResume が候補を作る。無誘導で適切に話した割合は不明|
|発話・非言語の時機|実装済み（行動選択）|短い反応、吹き出し、身振り、沈黙と反復制御。研究の未来字幕スケジューラは別物|

7b798e6 と 3887832 で物語・予想関連の中核Javaを比較し、既存の記憶機能を確認した。3058970 の模擬ゲーム蒸留、b88d60d の Python P1、P6 は研究段階。engawa/PHASE7_VERIFICATION_REPORT.md の Android 15・61分の記録は既存構成の資料で、今回の候補を搭載した物理端末での連続測定には使えない。
