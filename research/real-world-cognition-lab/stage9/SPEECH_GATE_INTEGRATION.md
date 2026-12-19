# Stage 9 自発発話ゲート・身体表現統合（SPEECH_GATE_INTEGRATION）

- 対象: Phase 13 / Stage 8 連携 `SpontaneousSpeechGate`（627 パラメータ 3-way MLP: IGNORE / SILENT_EMBODIED / SPEAK）＋ `EmbodiedBody` 事前フィルタ。成果物は commit `5f7cd87` / `4e84057` の `spontaneous-speech-gate/` を `gate/` に取得して利用（Stage 9 で新規学習はしない）。
- 評価データ区分: (A) 既存 `independent_eval.csv` 2,500 シナリオは **合成データ**（manifest に `synthetic: true`, `device_or_human_data: false` と明記）。(B) Stage 9 統合トレースへの 22 特徴写像は **構築シミュレーション**（Stage 9 offline 検出器出力 + mock API budget + 近似クールダウン）。どちらも実機・実ユーザー GT ではない。有料 API 呼び出し 0（固定応答・mock 予算のみ）。

## 1. 22 特徴の入出力契約と Stage 9 写像
- 入力 22 次元（`gate/features.py` の順序）: `visual_event_score, scene_transition, audio_cue_conf, audio_available, media_dialogue, occ_intensity, occ_arousal, occ_valence_abs, expectation_gap, foreshadow_payoff, prediction_event, truth_correction, user_speaking, tense_scene, activity_video, activity_game, activity_reading, recency_norm, utterance_load_10m, embodied_ready, evidence_duplicate, budget_ok`。
- 出力: 3-way 確率 + safety guard（evidence_duplicate=1 → IGNORE、user_speaking=1 の SPEAK → IGNORE/SILENT、budget_ok<0.15 の SPEAK → IGNORE/SILENT）。閾値は重み JSON の temperature 0.5 で固定（再学習なし）。

| 特徴群 | Stage 9 での扱い | 実装 |
|---|---|---|
| `visual_event_score` | **実測** | S9-CNN の直近1.5秒ウィンドウ最大確率（0..1） |
| `audio_cue_conf` | **実測** | S9 音響生徒の直近5秒窓 top1 確率 |
| `audio_available` | **実測** | 音響窓が処理済みなら 1.0 |
| `media_dialogue` | **実測proxy** | SenseVoice ASR 転写が直近10秒に20文字以上あれば 1.0 |
| `activity_video/game/reading` | **既知設定** | 映画タイムラインは video=1、game/reading=0 |
| `tense_scene` | **近似proxy** | max(visual_event_score, audio_cue_conf)（本来は Phase 13 tension） |
| `recency_norm`, `utterance_load_10m`, `embodied_ready`, `evidence_duplicate`, `budget_ok` | **シミュレーション** | ゲート決定ループで状態更新（発話からの経過秒/90、直近10分発話数/8、EmbodiedBody 4.2秒クールダウン、同一 evidence 30秒重複、mock 予算 .02/SPEAK） |
| `scene_transition` | **欠損→0固定** | Stage 9 統合では HGB8 scene proxy を接続していない |
| `occ_intensity`, `occ_arousal`, `occ_valence_abs`, `expectation_gap`, `foreshadow_payoff`, `prediction_event`, `truth_correction` | **欠損→0固定** | Phase 13 認知層がこのオフライン評価に未接続 |
| `user_speaking` | **欠損→0固定** | マイク/VAD 入力なし（映画視聴タイムラインのため安全側0だが、実環境では必須） |

## 2. (A) 独立合成シナリオでの再現（2,500件; 期待ラベル IGNORE 1159 / SILENT_EMBODIED 921 / SPEAK 420）
| 方式 | accuracy | macro-F1 | SPEAK率 | unsafe SPEAK率（user_speaking/duplicate/低予算） |
|---|---:|---:|---:|---:|
| LEGACY heuristic | .5616 | .4888 | .5112 | .0340 |
| DISTILLED raw | **.8356** | **.8325** | .2428 | 0.0 |
| DISTILLED + safety guard | **.8356** | **.8325** | .2428 | 0.0 |
- カテゴリ別（guarded）: long_quiet .9278（macro-F1 .6163）/ unseen_scene .8380（.8256）/ conflicting_emotion .7560（.6682）/ foreshadow_payoff .8000（.7637）/ game_comeback_win .7233（.6988）。合成シナリオ上では DISTILLED が LEGACY より大きく良好で、guard は unsafe SPEAK を 0 にする。

## 3. (B) Stage 9 統合トレース写像シミュレーション
| タイムライン（フレーム数） | 方式 | SPEAK/min（mock API） | important フレームの SPEAK率 | important 非IGNORE率 | quiet SPEAK率 | 誤検出視覚フレームの非IGNORE率 | 誤検出音響フレームの非IGNORE率 | Embodied反応/min | 事前フィルタで棄却 |
|---|---|---:|---:|---:|---:|---:|---:|---:|---:|
| 15min Sintel (1,776) | LEGACY | 2.905 | .1063 | .5316 | 0 | .9538 | .169 | 0.743 | 242 |
| | DISTILLED(raw/guarded) | **0.000** | **0.000** | .0431 | 0 | .8769 | .262 | 0.878 | 409 |
| 30min HGF (3,600) | LEGACY | 1.433 | .0375 | .5234 | 0 | .9210 | .247 | 0.867 | 794 |
| | DISTILLED | **0.000** | **0.000** | .0576 | 0 | .9210 | .672 | 1.100 | 2,162 |
| 60min Night (7,200) | LEGACY | 0.717 | .0227 | .5003 | 0 | .8935 | .201 | 0.900 | 1,262 |
| | DISTILLED | **0.000** | **0.000** | .0539 | 0 | .8811 | .483 | 0.983 | 3,067 |
| 蒸留 vs LEGACY | 3本すべて | API削減 **100%** | 機会損失 **100%** | — | 差分0 | — | — | 反応は −.09〜−.27（増加） | — |

### 解釈（重要な失敗）
- **DISTILLED は SPEAK を一度も出さなかった**: 22 特徴のうち Phase 13 認知特徴 7 個と scene_transition / user_speaking が 0 固定のため、学習済み MLP の SPEAK 出力が閾値に届かない。API 呼び出し削減 100% は「全抑制」であり、**重要な発話機会の 100% を失う**。合成独立評価（A）の高精度は、実パイプラインに Phase 13 特徴を供給できて初めて意味を持つ。**Stage 9 時点では DISTILLED を本番有効化すべきでない**。
- **LEGACY も重要な機会の SPEAK 率は 2–11%** と低く、誤検出視覚フレームの 89–95% を非IGNORE（主に SILENT_EMBODIED）として扱う。**知覚の誤検出が身体反応へ伝播するリスク**が高い（視覚イベントスコアが高ければゲートは誤りを識別できない）。誤検出の抑制は上流の視覚校正・イベント選別（Phase 6）で行う必要がある。
- **EmbodiedBody 事前フィルタ**（min interval 20秒、同一ヒント 60秒、4.2秒 cooldown）は LEGACY で 242/794/1262 件を棄却し、反応過多を抑制。ただし DISTILLED は SILENT_EMBODIED が増え、反応回数は LEGACY よりやや多い。evidence_duplicate は同一 GT evidence のみ重複判定し、誤検出フレームは個別IDのため抑制されない。
- **SHADOW モード**: LEGACY の判断・API 呼び出しはそのままに、DISTILLED の判断とカウンタのみ記録する設計（`gate/INTEGRATION_HANDOFF.md`）。Stage 9 の結果から、SHADOW で Phase 13 特徴が欠損しないことを実機ログで確認してから DISTILLED へ昇格する段階的導入が妥当。`user_speaking` と予算 `budget_ok` は fail-closed を維持する。
- 出力・記録は数値特徴と opaque evidence ID のみ（生テキスト/画像を保存しない Stage 8/13 仕様に整合）。mock API のためコストは 0 CU・0 円。

## 4. Stage 9 結論と Android 統合への申し送り
1. **採用**: SpontaneousSpeechGate の数値モデル・safety guard・SHADOW 記録・EmbodiedBody 事前フィルタ（コード/重みは自前成果物、追加学習不要）。
2. **条件付き**: LEGACY はデフォルト維持。DISTILLED は Phase 13 の `OccAppraisal` / `NarrativeUnderstanding` / `TruthMaintenanceLayer` / `WorldModelSession` / `scene_transition` / `user_speaking`（Silero VAD 等）を実測接続し、Stage 9 統合トレースで同一形式の再評価が通るまで無効。
3. **不採用（現時点）**: 欠損特徴の0埋めで DISTILLED を有効化すること、誤検出をそのまま身体反応へ通すこと、有料 API 呼び出しをテストで行うこと。
4. 未検証: Android 実機での動作・レイテンシ、実ユーザーのマイク発話、同意撤回/停止フロー。Stage 8/13 の Java テストと仕様を継承し、Stage 9 では実装変更を行っていない。
