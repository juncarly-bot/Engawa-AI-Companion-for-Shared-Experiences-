# Phase 15 実装契約

A統合済み、B推奨、C要追加検証、D不採用、E証拠不足。ADOPTION_MATRIX.csv参照。Aはコード存在を表し、既定有効を意味しない。製品への変更は本研究に含めない。

## 境界と一次データ

実装候補は dev.muse.plus 内。起点 MuseOverlay → 知覚/ユーザー入力 → PrivacyFence → 既存EventTimeline/WorldModelSession → CompanionMemory.search → RecallView → TruthMaintenanceLayer/ StanceLedger → TopicGate → SpontaneousSpeechIntegration → EmbodiedReactionScheduler または Ai.run。明示質問は自発ゲートを通さず既存の同意・予算・停止チェックを通す。制限時は説明、個人情報は送信しない。

|追加クラスと呼出箇所|入力 → 出力|永続化・例外|
|---|---|---|
|PrivacyFence.check、Rules.confidentialの前後、Store書込とAi.online直前|本文、画面領域、同意、epoch → allow/redact/drop|本文ログなし。未知・検査失敗はdrop|
|EraseCoordinator.begin/resume、Store.clearAllと起動時移行前|対象ID、epoch → barrier/ack|専用SQLite制御行。I/O失敗は送信・再移行禁止、再試行|
|SourceGraph.invalidate、CompanionMemory.deleteMemory/forgetWork/訂正|source_ids、世代 → 隔離対象集合|逆索引、循環はvisited、欠落時は派生全停止|
|RecallView.select、promptContextの検索直後|候補、owner、作品、now → 最大4件と保留理由|永続化なし。250ms既存同期上限より前に打切り、削除時は旧fallbackも禁止|
|HypothesisAdapter.apply、TruthMaintenanceLayer.ingest後|観測、反証、旧予想 → derive/retract、Revision参照|既存Claim/Justificationを正本にしIDのみ追加、矛盾時open|
|ExperiencePreference.update、StanceLedger改訂時|独立経験ID、対象、符号 → 嗜好差分|出典参照と集計のみ、同じID再処理は無効。ユーザー設定は既存AdaptiveProfile側|
|TopicGate.filter、候補作成とPendingSpeechQueue取り出し時|topic、source、拒否、発話中、作品 → allow/body/wait/drop|拒否優先、不明時は引用不可。OFF中も既存安全策は有効|
|CompanionDecision.evaluate、SpontaneousSpeechIntegration境界|上記の読取専用スナップショット、RuntimeBudget → 発話/身体/静観/保留|メモリ内。失敗時は新規候補破棄、通常経路の安全確認を継続|

## データと順序

提案SQLite v1。control(singleton PK,epoch,blocked,phase)、edge(parent_ns,parent_id,child_ns,child_id,epoch,複合PK)、child側にも逆索引、topic(owner,category,source_id,cooldown_until,rejected,last_used,epoch)、facet(owner,subject,kind,source_id,delta,epoch,複合一意)。IDはDB名付き、不変。全時刻は永続UTC ms、短い待ち時間だけ単調時計。機密本文を制御表へ複写しない。原文はStage3、出来事はEventTimeline、判断は既存台帳、個人の明示選好は既存設定のみ。作品別印象は台帳のwork鍵、短期感情はOccAppraisal（半減45分）、長期傾向はfacetの別kindで集計、関係性は既存bond、予想は既存Predictionへの参照。未同意時は追加保存なし。

制御DBとepisodic DBを跨ぐので単一トランザクションとは扱わない。先にblockedと新epochを永続commitし、全ワーカーの旧epoch結果を棄却。音声・通知・HTTPと保存予約を取消。原文・派生・移行元・キャッシュを冪等消去、各DB完了を記録、照合後にblocked解除。アプリ停止でも起動時に先に再開。世代確定不能時は読書込と送信を禁止。既送信分は回収不能。復旧前にlegacy移行を走らせない。

自発発話はReflectionTiming既存上限と話題別期限の厳しい方。理由が薄いときは目線や小さな頷きも候補。停止・対象外アプリは身体も停止。RuntimeBudgetの負荷上昇時は要約、再順位付け、深い考察の順で延期、既存描画上限を維持。身体のみならAPIを呼ばない。DeepSeekContextBridge.buildPlanは経路案に限定し、Aiの安定prefix・UsageBudget・単一実行経路を共有。根拠ID以外の生成引用は表示不可。
