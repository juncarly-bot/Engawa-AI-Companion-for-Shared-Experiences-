# QUALITY_EVALUATION_PLAN — Engawa 独立品質評価計画

- ブランチ: `research/independent-quality-lab`（専用 worktree `Engawa-quality-lab`）
- 保存先: `research/independent-quality-lab/`
- 評価日: 2026-12-19 (JST) / ラボ版: v1.0.0
- すべての評価入力は **人工データ**。Astra 封印評価データ・Stage3独立提出データ・実在の個人情報/認証情報にはアクセスしない。有料APIの追加利用は 0 回。

## 1. 目的と独立性の原則

Android開発担当・認知研究担当の報告（Phase 8/9 レポート、README の数値、Stage 1〜6 の研究結果）を**無条件に信用せず**、次を満たす再現可能な評価系を構築して実測・検証する。

1. **製品コード・既存テスト・既存研究結果を変更しない**: 対象 ref は `git archive` で一時ディレクトリへ展開し、読み取り専用でコンパイル・実行する。成果物は本ディレクトリのみ。
2. **同じ固定入力で旧新を比較**: 旧 `main` (99254f9)、中間 `Phase 8` (6a40059)、新 `Phase 9` (19bef46、コードは fcdd2f5 と同一でドキュメント更新のみ) を同じハーネス・同じ 561 シナリオ・同じ probe で評価。任意の新コミットは `--new-ref` で再評価可能。
3. **報告の主張を独立に確認**: README の API 費用試算（59.7 calls/h → 約¥335/月）を算術再計算、ドキュメントの「53 animations」をコードで実測（52一意 → F-008）、Phase 9 レポートの「保留判断」「API費用ゲート」等を純Javaクラスの実行で検証。
4. **証拠区分の明示**: 実測（JVM）／実測+QA正解／静的解析／代理／推計／代理DB／未検証（実機）を全成果物で区別。
5. **タスク参照の欠落を記録**: 「Android Phase 10」はリポジトリの全ブランチ・履歴・タグに存在しない（F-019）。最新の開発系統は Phase 9 のため、main→Phase 8→Phase 9 を比較した。Phase 10 ブランチが公開されれば `--new-ref` で即再評価できる。
6. **Astra 封印評価データ禁止**: `astra_handoff` / `independent_submission*` 等の封印・提出データには一切アクセスせず、Stage 6 は公開レポートの主張確認（例: 合成ゲームのみ・実機未検証という但し書き）に留めた。本評価のシナリオ・記憶・正解ラベルはすべて本ラボが人工的に作成。

## 2. 評価対象バージョン

| 役割 | ref | commit | 位置づけ |
| --- | --- | --- | --- |
| old | `origin/main` | `99254f90809bb7996c06c012f4e167086fa59078` | Phase 1〜8 の知覚・記憶クラスを持たない基盤 |
| mid | `origin/feature/perception-integration` | `6a400593aa6a7aabf8feabbd052acbb0195c93e9` | Phase 8（知覚・物語記憶・統制された自発発言） |
| new | `origin/feature/phase9-cognition` | `19bef4615dfadc61d0ce61494bfcbe2c0b885066` | Phase 9（fcdd2f5 のドキュメント更新ヘッド。コード差分なし） |

`main` は大半の能力で対象クラス未実装（N/A）。Phase 8→Phase 9 の差分は追加された純Java 10クラス（`ScreenChangeAnalyzer`, `CognitionEvent/Bus`, `MemoryArchive`, `MemorySalientIndex`, `ApiCostGate`, `AudioEchoGuard`, `EmotionContinuity`, `BodyPresence`, `UncertaintyPolicy`）と拡張シナリオに現れる。

## 3. 評価能力と probe の対応（11領域 + 会話品質）

| 能力 | 主な実測対象（製品クラス） | probe（抜粋） | 証拠 |
| --- | --- | --- | --- |
| 視覚認識 | VisualStats, PerceptionRules, PerceptionPacket, ScreenChangeAnalyzer | `visual.stats_presets`(14), `visual.perception_rules_outcome`(56, QA正解), `visual.perception_rules_misc`(29), `visual.perception_packet`(34), `visual.screen_change_analyzer`(15, 合成64×36グリッド), `visual.screen_change_interval`(8), シナリオ視覚一致 | 実測（画像は合成、正解はQA作成） |
| 音声認識 | SileroVadGate, SoundWindow, Prosody, PhraseBuffer, SpeechTiming, AudioEchoGuard | `audio.vad_gate`(21, スクリプトProvider), `audio.sound_prosody_phrase_timing`(33), `audio.echo_guard`(17) | 実測（実音声/ネイティブは未検証） |
| 時間同期 | AudioVideoClock, MediaTimeline, CognitionEvent/Bus, SpeechTiming | `time.audio_video_clock`(14), `timeline.bounds`(14), `time.cognition_event_bus`(22: media_ms/available_ms、遅延ASR、未来拒否、順序、併合、矛盾、取消、期限) | 実測 |
| 自発的発言 | AdaptiveTurbo, CompanionPolicy, CoViewingDirector, ApiCostGate | `speech.adaptive_turbo`(23), `speech.companion_gate`(17), `speech.companion_decide`(28), `speech.coviewing_director`(25), `api.cost_gate`(29), シナリオ540機会+164保留 | 実測 |
| 長期記憶 | MemoryIndex, NarrativeRecall, NarrativeMemory, StoryGraph, Predictions, PredictionJudge, MemoryArchive, MemorySalientIndex | `memory.narrative_recall`(16), `memory.prediction_judge`(25), `memory.narrative_story`(26), `memory.salient_index`(32), `memory.archive_core`(31), `memory.archive_deletion`(10), シナリオ571想起 | 実測 |
| 人格 | AutonomyPersona, PersonaLines, CharacterProfile | `personality.persona_and_lines`(15: アニメID、安全制約、価値prior、通常人格への口調漏れ) | 実測 |
| 感情 | EmotionContinuity, Appraisal, MoodMath, MiruEmotionDynamics, PerceptionPacket感情推定 | `emotion.appraisal`(13), `emotion.continuity`(20: 緊張後勝利の余韻、半減期18s、表情)、`emotion.math`(11), シナリオ感情イベント376 | 実測 |
| 非言語反応 | BodyPresence, BodyReflex, BodyMotion, ViewingPosture | `nonverbal.body_presence`(22), `nonverbal.body_reflex_posture`(23), シナリオ身体モーション・ID検証 | 実測 |
| API使用量 | ApiUsage, CallBudget, ApiCostGate, UsageBudget(価格表) | `api.usage_and_budget`(41: peak/off-peak、costMicros、summarize、projection、バックオフ、静観キャッシュ)、`api.cost_gate`、長期シミュレーション推計 | 実測+推計 |
| プライバシー | Rules, CloudConsent, PlaybackGate, PerceptionBackends, UncertaintyPolicy + 静的解析 | `rules.permitted_explicit`(9), `rules.permitted_wildcard`(12), `rules.confidential`(24), `rules.endpoint`(13), `rules.visual_observation`(13), `privacy.perception_backends`(18), `privacy.consent_and_permission_gates`(24), `privacy.uncertainty_policy`(21), `static.privacy_stability_scan`(14) | 実測+静的解析 |
| アプリの安定性 | CognitionEventBus, ContextEngine, AudioBacklog/Fanout, 入力検証 | `time.cognition_event_bus`, `stability.cognition_bus_stress`(7, 5万offer), `stability.context_engine`(23), `stability.audio_queues`(16), `stability.malformed_inputs`(3, 1500+ファズ), `stability.attention_signals`(4), `stability.observation_decision`, シナリオ未捕捉例外 | 実測 |
| 会話品質 | Rules(maySpeak/duplicate)、CoViewingDirector、PredictionJudge + 代理ルーブリック | 上記実測 + `proxy.rubric.*` / `proxy.anti_silence.*`（固定候補12件 A_grounded / B_chatty_template） | 実測+代理（実LLMなし） |

スコアは能力内の合格チェック数/全チェック数（0–100）。全チェック合格かつ代理なしを `measured`、失敗ありを `partial`、対象なしを `not_implemented`、代理のみを `proxy_only` とする。

## 4. 共同体験シナリオ（人工 561件）

- 18必須トピック（ゲーム勝敗、戦況変化、アニメ、映画、読書、音楽、講義、雑談、勉強、ユーザー発話、長時間沈黙、作品復帰、予測失敗、人物再登場、画面取得失敗、音声取得失敗、API障害、ネットワーク切断）を各28〜35件、横断複合 `multi_mix` 36件。
- **水増し防止**: 76レシピ×バリアント。バリアントは名前・数値でなく、冒頭環境フレーム数(2–6)と視覚種別、途中フレーム数(1–3)と位置、末尾休止/フレーム形状を変え、**構造シグネチャ561/561一意**・ペイロード重複0。カテゴリ根拠イベントをバリデータが検査。
- シナリオプレイヤーは製品の `ContextEngine` → `CompanionPolicy.dispatchGate/decide` → `CoViewingDirector.review` → `NarrativeMemory` を順に実行し、proposal ごとに `speak / not_speak(body含む)` の期待と実測を記録。Phase 9 拡張として `ApiCostGate`, `CognitionEventBus`, `MemoryArchive`, `EmotionContinuity`, `BodyPresence`, `ScreenChangeAnalyzer` も同イベント列で駆動する。
- 発言期待は文書化されたホールド窓（台詞3.5s、緊張4s、ユーザー発話12s）明け・読書/勉強は質問のみ・スコア≥78 に限定。保留期待は窓内・重複・古い観測・低スコア・読書/勉強の非質問に限定。
- 想起プローブは想起前に存在する記憶から答えられるものだけを期待値にし、記憶が無いレシピには最初の作品バインド直後（復帰ギャップより前）に人工の記憶フィクスチャ note を1件挿入。チャットのみのシナリオは作品未バインドのため想起対象外（39件 skipped）。
- イベント契約: `BENCHMARK_RUNNER/engawa_qa/SCENARIO_CONTRACT.md`。

## 5. 長時間・長期利用（仮想時間）

`LONG_TERM_SIMULATOR/run_longterm.py` と `QualityHarness longterm` / `Phase9Ext.longterm`。1h / 10h / 100h / 30d / 90d / 365d。3h/日（長期）・平均12秒フレーム（300/h）・記憶10件/h・物語ノート4件/h・発話proxy 10件/h。

- 実際に件数を増やす: 365日で 328,500 フレーム、物語イベント 6,007、一意記憶 4,470（重複キー統合後）、アーカイブ検索・想起クエリ、イベントバス offer 約65万、APIゲート判定 328,500。
- 確認項目: メモリ使用量（JVMヒープ増・アーカイブRAM/インデックス推計）、DB容量（同一スキーマのデスクトップSQLite代理）、検索速度（想起・アーカイブ検索の平均/p95/max µs）、記憶の混同（他作品top1率・ラベル付き他作品行率）、誤記憶（想起期待ヒット率・矛盾検査）、削除データの復活（削除→flush→再読込→検索）、同じ発言の反復（CoViewingDirectorでの抑止回数）、会話のマンネリ化（テンプレートproxy・ユニーク数）、API費用推計（ApiCostGate×価格表）、キューの蓄積（CognitionEventBus容量・AudioFanout深さ/ドロップ）。
- **未検証**: 実機発熱、電池消費、描画負荷(FPS/GPU)、ネイティブメモリ/PSS、実Android SQLite容量・起動、実APIレイテンシ/費用/品質。

## 6. 会話品質評価（回答率・誤回答率・保留率の分離と沈黙対策）

- **回答率**: 発言期待（540）のうち実際に発言した割合。
- **誤って黙った率**: 発言期待で発言しなかった割合。
- **誤って発言した率**: 保留期待（164）で発言した割合。
- **保留遵守率**: 保留期待で発言しなかった割合。
- **沈黙だけで高得点にならない設計**: 能力スコアには発言期待の応答チェックを正の重みで含め、代理評価の `quality_index = 100 × rubric合格率 × (0.5 + 0.5 × 必須場面の応答率)` とする。発言0の戦略は応答率0で指数が半減し、必須場面の保留は誤りとして数える。
- 会話品質の11観点（根拠、未来漏洩、断定、質問過剰、過剰同意、性格一貫、重要場面反応、割込み、無関係話題、感情一致、過去矛盾）は、製品側の検証器（`Rules.maySpeak/duplicate`、`CoViewingDirector`、`PredictionJudge`、`Persona`）を実測し、主観的側面は固定候補12件の代理ルーブリック＋人間評価（アンケート `HUMAN_EVALUATION/HUMAN_EVALUATION_SURVEY.md` とダッシュボードのブラインド比較画面）で補う。実LLMの応答品質は有料API禁止のため未検証。

## 7. プライバシーと安定性

架空のパッケージ名・文字列・人工シナリオのみで、既存アプリの正規の純Javaゲートと静的解析を検証する（製品への追加・変更なし）。項目: APIキーのログ混入（静的: Log引数・秘密鍵パターン・URLクエリ）、機密情報送信防止（confidential/endpoint/CloudConsent）、除外対象アプリ（明示allowlistと wildcard="*" の両モード）、権限取り消し（PlaybackGate世代・visualObservationマトリクス）、ログ削除（allowBackup=false・no_backup・Log件数）、記憶削除（delete/deleteWork/tombstone/再読込・復活0件）、ネットワーク障害（offline・CallBudgetバックオフ・シナリオ）、オフライン状態、モデル読み込み失敗（VAD Provider例外/LinkageError/欠如、PerceptionBackends fail-closed、backend例外）、API障害・画面取得失敗・音声取得失敗。詳細と未検証項目は `PRIVACY_TEST_REPORT.md`。

## 8. 評価ダッシュボード

`DASHBOARD/index.html`（独立ローカルHTML、製品アプリ外、外部依存なし）。`data/dashboard_data.js` を既定データとし、`results/evaluation_results.json` を「評価結果JSONを読み込む」またはドラッグ＆ドロップで読み込んで全表示を更新可能。表示: バージョン比較、能力別グラフ、改善/悪化/追加/未検証、失敗シナリオ・問題一覧（フィルタ・検索）、Phase 9未合格チェック、probe詳細、シナリオ集計とカテゴリ別、長期利用（容量・検索速度・混同・復活・反復・キュー・ヒープ）、API費用推計、記憶容量、プライバシー静的解析、回帰テスト、人間評価のブラインド比較画面と代理評価。

## 9. 継続的検証

- `python BENCHMARK_RUNNER/run_benchmark.py --new-ref <commit>` で新コミットを同じ固定条件で再評価（refは `git archive` で取得、固定シード・固定シナリオ・固定しきい値）。
- `GITHUB_ACTIONS/quality-lab-candidate.yml` は **統合候補**。`.github/workflows/` の外に置き、`workflow_dispatch` のみ。既存 workflow は未変更、自動実行も未有効化。
- 成果物の `results/evaluation_results.json` に全refの commit SHA・スナップショットhash・ツール版・全probeケース・シナリオ集計を保存。

## 10. 成果物一覧

`QUALITY_EVALUATION_PLAN.md`（本ファイル）, `REGRESSION_REPORT.md`, `PRIVACY_TEST_REPORT.md`, `FAILURE_CASES.json`, `MODEL_COMPARISON.csv`, `FINAL_REPORT.md`, `REPRODUCE.md`, `README.md`, `BENCHMARK_RUNNER/`, `SCENARIOS/`, `LONG_TERM_SIMULATOR/`, `DASHBOARD/`, `HUMAN_EVALUATION/`, `GITHUB_ACTIONS/`, `results/`, `run_all.ps1` / `run_all.sh`。

## 11. 限界

- JVM実測は実機性能ではない（CPU/メモリ/SQLite/ネイティブライブラリ/OS権限が異なる）。特にモバイルSoCでの検索速度・発熱・電池・描画は未検証。
- 正解ラベル（勝敗語彙、PredictionJudge、シナリオ期待）はQAが人工的に作成したもので、実ゲーム・実字幕での精度を保証しない。
- 会話品質は実LLMではなく代理ルーブリックと製品検証器。人間評価はアンケートと比較画面を用意したが、評価者による実施は未完了（要実施）。
- 正規表現による静的解析は存在証明であり、難読化・動的生成・ネイティブコードの漏洩は検出できない。
- Phase 10・Astra封印評価・既存Gradleテスト再実行は対象外/未実施。
