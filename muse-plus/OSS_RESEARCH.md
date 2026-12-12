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
