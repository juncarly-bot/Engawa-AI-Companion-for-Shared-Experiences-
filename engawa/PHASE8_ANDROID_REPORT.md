# Phase 8 Android レポート：知覚・身体・共同鑑賞の改善と製品検証

- **ブランチ:** `feature/perception-integration`（Phase 7 最終 `3887832` の上に Phase 8 Android 作業を追加）
- **環境:** GitHub Actions `ubuntu-latest` / Android 15 (API 35) x86_64 エミュレーター、Windows ローカル（JDK 17 + Gradle オフライン）
- **制約:** `main` へのマージなし、有料 API 呼び出しなし（$0・0 回）、新規の未検証研究モデルを製品へ採用しない、既存 UI 設計方針と v3 の研究版パリティ（1,676 tick）を維持。
- **研究側との分担:** OpenCode＋DeepSeek が Google Colab で Continuous Understanding Lab（GPU 研究）を担当。Android 側はモデル研究・データセット・学習を重複実装せず、検証済み成果物を接続するインターフェースと製品側の知覚・身体・共同鑑賞を担当する（§6）。

## 1. Phase 7 の最終検証（監査）

- **61 分 soak の完了:** `engawa-perception-soak.yml` の run [50241406802](https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-/actions/runs/50241406802) は `completed success`（step 06:38:55Z〜07:40:46Z）。実測は `minutes=61 elapsedMs=3660003 ticks=14641 engineSteps=1221 vadMeanMs=1.019 vadMaxMs=7.635 engineMeanMs=0.8104 engineMaxMs=7.302 yamDrained=14641 yamDrops=0 asrOffered=508 asrDrained=508 asrDrops=0 engineBytes=129458`、PSS はウォームアップ 2 分 62,014 KB → 最終 62,867 KB（+853 KB、+1.4%、ピーク 64,240 KB / 最小 60,217 KB、約 12 分ごとの鋸歯状）、Java 4,828 → 4,328 KB、Native 17,032 → 16,798 KB。
- **レポートへの転記:** finalize workflow（run 50244008147）が成功し、`PHASE7_VERIFICATION_REPORT.md` に 61 分の全 61 行と結論を自動転記して commit `3887832`（`[skip ci]`）を push した。プレースホルダ文字列が説明文にも出現したため末尾説明文が重複したが、Phase 8 最初の修正で説明文を正規化し、監査結果を追記した（コード影響なし）。
- **回帰・不具合・メモリ増加の監査:** soak 中の例外・クラッシュ・チャネル欠落なし。PSS の単調増加なし（鋸歯状に 60 MB 台へ復帰）、Java/Native は減少。エンジン保存状態 129 KB は `maxNodes=1200`・思考 300/16・話題 12・会話 64/32・反復抑止 80 の上限内。ただし意見台帳（`AutonomyOpinion.records` / `ledger`）と関心・目標は研究版由来で明示的な件数上限がなく、日単位の連続運用では継続監視が必要（未検証事項）。
- **ブランチと検証済み APK の整合:** リモート HEAD は `3887832`（Phase 7 レポートの自動転記のみ）。`12519f3`/`8224689` も workflow/docs のみで、コードは `bea2a69` から不変。検証済み APK `Engawa-0.6.0-dev-bea2a69-debug`（107,503,932 bytes、SHA-256 `441491cdb3f30fb23acfea40dee016458ae6f7918e432e088c9a3f66c11edfa6`、実行 50242321326）とコードは一致している。ローカル控えは `engawa-phase7-verified/`。
- **継続署名:** `ENGAWA_KEYSTORE_B64` / `ENGAWA_KEYSTORE_PASSWORD` は未登録のまま。`release-signed-apk` は `signed=false` で正常終了し、継続署名 APK は未作成（未解決項目として維持）。

## 2. 視聴覚処理の改善（ASR 遅延・欠落・時刻管理）

### 2.1 原因の調査

- `PlaybackService` は VAD 済み発話を容量 2 の `AudioFanout` チャネル（最古破棄）へ入れ、`PlaybackWords` は容量 4 の `AudioBacklog` と単一ワーカーで SenseVoice を実行していた。遅い実デコード中はキューから古い発話が落ち、`asrDrops` が発生する。従来の Phase 7 `PerceptionTimingDeviceTest` は **2000 ms の合成 sleep（擬似負荷）** でこの挙動を測っており、実 SenseVoice のデコード時間・欠落とは区別されていなかった。
- 従来は発話を **終了時刻（デコード完了側）** にスタンプしていた。`PlaybackWords` の結果は `at`（発話終了時刻）で `MuseOverlay.words`→`Cognition.speech` に渡され、発話長（最大 8 秒）＋デコード遅延の分だけ音声イベントが後ろへずれ、映像観察の相関窓（±3.5 秒）から外れ得た。
- `PlaybackService` の YAMNet ブロックも読み取り完了時刻を渡していた。

### 2.2 修正（停止ゲート・同意管理は維持）

- `AudioPipelineStats` を追加: `evidence=real_decode`（実 SenseVoice）と `evidence=pseudo_load`（合成遅延）を明示的に分離し、offered/delivered/dropped/maxDepth/decodeMean・Max/latencyMean・Max を数値のみで記録。`PlaybackWords` は同じ stats に実デコード時間・配信遅延・バックログ破棄を記録する。
- `PlaybackWords.Result` を `(text, event, startMs, endMs, decodedAtMs, decodeMs)` に拡張（2 引数コンストラクタは互換維持）。`AudioBacklog.Clip.start()` と同じ式で発話区間 `[start,end]` を算出。
- `PlaybackService`: 250 ms ブロックを `[blockStart, blockEnd]` として記録し、UI/音響/記憶タイムスタンプは内容の先頭（`blockStart`）を使用。発話は `[phraseStart, phraseEnd]` を保持。`asrStats` で fan チャネルのドロップと実デコードの stats を合算。停止・アプリ切替・同意撤回時の `PlaybackGate.Session` 世代確認と `allowed()` 再確認は変更していない。
- `Cognition.speech(start,end)` と `MuseOverlay.words` を区間対応にし、`ContextEngine.words(start, receivedAt, ...)` は受信時刻で会話ホールドを維持しつつ内容時刻を開始側に揃えた。`PerceptionPacket.build` の入力（画面・音声・感情仮説・矛盾保留）と v3 エンジンは変更していない。
- `AudioVideoClock` を追加: 点時刻の最近接距離と、音声区間 `[start,end]` と映像観察時刻の距離（区間内なら 0）を計算。音声が長い／デコードが遅いほど旧方式が後ろへずれるのに対し、区間方式ではシーンとの対応が保たれる。
- 検証: JVM `AudioPipelineStatsTest` / `AudioVideoClockTest`。Android 15 の `PerceptionTimingDeviceTest` は `evidence=pseudo_load simulatedDecodeMs=2000` と `asr_pseudo` 行を出力し、点ずれと区間ずれの両方を記録（実モデル Silero VAD 使用）。新規 `AsrRealDecodeDeviceTest` は固定 SHA の SenseVoice で 1.5 秒発話 × 8 を 500 ms 間隔で投入し、実デコード平均/最大・配信遅延・破棄・キュー深さ・区間付与を `asr_real` / `asr_real_meta` に記録する（`engawaAsrReal=true` は PCM フィクスチャ取得成功時のみ CI が渡す）。

### 2.3 実測（Android 15 エミュレーター）

- **実デコード（CI run 50283897445, `AsrRealDecodeDeviceTest`, `asr_real` 行）:** SenseVoice 1.5 秒発話 × 8 を 500 ms 間隔で投入、**decodeMeanMs=228.75 / decodeMaxMs=336.00 / latencyMeanMs=229.00 / latencyMaxMs=336.00 / offered=8 delivered=8 dropped=0 maxDepth=1 / simulatedDecodeMs=0**。`asr_real_meta`: `realModel=true modelBytes=239233841 utterances=8 elapsedMs=4008 delivered=8 spansOk=8 textReturned=8 pending=0`（区間付与 8/8、テキスト返却 8/8）。
- **擬似負荷（CI run 50283897445, `PerceptionTimingDeviceTest`, `evidence=pseudo_load`）:** `asr_pseudo evidence=pseudo_load offered=20 delivered=17 dropped=3 maxDepth=2 decodeMeanMs=2000.00 latencyMeanMs=3917.47 latencyMaxMs=5536.00 simulatedDecodeMs=2000`。同じ 30 秒試験の `audio_pipeline`: `elapsedMs=29752 yamMeanMs=0.01 yamMaxMs=1 yamMaxDepth=1 yamDrops=0 asrOffered=20 asrDelivered=17 asrDrops=3 asrMaxLatencyMs=5536 asrQueueDepth=0 vadBlocks=120 vadMeanMs=1.54 vadMaxMs=2.61 videoStamps=10 maxVideoGapMs=3250 skewMeanMs=793.7 skewMaxMs=2249 pointSkewMeanMs=793.7 pointSkewMaxMs=2249 spanSkewMeanMs=793.0 spanSkewMaxMs=2249`。Silero VAD 実モデルは `meanMs=1.61 p95Ms=2.82 maxMs=6.19`（blocks=29, speechBlocks=23, speechMsPeak=1.000, silentPeak=0.0283, onset=true）。
- **ローカル Android 15 擬似負荷（参考）:** `asr_pseudo evidence=pseudo_load offered=20 delivered=17 dropped=3 maxDepth=2 decodeMeanMs=2000.00 latencyMeanMs=3973.94 latencyMaxMs=5655`、`audio_pipeline ... vadMeanMs=2.20 ... pointSkewMeanMs=782.6 pointSkewMaxMs=1506 spanSkewMeanMs=781.4 spanSkewMaxMs=1503`。実デコードは CI のみ（ローカルには 239 MB の SenseVoice フィクスチャを置いていない）。
- **解釈:** 実 SenseVoice の 1.5 秒発話デコードは平均 229 ms（最大 336 ms）で、500 ms 間隔の投入では fan/backlog の破棄は 0。擬似負荷（2000 ms 固定 sleep）では容量 2 の fan が 3 件を破棄し、遅延は約 3.9 秒平均・5.5 秒最大となった。これは別物として `evidence` で区別し、レポート・テストの解釈で混同しない。区間ベースの A/V ずれは点ベースと同等〜わずかに改善（CI: span mean 793.0 vs point 793.7 ms、最大 2,249 ms は 1 周期 3,250 ms 内）。終了時刻スタンプの遅延シフトは `AudioVideoClockTest` で再現・解消している。

## 3. 身体演技の強化

### 3.1 既存 53 行動と最新アニメーション素材の調査

- 同梱マニフェストは `assets/engawa/manifest-light.json` の `sourceManifest.animations` 16 件と `assets/engawa/expansion/manifest-expansion.json` の `animations` 37 件（合計 **53 エントリ**、`sad` が両方にあり実行 ID は **52 一意**）。`AutonomyPersona.ALL_ANIMATIONS` は 52 一意で、`AutonomyBridgeTest.engineAnimationIdsAreExactlyTheShippedManifests` が 53 エントリ/52 一意を固定している。
- 素材は公開資産 `webp512/` に 20 点（基本表情・口・まばたき）、非公開の最新素材パックは 27 表情・38 ポーズ・18 レイヤー＋47 ポーズ・9 レイヤー（`CHARACTER_SPEC.md`）。`WebpMascot` は `poses/coview_left`・`coview_right` がある場合だけ斜め向き素材を使い、ない場合は `setRotationY` で抑えた傾きにフォールバックする。
- 発見した不整合: `MuseOverlay.applyPosture` が `WebpMascot.setFacing(...)` を呼んでおらず、斜め向き素材（`coview_left/right`）が選ばれない状態だった。Phase 8 で `facing` と角度を渡すよう修正。

### 3.2 修正

- **即時反応と意味理解後の反応の分離:** `BodyReflex` を追加。画面の勝敗表示・得点変化・場面転換、YAMNet/音響カテゴリ（歓声・拍手・笑い声・泣き声・爆発音・警報音・音楽・会話）、VAD 発話開始、現在の感情状態から、意味理解前の素早い身体反応（出荷済みアニメーション ID と BodyMotion イベント）を選ぶ。読書・勉強では小さく（`nod`/`book_react`/`book_sad`/`tense`）、台詞中・緊迫中は大きな驚きを避け、低電力・睡眠中は動かない。反応は 450 ms（別反応）/1500 ms（同一反応）で抑制し、覗き込みは 2500 ms 間隔。発話・記憶・API は一切行わない。
- **画面・音響・感情との接続:** `MuseOverlay` の `acoustic()`・`vad()`・自律モードの `rememberFrame()` から `fastBody(...)` を通す。意味理解後の応答は従来どおり `performDecision` → `express(...)` が担い、判断トレースには「即時身体反応」と「自律人格 v3」を別行で残す。身体変換は `MascotTrack.perform`（ネイティブ）または `BodyMotion` イベント（フォールバック）。
- **向き・覗き込み・振り向き:** `ViewingPosture` に `peek(now)` と `peekAmount()` を追加。画面への覗き込みは最大 26° の安全範囲で `attend` より少し深く、`reason` は「画面に覗き込む」。`MuseOverlay.applyPosture` は `WebpMascot.setFacing(facing, angle)` を呼び、ネイティブ素材では斜め向きポーズへ直接切替、非ネイティブでは `setRotationY` を ±14° に抑えつつ覗き込み量を反映。利用者へ振り向く（`USER`）→ 1.5 秒保持 → 「鑑賞再開」で画面へ戻る既存の流れを維持。
- **不自然な遷移の解消:** `MascotTrack` に major クリップの最小滞在 160 ms を追加（同じクリップへの途中切替を防ぎ、`perform` は拒否/`trigger` は無視）。`previousPath` / `transitionBlend`（140 ms）を追加し、`WebpMascot.draw` が旧スプライトを下に描いて新スプライトをフェードインする短いクロスフェードを行う。`clear()` で遷移状態もリセット。
- 検証: JVM `BodyPerformanceTest`（即時反応の優先順位・読書抑制・省電力/睡眠・クールダウン・全出力が `ALL_ANIMATIONS` に含まれること、覗き込みと振り向き、クロスフェードと最小滞在）。既存の `BodyMotionTest` / `MascotTrackTest` / `ExpansionTest` / `SharedLifeTest` / `TogetherTest` を回帰として維持。

## 4. 自発的な共同鑑賞（CoViewingDirector）

- **配置:** v3 エンジン本体（M1〜M10・採用設定・1,676 tick パリティ）は変えず、`AutonomyHost.step` の判断後に Android 専用の `CoViewingDirector` を置いた。ユーザーへの返答（`userReply`）は絶対に変更しない。
- **ゲーム・動画・読書・勉強の発言判断:** 読書・勉強では質問または高いスコアの共有記憶に基づく発言以外は身体表現（`BODY_GESTURE`）へ。ゲーム・動画では短い反応（`SHORT_REACTION`/`intent react`）で記憶の裏付けがない低情報のものを身体表現へ。台詞中・緊迫中・利用者発話中は outcome でない限り割り込みを身体表現へ（`COVIEW_INTERRUPT_GUARD`）。`MuseOverlay.performDecision` でも配信遅延中の再確認を行い、台詞・緊迫・利用者発話が始まっていれば吹き出し・読み上げを止めて身体表現だけにする。
- **反復・不自然な割り込みの抑制:** 正規化した本文の先頭 8 コードポイント（書き出し）と文字 bigram 類似度 0.62 以上を 15 分窓・最大 24 件の履歴で検査し、`COVIEW_REPEAT_OPENING` / `COVIEW_REPEAT_TEXT` で身体表現へ置換。会話パネルの返答も `replied()` から同じ履歴に記録し、自発発言と会話の重複も抑える。
- **身体表現だけで十分な場面:** 感情・意図・アニメーションを保ったまま `action=BODY_GESTURE`、`voiceAllowed=false`、`text=""` に変換し、`reasonCode` と `detail` を判断トレースへ残す。アニメーションが空/idle の場合は感情と活動から出荷済み ID にフォールバックする。
- **過去の共同体験の記憶:** `Decision.usedMemoryIds` が非空の場合は `memoryBacked=true` として保持し、詳細に「過去の共同体験の記憶を参照」を残す。読書では高スコア（0.75 以上）の記憶由来発言のみ許可、勉強では身体優先。`AutonomyEngine` の想起・M9 ゲート・会話アーク・予想/答え合わせはそのまま使う。
- 検証: JVM `CoViewingDirectorTest`（反復書き出し/類似、窓の期限、割り込みガード、ユーザー返答不変、読書/勉強、記憶裏付け、短い反応の身体化、無効時、履歴上限、正規化/類似度）。
- **31 分仮想シナリオ（JVM `CoViewingScenarioBenchTest`, 3 秒 × 620 フレーム、API 呼び出しなし）:** ゲーム→動画→読書→勉強を巡回し、新規発言・同じ書き出しの反復・短い反応・記憶裏付け・台詞中/緊迫中の割り込み・静粛・ユーザー返答を台本化した 310 判断で `CoViewingDirector.review` を実行。`coviewing_bench frames=620 decisions=310 spoken=20 bodyOnly=140 repeatSuppressed=134 interruptGuards=16 quietBody=5 memoryBackedKept=2 userRepliesUnchanged=7 meanUs=245.728 maxUs=5995.300 modelCalls=0 apiCostUsd=0.0`（平均 0.246 ms、最大約 6 ms、ユーザー返答は 7/7 不変）。

## 5. 製品性能の検証（30 分以上の共同鑑賞試験）

- **試験:** `CoViewingProductDeviceTest`（`engawa-coving-soak.yml`、既定 31 分）が Android 15 エミュレーターでゲーム→動画→読書→勉強の 4 場面を実時間で巡回し、3 秒ごとに v3 エンジン（オフラインの計数モデルスタブ）・`PerceptionPacket`・`NarrativeMemory`/`NarrativeLink`・`CoViewingDirector` を実行する。毎分 `coving_progress`、終了時に `coving_final` を MediaStore 経由で書き出し、Artifact `Engawa-phase8-coving-results` に保存する。
- **API・費用:** この試験はオフラインのモデルスタブで、`actualApiCalls=0`・`actualCostUsd=0.0`（有料 API は呼ばない）。`modelRequests` は「エンジンがモデルへ検討を求めた回数」で、オンライン時の候補呼び出しに相当するが、この試験では実送信していない。実 DeepSeek API の回数・費用・キャッシュヒット率は実機/承認済み試験の対象（未検証）。
- **エミュレーターと実機の区別:** 本節の数値はすべて Android 15 x86_64 エミュレーターのもので、実機（Motorola edge 40）の結果ではない。実機の手順は §9 と `RESEARCH_INTEGRATION.md` に用意した。
- **結果（CI run [50283304848](https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-/actions/runs/50283304848), commit `55c7376`, job `coviewing-soak` success, XML `tests=1 failures=0 errors=0 skipped=0`）:** Android 15 x86_64 エミュレーターで 31 分（1,860 秒）を完走し、**620 フレーム / 620 engine step / 620 判断**。`coving_final device=Android SDK built for x86_64 sdk=35 minutes=31 elapsedMs=1860000 frames=620 engineSteps=620 decisions=620 spoken=1 speechCandidates=1 bodyOnly=0 repeatSuppressed=0 interruptGuards=0 quietBody=0 memoryBackedKept=1 modelRequests=44 actualApiCalls=0 actualCostUsd=0.0 engineMeanMs=0.8669 engineMaxMs=12.828 engineBytes=43729 warmPssKb=35135 finalPssKb=36901 warmJavaKb=4084 finalJavaKb=4588 warmNativeKb=7575 finalNativeKb=7691`。
  - **安定性・性能:** v3 エンジン平均 0.867 ms / 最大 12.828 ms（既存パリティ維持）、エンジン保存状態 43,729 bytes、PSS は **32,708〜37,213 KB の鋸歯状**（warm 35,135 → final 36,901 KB、+5.0%、ピークは minute 24 の 37,213 KB でその後低下）、Java 4,084→4,588 KB、Native 7,575→7,691 KB。例外・クラッシュ・フレーム欠落なし。
  - **API・費用:** `actualApiCalls=0 actualCostUsd=0.0`、`modelRequests=44`（オフラインの計数モデルスタブに対する検討回数）。有料 API は 0 回。
  - **発言判断:** 31 分間で発言候補は 1 件（minute 7 以降 `spoken=1`）で、過去記憶の裏付け（`memoryBackedKept=1`）により許可された。読書・勉強・短い反応・反復・割り込みの抑止分岐は、オフラインの計数スタブでは候補が少なくデバイス試験では 0 件だったが、同じ 4 場面 620 フレームの JVM 仮想 31 分試験（`CoViewingScenarioBenchTest`, 310 台本判断）で `bodyOnly=140 / repeatSuppressed=134 / interruptGuards=16 / quietBody=5 / memoryBackedKept=2` を確認している（§4）。
  - **ローカル 10 分版（参考）:** Windows WHPX エミュレーターでは `minutes=10 frames=200 decisions=200 spoken=1 memoryBackedKept=1 modelRequests=25 actualApiCalls=0 actualCostUsd=0.0 engineMeanMs=2.8413 engineMaxMs=26.951 engineBytes=22269 warmPssKb=38688 finalPssKb=36199`（PSS 鋸歯状、warm→final -6.4%）。

## 6. GPU 研究（Continuous Understanding Lab）との連携

- `PerceptionBackend` を拡張し、`Availability`（NOT_IMPLEMENTED/AVAILABLE）、`Verification`（UNVERIFIED/LOCAL_ONLY/DEVICE_VERIFIED）、`ModuleInfo`（id・version・modelSha256・verification・deviceOnly・requiresShareContext・requiresAudioContext・provenance）を追加。既定は従来どおり `NOT_IMPLEMENTED`。
- `PerceptionBackends` の fail-closed ゲートを追加: メタデータ不完全、未検証（DEVICE_VERIFIED 未満）、研究モジュール設定オフ（`researchPerceptionModules`、既定オフ）、オフラインで deviceOnly でないモジュール、共有文脈/再生音文脈の同意なし、フレーム時刻・セッション不一致や未知の eventType、例外を拒否し、ローカルパケットへフォールバックする。`MuseOverlay.packetFor` はこのゲートを通してのみ研究バックエンドの洗練を採用する。
- 研究側との重複回避と受け渡し条件は `RESEARCH_INTEGRATION.md` に文書化（モデル形式・SHA-256・ライセンス・入力/出力契約・実機検証チェックリスト）。未検証モデルの自動ダウンロード・無条件採用はしない。研究側の Colab ノートブックやデータセットは Android リポジトリに持ち込まない。
- 検証: JVM `PerceptionBackendsTest`（既定/無効、UNVERIFIED/LOCAL_ONLY、メタデータ欠落、オフライン、共有/音声同意、受諾時の改良、互換性違反・null・例外のフォールバック）。既存の `AutonomyDeviceParityTest` / `AutonomyParityTest` は v3 に手を入れていないため維持される。

## 7. テスト・検証結果

- **JVM 単体テスト（ローカル、オフライン）:** `./gradlew --offline :app:testDebugUnitTest :app:compileDebugAndroidTestJavaWithJavac` で **364 tests / 0 failures / 0 errors / 0 skipped**（71 スイート）。Phase 7 の 344 件から 20 件増（`AudioPipelineStatsTest` 2、`AudioVideoClockTest` 2、`BodyPerformanceTest` 4、`CoViewingDirectorTest` 7、`CoViewingScenarioBenchTest` 1、`PerceptionBackendsTest` 4）。既存の `AutonomyParityTest`（1,676 tick）、`AutonomyDeviceParityTest` の入力設定、`AutonomyBridgeTest`、`AutonomyScenarioTest`、`NarrativeScenarioTest`、`MascotTrackTest`、`ExpansionTest`、`SharedLifeTest` も合格。`CoViewingScenarioBenchTest` は検証済み APK を生成した CI 実行（363 件）の後に追加した JVM 専用テストで、アプリ本体コードは変えていない。
- **ローカル lint / APK:** `./gradlew --offline :app:lintDebug :app:assembleDebug :app:assembleDebugAndroidTest` が **BUILD SUCCESSFUL**（lint エラーなし、debug APK と androidTest APK 生成）。
- **Android 15 端末（CI）:**
  - push 回帰 run [50283304553](https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-/actions/runs/50283304553)（commit `55c7376`、モデルなし push 条件）: **42 passed / 0 failed / 6 skipped（48 tests）**、`Android 15 device results: 42 passed, 0 failed, 6 skipped; screen fixture: passed; periodic captions: passed`。skip はモデル/専用引数依存の `PlaybackTest.japanesePcmWithoutMicrophone`・`SileroVadDeviceTest`・`AsrRealDecodeDeviceTest`・`ContinuousSoakTest`・`CoViewingProductDeviceTest`・`WalkTest.tenMinutes`。`debug-apk`（363 JVM tests + lint + assemble）、`upgrade-from-051`、`release-signed-apk`（signed=false）も成功。新規 `PerceptionTimingDeviceTest`（擬似負荷・モデルなしフォールバック）と既存回帰、`AutonomyDeviceParityTest` を含む。
  - モデル付き workflow_dispatch run [50283897445](https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-/actions/runs/50283897445)（commit `11863f2`、`engawaPcm=true` / `engawaVad=true` / `engawaAsrReal=true`）: **45 passed / 0 failed / 3 skipped（48 tests）**（XML tests=48 failures=0 errors=0 skipped=3、skip は `WalkTest.tenMinutes`・`ContinuousSoakTest`・`CoViewingProductDeviceTest`）。`AsrRealDecodeDeviceTest`・`PlaybackTest`（実 PCM）・`SileroVadDeviceTest`・`PerceptionTimingDeviceTest`（実 VAD + 擬似負荷）・`AdaptiveTurboDeviceTest`・`AutonomyDeviceParityTest`・画面 fixture / 字幕周期試験を含む。`debug-apk`（363 JVM tests + lint + assemble）・`upgrade-from-051`・`release-signed-apk`（signed=false）も成功。
- **ローカル Android 15 1 分共同鑑賞ハーネス（`CoViewingProductDeviceTest`, minutes=1, Windows WHPX エミュレーター）:** **OK (60.4s)**。`coving_final device=Android SDK built for x86_64 sdk=35 minutes=1 elapsedMs=60145 frames=20 engineSteps=20 decisions=20 spoken=0 speechCandidates=0 bodyOnly=0 repeatSuppressed=0 interruptGuards=0 quietBody=0 memoryBackedKept=0 modelRequests=9 actualApiCalls=0 actualCostUsd=0.0 engineMeanMs=7.2091 engineMaxMs=42.967 engineBytes=5444 warmPssKb=0 finalPssKb=33501 warmJavaKb=0 finalJavaKb=2932 warmNativeKb=0 finalNativeKb=6513`。
- **ローカル Android 15 10 分共同鑑賞（`CoViewingProductDeviceTest`, minutes=10, Windows WHPX）:** **OK (600.2s)**。`coving_final device=Android SDK built for x86_64 sdk=35 minutes=10 elapsedMs=600008 frames=200 engineSteps=200 decisions=200 spoken=1 speechCandidates=1 bodyOnly=0 repeatSuppressed=0 interruptGuards=0 quietBody=0 memoryBackedKept=1 modelRequests=25 actualApiCalls=0 actualCostUsd=0.0 engineMeanMs=2.8413 engineMaxMs=26.951 engineBytes=22269 warmPssKb=38688 finalPssKb=36199 warmJavaKb=4052 finalJavaKb=3284 warmNativeKb=7578 finalNativeKb=6532`。PSS は 35,643〜38,688 KB で鋸歯状、warm→final は -6.4%（Java -19.0%、Native -13.8%）、エンジン平均は 7.57 ms→2.84 ms に低下、発生した 1 件の発言候補は過去記憶の裏付けで許可された。

## 8. 検証済み APK

- **コード commit `11863f2`**（Phase 8 Android 実装 `444e79b` + `55c7376` + Phase 7 監査レポート `11863f2`）の workflow_dispatch run [50283897445](https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-/actions/runs/50283897445)（Android 15 エミュレーター + Silero/SenseVoice/YAMNet フィクスチャ付き）で生成した APK:
  - Artifact: `Engawa-0.6.0-dev-11863f2-debug`
  - ファイル: `Engawa-0.6.0-dev-11863f2-debug.apk`、**107,536,700 bytes**、SHA-256 `320710f99a32c84d9f1edf71ed0490996575c62d4ef87e1fa2e90a96a07e890a`（`.sha256` と一致）
  - 署名: この実行限りのデバッグ鍵（証明書 SHA-256 `8de2fd3830d49cf10b2c0cb16c731ef82f47982de146ce2fa0699f6472435a6c`、`CN=Android Debug`）。継続署名（`ENGAWA_KEYSTORE_B64` / `ENGAWA_KEYSTORE_PASSWORD`）は未登録のため、`release-signed-apk` は `signed=false` で正常終了し継続署名 APK は未作成。
  - この run の結果: `debug-apk`（363 JVM tests + lint + assembleDebug）success、`android-tests` 45 passed / 0 failed / 3 skipped（48 tests）、`upgrade-from-051` success、`release-signed-apk` success（署名なし）。この後の JVM 専用 `CoViewingScenarioBenchTest` 追加で現在のブランチは 364 tests だが、アプリ本体（`src/main`）は `11863f2` から不変。
  - ローカル控え: `C:\Users\junca\.cline\data\workspaces\chat\engawa-phase8-verified\`（APK・`.sha256`・`SIGNING-CERT.txt`・`ASSET_LICENSE.md`・`THIRD_PARTY_NOTICES.md`）。ローカルでも `apksigner verify --print-certs` が成功（証明書 SHA-256 が上記と一致、APK SHA-256 再計算も一致）。
  - この後のレポート／PROGRESS のドキュメント更新コミットはコードを変更しないため、検証済み APK のコードは `11863f2` と同一。もしドキュメント更新後に新しい APK が必要な場合は、同じ workflow を再実行して Artifact を取得する（実装・検証手順は同一）。
- **参考（モデルなし push run）:** run [50283304553](https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-/actions/runs/50283304553)（`55c7376`）は 42 passed / 0 failed / 6 skipped。`Engawa APK` は `upgrade-from-051` も成功。

## 9. 未検証事項・残課題・実機手順

- **実機（Motorola edge 40）:** すべての数値は Android 15 x86_64 エミュレーター。実機 arm64 の Silero/SenseVoice 実デコード遅延、再生音 `AudioPlaybackCapture` の実測、発熱・電池・長時間の PSS、覗き込み/斜め向き素材の見え方、実ゲーム・実動画での共同鑑賞の自然さ、実 DeepSeek API での v3/CoViewingDirector の体感と費用は未検証。
- **実 DeepSeek API:** 有料 API は呼んでいない（$0・0 回）。API タブの実使用量・キャッシュヒット率・実費は実機/承認済み試験で確認する。
- **研究モジュール:** GPU 研究の実モデルは接続していない（インターフェースと fail-closed ゲートのみ実装）。モデルの精度・実時間・端末適合は研究側の成果物と実機検証待ち。
- **継続署名 APK:** Secrets 未登録のため未作成。`release-signed-apk` は `signed=false` で終了。
- **v3 の意見台帳・関心/目標:** 明示的な件数上限がなく、日単位の連続運用での上限監視が必要（Phase 7 soak の 129 KB / 61 分は上限内）。
- **テスト範囲:** 31 分共同鑑賞試験はオフラインのモデルスタブであり、実 DeepSeek を使った発言品質・費用の試験ではない。エミュレーターの結果は実機の性能を保証しない。
- **実機が使えない間の手順:** `RESEARCH_INTEGRATION.md` の「実機検証」手順（検証済み APK の SHA 照合、端末内のみ/オフラインでの 30 分以上の共同鑑賞、`adb shell dumpsys meminfo dev.muse.plus`、`dumpsys batterystats`、判断トレースと API タブの記録）を準備済み。実機が接続できた時点で同じシナリオを実行し、エミュレーター値と並べて記録する。

