# Phase 12 実機検証手順（Motorola edge 40 / Android 14+）

- **対象ブランチ:** `feature/phase12-personal-companion`（検証対象コミットは `PHASE12_ANDROID_REPORT.md` の「独立評価用固定コミット」を参照）
- **目的:** エミュレーター / JVM でしか確認できていない項目（実機 SQLite の再起動整合性、実マイク/AEC、再生音キャプチャ、実ゲーム・アニメ・映画・読書・勉強での反応、電池・発熱・FPS・PSS、実時間 30/60/120 分、個人適応 UI の実操作）を Motorola edge 40 で測定・記録する。
- **重要:** この手順書は**未実施の計画**である。実施して結果を記録するまで、実機性能・実機検証済みと報告してはならない。未実施項目は「未実施」と明記する。
- **課金:** 有料 API（DeepSeek）は使用しない。本手順は `mode=mock` / `mode=device` / オフライン計数モデルのみ。実 DeepSeek API 評価は別承認・`API_EVALUATION_PROTOCOL.md` に従う。
- **プライバシー:** 端末内の個人データ・画面内容・API キーをログやスクリーンショットへ出さない。検証には架空の作品名・フィクスチャ・権利上問題のないコンテンツのみを使う。

## 0. 準備

- 端末: Motorola edge 40（Android 14 以上）、開発者オプション / USB デバッグ有効、PC と USB 接続。
- PC: `adb`（platform-tools 35+）、`apksigner`（build-tools 35.0.0）。
- 検証 APK: CI（`Engawa APK` workflow）で生成された `Engawa-0.6.0-dev-<commit>-debug.apk` と `app-debug-androidTest.apk`。APK の SHA-256 を `PHASE12_ANDROID_REPORT.md` と照合してから使用する。
- **署名:** CI のデバッグ APK は実行ごとの一時鍵。既に別デバッグ鍵の Engawa が入っている場合は `adb uninstall dev.muse.plus` してから新規インストールする（アプリ内データは消える）。
- 端末のスリープ無効化（検証中のみ）:
  ```powershell
  $adb shell settings put system screen_off_timeout 2147483647
  $adb shell svc power stayon true
  ```
- 端末内モデル（Silero VAD / SenseVoice / YAMNet）は初回利用時にダウンロードされる。検証用ネットワークの利用許諾を得た上で実行する。DRM 保護アプリの再生音キャプチャは仕様上取得できない。
- 画面サイズ・リフレッシュレート・省電力モード・テザリング有無・開始時電池残量/温度を最初に記録する。

```powershell
$adb = "adb"
$serial = "<device-serial>"   # adb devices で確認
& $adb -s $serial install -r -t .\Engawa-0.6.0-dev-<commit>-debug.apk
& $adb -s $serial install -r -t .\app-debug-androidTest.apk
& $adb -s $serial shell getprop ro.product.model
& $adb -s $serial shell getprop ro.build.version.release
& $adb -s $serial shell dumpsys battery | Select-String "level|temperature"
```

## 1. 記録テンプレート（各試験で記入）

```
日時 / 実施者:
端末: Motorola edge 40 / Android バージョン / ビルド番号:
APK: ファイル名 / SHA-256:
画面状態: 明るさ / リフレッシュレート設定 / 省電力モード / テザリング有無:
開始時電池残量・温度 / 終了時電池残量・温度:
使用コンテンツ: 架空または権利上問題のないもの（作品名・アプリ種別）
結果: 成功 / 失敗 / 未実施（失敗は再現手順・時刻・logcat）
体感: 発熱（ぬるい/熱い）、カクつき、通知の邪魔さ、会話タイミングの自然さ、個人適応の納得感
数値: PSS / FPS(Jank) / 温度 / 電池 / API 呼び出し回数（0 であること）
```

## 2. 自動端末テスト（最優先）

CI と同じ計装テストを実機で実行する。PCM フィクスチャ（Silero/YAMNet/SenseVoice 用）は `engawa/ci/pcm-fixture.sh` の手順で配置する。

```powershell
# Phase 12 新規: 個人適応・永続化・削除整合性・人物タブ UI（必須）
& $adb -s $serial shell am instrument -w -r `
  -e class "dev.muse.plus.Phase12PersonalCompanionDeviceTest" `
  dev.muse.plus.test/androidx.test.runner.AndroidJUnitRunner

# 既存の記憶・人格・世界モデル・UI 回帰（必須）
& $adb -s $serial shell am instrument -w -r `
  -e class "dev.muse.plus.Phase11MemoryStage2DeviceTest,dev.muse.plus.Phase10PersonalityDeviceTest,dev.muse.plus.Phase10MemoryDeviceTest,dev.muse.plus.Phase10LongHorizonDeviceTest,dev.muse.plus.ActivityTest,dev.muse.plus.StoreTest" `
  dev.muse.plus.test/androidx.test.runner.AndroidJUnitRunner

# 全端末テスト（時間がかかる。CI と同じ引数・フィクスチャ条件で実行）
& $adb -s $serial shell am instrument -w -r `
  dev.muse.plus.test/androidx.test.runner.AndroidJUnitRunner
```

合格基準:

- `Phase12PersonalCompanionDeviceTest`: **3/3 成功**
  - `adaptationPersistsAcrossRealRestartAndSupportsCorrectionDeletePauseAndClear`
  - `opinionLedgerWorldModelPredictionsAndNarrativePersistThenPurgeThroughStoreDeletion`
  - `profileTabAdaptationUiInspectsCorrectsPausesAndTurnsOffWithoutNewSettings`
- `Phase11MemoryStage2DeviceTest`: 4/4 成功（Phase 11 の基準を維持）。
- 既存端末テスト: 失敗 0（スキップは引数・モデル依存のみ。スキップを成功として扱わない）。

## 3. 通常会話・個人適応の手動シナリオ

設定タブに新しい項目がないこと、人物タブ内に収まっていることを確認する。

1. **初期状態:** 新規インストール（またはデータ削除後）に「人物」タブを開く。「あなたに合わせた接し方」カードがあり、「個人適応をオンにする」と表示され、学習内容は空であることを確認。
2. **オプトインと通常会話:** チャットで「音楽が好きです」「説明は短くして」等の明示発言をし、人物タブ →「学習内容を確認・訂正」で、話題「音楽: 好き・興味（学習）」と根拠、説明の詳しさ「簡潔（明示）」が表示されることを確認。オフのままでは学習されないことも確認。
3. **明示優先と訂正:** チップで「詳しく」をタップ →「いま: 詳しく（明示）」に変わること、チャットで「もっと簡潔に」と訂正すると「簡潔（明示）」へ変わることを確認。「明示設定を解除して自動学習に戻す」で自動学習値／未設定へ戻ることを確認。
4. **沈黙の非学習:** チャットで «…» や沈黙、相槌だけを送っても、新しい好み・頻度が増えないことを確認。未知の好みについて UI が断定表示しないことを確認。
5. **一時停止・再開・オフ・全消去:** 「学習を一時停止する」→ 発言しても学習されない → 再開で再び学習されること。「個人適応をオフにする」→ カードが中立表示へ戻ること。「学習内容をすべて消す」→ 確認後に好み・明示設定・根拠が消え、会話履歴自体は残ること。
6. **再起動整合性（重要）:** 学習値・明示設定を残したままアプリを `adb shell am force-stop dev.muse.plus` → 再起動（または端末再起動）し、人物タブで学習内容・明示設定・根拠が同じ内容で継続すること。チャットの `toneHint`（簡潔指示等）も継続すること。3 回連続で再起動しても削除済みの好みが再出現しないこと。
7. **沈黙・集中時の振る舞い:** 読書・勉強中に集中フォーカスが asserted された状態で、`quiet` 設定時は自発反射が声かけを控え（身体反応は維持）、`brief` で質問・意見を控えることを確認。通常会話では自然に話すことを確認。

## 4. 記憶・意見・予想・世界モデルの再起動整合性

1. 架空の作品（例: 「灯台の秘密」「時計台の物語」）で動画・ゲームを視聴し、登場人物・出来事・予想・伏線・未解決疑問・共有記憶を作らせる。
2. 人物タブのプロフィール帳・思い出タブで、意見台帳の感想、予想、未解決の問いが表示されることを確認。
3. アプリを強制終了・再起動し、同じ予想・未解決疑問・意見・世界モデルの内容が継続することを確認。
4. **作品削除:** 作品詳細の「この作品の思い出を削除」を実行 → その作品の記憶・印象・予想・未解決疑問・意見・世界モデルイベントが消え、別作品の内容は残ることを確認。再起動後も削除済み作品が再出現しないことを確認。
5. **単一記憶削除:** 思い出タブで 1 件の記憶を削除 → その本文に紐づく意見・予想根拠・世界モデル予測・個人適応の根拠が消え、再起動後も再出現しないことを確認。
6. **全削除:** 「アプリ内データをすべて削除」→ 再起動し、`autonomy:v3` / `world:v1` / `predictions` / `adaptation:v1` / `work:*` が再作成されず、個人適応も既定オフに戻ることを確認（`adb shell run-as dev.muse.plus ls databases` とアプリのデバッグ表示等で確認。画面内容はログへ出さない）。

## 5. コンテンツ別の共同体験評価（品質・身体反応・世界モデル連動）

各カテゴリを 10〜15 分ずつ、架空・権利上問題のないコンテンツで実施し、以下を記録する。

### 5.1 ゲーム
- 勝利・敗北・ステージクリア・ボス出現の場面で、既存アニメーション（`nod` / `realization` / `debate` / `curious_lean` 等）と身体反応が発話抑止時にも動くこと。
- 予想が当たった／外れた場面で世界モデルの予想結果と身体反応が連動すること（`prediction_hit` / `prediction_miss`）。
- 発話が重要場面を邪魔しないこと（緊迫・集中時の抑制）。

### 5.2 アニメ・映画
- 信念更新（`belief_revised`）、矛盾（`contradiction`）、伏線回収（`foreshadow_payoff`）、重要人物の再登場（`key_person_reappeared`）で、既存アニメーションのみを使った身体反応が起こること。
- 未視聴の展開を断定しないこと。伏線・未解決疑問が次話以降に継続すること。
- 字幕・セリフ・音の証拠なしに「聞いた」と言わないこと。

### 5.3 読書・勉強
- 静かな読書・勉強中は `quiet` 設定で声かけが抑制され、必要な場合も短い一言に留まること。
- 集中解除後や区切りで自然に再開し、既存の生活行動（お茶・休憩等）と競合しないこと。

### 5.4 通常会話
- 迎合・依存表現がなく、明示した好み（簡潔・頻度・話題）が会話に反映されること。
- 個人適応の訂正が次の会話から効くこと。

## 6. 実時間 30 / 60 / 120 分トライアル

1. オフライン計数モデル（API 0 回）で `Phase10EndToEndTrialDeviceTest` を実時間実行する:
   ```powershell
   & $adb -s $serial shell am instrument -w -r `
     -e class dev.muse.plus.Phase10EndToEndTrialDeviceTest `
     -e engawaTrial true -e engawaTrialMinutes 30 `
     dev.muse.plus.test/androidx.test.runner.AndroidJUnitRunner
   & $adb -s $serial pull /sdcard/Download/engawa-phase7 ./device-trial-30/
   ```
   30 分を必須、60 分・120 分は可能な範囲で実施（`engawaTrialMinutes 60|120`）。未実施の分数は「未実施」と明記し、仮想時間試験の数値で代用したと書かない。
2. 取り込み項目: `trial_final` の `spoken` / `memoryWrites` / `memoryFailures` / `recallRuns` / `recallHits` / `adaptive burst/normal/static/slow` / `budgetTier` / `engineMeanMs` / `engineMaxMs` / `pssKb` / `actualApiCalls`（0 であること）。
3. 手動側でも 30 分以上連続でゲーム/動画/読書/勉強を切り替え、個人適応オンでの学習・抑制・再起動を観察する。
4. 記録: 分ごとの PSS、バッテリー残量・温度、FPS/Jank、クラッシュ・ANR の有無、発言回数と「邪魔」と感じた頻度（5 段階）。

## 7. 電池・発熱・FPS・PSS の計測

60 分連続稼働（画面 ON、動画・ゲーム・読書・勉強を巡回）で 5 分ごとに記録する:

```powershell
& $adb -s $serial shell dumpsys meminfo dev.muse.plus | Select-String "TOTAL PSS|TOTAL RSS|Java Heap|Native Heap"
& $adb -s $serial shell dumpsys battery | Select-String "level|temperature|voltage"
& $adb -s $serial shell dumpsys thermalservice
& $adb -s $serial shell dumpsys gfxinfo dev.muse.plus framestats
& $adb -s $serial shell dumpsys power | Select-String "mWakefulness|Display Power"
```

- 合格目安: PSS が warmup 後から単調増加し続けない（±15% 以内を目安）、世界モデルイベント件数が上限 600 以下、DecisionTrace/タイムラインが有界、クラッシュ・ANR 0、体感で操作不能な発熱なし。
- 省電力モード / 充電しながら高負荷で `RuntimeBudget` の段階遷移（FULL→LIGHT→MODERATE→SEVERE）と 60 秒回復ホールドが体感・ログ上で妥当か確認する。
- 温度・電池・FPS は**実測値のみ記録**し、エミュレーター値と混同しない。

## 8. マイク・AEC・再生音

1. **実マイク:** プッシュ・トゥ・トーク押下中のみ録音され、権限拒否時は無音で fail-closed になること。
2. **AEC / エコー:** スピーカー再生中のマイク回り込みで Engawa が誤って発話しないこと（`AudioEchoGuard` / `allowSpeechOutput`）。自分の再生音とユーザー発話を区別できること。
3. **再生音キャプチャ:** 権利上問題のない動画・音楽アプリで再生音キャプチャを許可し、Silero VAD / SenseVoice / YAMNet が動作すること。DRM 保護アプリでは取得されない（拒否される）こと。会話・音楽・歓声の音響イベントが不自然でないこと。
4. **個人適応との両立:** 音声・再生音の観測が沈黙を好みとして学習しないこと。

## 9. Stage 9 モデル契約・feature flag

1. 既定状態で `stage9Models` が false 相当（未設定）であり、チャット・観察・反射が既存経路（端末内 / DeepSeek / ローカル）のまま動作することを確認。
2. 開発者向けに `stage9Models=true` を設定しても、Stage 9 モデルは同梱されていないため既存フォールバックのまま動作し、クラッシュ・設定画面の新項目・モデルダウンロード要求がないことを確認。
3. Stage 8/9 の未検証・ライセンス制限モデルの重みファイルが APK に含まれないことは JVM テスト（`Stage8AdoptionPolicyTest`, `Stage9ModelContractTest`）で担保される。実機では設定・デバッグ表示に新しいモデル設定が増えていないことを確認する。

## 10. 実 DeepSeek API（別承認・本手順では実施しない）

本手順では有料 API を呼ばない。承認後に `API_EVALUATION_PROTOCOL.md` の環境変数ゲートと費用上限に従って別途実施し、結果を該当レポートへ追記する。

## 11. 合否基準（実機）

- プライバシー: 機密アプリ / IME / パスワード / OTP の観察・記憶・ログ混入 0 件。全削除後の `autonomy:v3` / `world:v1` / `predictions` / `adaptation:v1` 再出現 0 件。
- データ整合性: 記憶・意見・予想・世界モデル・個人適応の訂正/削除が同一プロセス内・再起動後とも維持。クラッシュ・ANR 0。
- 会話体験: 自発発言の割り込みが「邪魔」と感じる頻度 3 以下（5 段階）。迎合・依存表現なし。個人適応の明示設定が会話に反映される。
- 性能: 30 分以上で PSS が単調増加しない。操作不能な発熱・クラッシュなし。FPS・電池消費を実測値として記録。
- API: オフライン試験での有料 API 呼び出し 0 回。

## 12. 記録の反映

実機結果は `PHASE12_ANDROID_REPORT.md` の「実機検証結果（Motorola edge 40）」節および `DEVICE_TEST_REPORT.md` へ、実施日・APK SHA-256・端末ビルド・数値・失敗/未実施項目とともに追記する。未実施の項目を「検証済み」と書かない。

## 13. 身体性・非言語知能（embodied-intelligence-lab d186021）の実機 A/B 評価

研究ハンドオフ（`ANDROID_INTEGRATION_HANDOFF.md` §6）に沿った任意フラグの比較手順。標準有効化は実機・人間評価・複数端末確認まで保留する。

1. デバッグビルドの「設定 → 開発者向け設定・デバッグ情報」で次を確認する:
   - 「既存の身体表現（従来経路）」既定 ON（オフで従来の即時反応・気配を停止。発話・口形・生活動作は維持）
   - 「B方式の身体調停（実験）」既定 OFF
   - 「B+D ハイブリッド身体表現（実験）」既定 OFF
   - 通常の設定タブには新しい項目を追加していないこと。
2. 同一端末・同一輝度・同一音量・同一素材で、**A（新フラグ両方 OFF）と B+D（ハイブリッド ON）を交互に**実施する。必要なら B 単独（調停のみ）も夾む。
3. 場面: 小さな勝利 / 苦戦後の逆転 / 連勝 / 敗北 / 悲しい結末 / 再会・人物再登場 / 伏線回収 / 予想的中・失敗 / 読書・勉強の集中 / 音楽 / 通常待機・静止 / 発話中の警報 / 停止・再開。
4. 記録必須:
   - 同じ出来事で `win` と `lose` の取り違え、同じイベント ID での重複反応（0 件であること）
   - 発話中の口形（`talk_small` / `talk_large`）が消えないこと、発話中の全身クリップ 0 件
   - 停止・観察同意撤回・記憶削除・全削除後の遅延動作 0 件（停止後 10 秒観察）
   - 重要イベント（勝敗・伏線回収・再会・予測結果・警報）の初動（体感遅延/フレーム記録）。B 単独より悪化させない
   - 発話には出ない身体表現の豊かさ（余韻・複合動作・視線/注意）と、うるささ・頻度の体感（5 段階）
   - PSS（5 分ごと）、FPS/Jank（`dumpsys gfxinfo`）、電池残量・温度、ANR/クラッシュ 0
5. 人間の自然さは 5 段階評価と自由記述で記録し、自動評価の数値から「自然」と断定しない。
6. **ロールバック基準:** 誤勝敗 1 件、口形消失 1 件、停止/削除後の遅延発火 1 件、クラッシュ/ANR 1 件でも発生したら新フラグを OFF に戻し、予約・共有履歴・適応状態を消去して記録する。
7. さらに `EmbodiedBodyDeviceTest` の任意実時間トライアルを実行できる（デバッグ/検証用）:
   ```powershell
   & $adb -s $serial shell am instrument -w -r `
     -e class dev.muse.plus.EmbodiedBodyDeviceTest#thirtyMinuteEmbodiedRealtimeTrial `
     -e engawaEmbodiedTrial true -e engawaEmbodiedMinutes 30 `
     dev.muse.plus.test/androidx.test.runner.AndroidJUnitRunner
   & $adb -s $serial pull /sdcard/Download/engawa-phase7 ./embodied-trial-30/
   ```
   出力 `embodied_final-*.txt` / `embodied_progress-*.txt` の PSS・描画ループ FPS・描画時間・初動・停止/削除プローブ結果を記録する。これはエミュレーター上の実時間試験であり、実機の電池・発熱・GPU 合成を保証しない。
