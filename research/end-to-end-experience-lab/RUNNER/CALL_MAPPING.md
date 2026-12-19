# CALL_MAPPING — AndroidホストとJVM E2Eハーネスの対応（製品コード無変更）

`E2EHarness.java` は対象refの製品純Javaクラスをそのまま実行し、Android依存のホスト
（`MuseOverlay` / `AutonomyHost` / `PlaybackService` / `ScreenAccess` / `Store` / `MainActivity`）だけを
呼び出し順序の再現アダプタに置き換える。プロダクトファイルは一切変更しない（`git archive` の読み取り専用抽出）。

## 1. 直接実行している製品コード（実測）

| 領域 | クラス | 入力 |
| --- | --- | --- |
| 画面画素 | `VisualStats.analyze` | 実PNGを `ImageIO` でデコードした ARGB 画素（640×360） |
| 画面変化(Phase9+) | `ScreenChangeAnalyzer.Grid.fromArgb` / `analyze` / `suggestedInterval`（`E2EPhase9Ext` 経由） | 同上（32×18 輝度グリッド） |
| 音響特徴 | `SoundWindow.analyze` | 実16kHz mono PCM16 WAVの250msブロック |
| 状況統合 | `ContextEngine`（frame/sound/words/acoustic/userSpeech/snapshot） | 上記＋代理ASR/音響ラベル |
| 視覚ルール/パケット | `PerceptionRules`, `PerceptionPacket.build`, `AutonomyPerception.cue` | 実OCR代理テキスト・字幕・音響代理 |
| 物語記憶 | `NarrativeMemory`, `NarrativeLink.frame`, `StoryGraph`, `Diary.Book` | スクリプト化StoryNote・実画面テキスト・日記フィクスチャ |
| 記憶選択(実経路) | `Rules`, `MemoryRank.score` | 著者オラクル/Factダンプ |
| 自律人格v3 | `AutonomyConfig.v3`, `AutonomyBridge`, `AutonomyEngine.step`, `AutonomyState.load/save/forgetWork`, `PerceptionIntegration.abstainDecision` | 実画面/音響/ASR代理＋スクリプト化LLM応答 |
| 発言/身体 | `CoViewingDirector.review/record`, `BodyReflex.choose`, `BodyPresence.tick`(Phase9+), `BodyMotion.choose`(回帰) | 観測ごとの状況 |
| デモ/環境 | `AutonomyState.Retention`, `AutonomyEngine.Model` | ローカルモデル（外部API呼び出しなし） |

## 2. 製品コードを実行できないため代理・アダプタにしている部分（明示）

| Android側 | JVMハーネスでの扱い | 証拠区分 |
| --- | --- | --- |
| `ScreenAccess.capture` の ML Kit OCR | 著者がメディア脚本から用意した `ocr_text` / `lower` を入力 | **OCR代理**（実画素自体は本物） |
| `PlaybackService` の Silero VAD / YamaNet / SenseVoice | VAD未実行（null）、音響は `acoustic_proxy`、発話は `asr_proxy`（誤字幕・認識失敗・誤認識を含む） | **音響/ASR代理**。`SoundWindow` は実WAVで実測 |
| `PlaybackService` のマイク/AEC | Phase 8/9/10時点で製品にマイク経路がないことを静的監査で確認 | 該当なし（静的） |
| `Ai` / DeepSeek API / 実LLM | `AutonomyEngine.Model` に固定スクリプト応答を返す。`external_calls_executed=0` | **スクリプト化LLM代理**（実APIなし） |
| `MuseOverlay.rememberFrame()` の配線 | `ctx.frame` → 反射 → `PerceptionPacket.build` → `NarrativeLink.frame` → `AutonomyBridge.tick`/`engine.step` → `CoViewingDirector.review` → 配信ガード → 発言/身体イベント | **ホストアダプタ**。MuseOverlay本体はAndroid依存のため未実行（呼び出し順序と条件は静的監査と突合） |
| `MuseOverlay.performDecision()` | 発言可能条件（userSpeaking / outcome無しの mediaDialogue・tense / preferSilent / claimsUnsettled / bubble_busy）と bubble 表示時間の簡易モデルをアダプタで再現 | ホストアダプタ |
| `MuseOverlay.screen_off / on / app_switch / thermal` | 画面オフ中のスキップ・熱SEVERE中の観察停止・モデレート状態・アプリ切替リセットを再現 | ホストアダプタ（Android PowerManager/MediaProjectionではない） |
| `Store` / SQLite / SharedPreferences | メモリ内 `Persistence` 代理。`NarrativeMemory`/`Diary`/`AutonomyState` のJSONは製品コードが生成 | **永続化代理**（Android SQLite未実行） |
| `AutonomyHost.close()` の全削除後遅延保存 | `MainActivity.confirmDelete`→`MuseOverlay.onDestroy`→`close()`の順序をシナリオS8で再現（clearAll後に `AutonomyState.save(Retention(false,false))` を書き込み） | 静的順序＋JVM実測。実機スレッド順序は端末手順で確認 |
| Phase 10 `CompanionMemory` / `EpisodicMemoryEngine` / `AndroidSqliteStore` | `AndroidSqliteStore` はAndroid SQLite依存のためJVM未実行。静的監査＋回帰プローブ（MemoryArchive/Episodicクラスの一部）のみ | **未検証（実機SQLite）** |
| Phase 10 `PersonalityLayer`/`PendingSpeechQueue`/`ConversationGuard`/`PersonalityPromptAssembler`/`StanceLedger`/`AudioPacing` | 静的監査のみ（本ラボのE2Eホストは未接続）。Android実機での統合は未検証 | 静的解析 |
| `Mood` / `Appraisal` / `EmotionContinuity` | E2Eホストは感情表示を直接計測しない（回帰・旧ラボprobe参照）。`Mood` は `android.os.SystemClock` 依存 | 未実行 |

## 3. コンパイル用アダプタ（実行時製品コードではない）

Android SDK依存のためJVMコンパイルから除外するクラス群に加え、次の3つのみコンパイル用コピー/スタブを使う（`java_runner.py`）:
- `PlaybackWords.Result` スタブ（`CognitionEvent` が参照するrecordのみ）
- `CharacterProfile` から `configured(Store)` メソッドのみ除去したコピー
- `Diary` から `write(Book, Store, ...)` メソッドのみ除去したコピー（`Diary.Book`/`collect`/`compose`/`grounded`/`forgetSource` は無変更の製品コード）

## 4. 実機でしか確認できないこと

`ANDROID_DEVICE/ANDROID_DEVICE_TEST_PROCEDURE.md` を参照。ML Kit OCR、SenseVoice/Silero/YamNetネイティブ推論、
MediaProjection/AudioPlaybackCapture、実マイク/AEC、WebP/拡張アニメーション描画、発熱・電池・PSS、Android SQLite
（Phase 10のEpisodicMemoryEngine含む）、実DeepSeek API、既存Gradleテストは本ラボのJVM実行の対象外である。
