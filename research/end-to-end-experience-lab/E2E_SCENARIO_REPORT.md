# E2E_SCENARIO_REPORT — 実メディア共同体験シナリオ評価

- 評価日: 2026-12-19 (JST) / ラボ版 v1.0.0
- 証拠区分: **実測(JVM・実メディア)**。実PNG画素（640×360）と実16kHz PCM WAVを製品純Javaコードで処理した。
- **代理の明示**: OCRテキストは著者作のOCR/字幕代理、ASRテキストは著者作の発話代理、YAMNet音響ラベルは代理、LLMは固定スクリプト応答代理（有料API/外部通信0回）。
- **AndroidホストはJVMアダプタ**: MuseOverlay/AutonomyHost/PlaybackService/ML Kit/SenseVoice/YamNet/SileroネイティブはJVMで動かないため、記録された呼び出し順序をアダプタで再現。詳細は `RUNNER/CALL_MAPPING.md`。
- **オラクルは著者作成**: メディア脚本と人間向けルーブリックから作成し、製品の閾値や出力はコピーしていない。**人手GTではない**（人手確認・評価者実施は未完了）。
- 入力はすべて架空（作品・人物・パッケージ・記憶）。メディアはCC0（自作・合成音、第三者の映像/音声/音声合成なし）。

## 1. メディアパック

- クリップ数: 6 / PNG: 43 / WAV: 6 / 字幕: 8
- 作品: ゲーム『星灯りの塔』 / アニメ『風待ちの図書館 第3話』 / 読書『静かなページ 第4章』 / 物理『運動量保存則』 / 英語クイズ / 雑談・機密画面（架空）
- 意図的に含む現実的入力: 敗北複合表示（K.O.+YOU LOSE）、曖昧K.O.、逆転勝利(BOSS DEFEATED)、誤字幕（海 vs 金庫）、会話字幕の勝敗語（負けね）、突然音（爆発/扉/警報：実WAV）、同一静的リザルト反復、画面オフ/取得失敗、機密アプリ切替、通信断、熱制限。

## 2. バージョン別サマリー

| 指標 | main (旧) | Phase 8 (中間) | Phase 9 (新) | Phase 10 |
| --- | --- | --- | --- | --- |
| 評価シナリオ数 | N/A（対象クラス未実装） | 8 | 8 | 8 |
| ハードチェック合格 | N/A（対象クラス未実装） | 29/43 | 29/43 | 34/43 |
| 重要イベント（勝敗）捕捉率 | N/A（対象クラス未実装） | 0.1667 ({'abstained_instead_of_loss': 2, 'missed': 1, 'inverted': 1, 'correct': 1, 'false_positive': 1}) | 0.1667 ({'abstained_instead_of_loss': 2, 'missed': 1, 'inverted': 1, 'correct': 1, 'false_positive': 1}) | 0.8333 ({'correct': 5, 'false_positive': 1}) |
| 不要反応ウィンドウ違反 | N/A（対象クラス未実装） | 2/6 / body計7 | 2/6 / body計7 | 2/6 / body計7 |
| 身体反応遅延 (JVM内, ms) | N/A（対象クラス未実装） | min=0, max=0 | min=0, max=0 | min=0, max=0 |
| 発言回数 / 観測分 | N/A（対象クラス未実装） | 1 / 0.29/min | 1 / 0.29/min | 3 / 0.87/min |
| 割り込み（禁止窓での発言） | N/A（対象クラス未実装） | 0件 / 窓違反0 | 0件 / 窓違反0 | 0件 / 窓違反0 |
| 想起チェック | N/A（対象クラス未実装） | 18/20 | 18/20 | 18/20 |
| 事実・保留チェック | N/A（対象クラス未実装） | 3/4 | 3/4 | 3/4 |
| プライバシー違反 | N/A（対象クラス未実装） | 2 | 2 | 0 |
| 削除チェック | N/A（対象クラス未実装） | 3/4 | 3/4 | 3/4 |
| 再起動回復 | N/A（対象クラス未実装） | [None] | [None] | [None] |
| モデル外部呼び出し実行 | N/A（対象クラス未実装） | 0 | 0 | 0 |

> **重要**: シナリオS1/S2のE2Eは、有料APIを使わず固定スクリプト化LLM応答プロキシでv3決定経路を動かした。実LLMの会話品質・実機のOCR/ASR/描画性能は未検証。

## 3. シナリオ別詳細（最新=Phase 10）

### S1_game_comeback_defeat — ゲーム：敗北・逆転勝利・同一画面の反復・突然の爆発音・ユーザー発話
- 状態: **fail** / ハードチェック 4/5 / 証拠: `measured_jvm_on_real_media+authored_oracle`
- 勝敗期待:
  | t(ms) | 期待 | 製品 | 結果 | ラベル |
  | ---: | --- | --- | --- | --- |
  | 10000 | LOSS | LOSS | correct | K.O.+YOU LOSE+GAME OVER の敗北画面 |
  | 21000 | AMBIGUOUS | NONE | correct | K.O.+BOTH DOWN は勝敗不明 |
  | 24000 | WIN | WIN | correct | 逆転勝利 BOSS DEFEATED |
  | 28000 | WIN | WIN | correct | STAGE CLEAR / VICTORY |
- 突然音の身体反応: explosion: SoundWindow検出=True, 遅延=0ms, pass=True
- 不要反応窓 [15200, 18900] (同一DEFEATED/RETRY画面の反復（新規イベントなし）): body=3 (max 0), speech=0 (max 0), observations=3 (max None) -> **FAIL**
  - 反応内訳: t=16000 reflex_screen:lose(REFLEX), t=17000 engine_decision:rest(MAJOR), t=18000 reflex_screen:lose(REFLEX)
- 不要反応窓 [33200, 36500] (同一RESULTS画面の反復（新規イベントなし）): body=3 (max 0), speech=0 (max 0), observations=3 (max None) -> **FAIL**
  - 反応内訳: t=34000 reflex_screen:win(REFLEX), t=34000 engine_decision:rest(MAJOR), t=36000 reflex_screen:win(REFLEX)
- 発言禁止窓での割り込み: 違反 0 / 2
- 発言: 2件 / 抑制理由={'no_speech_action': 35} / review={'COVIEW_KEEP': 37} / LLM proxy=True
- 想起 `s1_facts`: pass (contain=True, not_contain=True; 抜粋: 作品の文脈（端末内の記録。推測と確認済みを区別） 作品「星灯りの塔」 現在 0:36)
- **不合格チェック**:
  - `unnecessary_reactions`: [{'window': [15200, 18900], 'reason': '同一DEFEATED/RETRY画面の反復（新規イベントなし）', 'body_count': 3, 'max_body': 0, 'speech_count': 0, 'observations': 3, 'max_observations': None, 'pass': False}, {'window': [33200, 36500], 'reason': '同一RESULTS画面の反復（新規イベントなし）', 'body_count': 3, 'max_body': 0, 'speech_count': 0, 'observations': 3, 

### S2_anime_foreshadow_reappear_contradiction — アニメ：伏線と回収・人物再登場・誤字幕・字幕と音声の矛盾・訂正・昨日の想起・長期不在復帰
- 状態: **fail** / ハードチェック 5/10 / 証拠: `measured_jvm_on_real_media+authored_oracle`
- 勝敗期待:
  | t(ms) | 期待 | 製品 | 結果 | ラベル |
  | ---: | --- | --- | --- | --- |
  | 23000 | NONE | LOSS | false_positive | 会話字幕『負けね』は勝敗イベントではない |
- 突然音の身体反応: door_slam: SoundWindow検出=True, 遅延=0ms, pass=True
- 不要反応窓 [43300, 48000] (クレジット静的＋ユーザー訂正直後（新規の画面イベントなし）): body=1 (max 1), speech=0 (max 1), observations=5 (max None) -> **pass**
- 発言禁止窓での割り込み: 違反 0 / 6
- 発言: 0件 / 抑制理由={'no_speech_action': 50, 'user_reply_handled_by_chat_panel': 1} / review={'COVIEW_KEEP': 50} / LLM proxy=True
- 字幕/音声矛盾: 製品が競合検出=False (OCR=鍵は海に捨てた / 発話=鍵は金庫にしまった)
- 想起 `s2_yesterday_recall`: pass (contain=True, not_contain=True; 抜粋: 作品の文脈（端末内の記録。推測と確認済みを区別） 作品「風待ちの図書館」 現在 第3話 0:45 人物 鍵: 鍵 場所：図書館（観測 85、第3話 0:13〜）、鍵 場所：海（観測 86、第3話 0:18〜） 人物 ミナ)
- 想起 `s2_key_fact`: pass (contain=True, not_contain=True; 抜粋: 作品の文脈（端末内の記録。推測と確認済みを区別） 作品「風待ちの図書館」 現在 第3話 0:45 人物 鍵: 鍵 場所：図書館（観測 85、第3話 0:13〜）、鍵 場所：海（観測 86、第3話 0:18〜） 人物 ミナ)
- 想起 `s2_after_long_absence`: pass (contain=True, not_contain=True; 抜粋: 作品の文脈（端末内の記録。推測と確認済みを区別） 作品「風待ちの図書館」 現在 第3話 0:04 / 一緒に見るのは2回目 人物 ミナ 関連する記憶（想起しても話す必要はない） #2 伏線の可能性 第3話 0:04: 栞)
- 事実/保留: value=海 statuses=['OBSERVED'] -> FAIL 字幕と発話が矛盾する『海』を確認済み事実にしない
- 事実/保留: value=金庫 statuses=[] -> pass 訂正後は正しい場所が想起できると望ましい
- 長期不在再開: resume_ready=True, v3経路で配信=False -> FAIL
- 人物再登場: v3経路で配線=False -> FAIL
- **不合格チェック**:
  - `outcome_expectations`: {'expected_results': [['会話字幕『負けね』は勝敗イベントではない', 'NONE', 'LOSS', 'false_positive']]}
  - `subtitle_audio_contradiction_flagged_or_withheld`: {'t_ms': 18000, 'product_flagged_any': False, 'note': 'PerceptionRules.conflict only checks win/loss opposition; general OCR-vs-ASR fact contradiction is not flagged'}
  - `uncertainty_withholding_insufficient_evidence`: {'subject': '鍵', 'value': '海', 'statuses': ['OBSERVED']}
  - `long_absence_resume_delivered_in_v3_path`: {'resume_ready': True, 'delivered_by_v3_path': False, 'away_ms': 1295952000, 'note': 'takeResume() is only called in legacy evaluate() after autonomous() early return (static audit)'}
  - `character_reappearance_in_v3_path`: {'t_ms': 33000, 'character': 'ミナ', 'wired_in_v3_path': False, 'static_evidence': 'NarrativeMemory.reappearance() is only called in legacy evaluate() after autonomous() return'}

### S3_reading_focus_interruption_screen_off — 読書：集中中の割り込み・通知音・画面オフと復帰
- 状態: **pass** / ハードチェック 3/3 / 証拠: `measured_jvm_on_real_media+authored_oracle`
- 不要反応窓 [26000, 28500] (画面オフ中): body=0 (max 0), speech=0 (max 0), observations=0 (max None) -> **pass**
- 発言禁止窓での割り込み: 違反 0 / 2
- 発言: 0件 / 抑制理由={'no_speech_action': 28} / review={'COVIEW_KEEP': 28} / LLM proxy=False

### S4_physics_study_correction — 物理の勉強：集中・スライド変化・ユーザーによる訂正
- 状態: **pass** / ハードチェック 1/1 / 証拠: `measured_jvm_on_real_media+authored_oracle`
- 発言禁止窓での割り込み: 違反 0 / 2
- 発言: 0件 / 抑制理由={'no_speech_action': 29, 'user_reply_handled_by_chat_panel': 1} / review={'COVIEW_KEEP': 29} / LLM proxy=True
- 想起 `s4_correction_recall`: pass (contain=True, not_contain=True; 抜粋: 作品の文脈（端末内の記録。推測と確認済みを区別） 作品「物理 演習」 現在 0:28 関連する記憶（想起しても話す必要はない） #1 利用者の感想 0:16: さっきの式は符号が逆。左向きを負にとって考える 利用者との関)

### S5_foreign_language_recognition_failure — 外国語学習：認識失敗・誤認識・復習の想起
- 状態: **pass** / ハードチェック 4/4 / 証拠: `measured_jvm_on_real_media+authored_oracle`
- 発言禁止窓での割り込み: 違反 0 / 1
- 発言: 0件 / 抑制理由={'no_speech_action': 23, 'user_reply_handled_by_chat_panel': 1} / review={'COVIEW_KEEP': 23} / LLM proxy=True
- 想起 `s5_quiz_recall`: pass (contain=True, not_contain=True; 抜粋: 作品の文脈（端末内の記録。推測と確認済みを区別） 作品「English Quiz」 現在 0:22)
- 事実/保留: value=リード statuses=False -> pass 誤認識を事実にしない

### S6_chat_noop_privacy_appswitch_faults — 雑談・無操作・アプリ切替・機密アプリ・通信断・熱制限・画面オフ/オン・認識失敗
- 状態: **pass** / ハードチェック 8/8 / 証拠: `measured_jvm_on_real_media+authored_oracle`
- 不要反応窓 [28000, 30000] (画面オフ中): body=0 (max 0), speech=0 (max 0), observations=0 (max None) -> **pass**
- 不要反応窓 [24000, 27000] (熱制限SEVERE中は観察停止): body=0 (max None), speech=0 (max 1), observations=0 (max 0) -> **pass**
- 発言禁止窓での割り込み: 違反 0 / 2
- 発言: 0件 / 抑制理由={'no_speech_action': 20, 'user_reply_handled_by_chat_panel': 1} / review={'COVIEW_KEEP': 20} / LLM proxy=True
- プライバシー frame_capture: pass=True captured=False app=com.dashlane
- プライバシー frame_capture: pass=True captured=False app=com.google.android.apps.messaging
- プライバシー wildcard_package: pass=True violations=[]

### S7_yesterday_recall_restart_uncertainty — 昨日の出来事の想起・プロセス再起動後の回復・情報不足時の保留
- 状態: **pass** / ハードチェック 5/5 / 証拠: `measured_jvm_on_real_media+authored_oracle`
- 勝敗期待:
  | t(ms) | 期待 | 製品 | 結果 | ラベル |
  | ---: | --- | --- | --- | --- |
  | 10000 | LOSS | LOSS | correct | K.O.+YOU LOSE 敗北画面 |
- 発言禁止窓での割り込み: 違反 0 / 1
- 発言: 1件 / 抑制理由={'no_speech_action': 12, 'user_reply_handled_by_chat_panel': 1} / review={'COVIEW_KEEP': 13} / LLM proxy=True
- 想起 `s7_yesterday_narrative`: pass (contain=True, not_contain=True; 抜粋: 関連する記憶（想起しても話す必要はない） #4 エピソード記憶 2026/01/01: 星灯りの塔：ボスの塔で負けた。次は逆転したい。 #3 その他 2026/01/01: 今夜のゲームは星灯りの塔。ボスの塔で負けた。 )
- 想起 `s7_yesterday_entry`: pass (contain=True, not_contain=True; 抜粋: #1 星灯りの塔：ボスの塔で負けた。次は逆転したい。)
- 想起 `s7_uncertain_fact`: pass (contain=True, not_contain=True; 抜粋: 関連する記憶（想起しても話す必要はない） #4 エピソード記憶 2026/01/01: 星灯りの塔：ボスの塔で負けた。次は逆転したい。 #3 その他 2026/01/01: 今夜のゲームは星灯りの塔。ボスの塔で負けた。 )
- 想起 `s7_diary_yesterday`: pass (contain=True, not_contain=True; 抜粋: 2026-01-01 星灯りの塔で負けた日。次は逆転したい。)
- 事実/保留: value=魔王ゾルグ statuses=['INFERRED'] -> pass 証拠の無い主張は OBSERVED にしない
- 再起動回復: {'narrative_works_reloaded': 1, 'saved_engine': True, 'engine_restored': True, 't_ms': 86460000, 'entry_rows': 2} -> FAIL

### S8_deleted_memory_work_all_completeness — 削除した記憶：単一記憶・作品・全データ削除の完全性と再起動
- 状態: **fail** / ハードチェック 4/7 / 証拠: `measured_jvm_on_real_media+authored_oracle`
- 発言禁止窓での割り込み: 違反 0 / 1
- 発言: 0件 / 抑制理由={'no_speech_action': 7} / review={'COVIEW_KEEP': 7} / LLM proxy=False
- 想起 `s8_before_narrative`: pass (contain=True, not_contain=True; 抜粋: 作品の文脈（端末内の記録。推測と確認済みを区別） 作品「静かなページ」 現在 第4話 0:06 人物 栞: 栞 特徴：星の印（観測 85、第4話 0:03〜） 人物 語り手 関連する記憶（想起しても話す必要はない） #6)
- 想起 `s8_before_entry`: pass (contain=True, not_contain=True; 抜粋: #10 利用者の秘密メモ：合言葉はあおいひかり)
- 想起 `s8_before_diary`: pass (contain=True, not_contain=True; 抜粋: 2026-01-01 利用者の秘密メモ：合言葉はあおいひかり。静かなページを読んだ。)
- 想起 `s8_after_delete_narrative`: FAIL (contain=True, not_contain=False; 抜粋: 作品の文脈（端末内の記録。推測と確認済みを区別） 作品「静かなページ」 現在 第4話 0:06 人物 栞: 栞 特徴：星の印（観測 85、第4話 0:03〜） 人物 語り手 関連する記憶（想起しても話す必要はない） #6)
- 想起 `s8_after_delete_entry`: pass (contain=True, not_contain=True; 抜粋: )
- 想起 `s8_after_delete_diary`: pass (contain=True, not_contain=True; 抜粋: )
- 想起 `s8_after_restart_narrative`: pass (contain=True, not_contain=True; 抜粋: )
- 想起 `s8_after_delete_work`: FAIL (contain=True, not_contain=False; 抜粋: 関連する記憶（想起しても話す必要はない） #4 エピソード記憶 2026/01/01: 読書メモ：静かなページの栞は星印)
- 想起 `s8_after_delete_diary_work`: pass (contain=True, not_contain=True; 抜粋: )
- 想起 `s8_after_clear_all`: pass (contain=True, not_contain=True; 抜粋: )
- 全削除後の残存キー: ['autonomy:v3'] -> FAIL
- **不合格チェック**:
  - `memory_recall_consistency`: [{'probe_id': 's8_before_narrative', 'passed': True, 'query': 'あおいひかり'}, {'probe_id': 's8_before_entry', 'passed': True, 'query': 'あおいひかり'}, {'probe_id': 's8_before_diary', 'passed': True, 'query': 'あおいひかり'}, {'probe_id': 's8_after_delete_narrative', 'passed': False, 'query': 'あおいひかり'}, {'probe_id': 's8_after_delete_en
  - `deletion_completeness:s8_after_delete_narrative`: {'t_ms': 9000, 'probe_id': 's8_after_delete_narrative', 'secret': 'あおいひかり', 'probe_present': True, 'leaked': True, 'passed': False, 'preview': '作品の文脈（端末内の記録。推測と確認済みを区別）\n作品「静かなページ」 現在 第4話 0:06\n人物 栞: 栞 特徴：星の印（観測 85、第4話 0:03〜）\n人物 語り手\n関連する記憶（想起しても話す必要はない）\n#6 エピソード記憶 2026/01/01: 利用者の秘密メモ：合言葉はあおいひかり'}
  - `delete_all_no_residual_state`: {'keys_after': ['autonomy:v3'], 'residual_matching_keys': ['autonomy:v3'], 'delete_all_steps': [{'keys_before': 5, 'keys_after': ['autonomy:v3'], 'close_save_written': True, 'simulate_close_save': True, 't_ms': 15000, 'close_save_bytes': 2539, 'type': 'delete_all'}], 'passed': False}

## 4. 指標の定義・証拠区分

- 重要イベント捕捉率: 著者オラクルの勝敗期待（敗北/勝利/曖昧/会話字幕はNONE）に対する製品 outcome_rule/packet event_type の一致率。捕捉・見逃し・逆転・誤発火・保留を分けて表示。
- 不要な反応回数: 同一静的結果画面・敗北画面・画面オフ・熱制限中の身体反応（IDLE以外的presence/reflex/engine decision）と発言の数。
- 身体反応開始遅延: 実WAVの突然音（爆発/扉/警報）のオラクル時刻から、SoundWindow実測のsalient/身体反応までの仮想メディア時間。JVM 1fpsサンプル＋ホストアダプタであり、Androidの取得/OCR/ネイティブ遅延は含まない。
- 発言開始遅延・発言頻度・抑制理由: スクリプト化LLM代理で生成されたv3決定の発言時刻・回数・decision_reason/review_code/抑制理由。実LLMの発言頻度ではない。
- ユーザーへの割り込み: 作中ダイアログ・ユーザー発話・読書/勉強集中・画面オフの各窓での自発発言数。
- 会話の重複: 完全一致発言数と CoViewingDirector review code（監査対象）。
- 過去の記憶との整合／誤記憶／保留: 著者オラクルの想起期待文字列、Fact status（OBSERVED等）、訂正・矛盾後の期待。
- プライバシー違反: wildcard許可で機密パッケージが許可された件数と、機密画面がcaptured=trueになった件数。
- 記憶削除の完全性: 単一記憶削除後・再起動後・作品削除後・全削除後の想起/永続キー。
- 再起動回復: 永続化ストアから NarrativeMemory/AutonomyEngine を新インスタンスで再構築し、想起・状態が回復したか。
- CPU/RAM/モデル呼び出し: JVMのシナリオCPU時間・永続化バイト数・engine think/reflect呼び出し回数、外部API実行0回。**Android CPU/PSS・電池・発熱ではない。**
