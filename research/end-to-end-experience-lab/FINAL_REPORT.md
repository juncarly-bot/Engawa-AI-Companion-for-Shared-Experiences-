# FINAL_REPORT — Engawa End-to-End Shared Experience Evaluation Lab

- 評価日: 2026-12-19 (JST) / ラボ版 v1.0.0
- 独立評価担当として、製品コード・Android本体・他担当実装を変更せずに検証した。Gradle・エミュレーターは実行していない（競合回避）。
- 有料API呼び出し **0回** / 封印評価データ（Astra） **未使用** / PC連携 **未使用**。
- 証拠区分は常に明示: 実測(JVM)/実測(JVM・実メディア)/静的分析/代理(スクリプトLLM等)/未検証(実機)。**単一の総合点で重大な不具合を隠さない**。

## 1. エグゼクティブ・サマリー

1. **評価対象**: main `99254f90809b` / Phase 8 `6a400593aa6a` / Phase 9 `19bef4615dfa`。Phase 10 は `origin/feature/phase10-integrated-companion` `aa70e5e0fb30` として同一条件で評価した（評価中に公開された場合はそのSHAを記録）。 任意のSHAは `--phase10-ref <SHA>` で全評価を再実行できる。
2. **最新（Phase 10）で到達可能な高重要度問題** (4件): **E2E-001** v3実行経路が物語記憶の想起・長期不在の再開・人物再登場を呼び出さない（legacy evaluate()専用のまま） / **E2E-002** BodyPresence が勝敗を boolean で潰し、敗北でも勝利アニメーション win を返す（省電力時は fastBody 抑止で顕在化） / **E2E-003** 全データ削除後も AutonomyHost.close の非同期保存が narrative の autonomy:v3 を再作成する / **E2E-004** 既定の初回起動は mode=mock の固定応答のみ／実会話は有料クラウドAPI必須で端末内モードは会話を拒否。これらは総合点に埋め込まず、ダッシュボード上部の重大バナーと `FAILURE_CASES.json` の `current_reachable_high_ids` に列挙している。
3. **旧高重要度の潜在バグ**: 最新refでは該当なし（Phase 10 で F-001/F-002 の回帰プローブが behavior_ok）。
4. **Phase 10で修正確認された旧所見** (13件): **F-001**, **F-002**, **F-007**, **F-003**, **F-004**, **F-005**, **F-010**, **F-011**, **F-006**, **F-015**, **F-016**, **F-017**, **F-008**。回帰プローブが behavior_ok になり、重大回帰ターゲットの一部も緑化した（詳細は `REGRESSION_REPORT.md`）。 旧F-018は部分修正（REGRESSION_REPORT参照）。
5. **実メディアE2E（Phase 10）**: 8シナリオのハードチェック 34/43。重要イベント（勝敗）捕捉率 0.8333 {'correct': 5, 'false_positive': 1}。不要反応ウィンドウ違反 2/6。想起チェック 18/20。事実・保留チェック 3/4。削除チェック 3/4。プライバシー違反 0 件。これは実PNG/WAV入力＋OCR/ASR/LLM代理＋JVMホストアダプタの実測であり、実機性能・実LLM品質ではない。
6. **静的実行経路監査**: Phase 9 では MemoryArchive は本番呼び出し0件、UncertaintyPolicy は未使用ヘルパー参照のみ、AudioEchoGuard は micAvailable=false 固定・返り値未消費だった。 Phase 10 では CompanionMemory 経由で MemoryArchive/EpisodicMemoryEngine が接続され、Rules の機密除外・PerceptionRules の語彙/否定・MemoryArchiveのtombstone等が修正された。 一方、NarrativeMemory の想起・再開・再登場は最新でも v3 経路ではなく legacy evaluate() 内のみ、AudioEchoGuard は mic/返り値未接続、新規オンボーディングは mode=mock のまま。
7. **重大4件の回帰テスト**: F-001 / F-002 / F-007 / E2E-003 を常設。全15件の旧所見と新規所見も毎回のランナーで再評価される（`REGRESSION_REPORT.md`）。 最新（Phase 10）の赤: E2E-003。 Phase 10 で緑化: F-001, F-002, F-007。

## 2. 結論（重要度順）

### 2.1 最新（Phase 10）で到達可能な高重要度（未修正）

- **E2E-001 [高] v3実行経路が物語記憶の想起・長期不在の再開・人物再登場を呼び出さない（legacy evaluate()専用のまま）** — 作品ごとの長期記憶は保存・「思い出」タブ表示・日記の材料にはなるが、v3コンパニオンの自発発言・再開の一言・再登場の感情・関連記憶の注入には使われない。長期不在からの復帰や『昨日の話』を製品が主体的に想起する体験は、既定の mock か隠し設定 legacyCompanion の legacy 経路でしか成立しない。
- **E2E-002 [高] BodyPresence が勝敗を boolean で潰し、敗北でも勝利アニメーション win を返す（省電力時は fastBody 抑止で顕在化）** — ゲームの敗北場面でキャラクターが勝利リアクションを取る／ログ・判断トレースと実描画が食い違う。省電力時や presence の直前反応から4.5秒以上経過した敗北で顕在化しやすい。
- **E2E-003 [高] 全データ削除後も AutonomyHost.close の非同期保存が narrative の autonomy:v3 を再作成する** — 『アプリ内データをすべて削除』の直後にも SQLite narrative テーブルへ autonomy:v3（約2.5KB、意見・関心・会話設定等）が残る。ユーザーは全削除したつもりでも人格の内部状態が残り、将来のモデル呼び出しコンテキストに混入し得る。ダウンロード済み音声モデル等も残るが、こちらは個人データではない。
- **E2E-004 [高] 既定の初回起動は mode=mock の固定応答のみ／実会話は有料クラウドAPI必須で端末内モードは会話を拒否** — 『日常的にEngawaを利用した場合』の会話体験は、有料クラウド契約とAPIキー登録なしには成立しない。端末内・オフライン設定のユーザーは表情・生活・記憶は得られても会話はできない。既定状態の返答はモック文で、実品質の評価対象にならない。

### 2.2 中程度（未修正。体験・記憶・プライバシー品質に影響）

- **E2E-005 [中] ユーザー音声入力・発話VAD・AEC/エコーガードが実経路に未接続（Silero/SenseVoice/YAMNetは再生音専用）** — Phase 8/9の音声認識・VAD・音響分類は PlaybackService の AudioPlaybackCapture（前面アプリの再生音）専用で、マイク入力経路が存在しない。AudioEchoGuard は PlaybackService で常に Inputs(micAvailable=false, ...) として呼ばれ、内部のヒステリシス/タイムアウト分岐に入らず、返り値 echoDecision は音声出力・身体反応の抑…
- **E2E-006 [中] Phase 8/9で会話記憶抽出・画面記憶候補・作品名設定が通常UI／リリースから到達不能（mainからの退行）** — ChatPanel は `store.flag("extract")` で会話からの記憶抽出を実行するが、Phase 8/9のどのUIも extract を書き込まない（read_only_never_written_in_ui）。画面からの記憶候補 (screenCandidates) と作品名 (workTitle) は BuildConfig.DEBUG ガード付きの developerSettings にのみ存在し、リリースビル…
- **E2E-007 [中] 字幕と発話の一般的な矛盾を検出せず、誤字幕の主張を OBSERVED 事実として保存。利用者の訂正も事実に反映されない** — PerceptionRules.conflict(text, speechText) は勝敗語の反対・両立マーカーのみを検査し、一般文の OCR字幕 vs ASR発話の矛盾を扱わない。S2の実メディア（字幕『鍵は海に捨てた』/ ASR代理『鍵は金庫にしまった』）では conflict=false のまま、StoryNoteの observed claim『鍵 場所 海』が evidence に海と金庫の両方を含むため OBSERVED …
- **E2E-008 [中] 会話字幕・本文中の勝敗語を試合結果として誤判定し、実メディアの勝敗表示も誤分類／逆転する** — PerceptionRules.outcome() は画面の全OCRテキスト（Accessibility構造＋字幕＋本文）に適用されるため、アニメの会話字幕『あの試合は私たちの負けね』を defeat_or_ko/LOSS と判定し、reflex lose と BodyPresence outcome=true を発火させた（S2 23000ms）。ゲームの実画面では『K.O. + YOU LOSE + GAME OVER』の敗北画面が…
- **E2E-009 [中] 同一の静的リザルト／敗北画面で outcome 判定が毎フレーム再発火し身体反応が反復する** — BodyReflex/fastBody と BodyPresence は PerceptionRules.outcome() を毎フレーム再評価し、画面の新規性（EventDetectorの初出語判定や直前のoutcome状態）を見ない。そのため同一の静的『DEFEATED / RETRY?』画面や『RESULTS / STAGE CLEAR』画面でも、cooldownごとに win/lose 反射が繰り返し発火する。S1では反復DEF…
- **E2E-010 [中] 削除した記憶が同一プロセス内の NarrativeMemory 想起インデックスに残る（indexEntriesが欠落行を除去しない）** — NarrativeMemory.indexEntries(rows) は渡された rows を recall.put するが、以前index済みで今回のrowsから消えた entry/<id> を除去しない（disabled行のみremove）。Store.delete(id) は entries行と日記文だけを消し、MuseOverlayが保持するNarrativeMemoryインスタンスへ通知しない。後から refreshSetti…
- **E2E-011 [中・Phase10で一部修正] Phase 9 MemoryArchive/MemorySalientIndex は本番呼び出し0件で未接続。1文字漢字検索は到達可能な MemoryRank/Rules でも失敗する** — Store.memoryArchive() を呼ぶ本番コードは0件（静的監査 memory_archive.callers_outside_store=[]）。MemoryArchive/MemorySalientIndexはクラス単体テストと旧ラボの専用probeでしか動いていない。一方、実際の記憶選択に使われる Rules.tokens は2文字未満の語を捨て、CJKはbigramのみのため、1文字漢字クエリ『鍵』は relevan…
- **F-018 [中・旧所見] 1文字の非数字漢字クエリ（例:『鍵』）が長期記憶検索でヒットしない** — Phase 8/9: 未接続の MemoryArchive だけでなく、到達可能な Rules.tokens/MemoryRank.score でも『鍵』が0件/-1になることを REG-F018・REG-E2E03 で確認。 Phase 10 (aa70e5e0fb30) でも回帰プローブは依然 defect_reproduced（合格 1/3）。 Phase 10 で MemoryArchive の1文字検索は改善（archive_hits=1）だが、到達可能な Rules.relevance=0 / MemoryRank.score=-1 は依然として失敗。

### 2.3 潜在バグ（現行経路では未接続。回帰テストは保持）

- 該当なし。

### 2.4 低重要度・情報

- **E2E-012 [低] CompanionPolicy は lively モードで userSpeaking 中でも吹き出し発言を許可する（v3配信ガードで一部緩和、legacy/mock経路は再確認なし）**
- **E2E-013 [低] 『常駐・観察・操作を即時停止』後も Phase 8/9 では observe/audioContext 設定が ON のまま残る**
- **E2E-014 [情報] 先行するPhase 9 31分試験・561シナリオの証拠範囲（オフライン計数モック・MuseOverlay/AdaptiveTurbo非経由・固定提案）**

### 2.5 Phase 10で修正確認された旧所見（回帰プローブ behavior_ok）

- **F-001（旧高）AudioEchoGuard のユーザー発話タイムアウトが常に真になり、発話状態が解除されない** — プローブ `REG-F001` が Phase 10 で合格 2/2。Phase 9: クラス単体の欠陥は再現。ただし PlaybackService は常に micAvailable=false を渡し echoDecision は未消費のため、現行のユーザー可視経路には到達しない（潜在バグ）。 Phase 10 (aa70e5e0fb30) の回帰プローブは behavior_ok（修正確認: 合格 2/2）。 ただし Phase 10 でも AudioEchoGuard は micAvailable=false 固定・返り値未消費のまま（音声経路の未接続は E2E-005）。
- **F-002（旧高）最新の記憶を削除して再起動すると、次の新規記憶追加が失敗する（tombstone ID衝突）** — プローブ `REG-F002` が Phase 10 で合格 2/2。Phase 9: クラス単体の欠陥は再現。Store.memoryArchive() は本番呼び出し0件で MemoryArchive 自体が未接続（潜在バグ）。 Phase 10 (aa70e5e0fb30) の回帰プローブは behavior_ok（修正確認: 合格 2/2）。 Phase 10 では CompanionMemory から Store.memoryArchive() が呼ばれ接続済み。
- **F-007（旧高）通常アプリ一括許可（allow="*"）時の除外リストが、パスワード管理・認証・SMS・IME・暗号資産等を漏らす** — プローブ `REG-F007` が Phase 10 で合格 2/2。Phase 8/9: 新規オンボーディングで ordinaryApps=true が既定設定され、通常アプリ一括許可が有効。S6の架空パスワード管理画面が captured=true、wildcard検査で機密パッケージが許可された。main は wildcard 既定なし（手動で '*' を入力した場合のみ同様）。 Phase 10 (aa70e5e0fb30) の回帰プローブは behavior_ok（修正確認: 合格 2/2）。 S6プライバシー不合格: Phase 9=2件 → Phase 10=0件。
- **F-003（旧中）NarrativeRecall の保護作品が容量上限を回避し、記憶が無制限に増える** — プローブ `REG-F003` が Phase 10 で合格 1/1。Phase 8/9: NarrativeRecall.protect の容量回避は再現。ただし実容量は5000で、NarrativeMemory.context は v3 経路未接続のため影響は限定的（旧probeはcapacity=100に短縮）。 Phase 10 (aa70e5e0fb30) の回帰プローブは behavior_ok（修正確認: 合格 1/1）。
- **F-004（旧中）PerceptionRules が『K.O.』『KNOCKOUT』を無条件に勝利と判定する** — プローブ `REG-F004` が Phase 10 で合格 2/2。Phase 8/9: S1実メディアで確認。『K.O.』単体はWINだが、典型的敗北画面『K.O.+YOU LOSE+GAME OVER』は win/loss 両立とみなされ av_contradiction/保留となり LOSS を捕捉できない。 Phase 10 (aa70e5e0fb30) の回帰プローブは behavior_ok（修正確認: 合格 2/2）。
- **F-005（旧中）『BOSS DEFEATED』『ENEMY DEFEATED』が敗北と誤分類される** — プローブ `REG-F005` が Phase 10 で合格 2/2。Phase 8/9: S1実メディアの逆転勝利バナー『BOSS DEFEATED』が LOSS と逆判定され、lose 反射が発火した。 Phase 10 (aa70e5e0fb30) の回帰プローブは behavior_ok（修正確認: 合格 2/2）。
- **F-010（旧中）UncertaintyPolicy.fromPacket がルール由来ヒューリスティックパケットを OBSERVED 扱いし、確認済み記憶への保存を許可する** — プローブ `REG-F010` が Phase 10 で合格 1/1。Phase 9: UncertaintyPolicy は PerceptionIntegration の未使用ヘルパーからのみ参照され、製品判断・記憶保存には使われていない（未接続）。 Phase 10 (aa70e5e0fb30) の回帰プローブは behavior_ok（修正確認: 合格 1/1）。
- **F-011（旧中）MemoryArchive.search のフォールバック全走査が、salient候補がフィルタで除外された場合に実行されない** — プローブ `REG-F011` が Phase 10 で合格 1/1。Phase 9: MemoryArchive.search のバグは再現するが MemoryArchive は未接続。 Phase 10 (aa70e5e0fb30) の回帰プローブは behavior_ok（修正確認: 合格 1/1）。
- **F-006（旧低）PerceptionRules の lowHealth / bossWarning が部分一致で誤発火する** — プローブ `REG-F006` が Phase 10 で合格 3/3。Phase 8/9: S1の『CRITICAL HIT!』フレームで low_health=true が実測された。 Phase 10 (aa70e5e0fb30) の回帰プローブは behavior_ok（修正確認: 合格 3/3）。
- **F-015（旧低）英語の勝敗語彙の穴:『YOU LOST』を検出せず、『LOSE YOURSELF』を敗北と誤検出** — プローブ `REG-F015` が Phase 10 で合格 2/2。Phase 8/9: OCR/字幕テキストにそのまま適用されるため到達可能。 Phase 10 (aa70e5e0fb30) の回帰プローブは behavior_ok（修正確認: 合格 2/2）。
- **F-016（旧低）日本語の否定形を無視:『クリアできなかった』を勝利、『負けなかった』を敗北と判定** — プローブ `REG-F016` が Phase 10 で合格 2/2。Phase 8/9: OCR/字幕テキストにそのまま適用されるため到達可能。 Phase 10 (aa70e5e0fb30) の回帰プローブは behavior_ok（修正確認: 合格 2/2）。
- **F-017（旧低）通常人格の PersonaLines に『応援していますの。』などお嬢様口調が1箇所残る** — プローブ `REG-F017` が Phase 10 で合格 1/1。Phase 8/9: 通常人格の device 文生成で『ますの』が残存。 Phase 10 (aa70e5e0fb30) の回帰プローブは behavior_ok（修正確認: 合格 1/1）。
- **F-008（旧情報）ドキュメントの『53 animations』に対し一意なアニメーションIDは52件（sadが重複）** — プローブ `REG-F008` が Phase 10 で合格 1/1。Phase 8/9: 一意アニメーションIDは52件のまま（ドキュメント53との不一致）。 Phase 10 (aa70e5e0fb30) の回帰プローブは behavior_ok（修正確認: 合格 1/1）。

## 3. バージョン比較（main / Phase 8 / Phase 9 / Phase 10）

| 対象 | 結果 |
| --- | --- |
| main (旧) `99254f90809b` | 到達可能/設定有効 13/25 機能。E2E N/A（v3純Javaパイプライン未実装: mainは旧経路のみ）。 |
| Phase 8 (中間) `6a400593aa6a` | 到達可能/設定有効 18/25 機能。E2E 29/43, 重要イベント捕捉率 0.1667, 削除 3/4。 |
| Phase 9 (新) `19bef4615dfa` | 到達可能/設定有効 18/25 機能。E2E 29/43, 重要イベント捕捉率 0.1667, 削除 3/4。 |
| Phase 10 `aa70e5e0fb30` | 到達可能/設定有効 22/25 機能。E2E 34/43, 重要イベント捕捉率 0.8333, 削除 3/4。 |

## 4. 実行経路監査の主要事実（最新=Phase 10基準）

- 必須15機能のバージョン別状態は `EXECUTION_PATH_AUDIT.md` と `results/execution_path_inventory.json` に全根拠付きで収録。
- **画面認識/OCR**: Phase 8/9/10 は Accessibility + takeScreenshotOfWindow + ML Kit。オンボーディングで observe 既定ON（要ユーザー補助権限）。mainは allow リスト既定空。実機OCRは未検証。
- **VAD/ASR/音響分類**: Phase 8/9/10 は PlaybackService の再生音キャプチャ専用（Silero VAD/SenseVoice/YamNet、モデルは初回ダウンロード）。マイク入力経路なし。mainは再生音系なし・OS音声入力のみ。
- **記憶**: Phase 10 は CompanionMemory 経由で MemoryArchive/EpisodicMemoryEngine が接続され、検索方式UI（従来/新方式/併記）が追加された（実機SQLite・移行は未検証）。 v3経路は NarrativeMemory の想起/再開/再登場を呼ばない。extract はUI書き込みなし、screenCandidates/workTitleはDEBUG開発者設定のみ（Phase 10でも同様）。
- **会話/API**: 既定は mode=mock（固定文）。実会話は cloud+APIキー+shareContext（有料API）またはlocalhostローカルサーバー。deviceモードは会話拒否。mainは内蔵Qwenモデルをダウンロードすればローカル会話可（ただし本ラボ未実行）。Phase 10でも既定modeはmock・組み込みエンジンなし。
- **身体反応/感情**: Mood/Appraisal/EmotionContinuityは全モードで動作。Phase 9/10 BodyPresence は v3（mode != mock）時のみで、敗北を勝利アニメ win として扱う欠陥が残る。
- **再起動/削除**: 永続化はSQLite+prefs。再起動回復はJVMで確認。単一記憶削除は同一プロセスの想起indexに残存、全削除は AutonomyHost.close の遅延保存で autonomy:v3 が再作成（Phase 10でも再現）。
- **電池/熱**: power save/battery<=20/thermalで観察減速・停止・ASRドロップの論理あり（AdaptiveTurbo純Java）。実機発熱・電池は未検証。

## 5. 実メディア試験と証拠区分

- CC0自作の実PNGフレーム（640×360、字幕/HUD焼き込み、実際の画素変化）、実16kHz PCM WAV（合成音楽/環境音/爆発/扉/警報、人間音声ではない）、実SRT/VTT字幕を `research/end-to-end-experience-lab/MEDIA/` に同梱。
- **直接実行した製品コード**: VisualStats / ScreenChangeAnalyzer / SoundWindow / ContextEngine / PerceptionRules / PerceptionPacket / NarrativeLink / NarrativeMemory / StoryGraph / Diary.Book / MemoryRank / Rules / BodyReflex / BodyPresence / CoViewingDirector / CompanionPolicy / AutonomyBridge / AutonomyEngine / AutonomyState 等（Android非依存の純Java）。
- **代理（明示）**: ML Kit OCR→著者作OCRテキスト、SenseVoice ASR→著者作発話代理（誤認識/失敗/誤字幕を含む）、YamNet→著者作音響ラベル、LLM→固定スクリプト応答（外部API0回）、永続化→メモリ内Persistence、Androidホスト→呼び出し順序を再現するJVMアダプタ。
- **未検証**: 実機Android 14+、ML Kit/SenseVoice/Silero/YamNetネイティブ、MediaProjection/AudioPlaybackCapture、実マイク/AEC、描画/FPS/発熱/電池/PSS、実Android SQLite（Phase 10のEpisodicMemoryEngine/AndroidSqliteStore含む）、Phase 10 PersonalityLayer/ConversationGuard/AudioPacingの実機統合、実DeepSeek APIの品質/費用、人手評価、既存Gradleテスト。

## 6. 推奨アクション（優先順・最新refの未修正所見基準）

1. **E2E-003 [重大回帰CR-04/赤]**: `AutonomyHost.close()` の非同期保存を全削除後に抑止（削除世代/所有チェック）。clearAll後に `narrative` が空であることをAndroid計装テスト化。回帰 `REG-E2E07` とS8を維持。
2. **E2E-001 [高]**: v3経路へ物語記憶の想起・長期不在再開・人物再登場を接続し、共通StoryRecall層としてテスト。legacy専用コードパスを整理。S2のresume/reappearance/recallを回帰化。
3. **E2E-002 [高]**: `presenceTick`/`BodyPresence` に勝敗を区別して渡し、敗北に lose/frustrated、省電力時は大反応禁止。同一フレームloss→win上書きを禁止（`REG-E2E01`）。
4. **E2E-004 [高]**: 初回起動のモック状態と実会話要件（クラウド課金/ローカル環境）をUIで明確化し、端末内会話の扱いを製品方針として決定。オンボーディングでmodeと実会話条件を明示。
5. **E2E-007 [中]**: OCR vs ASRの一般矛盾検出と、ユーザー訂正による既存事実のINVALIDATE・新値登録を実装（S2の海OBSERVED・訂正不反映を回帰化）。
6. **E2E-008 [中]**: 字幕帯・本文を勝敗判定から除外し、会話字幕『負けね』等の文脈誤判定を解消。Phase 10で改善したゲーム画面の語彙・否定の回帰（旧F-004/5/15/16）を維持。
7. **E2E-009 [中]**: outcome反射とBodyPresenceをエッジトリガ化（同一結果表示で反復しない）。S1の反復静的画面の不要反応窓を回帰化。
8. **E2E-005 [中]**: マイク音声会話を要件とするならマイク経路・AEC消費・ユーザー発話VADを実装。不要なら未接続のAudioEchoGuardと機能説明を整理し、UI/ドキュメントで押して話すOS入力のみと明示。
9. **E2E-006 / E2E-010 / E2E-011・F-018部分残 [中]**: extract/screenCandidates/workTitleを通常UIへ復帰。単一記憶削除時のNarrativeMemory index無効化。1文字漢字クエリを到達可能なRules/MemoryRank側でも修正（Phase 10はarchive側のみ改善）。
10. **E2E-012 / E2E-013 [低]**: lively中のuserSpeaking吹き出し抑止、停止時のobserve/audioContext解除。
11. **Phase 10実機検証**: Phase 10のAPKを `ANDROID_DEVICE/ANDROID_DEVICE_TEST_PROCEDURE.md`（T13含む）で検証し、EpisodicMemoryEngine/AndroidSqliteStoreの移行・検索方式切替・全削除、PersonalityLayer/ConversationGuard/AudioPacingを実機で確認。実機OCR/再生音キャプチャ/ネイティブASR/削除/熱/電池も未検証。
12. **評価プロセス**: `HUMAN_EVALUATION/` のブラインド比較で人手評価を実施し、オラクルの妥当性を確認。Phase 10の任意SHAは `python RUNNER/run_e2e_lab.py --phase10-ref <SHA>` で再評価し、CR-01〜04と旧15件プローブを継続実行。

## 7. 成果物マップ

| パス | 内容 |
| --- | --- |
| `RUNNER/run_e2e_lab.py` | 独立評価ランナー（ref解決→静的監査→JVM回帰→実メディアE2E→集計→レポート/ダッシュボード→SHA256SUMS） |
| `RUNNER/e2e_qa/` | config/refs/util/java_runner/source_audit/e2e_metrics/findings/reporting |
| `RUNNER/java/dev/muse/plus/` | E2EHarness / E2EPhase9Ext / RegressionHarness（製品コード無変更） |
| `MEDIA/` | CC0実メディアパック（PNG/WAV/SRT/VTT）、生成器、media_manifest.json、LICENSE |
| `SCENARIOS/` | 8統合E2Eシナリオ（入力と独立オラクル）、生成器 |
| `FAILURE_CASES.json` | 旧15件再評価＋新規所見＋重大4件回帰ターゲット |
| `EXECUTION_PATH_AUDIT.md` | 機能×バージョン到達可能性・フラグ・呼び出しグラフ監査 |
| `E2E_SCENARIO_REPORT.md` | 実メディアシナリオ結果・指標定義・証拠区分 |
| `REGRESSION_REPORT.md` | 旧15件＋重大4件＋新規所見の回帰結果 |
| `SCORING_RATIONALE.md` | 採点根拠・ハードゲート・総合点非使用の方針 |
| `DASHBOARD/index.html` | 独立ローカルHTML比較ダッシュボード（重大バナー、経路表、E2E、旧15件、新規所見） |
| `HUMAN_EVALUATION/` | 人間評価フォーム・テンプレート・比較プロトコル |
| `ANDROID_DEVICE/` | Android実機試験手順・記録テンプレート（未実施） |
| `REPRODUCE.md` / `README.md` | 再現手順・構成・限界 |
| `results/` | evaluation_results.json ほか全生データ |
| `SHA256SUMS` | 全成果物のSHA-256（本ファイル自身を除く） |
