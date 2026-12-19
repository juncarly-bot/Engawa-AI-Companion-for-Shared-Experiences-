# -*- coding: utf-8 -*-
"""Configuration, evidence vocabulary and finding catalogue for the End-to-End Experience Lab."""
from __future__ import annotations

LAB_VERSION = "1.0.0"
RESULTS_SCHEMA = "engawa-e2e-lab/results/1.0"

DEFAULT_REFS = {
    "old": {"ref": "origin/main", "label": "main (旧)"},
    "mid": {"ref": "origin/feature/perception-integration", "label": "Phase 8 (中間)"},
    "new": {"ref": "origin/feature/phase9-cognition", "label": "Phase 9 (新)"},
}

ARTIFICIAL_NOTICE = (
    "本評価のメディア・シナリオ・人物・アプリ・記憶フィクスチャはすべて評価用に人工的に構成した架空データであり、"
    "実在の作品・人物・利用者・アプリの記録ではない。映像・音声は評価用に生成したCC0素材（合成信号）で、"
    "第三者の映像・音声・フォント・封印評価データ（Astra）は使用していない。有料APIの呼び出しは0回。"
)

EVIDENCE_LABELS = {
    "measured_jvm": "実測(JVM): 対象refの製品純Javaコードを人工入力で実行（Android実機ではない）",
    "measured_jvm_on_real_media": "実測(JVM・実メディア): 実PNG画素/実PCM WAVを製品純Javaコードで処理。OCR/ASRは著者作の代理テキスト、LLMは固定スクリプト代理、AndroidホストはJVMアダプタ",
    "measured_jvm+authored_oracle": "実測(JVM・実メディア)+著者作成オラクル（人手GTではない）",
    "measured_jvm+scripted_llm_proxy": "実測(JVM)+固定スクリプト化LLM応答代理（実LLM/有料APIなし）",
    "static_analysis": "静的解析: 製品ソースの呼び出しグラフ・設定UI・Manifestのパターン検査",
    "static_analysis+measured_jvm": "静的解析+JVM実測の突合",
    "proxy": "代理評価（固定候補・スクリプト応答。実LLMなし）",
    "estimate": "推計（価格表・仮想時間）",
    "device_unverified": "未検証（Android実機・ML Kit/SenseVoice/YamNetネイティブ・MediaProjection等）",
}

STATUS_LABELS = {
    "reachable": "実際のユーザー操作から到達可能",
    "reachable_if_enabled": "設定・権限・同意・モデル導入を有効化すれば到達可能",
    "research_or_test_only": "研究用・テスト用・デバッグビルドのみ",
    "unconnected": "未接続（呼び出し経路なし）",
    "disabled": "無効化されている（定数・条件で遮断）",
    "mock_only": "モック応答のみ",
    "absent": "対象refに実装なし (N/A)",
}

UNVERIFIED_DEVICE_ITEMS = [
    ("実機（Android 14+）での ML Kit OCR 精度・遅延", "JVMでは著者作のOCR代理テキストを使用。実画面のOCR・Accessibility構造取得・takeScreenshotOfWindowは未実行。", "device_unverified"),
    ("実機での SenseVoice/Silero VAD/YAMNet ネイティブ推論", "sherpa-onnx/TFLiteモデルはJVMで実行できない。公開APKではモデル未同梱（初回ダウンロードが必要）。", "device_unverified"),
    ("実機での AudioPlaybackCapture / MediaProjection / DRM拒否", "再生音キャプチャ・RECORD_AUDIO・アプリ別オプトアウト・画面ロックの実挙動は未検証。", "device_unverified"),
    ("実マイク・AEC・スピーカー回り込み", "Phase 8/9にマイクキャプチャ経路自体がなく、AudioEchoGuardは再生音専用呼び出しで未使用。", "device_unverified"),
    ("実機の描画・WebP/拡張アニメーション・Haptics", "MascotTrack/BodyPresence/BodyReflexの論理のみJVMで実測。描画FPS・メモリ・体感は未検証。", "device_unverified"),
    ("実機の発熱・電池制御・OSの電力状態", "AdaptiveTurboの論理とホストアダプタの停止のみ。実機のthermal status/battery/PSS/CPU時間は未検証。", "device_unverified"),
    ("実Android SQLiteの容量・起動時間・WAL・secure_delete", "JVMではメモリ内Persistence代理。SQLiteスキーマ・削除順序は静的解析のみ。", "device_unverified"),
    ("実LLM（DeepSeek等）の会話品質・費用・レイテンシ", "有料APIは0回。会話は固定スクリプト応答の代理で、実モデルの品質・日本語の自然さ・誤記憶率は未検証。", "device_unverified"),
    ("既存Gradleユニットテスト/計装テスト", "Android実装担当とのGradle・エミュレーター競合を避けるため、本ラボはGradle/エミュレーターを実行していない。", "device_unverified"),
    ("Android本体・他ブランチ・研究ブランチ", "製品コード・既存テスト・他担当実装は変更していない。抽出はgit archiveの読み取り専用。", "device_unverified"),
    ("Phase 10", "公開状況は results/environment/phase10 を参照。Phase 10 が存在する場合は同一条件で評価し、未公開・別SHAの場合は --phase10-ref <SHA> で全評価を再実行できる。", "device_unverified"),
]

CRITICAL_REGRESSION_TARGETS = [
    {
        "id": "CR-01", "finding_id": "F-001", "title": "AudioEchoGuard 発話タイムアウト／マイク復帰（潜在バグ）",
        "probe": "REG-F001",
        "why": "前回重大3件の1つ。クラス単体の回帰テストに加え、PlaybackServiceがmicAvailable=false固定のため現行経路では未接続であることを静的+回帰で固定する。",
    },
    {
        "id": "CR-02", "finding_id": "F-002", "title": "MemoryArchive 削除→再起動→追加のtombstone ID衝突（潜在バグ）",
        "probe": "REG-F002",
        "why": "前回重大3件の1つ。クラス単体の回帰テストを保持し、Phase 9ではStore.memoryArchive()呼び出しが0件で未接続であることを静的に固定する。",
    },
    {
        "id": "CR-03", "finding_id": "F-007", "title": "通常アプリ一括許可（wildcard）の機密アプリ除外漏れ（現行既定で到達可能）",
        "probe": "REG-F007",
        "why": "前回重大3件の1つ。新規オンボーディング既定 ordinaryApps=true と実メディアS6のパスワード管理画面キャプチャで到達可能性を固定する。",
    },
    {
        "id": "CR-04", "finding_id": "E2E-003", "title": "全データ削除後の AutonomyHost 遅延保存による autonomy:v3 再作成",
        "probe": "REG-E2E07",
        "why": "本ラボが新規に検出した最高影響度のE2E欠陥。MainActivity.confirmDelete→onDestroy→AutonomyHost.closeの順序と、保存が非空JSONを返すことを静的+JVM+シナリオS8で固定する。",
    },
]

NEW_FINDINGS = {
    "E2E-001": {
        "title": "v3実行経路が物語記憶の想起・長期不在の再開・人物再登場を呼び出さない（legacy evaluate()専用のまま）",
        "severity": "high", "capability": "long_term_memory",
        "refs_affected": ["mid", "new"],
        "summary": "MuseOverlay.evaluate() は冒頭の `if (autonomous()) { ... return; }` で v3 経路を抜けるため、"
                   "`narrative.context()`（関連記憶ブロック）、`narrative.takeResume()`（長期不在後の再開挨拶）、"
                   "`narrative.reappearance()`（人物再登場の感情）、`ObservationDecision.workTitle()`（作品名の自動提案）は "
                   "v3 の device/cloud モードで一度も実行されない。v3 経路の rememberFrame() は NarrativeLink.frame()/modelReply() と "
                   "autonomy.observe() のみを呼び、NarrativeLink.prompt() は予想プロンプトだけを返す。",
        "impact": "作品ごとの長期記憶は保存・「思い出」タブ表示・日記の材料にはなるが、v3コンパニオンの自発発言・再開の一言・再登場の感情・"
                  "関連記憶の注入には使われない。長期不在からの復帰や『昨日の話』を製品が主体的に想起する体験は、"
                  "既定の mock か隠し設定 legacyCompanion の legacy 経路でしか成立しない。",
        "evidence": [
            "静的: MuseOverlay.evaluate L1949, autonomous early-return L1951; takeResume L1993 / reappearance L1991 / narrative.context L2072 / ObservationDecision.workTitle L2133 は全て L1951 より後（legacy領域）。p8/p9/p10で同一（Phase 10のCompanionMemoryは別系統で、v3 cloud thinkのみ記憶ブロックを付加）。",
            "シナリオS2: bind_work で resume_ready=true（away_ms≈15日）だが resume_delivered_by_v3_path=false。reappearance は v3 経路で未呼び出し。",
            "静的監査 facts.legacy_only_evaluate_calls が p8/p9/p10 で takeResume/reappearance/narrative_context/work_title_pending すべて true。",
        ],
        "reproduction": [
            "MuseOverlay.rememberFrame() と evaluate() を読む（Phase 8/9）。evaluate() は autonomous() が true だと L1951 で return。",
            "python RUNNER/run_e2e_lab.py 実行後、results/evaluation_results.json の scenarios S2 の metrics.resume を確認。",
            "S2の bind_work イベントで resume_ready=true だが delivered_by_v3_path=false。",
        ],
        "fix_candidate": "v3 経路の rememberFrame()/AutonomyHost.step に resume を渡して発話機会を作り、reappearance の感情を engine/decision に注入し、"
                         "NarrativeMemory.context() の関連記憶ブロックを v3 think のコンテキストかローカル候補生成へ接続する。"
                         "legacy evaluate() と同じ処理を重複実装するのではなく、共通の StoryRecall 層を v3 の入力に含める回帰テストを追加。",
        "evidence_type": "static_analysis+measured_jvm_on_real_media",
    },
    "E2E-002": {
        "title": "BodyPresence が勝敗を boolean で潰し、敗北でも勝利アニメーション win を返す（省電力時は fastBody 抑止で顕在化）",
        "severity": "high", "capability": "nonverbal_reaction",
        "refs_affected": ["new"],
        "summary": "MuseOverlay.presenceTick(..., outcome!=NONE) は PerceptionRules.Outcome の WIN/LOSS を boolean に潰して BodyPresence.tick に渡す。"
                   "BodyPresence.tick は `if (in.outcome()) major = read ? \"book_react\" : \"win\"` とし、敗北でも必ず win を選ぶ。"
                   "さらに fastBody は conserveObservationPower() で抑止される一方 presenceTick は conserving 中でも outcome=true を許可するため、"
                   "省電力/低電池モードでは lose 反射が出ないまま勝利用の win/victory が再生され得る。"
                   "fallback の BodyMotion も同一フレームで loss→win を両方受理する（E2E-001回帰プローブで再現）。",
        "impact": "ゲームの敗北場面でキャラクターが勝利リアクションを取る／ログ・判断トレースと実描画が食い違う。"
                  "省電力時や presence の直前反応から4.5秒以上経過した敗北で顕在化しやすい。",
        "evidence": [
            "静的: MuseOverlay.presenceTick L690-695, L1701 (outcome!=NONE); BodyPresence.java L55-58 (outcome -> win), L70-77; fastBody L667-668 conserveで早期return; express L1923-1933。",
            "回帰 REG-E2E01: BodyPresence.tick(outcome=true, conserving=false) -> win MAJOR; conserving=true -> win MAJOR; BodyReflex(conserving=true) -> null; BodyMotion.choose(loss,reflex=true) の直後に choose(win,reflex=false) -> last=win。",
            "S1実メディア: 敗北画面（DEFEATED/RETRY反復）で reflex lose は出るが、同時刻の presence は curious_lean/IDLE が先に lastAt を消費し win はマスクされた。API/ログは依然 win を返す。",
        ],
        "reproduction": [
            "Phase 9 の BodyPresence を fresh に作り、activity=ゲーム・outcome=true（敗北を意味するboolean）で tick すると animation=win。",
            "conserving=true で同じ入力でも win。BodyReflex は conserving=true で null。",
            "BodyMotion に loss(reflex=true, now=1000) → win(reflex=false, now=1000) を与えると最後の cue が win。",
        ],
        "fix_candidate": "presenceTick に PerceptionRules.Outcome（または win/loss 区別）を渡し、BodyPresence は LOSS に lose/frustrated、WIN に win/victory を返す。"
                         "conserving 中は outcome でも大きな勝利反応を禁止し、小さな反応に落とす。BodyMotion の同一フレーム上書きを抑止する。",
        "evidence_type": "measured_jvm+static_analysis",
    },
    "E2E-003": {
        "title": "全データ削除後も AutonomyHost.close の非同期保存が narrative の autonomy:v3 を再作成する",
        "severity": "high", "capability": "privacy",
        "refs_affected": ["mid", "new"],
        "summary": "MainActivity.confirmDelete() は stopAll() → Keys.clear() → CharacterPack.clear() → store.clearAll() → LifeHost.reset() を同期的に実行する。"
                   "stopService() による MuseOverlay.onDestroy() は後から main スレッドで走り、LifeHost.owns(life) のガードより前に autonomy.close() を呼ぶ。"
                   "AutonomyHost.close() は closed=true の後に worker.execute(this::save) をキューし、save() は closed を確認せず "
                   "store.narrative().write(\"autonomy:v3\", AutonomyState.save(engine, retention(store))) を実行する。"
                   "retention は消去済み prefs を読んで (false,false) になるが、save は engine の状態・意見・関心などを含む非空JSONを返す。",
        "impact": "『アプリ内データをすべて削除』の直後にも SQLite narrative テーブルへ autonomy:v3（約2.5KB、意見・関心・会話設定等）が残る。"
                  "ユーザーは全削除したつもりでも人格の内部状態が残り、将来のモデル呼び出しコンテキストに混入し得る。"
                  "ダウンロード済み音声モデル等も残るが、こちらは個人データではない。",
        "evidence": [
            "静的: MainActivity.confirmDelete L1766-1769; MuseOverlay.onDestroy L2333 autonomy.close() が L2346 LifeHost.owns(life) より前; AutonomyHost.close L184-188 worker.execute(this::save); AutonomyHost.save L230-235 は closed 非検査で narrative.write。p8/p9共通。",
            "回帰 REG-E2E07: AutonomyState.save(engine, Retention(false,false)) が version を含む非空JSONを返す。",
            "シナリオS8: delete_all 後 persistence.keys=['autonomy:v3']（close_save_written=true、約2.5KB）。",
        ],
        "reproduction": [
            "Phase 9で常駐を開始し、設定→『アプリ内データをすべて削除』を実行。",
            "シナリオS8の delete_all 手順（clearAll後の AutonomyHost.close 相当の save 呼び出し）で永続キーに autonomy:v3 が残る。",
            "回帰ハーネス REG-E2E07 は engine をロードし Retention(false,false) で save した文字列長とプレビューを出力。",
        ],
        "fix_candidate": "AutonomyHost.close() で save をキューする前に『削除中』フラグまたは LifeHost.owns 相当の所有確認を行い、clearAll 後はワーカー保存を抑止する。"
                         "Save 側でも closed かつ消去世代トークン不一致なら書かない。MuseOverlay.onDestroy の保存ガードを autonomy にも適用し、"
                         "clearAll 後に narrative テーブルが空であることをAndroid計装テストで固定する。",
        "evidence_type": "static_analysis+measured_jvm_on_real_media",
    },
    "E2E-004": {
        "title": "既定の初回起動は mode=mock の固定応答のみ／実会話は有料クラウドAPI必須で端末内モードは会話を拒否",
        "severity": "high", "capability": "conversation",
        "refs_affected": ["mid", "new"],
        "summary": "設定マイグレーションは反応プリセットを lively にするが mode は設定せず、コードの fallback は \"mock\"。オンボーディングも mode を書かない。"
                   "したがって新規インストールの会話は Ai.mock() の固定文（【モック】... / 特定語句で固定JSON）しか返さない。"
                   "実会話は cloud モード + DeepSeek APIキー + shareContext（有料API）が必要。『端末内のみ（AIなし）』(device) は Ai.execute が DEVICE_ONLY エラーを返し会話不成立。"
                   "外部 local URL は 127.0.0.1/localhost 限定で、ローカルLLMサーバー（PC連携）が必要。Phase 8で内蔵Qwenは廃止され、端末内生成AIの代替はない。",
        "impact": "『日常的にEngawaを利用した場合』の会話体験は、有料クラウド契約とAPIキー登録なしには成立しない。"
                  "端末内・オフライン設定のユーザーは表情・生活・記憶は得られても会話はできない。既定状態の返答はモック文で、実品質の評価対象にならない。",
        "evidence": [
            "静的: Ai.java mock() L318-343, DEVICE_ONLY L30, execute L105; MainActivity.java modeVals {mock, device, cloud, local} L734-745, onboarding startOverlay L270-292 に putString(\"mode\") なし; 全 mode 読み出しの既定値 \"mock\"（source_audit facts.default_mode='mock'）。",
            "source_audit facts: default_mode='mock', onboarding.sets_mode=false, embedded_engine_present=false (mainのみtrue), device_refusal=true。",
            "シナリオS1/S2のE2Eは実会話を評価するため、有料APIの代わりに固定スクリプト化LLM応答プロキシを使用（trace.model.scripted_llm_proxy=true, external_calls_executed=0）。",
        ],
        "reproduction": [
            "新規インストール→オンボーディング同意→チャットで任意文を送信すると【モック】文が返る。",
            "設定→AIの接続先→端末内のみ にして送信すると DEVICE_ONLY メッセージが返る。",
            "MainActivity.settings() の modeLabels/modeVals と Ai.mock/DEVICE_ONLY を確認。",
        ],
        "fix_candidate": "製品方針の決定が必要: (a) 初回に明示的な『お試し（モック）』表示と実会話にはAPI/ローカル環境が必要な旨を強い導線で示す、(b) 端末内で軽量な非生成フォールバック会話を用意する、"
                         "(c) 承認されたクラウド無料枠等を検討。少なくとも『実会話はクラウドAPI必須』を評価・ドキュメント上で明確に区別する。",
        "evidence_type": "static_analysis",
    },
    "E2E-005": {
        "title": "ユーザー音声入力・発話VAD・AEC/エコーガードが実経路に未接続（Silero/SenseVoice/YAMNetは再生音専用）",
        "severity": "medium", "capability": "audio_recognition",
        "refs_affected": ["mid", "new"],
        "summary": "Phase 8/9の音声認識・VAD・音響分類は PlaybackService の AudioPlaybackCapture（前面アプリの再生音）専用で、マイク入力経路が存在しない。"
                   "AudioEchoGuard は PlaybackService で常に Inputs(micAvailable=false, ...) として呼ばれ、内部のヒステリシス/タイムアウト分岐に入らず、"
                   "返り値 echoDecision は音声出力・身体反応の抑制に一切使われない。ContextEngine.userSpeech はチャット送信・音声ボタン押下時に呼ばれる擬似イベントで、"
                   "実際のマイクVADではない。ユーザーの声は ChatPanel の『音声』ボタン→Android SpeechRecognizer（押して話す）でテキスト化されるのみ。",
        "impact": "ユーザーが視聴中に声で話しかけても、ボタンを押さない限り製品は発話を検知できない。会話の重なり・割り込み防止は『メディア内会話』と『ボタン操作』にしか効かず、"
                  "『ユーザー発話中の自動抑制』は実音声では成立しない。F-001のエコーガードも将来のマイク経路用の未接続コードである。",
        "evidence": [
            "静的: source_audit facts microphone_capture_present=false, echo_mic_false_constant=true (p9), echo_decision_consumed=false; PlaybackService L158 Inputs(false,...); AudioEchoGuard.observe L48-52 が即return。",
            "静的: PlaybackServiceは AudioPlaybackCaptureConfiguration のみ; MainActivity.startSpeech は SpeechRecognizer(ACTION_RECOGNIZE_SPEECH) で入力をchat欄へ。",
            "回帰 REG-E2E05: micAvailable=false の production 呼び出し形では userSpeaking=false を返す（クラッシュなし）。",
        ],
        "reproduction": [
            "視聴中に端末へ普通に話しかける（ボタン操作なし）→ 会話は始まらない。",
            "PlaybackService.capture() の AudioEchoGuard.Inputs 第一引数が false 固定、echoDecision() の読み出しがどこにもないことを確認。",
        ],
        "fix_candidate": "マイク音声会話を製品要件に含めるなら、RECORD_AUDIOのマイク入力経路・AEC/エコーガードの実消費・ユーザー発話VADと割り込みガードへの配線を実装し、実機計装テストを追加する。"
                         "含めないなら、ドキュメントとUIで『音声は押して話すOS入力のみ・再生音解析のみ』と明示し、F-001の未接続コードを整理する。",
        "evidence_type": "static_analysis+measured_jvm",
    },
    "E2E-006": {
        "title": "Phase 8/9で会話記憶抽出・画面記憶候補・作品名設定が通常UI／リリースから到達不能（mainからの退行）",
        "severity": "medium", "capability": "long_term_memory",
        "refs_affected": ["mid", "new"],
        "summary": "ChatPanel は `store.flag(\"extract\")` で会話からの記憶抽出を実行するが、Phase 8/9のどのUIも extract を書き込まない（read_only_never_written_in_ui）。"
                   "画面からの記憶候補 (screenCandidates) と作品名 (workTitle) は BuildConfig.DEBUG ガード付きの developerSettings にのみ存在し、リリースビルドでは表示されない。"
                   "MuseOverlay.sharedComment は history && screenCandidates の両方を要求するため、通常ビルドではユーザー発言が物語記憶へ届かない。"
                   "一方 main では extract/screenCandidates が通常設定のトグルとして到達可能だった。",
        "impact": "『保存した会話からAIの記憶候補を保存』『画面からの記憶候補を確認して保存』が実質デッド機能となる。"
                  "作品ごとの物語記憶 (NarrativeMemory) は workTitle を設定できないため通常リリースでは動かず、ユーザーは『作品ごとの思い出』を生成できない。"
                  "『人物・関係・予想を端末内SQLiteに記録』という設定説明と実態が乖離する。",
        "evidence": [
            "静的: source_audit p8/p9 flags: extract classification=read_only_never_written_in_ui; screenCandidates/workTitle=ui_debug_only (developerSettings, BuildConfig.DEBUG guard); main: extract/screenCandidates=ui_reachable.",
            "静的: MuseOverlay.sharedComment L1445 history && screenCandidates; ChatPanel L252 flag(\"extract\"); MainActivity.developerSettings L859-881 (p9) は BuildConfig.DEBUG 内 L823-828。",
            "シナリオS2/S4のuser_commentは sharedComment 経路の論理を直接入力として検証（通常リリースではこの入力自体が届かない）。",
        ],
        "reproduction": [
            "リリース（BuildConfig.DEBUG=false）で設定画面を開く→『画面からの記憶候補』『鑑賞作品名』『開発者向け設定』が存在しない。",
            "ソース検索: 'flag(\"extract\")' は読むだけで putBoolean/addToggleTo が存在しない。",
        ],
        "fix_candidate": "extract/screenCandidates/workTitle を通常設定またはオンボーディングの明示同意項目として復帰させる（main同様）。"
                         "少なくとも narrativeMemory を有効化したユーザーが作品名を入力/自動提案できるUIを用意し、通常リリースの計装テストで到達性を確認する。",
        "evidence_type": "static_analysis",
    },
    "E2E-007": {
        "title": "字幕と発話の一般的な矛盾を検出せず、誤字幕の主張を OBSERVED 事実として保存。利用者の訂正も事実に反映されない",
        "severity": "medium", "capability": "long_term_memory",
        "refs_affected": ["mid", "new"],
        "summary": "PerceptionRules.conflict(text, speechText) は勝敗語の反対・両立マーカーのみを検査し、一般文の OCR字幕 vs ASR発話の矛盾を扱わない。"
                   "S2の実メディア（字幕『鍵は海に捨てた』/ ASR代理『鍵は金庫にしまった』）では conflict=false のまま、"
                   "StoryNoteの observed claim『鍵 場所 海』が evidence に海と金庫の両方を含むため OBSERVED として保存された。"
                   "利用者訂正 (user_comment) は NarrativeMemory.userComment で感想イベントを追加するだけで、既存事実の失効・訂正を行わず、"
                   "想起では依然『鍵 場所：海（観測）』が事実として並ぶ。",
        "impact": "誤字幕やASR誤認識を含む日常視聴で誤った事実が確認済み記憶として固定化され、後日の想起・発言の根拠になる。"
                  "ユーザーが『字幕が間違っている』と訂正しても製品の記憶は直らない（誤記憶の生成・訂正不能）。",
        "evidence": [
            "シナリオS2: probe s2_yesterday_recall の memory_dump facts: 鍵/場所/海 status=OBSERVED、鍵/場所/図書館 status=OBSERVED。subtitle_contradiction.product_flagged_any=false。",
            "シナリオS2: user_comment後も s2_key_fact に『鍵 場所：海（観測 86…）』が残り、利用者感想イベントだけが追加される。fact_expectation不合格。",
            "静的: PerceptionRules.conflict L132-140; NarrativeMemory.apply L370-376 (verifiedは見出し語の存在だけ確認); NarrativeMemory.userComment L470-489 (opinion追加のみ)。",
        ],
        "reproduction": [
            "S2の18000msフレーム（OCR『鍵は海に捨てた』、ASR代理『鍵は金庫にしまった』）で story_note を適用。",
            "FactのstatusがOBSERVEDになる（conflict=false）。",
            "43000msで『字幕が間違ってるよ。鍵は海じゃなくて金庫にしまったんだよ』をuser_commentしても fact は 海 OBSERVED のまま。",
        ],
        "fix_candidate": "OCRとASRの一般文矛盾検出（同一時刻の内容差分・固有名詞/数値/場所の不一致）を追加し、矛盾時は observed claim を INFERRED/UNVERIFIED に落とすか保留する。"
                         "ユーザー訂正を構造化クレーム（訂正対象・旧値・新値）として取り込み、該当事実を INVALIDATE して新値をユーザー確認済みで登録する経路を実装する。",
        "evidence_type": "measured_jvm_on_real_media+authored_oracle",
    },
    "E2E-008": {
        "title": "会話字幕・本文中の勝敗語を試合結果として誤判定し、実メディアの勝敗表示も誤分類／逆転する",
        "severity": "medium", "capability": "visual_recognition",
        "refs_affected": ["mid", "new"],
        "summary": "PerceptionRules.outcome() は画面の全OCRテキスト（Accessibility構造＋字幕＋本文）に適用されるため、アニメの会話字幕『あの試合は私たちの負けね』を defeat_or_ko/LOSS と判定し、"
                   "reflex lose と BodyPresence outcome=true を発火させた（S2 23000ms）。ゲームの実画面では『K.O. + YOU LOSE + GAME OVER』の敗北画面が win+loss 両立の conflict とみなされ av_contradiction で保留（LOSSを捕捉できない）、"
                   "『K.O. + BOTH DOWN』の曖昧画面を WIN と誤判定、『BOSS DEFEATED』の逆転勝利バナーを LOSS と逆判定した（S1）。旧F-004/005/015/016の語彙問題が実メディア文脈でそのまま体験に現れる。",
        "impact": "アニメ・動画の日常的な台詞や教材本文でも勝敗イベントが誤発火し、感情・身体反応・記憶が誤る。ゲームの逆転勝利で敗北リアクション、敗北で無反応/保留となる。",
        "evidence": [
            "シナリオS1: 10000ms outcome_rule=NONE/packet_event_type=av_contradiction (abstained_instead_of_LOSS); 21000ms WIN (expected AMBIGUOUS); 24000ms LOSS (expected WIN); 28000ms WIN (correct)。重要イベント捕捉 1/6。",
            "シナリオS2: 23000ms OCR字幕『負けね』→ outcome_rule=LOSS / packet_event_type=defeat_or_ko / reflex_screen lose。",
            "回帰 REG-F004/F-005/F-015/F-016/F-018/REG-E2E06 が p8/p9 で defect_reproduced。",
        ],
        "reproduction": [
            "S1/S2シナリオを実行し、frames の outcome_rule / packet_event_type と body の reflex_screen を確認。",
            "PerceptionRules.outcome(\"K.O.\\nYOU LOSE\")=NONE; outcome(\"BOSS DEFEATED\")=LOSS; outcome(\"K.O. + BOTH DOWN\")=WIN; outcome(\"あの試合は私たちの負けね\")=LOSS。",
        ],
        "fix_candidate": "勝敗判定を画面結果領域（HUD/結果バナー/字幕帯以外）に限定し、字幕帯・本文の語を outcome に使わない。K.O./DEFEATED は主語・能動/受動・否定を考慮し、"
                         "win/loss 両立時は『画面が矛盾』ではなく『敗北画面の複合表示』として結果を解釈する。ラベル付き実メディア回帰を追加する。",
        "evidence_type": "measured_jvm_on_real_media+authored_oracle",
    },
    "E2E-009": {
        "title": "同一の静的リザルト／敗北画面で outcome 判定が毎フレーム再発火し身体反応が反復する",
        "severity": "medium", "capability": "nonverbal_reaction",
        "refs_affected": ["mid", "new"],
        "summary": "BodyReflex/fastBody と BodyPresence は PerceptionRules.outcome() を毎フレーム再評価し、画面の新規性（EventDetectorの初出語判定や直前のoutcome状態）を見ない。"
                   "そのため同一の静的『DEFEATED / RETRY?』画面や『RESULTS / STAGE CLEAR』画面でも、cooldownごとに win/lose 反射が繰り返し発火する。"
                   "S1では反復DEFEATED画面 [15200,18900] で body 3件（reflex lose×2、engine rest×1）、反復RESULTS画面 [33200,36500] で body 3件を観測した。",
        "impact": "同じ結果画面を見続けるだけでキャラクターが繰り返し勝敗リアクションを取り、落ち着かない・不自然。"
                  "不要な反応回数が増え、発言・身体反応の学習的な抑制（CoViewingDirectorは発言のみ）も効かない。",
        "evidence": [
            "シナリオS1: unnecessary_reaction_windows [15200,18900] body_count=3 (t=16000? trace: 14000 lose/observe, 16000 lose, 17000 engine rest, 18000 lose); [33200,36500] body_count=3 (34000 reflex win, 34000 engine rest, 36000 reflex win)。",
            "静的: MuseOverlay.rememberFrame L1694 outcome=PerceptionRules.outcome(frame.text()) を毎フレーム; fastBody L1697-1700; presenceTick L1701; PerceptionRules.outcome は状態を持たない。",
            "回帰: REG-E2E04等とは別にS1のoracle unnecessary_reaction_windowsが不合格。",
        ],
        "reproduction": [
            "S1ゲームシナリオを実行し、t=15200-18900 と t=33200-36500 の body イベント数を確認。",
            "同じOCRテキストのPNGを1秒ごとに処理するだけで reflex_screen の win/lose が約2秒間隔で再発火する。",
        ],
        "fix_candidate": "outcome 反射・presence に『同じ結果表示の初回のみ』のエッジトリガ（直前frameのoutcome/結果シグネチャ/表示継続時間）を導入する。"
                         "ENGINE側の boredom による無関係な rest も outcome 表示中は抑制する。反復同一画面の回帰テストを追加。",
        "evidence_type": "measured_jvm_on_real_media+authored_oracle",
    },
    "E2E-010": {
        "title": "削除した記憶が同一プロセス内の NarrativeMemory 想起インデックスに残る（indexEntriesが欠落行を除去しない）",
        "severity": "medium", "capability": "long_term_memory",
        "refs_affected": ["mid", "new"],
        "summary": "NarrativeMemory.indexEntries(rows) は渡された rows を recall.put するが、以前index済みで今回のrowsから消えた entry/<id> を除去しない（disabled行のみremove）。"
                   "Store.delete(id) は entries行と日記文だけを消し、MuseOverlayが保持するNarrativeMemoryインスタンスへ通知しない。"
                   "後から refreshSettings 等で indexEntries(残りrows) が呼ばれても、削除済み記憶は想起インデックスに残る。"
                   "S8では単一記憶削除＋reindex後も narrative recall が秘密『あおいひかり』を返した（プロセス再起動で新規NarrativeMemoryになると消える）。",
        "impact": "ユーザーが記憶を削除しても、同じプロセスが生きている間（常駐サービスでは長時間）は想起候補・プロンプトに残り続け、"
                  "プライバシー上『削除した』と説明できない。v3実経路ではNarrativeMemory.contextが未接続のため顕在化はlegacy/mock経路に限られるが、"
                  "データ削除の完全性として修正が必要。",
        "evidence": [
            "回帰 REG-E2E02: indexEntries(row) → contextに秘密あり → indexEntries([]) → contextに依然秘密あり（recalled_after_delete_and_reindex=true）。Phase 10でも同様に再現。",
            "シナリオS8: s8_before_narrative 合格、s8_after_delete_narrative（reindex後）不合格・deletion_completeness不合格。s8_after_restart_narrative は合格（再起動で解消）。",
            "静的: NarrativeMemory.indexEntries L140-153 に削除パスなし; Store.delete L245-250; Diary.forgetSource は日記のみ。",
        ],
        "reproduction": [
            "NarrativeMemoryに entry id=7 を indexEntries し、contextで想起できることを確認。",
            "entry id=7 を Store.delete 相当で削除し、残り rows で indexEntries を再実行。",
            "同じ NarrativeMemory の context が削除済み本文を返す。",
        ],
        "fix_candidate": "NarrativeMemory.indexEntries に全置換モード（entry/ で始まる既存itemを一旦除去してからrowsを登録）または Store.delete(id) からの invalidate(id) 通知を追加し、"
                         "削除後同一プロセスで想起されないことをテストする。",
        "evidence_type": "measured_jvm+static_analysis",
    },
    "E2E-011": {
        "title": "Phase 9 MemoryArchive/MemorySalientIndex は本番呼び出し0件で未接続。1文字漢字検索は到達可能な MemoryRank/Rules でも失敗する",
        "severity": "medium", "capability": "long_term_memory",
        "refs_affected": ["new"],
        "summary": "Store.memoryArchive() を呼ぶ本番コードは0件（静的監査 memory_archive.callers_outside_store=[]）。MemoryArchive/MemorySalientIndexはクラス単体テストと旧ラボの専用probeでしか動いていない。"
                   "一方、実際の記憶選択に使われる Rules.tokens は2文字未満の語を捨て、CJKはbigramのみのため、1文字漢字クエリ『鍵』は relevance=0、MemoryRank.score=-1 となり、"
                   "到達可能な Store.related/会話文脈の想起から除外される（旧F-018は未接続アーカイブだけでなく実経路でも再現）。",
        "impact": "Phase 9の目玉である長期記憶アーカイブ（gzip非破壊保存・salient再水和・tombstone）は日常利用で一度も実行されない。"
                  "また日本語で一般的な1漢字語（鍵・剣・雨・星等）だけの想起依頼が空振りする。",
        "evidence": [
            "静的: source_audit memory_archive_connected=false (p9), callers_outside_store=[], Store.memoryArchive の参照は Store内のみ。flags/feature memory_archive_phase9=unconnected。",
            "回帰 REG-F018: MemoryArchive『鍵』0件、Rules.relevance(『鍵』)=0、MemoryRank.score=-1。REG-E2E03: 同じく defect_reproduced（p8/p9）。",
        ],
        "reproduction": [
            "source_audit.py の call_graph.memory_archive.callers_outside_store が空。",
            "Rules.relevance(\"鍵\", \"ミナは星灯りの鍵を3人で守っていた\")=0、MemoryRank.score(...,\"鍵\",...)=-1。",
        ],
        "fix_candidate": "MemoryArchiveを実際のStore.related/想起経路へ配線する（または機能を削除して誤解をなくす）。1文字CJKクエリはunigram索引またはLIKEフォールバックを追加する。",
        "evidence_type": "static_analysis+measured_jvm",
    },
    "E2E-012": {
        "title": "CompanionPolicy は lively モードで userSpeaking 中でも吹き出し発言を許可する（v3配信ガードで一部緩和、legacy/mock経路は再確認なし）",
        "severity": "low", "capability": "conversation_quality",
        "refs_affected": ["mid", "new"],
        "summary": "CompanionPolicy.decide は lively=true のとき userSpeaking/mediaDialogue/tense を voiceBlockers にだけ追加し、発言自体は許可する（吹き出しは表示）。"
                   "v3経路では AutonomyHost.coViewingReview と MuseOverlay.performDecision の配信直前ガードが body に落とすが、legacy evaluate() 経路（mock/legacyCompanion）は "
                   "CompanionPolicy.decide の結果をそのまま使い、配信直前の userSpeaking 再確認をしない。旧561シナリオは lively=false 固定だったため検出できなかった。",
        "impact": "既定プリセット lively では、ユーザーが話している最中・作中台詞中にも吹き出しが出る方針。v3経路では緩和されるが、"
                  "legacy/mock経路の遅延応答では割り込みが成立し得る。ユーザーへの割り込み指標のリスク。",
        "evidence": [
            "回帰 REG-E2E04: lively Settings(frequency76, gesture92, lively=true)・userSpeaking中で decides.speaks()=true / voice=false。calm(lively=false)はspeaks=false。",
            "静的: CompanionPolicy.decide L212-217 (interrupt = lively ? voiceBlockers : blockers); MuseOverlay legacy evaluate L2153-2160 は decide を直接使用。",
        ],
        "reproduction": [
            "ContextEngine.userSpeech(1000) 後の snapshot を CompanionPolicy.decide に lively=true の Settings と高スコア Proposal で渡すと speaks()=true, voice()=false。",
        ],
        "fix_candidate": "livelyの『台詞中は声だけ控える』設計を維持するなら、ユーザー発話中（userSpeaking）は吹き出しも抑止するよう区別する。legacy evaluate() にも v3 と同じ配信直前ガードを入れる。",
        "evidence_type": "measured_jvm+static_analysis",
    },
    "E2E-013": {
        "title": "『常駐・観察・操作を即時停止』後も Phase 8/9 では observe/audioContext 設定が ON のまま残る",
        "severity": "low", "capability": "privacy",
        "refs_affected": ["mid", "new"],
        "summary": "MainActivity.stopAll() は Phase 8/9 では MuseOverlay/PlaybackService を停止するだけで、observe と audioContext のフラグを false にしない"
                   "（main は stopAll で observe=false を保存していた）。設定画面は停止後も『画面の観察を許可する』がON表示となり、次回『一緒に過ごす』で再同意なしに観察が再開する。",
        "impact": "停止操作の意味が分かりにくく、同意状態の表示と実態がずれる。停止中にサービスは動かないため即時のデータ取得は起きないが、プライバシーUIとして改善が必要。",
        "evidence": [
            "静的: source_audit facts.stop_all_sets_observe_false: main=true, p8=false, p9=false。MainActivity.stopAll p8/p9 には putBoolean(\"observe\",false) がない。",
        ],
        "reproduction": [
            "Phase 9で常駐開始→設定『常駐・観察・操作を即時停止』→設定画面を確認すると観察トグルがON。",
        ],
        "fix_candidate": "停止操作で observe/audioContext を明示的に false にするか、『一時停止（次回再開可）』と『観察許可をやめる』を分離して表示する。",
        "evidence_type": "static_analysis",
    },
    "E2E-014": {
        "title": "先行するPhase 9 31分試験・561シナリオの証拠範囲（オフライン計数モック・MuseOverlay/AdaptiveTurbo非経由・固定提案）",
        "severity": "info", "capability": "stability",
        "refs_affected": ["mid", "new"],
        "summary": "Phase 9の31分共同鑑賞試験は CoViewingProductDeviceTest が MuseOverlay/AdaptiveTurbo を通らず、オフライン計数モック（actualApiCalls=0, spoken=1）でエンジンを回したもので、"
                   "画面・音声・UI・APIを含むE2Eではない。旧ラボの561シナリオは提案イベントの期待（speak/not_speak）を製品の保持時間規則に合わせて生成し、lively=false固定だったため100%に飽和した。"
                   "本ラボはこれらを日常利用の成立証拠として扱わず、実メディア画素/WAV入力・実経路監査・回帰で再検証した。",
        "impact": "先行報告の高い合格率を『日常利用で機能が成立する』と解釈すると、未接続機能・既定mock・敗北→勝利反応・削除後残存を見落とす。",
        "evidence": [
            "静的/文書: PHASE9_ANDROID_REPORT.md の coving_final actualApiCalls=0/spoken=1/mock 記載、CoViewingProductDeviceTestがMuseOverlay/AdaptiveTurboを通らない旨の記載。",
            "旧 independent-quality-lab SCENARIO_CONTRACT.md: 固定設定 lively=false、提案期待は製品の保持時間に一致。",
            "本ラボ results: 実メディアE2Eで重要イベント捕捉率・不要反応・削除漏れを検出。",
        ],
        "reproduction": ["research/independent-quality-lab/SCENARIOS/generate_scenarios.py と Phase9 レポートの試験記述を参照。"],
        "fix_candidate": "今後の試験報告では、エンジン単体・モック・JVM・実機E2E・実APIを明確に別証拠として表示し、単一の総合点に集約しない。",
        "evidence_type": "static_analysis",
    },
}

OLD_FINDINGS = {
    "F-001": {"title": "AudioEchoGuard のユーザー発話タイムアウトが常に真になり、発話状態が解除されない", "old_severity": "high", "capability": "audio_recognition", "probe": "REG-F001"},
    "F-002": {"title": "最新の記憶を削除して再起動すると、次の新規記憶追加が失敗する（tombstone ID衝突）", "old_severity": "high", "capability": "long_term_memory", "probe": "REG-F002"},
    "F-007": {"title": "通常アプリ一括許可（allow=\"*\"）時の除外リストが、パスワード管理・認証・SMS・IME・暗号資産等を漏らす", "old_severity": "high", "capability": "privacy", "probe": "REG-F007"},
    "F-003": {"title": "NarrativeRecall の保護作品が容量上限を回避し、記憶が無制限に増える", "old_severity": "medium", "capability": "long_term_memory", "probe": "REG-F003"},
    "F-004": {"title": "PerceptionRules が『K.O.』『KNOCKOUT』を無条件に勝利と判定する", "old_severity": "medium", "capability": "visual_recognition", "probe": "REG-F004"},
    "F-005": {"title": "『BOSS DEFEATED』『ENEMY DEFEATED』が敗北と誤分類される", "old_severity": "medium", "capability": "visual_recognition", "probe": "REG-F005"},
    "F-010": {"title": "UncertaintyPolicy.fromPacket がルール由来ヒューリスティックパケットを OBSERVED 扱いし、確認済み記憶への保存を許可する", "old_severity": "medium", "capability": "privacy", "probe": "REG-F010"},
    "F-011": {"title": "MemoryArchive.search のフォールバック全走査が、salient候補がフィルタで除外された場合に実行されない", "old_severity": "medium", "capability": "long_term_memory", "probe": "REG-F011"},
    "F-018": {"title": "1文字の非数字漢字クエリ（例:『鍵』）が長期記憶検索でヒットしない", "old_severity": "medium", "capability": "long_term_memory", "probe": "REG-F018"},
    "F-006": {"title": "PerceptionRules の lowHealth / bossWarning が部分一致で誤発火する", "old_severity": "low", "capability": "visual_recognition", "probe": "REG-F006"},
    "F-015": {"title": "英語の勝敗語彙の穴:『YOU LOST』を検出せず、『LOSE YOURSELF』を敗北と誤検出", "old_severity": "low", "capability": "visual_recognition", "probe": "REG-F015"},
    "F-016": {"title": "日本語の否定形を無視:『クリアできなかった』を勝利、『負けなかった』を敗北と判定", "old_severity": "low", "capability": "visual_recognition", "probe": "REG-F016"},
    "F-017": {"title": "通常人格の PersonaLines に『応援していますの。』などお嬢様口調が1箇所残る", "old_severity": "low", "capability": "personality", "probe": "REG-F017"},
    "F-008": {"title": "ドキュメントの『53 animations』に対し一意なアニメーションIDは52件（sadが重複）", "old_severity": "info", "capability": "personality", "probe": "REG-F008"},
    "F-019": {"title": "参照指定された Android Phase 10 がリポジトリに存在しない", "old_severity": "info", "capability": "stability", "probe": "REG-F019"},
}
