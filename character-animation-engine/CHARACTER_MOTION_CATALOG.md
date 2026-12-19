# キャラクター動作カタログ (Phase 2)

Phase 2 は **新規の原画・外部素材・有料素材を一切追加していない**。ここに載るすべての動作は、既存の 27 表情スタイル（Stage 2 の 27 WebP）と 54 動作定義（53 レガシー ID + 内部 `sad_extra`）を、時間エンベロープ・層合成・手続き型二次運動で駆動する。

- 出典データ: `engine.js` の `STYLES`, `ACTIONS_53`, `EMOTION_SPECS`, `HUMOR_ROUTINES`, `DEMO_SCENARIOS`（Java の `CharacterRigState.STYLES`, `Action53Bridge`, `EmotionDynamics.SPECS`, `HumorRoutines.ROUTINES` と同等）
- 生成済み一覧: `measurements/catalog_summary.txt`, `measurements/catalog_tables.md`
- アセット条件: 東北イタコ © 株式会社 SSS LLC、非公式・非商用。`ASSET_LICENSE.md` を維持。

## 1. 27 表情スタイル（13 値ベクトル）

`idle, curious, angry, confused, pout, smug, blink, blush, cry, excited, focus, happy, laugh, laugh_big, relaxed, sad, serious, shy, sleep, sleepy, surprise, surprise_mild, talk_large, talk_small, tear, think, worry`

- 各スタイルは Stage 2 `portrait.js` の 13 値（開眼量、目の傾き、眉の傾き・高さ、虹彩倍率、注目方向、口角・幅・開き、紅潮、涙、左右差）を目標値として持つ。
- Phase 2 で `blink` / `sleep` / `sleepy` 等の瞬き・眠気系も含め全 27 を維持。
- `talk_small` / `talk_large` は口形状スタイル（口パク保護と組み合わせ）。

## 2. 54 動作定義（53 レガシー ID + `sad_extra`）

- `mode = rig`: 連続リグ（表情リグ + 身体/頭/耳オフセット + エンベロープ）で駆動。
- `mode = passthrough_fallback`: 遮蔽・横顔・画面端などのポーズは原画パススルーを通知（`PASSTHROUGH_ORIGINAL`）。JS デモでは `rig` と同様にリグへ写像されるが、製品側では既存ポーズ画像を維持する契約。
- 空欄のオフセットは 0。`pack` は base 16 定義 / extra 38 定義。
- `Action53Bridge.LEGACY_53_IDS` は `sad_extra` を除く 53 ID を返し、製品の 53 アニメーション ID と一致する。

| # | id | pack | mode | emotion | power | sway | bob | tilt | turn | nod | ear |
|---|---|---|---|---|---|---|---|---|---|---|---|
| 1 | pet | base | rig | blush | 0.9 |  | -3 | 4 |  |  | 0.7 |
| 2 | win | base | rig | excited | 1 | 3 | -8 |  |  |  | 0.9 |
| 3 | surprise | base | rig | surprise | 1 |  | -7 |  |  | -5 | 1 |
| 4 | sad | base | rig | sad | 0.85 |  |  | -3 |  | 6 | -0.7 |
| 5 | interesting | base | rig | curious | 0.95 |  |  | 5 | 4 |  | 0.6 |
| 6 | sleep | base | rig | sleep | 1 |  | 3 |  |  | 7 | -0.5 |
| 7 | tea | base | passthrough_fallback | relaxed | 0.8 |  | 1 |  |  |  | 0.2 |
| 8 | read | base | passthrough_fallback | focus | 0.85 |  |  |  |  | 5 | 0.1 |
| 9 | rest | base | rig | relaxed | 0.9 |  | 2 |  |  |  | -0.2 |
| 10 | laugh | base | rig | laugh | 1 | 2 | -5 |  |  |  | 0.6 |
| 11 | music | base | rig | happy | 0.85 | 6 |  | 4 |  |  | 0.5 |
| 12 | tense | base | rig | serious | 0.9 |  | -2 |  |  |  | 0.4 |
| 13 | lose | base | rig | sad | 0.95 |  | 4 |  |  | 8 | -0.8 |
| 14 | walk | base | passthrough_fallback | idle | 0.5 | 8 | -4 |  |  |  | 0.3 |
| 15 | stretch | base | rig | relaxed | 0.8 |  | -9 | -3 |  |  | 0.4 |
| 16 | idle_alive | base | rig | idle | 1 | 1.5 | 0 |  |  |  | 0.1 |
| 17 | victory | extra | rig | excited | 1 |  | -9 |  |  |  | 0.9 |
| 18 | victory_comeback | extra | rig | laugh_big | 1 |  | -10 | 5 |  |  | 1 |
| 19 | victory_double_jump | extra | rig | excited | 1 |  | -12 |  |  |  | 1 |
| 20 | laugh_shoulder | extra | rig | laugh | 0.95 | 3 | -4 |  |  |  | 0.5 |
| 21 | laugh_hard | extra | rig | laugh_big | 1 |  | -6 | -4 |  |  | 0.7 |
| 22 | angry | extra | rig | angry | 0.95 | -2 |  |  |  | -3 | -0.9 |
| 23 | angry_big | extra | rig | angry | 1 |  | -5 |  |  | -5 | -1 |
| 24 | frustrated | extra | rig | pout | 0.95 |  |  | -4 | -5 |  | -0.6 |
| 25 | head_shake | extra | rig | confused | 0.85 | 3 |  |  | 9 |  | -0.3 |
| 26 | sad_extra | extra | passthrough_fallback | sad | 1 |  |  |  |  | 7 | -0.8 |
| 27 | cry | extra | rig | cry | 1 |  | 3 |  |  | 6 | -0.9 |
| 28 | moved | extra | rig | tear | 0.9 |  |  | 2 |  | 2 | 0.2 |
| 29 | emotional_silence | extra | rig | relaxed | 0.75 |  |  |  |  | 2 | -0.1 |
| 30 | startled | extra | rig | surprise | 1 |  | -9 |  | -4 |  | 1 |
| 31 | scared_watch | extra | passthrough_fallback | worry | 0.95 |  | 3 | -3 |  |  | -0.7 |
| 32 | hide_peek | extra | passthrough_fallback | shy | 0.9 | -10 |  |  |  |  | 0.4 |
| 33 | trembling | extra | rig | worry | 1 | 2 | 2 |  |  |  | -0.8 |
| 34 | nervous | extra | rig | worry | 0.8 |  |  |  | -4 |  | -0.4 |
| 35 | curious_lean | extra | rig | curious | 1 |  | -3 | 6 | 5 |  | 0.8 |
| 36 | realization | extra | rig | surprise_mild | 0.95 |  | -5 |  |  | -3 | 0.9 |
| 37 | explain | extra | rig | talk_large | 0.85 |  |  | 3 | 3 |  | 0.4 |
| 38 | debate | extra | passthrough_fallback | serious | 0.9 |  |  |  | 6 |  | 0.3 |
| 39 | nod | extra | rig | happy | 0.7 |  |  |  |  | 8 | 0.3 |
| 40 | book_react | extra | passthrough_fallback | curious | 0.85 |  |  |  |  | 4 | 0.4 |
| 41 | book_sad | extra | passthrough_fallback | sad | 0.85 |  |  |  |  | 6 | -0.6 |
| 42 | dance | extra | rig | happy | 0.95 | 8 | -5 | 5 |  |  | 0.7 |
| 43 | dance_excited | extra | rig | excited | 1 | 10 | -8 | 6 |  |  | 0.9 |
| 44 | music_end | extra | rig | relaxed | 0.85 |  |  |  |  | 3 | 0.1 |
| 45 | head_bob | extra | rig | happy | 0.8 |  | -2 |  |  | 5 | 0.4 |
| 46 | walk_left | extra | passthrough_fallback | idle | 0.6 | -8 | -3 |  |  |  | 0.2 |
| 47 | sit_down | extra | rig | relaxed | 0.8 |  | 8 |  |  |  | 0 |
| 48 | stand_up | extra | rig | idle | 0.8 |  | -8 |  |  |  | 0.3 |
| 49 | look_around | extra | rig | curious | 0.85 |  |  | 3 | 10 |  | 0.6 |
| 50 | tea_hot | extra | passthrough_fallback | surprise_mild | 0.9 |  | -4 |  |  |  | 0.7 |
| 51 | pet_shy | extra | rig | shy | 1 |  |  | -5 | -5 |  | 0.5 |
| 52 | ticklish | extra | rig | laugh | 0.95 | 6 | -4 | 6 |  |  | 0.8 |
| 53 | lifted | extra | passthrough_fallback | surprise | 0.9 |  | -10 |  |  |  | 0.9 |
| 54 | clap | extra | rig | happy | 0.95 | 2 | -4 |  |  |  | 0.6 |

## 3. 20 感情シナリオ（`EMOTION_SPECS` / `EmotionDynamics`）

6 フェーズ: `onset → peak → sustain → release → afterglow → baseline`。
`attack/peak/sustain/release/afterglow` は秒、`V/A` は OCC 数値（valence / arousal）、`stylePower` は基準スタイル強度（最大 1.5 クランプ）。

| id | label | family | style | stylePower | attack | peak | sustain | release | afterglow | V | A |
|---|---|---|---|---|---|---|---|---|---|---|---|
| joy_small | 小さな喜び | positive | happy | 0.75 | 0.18 | 0.15 | 1.2 | 0.7 | 0.8 | 0.55 | 0.45 |
| joy_big | 大きな喜び | positive | excited | 0.95 | 0.14 | 0.2 | 2 | 0.9 | 1.2 | 0.85 | 0.8 |
| comeback_victory | 逆転勝利 | positive | laugh_big | 1 | 0.1 | 0.35 | 2.4 | 1 | 1.5 | 0.9 | 0.95 |
| unexpected_defeat | 予想外の敗北 | negative | sad | 0.95 | 0.35 | 0.2 | 1.8 | 1.1 | 1.4 | -0.8 | 0.35 |
| anger | 怒り | negative | angry | 0.92 | 0.12 | 0.15 | 1.1 | 0.8 | 0.7 | -0.7 | 0.8 |
| disappointment | 落胆 | negative | sad | 0.75 | 0.45 | 0.15 | 1.5 | 1 | 1.2 | -0.6 | 0.3 |
| surprise | 驚き | surprise | surprise | 1 | 0.06 | 0.18 | 0.45 | 0.55 | 0.7 | 0.1 | 0.9 |
| tension | 緊張 | tension | serious | 0.9 | 0.2 | 0.2 | 2.8 | 0.9 | 0.8 | -0.15 | 0.75 |
| relief | 安堵 | calm | relaxed | 0.82 | 0.28 | 0.15 | 1.2 | 0.9 | 1.1 | 0.4 | 0.25 |
| moved | 感動 | negative | tear | 0.9 | 0.55 | 0.25 | 2.4 | 1.3 | 1.8 | 0.2 | 0.45 |
| confusion | 困惑 | curious | confused | 0.85 | 0.25 | 0.15 | 1.3 | 0.85 | 0.8 | -0.1 | 0.45 |
| curiosity | 好奇心 | curious | curious | 0.88 | 0.25 | 0.2 | 1.8 | 0.8 | 0.9 | 0.25 | 0.55 |
| shyness | 照れ | calm | shy | 0.92 | 0.35 | 0.18 | 1.2 | 0.9 | 1 | 0.1 | 0.45 |
| suspicion | 疑い | tension | think | 0.86 | 0.3 | 0.2 | 1.8 | 0.9 | 0.9 | -0.15 | 0.5 |
| joke_idea | 冗談を思いつく | positive | surprise_mild | 0.82 | 0.08 | 0.15 | 0.35 | 0.55 | 0.7 | 0.5 | 0.7 |
| mischievous_smile | いたずらっぽい笑顔 | positive | smug | 0.9 | 0.3 | 0.2 | 1.6 | 0.85 | 1 | 0.45 | 0.5 |
| exasperated | 呆れた反応 | tension | pout | 0.9 | 0.2 | 0.15 | 1.2 | 0.8 | 0.8 | -0.3 | 0.5 |
| prediction_miss | 過去の予想が外れた反応 | negative | confused | 0.9 | 0.14 | 0.18 | 1.1 | 0.95 | 1 | -0.25 | 0.55 |
| focus | 集中 | calm | focus | 0.9 | 0.45 | 0.25 | 3.2 | 1 | 1 | 0.1 | 0.3 |
| quiet_empathy | 静かな共感 | calm | relaxed | 0.8 | 0.65 | 0.25 | 3 | 1.4 | 1.6 | 0.25 | 0.25 |

- 感情の posture は 10 チャンネル（sway, bob, tilt, turn, nod, ear, gazeX, gazeY, browLift, browAngle）のオフセット。手動 `setEmotion` では適用されず、動的エピソード時のみ `intensity` 重みで加算。
- 残差は positive/negative/tension/surprise/calm の 5 系統。次アクションの振幅スケール `reactionScale ∈ [0.65, 1.25]` に影響。
- 詳細は `EMOTION_TO_MOTION_REPORT.md`。

## 4. 10 非言語ユーモア / ツッコミルーティン（`HUMOR_ROUTINES`）

`pre / during / post` はカタログ時刻（秒 × 1000 = ms）。振幅 0.4〜1.15 で身体オフセットとスタイル寄与をスケール。`needsNewArt` は「既存素材では表現できないため将来新規原画が必要な要素」を明示したもので、本フェーズでは制作していない。

| id | label | pre ms | during ms | post ms | styles used | steps | needsNewArt |
|---|---|---|---|---|---|---|---|
| side_glance_pause | 一瞬の沈黙からの横目 | 450 | 650 | 550 | idle, smug, relaxed | 3 | 手を腰に当てる/人差し指を立てる等の腕ポーズや「…」吹き出しは新規原画が必要 |
| exasperated_shake | 呆れた顔と小さな首振り | 200 | 950 | 750 | pout, relaxed | 5 | 肩をすくめる/ため息マークは新規原画が必要 |
| frozen_fail | 予想外の失敗で固まる | 80 | 620 | 750 | surprise, worry | 2 | 全身の硬直ポーズや漫画的「ガーン」背景は新規原画が必要 |
| look_away_laugh | 視線を外してから笑う | 350 | 900 | 750 | shy, smug, laugh, happy | 4 | 口元を隠す手や肩を揺らす腕の動きは新規原画が必要 |
| idea_spark | 思いついた瞬間に表情が変わる | 120 | 400 | 480 | surprise_mild, happy | 2 | 電球アイコンや指を鳴らす手の原画は新規が必要 |
| smug_pride | 得意げな表情 | 200 | 850 | 750 | smug, relaxed | 2 | 腕組みや胸を張る全身ポーズは新規原画が必要 |
| wry_chuckle | 冗談を言った後の含み笑い | 150 | 800 | 650 | smug, laugh, happy | 3 | 肩を震わせる腕・口元を隠す手は新規原画が必要 |
| silent_tsukkomi | 言葉を使わないツッコミ | 220 | 780 | 650 | pout, relaxed | 5 | 手刀ツッコミ・指差し・呆れマークは新規原画が必要 |
| awkward_pause | 予想が外れた際の気まずさ | 250 | 950 | 800 | confused, worry, shy | 3 | 後ろ頭を掻く手・冷や汗マークは新規原画が必要 |
| inside_joke_smile | 内輪ネタを思い出したような微笑み | 300 | 950 | 850 | relaxed, happy | 3 | くすっと笑う口元を隠す手は新規原画が必要 |

- 全ルーティンは既存の 27 表情と 54 動作・視線・眉・耳・身体チャンネルの組み合わせのみで構成。
- 詳細と評価は `NONVERBAL_HUMOR_REPORT.md`。

## 5. 4 共同体験デモシナリオ（30〜60 秒）

| ID | タイトル | 長さ | 背景 / アクセント | シーン構成（要約） | 主なイベント |
| --- | --- | --- | --- | --- | --- |
| `game_coplay` | A. ゲーム共同プレイ | 38 秒 | `#171522` / `#7dd3fc` | 通常プレイ → 緊迫 → ピンチ → ツッコミ → 逆転への手応え → 逆転勝利 → 喜びの余韻 | `idle_alive`, `tense`, emergency `surprise`, `trembling`, `exasperated_shake`, `frustrated`, `smug_pride`, `comeback_victory`, `victory_comeback`, `idea_spark`, `clap`, `laugh_shoulder` |
| `anime_coview` | B. アニメ共同鑑賞 | 40 秒 | `#141923` / `#e879a0` | 静かな鑑賞 → 人物への関心 → 伏線に気づく → 疑い → 予想外の展開 → 感動 → 余韻 | `curious_lean`, `idea_spark`, `nod`, `look_around`, `side_glance_pause`, emergency `surprise`, `startled`, `moved`, `inside_joke_smile`, `emotional_silence` |
| `study_focus` | C. 勉強共同体験 | 38 秒 | `#151b18` / `#a7f3d0` | 読書中の静かな見守り → 集中 → 問題を解けず困惑 → 理解した瞬間の喜び → 励まし → 静かな状態へ復帰 | `book_react`, `read`, `nod`, `nervous`, `awkward_pause`, `idea_spark`, `realization`, `clap`, `rest`, `emotional_silence` |
| `humor_inside_joke` | D. ユーモア・内輪ネタ | 34 秒 | `#1d1722` / `#fbbf24` | ユーザーの失敗 → 一瞬の間 → 呆れ → ツッコミ → 笑顔 → 内輪ネタの微笑み → 平常状態への復帰 | emergency `surprise`, `side_glance_pause`, `exasperated`, `exasperated_shake`, `frustrated`, `silent_tsukkomi`, `head_shake`, `look_away_laugh`, `joy_big`, `laugh_shoulder`, `inside_joke_smile`, `wry_chuckle`, `emotional_silence` |

各シナリオは 7 シーン程度・10〜21 イベント・7 本の字幕行を持ち、全時間で口パク包絡が決定的に生成される。生データは `demos/phase2/<id>_events.json`、`catalog.json` を参照。

## 6. チャンネル一覧（8 独立 + 拡張）

| # | チャンネル | スプリング目安 | 範囲（出力クランプ） | 制御元 |
| --- | --- | --- | --- | --- |
| 1 | 表情（13 値スタイル） | k=70, c=13 | スタイル定義範囲 | 感情・ルーティン・アクション・緊急・手動 |
| 2 | 瞬き | タイマー/手動 | 0..1 | シード付き自動、手動 `blinkNow` |
| 3 | 口パク | k=140, c=16 | 0..1（開口は最大 14 + 保護 9.5） | `setTalkLevel`、シナリオ包絡、アダプタの `talk_small/talk_large` |
| 4 | 視線 | k=110, c=12 | ±9（サッケード ±1.3/±0.8） | 層オフセット、外部 target、サッケード |
| 5 | 眉 | k=85, c=13 | ±8 / ±12 | 感情 posture、ルーティン、直接 target |
| 6 | 耳 | k=90, c=11 | ±1.5 (+twitch) | アクション/感情/ルーティン |
| 7 | 髪 | k=42〜55, c=6.5〜7.5 | ±10 / ±8 | 二次運動（速度 + 微風） |
| 8 | 身体・頭 | k=45〜65, c=9〜11 | sway ±18, bob ±20, tilt ±14, turn ±14, nod ±14 | アクション/感情/ルーティン/緊急 |
| 拡張 | リボン | k=36〜44, c=6.0〜6.5 | ±8 / ±7 | 髪に遅れる二次運動 |
| 拡張 | 舞台配置 | k=45〜50, c=10〜11 | x/y ±64、scale 0.8..1.25 | `setStageTransform` / シナリオ `stage` イベント |

## 7. 新規原画が必要な未実装要素（本フェーズ対象外）

- 手・腕のジェスチャー（腰に手、人差し指を立てる、口元を隠す、手刀ツッコミ、指差し、腕組み、後ろ頭を掻く、肩をすくめる、指を鳴らす）。
- 漫画的記号（「…」吹き出し、電球アイコン、呆れマーク、冷や汗マーク、ガーン背景、ため息マーク）。
- これらは `needsNewArt` に明記し、**既存の表情・視線・眉・耳・身体・髪の動きで近似**するに留めた。新規素材制作には別途権利確認と原画予算が必要。
