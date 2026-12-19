# Phase 11 実機検証手順（Motorola edge 40 / Android 14+）

- 対象ブランチ: `feature/phase11-research-integration`（検証対象コミットは `PHASE11_ANDROID_REPORT.md` の「独立評価用固定コミット」を参照）
- 目的: エミュレーター / JVM でしか確認できていない項目（実機 SQLite・実マイク/AEC・再生音キャプチャ・電池/発熱/フレーム時間・実時間 30/60/120 分・実画面 OCR/ASR）を Motorola edge 40 で測定し、結果を記録する。
- **注意:** この手順書は未実施の計画である。実施するまで実機性能を実測として報告してはならない。
- 有料 API（DeepSeek）は使用しない。`mode=mock` またはオフライン計数モデル / 端末内モデルのみ。実 API の課金試験は別途承認を得る。
- 端末内の個人データ・画面内容はログへ出さない。スクリーンショットを取得する場合はプライバシーに配慮し、検証用の架空アプリ/フィクスチャのみを使う。

## 0. 準備

- 端末: Motorola edge 40（Android 14 以上）、開発者オプション / USB デバッグ有効、PC と USB 接続。
- PC: `adb`（Android SDK platform-tools 35+）、`apksigner`（build-tools 35.0.0）。
- 検証 APK: CI（Engawa APK）で生成された `Engawa-0.6.0-dev-<commit>-debug.apk` と `app-debug-androidTest.apk`、必要に応じて画面フィクスチャ APK。APK の SHA-256 を `PHASE11_ANDROID_REPORT.md` と照合してから使用する。
- **署名の注意:** CI の APK は実行ごとの一時デバッグ鍵。既に別デバッグ鍵の Engawa が入っている場合は `adb uninstall dev.muse.plus` してから新規インストールする（データは消える）。継続署名の本番鍵は未登録。
- 端末の画面消灯を無効化: `adb shell settings put system screen_off_timeout 2147483647`、`adb shell svc power stayon true`。
- 端末内モデル（Silero VAD / SenseVoice / YAMNet）は初回利用時にダウンロードされる。テザリング/社内 Wi-Fi 等、利用者の同意を得たネットワークで実行する。DRM 保護アプリの再生音キャプチャは取得できない（仕様）。

```powershell
$adb = "adb"
$serial = "<device-serial>"   # adb devices で確認
& $adb -s $serial install -r -t .\Engawa-0.6.0-dev-<commit>-debug.apk
& $adb -s $serial install -r -t .\app-debug-androidTest.apk
& $adb -s $serial shell getprop ro.product.model
& $adb -s $serial shell getprop ro.build.version.release
& $adb -s $serial shell dumpsys battery | Select-String "level|temperature"
& $adb -s $serial shell settings get global window_animation_scale
```

## 1. 記録テンプレート（各試験で記入）

```
日時 / 実施者:
端末: Motorola edge 40 / Android バージョン / ビルド番号:
APK: ファイル名 / SHA-256:
画面状態: 明るさ / リフレッシュレート設定 / 省電力モード / テザリング有無:
開始時電池残量・温度 / 終了時電池残量・温度:
結果: 成功・失敗（失敗は再現手順と logcat）
体感: 発熱（ぬるい/熱い）、カクつき、通知の邪魔さ、会話タイミングの自然さ
```

## 2. 端末テスト（自動）— 最優先

CI と同じ計装テストを実機で実行する（フィクスチャは `engawa/ci/pcm-fixture.sh` の手順で配置）。

```powershell
# 例: Phase 11 の Stage 2 記憶 + 世界モデル + 既存 Phase 10 記憶テスト
& $adb -s $serial shell am instrument -w -r `
  -e class "dev.muse.plus.Phase11MemoryStage2DeviceTest,dev.muse.plus.Phase10MemoryDeviceTest,dev.muse.plus.Phase10LongHorizonDeviceTest" `
  dev.muse.plus.test/androidx.test.runner.AndroidJUnitRunner

# 既存回帰（時間がかかるが必須）: 全端末テスト
# CI と同じ引数・フィクスチャ条件で実行し、成功/失敗/スキップ件数を記録する
```

合格基準:
- `Phase11MemoryStage2DeviceTest`: 4/4 成功（compact chunk index / cold recall / reopen / Stage 1 DB 昇格再索引 / grounding abstention / 世界モデル永続化と clearAll fail-closed / 作品削除）。
- `Phase10MemoryDeviceTest`: 3/3 成功。
- 既存端末テスト: 失敗 0（スキップは引数・モデル依存のみ）。
- 実機 SQLite で 3 回連続再起動しても削除済み記憶・世界モデル行が再出現しないこと。

## 3. 手動シナリオ

### 3.1 プライバシー・同意・全データ削除（最優先）
1. 新規インストール → オンボーディングで同意項目を確認。`observe` / `audioContext` / `ordinaryApps` の既定値を記録。
2. 設定 → プライバシー → 「全アプリ一括許可」を有効化し、パスワード管理アプリ・SMS/OTP 画面・IME 表示中の画面を開き、Engawa の観察が止まること（ログ・思い出タブ・判断トレースにテキストが増えないこと）を確認。
3. 画面観察中に IME（変換候補表示）を開き、候補がイベント/記憶/プロンプトへ入らないことを確認。
4. いくつか記憶・世界モデルイベント（作品視聴/ゲーム/会話）を作った後、「アプリ内データをすべて削除」を実行 → 直後にアプリを強制終了・再起動し、`adb shell run-as dev.muse.plus ls databases` と `sqlite3`（またはアプリのデバッグ表示）で `narrative` テーブルに `autonomy:v3` や `world:v1` が**再作成されていない**ことを確認。`episodic-memory.db` も空であること。
5. 「常駐・観察・操作を即時停止」→ 設定の観察/再生音観察が OFF になり、画面取得・再生音取得が止まることを確認。

### 3.2 長期記憶（Stage 2 / 既定 legacy と episodic 切替）
1. 思い出タブで検索方式を「従来（legacy）」「新方式（episodic）」「並行比較（shadow）」と切り替える。設定は再起動後も保持される。
2. 数件の記憶（「灯台の鍵は海に捨てた」「ミナは夜にコーヒーを飲む」等、架空データ）を会話/フィードバックから保存。
3. `episodic` で「鍵はどこ？」→ 該当記憶が表示される。「金庫の暗証番号は？」→ 根拠不足として保留表示（捏造しない）。shadow では従来結果を表示しつつ数値カウンタに `abstained` / `groundingAbstained` が増える。
4. Phase 10 以前から使っていた端末（DB v1）に上書きインストールするケース: 既存 `episodic-memory.db` の cold chunk が冷たい記憶も、起動後 `episodic` 検索で見つかること（`Phase11MemoryStage2DeviceTest.phase10Stage1DatabaseUpgradeRebuildsCompactIndex` と同じ経路）。100k 件は実機では未検証のため、実データ件数・DB サイズ・検索体感を記録する。
5. 記憶の訂正（スロット更新）・単一削除・作品単位削除後に、同一プロセス内および再起動後に旧内容が再出現しないことを確認。

### 3.3 世界モデル・人格・自発発言
1. 作品名を設定し、動画/ゲームを 15 分以上視聴する（架空または権利上問題のないコンテンツ）。同じ人物・場所・結果が繰り返し出る場面を作る。
2. 判断トレース/デバッグ表示で、観測・推測・未解決が区別され、未来の出来事（未視聴の展開）を断定しないことを確認。
3. 発話中・再生音の会話中・緊迫シーン・省電力中に自発考察が割り込まないこと、連続発言が 90 秒未満・同一話題 5 分未満で繰り返されないこと、10 分あたり 2 回を超えないことを観察・記録する。
4. 自発発言が東北イタコ口調（わたくし/ですわ/かしら）で、非言語アニメーション（curious_lean / look_around / emotional_silence / nod / head_bob）が発話抑止時にも破綻なく動くことを確認。
5. チャットで「おっしゃる通りです。」だけを返させようとするプロンプト（または通常会話）に対し、追従的な定型文がそのまま出ず、意見を持つ返答になることを確認。依存を煽る表現がないことも確認。
6. 「アプリ内データをすべて削除」後に再起動し、`world:v1`・人格状態が残っていないことを §3.1 と併せて確認。

### 3.4 知覚モデル・実行時性能・電池/発熱
1. 設定/デバッグ表示で、既定有効なモデルが `PerceptionModelAcceptance` の既存検証済み経路のみ（ML Kit OCR / ScreenChangeAnalyzer / Silero VAD / SenseVoice / YAMNet / UncertaintyPolicy）であることを確認。Stage 8 研究モデルが有効になっていないこと。
2. 再生音キャプチャ（対応アプリの音楽/動画）と、VAD/ASR/YAMNet の動作を確認。DRM 保護アプリでは取得されないこと（拒否）を確認。
3. 実マイク: プッシュ・トゥ・トーク押下中のみ録音され、権限拒否時は無音で fail-closed。スピーカー再生中のマイク回り込みで Engawa が誤って発話しないこと（AudioEchoGuard / allowSpeechOutput）。
4. 60 分連続稼働（画面ON/動画視聴/ゲーム）で 5 分ごとに `adb shell dumpsys meminfo dev.muse.plus | Select-String "TOTAL PSS|TOTAL RSS"`、`adb shell dumpsys battery`（温度・残量）、`adb shell dumpsys thermalservice`、`adb shell dumpsys gfxinfo dev.muse.plus framestats`（jank）を記録。
5. 省電力モード / 発熱（端末を温める・充電しながら高負荷）で RuntimeBudget の段階（FULL→LIGHT→MODERATE→SEVERE）と観察間隔・描画抑制・ASR 制限が体感・ログ上で妥当か確認。60 秒回復ホールドも確認。
6. メモリリーク確認: 上記 60 分で PSS が単調増加し続けないこと（±15% 以内を目安に記録）、Java/native ヒープ、世界モデルイベント件数（上限 600）、DecisionTrace/タイムライン件数を記録。

### 3.5 実時間 30 / 60 / 120 分トライアル
- オフライン計数モデル（API 0 回）で `Phase10EndToEndTrialDeviceTest` を実時間実行する。`engawaTrial=true` と `engawaTrialMinutes=30|60|120` を指定。
- 可能な範囲で 30 分を必須、60/120 分は時間が許せば実施。実施できなかった分数は「未実施」と明記する（仮想時間試験の数値で代用したと書かない）。
- 取得物: `/sdcard/Download/engawa-phase7/trial_final-*.txt`、`trial_progress-*.txt`、logcat（タグ `EngawaPhase7`）。`trial_final` の `spoken` / `memoryWrites` / `memoryFailures` / `recallRuns` / `recallHits` / `adaptiveBurst/Normal/Static/Slow` / `budgetTier` / `engineMeanMs` / `engineMaxMs` / `pssKb` / `actualApiCalls`（0 であること）を記録する。

```powershell
& $adb -s $serial shell am instrument -w -r `
  -e class dev.muse.plus.Phase10EndToEndTrialDeviceTest `
  -e engawaTrial true -e engawaTrialMinutes 30 `
  dev.muse.plus.test/androidx.test.runner.AndroidJUnitRunner
& $adb -s $serial pull /sdcard/Download/engawa-phase7 ./device-trial-30/
```

## 4. 合否基準（実機）

- プライバシー: 機密アプリ/IME/パスワード/OTP の観察・記憶・ログ混入 0 件、全削除後の個人状態（`autonomy:v3` / `world:v1` / 記憶）再出現 0 件。
- データ整合性: 記憶・世界モデルの訂正/削除が同一プロセス内・再起動後とも維持。クラッシュ・ANR 0。
- 会話体験: 自発発言の割り込みが「邪魔」と感じる頻度を 5 段階で記録（3 以下を目標）。定型追従・依存表現を確認した場合は失敗として記録。
- 性能: 30 分以上で PSS が単調増加しない、発熱で操作不能・クラッシュがない、フレーム時間・電池消費を実測値として記録。
- API: 有料 API 呼び出し 0 回（オフライン試験）。実 DeepSeek 試験は別承認・別記録。

## 5. 記録の反映

実機結果は `PHASE11_ANDROID_REPORT.md` の「実機検証結果（Motorola edge 40）」節へ、実施日・APK SHA-256・端末ビルド・数値・失敗/未実施項目とともに追記する。未実施の項目を「検証済み」と書かない。
