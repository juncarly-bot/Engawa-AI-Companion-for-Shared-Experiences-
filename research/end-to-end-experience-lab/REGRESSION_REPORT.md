# REGRESSION_REPORT — 旧15件の再評価と重大4件の回帰テスト

- 評価日: 2026-12-19 (JST) / ラボ版 v1.0.0
- 旧ラボ `research/independent-quality-lab` の発見15件（F-001〜F-019）を、同じ製品クラスに対して再実行＋現在の実行経路で再評価した。
- 重大4件の回帰ターゲット（前回重大3件＋本ラボ最高影響の新規E2E欠陥）を常設テスト化。**すべての15件は個別に再評価可能**。
- Phase 10 が存在する場合は同一ランナー・同一プローブで再評価する（最新評価対象: Phase 10）。
- 証拠区分: 実測(JVM: 反射ベース回帰ハーネス) + 静的解析（配線・到達可能性）。

## 1. 重大4件の回帰テスト（CRITICAL REGRESSION SUITE）

| ID | 対象 | プローブ | main (旧) | Phase 8 (中間) | Phase 9 (新) | Phase 10 | 最新判定 | 追加根拠 |
| --- | --- | --- | --- | --- | --- | --- | --- | --- |
| CR-01 | **F-001** AudioEchoGuard 発話タイムアウト／マイク復帰（潜在バグ） | `REG-F001` | not_applicable_missing_class | not_applicable_missing_class | defect_reproduced | behavior_ok | `green_fixed_in_phase10` |  |
| CR-02 | **F-002** MemoryArchive 削除→再起動→追加のtombstone ID衝突（潜在バグ） | `REG-F002` | not_applicable_missing_class | not_applicable_missing_class | defect_reproduced | behavior_ok | `green_fixed_in_phase10` |  |
| CR-03 | **F-007** 通常アプリ一括許可（wildcard）の機密アプリ除外漏れ（現行既定で到達可能） | `REG-F007` | defect_reproduced | defect_reproduced | defect_reproduced | behavior_ok | `green_fixed_in_phase10` | scenario_privacy_failures_phase9=2, scenario_privacy_failures_phase10=0, ordinary_apps_wildcard_default=True |
| CR-04 | **E2E-003** 全データ削除後の AutonomyHost 遅延保存による autonomy:v3 再作成 | `REG-E2E07` | not_applicable_missing_class | defect_reproduced | defect_reproduced | defect_reproduced | `red_defect_reproduced` | scenario_clear_all_phase9={'keys_after': ['autonomy:v3'], 'residual_matching_keys': ['autonomy:v3'], 'delete_all_steps': [{'keys_before': 5, 'keys_after': ['autonomy:, scenario_clear_all_phase10={'keys_after': ['autonomy:v3'], 'residual_matching_keys': ['auton |

> 回帰テストは「望ましい製品挙動が成立すれば緑、欠陥が再現すれば赤」で判定する。`green_fixed_in_phase10` は Phase 10 で修正が確認できたことを示す。`red_defect_reproduced` は最新refでも未修正である。
> 前回報告の重大は3件（F-001/F-002/F-007）だったため、4件目は本ラボが新規検出した最高影響の **E2E-003（全削除後のautonomy:v3再作成）** を重大回帰対象に追加した。旧15件すべてと新規所見も同じランナーで毎回実行される。

## 2. 旧15件の再評価（クラス実測＋到達可能性）

| ID | 旧重大度 | タイトル | クラス再現 (main/P8/P9/P10) | 最新の到達性/状態 | 再評価 |
| --- | --- | --- | --- | --- | --- |
| F-001 | 高 | AudioEchoGuard のユーザー発話タイムアウトが常に真になり、発話状態が解除されない | N/A / N/A / 再現 / 正常 | `fixed_in_phase10` / `fixed_in_phase10` | Phase 9: クラス単体の欠陥は再現。ただし PlaybackService は常に micAvailable=false を渡し echoDecision は未消費のため、現行のユーザー可視経路には到達しない（潜在バグ）。 Phase 10 (aa70e5e0fb30) の回帰プローブは behavior_ok（修正確認: 合格 2/2）。 ただし Phase 10 でも AudioEchoGuard は micAvailable=false 固定・返り値未消費のまま（音声経路の未接続は E2E-005）。 |
| F-002 | 高 | 最新の記憶を削除して再起動すると、次の新規記憶追加が失敗する（tombstone ID衝突） | N/A / N/A / 再現 / 正常 | `fixed_in_phase10` / `fixed_in_phase10` | Phase 9: クラス単体の欠陥は再現。Store.memoryArchive() は本番呼び出し0件で MemoryArchive 自体が未接続（潜在バグ）。 Phase 10 (aa70e5e0fb30) の回帰プローブは behavior_ok（修正確認: 合格 2/2）。 Phase 10 では CompanionMemory から Store.memoryArchive() が呼ばれ接続済み。 |
| F-007 | 高 | 通常アプリ一括許可（allow="*"）時の除外リストが、パスワード管理・認証・SMS・IME・暗号資産等を漏らす | 再現 / 再現 / 再現 / 正常 | `fixed_in_phase10` / `fixed_in_phase10` | Phase 8/9: 新規オンボーディングで ordinaryApps=true が既定設定され、通常アプリ一括許可が有効。S6の架空パスワード管理画面が captured=true、wildcard検査で機密パッケージが許可された。main は wildcard 既定なし（手動で '*' を入力した場合のみ同様）。 Phase 10 (aa70e5e0fb30) の回帰プローブは behavior_ok（修正確認: 合格 2/2）。 S6プライバシー不合格: Phase 9=2件 → Phase 10=0件。 |
| F-003 | 中 | NarrativeRecall の保護作品が容量上限を回避し、記憶が無制限に増える | N/A / 再現 / 再現 / 正常 | `fixed_in_phase10` / `fixed_in_phase10` | Phase 8/9: NarrativeRecall.protect の容量回避は再現。ただし実容量は5000で、NarrativeMemory.context は v3 経路未接続のため影響は限定的（旧probeはcapacity=100に短縮）。 Phase 10 (aa70e5e0fb30) の回帰プローブは behavior_ok（修正確認: 合格 1/1）。 |
| F-004 | 中 | PerceptionRules が『K.O.』『KNOCKOUT』を無条件に勝利と判定する | N/A / 再現 / 再現 / 正常 | `fixed_in_phase10` / `fixed_in_phase10` | Phase 8/9: S1実メディアで確認。『K.O.』単体はWINだが、典型的敗北画面『K.O.+YOU LOSE+GAME OVER』は win/loss 両立とみなされ av_contradiction/保留となり LOSS を捕捉できない。 Phase 10 (aa70e5e0fb30) の回帰プローブは behavior_ok（修正確認: 合格 2/2）。 |
| F-005 | 中 | 『BOSS DEFEATED』『ENEMY DEFEATED』が敗北と誤分類される | N/A / 再現 / 再現 / 正常 | `fixed_in_phase10` / `fixed_in_phase10` | Phase 8/9: S1実メディアの逆転勝利バナー『BOSS DEFEATED』が LOSS と逆判定され、lose 反射が発火した。 Phase 10 (aa70e5e0fb30) の回帰プローブは behavior_ok（修正確認: 合格 2/2）。 |
| F-010 | 中 | UncertaintyPolicy.fromPacket がルール由来ヒューリスティックパケットを OBSERVED 扱いし、確認済み記憶への保存を許可する | N/A / N/A / 再現 / 正常 | `fixed_in_phase10` / `fixed_in_phase10` | Phase 9: UncertaintyPolicy は PerceptionIntegration の未使用ヘルパーからのみ参照され、製品判断・記憶保存には使われていない（未接続）。 Phase 10 (aa70e5e0fb30) の回帰プローブは behavior_ok（修正確認: 合格 1/1）。 |
| F-011 | 中 | MemoryArchive.search のフォールバック全走査が、salient候補がフィルタで除外された場合に実行されない | N/A / N/A / 再現 / 正常 | `fixed_in_phase10` / `fixed_in_phase10` | Phase 9: MemoryArchive.search のバグは再現するが MemoryArchive は未接続。 Phase 10 (aa70e5e0fb30) の回帰プローブは behavior_ok（修正確認: 合格 1/1）。 |
| F-018 | 中 | 1文字の非数字漢字クエリ（例:『鍵』）が長期記憶検索でヒットしない | N/A / N/A / 再現 / 再現 | `reachable` / `reproduced_reachable` | Phase 8/9: 未接続の MemoryArchive だけでなく、到達可能な Rules.tokens/MemoryRank.score でも『鍵』が0件/-1になることを REG-F018・REG-E2E03 で確認。 Phase 10 (aa70e5e0fb30) でも回帰プローブは依然 defect_reproduced（合格 1/3）。 Phase 10 で MemoryArchive の1文字検索は改善（archive_hits=1）だが、到達可能な Rules.relevance=0 / MemoryRank.score=-1 は依然として失敗。 |
| F-006 | 低 | PerceptionRules の lowHealth / bossWarning が部分一致で誤発火する | N/A / 再現 / 再現 / 正常 | `fixed_in_phase10` / `fixed_in_phase10` | Phase 8/9: S1の『CRITICAL HIT!』フレームで low_health=true が実測された。 Phase 10 (aa70e5e0fb30) の回帰プローブは behavior_ok（修正確認: 合格 3/3）。 |
| F-015 | 低 | 英語の勝敗語彙の穴:『YOU LOST』を検出せず、『LOSE YOURSELF』を敗北と誤検出 | N/A / 再現 / 再現 / 正常 | `fixed_in_phase10` / `fixed_in_phase10` | Phase 8/9: OCR/字幕テキストにそのまま適用されるため到達可能。 Phase 10 (aa70e5e0fb30) の回帰プローブは behavior_ok（修正確認: 合格 2/2）。 |
| F-016 | 低 | 日本語の否定形を無視:『クリアできなかった』を勝利、『負けなかった』を敗北と判定 | N/A / 再現 / 再現 / 正常 | `fixed_in_phase10` / `fixed_in_phase10` | Phase 8/9: OCR/字幕テキストにそのまま適用されるため到達可能。 Phase 10 (aa70e5e0fb30) の回帰プローブは behavior_ok（修正確認: 合格 2/2）。 |
| F-017 | 低 | 通常人格の PersonaLines に『応援していますの。』などお嬢様口調が1箇所残る | N/A / 再現 / 再現 / 正常 | `fixed_in_phase10` / `fixed_in_phase10` | Phase 8/9: 通常人格の device 文生成で『ますの』が残存。 Phase 10 (aa70e5e0fb30) の回帰プローブは behavior_ok（修正確認: 合格 1/1）。 |
| F-008 | 情報 | ドキュメントの『53 animations』に対し一意なアニメーションIDは52件（sadが重複） | N/A / 再現 / 再現 / 正常 | `fixed_in_phase10` / `fixed_in_phase10` | Phase 8/9: 一意アニメーションIDは52件のまま（ドキュメント53との不一致）。 Phase 10 (aa70e5e0fb30) の回帰プローブは behavior_ok（修正確認: 合格 1/1）。 |
| F-019 | 情報 | 参照指定された Android Phase 10 がリポジトリに存在しない | 正常 / 正常 / 正常 / 正常 | `reachable` / `resolved_phase10_available` | Phase 10 が存在する: origin/feature/phase10-integrated-companion aa70e5e0fb30 (['feature/phase10-integrated-companion'])。同一ランナーで評価対象に含めた。--phase10-ref <SHA> で任意SHAを再評価可能。 |

## 3. JVM回帰プローブ詳細（最新=Phase 10 / main・P8・P9列は `results/regression_probes.json`）

| プローブ | 発見ID | 状態 | 合格/総数 | 主要実測 |
| --- | --- | --- | --- | --- |
| `REG-F001` | F-001 | behavior_ok | 2/2 | {"speaking_at_1000ms": true, "decision_mic_unavailable": "AMBIENT user=false speechOut=true echoSuppress=false body=true echoP=0.00 マイク未取得（再生音のみ）", "s |
| `REG-F002` | F-002 | behavior_ok | 2/2 | {"first_id": 1, "second_add_result": 2, "consecutive_failures_after_full_delete": 0} |
| `REG-F003` | F-003 | behavior_ok | 1/1 | {"size_at_capacity_100_with_130_protected_items": 100} |
| `REG-F004` | F-004 | behavior_ok | 2/2 | {"outcome_KNOCKOUT": "NONE", "outcome_K.O.": "NONE"} |
| `REG-F005` | F-005 | behavior_ok | 2/2 | {"outcome_ENEMY_DEFEATED": "WIN", "outcome_BOSS_DEFEATED": "WIN"} |
| `REG-F006` | F-006 | behavior_ok | 3/3 | {"lowHealth_CRITICAL_HIT": false, "bossWarning_EMBOSSED": false, "bossWarning_WARNING_SAVE": false} |
| `REG-F007` | F-007 | behavior_ok | 2/2 | {"wildcard_violations": [], "wildcard_allowed": ["com.example.ordinary.notes"]} |
| `REG-F008` | F-008 | behavior_ok | 1/1 | {"all_unique": 53, "base_count": 16, "expansion_count": 38} |
| `REG-F010` | F-010 | behavior_ok | 1/1 | {"mayStoreAsConfirmed": false, "assessment_summary": "UNCERTAIN abstainSpeech=false body=true expr=true fact=false memory=false confirmedMemory=false  |
| `REG-F011` | F-011 | behavior_ok | 1/1 | {"hits": 1} |
| `REG-F015` | F-015 | behavior_ok | 2/2 | {} |
| `REG-F016` | F-016 | behavior_ok | 2/2 | {} |
| `REG-F017` | F-017 | behavior_ok | 1/1 | {"leaked_lines": 0, "examples": []} |
| `REG-F018` | F-018 | defect_reproduced | 1/3 | {"memory_rank_score_kanji": -1, "archive_hits_kanji": 1, "rules_relevance_kanji": 0} |
| `REG-F019` | F-019 | behavior_ok | 1/1 | {} |
| `REG-E2E01` | E2E-001 | defect_reproduced | 0/3 | {"motion_outcome_true": "win", "body_motion_sequence_last": "win", "motion_conserving_outcome_true": "win", "body_reflex_conserving_result": "null"} |
| `REG-E2E02` | E2E-002 | defect_reproduced | 0/1 | {"recalled_before_delete": true, "recalled_after_delete_and_reindex": true} |
| `REG-E2E03` | E2E-003 | defect_reproduced | 0/1 | {"score": -1, "relevance": 0} |
| `REG-E2E04` | E2E-004 | defect_reproduced | 1/2 | {"lively_voice_allowed": false, "lively_reasons": ["音声は控える: 利用者が話している"], "calm_speaks": false, "lively_speaks": true} |
| `REG-E2E05` | E2E-005 | behavior_ok | 1/1 | {"decision": "PLAYBACK user=false speechOut=true echoSuppress=false body=true echoP=0.00 マイク未取得（再生音のみ）", "source": "PLAYBACK"} |
| `REG-E2E06` | E2E-006 | defect_reproduced | 0/1 | {"packet_event_type": "defeat_or_ko", "outcome": "LOSS"} |
| `REG-E2E07` | E2E-007 | defect_reproduced | 0/1 | {"saved_preview": "{\"topicGen\":{\"next\":1},\"emotion\":{\"uv\":null,\"pa\":null,\"v\":[0.12,0.24,0.12,0.22,0.36,0.3,0.28,0.2,0.65,0.1,0,0],\"pv\":n |

## 4. 新規E2E所見（重要度順）

| ID | 重大度 | 能力 | 状態 | タイトル |
| --- | --- | --- | --- | --- |
| E2E-001 | 高 | long_term_memory | reproduced | v3実行経路が物語記憶の想起・長期不在の再開・人物再登場を呼び出さない（legacy evaluate()専用のまま） |
| E2E-002 | 高 | nonverbal_reaction | reproduced | BodyPresence が勝敗を boolean で潰し、敗北でも勝利アニメーション win を返す（省電力時は fastBody 抑止で顕在化） |
| E2E-003 | 高 | privacy | reproduced | 全データ削除後も AutonomyHost.close の非同期保存が narrative の autonomy:v3 を再作成する |
| E2E-004 | 高 | conversation | reproduced | 既定の初回起動は mode=mock の固定応答のみ／実会話は有料クラウドAPI必須で端末内モードは会話を拒否 |
| E2E-005 | 中 | audio_recognition | reproduced | ユーザー音声入力・発話VAD・AEC/エコーガードが実経路に未接続（Silero/SenseVoice/YAMNetは再生音専用） |
| E2E-006 | 中 | long_term_memory | reproduced | Phase 8/9で会話記憶抽出・画面記憶候補・作品名設定が通常UI／リリースから到達不能（mainからの退行） |
| E2E-007 | 中 | long_term_memory | reproduced | 字幕と発話の一般的な矛盾を検出せず、誤字幕の主張を OBSERVED 事実として保存。利用者の訂正も事実に反映されない |
| E2E-008 | 中 | visual_recognition | reproduced | 会話字幕・本文中の勝敗語を試合結果として誤判定し、実メディアの勝敗表示も誤分類／逆転する |
| E2E-009 | 中 | nonverbal_reaction | reproduced | 同一の静的リザルト／敗北画面で outcome 判定が毎フレーム再発火し身体反応が反復する |
| E2E-010 | 中 | long_term_memory | reproduced | 削除した記憶が同一プロセス内の NarrativeMemory 想起インデックスに残る（indexEntriesが欠落行を除去しない） |
| E2E-011 | 中 | long_term_memory | partially_fixed_in_phase10 | Phase 9 MemoryArchive/MemorySalientIndex は本番呼び出し0件で未接続。1文字漢字検索は到達可能な MemoryRank/Rules でも失敗する |
| E2E-012 | 低 | conversation_quality | reproduced | CompanionPolicy は lively モードで userSpeaking 中でも吹き出し発言を許可する（v3配信ガードで一部緩和、legacy/mock経路は再確認なし） |
| E2E-013 | 低 | privacy | reproduced | 『常駐・観察・操作を即時停止』後も Phase 8/9 では observe/audioContext 設定が ON のまま残る |
| E2E-014 | 情報 | stability | info | 先行するPhase 9 31分試験・561シナリオの証拠範囲（オフライン計数モック・MuseOverlay/AdaptiveTurbo非経由・固定提案） |

## 5. 旧ラボ・Phase 9との比較メモ

- 旧ラボは純Javaクラス単体のprobe（45 probe）と、製品規則に合わせた固定提案561シナリオで高得点を出した。
- 本ラボは実PNG画素/WAV入力の8統合シナリオ、呼び出しグラフ静的監査、旧15件＋新規E2E 7プローブ（REG-E2E01〜07）の反射回帰プローブを追加し、『クラスでは動くが本番経路では未接続』『既定mockで実会話不能』『敗北→勝利アニメ』『削除後残存』を検出した。
- Phase 9 では F-001/F-002 は前回重大だが未接続（潜在バグ）として回帰テストを保持し、Phase 10 では修正を確認した。
- **Phase 10 `aa70e5e0fb30` の再評価**: 旧15件のうち 13 件が `fixed_in_phase10`（F-001, F-002, F-007, F-003, F-004, F-005, F-010, F-011, F-006, F-015, F-016, F-017, F-008）。一方、新規E2E所見の未修正は E2E-001, E2E-002, E2E-003, E2E-004, E2E-005, E2E-006, E2E-007, E2E-008, E2E-009, E2E-010, E2E-011, E2E-012, E2E-013。重大回帰ターゲットの最新で赤のものは E2E-003（上表参照）。 旧F-018は依然 `reproduced_reachable`（Phase 10でarchive側は改善したが到達可能なRules/MemoryRankの1漢字検索が失敗）。
