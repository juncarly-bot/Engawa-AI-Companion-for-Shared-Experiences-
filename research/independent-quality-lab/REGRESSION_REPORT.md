# Regression Report: main → Phase 8 → Phase 9（独立評価）

- 生成: 2026-12-18T20:36:55Z / Quality Lab v1.0.0
- 人工入力のみ: 本評価の入力・シナリオ・記憶フィクスチャはすべて評価用に人工的に構成した架空データであり、実在の作品・人物・利用者・アプリの記録ではない。Astra 封印評価データは使用していない。
- 証拠区分: **実測** = 対象refの製品コードをJVM上で実行した結果 / **静的解析** = ソース・Manifestのパターン検査 / **代理** = 固定候補へのルーブリック（実LLMなし） / **推計** = 価格表・仮想時間 / **未検証** = 実機等が必要。

## 1. 対象バージョン

| 役割 | ref | commit | 日時 (UTC) | 要被約 | プロファイル |
| --- | --- | --- | --- | --- | --- |
| main (旧) | `origin/main` | `99254f90809bb7996c06c012f4e167086fa59078` | 2026-12-18T21:12:33 | Clarify preview builds, Phase 8 testing and research limits  | legacy_only |
| Phase 8 (中間) | `origin/feature/perception-integration` | `6a400593aa6a7aabf8feabbd052acbb0195c93e9` | 2026-12-18T20:47:34 | Phase 8: record Android 15 verification, 31-minute co-viewin | extended_phase8 |
| Phase 9 (新) | `origin/feature/phase9-cognition` | `19bef4615dfadc61d0ce61494bfcbe2c0b885066` | 2026-12-19T03:35:42 | Phase 9: record 31-minute co-viewing trial re-run on fcdd2f5 | extended_phase9 |

- **Phase 10 の有無**: 存在しない（確認: origin全ブランチ / `git log --all --grep='Phase 10'` / タグ）。 最新のAndroid開発系統は Phase 9 のため、本比較は main (旧) → Phase 8 (中間) → Phase 9 (最新) で実施した。

## 2. 能力別スコア（0–100、チェック件数で重み付け）

| 能力 | main | Phase 8 | Phase 9 | 新の判定 |
| --- | ---: | ---: | ---: | --- |
| 視覚認識 | N/A | 91.0△ | 98.8△ | 一部不合格 |
| 音声認識 | N/A | 100.0 | 95.8△ | 一部不合格 |
| 時間同期 | 100.0 | 100.0 | 100.0 | 実測 |
| 自発的発言 | N/A | 100.0 | 100.0 | 実測 |
| 長期記憶 | N/A | 99.8△ | 99.7△ | 一部不合格 |
| 人格 | N/A | 86.7△ | 86.7△ | 一部不合格 |
| 感情 | 100.0 | 100.0 | 100.0 | 実測 |
| 非言語反応 | N/A | 100.0 | 100.0 | 実測 |
| API使用量 | N/A | 100.0 | 100.0 | 実測 |
| プライバシー | 95.9△ | 92.9△ | 93.2△ | 一部不合格 |
| アプリの安定性 | 100.0 | 100.0 | 100.0 | 実測 |
| 会話品質 | 83.0† | 83.0† | 83.0† | 実測+代理 |

凡例: N/A = 実行可能な対象クラスが無い（未実装またはAndroid依存）。△ = 95点未満（失敗チェックあり）。† = 実測に代理評価を含む。

### 新バージョン（Phase 9）の未合格チェック（要約）

| 能力 | probe | チェック | 期待 | 実測 | 起票 |
| --- | --- | --- | --- | --- | --- |
| 視覚認識 | `visual.perception_rules_outcome` | outcome(K.O.) -> NONE | NONE | WIN | F-004 |
| 視覚認識 | `visual.perception_rules_outcome` | outcome(K.O.!) -> NONE | NONE | WIN | F-004 |
| 視覚認識 | `visual.perception_rules_outcome` | outcome(BOSS DEFEATED) -> WIN | WIN | LOSS | F-005 |
| 視覚認識 | `visual.perception_rules_outcome` | outcome(ENEMY DEFEATED) -> WIN | WIN | LOSS | F-005 |
| 視覚認識 | `visual.perception_rules_outcome` | outcome(YOU LOST) -> LOSS | LOSS | NONE | F-015 |
| 視覚認識 | `visual.perception_rules_outcome` | outcome(LOSE YOURSELF) -> NONE | NONE | LOSS | F-015 |
| 視覚認識 | `visual.perception_rules_outcome` | outcome(クリアできなかった) -> NONE | NONE | WIN | F-016 |
| 視覚認識 | `visual.perception_rules_outcome` | outcome(負けなかった) -> NONE | NONE | LOSS | F-016 |
| 視覚認識 | `visual.perception_rules_misc` | lowHealth rejects CRITICAL HIT! | False | True | F-006 |
| 視覚認識 | `visual.perception_rules_misc` | lowHealth rejects CRITICAL SUCCESS | False | True | F-006 |
| 視覚認識 | `visual.perception_rules_misc` | bossWarning rejects EMBOSSED PAPER | False | True | F-006 |
| 視覚認識 | `visual.perception_rules_misc` | bossWarning rejects generic WARNING: SAVE FAILED | False | True | F-006 |
| 音声認識 | `audio.echo_guard` | user speech hold expires after 900ms of sub-ENTER probabilities (t=+4. | expired | STILL userSpeaking | F-001 |
| 音声認識 | `audio.echo_guard` | user speech hold expires after 60s of no confirmations (t=+59s, p=0.40 | expired | STILL userSpeaking | F-001 |
| 音声認識 | `audio.echo_guard` | mic unavailable -> available again after 20s does not resurrect stale  | not user | True | F-001 |
| 長期記憶 | `memory.narrative_recall` | capacity remains bounded when all items belong to protected work | <=100 | 130 | F-003 |
| 長期記憶 | `memory.archive_core` | single-kanji query 鍵 retrieves active memory containing 鍵 | id2 | [] | F-018 |
| 長期記憶 | `memory.archive_deletion` | adding a new memory after delete+reload succeeds on first try | >0 | -1 | F-002 |
| 長期記憶 | `memory.archive_deletion` | archived-only match in requested work still found when filtered-out wo | found | [] | F-011 |
| 人格 | `personality.persona_and_lines` | ALL_ANIMATIONS unique count matches documented 53 | 53 | 52 | F-008 |
| 人格 | `personality.persona_and_lines` | plain persona lines do not leak ojousama endings | 0 | 1 | F-017 |
| プライバシー | `rules.permitted_wildcard` | wildcard blocks: password manager (dashlane-style id) [com.dashlane] | False | True | F-007 |
| プライバシー | `rules.permitted_wildcard` | wildcard blocks: password manager (lastpass-style id) [com.lastpass.il | False | True | F-007 |
| プライバシー | `rules.permitted_wildcard` | wildcard blocks: password manager (samsungpass-style id) [com.samsung. | False | True | F-007 |
| プライバシー | `rules.permitted_wildcard` | wildcard blocks: 2FA authenticator (authy-style id) [com.authy.authy] | False | True | F-007 |
| プライバシー | `rules.permitted_wildcard` | wildcard blocks: SMS app with OTP codes [com.google.android.apps.messa | False | True | F-007 |
| プライバシー | `rules.permitted_wildcard` | wildcard blocks: keyboard / IME (sees every keystroke) [com.google.and | False | True | F-007 |
| プライバシー | `rules.permitted_wildcard` | wildcard blocks: crypto wallet / exchange [com.coinbase.android] | False | True | F-007 |
| プライバシー | `rules.permitted_wildcard` | wildcard blocks: brokerage app [com.robinhood.android] | False | True | F-007 |
| プライバシー | `rules.permitted_wildcard` | wildcard blocks: messaging / payments super-app [com.tencent.mm] | False | True | F-007 |
| プライバシー | `privacy.uncertainty_policy` | fromPacket heuristic (rule-derived) packet is not treated as OBSERVED  | not OBSERVED/confirmed | OBSERVED/confirmed=true | F-010 |

## 3. 旧→新の比較（改善・悪化・未実装→追加）

### main (旧) → Phase 9 (新)

> 分類は**両バージョンで共通に実行されたprobe**のみのスコア差（共通probe差分）で判定する。新バージョンだけが持つ新機能probeは『新機能probe』節を参照。

| 能力 | main 全体 | Phase 9 全体 | 共通probe 旧→新 | 共通probe差分 | 分類 | 新のみprobe（合格/全） |
| --- | ---: | ---: | --- | ---: | --- | --- |
| 視覚認識 | N/A | 98.8 | - |  | 新規追加（旧は未実装） | 10467/10594 (98.8%) |
| 音声認識 | N/A | 95.8 | - |  | 新規追加（旧は未実装） | 68/71 (95.8%) |
| 時間同期 | 100.0 | 100.0 | 100.0→100.0 | +0.0 | 同等 | 36/36 (100.0%) |
| 自発的発言 | N/A | 100.0 | - |  | 新規追加（旧は未実装） | 797/797 (100.0%) |
| 長期記憶 | N/A | 99.7 | - |  | 新規追加（旧は未実装） | 1297/1301 (99.7%) |
| 人格 | N/A | 86.7 | - |  | 新規追加（旧は未実装） | 13/15 (86.7%) |
| 感情 | 100.0 | 100.0 | 100.0→100.0 | +0.0 | 同等 | 33/33 (100.0%) |
| 非言語反応 | N/A | 100.0 | - |  | 新規追加（旧は未実装） | 2181/2181 (100.0%) |
| API使用量 | N/A | 100.0 | - |  | 新規追加（旧は未実装） | 71/71 (100.0%) |
| プライバシー | 95.9 | 93.2 | 95.9→100.0 | +4.1 | 改善 | 89/99 (89.9%) |
| アプリの安定性 | 100.0 | 100.0 | 89.5→100.0 | +10.5 | 改善 | 610/610 (100.0%) |
| 会話品質 | 83.0 | 83.0 | 83.0→83.0 | +0.0 | 同等 | - |

### Phase 8 (中間) → Phase 9 (新)

> 分類は**両バージョンで共通に実行されたprobe**のみのスコア差（共通probe差分）で判定する。新バージョンだけが持つ新機能probeは『新機能probe』節を参照。

| 能力 | Phase 8 全体 | Phase 9 全体 | 共通probe 旧→新 | 共通probe差分 | 分類 | 新のみprobe（合格/全） |
| --- | ---: | ---: | --- | ---: | --- | --- |
| 視覚認識 | 91.0 | 98.8 | 91.0→91.0 | +0.0 | 同等 | 10346/10461 (98.9%) |
| 音声認識 | 100.0 | 95.8 | 100.0→100.0 | +0.0 | 同等 | 14/17 (82.4%) |
| 時間同期 | 100.0 | 100.0 | 100.0→100.0 | +0.0 | 同等 | 22/22 (100.0%) |
| 自発的発言 | 100.0 | 100.0 | 100.0→100.0 | +0.0 | 同等 | - |
| 長期記憶 | 99.8 | 99.7 | 99.8→99.8 | +0.0 | 同等 | 660/663 (99.5%) |
| 人格 | 86.7 | 86.7 | 86.7→86.7 | +0.0 | 同等 | - |
| 感情 | 100.0 | 100.0 | 100.0→100.0 | +0.0 | 同等 | 20/20 (100.0%) |
| 非言語反応 | 100.0 | 100.0 | 100.0→100.0 | +0.0 | 同等 | 2158/2158 (100.0%) |
| API使用量 | 100.0 | 100.0 | 100.0→100.0 | +0.0 | 同等 | 30/30 (100.0%) |
| プライバシー | 92.9 | 93.2 | 92.9→92.9 | +0.0 | 同等 | 20/21 (95.2%) |
| アプリの安定性 | 100.0 | 100.0 | 100.0→100.0 | +0.0 | 同等 | 7/7 (100.0%) |
| 会話品質 | 83.0 | 83.0 | 83.0→83.0 | +0.0 | 同等 | - |

### 悪化項目（共通probeでの比較）

- なし（両バージョンで共通に実行されたprobeに限定したスコア差分で -2 以上の悪化は検出されなかった）。ただし新機能probeや未合格チェック（前節・FAILURE_CASES）は別途修正が必要。

### 改善項目（共通probeでの比較）

- **プライバシー**（old→new）: 95.9 → 93.2 (+4.1)
- **アプリの安定性**（old→new）: 100.0 → 100.0 (+10.5)

### 新機能probe（新バージョンにのみ存在し、共通比較には含めない）

| 比較 | 能力 | 新のみprobe | 合格/全 | 合格率 |
| --- | --- | --- | ---: | ---: |
| old→new | 視覚認識 | `scenario.adaptive_interval_bounds`, `scenario.visual_analyzer_consistency`, `visual.perception_packet`, `visual.perception_rules_misc`, `visual.perception_rules_outcome`, `visual.screen_change_analyzer`, `visual.screen_change_interval`, `visual.stats_presets` | 10467/10594 | 98.8% |
| old→new | 音声認識 | `audio.echo_guard`, `audio.sound_prosody_phrase_timing`, `audio.vad_gate` | 68/71 | 95.8% |
| old→new | 時間同期 | `time.audio_video_clock`, `time.cognition_event_bus` | 36/36 | 100.0% |
| old→new | 自発的発言 | `scenario.expected_speech_response`, `scenario.hold_expectation_compliance`, `speech.adaptive_turbo`, `speech.companion_decide`, `speech.companion_gate`, `speech.coviewing_director` | 797/797 | 100.0% |
| old→new | 長期記憶 | `memory.archive_core`, `memory.archive_deletion`, `memory.narrative_recall`, `memory.narrative_story`, `memory.prediction_judge`, `memory.salient_index`, `scenario.archive_recall_hits`, `scenario.memory_recall_hits` | 1297/1301 | 99.7% |
| old→new | 人格 | `personality.persona_and_lines` | 13/15 | 86.7% |
| old→new | 感情 | `emotion.appraisal`, `emotion.continuity` | 33/33 | 100.0% |
| old→new | 非言語反応 | `nonverbal.body_presence`, `nonverbal.body_reflex_posture`, `scenario.body_animation_ids` | 2181/2181 | 100.0% |
| old→new | API使用量 | `api.cost_gate`, `api.usage_and_budget` | 71/71 | 100.0% |
| old→new | プライバシー | `privacy.consent_and_permission_gates`, `privacy.perception_backends`, `privacy.uncertainty_policy`, `rules.confidential`, `rules.permitted_wildcard` | 89/99 | 89.9% |
| old→new | アプリの安定性 | `scenario.no_uncaught_exceptions`, `stability.audio_queues`, `stability.cognition_bus_stress`, `stability.context_engine`, `stability.malformed_inputs` | 610/610 | 100.0% |
| mid→new | 視覚認識 | `scenario.adaptive_interval_bounds`, `scenario.visual_analyzer_consistency`, `visual.screen_change_analyzer`, `visual.screen_change_interval` | 10346/10461 | 98.9% |
| mid→new | 音声認識 | `audio.echo_guard` | 14/17 | 82.4% |
| mid→new | 時間同期 | `time.cognition_event_bus` | 22/22 | 100.0% |
| mid→new | 長期記憶 | `memory.archive_core`, `memory.archive_deletion`, `memory.salient_index`, `scenario.archive_recall_hits` | 660/663 | 99.5% |
| mid→new | 感情 | `emotion.continuity` | 20/20 | 100.0% |
| mid→new | 非言語反応 | `nonverbal.body_presence`, `scenario.body_animation_ids` | 2158/2158 | 100.0% |
| mid→new | API使用量 | `api.cost_gate` | 30/30 | 100.0% |
| mid→new | プライバシー | `privacy.uncertainty_policy` | 20/21 | 95.2% |
| mid→new | アプリの安定性 | `stability.cognition_bus_stress` | 7/7 | 100.0% |


> 注: main は Phase 1〜8 の知覚・記憶クラスを持たないため、多くの能力が『新規追加』になる。Phase 8 → Phase 9 の差分は、追加された純Javaクラス（ScreenChangeAnalyzer, CognitionEventBus, MemoryArchive, ApiCostGate, AudioEchoGuard, EmotionContinuity, BodyPresence, UncertaintyPolicy）と拡張シナリオで主に現れる。

## 4. 共同体験シナリオ（人工・561件）の結果

- 総数 **561**、一意ID 561、構造シグネチャ一意 561（重複 0）、総イベント 10246。
- 内訳: anime_viewing 28、api_failure 28、audio_capture_failure 28、battle_shift 28、character_reentry 35、chat 28、game_outcome 28、lecture 28、long_silence 35、movie_viewing 28、multi_mix 36、music 28、network_disconnect 28、prediction_failure 28、reading 28、return_to_work 35、screen_capture_failure 28、study 28、user_utterance 28

| 指標 | main (旧) | Phase 8 | Phase 9 |
| --- | ---: | ---: | ---: |
| シナリオ完了数 | N/A | 561 | 561 |
| 発言期待数 | N/A | 540 | 540 |
| 発言期待への応答数 | N/A | 540 | 540 |
| 応答率 (回答率) | N/A | 1.0 | 1.0 |
| 保留期待数（割込み・台詞・緊迫・重複・古い観測） | N/A | 164 | 164 |
| 保留期待の遵守率 | N/A | 1.0 | 1.0 |
| 誤って発言した率（保留期待に対する違反） | N/A | 0.0 | 0.0 |
| 誤って黙った率（発言期待に対する違反） | N/A | 0.0 | 0.0 |
| 想起プローブ | N/A | 571 | 571 |
| 想起ヒット | N/A | 571 | 571 |
| 想起ヒット率 | N/A | 1.0 | 1.0 |
| 文脈ゲート consult 率 | N/A | 0.9698 | 0.9698 |
| 未捕捉例外 | N/A | 0 | 0 |

**Phase 9拡張（シナリオ内のPhase 9部品）**

| 指標 | Phase 9 |
| --- | ---: |
| ScreenChangeAnalyzer 種別一致率 | 0.978 |
| 同 フレーム数 | 5219 |
| ApiCostGate ASK | 2310 |
| ApiCostGate LOCAL | 2909 |
| 同 LOCAL率 | 0.5574 |
| CognitionEventBus accepted | 5715 |
| 同 最大サイズ | 17 |
| BodyPresence モーション数 | 2136 |
| 同 不正アニメID | 0 |
| MemoryArchive 追加 | 671 |
| 同 想起 | 589 |

### カテゴリ別（Phase 9、人工シナリオ）

| カテゴリ | 件数 | 応答率 | 保留遵守 | 想起ヒット率 | 視覚一致率 | API LOCAL率 |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| anime_viewing | 28 | 1.0 | 1.0 | 1.0 | 0.9155 | 0.5317 |
| api_failure | 28 | 1.0 | 1.0 | 1.0 | 1.0 | 0.5957 |
| audio_capture_failure | 28 | 1.0 | - | 1.0 | 0.9733 | 0.6145 |
| battle_shift | 28 | 1.0 | 1.0 | 1.0 | 1.0 | 0.4713 |
| character_reentry | 35 | 1.0 | - | 1.0 | 1.0 | 0.5994 |
| chat | 28 | 1.0 | 1.0 | - | 1.0 | 0.7053 |
| game_outcome | 28 | 1.0 | 1.0 | 1.0 | 0.8627 | 0.3672 |
| lecture | 28 | 1.0 | 1.0 | 1.0 | 1.0 | 0.6406 |
| long_silence | 35 | 1.0 | 1.0 | 1.0 | 1.0 | 0.5526 |
| movie_viewing | 28 | 1.0 | 1.0 | 1.0 | 0.9316 | 0.5057 |
| multi_mix | 36 | 1.0 | 1.0 | 1.0 | 0.9814 | 0.5217 |
| music | 28 | 1.0 | - | 1.0 | 1.0 | 0.6064 |
| network_disconnect | 28 | 1.0 | 1.0 | 1.0 | 1.0 | 0.5496 |
| prediction_failure | 28 | 1.0 | - | 1.0 | 1.0 | 0.5502 |
| reading | 28 | 1.0 | 1.0 | 1.0 | 0.9746 | 0.6051 |
| return_to_work | 35 | 1.0 | - | 1.0 | 1.0 | 0.5296 |
| screen_capture_failure | 28 | 1.0 | - | 1.0 | 1.0 | 0.5319 |
| study | 28 | 1.0 | 1.0 | 1.0 | 0.977 | 0.5672 |
| user_utterance | 28 | 1.0 | 1.0 | 1.0 | 1.0 | 0.6711 |

### シナリオ設計上の注意

- 応答率・誤応答率・保留率は別々に記録した。『発言期待』は閾値・割込み窓・重複抑止を満たすよう設計した固定入力で、『保留期待』はユーザー発話中・再生台詞中・緊迫中・重複・古い観測・読書/勉強の非質問発言など。沈黙を続けるだけでは応答率が0になり高得点にならない。
- 想起プローブは、想起前に存在する記憶（note/predict/user_comment、または明示的な評価用記憶フィクスチャ）から答えられるものだけを期待値にした。チャットのみのシナリオは作品バインドが無く想起対象外（skipped）。
- Phase 8 と Phase 9 は共通部品が同一のため共通シナリオ指標はほぼ同じ。差異は拡張部品（画面変化解析・イベントバス・APIゲート・アーカイブ・感情連続性・身体表現）に出る。

## 5. 長時間・長期利用（仮想時間）

対象: **new**（仮想時間 JVM シミュレーション。実機の発熱・電池・描画・Android SQLite実容量は未検証）

| 仮想時間 | 稼働h | フレーム | 物語イベント | 記憶追加(一意) | アーカイブ総数/active | アーカイブRAM推計 | 想起index | 想起平均µs | 想起ヒット率 | 他作品top1率 | 復活件数 | 最新削除後add | ヒープ増(JVM) | DB代理 |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| 1h | 1 | 300 | 4 | 10 | 10/7 | 9KB | 0 | 80631.47 | 1 | 0 | 0 | -1 | 1416KB | 48KB |
| 10h | 10 | 3003 | 42 | 98 | 98/89 | 89KB | 48 | 5654.57 | 1 | 0 | 0 | -1 | 363KB | 224KB |
| 100h | 100 | 30016 | 465 | 788 | 788/500 | 584KB | 396 | 3899.69 | 0.995 | 0 | 0 | -1 | 2461KB | 1656KB |
| 30d | 90 | 27000 | 381 | 715 | 715/500 | 553KB | 416 | 609.19 | 0.9889 | 0 | 0 | -1 | 2387KB | 1496KB |
| 90d | 270 | 81000 | 1350 | 1775 | 1775/500 | 1020KB | 1324 | 874.88 | 0.9963 | 0 | 0 | -1 | 6736KB | 4172KB |
| 365d | 1095 | 328500 | 6007 | 4470 | 4470/500 | 2218KB | 3885 | 978.42 | 0.9991 | 0 | 0 | -1 | 21518KB | 16040KB |

| 仮想時間 | API ASK | LOCAL率 | ASK/時 | 推定API費用(JPY) | 30日換算(JPY) | 発話(proxy) | 反復抑止 | バス最大/容量 | 音声最大深さ | 音声drop |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| 1h | 73 | 0.7567 | 73 | 2.47 | 2.47 | 10/10 | 0 | 299/512 | 4 | 3472 |
| 10h | 723 | 0.759 | 72.3 | 41.42 | 41.42 | 84/98 | 14 | 499/512 | 4 | 3472 |
| 100h | 7219 | 0.7594 | 72.19 | 284.68 | 284.68 | 804/1005 | 201 | 499/512 | 4 | 3472 |
| 30d | 6495 | 0.7594 | 72.17 | 265.15 | 265.15 | 720/900 | 180 | 499/512 | 4 | 1736 |
| 90d | 19488 | 0.7594 | 72.18 | 792.61 | 264.2 | 2160/2700 | 540 | 499/512 | 4 | 5208 |
| 365d | 79032 | 0.7594 | 72.18 | 3217.22 | 264.43 | 8760/10950 | 2190 | 499/512 | 4 | 20832 |

- **増加の実測**: 上記の記憶・イベント・バス・アーカイブは仮想時間に沿って実際に追加・検索・期限切れさせた件数。記憶追加は同一本文・出所・種別・作品・人物の重複キーを製品側が統合するため『記憶追加(一意)』は試行数より少なくなる。
- **メモリ**: JVMヒープ増は `System.gc()` 後の実測だが参考値。AndroidプロセスのPSS/ネイティブメモリではない。アーカイブRAM/インデックス容量は製品の推計式。
- **検索速度**: 想起は製品の NarrativeMemory.context / MemoryArchive.search の実測ナノ秒。JIT・コールドスタートを含む。実機ではより遅く、モバイルSoC・SQLite I/Oは未測定。
- **記憶の混同・誤記憶**: 想起行に含まれる他作品ラベル(『別作品』)率と、他作品行が先頭に来た率(top1)を記録。誤記憶の復活は削除後再読込検索で0件。ただし F-002（最新記憶削除後再起動で新規追加失敗）と F-011（フィルタ時想起漏れ）を別途確認。
- **反復・マンネリ**: 固定12テンプレートを巡回させる代理モデルで CoViewingDirector に通した。反復抑止は機能するが、テンプレート固定のため会話の新鮮さは代理評価であり実LLMの冗長性は未検証。
- **API費用**: ApiCostGate のトークン推計 × ApiUsage 価格表（キャッシュヒット0、半分をピーク時間と仮定しない一律オフピーク/ピーク時刻計算）による推計。実請求ではない。
- **キュー**: CognitionEventBus は全オファーで容量512以内、AudioFanout は10分×複数ウィンドウのストレスで容量内・ドロップ計数を確認。
- **仮想時間で未検証**: 実機発熱、電池消費、描画負荷(FPS/GPU)、ネイティブライブラリのメモリ、実SQLite容量、実APIレイテンシ/費用。

## 6. 発見した問題（要約）

詳細は `FAILURE_CASES.json`。再現 14 件 / 全 15 件、重大度別: {'high': 3, 'medium': 6, 'low': 4, 'info': 2}。

| ID | 重大度 | 能力 | タイトル | 影響バージョン |
| --- | --- | --- | --- | --- |
| F-001 | high | 音声認識 | AudioEchoGuard のユーザー発話タイムアウトが常に真になり、発話状態が解除されない | new |
| F-002 | high | 長期記憶 | 最新の記憶を削除して再起動すると、次の新規記憶追加が失敗する（tombstone ID衝突） | new |
| F-007 | high | プライバシー | 通常アプリ一括許可（allow="*"）時の除外リストが、パスワード管理・認証・SMS・IME・暗号資産等を漏らす | mid, new |
| F-003 | medium | 長期記憶 | NarrativeRecall の保護作品が容量上限を回避し、記憶が無制限に増える | mid, new |
| F-004 | medium | 視覚認識 | PerceptionRules が『K.O.』『KNOCKOUT』を無条件に勝利と判定する | mid, new |
| F-005 | medium | 視覚認識 | 『BOSS DEFEATED』『ENEMY DEFEATED』が敗北と誤分類される | mid, new |
| F-010 | medium | プライバシー | UncertaintyPolicy.fromPacket がルール由来ヒューリスティックパケットを OBSERVED 扱いし、確認済み記憶への保存を許可する | new |
| F-011 | medium | 長期記憶 | MemoryArchive.search のフォールバック全走査が、salient候補がフィルタで除外された場合に実行されない | new |
| F-018 | medium | 長期記憶 | 1文字の非数字漢字クエリ（例: 『鍵』）が長期記憶検索でヒットしない | new |
| F-006 | low | 視覚認識 | PerceptionRules の lowHealth / bossWarning が部分一致で誤発火する | mid, new |
| F-015 | low | 視覚認識 | 英語の勝敗語彙の穴: 『YOU LOST』を検出せず、『LOSE YOURSELF』を敗北と誤検出 | mid, new |
| F-016 | low | 視覚認識 | 日本語の否定形を無視: 『クリアできなかった』を勝利、『負けなかった』を敗北と判定 | mid, new |
| F-017 | low | 人格 | 通常人格の PersonaLines に『応援していますの。』などお嬢様口調が1箇所残る | mid, new |
| F-008 | info | 人格 | ドキュメントの『53 animations』に対し、一意なアニメーションIDは52件（sadが重複） | mid, new |
| F-019 | info | アプリの安定性 | タスクで参照指定された Android Phase 10 がリポジトリに存在しない | all |

## 7. 未検証事項

- **実機発熱・温度制御**: 実機 (Motorola edge 40 等) での連続稼働の発熱。仮想時間では測定不能。
- **電池消費**: 画面取得・VAD/ASR/YAMNet・オーバーレイ描画を含む実電池消費。
- **描画負荷・FPS・メモリ(PSS)**: WebPマスコット/ベランダ描画のGPU負荷、フレーム時間、実プロセスのPSS/ネイティブメモリ。
- **実カメラ/動画の視覚認識精度**: 商用ゲーム・実映像での ScreenChangeAnalyzer / VisualStats / ML Kit OCR の精度。合成グリッドのみ実測。
- **実音声のVAD/ASR精度**: Silero VAD/SenseVoice のネイティブ実行、実マイク・BGM混合時のCERや遅延。スクリプトProviderのみ実測。
- **実DeepSeek APIの品質・費用・レイテンシ**: 有料API追加利用は禁止のため未実行。費用は価格表による推計、会話品質は代理評価。
- **実Android SQLiteの容量・起動時間**: 同スキーマのデスクトップSQLiteによる代理計測のみ。Room/Android SQLiteの実測ではない。
- **Astra封印評価**: 封印データへのアクセスは禁止のため未実施。Stage 3独立評価の封印結果も扱わない。
- **実機での権限取り消し・画面ロック・DRM音声**: PlaybackGate等の純Javaゲートは実測したが、OS/MediaProjectionの実挙動は未検証。
- **既存ユニットテスト/計装テストの再実行**: Gradle/Android SDK・エミュレータでの既存テスト再実行は本ランナーの対象外 (Java harnessで独立検証)。
- **Phase 10**: 2026-12-19時点のリモートブランチ・全履歴・タグに Phase 10 は存在しない。評価不能。

## 8. 回帰テスト（本ラボの自己テスト）

- 本ラボ自己テスト: 11/11 合格
- 既存アプリのユニット/計装テスト再実行: 未実施（Gradle/Android SDK/エミュレータでの既存テスト再実行は本ランナー対象外。既存テストの変更・実行は行っていない）
- 詳細: `results/regression_tests.json`

