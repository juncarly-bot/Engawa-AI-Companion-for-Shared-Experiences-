# OSS 基盤の調査と統合（実験ブランチ）

対象は Android 15 / arm64、端末単体の常駐、インポートした PNG、DeepSeek、既存の許可・停止・記憶管理です。以下のリビジョンを実際に取得して比較しました。2026-12-11 時点のスナップショットで、各プロジェクトの名称や画像を本アプリの公式素材として使用していません。

| プロジェクト | 確認したコミット | ライセンスと適合性 |
|---|---|---|
| [Miru](https://github.com/kiyotakali/Miru) | `cbea20b436a255e3cd26d952aaf952c003990b65` | Apache-2.0。注意・気分・記憶・画面認識、Android 単体バックエンドを持つ。Android 全体は Chaquopy、Flask、Capacitor、NDK と、公開ソースに含まれない別ライセンスの Live2D Cubism とモデルが必要。 |
| [Droy](https://github.com/moonoops/Droy) | `3ce414a863b55c4c2aa1b26d76e7145acc0e6500` | AGPL-3.0-only。Android 単体のチャット・ペット・記憶がある。コードや素材は今回コピーしていない。取り込む場合は対応ソース提供等を含め AGPL の条件を適用する必要がある。 |
| [N.E.K.O](https://github.com/Project-N-E-K-O/N.E.K.O) | `cd1e0a4cc8eaa72708f15ee1cdb1255364cd9fe9` | Apache-2.0、第三者コンポーネントは別条件。共同鑑賞とゲーム視覚を持つが、確認した構成は複数 Python サービスとウェブフロントエンドを前提とする。確認した共同鑑賞記録の削除制約も本アプリの要件と異なる。コード・素材は未採用。 |
| [mochi-llm-pet](https://github.com/NatBrian/mochi-llm-pet) | `708ecb8cf5106a3740aa80a7658d3c3fa4f81ec7` | Windows / PyQt 中心。確認したリポジトリには再利用許諾を明記した LICENSE が見当たらず、コード・素材は未採用。 |
| [xiaokeai](https://github.com/liupig/xiaokeai) | `59a9a5f87a228f58aab27ee3eb81436def724f3a` | コードは Apache-2.0、NOTICE と第三者素材の条件あり。時系列モジュールを Java に移植。デスクトップ向け MiniCPM 動画処理・素材は含めていない。 |

## 基盤の選択

Miru をそのままフォークすると成熟した Python バックエンドを保持できますが、Android ビルドには配布されていない Cubism Core / Framework / サンプルモデルとその別利用条件が必要です。既存の PNG 取込、Android の画面保護・明示的許可、DeepSeek 設定、記憶の編集削除と既存 APK 互換を別途移行する必要もあります。Miru Android の公開設定には広い WebView navigation と mixed content の許可もあるため、同じ設定を Muse+ に導入していません。

本実験では既存 Muse+ をホストに、Miru と xiaokeai の独立した処理を移植する方を採用しました。これは **Miru 全体を内蔵したものではありません**。Miru の Flask・AttentionEngine の LLM ループ・記憶システム全体、および xiaokeai の動画・音声認識は未統合です。引き続き本来のシステムとの統合・端末検証が必要です。

## 実際に統合したコード

- `MiruEmotionDynamics.java`：Miru `miru_emotion.py` の valence / arousal の慣性（新0.6・旧0.4）と時間減衰（1時間あたり0.9、6分未満は保留）を移植。既存の8軸気分は維持し、値域確認・端末内保存・既存表情へ接続。DeepSeek が返す数値は検証済みで採用された反応に限り使用する。
- `MiruAttentionSignals.java`：Miru `attention_engine.py` のスクリーン信号の重要度分類、10分間の同一信号統合、最大160件・1時間の制限を移植。Muse 側の軽量な画面変化から暫定重要度を設定し、内容ではなくハッシュと件数のみメモリ内で保持。Miru の完全な判断・配送キューや LLM ループではない。
- `MediaTimeline.java`：xiaokeai `companion/backend/app/modules/glance/media_timeline.py` のソース切替、世代、重複、期限切れ、取得時刻順を移植。Android の観察間隔に合わせ最大5件・10分に変更し、取得した画面文字のみを使用。字幕・音声を取得したことにはしない。

Apache 2.0 のライセンス本文と xiaokeai の NOTICE は APK の `assets/notices/` に含みます。Miru / xiaokeai のキャラクター画像、3D モデル、音声、音楽や Live2D 部品は含みません。東北イタコ素材はユーザーが権利を確認して ZIP インポートする方式のままです。

## 検証と制限

- 取得した Miru upstream の pytest：注意信号の対象3件と感情エンジン9件が成功。これらはホスト上の upstream テストです。
- xiaokeai upstream の時系列クラスを実行し、重複・ソース切替・切断の3条件を確認。upstream 全体の pytest は `sqlmodel` がなく実行できていません。
- Muse+ 側は移植処理の単体テスト、lint、debug APK ビルドを実行。端末上の統合、DeepSeek 実 API、実ゲーム・動画の精度と Motorola 実機の性能は別途検証が必要です。
- Miru の独立 Android ビルドは wrapper の配布先の名前解決に失敗後、キャッシュ済み Gradle とプロキシで再試行しました。NDK 等の導入までは進みましたが、Chaquopy 向け Pillow の配布元が HTTP 403 となり依存取得で失敗しました。さらに上記 Live2D 部品も不足しています。成功したと扱っていません。

## AIRI の蒸留と採否

[moeru-ai/airi](https://github.com/moeru-ai/airi/tree/5d6f9a0c65c7afc520624bd0dc3eb1aba8bc9308) のツリー、package.json と下記のソース・テストを取得して調査した。全行の基準は同じ SHA 5d6f9a0c65c7afc520624bd0dc3eb1aba8bc9308、MIT、Copyright (c) 2024-PRESENT Neko Ayaka。ライセンス全文は APK 内 notices/AIRI-MIT.txt。AIRI のテストは読解のみで、実行したのは Engawa のテスト。表の MC は integrations/minecraft/src/cognitive/。

| AIRI のファイル | 読み取った処理 | Engawa での扱いと検証 |
|---|---|---|
| MC perception/rules/temporal-detector.ts、matcher.ts | slot を進めて期限切れの数を合計から引き、新しい一致を足して閾値を検査。条件一致は別関数 | sliding の計数部分を Cognition.Window に Java 移植。20ms の既定値から1秒×6区間、単一スレッド、固定長配列へ。tumbling と汎用条件 DSL は不採用。CognitionTest の burstAndDecay、threeHours |
| MC event-bus.ts、event-bus.test.ts | event id と伝播する traceId、子の parentId、発生源、型、時刻を分離 | 設計参考。Cognition.Event の session、id、parent、source と近接判定。ContextEngine の SceneEvent で本判断。AsyncLocalStorage、購読ワイルドカード、外部ソケットは不要。corroboration と audioInPolicy |
| MC conscious/brain.ts、brain.test.ts、context-view.ts | conscious:signal:* 購読。airi_context は履歴の更新で終了。他は知覚キューへ。行動完了やエラー、何もしない選択、優先処理を別管理。自己と環境の要約を分離 | 設計参考。rememberFrame は認識だけでも呼べる。dispatchGate を通過しない変化で負荷の重い判断を開始しない。人格・気分と観測/推測は別々に供給。CompanionScenarioTest、BodyMotionTest |
| MC conscious/history-query.ts、packages/stage-ui/src/stores/chat/context-store.ts と context-store.test.ts | 会話の部分一致検索、件数制限、出典別の登録・置換と UI 同期 | 設計参考。既存 MediaTimeline、ViewingSession、SQLite、MemoryRank の検索・承認方式を維持。Vue/Pinia 依存や会話全文の再投入は不採用。CompanionTest と StoreTest |
| integrations/telegram-bot/src/bots/telegram/agent/attention-handler.ts | 明示的な呼び掛け、応答率上下限、時間減衰、チャット別クールダウン | 設計参考。既存の明示評価、Miru 注意、発話上限を継続。無反応を拒絶扱いする学習は導入しない。短い動作は別時計。activityAndPacing |
| MC action/task-executor.ts、packages/stage-ui/src/libs/audio/vad.ts | アクション登録と実行、音声区間の入口と出口の閾値、無音、余白、バッファ上限 | 実装の比較のみ。ゲーム操作、動的コード実行、重複録音は対象外。PCM の分割は PhraseBuffer と SoundWindow で継続。雑音下の会話誤りを計測後に専用 VAD を再検討 |

AIRI を Android に丸ごと組み込む検証はしていない。Node、Electron、Mineflayer、AIRI の学習済みモデル、人格や素材の追加なし。追加する行動の種類が増えて優先制御の競合が計測されたら、登録式の実行管理だけを再検討する。

## Google 技術の選定

- [ML Kit OCR v2](https://developers.google.com/ml-kit/vision/text-recognition/v2/android) の日本語・中国語クライアントを共用。下部40%の行を字幕候補とする。文字の位置は場面理解の補助で、OS の保護画面で代替取得しない。
- [Audio Classifier](https://developers.google.com/edge/mediapipe/solutions/audio/audio_classifier) と [サンプル](https://github.com/google-ai-edge/mediapipe-samples/tree/509b4f1db2cbe4d57c33407dcd77ab1809b8326c/examples/audio_classifier/android) は参考先。既存 AudioPlaybackCapture の PCM に直接 Interpreter を接続。分類IDは [YAMNet](https://www.tensorflow.org/hub/tutorials/yamnet) の取得済みモデル内リストと照合。イベント候補の評価は AUDIO_EVALUATION.md。
- [LiteRT-LM Kotlin API](https://github.com/google-ai-edge/LiteRT-LM/blob/19cc8851971e776afb3ac6fb100b90b14f081167/docs/api/kotlin/getting_started.md) の EngineConfig、Engine.initialize、Conversation、CPU/GPU/NPU の要件を確認。[Gallery](https://github.com/google-ai-edge/gallery/tree/ec4f562d81d586a415494a9da2aa770b6899df39) は参考先のみ。GPU はネイティブライブラリの宣言、NPU は機種対応ランタイムの確認が必要。Dimensity 8020 の動作を仮定しない。ホスト比較では標準切替の根拠を得られず、Android への第二の LLM ランタイム追加を保留。実験は独立プロセスの逐次実行で終了時に解放。
