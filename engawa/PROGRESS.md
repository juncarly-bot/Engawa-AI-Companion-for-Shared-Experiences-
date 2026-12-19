# 開発進捗

- 専用ブランチ `project-muse-plus` に独立した Android プロジェクトを作成。
- JDK 21 を確認。Android SDK 35 と Gradle 8.10.2 を準備中。実機は接続されておらず、Cloud に /dev/kvm はない。
- Java 17 と Android 標準 UI を採用。常駐パネルと設定画面に同じ会話コンポーネントを使用する。

- API 35 SDK、ビルドツール、チェックサム付き Gradle Wrapper を準備。
- Cloud の既定 Java は javac を含まなかったため Temurin JDK 21 を追加し、Gradle でシステムの CA ストアを使用。
- 常駐オーバーレイ、Accessibility の個別ウィンドウ撮影、同梱 ML Kit、AI クライアント、SQLite、操作確認画面を実装。
- Android Emulator の API 35 イメージを導入。KVM が使えないため TCG ソフトウェアエミュレーションで起動を試行中。

- APK 初回ビルド後、lint のネットワーク設定 XML エラーを修正。JUnit 6 件、lint、debug APK と Android テスト APK のビルドが成功。
- APK に arm64-v8a と x86_64 のネイティブ OCR ライブラリを収録。Android Keystore の API キーを登録先 URL・API 種別に紐付け。
- ソフトウェアエミュレーションで Android 15 のシステム起動を確認中。実機での確認は未実施。
- 画面候補の手動承認、クラウド送信許可を切り替えた場合の中断、観察理由の分類表示を追加。Gradle lint と単体テストを再実行。
- Android テストに初期チャット、権限不足の常駐開始、SQLite、ループバック SSE と接続失敗のケースを追加。端末での実行結果は次の記録を参照。
- 専用ブランチを公開。最初の GitHub Actions 実行では SDK セットアップ Action の段階で失敗したため、ホステッドランナーの SDK を使用し、不足時のみ公式のチェックサム固定済みコマンドラインツールを導入する方式に変更。

### ビルドと配布
- 最終のローカルビルドで JUnit 7 件（失敗 0、スキップ 0）、Android lint、debug APK、Android テスト APK が成功。APK は `apksigner verify` で検証。
- GitHub Actions の SDK 導入手順を修正後、自動ビルドと APK Artifact の生成を確認。Android 15 端末テスト用の CI ジョブも登録。
- 端末テスト用の自動チェックは、権限未許可の会話画面、SQLite の保存・検索・更新・入出力・削除、モックの静観と発言候補、オフライン SSE と接続失敗を対象とする。
- Cloud の Android 15 に APK をインストール。Google APIs イメージの初回ランナー起動はプロセス起動タイムアウトで中断されたため、AOSP イメージでも実行を試行。OCR の初期化を初回の画面取得まで遅延し、OCR が利用できない場合は画面構造を利用するよう修正。
- Android 15 AOSP でインストールして Android テストを実行。SQLite とループバック接続のテストが成功。会話 UI の初回テストではモック応答を表示できたが、テスト側が説明文の部分一致をボタンと誤認した。ボタンの取得を型と文言の完全一致に修正し、再実行。
- Android 15 AOSP エミュレーターで修正版を再実行し、3件すべて成功（会話・権限未許可時の常駐設定、AI モックとローカル SSE・接続エラー、SQLite）。
- Android 15 で、常駐ボタンを表示し、会話パネルを開いて閉じ、ボタンが再表示されることを確認。手動スモーク用のアクセシビリティ許可がテスト端末で拒否されていたため、端末側で許可を設定し、サービスの接続を確認。
- ウィンドウ撮影から OCR までの追加試験では、ソフトウェアエミュレーター上で取得がタイムアウトするケースを確認。撮影が成功し OCR の処理が遅い場合に、認可済みウィンドウの構造へ切り替える経路と、取得できない理由を保存するログを追加。
- 画面取得の再テストで、別アプリの画面本文を取得できることを Android 15 上で確認。自発観察では、アプリの切替イベントが描画完了に先行すると取得を見送る問題を確認し、実際に許可ウィンドウが表示されるまでの短い再確認を追加。
- 実機と同じ Android API 35 の AOSP エミュレーターで、別アプリの画面読み取り → 通常画面では静観 → ガウスの法則を含む画面ではモックによる自発的な質問 → 常駐停止を、通しの追加スモークテストで確認（1件成功）。
- アプリ間呼び出しの確認で、外部から起動用の Activity に音声アクションを渡せる経路を修正。常駐パネルから発行した一度限りの識別子を確認してからマイクを起動する。
- 描画待ちを追加した版（`2fd4f4f`）でも、過去の観察ログを除外して追加スモークテストを再実行。実ウィンドウ撮影と画面本文の取得、静観、自発的な発言、常駐停止の通し検証が成功。
- 配布版（`686302a`）の Android 15 テスト 4 件が成功。初期 UI と権限未許可時の動作、外部からの音声アクションの拒否、モックとローカル SSE・接続失敗、SQLite の記憶操作を検証。
- Gradle の単体テスト 7 件、lint、APK ビルドと署名検証を実行。既存 Node.js バックエンドのテストは 72 件すべて成功。
- Motorola edge 40 実機、実クラウド API、Qwen3.5 実モデル、音声入出力、長時間バッテリー消費は未検証。

### GitHub Actions の端末テスト
- GitHub ランナーでは、SDK とエミュレーターが別々の場所で AVD を探していたため、端末テストの前にエミュレーターが終了していた。`ANDROID_AVD_HOME` を両ツールで共有し、起動前に AVD の一覧を確認する処理を追加。
- 変更後の GitHub Actions で APK ビルドと Android 15 端末テストがともに成功。APK と端末テスト結果を Artifact として公開。
- [Actions 実行結果](https://github.com/juncarly-bot/shin-yakushin/actions/runs/48682807399)

## v0.2 内蔵 Qwen

- 公式配布 API で 4B / 2B / 0.8B の Q4_K_M と F16 プロジェクターのファイル名、固定リビジョン、サイズ、SHA-256、Apache 2.0 を確認。
- llama.cpp を `62e9a6c5690a52758c4c0e0ae2512b3f5ddb6d1c` に固定し、CMake と Android NDK 28 で arm64-v8a / x86_64 向けに統合。
- Android の内蔵モデル画面、ストリーミング取得、SHA-256 照合、Range 再開、キャンセル、削除、手動 GGUF 取り込み、CPU 推論、libmtmd、OCR への切り替えを追加。
- 外部 localhost 接続を維持。内蔵モードからクラウド接続へのフォールバックは行わない。
- Gradle 単体テスト 11 件が成功。うち 4 件は実 HTTP 応答を使った再開、切断後の再試行、一時停止、SHA-256 不一致の拒否。lint と署名検証に成功し、APK 内の arm64-v8a / x86_64 の JNI ライブラリを確認。
- GitHub Actions の Android 15 回帰テストが成功。4B 実モデル試験（`48686803276` と `48687222160`）では、設定画面のボタンから本体と mmproj を取得して切替できること、機内モードでのチャット、JSON 生成、画像の色判定、推論の中断とメモリ不足判定を確認。
- Cloud のソフトウェアエミュレーターでは、回帰試験の初回アプリプロセスが起動タイムアウト。GitHub Actions の Android 15 で回帰試験、署名済み APK と実モデル試験結果を確認。
- 0.8B も Android 15 の組み込み試験（`48689255967`）に成功。4B と同様に、アプリ内取得・機内モードでのテキストと画像・推論の中断を確認。
- Motorola edge 40 実機での速度、温度、メモリ、電池消費は未測定。2B は配布ファイルの確認まで。Vulkan は未搭載。外部 localhost とクラウドの選択肢は維持。

## 共同体験システム着手
- 添付ディレクトリを確認したが画像ファイルは見つからなかった。権利情報を確認できるキャラクター画像は未導入。
- 持続する8項目の気分、時間経過による指数緩和、短期イベント、デバッグイベントを追加。
- DeepSeek 公式仕様の確認は接続先が HTTP 403 のため未完了。モデル ID、画像対応と価格を推測して設定していない。
- 現時点ではキャラクター画像、共同鑑賞、表情アニメーション、API 予算管理は未実装。Android 実機とエミュレーターの実行は未検証。
- Gradle の debug APK ビルド、lint、既存単体テストが成功。次回は提供画像と利用条件を確認し、キャラクター表示と観察結果との接続から再開する。
- ユーザーが提供した全身画像を基に、背景を除去した AI 編集画像を通常時の仮素材として常駐表示に使用。表情一覧から各差分の元 PNG は未入手。原画の権利・配布条件は未確認。
- 画像を含む debug APK のビルド、lint、既存単体テストが成功。画像の実端末表示と表情差分は未検証。

## 共同体験システム継続
- 利用条件が不明の画像を配布物から削除し、仮の表示を使用。ユーザー提供画像は参照資料として扱う。
- 仮表示の呼吸動作、活動モードの指定、直近の観察アプリと時刻を観察判断へ渡す処理、吹き出し表示時間の設定を追加。モードの指定は推論への指示であり、自動的な活動分類やシーン理解の完成を意味しない。
- DeepSeek の公式仕様は接続制限で未確認。表情素材の切替、まばたき、口パク、共同体験記憶、無言のリアクション、API予算管理と実AI試験は未完了。

## ZIP インポート着手
- `manifest.json` の expressions を使う ZIP の読み込みを追加。展開前のファイル名検証、100 件・合計 32 MiB・1 枚 8 MiB・最大 2048 px の上限、PNG の検証、保存前の一時領域を実装。エラー時は既存の有効素材を維持する。
- 気分に応じた表情画像の読み込みを追加。呼吸は仮実装。アニメーション定義、まばたき、口パク、共同体験の記憶、API 予算管理、DeepSeek 固有統合は未完了。
- DeepSeek 公式仕様へのアクセスは以前 HTTP 403。実 API、実機、Android 15 エミュレーターおよび ZIP の攻撃ケース検証は未実施。次回は ZIP の回帰テストとアニメーション、共同体験の実装を優先する。

## DeepSeek 接続継続
- ユーザー提供仕様に基づき DeepSeek Flash の専用設定、非思考モード、構造化応答を追加。画面や記憶の送信は従来の許可設定に従う。
- ZIP のパストラバーサルと manifest 不在時に既存素材が保持される Android テストを追加。
- 実 API、利用量・予算制御、時系列理解、共同体験記憶、無言のリアクション、アニメーション定義と Android 15 での統合検証は未完了。

## goal 継続
- DeepSeek の自動観察について、送信前に高めの概算料金を日額・月額の上限に予約する処理と設定を追加。手動会話や実際の請求額は対象外。
- インポート済みの blink 表情を使うまばたきの初期実装を追加。まばたきと睡眠は別に制御する。
- 未完成：音声と同期する口パク、manifest のアニメーション定義、共同鑑賞の意味的な時系列、無言の反応、共同体験の記憶、実使用量の集計と包括的予算、DeepSeek のモック・実 API テストと端末統合テスト。
- 観察結果に無言リアクションを追加。指定済みの感情と信頼度75以上のときだけ気分と動きに反映し、発話はしない。形式と閾値の単体テスト、ビルド、lint を実施。
- 時系列の内容保持、共同体験記憶、アニメーション定義・音声同期、実 API・Android 上の統合検証は引き続き未完了。
- 画面からの記憶候補をユーザーが保存した場合、活動モード・観察アプリ・時刻を付けた AI 推測のエピソードとして記録するよう変更。同じアプリでの画面参照時に関連記憶の検索対象にアプリ名を含める。画像や画面の自動保存は行わない。
- Gradle の単体テスト、lint、debug APK ビルドが成功。エピソード保存と再利用の Android 上の統合確認は未実施。
- Android TTS の開始・終了・中断イベントに常駐キャラクターの発話状態を接続。発話中は 250 ms ごとに talk_small / talk_large を切替え、終了時に気分由来の表情へ戻す。音声波形の振幅解析と個別レイヤー合成は未実装。
- 単体テスト、lint、debug APK ビルドが成功。端末上の TTS 同期と表情素材との見え方は未検証。
- 同じ許可アプリの直近の画面文字を最大5件、各400文字までメモリ上に保持し、観察判断に時系列の参考情報として渡す。画面消灯、設定変更、対象アプリ変更で消去する。既存のクラウド文脈送信許可を適用。
- ビルド、lint、既存単体テストが成功。動画・ゲームの実画面での時系列理解と、端末上のプライバシー操作は未検証。
- 自発的な吹き出しをキャラクターの左右に配置し、画面幅に応じた位置調整、4行での省略、タップによる会話継続、横スワイプでの消去を追加。ドラッグ後もキャラクター位置を保存する。
- ビルド、lint、既存単体テストが成功。実端末での位置・スワイプ操作は未検証。
- DeepSeek の応答に usage が含まれる場合、入力・出力トークンを検証して月別に集計し、観察の事前概算とは区別して表示する。ストリーミングでは usage の通知を要求し、最後の報告値のみ記録する。未報告・中断時の使用量は集計できず、全支出の上限や実請求額ではない。
- usage の形式と範囲の単体テスト、lint、debug APK ビルドが成功。実 DeepSeek API での stream_options と usage の互換性、モック通信、および Android 15 上の統合確認は未実施。次は通信モックによる検証と予算管理の対象拡大、共同鑑賞と表情アニメーションの統合検証を進める。
- 動画・ゲームで画面変更イベントが連続すると観察が永久に延期される問題を修正。通常は3.5秒の静止待ち、連続時は最初の変更から最大12秒で評価し、同時観察を抑制する。20秒を超えた古い AI 結果は破棄し、アプリ切替・停止時の既存チェックを維持する。
- 待機時間の単体テスト、lint、debug APK ビルド成功。実動画や Android 15 エミュレーターでのイベント頻度・負荷・反応品質は未検証。DeepSeek のモック通信、包括的予算、manifest アニメーション定義などは引き続き必要。
- 素材 ZIP の manifest に、既存の表情を利用する短い非ループアニメーションを追加。なでる操作と観察からの無言反応で再生し、発話・まばたきが優先される。対応イベントと上限、JSON例は README に記載。フレーム数、表情参照、表示時間と合計時間を検証し、不正な ZIP は既存素材を保持する。
- フレーム進行と不正な定義の JVM 単体テスト、lint、debug APK ビルド成功。端末上での ZIP インポート・描画・音声との優先順位は未検証。喜びや驚きの複雑な独立レイヤーアニメーション、実ゲーム・動画での動作、DeepSeek モック通信と Android 15 統合試験は引き続き未完了。
- DeepSeek リクエスト生成・応答抽出を共通化し、JVM 上のローカル HTTP 模擬サーバーへ非思考・JSON 出力要求を送信、静観 JSON 応答とトークン使用量を検証。画像 data URL、ストリーミングの差分と usage のみのフレームも単体テストした。
- 単体テスト、lint、debug APK ビルド成功。模擬通信は JVM テストであり、Android 側のネットワーク経路や実 API、ストリーミング全体の接続を検証したものではない。Android 15 統合試験、実 API 互換性、共同鑑賞の実画面検証と包括的な予算制御は未完了。
- DeepSeek の手動会話等も事前概算に加算し、自動観察の日額・月額の判定に反映するよう変更。手動の利用自体は上限で停止しない。観察の出力上限550、会話の出力上限1200を API に指定し、見積もりの前提と一致させた。料金はユーザー提供の上限単価に基づく推定であり、画像の課金方式や実請求額の保証はできない。
- 上限単価の計算と送信 JSON の単体テスト、lint、debug APK ビルド成功。Android 15 エミュレーターは KVM がなく、既存 AVD のロックを避けて読み取り専用の TCG で起動を試行中。起動時点では adb offline であり、今回の変更は端末未検証。
- ZIP インポートの Android 試験に、manifest のパストラバーサル参照、偽 PNG、不正なアニメーション、上限超過の manifest を追加。失敗時に以前の素材選択が保持されることを検査する。テスト APK はビルド成功したが、エミュレーターでの実行結果はまだ出ていない。
- API 35 エミュレーターは KVM 不在のため TCG で起動し adb 接続を確認。起動完了プロパティがまだ設定されず、APK インストールを試行中。次回はインストール結果を確認し、CharacterPackTest と既存の ActivityTest/AiTest/StoreTest を実行する。
- Android 15 ソフトウェアエミュレーターの boot_completed=1 を確認。最初の APK インストールは 120 秒でタイムアウトしたため、non-streaming 方式で再試行中（APK 転送は完了、パッケージ処理待ち）。KVM 不在で端末負荷が高い。
- 正常な透過 PNG と manifest アニメーションを含む ZIP をインポートし、表情・アニメーションを読み戻す Android テストを追加。Android テスト APK のビルドと lint は成功、エミュレーター上でのテスト実行はまだ未完了。
- なでる操作や無言リアクションの跳ね動作後に呼吸アニメーションが再開しない問題を修正。停止・表示切替時は古い View を再描画しない。予算設定に残っていた「手動会話は含まない」という古い説明も修正。
- 単体テスト、lint、debug APK と Android テスト APK のビルド成功。Android 15 は起動済みだが TCG の高負荷下で APK のインストールが最初は120秒、non-streaming 再試行でインストール成功。これは今回の呼吸修正前の APK である。Android テスト APK をインストール中で、端末テストはまだ未実施。
- Android 15 API 35 エミュレーター（TCG）で、呼吸修正前の APK と Android テスト APK を用いて CharacterPackTest 3件が成功。正常 ZIP のインポートと表情・アニメーションの読み戻し、パストラバーサル・欠落・不正データ・容量超過の拒否を確認した。実際の素材表示や最新 APK の動作確認ではない。
- 拡張子が PNG でも中身が JPEG の画像を誤って受け入れる問題を修正し、Android テストに追加。単体テスト・lint・アプリとテスト APK のビルド成功。JPEG 偽装ケースは最新 APK を端末に入れての再試験が必要。既存 ActivityTest/AiTest/StoreTest をエミュレーターで実行中。
- Android 15 TCG エミュレーター上で ActivityTest 2件、AiTest 1件、StoreTest 1件が成功。モック会話、権限なし、ローカル SSE と接続エラー、記憶ストアの保存・検索・編集・インポート・削除を確認。使用したアプリは呼吸・PNG 検証修正前の版であり、実 DeepSeek や共同鑑賞の検証ではない。
- 気分の指数緩和を単体テストできる形に分離し、時間経過、分割更新の一致、負の経過時間、NaN や異常な持続時間を検証。単体テスト、lint、最新 debug APK ビルド成功。最新 APK をエミュレーターに再インストール中。
- 画面消灯時にキャラクターの表情更新と呼吸を停止し、再点灯時に再開する処理を追加。単体テスト、lint、debug APK と Android テスト APK のビルド成功。点灯・消灯を伴う実端末やエミュレーターの画面表示検証は未実施。
- エミュレーターへ PNG 検証・気分計算修正を含む APK のインストールが成功。画面再点灯修正はその後の変更のため、この端末インストールには含まれない。JPEG 偽装ケースを含む新しい Android テスト APK をインストール中。
- ゲームの得点など数字だけが変わった画面を重複扱いしていた問題を修正。空白差は吸収しつつ数値変化を検知する単体テスト、lint、debug APK ビルド成功。実ゲーム画面での認識・API頻度は未検証。
- PNG 検証修正を含む APK の Android 15 再試験は、エミュレーターの高負荷時にアプリ起動 ANR が発生し未完了。logcat には system_server など複数プロセスの負荷・ANR が記録された。落ち着いた状態で CharacterPackTest を再実行中。先に成功した旧 APK の3件とは区別する。
- Android 15 エミュレーターで PNG 検証修正を含む APK の CharacterPackTest 3件が再試験成功。JPEG を PNG と偽装したファイル、不正な manifest と容量超過を含むケースを拒否し、正常な素材はインポートできた。得点変化・画面再点灯・今回の吹き出し履歴保存はこの端末版には含まれていない。
- 自発的な吹き出しを後から会話履歴で参照できるよう、画面由来の内容を含む可能性を明示した保存設定を追加（初期オフ）。保存済みの吹き出しを開いた際は履歴に二重表示しない。単体テスト、lint、debug APK ビルド成功。端末での保存・削除・重複表示の統合検証は未実施。
- 手動でゲーム・動画モードを選んだときに、発話・質問を抑え無言の反応を優先できる設定を追加（初期オフ）。モデルの感情が許可された値かつ信頼度75以上の場合だけ反応し、それ以外は静観する。記憶候補には影響しない。観察ログにも無言反応を区別して記載する。
- 無言優先の対象・非対象に関する単体テスト、lint、debug APK ビルド成功。自動モードでの活動分類や、ゲーム・動画を用いた端末上の試験は未実施。
- 自動活動モードに AI の構造化分類（game / video / reading / study / music / unknown と独立した確信度）を追加。指定された分類かつ整数確信度80〜100のときのみ、その観察での無言優先と確認付き記憶候補に反映。手動モードは常に優先し、不明・欠落・不正値は自動のまま。分類は推測であり実体験を保証しない。
- 手動優先、未知値、境界値の単体テスト、lint、debug APK ビルド成功。実 API およびゲーム・動画実画面での分類精度は未検証。
- 共同鑑賞に使う AI 観察 JSON の検証を分離し、行動の許可リスト、整数スコア0〜100、文字列の型と長さを反映前に確認する。活動の確信度に文字列等が指定された場合は不明扱いにする。無言反応・活動分類・不正 JSON の単体テスト、lint、debug APK ビルド成功。
- 最新 APK を Android 15 エミュレーターへ再インストール中。画面キャプチャ→モデル判定→キャラクター・履歴への連携、実 DeepSeek、動画やゲーム実画面は未検証。
- 上記最新 APK の Android 15 へのインストール成功。会話・AI モック・記憶・素材 ZIP の回帰テストを再実行中。
- Android 15 TCG エミュレーターで c9f48a3 の APK の回帰テスト7件成功（Activity 2、モック／ローカル通信 1、記憶ストア 1、素材 ZIP 3）。素材の偽 PNG・パストラバーサルなども含む。実 DeepSeek、実ゲーム画面、キャラクター表示・音声同期の統合試験を意味しない。
- 自発発話時も、AI が提示した既知の感情を信頼度75以上の場合に気分・表情・対応アニメーションに反映。低確信度または未知の値は通常の会話反応とする。単体テスト、lint、debug APK ビルド成功。上記7件を実行した APK にはこの最後の変更は含まれず、端末での動作は未検証。
- Android 15 エミュレーター（c9f48a3 の APK）で、合成した吹き出しの表示とタップによる会話パネル展開を OverlayTest で確認（1件成功）。画面内容・AI 判定は合成で、ドラッグ、外観、実素材、音声や新しい感情連動の検証ではない。
- 同テストにサービス停止完了の確認を追加し、テスト APK ビルド・lint は成功。追加した停止確認は再実行待ち。実ゲーム・動画と DeepSeek の検証、最新 APK の統合試験は引き続き未完了。
- Android 15 TCG エミュレーターで、c9f48a3 の APK に対する OverlayTest が再実行成功。合成吹き出しの表示・タップ・パネル展開とサービス停止を確認。実 AI や画面観察そのものは含まない。
- 共同鑑賞の文字情報が少ない変化画面について、明示的に有効化した場合のみ最大2分に1回、画像対応の外部ローカル／クラウドモデルに画像を渡す経路を追加。既存のアプリ許可、保護画面、クラウド送信許可、モデル画像対応設定を維持し、画像取得失敗時はテキストに戻す。内蔵モデルの観察画像は未対応。
- 許可・オフライン・モデル・文字量の条件について単体テスト、lint、debug APK ビルド成功。Android の画面取得→画像 API の統合、実 DeepSeek の画像互換性、実ゲーム・動画での精度・負荷は未検証。
- 画像観察・ローカル画像対応・クラウド画像対応の設定が変更された場合、準備中の AI 処理を中断して観察を再初期化し、送信直前にも現在の画像許可を再確認するよう修正。これにより画像観察をオフにした後の待機中リクエストを抑止する。
- 画像を含む観察リクエストを Android 内のローカル模擬サーバーで受信し、オフラインかつ認証ヘッダーなしで image_url と JSON 応答を確認する端末テストを追加。単体テスト、lint、アプリとテスト APK のビルド成功。エミュレーターへのインストールと新テストの実行を開始したが結果はまだ未確定。実画面の撮影・実 DeepSeek は未検証。
- Android 15 エミュレーターで画像付き観察のローカル模擬サーバーテストを実行。初回は JSON のスラッシュのエスケープを生文字列で比較して失敗したため、JSON を構造として解析する試験に修正し、再実行で成功（1件）。オフライン、ローカルへの image_url、認証ヘッダーなし、構造化応答を確認。送信した画像は合成データで、実画面キャプチャや画像認識の精度、実 DeepSeek は未検証。
- 別アプリの許可画面を Android の正規画面取得で読み、モック観察判定へ渡す ScreenObservationTest と、再現用の独立したテスト画面アプリを追加。テスト APK、テスト画面アプリ、lint はビルド成功。
- エミュレーターでは試験開始時にアクセシビリティサービスが停止扱いとなり、2回とも前提条件不足でスキップされた（成功ではない）。再接続直前に環境の接続が切れてエミュレーターが終了したため再起動中。次は instrumentation 開始後にサービスを再有効化して試す。画面取得から AI・UI までの連携は引き続き未検証。
- 画面取得試験に、独立したエミュレーターに限り instrumentation 開始後に Muse アクセシビリティサービスを再接続するオプションを追加。他のサービスが登録済みの場合は設定を変更せず試験をスキップする。テスト APK のビルドと lint は成功。再起動後のエミュレーターは Android 起動待ちで、実行結果は未確定。
- モックモードの専用マーカー「【模擬勝利】」に対し、ゲーム・高確信度・喜びの無言リアクションを返す試験用応答を追加。通常の AI 応答とは区別される。画面試験を合成ゲーム画面→取得→モック判定→感情イベントの検証へ拡張し、単体テスト・lint・アプリ／テスト APK ビルド成功。Android での新しい通し試験は未完了。
- 前回起動したエミュレーターは接続断で終了。再起動後の最初のインストールはパッケージサービス接続エラーとなり、システムの起動状態を確認後に再インストール中。
- 共同体験の検索では、観察・画面付き会話の対象アプリが保存されたアプリと完全一致する記憶の順位を上げるよう変更。画面付き会話でユーザー文とアプリ名が区切られていなかった問題も修正し、検索スコアを一度だけ計算する。類似パッケージとの誤一致を防ぐ単体テスト、lint、APK ビルド成功。同一アプリの優先順位を確認する Android テストは追加済みだが未実行。
- 同じ許可画面を長時間閲覧している場合、最後の判定から10分以上経ったときに限り再評価を許可し、その後も発言・静観の判断と重複抑制を適用。画面変更イベントが既に待機中なら、その処理を優先する。画面消灯・観察停止・対象外アプリでは既存のチェックに従う。固定の定期発言はしない。
- 再評価間隔の境界に関する単体テスト、lint、debug APK／Android テスト APK のビルド成功。実機での10分間の消費電力・発言品質と、画面再評価の実時間テストは未実施。
- 表情 PNG は表示時に長辺512px以下へ縮小して読み込み、最大8 MiBの LRU キャッシュを利用するよう変更。まばたき・口パク時に元画像を何度も全解像度でデコードする負荷を抑える。1024px素材で縮小を確認する Android テストを追加し、単体テスト、lint、アプリ／テスト APK ビルド成功。端末でのメモリ消費と実素材の見え方は未検証。
- 無言反応の動作を感情別に調整。喜び・驚きは小さく跳ね、悲しみ・興味は小さく傾く。自発発話時の既知の感情にも対応した動きを適用し、動作後に呼吸を再開する。単体テスト、lint、debug APK ビルド成功。実素材と実機での見え方は未検証。
- Android 15 では同じアプリの共同体験を優先する StoreTest が成功。画面取得の新しい通し試験は、サービス未接続によりスキップされたため、UI 自動化がアクセシビリティを抑止しない設定で再実行中。
- Android 15 で同一アプリの共同体験を優先する StoreTest と既存ストア試験は成功。ScreenObservationTest は UI 自動化のアクセシビリティ抑止を回避して再実行したが、TCG エミュレーターでアプリ起動 ANR（logcat: failed to complete startup）が発生し、画面取得までは到達していない。起動負荷の低下後に再試行中。スキップ・ANR は成功として扱わない。
- 長期気分の端末テストを追加。出来事の影響が保存・再生成後にも残り、短期感情は再起動を越えず、時間経過後は平常値へ近づくことを検査する。テスト APK と lint はビルド成功、実行は未了。
- Android 15 エミュレーターの Package Manager が `dev.muse.plus/.MainActivity` をランチャー起動対象として解決することを確認。ホーム画面の見た目や実機ランチャーでのアイコン表示は未検証。
- API 応答で報告された入力・出力トークンから、キャッシュ割引を考慮しない上限単価の概算額を表示。事前の予算予約額とは別表示し、未報告分は含まないことを明記。単体テスト、lint、debug APK ビルド成功。実際の請求額や価格変更は反映しない。
- 画面観察の再現テストは、端末の UI 自動化によりアクセシビリティが抑止されないよう修正。エミュレーターで再試行したが起動 ANR またはサービス未接続となり、成功していない。instrumentation を介さずテスト画面と常駐 UI を起動する代替方法を調査中。
- 無言リアクションの短時間連続を抑制。同種の反応は60秒、異なる反応も20秒以上の間隔を置く。静観は常に可能。境界・種類に関する単体テスト、lint、アプリ／テスト APK ビルド成功。実ゲーム画面での頻度は未検証。
- 画面取得の手動試験では、エミュレーターの SystemUI が高負荷下で ANR を繰り返し、KeyguardService の接続が完了せずロック状態が残存した。アプリ側は正規の保護により画面取得を行わなかった。実際の端末保護を回避せず、タイムアウト設定を調整したテスト用エミュレーターで再試行する。

## OSS 統合の実験ブランチ

- 取得済み Miru の valence/arousal と注意信号、xiaokeai の画面文脈管理を移植。Miru upstream の対象テスト12件、xiaokeai upstream の対象3条件をホストで確認。Miru Android 全体は Chaquopy の Pillow 配布先が HTTP 403、公開ソースに Live2D 部品も不足。
- gdx-ai 1.8.2 の FSM を抽出して端末内の生活行動を実装。WhalePet からジェスチャー調停を移植。お茶・読書・休憩・うたた寝の選択、重要な出来事による注目と再開、サイズ・透明度、長押しメニュー、10軸の持続気分を追加。
- DeepSeek は文字入力に限定。画像対応 Qwen 導入済みの場合、任意設定で端末内画像要約を文字として送信できる。公式 DeepSeek ドキュメントと API はこの環境のプロキシで HTTP 403。実 API と新しい Qwen→DeepSeek 統合は未検証。
- N.E.K.O. の設計を参考に、無言の反応／会話と共同体験候補を組み合わせられるよう変更。候補には実際に選んだ反応、確信度、アプリ、日時を添え、ユーザーが確認して保存する。
- API 35 での最新試験は Actions 実行結果を確認する。実素材の表示、実ゲーム・動画、Motorola 実機、生活行動の長時間動作、実音声は未検証。字幕と音声の時系列統合、独立レイヤー、動きによる重要フレーム選択は未実装。OpenCV・音声・OCR の採用判断は OSS_DEPENDENCIES.md に記録。
- 観察の AI 判定間隔を設定可能にした（初期35秒・下限20秒、低電力時は最短90秒）。共同鑑賞中は読み上げを止めて吹き出しだけにする設定も追加。
- 生活行動用の素材アニメーションと反応用のアニメーションを分離し、お茶・読書・睡眠に軽い動きを追加。生活行動の再開後に経過時間を引き継ぎ、呼吸・まばたき・口パクは設定から個別に停止できる。
- 左右の短い往復をなでる操作として判定し、通常のドラッグは位置変更に使う。なでる操作の検出と、長い／一方向のドラッグとの区別を JVM で確認。
- OSS 統合初版 `abf156d` の GitHub Actions [実行結果](https://github.com/juncarly-bot/shin-yakushin/actions/runs/48890316105) で APK ビルドと Android 15 端末ジョブが成功。実行環境からは結果 ZIP の配布先が HTTP 403 のため、個別結果を確認できるようジョブの注記に合格、失敗、スキップおよび画面試験の結果を出力するようにした。ローカル TCG は Android 15 起動後にパッケージサービスが Broken pipe を返し、最新 APK の試験には Actions を使う。
- 素材 ZIP の `layers` で目と口を独立合成できるようにした。表情とレイヤーのキャンバス一致を検査し、旧形式の素材も読み込む。色付きの合成 PNG で表情の維持・同時合成・サイズ不一致の拒否を調べる端末試験を追加。
- Android 15 の `c3f28d5` は11件合格、1件失敗、1件スキップ。新規エミュレーターで Muse+ のインストール前にアクセシビリティの有効化を試みており、試験開始時には設定が未登録だった。有効化をインストール後に移し、他のサービスが有効な場合は設定を変更しない。

## 統合版の検証結果

- 検証対象は実験ブランチの `28d0260`。JVM 41件が合格し、lint、アプリと端末試験の APK ビルドが成功。署名とランチャーのパッケージ情報を確認済み。ローカル APK の SHA-256 は `4ff0b6365183f7acb994f05b8cfa79c9ff734e99e9d1c1faa2ccd221f6cf6e9d`。
- GitHub Actions の Android 15 は13件合格、失敗0件、実 Qwen の大容量ダウンロードと推論を1件スキップ。アクセシビリティで合成ゲーム画面を読み取ってモックの無言判定に渡す試験、気分の永続化、共同体験検索、吹き出しの開閉、ZIP の安全性と目・口の同時合成が合格。[実行結果](https://github.com/juncarly-bot/shin-yakushin/actions/runs/48893455118) · [端末試験結果](https://github.com/juncarly-bot/shin-yakushin/actions/runs/48893455118/artifacts/16578683715)
- Android 15 API 35、arm64-v8a／x86_64 対応の [debug APK の ZIP](https://github.com/juncarly-bot/shin-yakushin/actions/runs/48893455118/artifacts/16579940790) を生成。
- DeepSeek はループバックの模擬通信で検証した。DeepSeek 実 API、端末内 Qwen から DeepSeek への画像要約連携、実ゲーム・動画・TTS、Motorola 実機の速度・発熱は未検証。現在の時系列処理は取得できた画面文字を扱う。動画の連続フレームや許可された再生音からの時系列理解は未実装。
- 次回の具体的な検証は、利用条件を確認した透過 PNG の ZIP を端末で読み込み、許可したゲームと動画で表情・音声・観察停止を確認する。DeepSeek 実 API の応答と使用量については接続環境とキーを用意できた段階で検証する。再生音・字幕の時系列統合、自律移動、髪・耳・視線の独立動作、生活状態の長時間試験が残っている。

## 共同鑑賞の定期取得と休憩時の移動

- ゲーム・動画モードに任意の定期取得を追加。許可された画面から約10秒間隔で取得した文字と見た目の変化を時刻付きで保持する。AI 判定間隔は独立。画面消灯、観察の解除、対象アプリ変更、アクセシビリティ切断時に取得を止め、画面文脈を破棄する。残量20%以下・省電力設定では定期取得を休止する。
- 画面端で休憩に入った際の小移動を追加。初期設定はオフ。発話・吹き出し・ユーザー操作中は抑制する。実際のゲームや動画での認識、再生音の取得、長時間の電力・温度は引き続き未検証。
- JVM 44件合格。lint、アプリ・端末試験・試験画面の APK ビルドと、debug APK の署名検証が成功。ローカル APK の SHA-256 は `665291763c827625acc40acfffaf58baa3dbfbaa4858f319584e75c51fba91ea`。
- Android 15 で、Canvas に描いた字幕がアクセシビリティ通知を出さずに切り替わる試験画面を用意。OCR で前後の字幕を順に取得し、その間に追加の AI 評価を始めないことを確認した。従来の画面試験が同じ試験アプリの前画面を使ったため、試験間の画面分離を修正して再実行した。
- Qwen3.5 0.8B の実モデルをアプリ内で取得し、機内モードでテキスト・画像の推論と中断を再確認した。Android 15 の実モデルジョブは1件合格。[Qwen 実モデル試験](https://github.com/juncarly-bot/shin-yakushin/actions/runs/48909787398/job/150421965308)
- `87e0219` の再試験は Android 15 で14件合格・失敗0件。従来の画面観察と字幕の定期取得がともに合格。通常ジョブでスキップした実 Qwen 試験は上記の専用ジョブで合格。[Android 15 検証結果](https://github.com/juncarly-bot/shin-yakushin/actions/runs/48910783406/artifacts/16589120932) · [debug APK](https://github.com/juncarly-bot/shin-yakushin/actions/runs/48910783406/artifacts/16588774994)

## feature/character-life（90fff54 から分岐）

- [x] 既存の gdx-ai の行動に段階を追加。お茶・読書・睡眠・休憩、注目による中断と再開、短期復元。
- [x] 独立 PNG の合成、手と湯のみの補間、視線・髪・耳、本、気分と連動する呼吸と音声、詳細設定、一時非表示。既存の常駐、共同鑑賞、通知、記憶の保存形式を維持。
- [x] 記憶の読書候補を嗜好補正に利用。無言の笑いに確信度の判定を適用。
- [x] 端末なしの Gradle 単体試験、lint、端末試験のコンパイル。長時間試験は仮想時計。
- [ ] 再配布許諾済みの完成素材での位置合わせ、実機での発熱・電池・音声・滑らかさ、嗜好補正の対象拡大。次回は CHARACTER_SPEC.md の ZIP を端末で読み、縦横回転と消灯・復帰を含めて計測。

### e5210bf 検証結果

- [x] Gradle testDebugUnitTest 49件成功、lintDebug エラー0・警告19（タッチのアクセシビリティ、文字列、端末容量など）。assembleDebug、assembleDebugAndroidTest 成功。ローカル APK は apksigner v2 検証成功、dev.muse.plus、arm64-v8a と x86_64。
- [x] [GitHub Actions](https://github.com/juncarly-bot/Engawa-AI-Companion-for-Shared-Experiences-/actions/runs/48934855713) 成功。[Engawa-debug](https://github.com/juncarly-bot/Engawa-AI-Companion-for-Shared-Experiences-/actions/runs/48934855713/artifacts/16600360416) を生成。Android 15 エミュレーターは14件成功、失敗0、スキップ1。画面テスト用アプリと周期字幕の試験も成功。前の実行では試験用依存の取得に失敗したが最終版は通過。
- [ ] Qwen 実推論ジョブ、実 API、Motorola 実機未検証。1時間×4条件は状態遷移のシミュレーション。連続なで操作、低電池時の負荷、回転時の操作性、音声と表情の同期は実機で追加確認する。

## feature/shared-audio 実装 65bf5ce

起点は feature/character-life 9b5467c。開発開始時のリモートは main と同ブランチのみ。既存ブランチへの書き込みなし。

- [x] Android 再生音の許可フロー、単一 UID の音響分析、任意の端末内認識、停止通知。生音は保存しない。設定・制約は CO_VIEWING_SYSTEM.md 参照。
- [x] 時刻を揃えた短期記録、勝敗語とスコア、反応・利用者発言の経緯、保存前レビュー。音量と経過時間による発話抑制、段階表示とフェード、読み上げ範囲による口パク補助。
- [x] Gradle testDebugUnitTest 55件成功。SharedAudioTest は無音、急増、休止、古い感想、アプリ境界、遅延した認識、連敗後の勝利等の模擬入力。lintDebug 0エラー・19警告。assembleDebug と apksigner v2 成功。
- [x] tools/audio/Measure.java と SoundWindow.java を javac -d で一緒にコンパイルし dev.muse.plus.Measure を実行。クラウド JVM、1秒間の合成正弦波3600区間、30区間ごとに振幅500→12000。検出120/120、その他3480区間で誤検出0。信号処理のみ中央値21.6µs、95パーセンタイル91.8µs。実時間録音、Android 上の遅延、音声分類精度とは別。
- [ ] 実ゲーム・字幕なし動画・端末内日本語認識の外部入力対応・権限解除の実機試験・実API料金・電池・温度・主観的な自然さは未確認。次回は許可したテストプレーヤーでマイク由来の混入がないことを検証し、非対応端末向けの独立したASRを比較する。
- [ ] 話者分離、音高や笑い声・音楽の分類、専用の吐息や笑い声の生成、作品単位の長期追跡は未実装。言葉のない映像から内容を断定しない。
- [x] [Actions 48936613728](https://github.com/juncarly-bot/Engawa-AI-Companion-for-Shared-Experiences-/actions/runs/48936613728) 成功。[Engawa-debug](https://github.com/juncarly-bot/Engawa-AI-Companion-for-Shared-Experiences-/actions/runs/48936613728/artifacts/16600761713)。Android 15 エミュレーターの既存回帰試験14件成功、0件失敗、1件スキップ。画面 fixture と周期字幕も成功。実際の再生音キャプチャと ASR はこの試験に含まれない。

## 共同鑑賞と直接 PCM 認識（5b4ee16）

開始時に main 90fff54、feature/character-life 9b5467c、feature/shared-audio 23a88bc、名称変更 PR #1 の 1bc07a7 を確認。作業先は feature/shared-audio のみ。

- [x] PlaybackWords の Android 音声認識サービス依存を削除。検証済みの sherpa-onnx AAR と別途取得する SenseVoice Small int8 を使用。録音ファイルの保存・生音のクラウド送信なし。UID 制限を維持。
- [x] 文字のない Speech 推定を棄却。固定4秒から休止優先・最大8秒へ変更。手動作品名と関連性を組み合わせて過去の感想を検索。画面・会話・音響イベントを相対時刻で観察 AI に渡す。
- [x] 発声待ち、鮮度、集中と気分、再生音再開時の中断。Android TTS の間と抑揚、任意の端末内 VOICEVOX 接続、口パク、吹き出しの文字サイズ・配色・表示時間。
- [x] ローカル Gradle 単体61件成功、lint 0エラー19警告、debug APK と試験 APK を生成。署名 v2、arm64-v8a と x86_64、ラベル Engawa。別の作業ツリーで git -c merge.directoryRenames=true merge --no-commit --no-ff 1bc07a7 を使い、後続の変更も engawa/ に反映して61件、lint と assembleDebug に成功。PR と main は未変更。
- [x] tools/audio/evaluate.py によるホスト音声比較。結果、失敗例、実機評価手順は AUDIO_EVALUATION.md。初回 Actions の UTP 側 Kotlin クラス欠落を修正。オンラインビルドでの全体除外を廃止し、オフライン時のみアプリの依存解決に限定。
- [ ] 実ゲーム・実動画、話者分離、作品タイトル自動識別、長編の意味理解評価、実機上での VOICEVOX 発声と割り込み、RAM・電池・発熱と API 使用量を検証。端末内認識の遅延による区間欠落と誤認を測定し、無音反応と発話のバランスを調整する。
- [x] 修正版 5b4ee16 [Actions](https://github.com/juncarly-bot/Engawa-AI-Companion-for-Shared-Experiences-/actions/runs/48944996027) 成功。[Engawa-debug](https://github.com/juncarly-bot/Engawa-AI-Companion-for-Shared-Experiences-/actions/runs/48944996027/artifacts/16604144623) を生成。Android 15 で16成功・0失敗・1スキップ。XML で JNI 読込と実モデルによる日本語 PCM 認識を確認。実機のライブ再生音は未検証。

## feature/companion-intelligence（feature/shared-audio ae255ed から分岐）

開始時に main 90fff54、PR #1（chore/engawa-branding 1bc07a7）、feature/character-life 9b5467c、feature/shared-audio ae255ed を確認。既存ブランチには書き込んでいない。仕様・設計・タスクは `.kiro/specs/companion-intelligence/`。

- [x] 端末内の出来事検出（EventDetector）、状況モデル（ContextEngine）、呼び出し判定と最終行動（CompanionPolicy）を追加。AI を呼ぶのは注目度が基準を超え、1時間の上限内の場合だけ。行動は発話・短い反応・質問・表情・記憶・待機・何もしないの7種類。
- [x] 割り込み防止：利用者の発話（12秒）、再生音の会話（3.5秒）、音量急増（4秒）、応答到着時の再確認、読み上げの吹き出し化。動画・勉強・読書は発言基準を上げ、10分の発言回数を制限。
- [x] CallBudget（上限、30秒〜15分の再試行待ち、静観キャッシュ、推定トークン、処理時間）と DecisionTrace（メモリ上60件、メール・長い数字を伏せる）。デバッグ情報に「AI の判断トレース」を追加。
- [x] 記憶 v2：confidence と disabled 列、v1 からの移行、無効化 UI、層（エピソード・意味・関係性）と「AI の推測 確信度N」の表示、想起スコアに新しさと確信度を追加。関係性記憶としてアプリ別の共同時間（SharedHistory）を追加。
- [x] 感情ラベル（平穏・喜び・興味・驚き・心配・悲しみ・集中・眠気）と「集中」イベント。プロンプトで気分を事実判断に使わないよう指定。
- [x] ローカル：android-35.jar と第三者ライブラリのスタブで main・test を javac で型検査し、JUnit 90件中88件成功。失敗2件は AnimationSpecTest で、スタブの LruCache が例外を出すローカル環境のみの問題（Gradle では成功）。
- [x] [Actions 48963280517](https://github.com/juncarly-bot/Engawa-AI-Companion-for-Shared-Experiences-/actions/runs/48963280517)（1f432bb）：testDebugUnitTest・lintDebug・assembleDebug 成功。Android 15 エミュレーターで18件成功・0件失敗・1件スキップ（実 Qwen）。追加した StoreTest 2件（再オープン後の確信度・無効化の保持、v1→v2 移行）と、判断トレースが記録され画面文字を含まないことを確認する ScreenObservationTest の追加検証が成功。[Engawa-debug APK](https://github.com/juncarly-bot/Engawa-AI-Companion-for-Shared-Experiences-/actions/runs/48963280517/artifacts/16612039567)。
- [ ] 実機（Motorola edge 40）、実ゲーム・実動画、ライブ再生音、実 API の費用、長時間の電池・発熱は未検証。13章のシナリオは JVM のモック試験であり、理解の正確さを示すものではない。

### 引き継ぎ

- 判断の入口は `MuseOverlay.evaluate`。順序は rememberFrame → 同一画面判定 → `CompanionPolicy.gate` → 視覚取得（任意）→ `Ai.run` → `CompanionPolicy.decide` → 表示・記憶候補・トレース。判断ロジックを変えるときは純 Java のクラスと `CompanionScenarioTest` を先に変更する。
- 重み（重要度、基準、上限）は `EventDetector` と `CompanionPolicy` の定数。実機ログ（判断トレース）を見て調整する前提で、値は暫定。
- ローカルで Gradle が使えない環境では、android.jar と ML Kit・sherpa-onnx の最小スタブで `javac` による型検査ができる。正式な確認は Actions の workflow_dispatch（`muse-plus-android.yml`）で行う。
- 次の候補：実機での判断トレース収集と閾値調整、ViewingSession の場面要約と ContextEngine の統合（登場人物・出来事の継続追跡）、YAMNet 等の音響分類、表情アニメーションとの連携強化。

## feature/integrated-cognition（2026-12-12）

開発起点は feature/shared-audio ae255ed。feature/character-life 9b5467c の既存基盤を維持。開発中に公開された PR #2 feature/companion-intelligence の処理 1f432bb と資料 220d377 を当ブランチに取り込んだ。main と他担当のブランチへの書き込みなし。

- [x] 6bbd915 で上限付き PCM 待機、SenseVoice の区間境界処理、YAMNet、ML Kit 字幕候補、AIRI 時間窓を追加。
- [x] c2acdd7 と 856b6c6 で SceneEvent、ContextEngine、CompanionPolicy、Miru の覚醒度と gdx-ai を身体表現へ接続。視線・耳・髪・全体の移動を合成。短い反応と発話を分離。素材追加の窓口は CHARACTER_SPEC.md。
- [x] 実モデル確認済みの範囲は YAMNet の日本語 PCM と ESC-50、Linux CPU 上の隔離 LLM 比較。AUDIO_EVALUATION.md に使用例、原音の出典、結果を記録。
- [x] 模擬試験済みは時系列、判断、発話抑制、動作、記憶候補、API 失敗の扱い。仮想時計10分・1時間・3時間。JVM 101件成功、失敗・スキップ0。lint エラー0、警告20。通常版と計装用 debug APK のビルド成功。ローカル APK は apksigner v2 確認、arm64-v8a と x86_64、Engawa / dev.muse.plus.MainActivity。
- [x] 初回 [48964134219](https://github.com/juncarly-bot/Engawa-AI-Companion-for-Shared-Experiences-/actions/runs/48964134219) は Android 15 で19件成功、字幕1件失敗、Qwen 1件スキップ。新設した多言語試験と常駐サービスが ML Kit を個別に初期化し、後者で OCR が使えず画面構造のみ残る事象を確認。301c1c4 で初期化を共用、複数回呼び出す試験に変更。中間 [48964637765](https://github.com/juncarly-bot/Engawa-AI-Companion-for-Shared-Experiences-/actions/runs/48964637765) は端末試験用依存解決時に Maven Central HTTP 429。
- [ ] 実装済み・実機未検証はライブ再生音、権限取消中の負荷、節電動作、完成レイヤーの描画と体感。APIキーを使ったクラウド認識・実料金は未検証。
- [ ] 部分実装は下部字幕領域と得点語、音楽での揺れ、作品内の文脈。字幕全領域の追跡、曲の拍推定、話者分離、作品の自動同定、Android 上の LiteRT-LM は未実装。VOICEVOX の機能追加なし。
- [ ] 技術負債は閾値の小標本調整、履歴の要約と短期イベントの二重管理、ライブラリ呼び出し中の即時中断、lint 警告。次は実機で許可済みアプリの録音開始→解除→再開、アプリ切替、睡眠復帰を試し、次に Muse のレイヤー差し替え、実映像と雑音下での誤反応を評価する。

### 最終確認 301c1c4

- [x] [GitHub Actions 48965017566](https://github.com/juncarly-bot/Engawa-AI-Companion-for-Shared-Experiences-/actions/runs/48965017566) 成功。Android 15 x86_64 は21件中20件成功、失敗0、スキップ1（pinnedQwenRunsTextAndImageOffline、専用プロファイルなし）。周期字幕2件の順序と追加判断なし、ML Kit 合成多言語画面の数字・座標、YAMNet 実モデルの Speech ピーク、SenseVoice 実モデルの日本語単語、身体変換中の View の位置・寸法、口・まばたき合成、吹き出し開閉、記憶 v1 移行等。多言語の文字誤り率と実動画での反応品質は未測定。
- [x] [Engawa-debug](https://github.com/juncarly-bot/Engawa-AI-Companion-for-Shared-Experiences-/actions/runs/48965017566/artifacts/16613123146) を取得し、展開後 APK の署名 v2 を確認。SHA-256 a59896081216069ae52b2737ffdec0ac6342f47fa1ead6157858f461dfa789cf。端末内の既存ビルドと署名が異なる場合は直接更新できないため、アンインストールの前に記憶をエクスポートし設定を控える。
- [x] PR #1 1bc07a7 は独立した作業領域で統合確認。通常の merge-tree は追加ファイルの移転先が競合。リポジトリ直下で git -c merge.directoryRenames=true merge-tree --write-tree 301c1c4 1bc07a7 を実行し、生成したツリー b8abe16971f29aadfe181e4924c44a8bf7f033cb を git archive で一時展開。engawa/ でオフラインビルド、JVM 101件成功、lint エラー0・警告20、両 APK 生成。PR #1 統合ツリーのエミュレーター試験は未実施。実際の開発ブランチのディレクトリは muse-plus/ のまま。

### 2026-12-12 · feature/webp-mascot

- [x] 認知統合版 05e8a1a から分岐。提供された Compose の時間制御・視線・足元基準変形を既存の MuseOverlay に移植。私用 WebP 版は README の外部ステージ手順でビルド。素材の公開配布なし。
- [x] 既存 BodyMotion、Mood、生活 FSM、共同鑑賞判定を接続。デバッグで16動作を試せる。新しい感情5種、明確なゲーム結果と連敗の強調、ホーム画面での伸び、活動別の感想方針、音声と吹き出しの間隔分離。既存の観察同意と音声停止を維持。
- [ ] 実機でゲーム、読書、音楽、動画、ホームを順に試し、台詞中の抑制、全身差分の位置、操作と字幕の重なり、発熱、消費電力を記録。人物別の印象は既存の作品記憶と観察プロンプトに依存し、人物ごとの永続的な変化の追跡は未実装。音楽は音響候補や音量変化への反応で厳密な拍同期は未検証。
- [x] 私用構成で JVM 104件成功（失敗・スキップ0）、lint エラー0・警告20、debug APK と試験 APK ビルド、v2 署名検証、WebP 103点の入力ファイルとの一致を確認。Android 15 の端末試験は別記。
- [x] 通常版 Android 15 CI。初回は画面観察の試験でサービス再接続中に null 参照。c16c841 で対象ウィンドウ確認と取得開始を同じメインスレッド処理にまとめ、再試験 https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-/actions/runs/48993117274 では集計20成功、失敗0、スキップ1。Qwen追加試験は対象外。
- [ ] 私用版は KVM なしのローカル AVD で system_server が繰り返し再起動し、インストール時に Broken pipe。描画未確認。次回は仮想化支援のある隔離端末で README の手順に加え同じ Gradle プロパティ付きで :app:connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.privateMascot=true -Pandroid.testInstrumentationRunnerArguments.class=dev.muse.plus.OverlayTest を実行。公開 CI に私用素材を置かない。
## feature/narrative-memory（2026-12-12）

起点は feature/integrated-cognition 05e8a1a（PR #2 の 1f432bb・220d377 を取り込み済み）。開始時に main a5f40bb（PR #1 をマージし engawa/ に改名）、feature/integrated-cognition、PR #1（クローズ・マージ済み）と PR #2（オープン）を確認。Astra の作業ブランチと main には書き込んでいない。キャラクター素材・身体表現のコードは変更していない。仕様・設計・タスクは `.kiro/specs/narrative-memory/`、調査と比較は MEMORY_RESEARCH.md。

- [x] 作品単位の時間的知識グラフ StoryGraph：人物・別名・未特定の人物、物語上の期間を持つ事実、矛盾と取り消し、出来事・疑問・伏線・感想・未観測区間、Engawa の印象と原因、抽出型の階層要約と圧縮。SQLite v3 の narrative 表に作品ごとの JSON で保存。
- [x] NarrativeMemory：作品と位置（画面の再生位置または観察時間）、観察応答の任意の story の検証と保存（追加の LLM 呼び出しなし）、想起と予算内の文脈。想起は発話判断と独立。好意を持つ人物の出来事は既存の Mood（Miru）へ valence として渡す。
- [x] NarrativeRecall：文字 bigram BM25（mem0 正規化＋相対値）、作品内の人物 ID、ネタバレ上限、重要度・感情・新しさ・確信度・承認、直近の重複の減点、Letta 型の予算。メモリ上は 5,000 件、超えた分は SQLite LIKE の第2段。
- [x] Bond：共同体験、利用者の発言だけを証拠とする好みの推測（N.E.K.O. の二重半減期）、繰り返した話題。設定画面で作品ごとの確認・確認済み化・無効化・削除（派生記録と作品タグ付きの承認済み記憶も削除）。
- [x] 模擬試験：指定10シナリオ（NarrativeScenarioTest）、比較実験と負荷試験（NarrativeBench）、StoryGraphTest。ローカル JVM 123件中121件成功（失敗2件は従来どおりスタブ環境固有の AnimationSpecTest）。比較では既存方式に対し recall@4 0.458→0.759、人物混同 0.125→0、古い事実が上位 0.563→0、ネタバレ 0.750→0。100,000件はヒープ約22 MB・p50 約10 ms（JVM）。RAPTOR の要約検索と A-MEM のリンク展開は改善がなく既定で無効。
- [x] [Actions 48977158030](https://github.com/juncarly-bot/Engawa-AI-Companion-for-Shared-Experiences-/actions/runs/48977158030)（7d7ee14）：testDebugUnitTest・lintDebug・assembleDebug 成功。Android 15 エミュレーターで25件中24件成功・0件失敗・1件スキップ（実 Qwen）。NarrativeTest 4件（模擬応答→保存→再読込、作品削除の連鎖、v2→v3 移行、FTS と遅延）成功。端末の SQLite 3.44.3 は FTS5 なし。[Engawa-debug APK](https://github.com/juncarly-bot/Engawa-AI-Companion-for-Shared-Experiences-/actions/runs/48977158030/artifacts/16618217191)。先行の a73a290 も [48976508928](https://github.com/juncarly-bot/Engawa-AI-Companion-for-Shared-Experiences-/actions/runs/48976508928) で同結果。
- [x] main との統合確認：`git -c merge.directoryRenames=true merge-tree --write-tree origin/main HEAD` で Java ファイルは engawa/ へ自動移動し、競合は README.md と ENGAWA_ROADMAP.md の2件のみ（feature/integrated-cognition と main の間に既にある競合と同じ）。生成ツリーの engawa/app を javac で型検査し、NarrativeScenarioTest・StoryGraphTest・CompanionScenarioTest 27件成功。
- [ ] 実モデルが story を正しく書けるか、実作品での人物抽出・関係の誤り率、実機（Motorola edge 40）の長時間の電池・メモリは未検証。LongMemEval の公開データは作業環境から取得できず、同じ設問種別の人工データで代替した。端末内埋め込みモデルとの比較は未実施。

### 引き継ぎ

- 入口は MuseOverlay.rememberFrame（bind）と evaluate（context → Ai.run → apply）。物語記憶は設定 `narrativeMemory` と作品名が両方ある場合だけ動く。無効時は ViewingSession の従来経路。
- 事実の更新規則と状態は StoryGraph.assertFact に集約。判断を変えるときは NarrativeScenarioTest と NarrativeBench を先に変更し、比較表（MEMORY_RESEARCH.md）を更新する。`ENGAWA_BENCH=1` で 100,000 件の負荷試験。
- 観察プロンプトの story 指示は MuseOverlay.STORY_INSTRUCTION。内蔵 Qwen には送らない。応答の検証は StoryNote と NarrativeMemory.apply（画面に無い語の「観測」を推測へ格下げ）。
- 次の候補：実 API での story 品質評価と STORY_INSTRUCTION の調整、実機の長時間試験、シーク時の位置推定、言い換えに弱い場合の端末内埋め込みの実測比較。

### 統合版 integration/engawa-experience
main a5f40bb の engawa/ 配置に統一。webp-mascot 1c1fbc5 と narrative-memory c89816a (#3) は共に integrated-cognition 05e8a1a を含む。重複する発話ゲートと怒りの定義を整理。控えめモードの上限を回帰試験に合わせ修正。追加素材の管理と再現手順は CHARACTER_SPEC.md を参照。公開 CI と個人用 APK は区別する。
- API 35 Robolectric 4.14.1 Native Graphics でフォルダ列挙による拡張検出失敗を再現。マニフェストを直接開くよう修正後、53演技、100ms 刻みの1,374サンプルで描画範囲の試験に成功。再現は bash tools/render/run.sh "$HOME/engawa-private"。実機の滑らかさや意味の適切さは別途評価する。

### 2026-12-13 · feature/engawa-veranda
#4 dd90dcb 起点。#5 の4タブ、時刻に追従する背景、内外の簡易入力、設定の分離、日記の接続口を追加。素材は非公開のまま。次は Kiro の Diary.Book 接続、Motorola の IME・回転・ドラッグ・全画面共存、長時間の電力と発熱を確認する。
- 素材ありの JVM 142 件成功。bash tools/render/veranda.sh "$HOME/engawa-private" で API 35 の Robolectric Native Graphics を使用し、縦・縦入力・横入力の3サイズで WebP 表示と入力欄の非重複を検査。実キーボードではなく表示領域を縮めた試験。出力画像は非公開で扱う。
- IME 表示中の観察を止め、履歴ダイアログにも FLAG_SECURE を指定。非表示時の描画停止と省電力時の更新間隔は実機の電池・温度測定が必要。
## 長期記憶を楽しさへ（feature/narrative-memory 続き、688a865〜）

物語記憶・時間的知識グラフ・階層要約・検索基盤は変更せず、それを感想と感情に使う段階。新しい記憶フレームワーク、外部 DB、VOICEVOX は追加していない。Astra の素材・描画とは Mood.event、BodyMotion.choose、CharacterPack.animation の既存インターフェースだけで接続した（BodyMotion には angry・disappointed・worry・relief の姿勢を追加）。仕様は `.kiro/specs/expressive-companion/`、評価は EXPRESSION_EVAL.md。

- [x] 話し方の方針 talkStyle（lively が既定、calm は従来）。吹き出し・音声・身体反応を別々に判断。台詞と利用者の発話中は音声だけを控える。
- [x] Appraisal：人物への印象（好意・警戒・信頼・同情・興味・怒り・失望）から、感情の種類と強度を決める。人物に残り、再登場で無言の反応。再開時の想起（Resume）。
- [x] 表現豊かなプロンプトと Commentary。一度の同意で有効化する「一緒に楽しむ設定」と、作品名の提案。
- [x] 実モデル評価 tools/eval：Qwen3.5 4B/2B/0.8B を、固定版の llama.cpp の llama-server で5本のオリジナル題材に対して実行。5回の改善を経て、4B の吹き出しは calm 4件から lively-memory 41件（47場面中）、感情の種類は2から9、ドラマでの過去への言及は0.39、先の展開への言及は0。JSON モードの指定、JSON の抽出、小数の score の整数化など、実モデルで見つかった不具合も修正。
- [x] 内蔵向けの比較：story 欄は 4B でも記入率と人物の再現率が RuleStory を下回るため、story が空なら RuleStory を使う。0.8B と 2B は内容が支離滅裂で繰り返すため、表現豊かな発言を自動で無効化。
- [x] JVM 単体 142件中140件成功（失敗2件はスタブ環境固有の AnimationSpecTest で従来どおり）。Engawa APK ワークフローの Android 15 エミュレーターは c89816a・c8b072c で失敗0（途中の 16bbc34・4ebe3ce の失敗は、Maven の依存解決とアクセシビリティサービスの切断による一時的なもので、再実行で成功）。
- [ ] 人が採点した面白さ、クラウドの大きなモデル、実際の動画・ゲーム・電子書籍、Motorola edge 40 実機。4B に物語記憶を付けた1回の判断は CPU で中央値37秒。

### 引き継ぎ

- 実モデル評価は、コミットメッセージに `[expression-eval]`（全モデル）か `[expression-eval:4B]`（1モデル）を入れて push すると、`.github/workflows/engawa-expression-eval.yml` が実行される。結果は Artifact の report-*.md と turns-*.json。Hugging Face が 429 を返すことがある。
- 話し方の閾値は CompanionPolicy（lively 分岐）、感情の規則は Appraisal、発言の整形は Commentary にまとまっている。変える前に ExpressionTest と tools/eval で比較する。
- 次の候補：人による A/B 採点、クラウドモデルでの story 欄の品質、Motorola edge 40 での内蔵 4B の遅延測定、皮肉など規則で読めない感情表現の扱い。

## 予想と答え合わせ・共同体験の日記・生活サポート（feature/daily-life）

起点は integration/engawa-experience（PR #4、dd90dcb）。PR #4 に未収録だった物語記憶の続き（c8b072c、aa6f866）を取り込んだ。仕様は Issue #5 と `.kiro/specs/daily-life/`。新しいフレームワーク、DB スキーマの変更、新規素材、VOICEVOX は追加していない。指さしは未実装。

- [x] 予想（Predictions）：観察 AI の任意の predict を端末で検証して記録し、後の画面だけで的中・外れ・部分的中を決める。決着しない予想は判定不能。結果は Appraisal.Feeling として Mood と表情に渡す。巻き戻し中は後で立てた予想を AI に渡さない。
- [x] 日記（Diary）：その日の作品の出来事・Engawa の気持ち・利用者の感想・予想・承認済みの記憶・利用時間の合計だけから、東北イタコの言葉で書く。1日1回の任意の書き直しは記録外の語があれば捨てる。訂正・検索・削除の画面、作品・記憶・感想の削除の連鎖、翌日のプロンプトと会話パネルでの参照。
- [x] 生活サポート（LifeSupport・UsageReader）：使用状況へのアクセスを許可した場合だけ、端末内で分類別の利用時間を集計し、夜更かし・長時間の動画やゲーム・脱線・休憩不足・連敗に声をかけ、勉強と目標達成を褒める。AI は呼ばない。段階、間隔、1日の上限、「今日は不要」、休日、試験に対応。画面消灯は利用に数えない。
- [x] 人格（PersonaLines・CharacterProfile）：判断と口調を分離。東北イタコを面倒見のよい姉に変更。
- [x] JVM 試験 179件中177件成功（新規 32件。失敗2件は従来どおりスタブ環境固有の AnimationSpecTest）。Engawa APK ワークフローの Android 15 エミュレーター試験は 500d77c・8054cc3・4fa4ea7 で失敗0（新規 DailyLifeTest 2件を含む）。
- [x] 実モデル（Qwen3.5 4B、tools/eval）：3回実行。発言の未視聴の展開への言及は0、日記の書き直しで記録外の語は0。4B の予想の多くは疑問や言い直しで、除外規則を追加した。採用された予想は抽象的で、端末による判定は0件（誤判定も0件）。詳しくは EXPRESSION_EVAL.md。
- [ ] 実機（Motorola edge 40）：UsageStats の精度、声かけの頻度と受け止め方、電池。端末は未接続。
- [ ] クラウドの大きなモデルでの予想の具体性と答え合わせの発生率。API キーが無く、GitHub Models は評価に使える応答を返さなかった。

### 引き継ぎ

- 入口：観察の判断後に MuseOverlay が NarrativeMemory.apply(…, checks)（作品あり）または observeApp（作品なし）で答え合わせを行い、その後 predict で新しい予想を記録する。生活サポートは MuseOverlay.dailyTick（3分ごと、画面点灯中のみ）→ lifeTick → UsageReader.read → LifeSupport.check → deliver。日記は同じ tick の writeDiaryIfDue。
- 設定キー：lifeSupport（0〜3、既定0）、bedHour（既定24）、diary、wellbeing（日ごとの集計 JSON）、diaryTried。予想は narrative 表の "predictions"、日記は "diary:YYYY-MM-DD"。
- 規則を変える前に PredictionsTest・LifeSupportTest・DiaryTest を先に変え、`[expression-eval:4B]` で実モデルの指標（EXPRESSION_EVAL.md の「予想と日記」）を比較する。
- 次の候補：予想を具体的な行動（「〇〇が△△する」）に限るよう 4B に例を示す、クラウドモデルでの比較、実機での声かけの感じ方の聞き取り、任意の指さし。

## 共同生活・知性・人格の拡張（feature/shared-life）

起点は feature/daily-life（PR #6）。Issue #5 の追加採用記録3件に沿って、PR #6 に無い部分を足した。UI は Astra が担当するため、画面は変えずにデータ接続（CompanionData、ASTRA_INTERFACE.md、合意待ち）を用意した。仕様は `.kiro/specs/shared-life/`。

- [x] 予想の考え直し：前の予想を書き換えずに revised とし、履歴でたどれる。日記と記憶からの一言にも反映。
- [x] 日記に会話（利用者の発言数と最初の発言。Engawa の答えは引用しない）。
- [x] 生活サポート：声かけへの「あと10分」を一度だけ受け入れる、本人の夜の傾向（いつもより遅い・早く休めた）、区別できないアプリは不明、判断から決める表情、UI からの「今日は不要」。
- [x] 東北イタコに「穏やか・好奇心旺盛」を追加。
- [x] 縁側と常駐で一つの生活と気分（LifeHost）。中断中の小物と進み、読みかけの本は12時間、お茶は30分で冷める。
- [x] 共同鑑賞中の斜め向き、利用者への振り向き、鑑賞再開、画面の変化での覗き込み、アプリ切替の猶予（ViewingPosture。既存素材を回転して表示）。
- [x] JVM 試験 190件中188件成功（新規 11件。失敗2件は従来どおりスタブ環境固有）。Android 15 エミュレーター試験 f2799a5 で失敗0（UI 接続の新規1件を含む）。
- [x] 実モデル（Qwen3.5 4B）：考え直し7件、未視聴の展開への言及0、日記の記録外の語0。端末の判定は0件のまま（EXPRESSION_EVAL.md）。
- [ ] Astra との接続の合意。
- [ ] 実機（Motorola edge 40）：斜め向きの回転の向きと見え方、振り向きの間合い、声かけの受け止め方、電池。
- [ ] 指さし（任意）。

### 引き継ぎ

- 生活の状態は LifeHost が持つ。常駐の onCreate で `LifeHost.life/mood` を受け取り、縁側は `CompanionData.tickHome` を呼ぶ。向きは MuseOverlay.applyPosture で badge.setRotationY に反映し、変化は判断トレース（姿勢）に残る。
- 回転の正負（画面の内容の側へ向くか）は実機で確認していない。逆なら ViewingPosture の angle の符号だけを変える。

### 一時統合 integration/veranda-shared-life
#7 に #6 を含む #8 を接続。LifeHost を共有し、常駐中の非表示側は生活更新後に描画を省略する。日記・生活状況・予想は画面遷移時に取得。実機の消費電力・発熱、操作感は未検証。main 反映は承認待ち。

## 判定の精度と安定性（feature/judgement-and-stability）

起点は feature/shared-life（PR #8）。新しい機能やアニメーションは追加していない。仕様は `.kiro/specs/judgement-and-stability/`。

- [x] 予想の答え合わせを意味で判定（PredictionJudge）：誰が・何を・誰に、した／しなかった／しようとした、地の文か台詞か。言い換え・受け身・反対の出来事・勝負の相手側の勝ち・噂・意図を区別。AI の判定は画面にある決め手の文で確かめ、食い違えば端末を優先。詳細と結果は PREDICTION_JUDGE.md。
- [x] 正解付き題材 51件（規則づくり用33件、確認用18件。確認用の初回は16/18、修正後18/18）。端末のみ・端末＋AI とも 51/51、決着していないのに判定0、取り違え0（模擬・JVM 試験）。
- [x] Qwen3.5 4B で同じ題材を実行（実モデル）：アプリの方式で 51/51。AI のみでは 19/51。AI の誤った判定2件は端末が退けた。2B は判定を書かなかった。
- [x] アプリと同じ流れの再生（4B）：予想45件、採用20件。4B 自身の予想が初めて答え合わせまで進んだ（ゲームの「次のステージへ進む」が STAGE CLEAR で的中）。手での照合では誤判定・判定漏れなし。
- [x] 単体テスト2件の失敗：手元の検証環境（本物の android.jar はすべて "Stub!" を投げる）で、CharacterPack の静的初期化の LruCache が AnimationSpec の検証から呼ばれていたため。CI（AGP の模擬 android.jar）では元から成功していた。画像キャッシュを初回使用時に作るよう分離し、両方で成功。CI は単体テスト結果を Artifact に公開（197件、失敗0、スキップ2）。
- [x] 最適化：
  - 生活サポートと日記が両方オフなら定期処理をしない。日記だけなら30分ごと。設定の変更は即時に反映する。
  - 記憶の削除時、日記はその記憶に触れる日だけを解析する。
  - 会話パネルの日記検索は60日分に限る。
  - 観察1回の判定は、未決の予想3件で0.36〜0.44 ms（JVM の目安）。
  - 予想の指示文の短縮は試したが、4B の予想が39件から16件に減ったため元に戻した。
- [x] Astra との接続：PR #9 の使い方と照合した。縁側を表示中に常駐の更新が止まっても、縁側が生活を進めるよう修正した。縁側に共同鑑賞の向きが残る問題も修正した。PredictionView.rule を追加し、文書とコードを AstraInterfaceTest で照合する。
- [ ] 実機（Motorola edge 40）での実際の字幕・地の文での判定精度。利用者の評価待ち。

### 引き継ぎ

- 判定を変えるときは、先に `tools/eval/predictions/` に題材を足してから規則を変える。確認用の題材は規則づくりに使わない。
- `[prediction-eval]`（または `[prediction-eval:4B]`）をコミットメッセージに入れて push すると、実モデルでの答え合わせ評価が走る。
- デバッグの判断トレースに「答え合わせ」の行が出る。判定の規則と決め手の文が書かれているので、実機評価ではこの行を見る。


### 2026-12-14 · 一緒に過ごす時間（feature/quiet-company）
PR #11 a614cae 起点。生活・会話・日記の既存処理を使用。素材の変更なし。新しい通知、定期推論、永続的な訪問履歴は追加しない。

- 「一緒に本を読もう」「お茶にしよう」「ひと息つこう」などの短い直接の誘いに、その場で応じる。ゲーム・動画への集中や無効設定を優先。読書中のお茶が終わったら同じ箇所へ戻る。生活時計に湯のみとページの動きを合わせ、睡眠中の入眠動作の反復を止めた。
- 返答の一律の興味演技をやめ、短いうなずき・照れ・安心などへ分ける。縁側では起動時と30分以上離れた後、待機中だけ短い無言の挨拶。常駐中の自発質問は返事があるか3分経つまで次を控える。無反応を評価に使わない。
- 直近の日記を無条件に添えず、話題か指定日で選ぶ。日付境界は生活記録と同じ午前4時。削除・訂正は既存の記録を都度参照。小型モデルに直近の会話が届くよう補助情報の順序を変更。
- JVM 214件成功。追加の描画試験は bash tools/render/veranda.sh。試験結果はPR参照。端末での自然さ、会話の品質、消費電力は別途確認が必要。公開CIには素材入りAPKを添付しない。

## PR #14 · 0.4.0-preview

- 5d01723 でアプリの個別許可登録と専用操作画面を廃止。初回の対象範囲と拒否を区別。初期状態だけ積極的。小型内蔵モデル向けの画面情報を短縮し、端末で反復と根拠のない発言を抑制。会話からの操作は確認・中断・結果再観察を維持。
- [APK利用試験の再現と失敗記録](EXPERIENCE.md)。JVM 222件成功、lint 0エラー28警告、通常の Android 15 試験は27成功・0失敗・3スキップ（実モデル画像、実PCM、専用10分試験）。10分試験は別ジョブで実行。Qwen 2B は10分2件で未達。実サービス、再生音込みの連続体験、Motorolaでの速度・熱・電池は未検証。
- 公開版 v0.4.0-preview は 5d01723 を別ジョブ 49391945357 でビルド。再取得し署名とSHA-256、旧公開版とWebP 159点の一致を確認。旧公開版と署名が異なり上書き不可。テスト APK と同じソース、公開ファイル自体のインストールは未確認。次回配布前に継続利用する署名鍵の安全な管理方法を決める。main へはマージしていない。

## 0.5.0-preview
DeepSeek直接画像同意、料金予約と使用量精算、操作候補確認、Android 15レビュー経路を追加。初回JVM 225件成功、lint 0 errors / 31 warnings。実APIはActions run 49473450002でキー未登録のため事前停止。EXPERIENCE.mdの手順で再試験し、内容・遅延・誤認・棄却率・料金を実測する。Motorola実機未検証。

## 0.5.1-preview
実APIでAndroid 15の10分試験を3回完走。比較と残課題はEXPERIENCE.md末尾。配布対象1bf2881。実サービス・実機は未検証。

## Phase 8 · 0.6.0-dev（feature/phase8-autonomous-engine）
`feature/deepseek-vision` e202e14 起点。Issue #5 の 2026-12-16 採用方針。詳細は [PHASE8_REPORT.md](PHASE8_REPORT.md)。

- [x] Stage 0：基準測定（e202e14、この作業環境のクリーンビルド）：JVM 225件成功、lint 0エラー31警告、デバッグ APK 130.6 MB。
- [x] Stage 0：研究成果 daa7c0f を下書きリリース `phase7-backup` の添付から復元（ZIP の SHA-256 はマニフェストと一致、144 ファイル）。Git bundle は未受領のため履歴は復元せず、`cdbc6fc` の上に内容を載せた 300f772 を `research/phase7-restore` と `research/autonomous-engine` に push。研究版 pytest 33件成功。公開前監査で秘密情報・個人情報・権利上の問題なし（SQLite キャッシュは .gitignore どおり除外）。
- [x] Stage 2（81d0f57）：端末内 LLM（llama.cpp/JNI、内蔵 Qwen、モデル取得・管理画面、GGUF 取り込み）を廃止。新モード「端末内のみ」。embedded 利用者は端末内のみへ移行し、クラウドは有効にしない。残ったモデルは確認後に削除。JVM 227件成功、lint 0エラー27警告、APK 107.2 MB。
- [x] Stage 3（e86952a）：5タブ（縁側・思い出・人物・API・設定）と閲覧専用の API タブ。SQLite v4 に試行ごとの使用量（数値のみ）を1行ずつ記録し、重複を防止。未報告の使用量は不明扱い。JVM 238件成功、lint 0エラー27警告、APK 107.2 MB。
- [x] Android 15 エミュレーター（GitHub Actions 49725923531、b33a2dc）：35成功・0失敗・2スキップ（基準 e202e14 は28成功・3スキップ）。既存の不具合 `Store.clearAll()` の PRAGMA 実行エラー（全削除が失敗）を新しい試験で発見して修正（a84a57e）。
- [x] Stage 1（fbe054d、506a466、8919113、83a54ef）：v3（M1〜M10、53 動作の選択、hashed n-gram 埋め込み）を純 Java に移植。採用設定 `v3_optimized_config.json` をそのまま読み込む。観察・Ai（think / reflect）・Mood・LifeEngine・MascotTrack・Store に接続。研究版との比較 1,676 ティックが JVM と Android 15 で完全一致。既定では画面由来の文を保存しない。JVM 263件成功、lint 0エラー27警告。
- [x] Android 15 エミュレーター（GitHub Actions 49738085519、83a54ef）：37成功・0失敗・2スキップ。Android が `UNICODE_CHARACTER_CLASS` を拒否する問題を発見して修正（8919113）。
- [x] Stage 5：開発 APK `Engawa-0.6.0-dev.apk`（107,437,433 B、SHA-256 9f0cf694…6440、この作業環境のデバッグ鍵）。リリースへの添付はこの環境から不可のため作業環境に保管。公開リリースは作成していない。
- [x] 受け渡し（236f295〜b620962）：Actions の Artifact に APK・SHA-256・署名証明書・素材条件を置く（リリース添付に依存しない）。継続署名は Secrets の専用鍵で、Gradle を実行しないジョブが署名する。鍵は利用者の登録待ち（この環境からは Secrets API が 403）。旧版4つはすべて実行ごとの使い捨てデバッグ鍵で、再利用不可。手順は [SIGNING.md](SIGNING.md)。
- [x] 0.5.1 からの更新検証（Actions 49745676455）：公開中の 0.5.1 APK と 0.5.1 自身のコードで作ったデータで、別の鍵の拒否、同じ鍵の更新（データ・設定・権限・予算・端末内のみ・モデル削除の確認）、強制停止後の人格状態、再インストールと JSON 取り込みがすべて成功。通常の Android 15 試験は 37成功・0失敗・2スキップ。Artifact の APK は SHA-256 f25e5e3f…5d38a7 を照合済み。
- 未検証：実機（表示・更新インストール・電池・発熱・メモリ、v3 の反応の自然さ）、実 DeepSeek API での v3 と使用量記録、端末内のみの体験試験。公開中の 0.5.1 とは署名が異なり上書き不可。

## Phase 8 継続：物語記憶との統合・新しい評価データ・統合試験（feature/phase8-integration）

基準は PR #16（05fb596）。詳細は PHASE8_REPORT.md §11。

- [x] 研究版の整合（CI 測定）：研究ブランチで pytest 33件、比較データ838ティックを作り直して差0、採用設定はバイト単位で同一。添付 ZIP の再照合は、この環境から取得できず未実施。
- [x] 統合（実装済み）：
  - 毎フレーム、端末内で答え合わせ（PredictionJudge）を行う。
  - 物語上の位置・予想の疑問と解決・観測された根拠を v3（M10・M5・M4）に渡す。
  - 思考の応答の予想と判定を、端末で確かめる。
  - 予想の期限を4話にした。再生時刻は v3 に渡さない。
- [x] 新しい評価データを、規則を変える前に固定した（phase8：答え合わせ34件・統合7セッション）。修正に使った後、再検証用の phase8b（30件）と最終の phase8c（20件）を、それぞれ実行前に固定した。
- [x] 最終の未使用データ phase8c（模擬）：正解0.80、誤判定0.05（噂1件）、保留0.15、取り違え0。PR #10 の51件は51/51のまま。
- [x] 統合セッション（模擬・Qwen3.5 4B 実モデル）：静かにすべき段での発言0/43、繰り返し画面での発言・AI 呼び出し0。記憶の確認は、端末のみで2/3、Qwen ありで0/3。推定費用 $0.0074〜0.0078。
- [x] 長時間動作（測定）：8時間・1,440フレーム。エミュレーターで1フレーム平均5.5 ms、CPU 7.5 s、PSS 91→92 MB、v3 の保存状態24 KB。
- [x] 単体テスト272件、Android 15 で40件中失敗0、0.5.1 からの更新は成功。APK は Artifact `Engawa-0.6.0-dev-95ceb93-debug`（SHA-256 794112a6…、一時デバッグ鍵）。
- [ ] 実機、実 DeepSeek（有料実験は承認待ち）、継続署名の鍵の登録、Qwen ありで想起が落ちる原因の調査。

## Phase 8 記憶の想起（feature/phase8-memory、PR #17 の上）

### 工程1：想起精度の低下の原因特定と修正（完了）
- 原因（JVM で再現、`Phase8EvalTest.aCrossWorkInsightNoLongerDisplacesTheSharedExperience`）：M10 の内省が2作品の記憶（灯台守の娘・翡翠駅の車掌）から作った気づきを、内省した時点の作品の記憶として保存していた。数日ぶりの再会では、他作品の内容（切符）を含むその気づきが、実際の共同体験より上位に想起されていた。研究版の M10 のまま（`grounded=false`）なら 2/2 → 0/2 になり、Qwen の実行結果と一致した。
- 修正（`AutonomyMemory.grounded`、Android のみ。研究版と比べる試験では false）：
  - 気づきは、根拠の記憶がすべて同じ作品の時だけ、その作品に属する。
  - 作品を指定した想起では、AI が作った他作品・作品なしの記憶（思考・気づき）を使わない。
  - 気づきは、観測した記憶より下位に並べる（思考と同じ減点）。
- 試験：JVM 273件すべて成功。研究版との比較（parity）も一致。
- 残課題：長時間鑑賞で「航海日誌を見つけた」場面が、どの方式でもエピソード記憶にならない（M1/M10 の採否の問題で、AI の思考とは無関係）。未着手。
- 次の手順：工程2（下記）。

### 工程2：実 DeepSeek での統合セッション（1回目完了、CI 49778096472、00e7300）
- 実測：2パス44回、平均1.7秒、入力55,892トークン（キャッシュヒット率0.55）、出力10,103トークン、費用 $0.0199（ピーク単価で計算した上限側の値）。
- 静かにすべき段での発言 0/43、繰り返し画面の AI 呼び出し 0、再会の想起 2/2（工程1の修正が実 DeepSeek でも有効）。
- 答え合わせとの矛盾：答え合わせ直後に予想へ触れた発言は1件（「わたくしの予想は外れですわ」）。端末の判定（外れ）と一致し、食い違いは0件。
- 発言7件、平均54文字。具体的な場面・数値・前回の結果に触れていた（全文は Artifact）。

### 工程3：エピソード記憶が残らない原因の特定と修正（完了）
- 原因：v3 の M10 は、重要度が低く人物も話題も無い場面を記憶しない。研究データは各ティックに人物・話題を持つが、端末は物語記憶が既に知っている名前しか渡していなかった。そのため人物紹介の地の文（「時計職人のヨシは…」）が記憶されず、長時間鑑賞の「航海日誌」と phase8m の三作品の想起が失敗していた。AI の思考とは無関係。
- 修正：その画面で読めた名前（RuleStory）も v3 の人物として渡す（`NarrativeLink.Frame.people`）。v3 本体は変えていない。
- 試験：JVM 274件すべて成功。phase8 の長時間鑑賞の想起 0/1 → 1/1、phase8m 0/2 → 2/2（phase8m は修正に使ったので汚染済み）。
- 最終の独立検証 phase8n（実行前に固定、faa31f19…）：端末のみ 3/3、他作品にまたがる気づきを返すモデルでも 3/3。

- 承認：総額 $1 まで。1回の実行の上限は $0.40（`COST_CAP_USD`。API が返す使用量をピーク単価で計算し、超えそうなら呼ばない）。
- 実行方法：コミットメッセージに `[deepseek-phase8]` を入れて `feature/phase8-**` に push するか、ワークフロー `Engawa DeepSeek phase8` を手動で実行する。キーは Secrets の `DEEPSEEK_API_KEY`。結果は Artifact `Engawa-deepseek-phase8` の `phase8-deepseek-flash.md`。
- 測る項目：自発的発言の全文と自然さの代替指標、AI 呼び出し回数、API が報告したキャッシュヒット率と費用、記憶の確認、答え合わせ直後の発言が端末の判定と食い違うか（`Phase8SessionEval.SAYS_HIT/SAYS_MISS`）。

### 工程4：答え合わせと AI の発言の矛盾（完了）
- 実 DeepSeek の2回目（CI 49779518233、8f13bd0）：55回、入力69,688トークン（キャッシュヒット率0.56）、費用 $0.0244。再会の想起は phase8 2/2・phase8m 3/3・phase8n 3/3。予想に触れた発言3件は、判定済みの結果と一致していた。
- 見つかった矛盾：端末がまだ決めていない予想（前の字幕に主語がある「そして、トウマを裏切った」）について、DeepSeek が「という予想が当たりましたわね」と断定した。
- 修正：未決の予想の結果を断定する発言は表示せず、判断トレースに残す（`NarrativeLink.claimsUnsettled`、`MuseOverlay.performDecision`）。結果は画面の文から端末が決める方針を守る。
- 試験：JVM 275件すべて成功。

### 工程5：実 DeepSeek の3回目・回帰試験・APK（完了）
- DeepSeek（CI 49780952352）：54回、キャッシュヒット率0.63、$0.0224。想起 2/2・2/2・3/3、食い違い0。DeepSeek の累計は $0.067 / $1（上限側の値）。
- CI 49780952386（22e8370）：JVM 275件・Android 15 40件で失敗0、0.5.1 からの更新は成功、APK `Engawa-0.6.0-dev-22e8370-debug`（SHA-256 17a45716…）。詳細は PHASE8_REPORT.md §12。

### 次の作業手順（引き継ぎ用）
1. PR #18（feature/phase8-memory → feature/phase8-integration）を確認する。main へはマージしない。
2. 実機評価の結果を受ける（チェックリストは PHASE8_REPORT.md §10）。
3. 残課題：前の字幕の主語、噂の言い回し、変化の無いゲーム画面での「休憩」の頻度、発言の書き出しの繰り返し。
4. DeepSeek で再評価する場合：`[deepseek-phase8]` を含むコミットを push する（1回 約 $0.02、上限 $0.40/回）。


## Phase 8 Android：知覚・身体・共同鑑賞の改善（feature/perception-integration）

基準は Phase 7 最終 `3887832`。詳細・数値・未検証項目は [PHASE8_ANDROID_REPORT.md](PHASE8_ANDROID_REPORT.md)、研究連携は [RESEARCH_INTEGRATION.md](RESEARCH_INTEGRATION.md)。

- [x] Phase 7 最終検証：61 分 soak（run 50241406802）は成功。14,641 tick、ドロップ 0、PSS 62,014→62,867 KB（+1.4%、鋸歯状）、VAD 平均 1.019 ms、エンジン平均 0.810 ms、エンジン状態 129 KB。finalize の自動転記（`3887832`）を監査し、説明文の重複を修正、監査結果を追記。検証済み APK（`bea2a69`）とコードの整合を確認。
- [x] 音声処理：ASR 遅延・欠落の原因（容量 2 の fan + 容量 4 の backlog、終了時刻スタンプ）を整理。`AudioPipelineStats` で実デコード（SenseVoice）と擬似負荷（合成 sleep）を分離、`AudioVideoClock` と `PlaybackWords.Result` の区間 `[start,end]` で音声・映像の時刻管理を改善。停止ゲート・同意は不変。実モデル `AsrRealDecodeDeviceTest` を追加。
- [x] 身体演技：53 エントリ（52 一意）の動作と素材を確認。`BodyReflex` で意味理解前の即時反応を分離し、画面・音響・感情へ接続。`ViewingPosture.peek` と `WebpMascot.setFacing` で覗き込み・斜め向き・振り向きを改善。`MascotTrack` の最小滞在と `WebpMascot` の 140 ms クロスフェードで不自然な遷移を抑制。
- [x] 自発的な共同鑑賞：`CoViewingDirector` を `AutonomyHost.step` の後に配置し、読書・勉強の身体優先、短い反応の身体化、反復書き出し/本文の抑制、配信遅延時の割り込みガード、共有記憶に基づく発言の通過を実装。研究版 v3 とパリティは不変。
- [x] 製品性能：`CoViewingProductDeviceTest`（31 分、オフライン計数モデル）と `engawa-coving-soak.yml` を追加。API 0 回・費用 $0、遅延・PSS・判断内訳・抑制件数を記録。実機手順は `RESEARCH_INTEGRATION.md` に用意。
- [x] GPU 研究連携：`PerceptionBackend` の検証・出所メタデータと `PerceptionBackends` の fail-closed ゲートを追加（未検証モデルを自動採用しない）。研究側の Colab 作業と重複しない契約を文書化。
- [x] 検証：JVM 364 件成功（`CoViewingScenarioBenchTest` を含む。検証済み APK 実行時は 363 件）、Android 15 push 回帰 run 50283304553 は 42 passed / 0 failed / 6 skipped、モデル付き workflow_dispatch run 50283897445 は 45 passed / 0 failed / 3 skipped、31 分共同鑑賞 trial run 50283304848 は成功（620 フレーム、spoken 1、memoryBackedKept 1、エンジン平均 0.867 ms、PSS 32,708〜37,213 KB、API 0 回・$0）。検証済み APK は `Engawa-0.6.0-dev-11863f2-debug.apk`（SHA-256 `320710f9…e890a`）。継続署名の鍵は未登録のまま。
- [ ] 実機（Motorola edge 40）での実測・実 DeepSeek API の費用/品質・GPU 研究モデルの実機適合は未検証。

## Phase 9 Android：統合認知と表現豊かなコンパニオン（feature/phase9-cognition）

基準は Phase 8 最終 `6a40059`。研究ブランチ（Stage 3/4/5/6）は変更せず、`research/` には触れていない。Stage 6 は `research/perception-stage6` 最終 `4ce1af3` の成果物を確認し、`STAGE6_MODEL_INTEGRATION_GUIDE.md` に受け入れ条件と現状判断（モデル未採用・fail-closed 維持）を記録した。詳細は [PHASE9_ANDROID_REPORT.md](PHASE9_ANDROID_REPORT.md) と各 Phase 9 ドキュメント。

- [x] Phase 0 監査：画面取得（Accessibility＋Window スクリーンショット）/ML Kit OCR/再生音声 `AudioPlaybackCapture`/YAMNet/SenseVoice/Silero VAD/CoViewingDirector/記憶/感情/アニメーション/API 費用/プライバシーの実装状況を分類し、JVM 364 件のベースラインを保存。
- [x] 認知イベント統合：`CognitionEvent`（研究共通フィールド＋observed/inferred/uncertain/retracted）と `CognitionEventBus`（重複統合・時系列・遅延 ASR・期限・矛盾・取消・容量 512）。`MuseOverlay` へ接続。
- [x] 長期記憶：`MemoryArchive` + `MemorySalientIndex`（gzip 非破壊アーカイブ、単一漢数字/アラビア数字/助数詞/固有名詞、選択的再水和、訂正・失効・削除 tombstone、既存行移行）。1,000/10,000/50,000 件ベンチマーク、Store 削除連鎖と接続。
- [x] 動的画面認識：`ScreenChangeAnalyzer`（32×18 輝度グリッド、字幕/HUD/スクロール/カメラ移動/場面転換/静止、変化信頼度、動的間隔提案）を `ScreenAccess`/`MuseOverlay`/`AdaptiveTurbo` の visual/important トリガーへ接続（静止バックオフは既存 `Cognition` の連続不変判定を維持）。Stage 5 の実映像追跡・統合人物追跡は本番採用しない。
- [x] 聴覚・エコー：`AudioEchoGuard`（再生音/マイク/Engawa 発声/環境音、スピーカー 3 秒尾、AEC 可否、相関・音量比・経路・ヒステリシス、マイク未取得フォールバック、身体反応維持）を `PlaybackService` へ接続。現行は再生音のみでマイク入力を新設していない。
- [x] 感情の連続性：`EmotionContinuity`（10 次元、半減期、共存、戦闘履歴に応じた勝利の joy/relief/余韻）を `Mood`/`MuseOverlay` へ接続。
- [x] 非言語リアクション：`BodyPresence`（IDLE/OBSERVE/MAJOR の 3 層、余韻、可変待機間隔、直近反復禁止、出荷済みアニメーションのみ）を `MuseOverlay` へ接続。6 つの共同体験シーンと 30/60/120 分仮想試験を追加。
- [x] API 費用最適化：`ApiCostGate`（重要・新規・矛盾・複雑・記憶・不確実は API、重複画像・同一字幕・既知イベント・明確な非言語反応・単純変化は端末内、周期機会で過剰抑制防止）を `AutonomyHost.model().think` へ接続。API タブへ実測トークン・画像回数・キャッシュ・未報告の区別を追加。
- [x] 保留判断：`UncertaintyPolicy`（人物/発話者不明、画面/音声取得不能、API 遅延、字幕矛盾、未来不明、未検証モデル、低信頼）と `PerceptionIntegration.uncertainty`。推測を確定記憶にしない。
- [x] プライバシー・安定性：既存の同意・`PlaybackGate`・`FLAG_SECURE`・機密判定・停止世代を維持。新しい研究用設定画面は追加せず、`researchPerceptionModules` は既定オフのまま。
- [x] Stage 6 受け入れ準備：`STAGE6_MODEL_INTEGRATION_GUIDE.md` と fail-closed ゲート（`PerceptionBackends`）を維持。蒸留モデル・実映像追跡・未検証研究モデルは採用しない。Stage 6 の `ANDROID_MODEL_HANDOFF.md` を確認し、保留判断 v3 を第一候補、音響 CRNN v2 等は研究試作・非商用ライセンスのため未採用と整理した。
- [x] 検証（コード `bb00ac9`、run 50350908007）：JVM 401 tests / 0 failures / 0 errors / 0 skipped（82 suites）、`lintDebug` 成功（ローカル実行の lint レポート: 0 errors / 27 warnings）、Android 15 エミュレーター 43 passed / 0 failed / 6 skipped（`Phase9DeviceTest` 平均 97.0 µs/frame・最大 17.89 ms、`AdaptiveTurboDeviceTest` 55.657 s を含む）、upgrade-from-051 成功。初回 `974aa93` で見つかった画面変化の初回 STATIC 誤判定（`AdaptiveTurboDeviceTest` 失敗）を `bb00ac9` で修正し再検証した。検証記録・soak workflow 更新 commit `fcdd2f5` の Engawa APK CI run 50355671315 も success（49 tests・0 failed・6 skipped、`AdaptiveTurboDeviceTest` 55.64 s）。
- [x] 長時間試験：31 分共同鑑賞 trial を 2 回成功。初回 run 50347904255（commit `974aa93`）は 620 フレーム、spoken 1、memoryBackedKept 1、エンジン平均 1.1184 ms / 最大 9.350 ms、モデル要求 50・API 0 回・$0、PSS 35,264→37,285 KB（+5.7%）。修正後 再実行 run 50355671134（commit `fcdd2f5` = アプリコード `bb00ac9`）も成功し、620 フレーム、spoken 1、memoryBackedKept 1、エンジン平均 0.7119 ms / 最大 5.572 ms、モデル要求 44・API 0 回・$0、PSS 35,264→36,989 KB（+4.9%）。成果物 `Engawa-phase9-soak-results`（`coving_progress` 30 件（minute 1〜30）、`coving_final`、test XML）。
- [x] APK 署名・整合性：run 50350908007 の `Engawa-0.6.0-dev-bb00ac9-debug.apk`（107,651,388 bytes、SHA-256 `66451802edc949947b415ffc966498522424dc78de2219a810faf601ab67b6c4`）は `.sha256` と一致し、apksigner で v2 署名検証成功（Android Debug 証明書 SHA-256 `fa3c24e4…2252e9`）。継続署名秘密鍵は未登録のため `release-signed-apk` は `signed=false` でリリース署名 APK は未生成。
- [ ] 実機（Motorola edge 40）での実測、実 DeepSeek API 費用・品質、Stage 6 実モデル、実マイク/AEC の挙動は未検証（`DEVICE_TEST_REPORT.md`）。

## Phase 10 Android：研究統合・品質修正・実行時最適化・E2E 検証（feature/phase10-integrated-companion）

基準は Phase 9 最終 `19bef4615dfadc61d0ce61494bfcbe2c0b885066`。研究ブランチ全体のマージ・PC 連携 (#20)・
VOICEVOX/端末内汎用 LLM/有料 API 依存・公開リリースは行っていない。参照研究 SHA はすべて一致確認済み
（stage7 `3c7b114…`, episodic `49727d0…`, personality `251edd1…`, runtime `73e3a1c…`, quality `a355cb5…`,
long-video `669436f…`）。詳細は [PHASE10_ANDROID_REPORT.md](PHASE10_ANDROID_REPORT.md) と各レポート。

- [x] Phase 1 重大不具合 4 件 + 品質ラボ指摘（`31b7473`）：F-001 AudioEchoGuard 900 ms ホールド期限切れ・
  マイク損失クリア、F-002 MemoryArchive の永続 `next_id` で墓標との ID 衝突解消、F-007 プライバシー fail-closed
  （常時拒否: パスワード管理/2FA/SMS/IME/システム、ワイルドカード時拒否: 金融/決済/証券/暗号資産/メール/政府、
  IME 検出・`observe` ゲート・`privacyGeneration` キャッシュ無効化・機密テキストの画面/音声/記憶/ログ防御）、
  Runtime F1 `AudioPacing` 消費。F-003〜F-018（NarrativeRecall 容量、勝敗判定の曖昧語/否定/字幕、HP/ボス警告、
  アニメーション一意 53 件、ヒューリスティック確定記憶禁止、カウンター制約/フォールバック走査、PersonaLines 口調、
  単一漢字検索）。回帰テスト `Phase10RegressionTest` 14 件。→ [CRITICAL_BUG_FIXES.md](CRITICAL_BUG_FIXES.md), [PRIVACY_AUDIT.md](PRIVACY_AUDIT.md)
- [x] Phase 2 長期記憶統合（`105a24c`）：`dev.engawa.episodic` 23 クラス移植（JDBC を除く）+ `AndroidSqliteStore`
  （別 DB `episodic-memory.db`、gzip コールドチャンク、再水和、`eraseAll`）、`LegacyMemoryMigrator`
  （トランザクション/ロールバック/チェックポイント再開）、`CompanionMemory` 単一ワーカー・ミラー・
  検索モード `legacy`（既定）/`episodic`/`shadow`・関係サマリ・自発想起候補・削除整合性。
  `MuseOverlay`/`ChatPanel`/`MainActivity`（人物・思い出タブ）/`AutonomyHost`/`Store.memoryArchive()` に配線。
  JVM: `EpisodicEngineJVMTest` 11、`MemoryMigrationTest` 4。→ [MEMORY_INTEGRATION_REPORT.md](MEMORY_INTEGRATION_REPORT.md)
- [x] Phase 3 人格・会話ガード（`f83b8e0`）：`ConversationGuard`/`PendingSpeechQueue`/`StanceLedger`/
  `PersonalityLayer`、プロンプト 8 モジュール+7 スキーマ、`PersonalityPromptAssembler`（`base_persona` 先頭固定）。
  `AutonomyHost` が実行時 v3 に既定接続（`personalityLabBudgets`/`PendingQueue`/`Silence`）、`Ai.java` の think/chat
  プロンプト、`ChatPanel` のチャットガード・関係サマリ。パリティ経路は層未接続で不変。JVM `PersonalityGuardTest` 7。
  → [PERSONALITY_INTEGRATION_REPORT.md](PERSONALITY_INTEGRATION_REPORT.md)
- [x] Phase 4/5 Stage 7・長編動画（`aa70e5e`）：`JudgementV4` Java 移植 + `JudgementV4Gate`（既定 legacy/shadow/v4）、
  `HgbScreenChangeModel`（40 件一致、誤差 < 5e-4）+ `Hgb7Shadow`（`hgb7Shadow` 既定 OFF の opt-in shadow）、
  `CommonEvent` v1、`NarrativeEventProfile`（因果/伏線/予測を inferred 強制）、`EventTimeline`（gzip JSONL、
  未来拒否、訂正・撤回、プロンプト重複除去・低信頼音響除外）、`Stage7ModelPolicy`（制限重み・静的 INT8 非同梱）。
  JVM `Stage7JudgementHgbTest` 6、`TimelineProfileTest` 6、`Stage7AdoptionPolicyTest` 2。
  → [STAGE7_INTEGRATION_REPORT.md](STAGE7_INTEGRATION_REPORT.md)
- [x] Phase 6 実行時最適化（`aab8a46`、修正 `6091577`/`e0fd6e0`/`8363880`）：`RuntimeFlags` 14 フラグ。
  `AdaptiveTurbo` preview/commit 分離、先端デバウンス、A11y 250 ms 合流（異なるパッケージを順序保持）、
  `RuntimeBudget`（FULL/LIGHT/MODERATE/SEVERE、60 秒回復、描画上限、YAMNet 間隔、ASR priority/off）、
  `WebpMascot` dirty/cadence、通知重複排除、OCR 静的再利用（フル解像度面積平均 32×18 シグネチャで字幕変化を検出）、
  playbackSafe 1 秒キャッシュ、音声ブロックプール、VAD 無音ゲート、YAMNet/PlaybackWords バッファ再利用、
  音声エンジン 300 秒保持、3 秒ポーリング + `kick()`、画面 ON 即時再開。画面バッファ再利用は実装済み・既定 OFF。
  TFLite XNNPACK の WHPX エミュレーター SIGSEGV をエミュレーター限定無効化で回避。
  JVM `RuntimeOptimizationTest` 4。**研究の 43% 削減は処理・描画負荷の削減率であり電池削減ではない。**
  → [RUNTIME_OPTIMIZATION_REPORT.md](RUNTIME_OPTIMIZATION_REPORT.md)
- [x] E2E ハードニング・Lint・CI 安定化（`c86d4e2`/`71587ab`/`28a58ee`/`8363880`/`10dacab`）：全削除・削除整合性、
  v3 物語想起配線、明示 WIN/LOSS 身体反応、字幕内台詞の結果誤認防止、字幕発話と音声の矛盾検出、1 漢字検索、
  lively 時の利用者発話中バブル保留、`MicInput`（プッシュ・トゥ・トーク時のみ、`RECORD_AUDIO` 明示確認で fail-closed）と
  `echoAllowsSpeechOutput`、lint（`MissingPermission`/`ResourceType`）、画面取得の有界再試行・テスト待機の
  ポーリング化（アサーション不変）、v3 定期キャプチャでの `AudioPacing` 消費。`Phase10E2ETest` 11。
- [x] Phase 7 E2E・長期・実時間試験：JVM **471 テスト成功**（失敗 0、93 スイート。`Phase10CoViewingDiagnosticsTest` 1、
  `Phase10LongHorizonTest` 3 追加）。端末（新規 AVD `MuseCI10`、Android 15 x86_64）**56 テスト中 49 成功・7 スキップ・
  失敗 0**（`Time: 233.167`）。PCM/VAD/ASR モデルテスト 4 件成功（PlaybackTest 2、SileroVad 1、AsrRealDecode 1）。
  - 仮想 8 時間（JVM）: `normal=73 burst=688 static=8107 slow=732 maxIntervalMs=20000 minBurstMs=1200
    pausedBudgetSteps=0 yamnetSlowedSteps=456 asrPrioritySteps=40`。端末: `runtime8hSlots=9600 ... runtime8hMs=582`。
  - 仮想 30 日（JVM）: 記憶 151 件（hot 96/cold 54）、関係 3 作品・好み 1、タイムライン 32 件、人格予算
    質問 4,320/43,200・称賛 8,640。仮想 365 日: 105 件（hot 64/cold 41、gzip 11 チャンク）、アンカー想起・
    削除維持・スナップショット復元成功。端末 SQLite: 105 件、DB 184,320 bytes、コールド再水和 53 ms、
    再オープン後もアンカー/コールド想起・削除維持。
  - Phase 9 の 31 分トライアル `spoken=1` の原因: オフライン計数モデル（テキストなし）の端末内フォールバックが
    620 フレーム中 1 回（f=132、`CHAT_DELIVERED`）発話したもの。`AudioEchoGuard` はハーネス経路に存在しない
    （`audioEchoGuardUses=0`）。`Phase10CoViewingDiagnosticsTest` で固定。
  - 実時間 15 分トライアル（ローカル）: `Time: 900.596 s`、`frames=300 memoryWrites=15 recallHits=53
    timelineEvents=300 timelineReloaded=300 adaptiveBurst=24 adaptiveNormal=66 adaptiveStatic=210
    engineMeanMs=2.7659 engineMaxMs=35.395 warmPssKb=37127 finalPssKb=39378 actualApiCalls=0`。
  - 実時間 31 分トライアル（ローカル）: `Time: 1,861.086 s`、`frames=620 memoryWrites=31 recallRuns=30
    recallHits=117 timelineEvents=620 timelineReloaded=620 adaptiveBurst=48 adaptiveNormal=138 adaptiveStatic=434
    engineMeanMs=2.5413 engineMaxMs=37.950 warmPssKb=37330 finalPssKb=38517（+3.2%） actualApiCalls=0`。
  - 実時間 61 分トライアル（GitHub Actions run `50449448376`、commit `7eb2ffc`、workflow `Engawa Phase 10 soak`、
    05:33:17Z〜06:37:10Z success、XML 3,660.87 s、artifact `Engawa-phase10-soak-results` id 17296441534）:
    `frames=1220 memoryWrites=61 recallRuns=60 recallHits=237 timelineEvents=1220 timelineReloaded=1220
    adaptiveBurst=94 adaptiveNormal=272 adaptiveStatic=854 engineMeanMs=0.9314 engineMaxMs=10.041
    engineBytes=92235 warmPssKb=36082 finalPssKb=39442（+9.3%） warmJavaKb=3272 finalJavaKb=4144
    warmNativeKb=7021 finalNativeKb=6818 actualApiCalls=0`。ローカル 15 分（900.596 s）・31 分（1,861.086 s）と
    合わせて 15/31/61 分の 3 トライアルすべて成功。
  → [END_TO_END_TEST_REPORT.md](END_TO_END_TEST_REPORT.md), [DEVICE_TEST_REPORT.md](DEVICE_TEST_REPORT.md)
- [x] 独立品質評価ラボ再実行（Phase 10 = `828cc70`、自己テスト 11/11、298 秒）：能力別 視覚 98.9 / 音声 100 /
  時間同期 100 / 自発発話 100 / 長期記憶 100 / 人格 100 / 感情 100 / 非言語 99.7 / API 100 / プライバシー 99.3 /
  安定性 100 / 会話（代理）83.0。561 シナリオ完了・例外 0・発話期待 540/540・保留遵守 164/164。
  プローブ不一致 46 中 7（Phase 8 の 24 から減少）で、残りは金融アプリ明示許可のポリシー差 1 件と、
  旧 1 引数 `BodyPresence.tick(Inputs)` が勝敗を推測しない E2E 修正による 6 件。品質ラボ指摘 F-003〜F-008/F-015/
  F-016/F-017 のプローブは Phase 10 で通過。長期 365 日: 記憶 4,470・アクティブ 500・想起 2,190 回全ヒット。
- [x] CI：run `50445664649`（`10dacab`）全 4 ジョブ成功（JVM 467、Android 48+6）。run `50446253905`（`828cc70`）全 4 ジョブ
  成功（JVM 471、Android 49+7、`Phase10LongHorizonDeviceTest` 成功）。run `50449448237`（`7eb2ffc`、soak workflow 追加）
  全 4 ジョブ成功。`release-signed-apk` は secrets 未登録のため `signed=false`（リリース署名 APK なし）。
- [x] 検証済み APK（run `50446253905`、commit `828cc70`）: `Engawa-0.6.0-dev-828cc70-debug.apk`、
  **108,261,032 bytes**、SHA-256 **`8726da4a6019bb5ac1b88fc773d6af0801738df048d13ffd399f80d4741b4916`**（`.sha256` 一致）、
  apksigner v2 署名検証成功（Android Debug 証明書 SHA-256 `493533dd…8562b`、RSA 2048、実行ごとの一時デバッグ鍵）。
  Phase 9 APK（107,651,388 bytes）比 +609,644 bytes（+0.57%）。文書コミット `c04b6fd` の CI run `50459194868`
  （2026-12-19T07:20:13Z〜07:25:48Z）は全 4 ジョブ成功、artifact `Engawa-0.6.0-dev-c04b6fd-debug.apk`
  （id 17298690190、zip 47,693,438 bytes）は **108,261,032 bytes、SHA-256
  `2db6568000c61e1f1e5d5ab2e72aa10a4c28eecd1fd8df81139e05e9db2ebe62`**（`.sha256` 一致）、apksigner v2 署名検証成功
  （デバッグ証明書 SHA-256 `17703694…94c0`、RSA 2048）。文書・検証記録・採用分類は各レポートに記載。
- [ ] 実機（Motorola edge 40 / Android 14+）未検証：実機 OCR/ASR/VAD/YAMNet 速度、実マイク/AEC、`AudioPlaybackCapture`
  のアプリ別可否、電池・発熱・FPS、実時間 30/60 分、実 SQLite 長期性能。実 DeepSeek API は 0 回・$0 で未検証。
  HGB7/エピソード検索/JudgementV4 の実データ精度と継続署名鍵の登録も未実施。

## Phase 11 Android：研究成果の段階的統合と実機検証準備（feature/phase11-research-integration）

基準は Phase 10 最終 `594d01b`（コードは `c04b6fd` と同一、JVM 471 テスト、Android 15 端末 49 成功 / 7 スキップ / 失敗 0、61 分 soak 成功、APK SHA-256 `2db65680…ebe62`）。研究ブランチは参照のみで変更せず、必要なコード・資産を手動で移植・検証した。詳細は [PHASE11_ANDROID_REPORT.md](PHASE11_ANDROID_REPORT.md)、採用・保留・不採用の一覧は [PHASE11_RESEARCH_ADOPTION.md](PHASE11_RESEARCH_ADOPTION.md)。

- [x] **A. 長期記憶（episodic-memory-stage2）:** Stage 2 エンジン 34 クラスを移植（`JdbcSqliteStore` を除く）。stemming・日本語形態素・同義語・質問分解・hashed embedding・RRF・凍結 reranker、`GroundingVerifier` による根拠不足時の保留、コンパクト chunk postings + int8 重心ベクトルを `AndroidSqliteStore`（DB v2）へ実装。Phase 10（v1）DB は onUpgrade + `reindexColdIfNeeded` で再索引。`CompanionMemory` は保留理由と shadow 集計を記録し、プロンプトで推測補完を拒否。**既定検索は legacy のまま**（`episodic` / `shadow` はオプトイン）。公開実データの過剰保留（LoCoMo over-abstention .328）と 100k 検索 p95 未達（研究 JVM 252ms / capacity profile 81ms）のため全面置換しない。
- [x] **B. 世界モデル（dynamic-world-belief-lab）:** Java コア 9 クラス（`dev.engawa.world`）を移植。`WorldModelSession` が許可・同意済み観測を正規化イベント化し `NarrativeMemory` の `world:v1` に永続化（600 イベント上限・バッチ剪定・再起動再生）。信念更新・事実/推測分離・矛盾検知・複数仮説・因果候補（断定しない）・未回収伏線・予測台帳（Brier/error memory）を v3 プロンプト文脈と端末内自発考察へ接続。作品削除・テキスト削除・全削除（epoch ガード）で再出現しない。
- [x] **C. 人格・自発的行動:** 反迎合ガード（内容のない絶対同意・追従を抑止/書換え、実質のある意見は保持）、`ReflectionTiming`（発話中/対話中/緊張/省電力/90 秒間隔/同一話題 5 分/10 分 2 回）、`PersonalAdaptationPort`（将来の個人適応モジュール用インターフェース、既定 NEUTRAL で Phase 10 挙動不変）、非言語ヒントを既存アニメ ID（`curious_lean`/`look_around`/`emotional_silence`/`nod`/`head_bob`）へ対応。東北イタコのプロンプト・口調を維持。
- [x] **D. 知覚モデル受け入れ:** `PerceptionModelAcceptance`（fail-closed）。既定 ON は既存検証済み経路（ML Kit OCR / ScreenChangeAnalyzer / Silero VAD / SenseVoice int8 / YAMNet / UncertaintyPolicy）のみ。Stage 8 研究モデル（HGB8・CNN 変化検出・ActiveGaze・固定 6 フレーム・Conformer-lite MTL・AST/CLAP・YOLO11s/MOT17・ReID・Whisper-small・Temporal Scene Graph）は精度/ライセンス/実機未検証のため不採用または保留・非同梱・既定 OFF。禁止重みなしをアセットテストで強制。新規既定モデルなし。
- [x] **E. 実機性能・長時間:** Phase 10 最適化（AdaptiveTurbo / OCR 再利用 / 音声バッファ再利用 / RuntimeBudget / 描画制御）を維持。`WorldModelSession` 600 イベント上限、`ReflectionTiming` ローリング窓等の有界性を追加。JVM 仮想 30/60/120 分の `Phase11LongRunTest` で worldEvents ≤ 600・プロンプト ≤ 1,200 文字・記憶 hot 上限・reflection レート上限を確認。Phase 10 の 61 分 CI soak（run `50449448376`）は成功済み。Phase 11 ローカル 30 分実時間トライアル: **成功**（30 分、OK 1 test、`frames=600`、`recallRuns=29 recallHits=29`、`memoryWrites=30 memoryFailures=0`、
  `engineMeanMs=2.1059 engineMaxMs=21.822`、`actualApiCalls=0`、`spoken=0`、PSS 40,893→43,022 KB（+5.2%）、
  `timelineEvents=600 timelineReloaded=600`。コード `25355ec` 相当、Android 15 エミュレーター、オフライン計数モデル）。
- [x] **検証（ローカル）:** JVM **100 スイート / 517 テスト / 失敗 0 / エラー 0 / スキップ 0**（Phase 10 471 + 新規 46）。`lintDebug` 成功（0 errors / 40 warnings）。Android 15 エミュレーターで `Phase11MemoryStage2DeviceTest` **4/4 成功**、`Phase10MemoryDeviceTest` **3/3 成功**。CI 失敗で見つけた Stage 2 の助数詞不整合（月/週、空白付き助数詞）を `1a71565` / `25355ec` で修正し回帰テストを追加。
- [x] **CI・APK:** CI run `50467956328`（最終コード commit `25355ec`、2026-12-19T08:57:27Z〜09:03:07Z）は全 4 ジョブ成功：JVM **517 テスト**（100 スイート、失敗 0）、lint 成功（0 errors / 40 warnings）、Android 15 端末 **60 テスト中 53 成功 / 7 スキップ / 0 失敗**、upgrade-from-051 成功、`release-signed-apk` は `signed=false`。`Phase11MemoryStage2DeviceTest` 4/4 成功。検証済み APK `Engawa-0.6.0-dev-25355ec-debug.apk`（108,573,231 bytes、SHA-256 `4ed38df1…79619`、v2 署名検証成功、デバッグ証明書 SHA-256 `b81d0d30…2911`）。
- [x] **ドキュメント:** `PHASE11_ANDROID_REPORT.md`、`PHASE11_RESEARCH_ADOPTION.md`、`PHASE11_DEVICE_TEST_PROCEDURE.md`（Motorola edge 40 手順）、`PHASE11_REPRODUCE.md` を追加。
- [ ] **実機（Motorola edge 40 / Android 14+）未検証:** `PHASE11_DEVICE_TEST_PROCEDURE.md` に沿って、実 SQLite 移行・世界モデル永続化/全削除、実マイク/AEC、再生音キャプチャ、実 OCR/ASR/VAD/YAMNet 速度、30/60/120 分実時間、電池・発熱・メモリ・描画を測定する。実 DeepSeek API は 0 回・$0 で未検証。Stage 2 既定切替・Stage 8 モデル採用は保留。


## Phase 12 Android：個人適応・永続化/削除整合性・共同体験品質・Stage 9 準備（feature/phase12-personal-companion）

基準は Phase 11 最終 `1c91ef1`（JVM 517 テスト、Android 15 エミュレーター 60 中 53 成功 / 7 スキップ / 失敗 0、CI run `50467956328` 全 4 ジョブ成功、APK SHA-256 `4ed38df1…79619`）。研究ブランチは参照のみで変更せず、`main` へのマージは行わない。

- [x] **A. 個人適応（cognitive-intelligence-lab）:** 研究の `PersonalAdaptation.java` を `dev.engawa.cognitive.adapt` へ移植し、`EmaStrategy(0.25, 0.20)` + `Controller` を採用（drift 回復 8 日・遅延精度 1.000 の研究結果）。`AdaptiveProfile` が `PersonalAdaptationPort` を実装し、`adaptationEnabled`（既定 false）のオプトインで動作。明示設定優先、未知の棄権、沈黙・無反応の非学習、明示的好み・話題・頻度・詳しさ・集中時・訂正を対象。`AdaptationSignalParser` で明示信号のみ抽出。
- [x] **B. 永続化・削除整合性:** 学習内容・明示設定・根拠・hidden・pause を `adaptation:v1` に保存し再起動後も継続。単一記憶削除・作品削除・全削除で個人適応・意見台帳/ledger・予測根拠・世界モデル予測/伏線を削除/再計算。`AutonomyHost.forgetStoredWork/forgetStoredText` と `NarrativeMemory.forgetStoredText` を追加し、overlay 非稼働時も保存済み `autonomy:v3` / `predictions` を同期削除。`clearAll` は `clearEpoch` と prefs 消去で再出現を防止（opt-in も既定 OFF へ戻る）。
- [x] **C. UI:** 既存「人物」タブに「あなたに合わせた接し方」カードと `adaptationSettings()` サブ画面を追加（オン/オフ、一時停止/再開、全消去、3 スタイルの明示選択・自動学習へ戻す、話題の好みの根拠表示・好き/苦手訂正・忘れる・明示追加）。設定タブ・設定項目は増やしていない。
- [x] **D. 共同体験品質:** Phase 11 の `spoken=0` をオフライン計数モデルの空応答＋端末フォールバック 1 件の `PERSONALITY_TEMPLATE_PREFIX` 抑制として分離（`CoViewingDirector` 調整 0）。世界モデルの信念更新/矛盾/予測的中・失敗/伏線回収/問い解決/重要人物再登場を既存アニメーション（`realization` / `debate` / `nod` / `emotional_silence` / `curious_lean`）へ対応付け、`MuseOverlay` で発話抑止時も身体反応を実行。`Predictions` の HIT/MISS を世界モデル台帳へブリッジ。仮想 30/60/120 分試験（`Phase12CoViewingLongRunTest`）成功（有界性・予測・伏線・反射抑制・`timingScale=1.35`）。
- [x] **E. Stage 9 準備:** リモートに Stage 9 研究成果物なし（`cognitive-intelligence-lab` `6b18f76`、`continuous-independent-audit` `b8cc166`、`active-perception-stage8` `89138cc` を再確認）。`Stage9ModelContract` を追加し、feature flag `stage9Models` 既定 false、fail-closed ゲート（flag・登録・同梱・ライセンス・端末検証・バージョン・SHA-256 一致）を `Ai` のチャットモデル選択に接続。候補はすべて非同梱・未検証のため常に既存フォールバック。全面置換なし。
- [x] **F. 実 DeepSeek API 評価ハーネス:** `DeepSeekApiEvaluationPhase12Test` で 10 ターンの自然さ・人格・物語考察・長期記憶・迎合耐性・個人適応・実トークン・キャッシュ率・概算費用・発言頻度・レイテンシを計測。モック検証成功（spoken 9/10、cacheHitRate 0.8214、概算 $0.001452、自然さ/人格/迎合 9/9 等）。実 API は `ENGAWA_DEEPSEEK_EVAL_APPROVED=1` + API キー + 費用上限（既定 $0.25）の明示承認後のみで、現時点は `SKIPPED (NO_API_KEY)`・0 回・$0。手順は `API_EVALUATION_PROTOCOL.md`。
- [x] **検証（ローカル）:** JVM **106 スイート / 538 テスト / 失敗 0 / エラー 0 / スキップ 0**。`lintDebug` 成功（0 errors / 40 warnings）。Android 15 エミュレーター `emulator-5556` で `Phase12PersonalCompanionDeviceTest` **3/3 成功**、既存回帰サブセット 7 クラス **18/18 成功**。ローカル debug APK 108,690,309 bytes / SHA-256 `ef898992…e82908`。
- [x] **CI・APK・固定タグ:** run `50477435966`（実装コミット `4c778457b854a6ca30829610e4de28dd3a74f0a6`、2026-12-19T10:40:44Z〜10:46:12Z）全 4 ジョブ成功: JVM **538 テスト**（106 スイート、失敗 0）、lint 0 errors / 40 warnings、Android 15 エミュレーター **56 成功 / 0 失敗 / 7 スキップ**、upgrade-from-051 成功、`release-signed-apk` は `signed=false`。検証済み APK `Engawa-0.6.0-dev-4c77845-debug.apk`（**108,671,593 bytes**、SHA-256 `bc889e1922387c724a4f9f45bc27d7a40e0f53c626388430a2e3aea675459e01`、v2 デバッグ署名、証明書 SHA-256 `6865603b…6e20a`）。固定タグ `phase12-eval-20261219` を文書コミット先頭に付与（Markdown のみ差分）。
- [x] **ドキュメント:** `PHASE12_ANDROID_REPORT.md`、`PERSONAL_ADAPTATION_INTEGRATION.md`、`CO_VIEWING_QUALITY_REPORT.md`、`API_EVALUATION_PROTOCOL.md`、`PHASE12_DEVICE_TEST_PROCEDURE.md` を追加。`RESEARCH_ADOPTION_MATRIX.md`、`DEVICE_TEST_REPORT.md`、`PROGRESS.md` を更新。
- [ ] **実機（Motorola edge 40 / Android 14+）未検証:** `PHASE12_DEVICE_TEST_PROCEDURE.md` に沿って、実 SQLite 再起動整合性、実マイク/AEC、再生音キャプチャ、ゲーム/アニメ/映画/読書/勉強/通常会話、実時間 30/60/120 分、電池・発熱・FPS・PSS を測定する。実 DeepSeek API 評価も別承認後に実施する。

## Phase 13 — Integrated Cognitive Companion（feature/phase13-cognitive-companion、基点 7389280）

- 研究ラボ 
esearch/cognitive-intelligence-lab = 7f4e7ff の Priority 1–6 を、既定 OFF のオプトイン追加層として Android へ接続。既存 WorldModel / StoryGraph / NarrativeMemory / Appraisal / Mood / PersonalAdaptation は置換せず、共通 Ev と event_id 根拠 ID を共有。
- 新規: TruthMaintenanceLayer（JTMS/ATMS-lite + Event Calculus + prediction ledger）、NarrativeUnderstanding（伏線/謎/目的/対立/緊張/回収）、OccAppraisal（OCC 17 感情 → 既存 Feeling/Mood/身体表現）、CognitiveCompanion、KnowledgeCore/KnowledgeGateway（5 層・出所/有効期間/信頼度・reveal_from 防火壁・SQLite scope index・オンデマンド参照）。
- AdaptiveProfile に hash-chain 状態遷移 journal（最大 128）と 
ollbackTo(seq)・pause 永続化を追加。Phase 12 adaptation:v1 旧 JSON 互換・破損時 fail-closed。
- Graph Memory は 100k 目標未達のため既定検索に不採用。知識ベース全量非同梱。キャラクター・アニメーション素材・既存 UI・有料 API（0 回）は不変。
- 検証: JVM 全 541 tests OK（新規 Phase13 6 含む）。Android 15 エミュレーターで新規 device test 2/2 + 既存主要回帰 18 = 20/20 OK。AssembleDebug 成功（108,755,845 bytes, SHA-256 00dbad8f…e30c）。compileDebugAndroidTestJavaWithJavac 成功。実機 Motorola edge 40・残り端末テスト全件・実ユーザー評価は未実施。詳細 PHASE13_ANDROID_REPORT.md / COGNITIVE_COMPANION_INTEGRATION.md。

### Phase 12 追加：身体性・非言語知能（embodied-intelligence-lab d186021）

- [x] **研究監査:** `research/embodied-intelligence-lab` 固定 `d186021` の必読文書・パッチ・Java 研究コード・30 場面・56 プローブを確認。`patches/evidence.patch` は `BodyReflex`/`BodyPresence` の追加オーバーロードと `BodyEvidenceGate` のみで B〜D は含まない。Phase 12 の既存変更は保持し、研究ブランチは未変更。
- [x] **実装:** `EmbodiedBody`（B 調停＋B+D ハイブリッド：即時ヘッド、D 後続列、注意/視線、残響、活動別アイドル、緊急割込み、RuntimeBudget、未確認推測の棄却、有界キュー/ゲート）、`BodyEvidenceGate`、`BodyReflex`/`BodyPresence` パッチ互換、`WebpMascot` 残響加算と実描画、`MuseOverlay`（勝敗明示・訂正・音響/VAD・世界モデル・予測・再登場・記憶再訪・個人適応・停止/削除/同意撤回フック）、デバッグ開発者設定の 3 フラグ（`bodyLegacyExpression` 既定 ON、`bodyArbitration`/`bodyHybrid` 既定 OFF）。
- [x] **JVM 検証:** 新規 `EmbodiedBodyScenarioTest` 2、`EmbodiedBodySafetyTest` 10、`EmbodiedBodyPerformanceTest` 3。研究 30 場面 56 プローブ: B **54/56**（研究 B と同一、開始 63）、HYBRID **56/56**（開始 91、後続複合 21）。逆転 0・同一証拠再生 0・口形競合 0・連続反復 0・無効 ID 0。重要 15 件で HYBRID の初動は B 以下、研究 D の遅延 4 件（伏線 4,883ms・逆転勝利/再会 633ms・警報後敗北 2,050ms）を 0ms に改善。24h 仮想: HYBRID 開始 24,220（B 17,100）、後続 9,000、event p95 12.9µs、キュー最大 4、ゲート最大 8、停止中発火 0。全 JVM **109 スイート / 553 テスト成功**、lint **0 errors / 40 warnings**。
- [x] **Android 15 エミュレーター:** `EmbodiedBodyDeviceTest` の実 WebP 53 ID/代表 13 描画/口形 `talk_small` 経路、開発者フラグ UI、実 `MuseOverlay` サービスのハイブリッド描画を成功。既存回帰含む 22/22 成功。1 分スモーク（`starts=18 seq=7 lipBodyCallsWhileSpeaking=0 lipDrawMisses=0 attemptsAfterStop=0`）成功。30 分実時間トライアル **成功**（`OK (1 test)`、1,800.023 秒、`events=405 starts=461 seqClips=177 idle=8 duplicates=24 detectedDupes=32 conflicts=27 blocked=25 earlyCuts=4 deferred=1 invalidId=0 maxQueue=4 maxGate=8 attemptsAfterStop=0 stopViolations=0 forbiddenViolations=0 probes=5 draws=15159 renderLoopFps=8.422 drawMeanMs=6.994 drawMaxMs=129.002 maxDrawIntervalMs=16324 lipBodyCallsWhileSpeaking=0 lipDrawMisses=0 lipFramesWhileSpeaking=1259 eventP50Ms=1.1119 eventP95Ms=15.5229 eventMaxMs=291`、PSS 75,178〜103,256 kB、API 0 回・$0）。初回 30 分はテストハーネス側 2 点（イベント下限式・フレーム外の speaking 読取）で失敗し、テストのみ修正（commit `8285aed`、`app/src/main` 変更なし）して再実行。
- [x] **CI・APK・固定タグ（追加分）:** CI run `50487361007`（`8cf33d5`、研究統合本体）と run `50494659321`（`8285aed`、トライアルハーネス修正）がいずれも全 4 ジョブ成功 — JVM 109 スイート / 553 テスト成功（失敗 0・エラー 0・スキップ 0）、lint 0 errors / 40 warnings、Android 15 エミュレーター 59 passed / 0 failed / 8 skipped（`thirtyMinuteEmbodiedRealtimeTrial` は任意フラグ未指定のためスキップ、非トライアル 3 件は成功）、upgrade-from-051 合格、`release-signed-apk` は `signed=false`。両 run とも初回に Maven Central の一時的 HTTP 429 で一部ジョブが失敗し `--failed` 再実行で成功（コード起因の失敗なし）。最終検証済み APK `Engawa-0.6.0-dev-8285aed-debug.apk`（108,720,745 bytes、SHA-256 `71eff5e725898cc80662cff5db011076000aea9d0e3f70f6d6ff7b2442d96520`、v2 デバッグ署名、証明書 SHA-256 `01f9bd5934cef0558812e4d4608a64fa2b7923229aad368414a726cf77f8a17f`、artifact id 17312373938）。固定タグ `phase12-embodied-eval-20261219` を文書コミット先頭に付与（既存 `phase12-eval-20261219` は不変）。
- [x] **ドキュメント:** `EMBODIED_INTELLIGENCE_INTEGRATION.md` を追加。`PHASE12_DEVICE_TEST_PROCEDURE.md` §13、`DEVICE_TEST_REPORT.md`、`RESEARCH_ADOPTION_MATRIX.md` §7.5、`PHASE12_ANDROID_REPORT.md` 追記、`PROGRESS.md` を更新。
- [ ] **実機・人間評価（未実施）:** 新フラグは既定 OFF のまま。Motorola edge 40 で A/B 交互評価、電池・発熱・GPU FPS・自然さ 5 段階・口形/遅延/勝敗誤り 0 を確認し、問題時はフラグを戻す（`PHASE12_DEVICE_TEST_PROCEDURE.md` §13）。

## Phase 14 — Unified Integration & Policy Reliability（`integration/phase14-unified-companion`）

- [x] **ブランチ統合・比較:** `4e84057` と `eb378c5` を `63a01f9` から差分比較。`eb378c5` を構造的ベース（単一 `SpontaneousSpeechIntegration`、文字列 pref、`OccAppraisal.peek`、契約テスト 20 件、正しい `recency_norm`）とし、`4e84057` の DISTILLED 投影は封印ヘルパ `projectForDistilled` とテスト内容のみ統合。重複クラス `SpontaneousSpeechGateBridge`・重複設定トグルは不採用（`BRANCH_RECONCILIATION.md`）。
- [x] **22 特徴量・Stage 8 接続:** `Stage8GateSignals` / `Stage8GateSignalState` / `Stage8RuntimePolicy` を追加し、`SpontaneousSpeechIntegration.features` を Python `features.py` 正本へ一致（`recency_norm=sinceUtterance/90s`、`activity_reading=読書/勉強`、`expectation_gap=abs`、`budget_ok` 残余分数＋preferSilent、OCC は `peek` 読み取り専用、`embodied_ready` は不明/OFF/停止で 0）。`MuseOverlay` で YAMNet・SenseVoice ASR・VAD・ScreenChangeAnalyzer legacy fallback・RuntimeBudget を接続（Stage 8 snapshot は SHADOW 時のみ、S8-CNN/HGB8 重みは非同梱）。`FEATURE_PARITY_MATRIX.csv`、parity 21 ケース最大誤差 0.0000000。UT-03/05〜11/14 をテスト化、UT-01/02/04 はモデル非同梱で未実施、UT-12 は対象外。
- [x] **ポリシー追加評価:** 新規合成 `tuning_eval.csv`（seed 5100）と `final_eval.csv`（seed 6100、非交差）を生成。調整は tuning + 教師 seed 7001/7101 のみ、final は seed 7201 + final_eval + locked 5f7 + original test_clean/dropout で凍結後評価。Hybrid（quiet_suppress / narrative_preserve / ambivalent_downgrade）は final_acc/F1 .8724/.8741、quietFP 0/720、重要見逃し 0、wasted API 111（Legacy .5672/.5008・857、MLP+guard .8540/.8520・quietFP 17・157）。locked 5f7 は .8628/.8646、quietFP 0（MLP 25/720）。音響欠落 final は .8576/.8535。original test_clean は重要見逃し 0（MLP 3.86%）だが Accuracy/F1 は MLP より低い（.9655/.9556 vs .9750/.9682）— トレードオフと合成過適合リスクを明記。Hybrid は封印候補で製品未選択、`SpontaneousSpeechGate` 本体・32 parity は不変（`SPEECH_POLICY_EVALUATION.md`）。
- [x] **身体反応多様性:** `EmbodiedReactionScheduler` と `SpontaneousEmbodiedBridge.deliverNaturally/deliverScheduled` を追加。6 方式比較で `natural_switching`（文脈順ヒント v2、活動別間隔 game 5s / video 5s / reading 30s / study 45s / idle 15s / unknown 30s、既存 53 ID の互換クリップローテーション）が final で全 5 活動目標達成（42.87 / 33.54 / 9.40 / 6.61 / 10.04 回/10min、整合率 1.0、actions 406、最大連続同一クリップ 2、ヒント 4 種・クリップ 11 種）。locked `none` の 181 連続を解消。COOLDOWN_PRESENCE は可視クリップなし、瞬き・呼吸・視線は既存 `idle_alive` 経路を維持。最大連続同一ヒント 60 と locked の study 0 件・game/video 目標外は未達として明記（`EMBODIED_DIVERSITY_REPORT.md`）。
- [x] **SHADOW 安全性・数値ログ:** 既定 LEGACY、SHADOW は debug 開発者設定のみ、DISTILLED は設定から到達不能。`ShadowEvaluationLog`（`engawa-shadow-v1` minimal 17 キー、16 hex session、5 秒相対バケット、activity 列挙、2,000 件/1 MiB、7 日保持、停止/削除/同意撤回/モード OFF/`Store.clearAll` で消去、自動送信なし）を実装。`ShadowEvaluationLogTest` 7 件、公式 `shadow_spec_validate.py` で Java 生成 JSONL `invalid=0`、`Phase14DeviceTest` 3/3。SHADOW 副作用ゼロ（legacy 決定・Gate・OCC `peek` 不変、身体/API 非配送、カウンタのみ）。
- [x] **プライバシー監査（PS-01/02/03）:** `fix/privacy-audit-high3` は remote/local に存在せず。現行コードで PS-01（キーワード限定 `Rules.confidential`・生 PII が観測/記憶/`Ai.online` に到達、`DeepSeekContextBridge` は production 未使用）、PS-02（episodic 非同期消去が kill で復活）、PS-03（wipe 後 `saveNarrative` 復活）が**未修正の High 残存リスク**であることを確認し `SHADOW_PRIVACY_REPORT.md` §5 に記録（PS-04/07 も残存）。
- [x] **Stage 9 引き継ぎ:** `71f58df` 仕様を `7b54684` 最終成果（realtime 15/30/60 の確定値、最終 CU 95.47、SHA256SUMS 184、S8-CNN/HGB8 数値、Conformer 不採用、ゲーム HGB8 禁止）と再照合。`STAGE9_INTEGRATION_HANDOFF.md` に接続点・UT 状態・Stage 9 差替えインターフェース（`acceptVisual`/`acceptHgb8` 世代付き）・実機検証項目・未実装を記載。モデル重みは無条件同梱せず、新規外部依存なし。
- [x] **検証:** JVM **119 クラス / 623 テスト / 失敗 0 / エラー 0 / スキップ 0**（24h 仮想は契約テスト、72h 仮想は `Phase14LongRunTest` 51,840 評価・リセット 17・例外 0）。`lintDebug` **0 errors / 40 warnings**（既存同数）。`assembleDebug` 成功（**108,870,533 bytes**、SHA-256 `56acb4149098968ce8f6e3e47ace3fc34226750bc7f9ac6274f0d152a368f841`）、`assembleDebugAndroidTest` 成功、`:app:compileReleaseJavaWithJavac` 成功。Android 15 エミュレーター `emulator-5556`（AVD `MuseCI10`、競合確認済み）で `Phase14DeviceTest` 3/3＋既存回帰 21/21＝**24/24 成功**。有料 API 0 回・GPU なし。
- [x] **ドキュメント/成果物:** `PHASE14_INTEGRATION_REPORT.md`, `BRANCH_RECONCILIATION.md`, `FEATURE_PARITY_MATRIX.csv`, `SPEECH_POLICY_EVALUATION.md`, `EMBODIED_DIVERSITY_REPORT.md`, `SHADOW_PRIVACY_REPORT.md`, `STAGE9_INTEGRATION_HANDOFF.md`, `REGRESSION_REPORT.md`, `PROGRESS.md`, `RESEARCH_STATE.json`、`tools/phase14/`、検証済み APK（`app/build/outputs/apk/debug/app-debug.apk` および `temp\opencode\phase14\verified_apk\`）。
- [ ] **実機・別承認（未実施）:** Motorola edge 40 未接続。実機でのレイテンシ/RAM/熱/電池・30/60 分連続・実再生音/DRM・実 YAMNet/ASR 校正・SHADOW 実配布ログ・人手評価、Stage 9 モデル導入（UT-01/02/04）、PS-01/02/03 修正、DISTILLED/ハイブリッド/スケジューラ解禁は別承認・別ブランチ。追加研究は開始しない。

## Phase 15 Privacy & Persistence Hardening (`fix/phase14-privacy-persistence`, base `integration/phase14-unified-companion` @ `9b9745e`)

- [x] **PS-01 central sanitizer / PS-05 packages / PS-06 prompt+API filtering:** Added pure-Java `dev.engawa.policy.PrivacySanitizer` (NFKC full-width offset mapping; cards with network+IIN/Luhn/grouped validation; explicit JP/intl phone shapes; email; 12-digit MyNumber with boundary guards; contextual OTP + bare 6–8 digit line with YYYYMMDD exemption; API keys/Bearer/Basic/private keys/assignments/keywords; stable `[REDACTED_*]` markers; 16-hex SHA-256 text hash for tombstones). Wired into `Rules.confidential/redact`, `DeepSeekContextBridge.redactAndClip`, `Store.write/importMemories`, `ContextData`, `Diary`, `EventTimeline`, `WorldModelSession`, `KnowledgeGateway`, `DecisionTrace`, `CompanionMemory` extraction, `ChatPanel` extraction and pure `ApiPayload.build` used by `Ai.online`. `Rules.permittedPackage` always denies dialer/telecom/contacts and non-SMS IM apps under wildcard while preserving explicit finance allow. Synthetic vectors `app/src/test/resources/privacy/synthetic_vectors.json`: **46/46 positive detection (100%), 0/28 false positives (0%)**, 2000-run host JVM corpus (1,597 chars) mean **4.79 ms** / p95 **7.53 ms** / max 54.18 ms (earlier clean runs mean 3.15–3.78 ms, p95 4.30–4.62 ms; GC spike noted).
- [x] **PS-02 / RR-01 durable deletion state:** `Store` schema v5 adds `deletion_state` (`generation`, `episode_wipe_pending`, `work_delete:<gen>`, `entry_delete:<gen>` with 16-hex hash only, `consent_withdraw:<gen>`). `Store.clearAll` commits the wipe marker transaction first (failpoint/injected failure rolls back and throws before any deletion), then clears entries/narrative/api_usage/knowledge_index/prefs and synchronously erases `episodic-memory.db` via `CompanionMemory.eraseAllDirect` even with a blocked worker; `CompanionMemory` startup recovery erases before engine construction, applies markers/reconciles missing Store rows, completes markers only after success, and fences every worker task with captured `clearEpoch`. Empty `memoryArchive()` no longer materializes archive metadata into a freshly wiped store. Work/entry/single deletes and narrative consent withdrawal use durable commit-first markers; double delete idempotent; DB/erase failure throws and keeps fail-closed marker.
- [x] **PS-03 / RR-02 / PS-07 delayed writers:** `Store.narrative()` captures `clearEpoch` + `narrativeConsentEpoch` and checks both atomically with SQLite mutation under the Store monitor. `MuseOverlay` captures `openedEpoch`, adds `canPersist`, `prepareForWipe` (callbacks/receiver/AI/autonomy cancellation without deleting storage early), `clearNarrativeConsent`, and guards debounce, screen-off receiver, `refreshSettings`, `onDestroy`, `saveLife`, `saveWellbeing`, daily tick, diary and AI callbacks; `Mood` and `ShadowEvaluationLog` capture epochs; SHADOW epoch bumped + files cleared on stop/destroy/consent/mode changes.
- [x] **PS-04 / PS-08 / consent withdrawal:** pure-Java `AppWipe` isolates data/life/packs/keys steps with per-step failure reporting and retry; `MainActivity.performDeleteAll` prepares overlay first and synchronously commits `observe/audioContext` withdrawal in `stopAll`; work deletion commits durable marker before local graph removal and cascades by title+work key to timeline/world/autonomy/knowledge/diary/CompanionMemory. Narrative consent withdrawal (`narrativeMemory` OFF) deletes story/bond/predictions/world rows durably with recovery. Stable `work_key/source_ids` column for legacy rows remains a schema-v6 contract item (`PHASE15_MEMORY_DELETION_CONTRACT.md`).
- [x] **RR-03 contract tests (existing path unchanged):** `Phase15ApiReliabilityContractTest` pins outbound redaction, 208-char stable prefix SHA-256 `5cb13c10…`, deterministic `DeepSeekProtocol.request`, single-flight/source contract, `UsageBudget` reserve/finally settle + `ApiUsage` row logging, `CallBudget` behavior, and `DeepSeekContextBridge` **not** wired in `Ai`/`MuseOverlay`. DISTILLED bridge enablement remains an explicit release gate (prefix unification + routing through `Ai.run` budgets/single-flight); SHADOW stays debug-only/network-free.
- [x] **Verification:** JVM **123 classes / 645 tests / 0 failures / 0 errors / 0 skipped** (623 preserved + 22 new). Stock audit privacy probes: pre `9b9745e` 4/4 pass (characterization), post `4112641` 4/4 fail (old residual behavior gone); adapted desired probes **12/12 PASS**. Runtime replay adapted suite **28/28 tests PASS**, **25/25 fault probes PASS** (MEM-02/MEM-03 flipped to desired PASS; pre was 23/25 with those 2 FAIL); 24h virtual (`17280` events, 0 safety violations) and 72h virtual (`51840` events, 0 violations, 11 stop/resume cycles) pass. Dedicated emulator `emulator-5582` (AVD `MuseCI10`, no shared `emulator-5556`): `Phase15DeletionRestartDeviceTest` phase1 `Runtime.halt(0)` process crash + empty pid, phase2 restart recovery **OK (1 test)**; `Phase14DeviceTest` **OK (3 tests)**. `lintDebug` **0 errors / 40 warnings**; `assembleDebug` success **110,671,858 bytes** SHA-256 `1df94a257639bcddae92eb374dc5d49ce152adf0e663fc19205e54373b961f3d`; `assembleDebugAndroidTest` success **2,246,474 bytes** SHA-256 `528d2f127f123de63f2fdd16908bb8db66c72fd93445fe87b118bb14379b74d3`; `compileReleaseJavaWithJavac` success. 0 paid API calls, 0 GPU, no new external dependency, no new normal setting, `LEGACY` default / `DISTILLED` disabled.
- [x] **Deliverables/docs:** `PRIVACY_HARDENING_REPORT.md`, `PERSISTENCE_RECOVERY_REPORT.md`, `PRIVACY_REGRESSION_MATRIX.csv`, `PHASE15_MEMORY_DELETION_CONTRACT.md`, `FAILURE_CASES_AFTER_FIX.json`, `REPRODUCE_PRIVACY_FIX.md`, `tools/phase15/` (adapted audit probe + runtime flip script), `PROGRESS.md`, `RESEARCH_STATE.json`.
- [ ] **Not executed / next:** physical Motorola edge 40 validation (thermal/battery/real OCR/ASR/AudioPlaybackCapture/DRM/human evaluation), real paid DeepSeek API evaluation, full instrumentation soak, personality/shared-memory implementation (contract only), schema-v6 stable work IDs, optional current-input secret warning UI and per-locale phone formats; RR-03 bridge prefix/budget integration only before any DISTILLED network enablement.
