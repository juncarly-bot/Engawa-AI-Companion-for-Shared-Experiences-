# EMBODIED_DIVERSITY_REPORT — Phase 14 身体反応の多様性・自然切替

- **対象:** Phase 12 `EmbodiedBody`（既存 53 ID・シップ済みクリップのみ、新規素材なし）と自発発話 `SILENT_EMBODIED` ヒントの接続。
- **制約:** 新規アニメーション ID・画像/音声素材を追加しない。瞬き・呼吸・微細視線・`idle_alive` は既存の身体アイドル経路の別枠として維持し、本スケジューラからは生成しない。有料 API 0、GPU なし、既存研究ブランチ不変更。
- **重要な前提:** 活動別目標回数（下表）は**設計仮説**であり、実機でのユーザー体感・自然さ・心理評価で検証されていない。オフライン評価のイベント列も合成セッション（`phase14_embodied_eval.py`）であり、実利用ログではない。無意味な動作を生成しないこと（COOLDOWN_PRESENCE では可視クリップを出さず、既存の瞬き・呼吸・視線に委譲）を優先した。

## 1. 比較した 6 方式

| 方式 | 設定（`phase14_embodied_metrics.json#configs`） | 要約 |
|---|---|---|
| `none` | 追加抑制なし。SILENT_EMBODIED ヒントをそのまま旧来マップで再生 | ベースライン（連続同一動作が発生） |
| `fixed_20s_60s` | 最小間隔 20 秒＋同一ヒント 60 秒ロック | 固定間隔・固定ロック |
| `activity_cooldown` | 活動別間隔: game 5s / video 5s / reading 5s / study 35s / idle 5s / unknown 30s | 活動別クールダウンのみ（調整値） |
| `intensity_cooldown` | 感情強度に基づく基準間隔 5 秒 | 強度比例のクールダウン |
| `same_action_only` | 同一アクション 30 秒ロックのみ | 同じ動作だけを抑制 |
| **`natural_switching`** | **活動別間隔: game 5s / video 5s / reading 30s / study 45s / idle 15s / unknown 30s** ＋ **文脈順ヒント選択（v2）** ＋ **互換既存クリップのローテーション** | 本命。同一ヒント内でクリップを順次切替、COOLDOWN_PRESENCE は可視クリップなし |

設計仮説の活動別目標（回 / 10 分）: **ゲーム 25–50、アニメ/動画 15–35、読書 5–15、勉強 3–10、待機 5–15**（`targets_per_10min`）。`unknown` は目標外。

### 1.1 調整（`tuning_eval` のみ）

`natural_switching` の活動別間隔は `tuning_eval` 上で目標内に収まるよう選び、`final_eval` は凍結後に評価した。調整ログ（抜粋）:

| 活動 | 選択間隔 | tuning rate /10min | 目標内 |
|---|---:|---:|---|
| game | 5 s | 45.30 | ✔ |
| video | 5 s | 29.63 | ✔ |
| reading | 30 s | 9.23 | ✔ |
| study | 45 s | 6.39 | ✔ |
| idle | 15 s | 10.70 | ✔ |

`activity_cooldown` は game 6.87 / video 6.59 で目標未達（間隔 5 秒でも固定クールダウンだけではゲーム/動画の低頻度問題を解けない）、`intensity_cooldown` も game 6.87 / video 6.59、`same_action_only` も game 13.95 / video 15.0 で目標未達だった。`natural_switching` は「文脈に合うヒントを選び、必要なときだけ既存クリップをローテーションする」ことで全 5 活動を同時に目標内へ入れた。

## 2. 最終評価（`final_eval`、パラメータ凍結後）

| 方式 | game | video | reading | study | idle | 目標達成 | 受理 action | 感情/文脈整合率 | 最大連続同一クリップ | 最大連続同一ヒント |
|---|---:|---:|---:|---:|---:|---|---:|---:|---:|---:|
| `none` | 45.9 | 38.4 | 50.6 | 53.1 | 30.1 | 1/5 | 1,028 | 0.9207 | 62 | 62 |
| `fixed_20s_60s` | 5.8 | 6.3 | 7.2 | 7.4 | 6.2 | 3/5 | 176 | 0.8966 | 7 | 7 |
| `activity_cooldown` | 5.8 | 6.3 | 8.0 | 6.3 | 7.2 | 3/5 | 177 | 0.8986 | 7 | 7 |
| `intensity_cooldown` | 5.8 | 6.3 | 8.0 | 8.3 | 7.2 | 3/5 | 185 | 0.9028 | 7 | 7 |
| `same_action_only` | 11.8 | 14.5 | 20.2 | 19.3 | 13.9 | 1/5 | 424 | 0.8688 | 12 | 12 |
| **`natural_switching`** | **42.87** | **33.54** | **9.40** | **6.61** | **10.04** | **5/5** | 406 | **1.0000** | **2** | 60 |

`natural_switching` の `unknown` は 9.12/10min（目標外）。`tuning_eval` の `natural_switching` は game 45.3 / video 29.63 / reading 9.23 / study 6.39 / idle 10.7、actions 407、alignment 1.0、max same clip 2、max same hint 61 で、final と同傾向だった。

### 2.1 locked 5f7 独立評価（読取のみ・参考値）

| 方式 | game | video | reading | study | idle | 受理 action | 整合率 | 最大連続同一クリップ | 最大連続同一ヒント |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| `none` | 64.4 | 50.3 | 52.8 | 0.0 | 32.3 | 1,021 | 0.9179 | **181** | 181 |
| `fixed_20s_60s` | 7.2 | 9.4 | 6.6 | 0.0 | 5.0 | 138 | 0.8932 | 18 | 18 |
| `activity_cooldown` | 7.2 | 10.0 | 7.0 | 0.0 | 5.4 | 145 | 0.8609 | 18 | 18 |
| `intensity_cooldown` | 7.2 | 10.0 | 7.0 | 0.0 | 5.4 | 145 | 0.8609 | 18 | 18 |
| `same_action_only` | 15.4 | 36.9 | 17.2 | 0.0 | 10.6 | 369 | 0.8021 | 34 | 34 |
| **`natural_switching`** | 64.4 | 40.4 | 9.1 | 0.0 | 9.4 | 456 | **1.0000** | **2** | 52 |

**失敗・未達の明記:** locked 5f7 には **study イベントが 0 件**で、game / video は目標範囲を超える（データ分布由来）。locked では `natural_switching` の目標達成は reading と idle のみであり、このデータだけで全活動目標を主張しない。一方、`none` で発生していた **181 回連続の同一クリップ**は `natural_switching` で最大 2 回まで下がった。

## 3. `natural_switching` の内訳（final_eval）

- **ヒント内訳:** ATTENTIVE_TENSE 66、NOD_LISTENING 29、SURPRISE_GLANCE 195、QUIET_EMPATHY 116（計 406）。
- **クリップ内訳（11 種・すべて既存 ID）:** `tense` 35、`nervous` 31、`nod` 15、`curious_lean` 78、`surprise` 64、`look_around` 67、`emotional_silence` 32、`moved` 23、`book_sad` 30、`book_react` 20、`read` 11。
- **活動別:** unique clips は game 9 / video 9 / reading 7 / study 5 / idle 9 / unknown 3。最大連続同一クリップは game・video・idle で 2、reading・study・unknown で 1。最大連続同一ヒントは game 60 / video 32 / reading 16 / study 11 / idle 2 / unknown 38。整合率は全活動 1.0（406/406）。
- **改善点:**
  - **181 回連続:** `none`/locked の 181 連続に対し final 最大 2。同一ヒントが続く場面でも互換クリップを順に切り替える。
  - **NOD 不足:** 文脈順 `tense > dialogue(mediaDialogue) > reading > surprise > empathy > presence` により、会話シーンで NOD_LISTENING が 29 件成立し `nod`/`curious_lean` を交互に使用。ただし SURPRISE_GLANCE は依然 195 件で最多（ゲーム/動画の期待ギャップ・覚醒が高いイベント分布による）。SURPRISE を無理に減らすより文脈整合を優先した。
  - **SURPRISE 偏り:** v1 では「期待ギャップ/覚醒 → SURPRISE」が読書・会話より先に評価されていた。v2 では reading（QUIET_EMPATHY）と mediaDialogue（NOD_LISTENING）を先に評価し、final/locked で整合率 1.0。
  - **QUIET_EMPATHY 不適切割当:** 読書/勉強では `book_react`/`book_sad`/`emotional_silence`（study は `read`/`book_react`）のみ、非読書の強感情には `emotional_silence`/`moved`/`book_sad` を使う。読書・勉強文脈で無関係な `surprise` 等を割り当てない（final の reading 7 種・study 5 種はすべて互換候補）。
  - **感情競合の整合:** 文脈優先と `intensity>=.65` による SURPRISE 候補順（高時 `surprise` 先頭、低時 `curious_lean` 先頭）で、final 整合率 1.0。
- **限界:** 最大連続同一ヒントは 60（game）で残る。これは同じ状況で同じヒントを出すこと自体は意味があるため許容し、可視クリップの連続（2 以下）を抑える設計とした。完全な多様性（例: 同一ヒント 60 秒ロック）はゲーム/動画の目標回数と両立しなかった。刺激への慣れ・飽和は実機で未検証。

## 4. Java 実装とテスト

- **`EmbodiedReactionScheduler`（新規、純 Java）:** `activityKey`（日本語/英語/不明）、`cooldownMs`（game 5,000 / video 5,000 / reading 30,000 / study 45,000 / idle 15,000 / unknown 30,000 ms）、`intensity`（0.4*occIntensity + 0.3*occArousal + 0.3*max(occValenceAbs, expectationGap)）、`clipOptions`（ヒント×活動の互換既存 ID リスト。COOLDOWN_PRESENCE/NONE は空）、`emotionFor`、`offer(features, activity, nowMs)`（活動別クールダウンとヒント別バリアントカウンタでローテーション）。`reset()` で状態クリア。
- **`SpontaneousEmbodiedBridge` 拡張:** 既存の `deliver` / `animationFor` / `evidenceId` は不変。DISTILLED の `SILENT_EMBODIED` のみを受け取る `deliverScheduled` と、スケジューラを統合した `deliverNaturally(...)` を追加。LEGACY/SHADOW/SPEAK/IGNORE/未知クリップ/存在しないエンジンは拒否し、`EmbodiedBody` に一切イベントを送らない。`evidenceId` は `speech-gate:<hint>:<4秒バケット>` で生テキストを含まない。
- **封印状態:** 現行製品経路は LEGACY 既定・`DISTILLED` 到達不能のため、`EmbodiedReactionScheduler` と `deliverNaturally` は本番の `MuseOverlay` から呼ばれない（封印候補）。既存の `EmbodiedBody` の瞬き・呼吸・微細視線・`idle_alive` 経路は変更していない。
- **テスト（`EmbodiedReactionSchedulerTest` 9 件、すべて成功）:**
  - 調整間隔定数・`activityKey` 全マッピング・`cooldownMs`。
  - 全候補クリップが既存 `EmbodiedBody` ID かつ `AutonomyPersona.ALL_ANIMATIONS` に存在し、`EmbodiedBody.catalog()` が **53 ID のまま**（新規 ID/素材なし）、`idle_alive` はスケジューラ候補に含まれず既存経路に残る。
  - 活動別クールダウンの境界（`cooldown-1` 拒否、`cooldown` 受理）、活動間の独立性、COOLDOWN_PRESENCE がクールダウンを消費しないこと。
  - ヒント別ローテーション（tense↔nervous、nod↔curious_lean、book_react→book_sad→emotional_silence、read↔book_react、emotional_silence→moved→book_sad、surprise/curious_lean/look_around の強度別順序）。
  - 読書連続 200 回で同一クリップの連続 0（3 種を巡回、199 回変化）。
  - `deliverNaturally` が DISTILLED SILENT のみ受理し、SHADOW/LEGACY/SPEAK/COOLDOWN_PRESENCE/未知クリップ/ヌルを拒否、クールダウンとローテーションが実エンジン（HYBRID/B）に反映されること。
- **Phase 14 仮想 72 時間テスト（`Phase14LongRunTest`）:** 5 秒ステップ 51,840 回でスケジューラを駆動し、受理 10,588 件・既存クリップ 9 種・ヒント 4 種・未知 ID 0。`idle_alive` は生成されない。

## 5. 再現方法

```powershell
cd engawa/tools/phase14
python phase14_embodied_eval.py   # phase14_embodied_metrics.json を再生成（CPUのみ）
```

`phase14_embodied_eval.py` は既存 `spontaneous-speech-gate/evaluation/independent_eval.csv` を locked 参考値として読むだけで変更しない。Java 側テストは `:app:testDebugUnitTest --tests dev.muse.plus.EmbodiedReactionSchedulerTest`（および `Phase14LongRunTest`）。
