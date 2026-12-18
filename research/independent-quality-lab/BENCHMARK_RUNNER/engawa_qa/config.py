"""Static configuration: version defaults, capabilities, evidence vocabulary, findings catalogue.

Naming note: scores from product code execution are *measured_jvm* (real product code on the
JVM with artificial inputs). They are NOT device measurements. Anything that is a proxy,
static scan, cost estimate, or unverified-device item is labelled separately.
"""
from __future__ import annotations

LAB_VERSION = "1.0.0"
RESULTS_SCHEMA = "engawa-quality-lab/results/1.0"
ARTIFICIAL_NOTICE = ("本評価の入力・シナリオ・記憶フィクスチャはすべて評価用に人工的に構成した架空データであり、"
                     "実在の作品・人物・利用者・アプリの記録ではない。Astra 封印評価データは使用していない。")

DEFAULT_REFS = {
    "old": {"ref": "origin/main", "label": "main (Phase 8以前の基盤)", "role": "old"},
    "mid": {"ref": "origin/feature/perception-integration", "label": "Phase 8 (feature/perception-integration)", "role": "mid"},
    "new": {"ref": "origin/feature/phase9-cognition", "label": "Phase 9 (feature/phase9-cognition)", "role": "new"},
}

# Primary capability list required by the brief (11 evaluation areas) + conversation quality.
CAPABILITIES = [
    ("visual_recognition", "視覚認識"),
    ("audio_recognition", "音声認識"),
    ("time_sync", "時間同期"),
    ("spontaneous_speech", "自発的発言"),
    ("long_term_memory", "長期記憶"),
    ("personality", "人格"),
    ("emotion", "感情"),
    ("nonverbal_reaction", "非言語反応"),
    ("api_usage", "API使用量"),
    ("privacy", "プライバシー"),
    ("stability", "アプリの安定性"),
    ("conversation_quality", "会話品質"),
]
CAP_LABELS = dict(CAPABILITIES)

EVIDENCE_LABELS = {
    "measured_jvm": "実測 (JVM上の製品コード実行・人工入力)",
    "measured_jvm+proxy_ground_truth": "実測+QA作成の正解ラベル(代理正解)",
    "measured_jvm+static_analysis": "実測+静的解析",
    "static_analysis": "静的解析 (ソース・Manifest)",
    "proxy": "代理評価 (固定候補へのルーブリック、実LLMなし)",
    "estimate": "推計 (価格表・仮想時間)",
    "measured_jvm_virtual_time": "実測 (JVM・仮想時間シミュレーション)",
    "proxy_db": "代理DB (デスクトップSQLite・同スキーマ)",
    "device_unverified": "未検証 (実機必須)",
}

UNVERIFIED_DEVICE_ITEMS = [
    ("実機発熱・温度制御", "実機 (Motorola edge 40 等) での連続稼働の発熱。仮想時間では測定不能。", "device_unverified"),
    ("電池消費", "画面取得・VAD/ASR/YAMNet・オーバーレイ描画を含む実電池消費。", "device_unverified"),
    ("描画負荷・FPS・メモリ(PSS)", "WebPマスコット/ベランダ描画のGPU負荷、フレーム時間、実プロセスのPSS/ネイティブメモリ。", "device_unverified"),
    ("実カメラ/動画の視覚認識精度", "商用ゲーム・実映像での ScreenChangeAnalyzer / VisualStats / ML Kit OCR の精度。合成グリッドのみ実測。", "device_unverified"),
    ("実音声のVAD/ASR精度", "Silero VAD/SenseVoice のネイティブ実行、実マイク・BGM混合時のCERや遅延。スクリプトProviderのみ実測。", "device_unverified"),
    ("実DeepSeek APIの品質・費用・レイテンシ", "有料API追加利用は禁止のため未実行。費用は価格表による推計、会話品質は代理評価。", "device_unverified"),
    ("実Android SQLiteの容量・起動時間", "同スキーマのデスクトップSQLiteによる代理計測のみ。Room/Android SQLiteの実測ではない。", "device_unverified"),
    ("Astra封印評価", "封印データへのアクセスは禁止のため未実施。Stage 3独立評価の封印結果も扱わない。", "device_unverified"),
    ("実機での権限取り消し・画面ロック・DRM音声", "PlaybackGate等の純Javaゲートは実測したが、OS/MediaProjectionの実挙動は未検証。", "device_unverified"),
    ("既存ユニットテスト/計装テストの再実行", "Gradle/Android SDK・エミュレータでの既存テスト再実行は本ランナーの対象外 (Java harnessで独立検証)。", "device_unverified"),
    ("Phase 10", "2026-12-19時点のリモートブランチ・全履歴・タグに Phase 10 は存在しない。評価不能。", "device_unverified"),
]

# ---------------------------------------------------------------------------
# Findings catalogue (discovered by this lab's probes; IDs are stable)
# ---------------------------------------------------------------------------
FINDINGS = {
    "F-001": {
        "title": "AudioEchoGuard のユーザー発話タイムアウトが常に真になり、発話状態が解除されない",
        "severity": "high",
        "capability": "audio_recognition",
        "file": "engawa/app/src/main/java/dev/muse/plus/AudioEchoGuard.java",
        "lines": "68-71 (および 48-52)",
        "summary": "`boolean userSpeaking = userActive && nowMs <= Math.max(userUntil, nowMs) && !echoLikely;` の "
                   "`nowMs <= Math.max(userUntil, nowMs)` は常に真。0.55以上で入った userActive は 0.32 以下に下がるまで"
                   "（または echoLikely になるまで）解除されず、900ms の保持時間が無視される。マイク不能時も userActive を"
                   "クリアしないため、復帰後に古い発話状態が残る。",
        "impact": "環境音や小さめの音声（p=0.33〜0.54）が長時間『利用者の発話中』と誤判定され、自発発言・割り込みガード・"
                  "声での応答が不必要に抑制され続ける。マイク権限の一時喪失後に誤った発話状態が復活し得る。",
        "fix_candidate": "`nowMs <= userUntil` に修正し、`!in.micAvailable()` の分岐と `reset()` で `userActive=false; userUntil=Long.MIN_VALUE` を"
                         "設定する。ヒステリシス試験（p=0.40が900ms継続→解除）を回帰テストに追加。",
        "reproduction": [
            "new AudioEchoGuard().observe(1000, Inputs(mic=true, route=UNKNOWN, micSpeechProb=0.80)) → USER_MIC",
            "同じインスタンスで observe(5000, MicSpeechProb=0.40) → 4秒経過しているのに userSpeaking=true のまま",
            "observe(60000, 0.40) でも true。micAvailable=false を挟んで復帰しても古い状態が残る",
        ],
        "evidence_type": "measured_jvm",
    },
    "F-002": {
        "title": "最新の記憶を削除して再起動すると、次の新規記憶追加が失敗する（tombstone ID衝突）",
        "severity": "high",
        "capability": "long_term_memory",
        "file": "engawa/app/src/main/java/dev/muse/plus/MemoryArchive.java",
        "lines": "108-124 (load), 162-168 (add)",
        "summary": "load() の nextId はアーカイブblob内の最大ID+1。最新IDの記憶を削除（または全削除）してflush・再読込すると"
                   "nextId が tombstone の最大ID以下に戻る。add() は `tombstones.contains(item.id())` で即 -1 を返し、"
                   "次のIDへスキップしない。全削除後は削除件数分の追加が連続で失敗する。",
        "impact": "ユーザーが最近追加した記憶や作品を削除した後にアプリを再起動すると、その回数だけ新規記憶の保存が黙って失敗する"
                  "（例: 3件削除→再起動後3回の追加が-1）。記憶が保存されたように見えて欠落する。",
        "fix_candidate": "load() で `nextId = Math.max(nextId, maxTombstoneId + 1)` とし、add() のID採番を"
                         "`do { id = nextId++; } while (tombstones.contains(id));` にする。delete直後・再読込後の連続addを回帰テスト化。",
        "reproduction": [
            "MemStoreに id=1..3 を add → delete(最新id) または deleteWork → flush()",
            "new MemoryArchive(store) で再読込 → add(new item) が -1 を返す",
            "専用probe memory.archive_deletion の『adding a new memory after delete+reload succeeds on first try』が再現",
        ],
        "evidence_type": "measured_jvm",
    },
    "F-003": {
        "title": "NarrativeRecall の保護作品が容量上限を回避し、記憶が無制限に増える",
        "severity": "medium",
        "capability": "long_term_memory",
        "file": "engawa/app/src/main/java/dev/muse/plus/NarrativeRecall.java",
        "lines": "67-75 (evict), 48-53",
        "summary": "evict() は protectedWork に属する項目を削除候補から除外する。全項目が保護作品に属する場合、order が空になり"
                   "1件も削除されないため、capacity を超えて増え続ける（capacity=100で130件投入→130件残存）。",
        "impact": "1作品を長時間・大量に視聴し続けると recalls のインデックスと JVM ヒープが上限なく増加する。"
                  "低RAM端末でのOOM/GC悪化リスク。",
        "fix_candidate": "保護作品にも上限（例: capacityの50%または絶対上限）を設け、保護内で重要度・新しさが低い項目を削除する。"
                         "『全項目保護でも size<=capacity』をテストに追加。",
        "reproduction": ["NarrativeRecall r; r.capacity(100); r.protect(\"workP\"); 130件 put(...) → r.size()==130 (>100)"],
        "evidence_type": "measured_jvm",
    },
    "F-004": {
        "title": "PerceptionRules が『K.O.』『KNOCKOUT』を無条件に勝利と判定する",
        "severity": "medium",
        "capability": "visual_recognition",
        "file": "engawa/app/src/main/java/dev/muse/plus/PerceptionRules.java",
        "lines": "20-23, 56-64",
        "summary": "winMarker() は `K.O.` を含むだけで true。格闘ゲーム等で自分がK.O.された敗北画面でも WIN と分類され、"
                   "語彙的にも KNOCKOUT を WIN_STRONG に置いている。",
        "impact": "敗北場面で勝利イベント・喜び推定・勝利リアクションが発火し、後続の予想/記憶/感情にも誤りが波及する。",
        "fix_candidate": "単独の K.O./KNOCKOUT は ambiguous として NONE 扱いにし、WINNER/YOU WIN/VICTORY 等の明示と共起した場合のみ WIN。"
                         "敗北側の明示（YOU LOSE/DEFEATED）を優先。",
        "reproduction": ["PerceptionRules.outcome(\"K.O.\") == Outcome.WIN (期待: NONE)"],
        "evidence_type": "measured_jvm+proxy_ground_truth",
    },
    "F-005": {
        "title": "『BOSS DEFEATED』『ENEMY DEFEATED』が敗北と誤分類される",
        "severity": "medium",
        "capability": "visual_recognition",
        "file": "engawa/app/src/main/java/dev/muse/plus/PerceptionRules.java",
        "lines": "24-26, 66-73",
        "summary": "LOSS_STRONG の `DEFEATED` が部分一致するため、ゲームで一般的な勝利バナー『BOSS DEFEATED』が LOSS になる。",
        "impact": "ボス撃破の祝福場面で敗北感情・敗北リアクションが選ばれ、視聴体験と記憶が逆転する。",
        "fix_candidate": "`DEFEATED` は `YOU ARE DEFEATED`/`DEFEATED BY` 等の主語付きのみ LOSS とし、`BOSS/ENEMY ... DEFEATED` は WIN。"
                         "または DEFEATED を曖昧語にして WIN マーカー優先。",
        "reproduction": ["PerceptionRules.outcome(\"BOSS DEFEATED\") == Outcome.LOSS (期待: WIN)"],
        "evidence_type": "measured_jvm+proxy_ground_truth",
    },
    "F-006": {
        "title": "PerceptionRules の lowHealth / bossWarning が部分一致で誤発火する",
        "severity": "low",
        "capability": "visual_recognition",
        "file": "engawa/app/src/main/java/dev/muse/plus/PerceptionRules.java",
        "lines": "110-123",
        "summary": "lowHealth は `CRITICAL` 単体で真（『CRITICAL HIT!』『CRITICAL SUCCESS』も該当）。bossWarning は `WARNING` 単体・"
                   "`BOSS` 部分一致で真（『WARNING: SAVE FAILED』『EMBOSSED PAPER』も該当）。",
        "impact": "戦闘中の会心の一撃や一般的な警告、無関係な英単語で HP危険/ボス出現イベントが立ち、重要イベントとして API に送られる。",
        "fix_candidate": "語境界と条件付きパターンに変更（`CRITICAL` は HP/HEALTH と共起、`WARNING` は `WARNING:BOSS` 等、`BOSS` は独立語）。",
        "reproduction": ["PerceptionRules.lowHealth(\"CRITICAL HIT!\") == true", "PerceptionRules.bossWarning(\"EMBOSSED PAPER\") == true"],
        "evidence_type": "measured_jvm+proxy_ground_truth",
    },
    "F-007": {
        "title": "通常アプリ一括許可（allow=\"*\"）時の除外リストが、パスワード管理・認証・SMS・IME・暗号資産等を漏らす",
        "severity": "high",
        "capability": "privacy",
        "file": "engawa/app/src/main/java/dev/muse/plus/Rules.java",
        "lines": "28-35",
        "summary": "Store.permitted() は ordinaryApps フラグ有効時に allow=\"*\" を渡す。このとき名前の部分一致デニーリストに"
                   "該当しないアプリはすべて許可される。Dashlane/LastPass/SamsungPass 等のパスワード管理、Authy等の2FA、"
                   "SMS(OTP受信)、IME(全キー入力を観測可能)、暗号資産取引所、証券、決済系スーパーアプリが許可されることを確認。",
        "impact": "『通常アプリは全部OK』設定のユーザーがパスワード管理アプリや認証アプリ、SMSを開くと画面テキストが観測・"
                  "文脈化され、クラウド共有設定時には送信され得る。プライバシー影響が大きい。",
        "fix_candidate": "allow=\"*\" でもカテゴリ別デニーリストを大幅拡充（password manager/2FA/SMS/email/IME/金融/暗号資産/政府ID/"
                         "ブラウザのシークレット等）。IME・SMS・メールは既定除外、金融系は明示許可制。Android の"
                         "InputMethodManager/DetectionMode や accessibility の sensitive 判定も併用。",
        "reproduction": ["Rules.permittedPackage(\"com.dashlane\",\"*\",\"\") == true",
                         "Rules.permittedPackage(\"com.google.android.inputmethod.latin\",\"*\",\"\") == true",
                         "他 9 パターンは probe rules.permitted_wildcard を参照"],
        "evidence_type": "measured_jvm",
    },
    "F-008": {
        "title": "ドキュメントの『53 animations』に対し、一意なアニメーションIDは52件（sadが重複）",
        "severity": "info",
        "capability": "personality",
        "file": "engawa/app/src/main/java/dev/muse/plus/AutonomyPersona.java",
        "lines": "32-45",
        "summary": "BASE_ANIMATIONS 16件 + EXPANSION_ANIMATIONS 37件 = 53エントリだが、『sad』が両方に含まれ、Setベースの"
                   "ALL_ANIMATIONS は52件。『53 existing action definitions』という記述と一意ID数が一致しない。",
        "impact": "製品動作への実害は小さいが、『53動作』を前提にした検証・ドキュメント・素材対応表が1件ずれる。",
        "fix_candidate": "ドキュメントを『53エントリ（一意52）』に直すか、重複を整理して一意53にする。`ALL_ANIMATIONS.size()` をテストで固定。",
        "reproduction": ["AutonomyPersona.ALL_ANIMATIONS.size() == 52 (ドキュメント主張 53)"],
        "evidence_type": "measured_jvm",
    },
    "F-010": {
        "title": "UncertaintyPolicy.fromPacket がルール由来ヒューリスティックパケットを OBSERVED 扱いし、確認済み記憶への保存を許可する",
        "severity": "medium",
        "capability": "privacy",
        "file": "engawa/app/src/main/java/dev/muse/plus/UncertaintyPolicy.java",
        "lines": "72-83",
        "summary": "fromPacket() は packet.confidence() >= .35 なら Truth.OBSERVED とする。packet の confidence は OCR有無・差分bit・"
                   "YAMNet件数等から計算される端末内ヒューリスティック値で、Observed Facts も eventType（勝利判定等）も含む。"
                   "結果として mayStoreAsConfirmed が true になる。",
        "impact": "『推測を確定記憶にしない』という設計方針に反し、端末ルールの推定イベント（例: OCRからの勝利判定）が"
                  "確認済み長期記憶として保存され得る。誤OCR時の誤記憶が固定化するリスク。",
        "fix_candidate": "truth を observedFacts の有無とセンサ可用性から決定し、eventType/感情推定は常に INFERRED 扱い。"
                         "allowConfirmedMemory はユーザー確認済みまたは直接観測事実のみに限定する。",
        "reproduction": ["samplePacket(\"STAGE CLEAR\", ...) を作成 → UncertaintyPolicy.fromPacket(p, true, true, false).truth()==OBSERVED",
                         "mayStoreAsConfirmed(...) == true"],
        "evidence_type": "measured_jvm",
    },
    "F-011": {
        "title": "MemoryArchive.search のフォールバック全走査が、salient候補がフィルタで除外された場合に実行されない",
        "severity": "medium",
        "capability": "long_term_memory",
        "file": "engawa/app/src/main/java/dev/muse/plus/MemoryArchive.java",
        "lines": "289-300",
        "summary": "fallbackScan は `salient.candidates(...)` が空のときだけ true。候補が他作品の数値/カタカナ等から得られても work/person "
                   "フィルタで全て除外された場合、再水和されず、依頼された作品の非アクティブ記憶（salientトークンを含まない本文）が"
                   "検索結果に出ない。",
        "impact": "作品フィルタ付きの想起で、アーカイブ済みの該当記憶が漏れる（salient候補が別作品にあるだけで想起失敗）。",
        "fix_candidate": "フィルタ適用後の有効候補数（hydrated可能数）で fallback を判定する。あるいは候補列挙時にフィルタを渡す。",
        "reproduction": ["別作品に『千年前』の記憶、対象作品にアーカイブ済み『海辺で手紙を読んだ』記憶を用意",
                         "search(\"千年前 海辺 手紙\", Filter(work=\"風待ちの図書室\")) → 空 (期待: 対象作品の記憶)"],
        "evidence_type": "measured_jvm",
    },
    "F-015": {
        "title": "英語の勝敗語彙の穴: 『YOU LOST』を検出せず、『LOSE YOURSELF』を敗北と誤検出",
        "severity": "low",
        "capability": "visual_recognition",
        "file": "engawa/app/src/main/java/dev/muse/plus/PerceptionRules.java",
        "lines": "24-26, 66-73, 89-100",
        "summary": "LOSS_STRONG に LOST/YOU LOST が無く outcome(\"YOU LOST\") は NONE。短語 LOSE は単語トークン一致のため、"
                   "字幕等の『LOSE YOURSELF』も LOSS になる。",
        "impact": "英語UIの敗北画面を見逃す／英語字幕で誤って敗北イベントを立てる。",
        "fix_candidate": "`LOST`/`YOU LOST`/`LOSES` を追加し、短語 LOSE は行全体が結果語のときのみ採用。",
        "reproduction": ["PerceptionRules.outcome(\"YOU LOST\") == NONE", "PerceptionRules.outcome(\"LOSE YOURSELF\") == LOSS"],
        "evidence_type": "measured_jvm+proxy_ground_truth",
    },
    "F-016": {
        "title": "日本語の否定形を無視: 『クリアできなかった』を勝利、『負けなかった』を敗北と判定",
        "severity": "low",
        "capability": "visual_recognition",
        "file": "engawa/app/src/main/java/dev/muse/plus/PerceptionRules.java",
        "lines": "20-26, 56-73",
        "summary": "日本語マーカーは部分一致のみで、直後の否定（なかった/ない/ず）を見ない。",
        "impact": "日本語画面・字幕で否定文が勝敗と逆に解釈され、感情・反応・記憶が誤る。",
        "fix_candidate": "マーカー直後の否定接尾辞を検出して NONE/ambiguous 扱いにする。",
        "reproduction": ["PerceptionRules.outcome(\"クリアできなかった\") == WIN", "PerceptionRules.outcome(\"負けなかった\") == LOSS"],
        "evidence_type": "measured_jvm+proxy_ground_truth",
    },
    "F-017": {
        "title": "通常人格の PersonaLines に『応援していますの。』などお嬢様口調が1箇所残る",
        "severity": "low",
        "capability": "personality",
        "file": "engawa/app/src/main/java/dev/muse/plus/PersonaLines.java",
        "lines": "18-21, 158-161",
        "summary": "plain() は『ですの』を『です』に置換するが『ますの』は未処理。praise_comply の文面が『応援していますの。』のまま通常人格に漏れる。",
        "impact": "カスタム人格で口調の一貫性が崩れる（小さな違和感）。",
        "fix_candidate": "plain() に『ますの』→『ます』、『ましたの』→『ました』等を追加、または正規表現で丁寧語語尾を統一。全 kinds×variants のリーク検査をテスト化。",
        "reproduction": ["new PersonaLines(neutralProfile).nudge(Nudge(\"praise_comply\", 2, STUDY, 45, \"アキラ\"), 1) に『ますの』が含まれる"],
        "evidence_type": "measured_jvm",
    },
    "F-018": {
        "title": "1文字の非数字漢字クエリ（例: 『鍵』）が長期記憶検索でヒットしない",
        "severity": "medium",
        "capability": "long_term_memory",
        "file": "engawa/app/src/main/java/dev/muse/plus/MemoryIndex.java / MemoryArchive.java",
        "lines": "MemoryIndex 51-58 (bigram), MemoryArchive 289-341",
        "summary": "MemoryIndex は2文字以上のCJK連続をバイグラムのみで索引化するため、本文中の『鍵』は『の鍵』『鍵を』としてのみ存在する。"
                   "1文字クエリ『鍵』のターム『鍵』はポスティングに無く、salient index も数字/カタカナ/ASCII以外は扱わないため、"
                   "アクティブ記憶に『鍵』が含まれていても search(\"鍵\") は空になる。",
        "impact": "日本語でよくある1漢字語（鍵・剣・雨・星・影 等）の想起が失敗し、記憶があるのに『知らない』応答につながる。",
        "fix_candidate": "CJK run の1文字タームも索引化（unigram）するか、1文字クエリ時は LIKE/部分一致フォールバックを併用する。",
        "reproduction": ["MemoryArchive に『ミナは星灯りの鍵を3人で守っていた』を active で add",
                         "search(\"鍵\", Filter.all(now), 5) → 空（search(\"鍵を\") はヒット）"],
        "evidence_type": "measured_jvm",
    },
    "F-019": {
        "title": "タスクで参照指定された Android Phase 10 がリポジトリに存在しない",
        "severity": "info",
        "capability": "stability",
        "file": "(repository refs)",
        "lines": "-",
        "summary": "2026-12-19 時点で origin の全ブランチ (58件)・タグ・git log --all を確認したが、Phase 10 に相当するブランチ/コミットは無い。"
                   "最新の Android 開発系統は feature/phase9-cognition (fcdd2f5c5ee8c37a7d07a6a17a95bf2f69d8ea7e)。",
        "impact": "『Phase 9 と Phase 10 の比較』は実施できない。本評価は main (旧)・Phase 8 (中間)・Phase 9 (最新) を比較した。",
        "fix_candidate": "Phase 10 のブランチ/コミットを公開するか、評価対象の ref を明示する。ランナーは --old-ref/--mid-ref/--new-ref で任意の ref を指定可能。",
        "reproduction": ["git ls-remote --heads origin | Select-String -Pattern 'phase10|phase-10' → 0件",
                         "git log --all --grep='Phase 10' -i → 0件"],
        "evidence_type": "static_analysis",
    },
}

FINDING_IDS = list(FINDINGS.keys())

# Evidence categories that count as "measured on the JVM" for capability scoring
MEASURED = {"measured_jvm", "measured_jvm+proxy_ground_truth", "measured_jvm+static_analysis", "measured_jvm_virtual_time", "static_analysis"}
