# EXECUTION_PATH_AUDIT — 実行経路・到達可能性の監査

- 評価日: 2026-12-19 (JST) / ラボ版 v1.0.0
- 対象 ref: main (旧) `99254f90809b` / Phase 8 (中間) `6a400593aa6a` / Phase 9 (新) `19bef4615dfa` / Phase 10 `aa70e5e0fb30`
- 証拠区分: 静的解析（製品ソースの呼び出しグラフ・設定UI・Manifest）。実機・実APIは未検証。
- 入力はすべて人工データ。製品コード・既存テスト・他ブランチは無変更（git archiveの読み取り専用抽出）。

## 1. 判定基準

| 記号 | 状態 | 意味 |
| --- | --- | --- |
| `reachable` | 実際のユーザー操作から到達可能 | 本ラボの判定基準 |
| `reachable_if_enabled` | 設定・権限・同意・モデル導入を有効化すれば到達可能 | 本ラボの判定基準 |
| `research_or_test_only` | 研究用・テスト用・デバッグビルドのみ | 本ラボの判定基準 |
| `unconnected` | 未接続（呼び出し経路なし） | 本ラボの判定基準 |
| `disabled` | 無効化されている（定数・条件で遮断） | 本ラボの判定基準 |
| `mock_only` | モック応答のみ | 本ラボの判定基準 |
| `absent` | 対象refに実装なし (N/A) | 本ラボの判定基準 |

## 2. 機能×バージョン到達可能性マトリクス（必須15機能＋補助）

| 機能 | main (旧) | Phase 8 (中間) | Phase 9 (新) | Phase 10 |
| --- | --- | --- | --- | --- |
| 画面認識 (`screen_recognition`) | `reachable_if_enabled`<br>設定有効化で到達 | `reachable_if_enabled`<br>設定有効化で到達 | `reachable_if_enabled`<br>設定有効化で到達 | `reachable_if_enabled`<br>設定有効化で到達 |
| OCR (`ocr`) | `reachable_if_enabled`<br>設定有効化で到達 | `reachable_if_enabled`<br>設定有効化で到達 | `reachable_if_enabled`<br>設定有効化で到達 | `reachable_if_enabled`<br>設定有効化で到達 |
| VAD (`vad`) | `absent`<br>N/A(未実装) | `reachable_if_enabled`<br>設定有効化で到達 | `reachable_if_enabled`<br>設定有効化で到達 | `reachable_if_enabled`<br>設定有効化で到達 |
| ASR(再生音) (`asr`) | `absent`<br>N/A(未実装) | `reachable_if_enabled`<br>設定有効化で到達 | `reachable_if_enabled`<br>設定有効化で到達 | `reachable_if_enabled`<br>設定有効化で到達 |
| 音響分類 (`acoustic_classification`) | `absent`<br>N/A(未実装) | `reachable_if_enabled`<br>設定有効化で到達 | `reachable_if_enabled`<br>設定有効化で到達 | `reachable_if_enabled`<br>設定有効化で到達 |
| 記憶保存 (`memory_save`) | `reachable_if_enabled`<br>設定有効化で到達 | `reachable_if_enabled`<br>設定有効化で到達 | `reachable_if_enabled`<br>設定有効化で到達 | `reachable_if_enabled`<br>設定有効化で到達 |
| 記憶検索 (`memory_recall`) | `reachable_if_enabled`<br>設定有効化で到達 | `reachable_if_enabled`<br>設定有効化で到達 | `reachable_if_enabled`<br>設定有効化で到達 | `reachable_if_enabled`<br>設定有効化で到達 |
| 人格 (`personality`) | `reachable_if_enabled`<br>設定有効化で到達 | `reachable_if_enabled`<br>設定有効化で到達 | `reachable_if_enabled`<br>設定有効化で到達 | `reachable_if_enabled`<br>設定有効化で到達 |
| 感情 (`emotion`) | `reachable`<br>到達可能 | `reachable`<br>到達可能 | `reachable`<br>到達可能 | `reachable`<br>到達可能 |
| 会話 (`conversation`) | `reachable_if_enabled`<br>設定有効化で到達 | `reachable_if_enabled`<br>設定有効化で到達 | `reachable_if_enabled`<br>設定有効化で到達 | `reachable_if_enabled`<br>設定有効化で到達 |
| API要求 (`api_request`) | `reachable_if_enabled`<br>設定有効化で到達 | `reachable_if_enabled`<br>設定有効化で到達 | `reachable_if_enabled`<br>設定有効化で到達 | `reachable_if_enabled`<br>設定有効化で到達 |
| 身体反応 (`body_reaction`) | `reachable`<br>到達可能 | `reachable`<br>到達可能 | `reachable_if_enabled`<br>設定有効化で到達 | `reachable_if_enabled`<br>設定有効化で到達 |
| 再起動 (`restart`) | `reachable`<br>到達可能 | `reachable`<br>到達可能 | `reachable`<br>到達可能 | `reachable`<br>到達可能 |
| 削除 (`deletion`) | `reachable`<br>到達可能 | `reachable`<br>到達可能 | `reachable`<br>到達可能 | `reachable`<br>到達可能 |
| 電池/熱制御 (`battery_control`) | `reachable`<br>到達可能 | `reachable`<br>到達可能 | `reachable`<br>到達可能 | `reachable`<br>到達可能 |
| 再生音キャプチャ (`playback_audio_capture`) | `absent`<br>N/A(未実装) | `reachable_if_enabled`<br>設定有効化で到達 | `reachable_if_enabled`<br>設定有効化で到達 | `reachable_if_enabled`<br>設定有効化で到達 |
| ユーザー音声入力(OS STT) (`user_voice_input`) | `reachable_if_enabled`<br>設定有効化で到達 | `reachable_if_enabled`<br>設定有効化で到達 | `reachable_if_enabled`<br>設定有効化で到達 | `reachable_if_enabled`<br>設定有効化で到達 |
| 自律人格v3エンジン (`v3_autonomy_engine`) | `disabled`<br>無効化 | `reachable_if_enabled`<br>設定有効化で到達 | `reachable_if_enabled`<br>設定有効化で到達 | `reachable_if_enabled`<br>設定有効化で到達 |
| MemoryArchive(Phase9) (`memory_archive_phase9`) | `absent`<br>N/A(未実装) | `absent`<br>N/A(未実装) | `unconnected`<br>未接続 | `reachable_if_enabled`<br>設定有効化で到達 |
| AudioEchoGuard (`audio_echo_guard`) | `absent`<br>N/A(未実装) | `absent`<br>N/A(未実装) | `disabled`<br>無効化 | `disabled`<br>無効化 |
| UncertaintyPolicy (`uncertainty_policy`) | `absent`<br>N/A(未実装) | `absent`<br>N/A(未実装) | `unconnected`<br>未接続 | `unconnected`<br>未接続 |
| Episodic記憶エンジン(Phase10) (`episodic_memory_engine`) | `absent`<br>N/A(未実装) | `absent`<br>N/A(未実装) | `absent`<br>N/A(未実装) | `reachable_if_enabled`<br>設定有効化で到達 |
| 会話ガード/保留発話(Phase10) (`personality_conversation_guard`) | `absent`<br>N/A(未実装) | `absent`<br>N/A(未実装) | `absent`<br>N/A(未実装) | `reachable`<br>到達可能 |
| AudioPacing(Phase10) (`audio_pacing`) | `absent`<br>N/A(未実装) | `absent`<br>N/A(未実装) | `absent`<br>N/A(未実装) | `reachable`<br>到達可能 |
| 物語想起/再開/再登場 (`narrative_resume_reappearance_recall`) | `absent`<br>N/A(未実装) | `unconnected`<br>未接続 | `unconnected`<br>未接続 | `unconnected`<br>未接続 |

## 3. 機能別の詳細・根拠（最新=Phase 10 / 旧refとの差）

### 画面認識 (`screen_recognition`)
- **main (旧)**: `reachable_if_enabled` — Accessibility service + takeScreenshotOfWindow + ML Kit OCR exist. observe flag and allow-list are manual settings; allow list defaults empty (no wildcard onboarding). Real device capture/OCR unverified (only pure-Java rules measured).
- **Phase 8 (中間)**: `reachable_if_enabled` — Onboarding defaults observe=true (with accessibility permission) and ordinaryApps wildcard=true; ScreenAccess captures via Accessibility takeScreenshotOfWindow; Phase 9 adds 32x18 grid ScreenChangeAnalyzer in the capture path. Real-device ML Kit/MediaProjection behavior unverified.
- **Phase 10**: `reachable_if_enabled` — Onboarding defaults observe=true (with accessibility permission) and ordinaryApps wildcard=true; ScreenAccess captures via Accessibility takeScreenshotOfWindow; Phase 9 adds 32x18 grid ScreenChangeAnalyzer in the capture path. Phase 10 Rules.permittedPackage filters sensitive package categories even under wildcard (REG-F007 behavior_ok); S6 real-media privacy checks pass. Real-device ML Kit/MediaProjection behavior unverified.
  - 根拠: `ScreenAccess.java:32` VisualStats.Stats stats, ScreenChangeAnalyzer.Grid grid) {; `ScreenAccess.java:72` // Caches added by the runtime efficiency work (OCR reuse, playbackSafe, grid buffers) are cleared here.; `ScreenAccess.java:295` try { takeScreenshotOfWindow(target.id(), getMainExecutor(), new TakeScreenshotCallback() {; `ScreenAccess.java:326` ScreenChangeAnalyzer.Grid grid = screenGrid(scaled);

### OCR (`ocr`)
- **main (旧)**: `reachable_if_enabled` — ML Kit Japanese/Chinese TextRecognizer is called inside ScreenAccess.capture. OCR runs on device only when screen observation captures an allowed window. Real ML Kit accuracy is unverified (JVM uses authored OCR proxy text).
  - 根拠: `ScreenAccess.java:341` ocr = useChinese ? TextRecognition.getClient(new ChineseTextRecognizerOptions.Builder().build()); `ScreenAccess.java:342` : TextRecognition.getClient(new JapaneseTextRecognizerOptions.Builder().build());; `ScreenAccess.java:344` ocr.process(InputImage.fromBitmap(scaled, 0)).addOnCompleteListener(getMainExecutor(), result -> {

### VAD (`vad`)
- **main (旧)**: `absent` — No Silero VAD or playback-capture VAD in this ref.
- **Phase 8 (中間)**: `reachable_if_enabled` — Silero VAD v5 (sherpa-onnx) runs on playback-audio capture blocks in PlaybackService (not on a microphone). Requires observe + audioContext + RECORD_AUDIO + MediaProjection; native model execution unverified on JVM.
  - 根拠: `PlaybackService.java:25` private final AudioEchoGuard echoGuard=new AudioEchoGuard();; `PlaybackService.java:26` private volatile AudioEchoGuard.Decision echoDecision;; `PlaybackService.java:139` gate=SileroVadGate.of(SileroVad.open(this));; `PlaybackService.java:162` var vad=vadGate.accept(block);

### ASR(再生音) (`asr`)
- **main (旧)**: `absent` — No playback ASR (PlaybackWords/SenseVoice). Only push-to-talk OS SpeechRecognizer for chat input exists (no continuous/real-time ASR).
- **Phase 8 (中間)**: `reachable_if_enabled` — PlaybackWords (SenseVoice via sherpa-onnx) decodes VAD-gated playback audio only (no microphone path). Requires audioContext/observe, RECORD_AUDIO, MediaProjection, model download (~240 MB) and hidden flag playbackWords (set true by fresh onboarding only). User voice input is a separate push-to-talk OS SpeechRecognizer in ChatPanel. Native decode unverified.
  - 根拠: `PlaybackService.java:23` private PlaybackWords words;; `PlaybackService.java:218` /** Offers VAD-gated utterances to PlaybackWords; SenseVoice decodes on its own worker thread. */; `PlaybackService.java:234` if(words==null)words=new PlaybackWords(asrStats);; `MainActivity.java:1856` recognizer = onDevice ? SpeechRecognizer.createOnDeviceSpeechRecognizer(this)

### 音響分類 (`acoustic_classification`)
- **main (旧)**: `absent` — No acoustic classifier present.
- **Phase 8 (中間)**: `reachable_if_enabled` — YamNet TFLite is wired in PlaybackService for playback audio blocks when the yamnet flag is on (fresh onboarding only sets it; flag has no UI toggle) and the 4.1 MB model is downloaded. Native inference unverified.
  - 根拠: `PlaybackService.java:137` boolean installed=SoundModel.yam(this).isFile(), asr=SoundModel.ready(this);; `PlaybackService.java:171` if(installed && Store.get(this).flag("yamnet"))AudioFanout.offer(yamQueue,new Block(block,blockStart,blockEnd,; `PlaybackService.java:206` if(yam==null)yam=new YamNet(SoundModel.yam(this));; `SoundModel.java:56` static File yam(Context c){return new File(folder(c),"yamnet.tflite");}

### 記憶保存 (`memory_save`)
- **main (旧)**: `reachable_if_enabled` — Manual memory add + chat memory extraction (extract toggle in settings) + screen memory candidates (screenCandidates toggle) write Store entries. No NarrativeMemory/MemoryArchive.
- **Phase 8 (中間)**: `reachable_if_enabled` — Manual memory add, chat history storage and (with history) saved chat are reachable. BUT screen memory candidates and workTitle are in DEBUG-only developer settings; chat extraction flag `extract` is never writable from UI (dead); per-work NarrativeMemory needs workTitle (debug-only) -> effectively unreachable in release; Phase 9 MemoryArchive is unconnected.
- **Phase 10**: `reachable_if_enabled` — Manual memory add, chat history storage and (with history) saved chat are reachable. BUT screen memory candidates and workTitle are in DEBUG-only developer settings; chat extraction flag `extract` is never writable from UI (dead); per-work NarrativeMemory needs workTitle (debug-only) -> effectively unreachable in release; Phase 10 adds CompanionMemory/EpisodicMemoryEngine writes on chat save, co-viewing observations and memory-sink mirroring (Android SQLite episodic DB; JVM unverified).
  - 根拠: `ChatPanel.java:226` try { relation = CompanionMemory.get(store.context()).relationshipSummary(); } catch (RuntimeException ignored; `ChatPanel.java:233` String work = ViewingSession.clean(store.text("workTitle", ""));; `ChatPanel.java:243` var memory = CompanionMemory.get(store.context());; `ChatPanel.java:244` String work = ViewingSession.clean(store.text("workTitle", ""));

### 記憶検索 (`memory_recall`)
- **main (旧)**: `reachable_if_enabled` — Store.related / MemoryRank retrieval is used by chat context; no NarrativeMemory/MemoryArchive. 1-kanji queries fail in Rules/MemoryRank (measured in regression).
- **Phase 8 (中間)**: `reachable_if_enabled` — Reachable retrieval is Store.related/MemoryRank (chat context) + Diary search; MemoryRank/Rules drop 1-kanji queries. NarrativeMemory.context() is only called in legacy evaluate() after the autonomous() early return; MemoryArchive.search has zero production callers (unconnected). The rich narrative recall/resume/reappearance pipeline is legacy-only (mock/legacyCompanion) and is NOT injected into the v3 device/cloud prompt.
- **Phase 10**: `reachable_if_enabled` — Reachable retrieval is Store.related/MemoryRank (chat context) + Diary search; MemoryRank/Rules drop 1-kanji queries. NarrativeMemory.context() is only called in legacy evaluate() after the autonomous() early return; MemoryArchive is called via CompanionMemory; Phase 10 CompanionMemory search (legacy default / episodic / shadow toggle in 記憶管理UI) + promptContext in cloud think only; EpisodicMemoryEngine over AndroidSqliteStore is not JVM-executed. The rich narrative recall/resume/reappearance pipeline is legacy-only (mock/legacyCompanion) and is NOT injected into the v3 device/cloud prompt.
  - 根拠: `MuseOverlay.java:537` CompanionMemory.get(this);; `MuseOverlay.java:1981` CompanionMemory.get(this).observeTurn("assistant", text, System.currentTimeMillis(),; `MuseOverlay.java:2044` var memory = CompanionMemory.get(this);; `MuseOverlay.java:2133` var relatedRows = store.related(query);

### 人格 (`personality`)
- **main (旧)**: `reachable_if_enabled` — CharacterProfile/Prompts reachable in chat/observe; embedded Qwen model requires download.
- **Phase 8 (中間)**: `reachable_if_enabled` — CharacterProfile/Prompts and AutonomyPersona/PersonaLines exist. In Phase 8/9 the v3 persona prompt is used for cloud think calls; device-only mode has local templates/body. Mock default shows canned lines. PersonaLines plain-mode leak measured (F-017).
- **Phase 10**: `reachable_if_enabled` — CharacterProfile/Prompts and AutonomyPersona/PersonaLines exist. In Phase 8/9 the v3 persona prompt is used for cloud think calls; device-only mode has local templates/body. Mock default shows canned lines. Phase 10 adds PersonalityLayer/conversation guards and fixes the PersonaLines plain-mode leak (F-017 regression behavior_ok; personality_conversation_guard is static-only/unverified on device).
  - 根拠: `Ai.java:146` CharacterProfile profile = CharacterProfile.configured(store);; `Ai.java:151` : AutonomyPersona.prefix(profile);; `Ai.java:152` system = prefix + (request.task.equals("think") ? AutonomyPersona.THOUGHT_SCHEMA : AutonomyPersona.REFLECTION_

### 感情 (`emotion`)
- **main (旧)**: `reachable` — Mood/Miru/Appraisal/EmotionContinuity are updated by overlay events in every mode (mock included) once overlay permission is granted. Pure-Java expressions measured; rendering unverified.
  - 根拠: `MuseOverlay.java:175` String expression = mood.expression();; `MuseOverlay.java:187` mood.event(previous == LifeEngine.Action.TEA ? "tea" : "rest");; `MuseOverlay.java:354` mood.event(line.emotion());

### 会話 (`conversation`)
- **main (旧)**: `reachable_if_enabled` — ChatPanel sends to Ai.run. Default mode is mock (canned replies). Real conversation needs embedded Qwen model download (local) or cloud/local API. UI offers mode selection in settings.
- **Phase 8 (中間)**: `reachable_if_enabled` — Default fresh install is mode=mock (canned replies 【モック】). Real user conversation requires cloud AI + API key + shareContext (paid API) or external local URL (localhost). Device-only mode ('端末内のみ') refuses chat with DEVICE_ONLY. No on-device generative conversation is available in this ref.
  - 根拠: `Ai.java:29` static final String DEVICE = "device";; `Ai.java:30` static final String DEVICE_ONLY = "端末内のみで過ごしています。AI との会話には設定で DeepSeek などを選んでください";; `Ai.java:83` return "deepseek".equals(s.text("provider","")) && "cloud".equals(s.text("mode",""));; `Ai.java:88` s.flag("deepseek".equals(s.text("provider","")) ? "deepseekImages" : "cloudVision");

### API要求 (`api_request`)
- **main (旧)**: `reachable_if_enabled` — Ai.online supports cloud/local/embedded. Cloud/local HTTP gated by shareContext/offline/HTTPS/localhost; embedded Qwen runs locally after model download.
- **Phase 8 (中間)**: `reachable_if_enabled` — Ai.online calls cloud/local endpoints only outside mock; CloudConsent requires generative mode, shareContext consent, not offline and pinned DeepSeek key for Flash; external endpoints must be HTTPS, local mode loopback only; keys in Android Keystore. Default mock performs 0 network calls.
  - 根拠: `Ai.java:112` if (mode.equals("mock")) return mock(request);; `Ai.java:119` if(selecting && (!deepseek || !store.flag("tools") || !store.flag("observe") || !store.flag("shareContext"))); `Ai.java:123` URI uri = Rules.endpoint(base, store.flag("offline"), localMode);; `Ai.java:126` boolean share = local || store.flag("shareContext");

### 身体反応 (`body_reaction`)
- **main (旧)**: `reachable` — Mood-driven expressions/gestures and LifeEngine are reachable in overlay.
- **Phase 8 (中間)**: `reachable` — Mood-driven expressions/gestures + BodyReflex run on screen/audio events; Phase 9 BodyPresence is only invoked inside `if (autonomous() && eligible())` (requires mode != mock; default mock skips it). BodyPresence treats outcome boolean as 'win' for both win/loss (measured).
  - 根拠: `MuseOverlay.java:193` gesture("sit_down",true,.8f);; `MuseOverlay.java:196` gesture("stand_up",true,.8f);; `MuseOverlay.java:234` if(!nativePack() && (stage.equals("ponder") || stage.equals("page")))gesture("nod",true,.6f);; `MuseOverlay.java:235` if(!nativePack() && (stage.equals("satisfied") || stage.equals("wake")))gesture("nod",true,.85f);

### 再起動 (`restart`)
- **main (旧)**: `reachable` — SQLite (entries/narrative/api_usage) + SharedPreferences persist settings, conversation, diary, life/mood, NarrativeMemory and AutonomyHost state (autonomy:v3). Resume/consume details: NarrativeMemory resume is legacy-only; AutonomyHost saves every 60s and asynchronously in onDestroy.
  - 根拠: `MuseOverlay.java:534` @Override public void onCreate() {; `MuseOverlay.java:535` super.onCreate();; `MuseOverlay.java:2487` if (autonomy != null) autonomy.close();; `AutonomyHost.java:171` if (AutonomyState.forgetWork(engine, title) > 0) store.narrative().write(KEY, AutonomyState.save(engine, reten

### 削除 (`deletion`)
- **main (旧)**: `reachable` — Memory edit dialog deletes single entries (Store.delete + Diary.forgetSource); work view deletes NarrativeMemory work + tagged entries + diary + AutonomyState.forgetWork; clear-all stops services, clears keystore/character pack/DB/prefs and LifeHost. Known defects: in-process NarrativeRecall retains deleted entry; AutonomyHost.close queues a worker save AFTER clearAll and rewrites autonomy:v3; MemoryArchive is unconnected. stopAll sets observe=false.
- **Phase 8 (中間)**: `reachable` — Memory edit dialog deletes single entries (Store.delete + Diary.forgetSource); work view deletes NarrativeMemory work + tagged entries + diary + AutonomyState.forgetWork; clear-all stops services, clears keystore/character pack/DB/prefs and LifeHost. Known defects: in-process NarrativeRecall retains deleted entry; AutonomyHost.close queues a worker save AFTER clearAll and rewrites autonomy:v3; MemoryArchive is unconnected. stopAll does NOT clear observe/audioContext flags (consent toggle stays ON after '即時停止').
- **Phase 10**: `reachable` — Memory edit dialog deletes single entries (Store.delete + Diary.forgetSource); work view deletes NarrativeMemory work + tagged entries + diary + AutonomyState.forgetWork; clear-all stops services, clears keystore/character pack/DB/prefs and LifeHost. Known defects: in-process NarrativeRecall retains deleted entry; AutonomyHost.close queues a worker save AFTER clearAll and rewrites autonomy:v3; MemoryArchive is connected via CompanionMemory (Phase 10). stopAll does NOT clear observe/audioContext flags (consent toggle stays ON after '即時停止').
  - 根拠: `MuseOverlay.java:53` saveNarrative.run();; `MuseOverlay.java:1561` saveNarrative.run();; `MuseOverlay.java:2487` if (autonomy != null) autonomy.close();; `MuseOverlay.java:2500` if (LifeHost.owns(life)) {

### 電池/熱制御 (`battery_control`)
- **main (旧)**: `reachable` — Power-save/battery<=20 slows/limits observation, thermal>=MODERATE/SEVERE slows/pauses observation and PlaybackService drops ASR in power save. AdaptiveTurbo.slow mode is pure Java (measured); real-device thermal/battery values unverified.
  - 根拠: `MuseOverlay.java:261` saving = conserveObservationPower();; `MuseOverlay.java:319` if (store.number("lifeSupport", 0) > 0) return conserveObservationPower() ? 6 * 60000L : 3 * 60000L;; `MuseOverlay.java:672` || conserveObservationPower())return;; `MuseOverlay.java:696` conserveObservationPower(),!atHome,screenChange.kind()==ScreenChangeAnalyzer.Kind.STATIC,

### 再生音キャプチャ (`playback_audio_capture`)
- **main (旧)**: `absent` — No AudioPlaybackCapture/PlaybackService in this ref.
- **Phase 8 (中間)**: `reachable_if_enabled` — PlaybackService uses AudioPlaybackCaptureConfiguration (UID-filtered MEDIA/GAME) + MediaProjection consent + RECORD_AUDIO. DRM/opt-out apps may refuse; no microphone capture path exists.
  - 根拠: `PlaybackService.java:14` private AudioPlaybackCaptureConfiguration config;; `PlaybackService.java:94` config=new AudioPlaybackCaptureConfiguration.Builder(projection).addMatchingUid(uid); `PlaybackService.java:127` private void capture(int token,AudioPlaybackCaptureConfiguration bound){

### ユーザー音声入力(OS STT) (`user_voice_input`)
- **main (旧)**: `reachable_if_enabled` — ChatPanel microphone button opens Android SpeechRecognizer (on-device if available, otherwise external consent dialog). It is push-to-talk into the chat field, not continuous user-speech VAD; no mic audio reaches ContextEngine/AudioEchoGuard.
  - 根拠: `MainActivity.java:106` startSpeech();; `MainActivity.java:353` chat = new ChatPanel(this, voice, () -> { overlayVoice = false; startSpeech(); });; `MainActivity.java:1834` private void startSpeech() {

### 自律人格v3エンジン (`v3_autonomy_engine`)
- **main (旧)**: `disabled` — Not present in main (Phase 7/embedded Qwen path only).
- **Phase 8 (中間)**: `reachable_if_enabled` — AutonomyHost is enabled unless legacyCompanion; however autonomous() requires mode != 'mock' (fresh install default mock), so v3 decisions only run after choosing device/cloud/local. Cloud think calls require CloudConsent/shareContext. 31-minute soak used offline counting mock and bypassed MuseOverlay/AdaptiveTurbo.
  - 根拠: `MuseOverlay.java:291` // Autonomous persona engine v3 (Issue #5, 2026-12-16). Null only with the developer switch "legacyCompanion".; `MuseOverlay.java:297` private boolean autonomous() { return autonomy != null && !"mock".equals(store.text("mode", "mock")); }; `MuseOverlay.java:576` if (AutonomyHost.enabled(store)) {; `AutonomyHost.java:107` static boolean enabled(Store store) { return !store.flag("legacyCompanion"); }

### MemoryArchive(Phase9) (`memory_archive_phase9`)
- **main (旧)**: `absent` — Not present in this ref.
- **Phase 9 (新)**: `unconnected` — MemoryArchive/MemorySalientIndex have zero production callers; only Store.delete writes a tombstone to narrative storage. F-002/F-011/F-018 remain class-level defects, not reachable UI behaviour.
- **Phase 10**: `reachable_if_enabled` — Connected in Phase 10 via CompanionMemory (init + search/promptContext); search backend default is legacy with a UI toggle (legacy/episodic/shadow). F-002/F-011 fixed; F-018 archive path fixed, reachable Rules/MemoryRank still fail 1-kanji.
  - 根拠: `CompanionMemory.java:111` try { store.memoryArchive(); } catch (RuntimeException ignored) {}; `CompanionMemory.java:421` var archive = store.memoryArchive();; `CompanionMemory.java:491` return store.memoryArchive().search(query == null ? "" : query,; `Store.java:278` if (archive != null) archive.delete(rowId); else MemoryArchive.markDeleted(narrative(), rowId);

### AudioEchoGuard (`audio_echo_guard`)
- **main (旧)**: `absent` — Not present in this ref.
- **Phase 9 (新)**: `disabled` — PlaybackService always constructs AudioEchoGuard.Inputs with micAvailable=false (no microphone path); the guard returns before the hysteresis branch and the Decision/echoDecision is never consumed by speech/body logic. F-001 is therefore a latent class bug, not a current user-visible path.
  - 根拠: `PlaybackService.java:164` echoDecision=echoGuard.observe(blockStart,new AudioEchoGuard.Inputs(false,aecAvailable,echoRoute,; `PlaybackService.java:25` private final AudioEchoGuard echoGuard=new AudioEchoGuard();; `PlaybackService.java:26` private volatile AudioEchoGuard.Decision echoDecision;

### UncertaintyPolicy (`uncertainty_policy`)
- **main (旧)**: `absent` — Not present in this ref.
- **Phase 9 (新)**: `unconnected` — UncertaintyPolicy is only referenced by an unused helper PerceptionIntegration.uncertainty(); PerceptionPacket.confidence/Packet does not call it. F-010 is class-level/unconnected.
  - 根拠: `PerceptionIntegration.java:64` static UncertaintyPolicy.Assessment uncertainty(PerceptionPacket.Packet packet, boolean screenAvailable,; `PerceptionIntegration.java:66` return UncertaintyPolicy.assess(UncertaintyPolicy.fromPacket(packet, screenAvailable, audioAvailable, apiStale; `PerceptionIntegration.java:64` static UncertaintyPolicy.Assessment uncertainty(PerceptionPacket.Packet packet, boolean screenAvailable,

### Episodic記憶エンジン(Phase10) (`episodic_memory_engine`)
- **main (旧)**: `absent` — Not present in this ref (Phase 9 and earlier).
- **Phase 10**: `reachable_if_enabled` — Phase 10: EpisodicMemoryEngine over AndroidSqliteStore (CompanionMemory facade). Initialized on app/overlay start, mirrors Store entries and records chat/co-viewing memories; search mode default legacy and switchable (legacy/episodic/shadow) from 記憶管理 UI. Android SQLite backend/native migration not executed on JVM; device verification required.
  - 根拠: `MainActivity.java:80` CompanionMemory.get(this);; `MainActivity.java:596` try { rel = CompanionMemory.get(this).relationshipSummary(); } catch (RuntimeException ignored) {}; `MainActivity.java:1158` CompanionMemory companionMemory = CompanionMemory.get(this);; `MainActivity.java:1193` companionMemory.setSearchMode(next);

### 会話ガード/保留発話(Phase10) (`personality_conversation_guard`)
- **main (旧)**: `absent` — Not present in this ref (Phase 9 and earlier).
- **Phase 10**: `reachable` — Phase 10: PersonalityLayer (ConversationGuard question/praise/repetition budgets, dependency/sycophancy suppression, PendingSpeechQueue TTL, StanceLedger) is attached to AutonomyEngine in AutonomyHost with default-on flags personalityLabBudgets/PendingQueue/ChatGuard; hidden read-only flags (no UI toggle). PersonalityPromptAssembler used in Ai prompts. Pure-Java logic only partially probed; Android integration not device-tested.
  - 根拠: `AutonomyHost.java:82` if (engine != null && (budgets || pending)) engine.personalityLayer(new PersonalityLayer(budgets, pending));; `AutonomyHost.java:84` engine.personalityLayer(new PersonalityLayer(false, false));; `Ai.java:150` String prefix = labPrompts ? PersonalityPromptAssembler.thinkSystem(store.context(), profile, ""); `Ai.java:156` system = PersonalityPromptAssembler.chatSystem(store.context(), profile)

### AudioPacing(Phase10) (`audio_pacing`)
- **main (旧)**: `absent` — Not present in this ref.
- **Phase 10**: `reachable` — Phase 10 AudioPacing shared by legacy/v3 paths; marks salient audio for one observation.
  - 根拠: `MuseOverlay.java:1233` private final AudioPacing audioPacing = new AudioPacing();

### 物語想起/再開/再登場 (`narrative_resume_reappearance_recall`)
- **main (旧)**: `absent` — No NarrativeMemory pipeline in main.
- **Phase 8 (中間)**: `unconnected` — NarrativeMemory.takeResume(), reappearance() and context() calls sit inside legacy evaluate() AFTER `if (autonomous()) ... return;` in MuseOverlay; the production v3 path (device/cloud) only runs NarrativeLink.frame()/modelReply() and never consumes them. Resume/reappearance/recall are reachable only in mock/legacyCompanion modes.
  - 根拠: `MuseOverlay.java:2142` NarrativeMemory.Resume resume = narrative == null ? null : narrative.takeResume();; `MuseOverlay.java:2140` ? narrative.reappearance(frame.text(), System.currentTimeMillis()) : Appraisal.Feeling.NONE;; `MuseOverlay.java:2225` story = narrative.context(frame.text() + " " + evidence, System.currentTimeMillis(), store.number("narrativeTo

## 4. 設定フラグの到達可能性（読み取り vs UI書き込み）

UIから書き込めないフラグ、デバッグビルド限定フラグ、オンボーディング時のみ設定されるフラグを機械抽出した。

### main (旧)
- オンボーディング既定: ordinaryApps_wildcard_default_true=False, legacy_expression=False, sets_mode=False
- UI書き込みなし（読むだけ）: `embeddedVision`
- DEBUG開発者設定のみ: ``
- オンボーディング時のみ書き込み: ``

| フラグ | 分類 | UI書き込み箇所 |
| --- | --- | --- |
| `extract` | `ui_reachable` | MainActivity.java:238(settings/ui_regular) |
| `screenCandidates` | `ui_reachable` | MainActivity.java:239(settings/ui_regular) |
| `sampleViewing` | `ui_reachable` | MainActivity.java:210(settings/ui_regular) |
| `ocrChinese` | `ui_reachable` | MainActivity.java:178(settings/ui_regular) |
| `shareContext` | `ui_reachable` | MainActivity.java:235(settings/ui_regular) |
| `speakProactive` | `ui_reachable` | MainActivity.java:176(settings/ui_regular) |

### Phase 8 (中間)
- オンボーディング既定: choices_expression=store.prefs.getBoolean("observe", true),
                    store.prefs.getBoolean("audioContext", true), store.prefs.getBoolean("tools", true), observe_default_true=True, audioContext_default_true=True, tools_default_true=True, ordinaryApps_wildcard_default_true=True, legacy_expression=True, sets_mode=False
- UI書き込みなし（読むだけ）: `adaptiveTurbo`, `deepseek`, `disableBlink`, `disableBreathing`, `disableLipSync`, `extract`, `localVision`, `muteViewingVoice`, `ocrChinese`, `perceptionHygiene`, `researchPerceptionModules`, `restMovement`, `saveProactive`
- DEBUG開発者設定のみ: `legacyCompanion`, `lightBubble`, `logs`, `screenCandidates`, `workTitle`
- オンボーディング時のみ書き込み: `joinedV1`, `playbackWords`, `sampleViewing`, `yamnet`

| フラグ | 分類 | UI書き込み箇所 |
| --- | --- | --- |
| `extract` | `read_only_never_written_in_ui` | — |
| `screenCandidates` | `ui_debug_only` | MainActivity.java:877(developerSettings/ui_debug_only) |
| `workTitle` | `ui_debug_only` | MainActivity.java:874(developerSettings/ui_debug_only); MuseOverlay.java:890(render/runtime_internal) |
| `narrativeMemory` | `ui_reachable` | MainActivity.java:811(settings/ui_regular) |
| `ordinaryApps` | `ui_reachable` | MainActivity.java:285(startOverlay/onboarding); MainActivity.java:792(settings/ui_regular) |
| `yamnet` | `ui_onboarding_only` | MainActivity.java:286(startOverlay/onboarding) |
| `playbackWords` | `ui_onboarding_only` | MainActivity.java:286(startOverlay/onboarding) |
| `sampleViewing` | `ui_onboarding_only` | MainActivity.java:286(startOverlay/onboarding) |
| `ocrChinese` | `read_only_never_written_in_ui` | — |
| `shareContext` | `ui_reachable` | MainActivity.java:1060(flashSettings/consent_dialog); MainActivity.java:809(settings/ui_regular) |
| `speakProactive` | `ui_reachable` | MainActivity.java:690(settings/ui_regular); SettingsMigration.java:138(applyPreset/migration) |
| `researchPerceptionModules` | `research_unexposed_flag` | — |
| `legacyCompanion` | `ui_debug_only` | MainActivity.java:879(developerSettings/ui_debug_only) |

### Phase 9 (新)
- オンボーディング既定: choices_expression=store.prefs.getBoolean("observe", true),
                    store.prefs.getBoolean("audioContext", true), store.prefs.getBoolean("tools", true), observe_default_true=True, audioContext_default_true=True, tools_default_true=True, ordinaryApps_wildcard_default_true=True, legacy_expression=True, sets_mode=False
- UI書き込みなし（読むだけ）: `adaptiveTurbo`, `deepseek`, `disableBlink`, `disableBreathing`, `disableLipSync`, `extract`, `localVision`, `muteViewingVoice`, `ocrChinese`, `perceptionHygiene`, `researchPerceptionModules`, `restMovement`, `saveProactive`
- DEBUG開発者設定のみ: `legacyCompanion`, `lightBubble`, `logs`, `screenCandidates`, `workTitle`
- オンボーディング時のみ書き込み: `joinedV1`, `playbackWords`, `sampleViewing`, `yamnet`

| フラグ | 分類 | UI書き込み箇所 |
| --- | --- | --- |
| `extract` | `read_only_never_written_in_ui` | — |
| `screenCandidates` | `ui_debug_only` | MainActivity.java:877(developerSettings/ui_debug_only) |
| `workTitle` | `ui_debug_only` | MainActivity.java:874(developerSettings/ui_debug_only); MuseOverlay.java:915(render/runtime_internal) |
| `narrativeMemory` | `ui_reachable` | MainActivity.java:811(settings/ui_regular) |
| `ordinaryApps` | `ui_reachable` | MainActivity.java:285(startOverlay/onboarding); MainActivity.java:792(settings/ui_regular) |
| `yamnet` | `ui_onboarding_only` | MainActivity.java:286(startOverlay/onboarding) |
| `playbackWords` | `ui_onboarding_only` | MainActivity.java:286(startOverlay/onboarding) |
| `sampleViewing` | `ui_onboarding_only` | MainActivity.java:286(startOverlay/onboarding) |
| `ocrChinese` | `read_only_never_written_in_ui` | — |
| `shareContext` | `ui_reachable` | MainActivity.java:1060(flashSettings/consent_dialog); MainActivity.java:809(settings/ui_regular) |
| `speakProactive` | `ui_reachable` | MainActivity.java:690(settings/ui_regular); SettingsMigration.java:138(applyPreset/migration) |
| `researchPerceptionModules` | `research_unexposed_flag` | — |
| `legacyCompanion` | `ui_debug_only` | MainActivity.java:879(developerSettings/ui_debug_only) |

### Phase 10
- オンボーディング既定: choices_expression=store.prefs.getBoolean("observe", true),
                    store.prefs.getBoolean("audioContext", true), store.prefs.getBoolean("tools", true), observe_default_true=True, audioContext_default_true=True, tools_default_true=True, ordinaryApps_wildcard_default_true=True, legacy_expression=True, sets_mode=False
- UI書き込みなし（読むだけ）: `adaptiveTurbo`, `deepseek`, `disableBlink`, `disableBreathing`, `disableLipSync`, `episodicSpontaneous`, `extract`, `hgb7Shadow`, `localVision`, `muteViewingVoice`, `ocrChinese`, `perceptionHygiene`, `personalityLabBudgets`, `personalityLabChatGuard`, `personalityLabPendingQueue`, `personalityLabPrompts`, `personalityLabSilence`, `researchPerceptionModules`, `restMovement`, `saveProactive`
- DEBUG開発者設定のみ: `legacyCompanion`, `lightBubble`, `logs`, `screenCandidates`, `workTitle`
- オンボーディング時のみ書き込み: `joinedV1`, `playbackWords`, `sampleViewing`, `yamnet`

| フラグ | 分類 | UI書き込み箇所 |
| --- | --- | --- |
| `extract` | `read_only_never_written_in_ui` | — |
| `screenCandidates` | `ui_debug_only` | MainActivity.java:887(developerSettings/ui_debug_only) |
| `workTitle` | `ui_debug_only` | MainActivity.java:884(developerSettings/ui_debug_only); MuseOverlay.java:919(render/runtime_internal) |
| `narrativeMemory` | `ui_reachable` | MainActivity.java:821(settings/ui_regular) |
| `ordinaryApps` | `ui_reachable` | MainActivity.java:287(startOverlay/onboarding); MainActivity.java:802(settings/ui_regular) |
| `yamnet` | `ui_onboarding_only` | MainActivity.java:288(startOverlay/onboarding) |
| `playbackWords` | `ui_onboarding_only` | MainActivity.java:288(startOverlay/onboarding) |
| `sampleViewing` | `ui_onboarding_only` | MainActivity.java:288(startOverlay/onboarding) |
| `ocrChinese` | `read_only_never_written_in_ui` | — |
| `shareContext` | `ui_reachable` | MainActivity.java:1070(flashSettings/consent_dialog); MainActivity.java:819(settings/ui_regular) |
| `speakProactive` | `ui_reachable` | MainActivity.java:700(settings/ui_regular); SettingsMigration.java:138(applyPreset/migration) |
| `researchPerceptionModules` | `research_unexposed_flag` | — |
| `legacyCompanion` | `ui_debug_only` | MainActivity.java:889(developerSettings/ui_debug_only) |

## 5. 呼び出しグラフ・配線の機械検査結果

| 検査項目 | main (旧) | Phase 8 (中間) | Phase 9 (新) | Phase 10 |
| --- | --- | --- | --- | --- |
| `legacy_only_evaluate_calls` | {'takeResume': False, 'reappearance': False, 'narrative_context': False, 'work_title_pending': False} | {'takeResume': True, 'reappearance': True, 'narrative_context': True, 'work_title_pending': True} | {'takeResume': True, 'reappearance': True, 'narrative_context': True, 'work_title_pending': True} | {'takeResume': True, 'reappearance': True, 'narrative_context': True, 'work_title_pending': True} |
| `presence_requires_autonomous` | False | True | True | True |
| `echo_mic_false_constant` | False | False | True | True |
| `echo_decision_consumed` | False | False | False | False |
| `microphone_capture_present` | False | False | False | False |
| `memory_archive_connected` | False | False | False | True |
| `uncertainty_connected` | False | False | False | False |
| `work_title_debug_only` | False | True | True | True |
| `extract_never_written` | False | True | True | True |
| `screen_candidates_debug_only` | False | True | True | True |
| `ordinary_apps_wildcard_default` | False | True | True | True |
| `onboarding_sets_mode` | False | False | False | False |
| `stop_all_sets_observe_false` | True | False | False | False |
| `reappearance_v3_wired` | False | False | False | False |
| `take_resume_v3_wired` | False | False | False | False |
| `narrative_context_v3_wired` | False | False | False | False |

### 主要な呼び出し箇所（最新=Phase 10）

- `Store.memoryArchive()` のStore外呼び出し: **3 件**（未接続=False）
  - 削除時のみ `MemoryArchive.markDeleted` が呼ばれる: `Store.java:278`; `Store.java:297`
- `AudioEchoGuard.Inputs(false, ...)` 固定呼び出し: `PlaybackService.java:164` echoDecision=echoGuard.observe(blockStart,new AudioEchoGuard.Inputs(false,aecAva
- `echoDecision()/echoSummary()` の参照（定義以外）: `PlaybackService.java:29`, `PlaybackService.java:30`
- `MuseOverlay.evaluate()` 行 2095 / `if (autonomous())` 行 2097: takeResume=[(2142, True)], reappearance=[(2140, True)], context=[(2225, True)]
- 全削除と onDestroy の順序（静的）: `MuseOverlay.java:53` saveNarrative.run();; `MuseOverlay.java:1561` saveNarrative.run();; `MuseOverlay.java:2487` if (autonomy != null) autonomy.close();; `MuseOverlay.java:2500` if (LifeHost.owns(life)) {; `MuseOverlay.java:2503` saveNarrative.run();; `MainActivity.java:1819` try { Keys.clear(); CharacterPack.clear(this); store.clearAll(); LifeHost.reset(); home(); }
- `AutonomyHost.close/save`: `AutonomyHost.java:196` void close() {; `AutonomyHost.java:198` worker.execute(this::save);; `AutonomyHost.java:199` worker.shutdown();; `AutonomyHost.java:278` private void save() {

## 6. 監査上の要点（要約・最新ref基準）

1. **Phase 10 で接続・修正された領域**: `CompanionMemory` が `Store.memoryArchive()` を呼び、`MemoryArchive`/`EpisodicMemoryEngine` が配線された（`memory_archive_connected=True`）。`Rules.permittedPackage` の wildcard 機密除外、`PerceptionRules` の勝敗語彙・否定、`MemoryArchive` の tombstone、`UncertaintyPolicy`/`PersonaLines` 等は回帰プローブで behavior_ok（詳細は `REGRESSION_REPORT.md`）。
2. **未接続のまま残る領域**: `AudioEchoGuard` は最新でも `micAvailable=false` 固定（`echo_mic_false_constant=True`）・返り値未消費（`echo_decision_consumed=False`）、マイクキャプチャ経路なし（`microphone_capture_present=False`）。`NarrativeMemory.context()/takeResume()/reappearance()` と `workTitle` 自動提案は最新でも legacy `evaluate()` の `if (autonomous()) return;` より後（`legacy_only_evaluate_calls={"takeResume": true, "reappearance": true, "narrative_context": true, "work_title_pending": true}`）。
3. **既定のプライバシー設定**: 最新refの新規オンボーディングは `ordinaryApps` wildcard 既定=`True`、observe/audioContext を既定ON。rules の wildcard 機密除外は `Rules.permittedPackage` の回帰プローブ（`REG-F007`）で確認。main は allow リスト既定空で wildcard なし。
4. **通常UIから書けない設定（最新ref）**: UI書き込みなしフラグ=`['adaptiveTurbo', 'deepseek', 'disableBlink', 'disableBreathing', 'disableLipSync', 'episodicSpontaneous', 'extract', 'hgb7Shadow', 'localVision', 'muteViewingVoice', 'ocrChinese', 'perceptionHygiene', 'personalityLabBudgets', 'personalityLabChatGuard', 'personalityLabPendingQueue', 'personalityLabPrompts', 'personalityLabSilence', 'researchPerceptionModules', 'restMovement', 'saveProactive']`、デバッグ限定=`['legacyCompanion', 'lightBubble', 'logs', 'screenCandidates', 'workTitle']`、オンボーディング時のみ=`['joinedV1', 'playbackWords', 'sampleViewing', 'yamnet']`。`extract_never_written=True`, `work_title_debug_only=True`, `screen_candidates_debug_only=True`。
5. **停止と削除（最新ref）**: `stopAll` が observe/audioContext を false にする=`False`。全削除後の `AutonomyHost.close` 遅延保存による `autonomy:v3` 再作成は最新でも回帰 `REG-E2E07` / S8 で再現（`REGRESSION_REPORT.md`）。
6. **未検証（実機）**: ML Kit OCR、SenseVoice/Silero/YAMNetネイティブ、AudioPlaybackCapture/MediaProjection、実マイク/AEC、描画/FPS/発熱/電池/PSS、実Android SQLite（Phase 10の `EpisodicMemoryEngine`/`AndroidSqliteStore` 含む）、実LLM API、既存Gradleテスト。Phase 10固有の `PersonalityLayer`/`PendingSpeechQueue`/`ConversationGuard`/`AudioPacing` は静的監査のみ。
