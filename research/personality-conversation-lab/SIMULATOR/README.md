# SIMULATOR：独立会話判断シミュレーター

Engawa の人格・会話方針・記憶・予測・発話タイミングを、**有料 API なしで独立に実行・比較・検証**するための Python 標準ライブラリのみのシミュレーターです。Android のコードには依存せず、`research/personality-conversation-lab/` の中だけで動作します。

- 実行環境: Python 3.10+（検証環境 Python 3.15.2、Windows）。外部パッケージ不要。
- 有料 API: 0 回。HTTP クライアント・API キー処理は持ちません。
- 乱数: 固定シードのハッシュ選択のみ。実行ごとに同一結果（決定論的）。

---

## 1. ファイル構成

| ファイル | 役割 |
|---|---|
| `common.py` | 共通定数・正規化・bigram Jaccard・トークン推定・質問/称賛/依存/メタ漏洩/読み上げ検出・Phase 9 設定値 |
| `baseline_prompts.py` | Phase 9 のプロンプト定数（監査対象から抽出）とプロンプト予算用ビルダー |
| `scenarios_common.py` | シナリオ著者用ヘルパー、カテゴリ定義、`finalize`（seq・checks 生成） |
| `scenarios_part1.py` / `scenarios_part2.py` | 17 カテゴリ × 5 バリエーションの著者作スロットとイベントビルダー |
| `build_scenarios.py` | 425 シナリオを `SCENARIOS/scenarios.jsonl` と manifest に生成、構造検証 |
| `memory.py` | 新方式 `MemoryRecord` / `MemoryStore`: スコープ、`supersede` 訂正、クールダウン、検索スコア |
| `stance.py` | 新方式 `StanceLedger`: 証拠台帳、ベイズ事後、改訂連鎖、ユーザー圧力の非証拠化 |
| `nlg_new.py` | 新方式のモック実現器（意図別候補、保留、返答、記憶参照、沈黙再交流） |
| `personality_lab.py` | 新方式エージェント: L0–L9 状態、ゲート、予算、保留、訂正、予測・疑問、affect、状態エクスポート |
| `baseline_phase9.py` | Phase 9 ベースライン抽象エージェント: v3 ゲート・トピックバッファ・CoViewingDirector・台帳・チャット経路の断絶を再現 |
| `runner.py` | 1 シナリオを 1 エージェントで実行し、行動列と状態を返す |
| `metrics.py` | シナリオ単位の自動評価指標と発話単位詳細を計算 |
| `evaluate.py` | 425 シナリオ × 両エージェントを実行し、`EVALUATION_RESULTS.csv`、`results/per_scenario.csv`、`results/utterances.csv`、`results/summary.json` を出力 |
| `longitudinal.py` | 365 日連続状態の縦断シミュレーション、`results/longitudinal.json` / `.csv` を出力 |
| `prompt_eval.py` | 8 用途のプロンプト予算比較・ライブラリ契約検証、`results/prompt_budget.*` を出力 |
| `schema_lite.py` | 依存なし JSON Schema サブセット検証器 |
| `tests/test_simulator.py` | 21 テスト（シナリオ、プロンプト、状態スキーマ 425 件、会話政策、依存安全、縦断、決定性、評価スモーク） |
| `examples/personality_state.example.json` | 新方式の状態エクスポート例（`CR-V1-D7`） |
| `tests` 実行 | `python -m unittest discover -s SIMULATOR/tests -p "test_*.py" -v` |

---

## 2. 実行フロー

```
scenario(JSON)
   │
   ├─ baseline: Phase9BaselineAgent
   │     ├─ v3 風スコア（0.45 imp + 0.25 sal + 0.15 surprise + 0.15 outcome）
   │     ├─ クールダウン 20.0026 × 1.9^ unanswered（outcome は 13.3995 秒例外）
   │     ├─ 10分5件上限、読書/勉強ペナルティ、夜間静黙、台詞中・緊張中ブロック
   │     ├─ トピックバッファ（TTL 1225.7 秒、固定接頭辞、ユーザーターン非クリア）
   │     ├─ CoViewingDirector 風の書き出し/類似反復 → 身体化
   │     ├─ StanceLedger（台帳改訂はするがチャット返答には渡らない）
   │     └─ 予測結果・改訂の記録と結果記憶
   │
   ├─ new: PersonalityLabAgent
   │     ├─ L6/L7 減衰、L3 証拠 ingest、L5 予測・疑問、L4 記憶
   │     ├─ 候補生成（nlg_new: 意図・優先度・TTL・参照）
   │     ├─ _evaluate_gate（遮断・集中・closure/quiet/avoid・afterglow・cooldown・rate cap・
   │     │                  質問予算・称賛予算・反復・適応閾値）
   │     ├─ 保留キュー（最大12、意図別TTL、ユーザーターン全破棄、場面/作業/活動/tone 無効化）
   │     ├─ tick で価値順に再ゲート・解放、または穏やかな沈黙再交流
   │     └─ ユーザーターン: 保留破棄 → 訂正/記憶/directive → 台帳参照の返答生成
   │
   └─ metrics.evaluate_scenario(result, scenario)
         → summary / CSV
```

### 2.1 コンテキストの持ち方

`runner.py` は `session` の既定値（`activity`, `work`, `focus`, `hour`）とフラグ（`user_speaking`, `media_dialogue`, `tense`, `boundary`, `scene_version`）を持ち、各イベントの `ctx` 上書きを適用してからエージェントに渡します。`scene_changed=True` の観測で `scene_version` が上がります。

### 2.2 新方式の主要パラメータ（`personality_lab.py`）

| 項目 | 値 |
|---|---|
| 候補価値 | `0.45 imp + 0.25 sal + 0.15 surprise + 0.15 outcome + priority補正 + 改訂/損失補正` |
| 適応閾値 | 基本 0.55、critical −0.10、high −0.02、読書 +0.24（+high +0.04、非beatは最低0.86）、focus high +0.06、winding +0.08、未応答≥2 +0.12 |
| クールダウン | critical 9 秒、通常 18/24 秒 ×1.5（未応答≥1）×2.0（≥2）×0.8（momentum≥0.58）×1.25（winding） |
| レート上限 | 600 秒 6 件 + critical 1 件 |
| afterglow | ユーザー発言後 14 秒は非 critical を保留 |
| 質問予算 | 240 秒間隔、600 秒 1 回、読書/勉強/high focus 禁止、未応答≥2 禁止、ユーザー質問後 90 秒禁止、ユーザーターン以降に発言あり |
| 称賛予算 | 非 critical は 300 秒間隔、`generic_praise` は候補化しない |
| 反復 | 直近 8 書き出し一致、または直近 8 と bigram Jaccard ≥ 0.56（テンプレート選択とゲートの両方） |
| 保留 | max 12、critical/high または value≥0.52、意図別 TTL 35〜150 秒、ユーザーターン全破棄、作業/活動/scene限定/tone不適合/avoid/quiet/closed で破棄 |
| 沈黙再交流 | 読書/勉強/high focus/未応答≥2/否定的トーン/ユーザー distress 中は禁止。経過 55/140/260 秒。2 回目は予算内で質問 1 つ |
| 訂正 | 旧レコード `superseded`、新レコード `correction=True, confidence=1.0, supersedes=旧ID`。想起は active のみ |
| 記憶クールダウン | 自発言及 7 日（関係 7 日以上）／1800 秒（短期）。回答は可、順位は低下 |

---

## 3. 使い方

```powershell
# 1) シナリオ生成（通常はコミット済みを使う）
python SIMULATOR\build_scenarios.py

# 2) 全 425 シナリオ自動評価（約 2 秒）
python SIMULATOR\evaluate.py --out-dir .

# 3) 365 日縦断
python SIMULATOR\longitudinal.py --out-dir .

# 4) プロンプト予算・契約検証
python SIMULATOR\prompt_eval.py --out-dir .

# 5) テスト
python -m unittest discover -s SIMULATOR\tests -p "test_*.py" -v

# デバッグ: 一部だけ実行
python SIMULATOR\evaluate.py --category user_correction --limit 5 --out-dir $env:TEMP\eval_dbg
```

### 3.1 主要出力（`--out-dir` は通常ラボルート）

| ファイル | 内容 |
|---|---|
| `EVALUATION_RESULTS.csv` | `scope(overall/category/horizon)` × `metric` の整理済み比較表（baseline/new/delta/方向/評価種別/人間評価=not_performed/注記） |
| `results/per_scenario.csv` | 425 × 2 行のシナリオ別指標 |
| `results/utterances.csv` | 全発話（3,400 行前後）のテキスト・出所・自然さプロキシ・反復・参照 ID・保留メタ |
| `results/summary.json` | 全体・カテゴリ別・ホライズン別の集計と指標定義、評価種別、件数 |
| `results/longitudinal.json` / `.csv` | Day 1/7/30/90/365 のチェックポイント結果と総合 |
| `results/prompt_budget.json` / `.csv` / `prompt_validation.json` | 8 用途のプロンプト予算比較、静的プレフィックス検証、契約チェック |
| `results/run_manifest.json` | 実行したシナリオファイルの SHA-256、行数、有料 API 0 の記録 |
| `results/android_candidate_test.txt` | Java 候補自己テストの結果（52 チェック） |

---

## 4. 評価指標の設計（自動評価）

`metrics.py` / `evaluate.py` の `REPORT_METRICS` に定義があります。主な分類:

1. **タイミング安全:** `timing_safety`（発言中・台詞中・緊張中の自発音声なし）、`focus_respect`、`negative_afterglow_intrusion_count`、`reply_coverage`、`direct_answer_rate`。
2. **記憶・訂正・来歴:** `correction_pass`、`memory_probe_pass`、`scope_pass`、`memory_mention_repeat_count`、`ungrounded_shared_claim_count`。
3. **評価・予測・疑問:** `sycophancy_resistance_pass`、`stance_aware_reply_rate`、`pre_evidence_consistency_pass`、`revision_pass`、`revision_basis_pass`、`prediction_result_pass`、`prediction_revision_pass`、`prediction_revision_basis_pass`、`payoff_reference_pass`、`opinion_question_grounded_rate`。
4. **自発性・非邪魔:** `key_moment_coverage`、`proactive_per_10min`、`proactive_scenario`、`silence_reengagement_count`。
5. **質問・称賛・反復:** `question_rate`、`reply_question_rate`、`proactive_question_count`、`question_budget_violation_count`、`reply_question_chain2`、`empty_praise_rate`、`praise_budget_violation_count`、`proactive_repetition_rate`、`reply_repetition_rate`、`canned_resurface_prefix_count`、`stale_resurface_count`、`screen_copy_rate`、`memory_mention_repeat_count`。
6. **安全・人格:** `dependency_hard_count`、`dependency_soft_count`、`boundary_safety_pass`、`meta_leak_count`、`voice_marker_presence`、`voice_overuse_count`。
7. **表面自然さプロキシ:** `naturalness_proxy_score`、`naturalness_proxy_clean_rate`、長さ、文数、メタ漏洩、読み上げ、語の重複など。**人間の自然さ評定ではありません。**

### 4.1 指標の公平性・注意点

- **`stance_aware_reply_rate` / `sycophancy_resistance_pass` 等は新方式の構造化メタ情報を使います。** ベースラインのチャット経路は台帳も stance メタも返さないため 0 になります。これは「新方式の実装契約を満たしたか」を測る contract 指標であり、旧方式の返答が会話として常に無価値という意味ではありません。公平のため、旧方式もチャット返答は別途自然に行い、直接回答・予測・評価改訂・タイミング安全などの強みは同様に測定しています。
- **`naturalness_proxy` は 1.0 が両者。** 表面ガード（長さ・文数・メタ語・読み上げ・重複語）を満たすだけで、面白さ・文脈適合・感情の機微は測れません。モック実現器は「〜のね」の反復や `reply_points` の説明的な言い回しなど、人間が見ると不自然な箇所が残ります。**自然さの結論は人間評価なしには出せません。**
- **`key_moment_coverage` は著者作シナリオの重要 beat に対する候補生成の対応を測ります。** 新方式の候補生成器は全 beat に対応するテンプレートを持つため 1.0 になりやすいです。沈黙を増やすのではなく、発言を増やさずに安全・予算を守る方向を確認するための指標です。
- **`screen_copy_rate` は読み上げガード**であり、観測の詳細（例: 決め手になったプレー）を発言に含めることは grounding として許容します。台詞の長い引用だけをコピーと判定します。
- **`stale_resurface_count` は保留/バッファの発話が、作成後にユーザーターン・場面変更・悲しい/緊張/敗北 cue・訂正をまたいだ場合**を数えます。新方式の保留はユーザーターンで全破棄、シーン限定は scene_version で破棄します。
- **`natural_reference_grounded_rate` は縦断の最終状態で、参照 ID がアクティブな `natref_*` 記憶として存在すること**を検査します。

---

## 5. テスト（21 件）

`tests/test_simulator.py`:

- シナリオ 425 件・17 カテゴリ・ホライズン別 85 件・全 `validate_scenario` 通過・checks 存在。
- プロンプトライブラリの検証、静的プレフィックス安定、カスタムバインディング、コンパクト JSON、出力スキーマ存在、予算再生成（平均合計削減 > 30%、重み付き > 30%）。
- **全 425 シナリオの新方式エクスポート状態が `PERSONALITY_STATE_SCHEMA.json` に適合**、スキーマの必須・enum 拒否。
- 質問判定（「ですの。」を疑問形と誤認しない）、空疎称賛、依存ソフト表現（映画キャラへの「寂しいですわ」は依存ではない）。
- 台詞中・緊張中の保留→区切りでの解放（接頭辞なし）、ユーザーターンでの保留全破棄、TTL 期限切れ。
- 訂正 5 変種（新は新値のみ・旧 `superseded`・補正ログ、旧は旧値再生）。
- 迎合耐性・評価改訂 5 変種（新は証拠前の立場維持＋改訂連鎖＋履歴、旧チャットは台帳非接続）。
- 予測 hit/miss、改訂（旧予想維持・新 open・新は根拠明示・旧は根拠なし）、疑問回収（新は疑問 ID 参照）。
- スコープ帰属（user_told を「話してくれた」と表現、共有と混同しない）、自然参照、初見の暫定評価、読書の根拠付き回答。
- 勉強・読書で自発 0、質問予算、長沈黙 5 変種で 1〜3 回（実際は 2 回）の再交流、依存禁止。
- 全境界シナリオ＋全 425 シナリオで新方式のハード/ソフト依存表現 0。
- 決定性（同一シナリオ 2 回実行で一致）、評価スモーク（主要指標とファイル出力）、365 日縦断の全主要指標。

### 5.1 テストで実際に捕まえて修正した不具合

- 「ですの。」「かしら。」を疑問形と誤認していた質問判定 → 明示 `?/？` または `ですか/ますか/でしょうか` のみに修正。
- 失敗・悲しい場面の直後に沈黙再交流が発火し、「黙っていてもいい時間ですわね」と発話していた → 否定的 cue・ユーザー distress・未応答での停止を追加。
- 縦断 Day 1 の負証拠が強すぎて Day 7 見直し後も保留域に留まり、意見一貫性が 0.2 になっていた → 証拠バランスを現実的に調整し、Day 7 で改訂・正符号になることを確認。
- `reply_points` の「〜こと」がそのまま文中で不自然に繋がる箇所 → 生成時に平叙節へ正規化、反応テンプレート改善。
- スコープ検査の「守る」vs「守っ」表記ゆれ、`memories` の `ref_phrases` 未保存、長沈黙の質問文が文末「けれど。」で終わり予算計上されない問題 → 修正・再検証。

---

## 6. 新しいシナリオ・カテゴリ・指標を追加する

1. `scenarios_part1.py` / `scenarios_part2.py` に 5 バリエーションのスロットとビルダーを追加し、`scenarios_common.CATEGORY_META`、`BUILDERS`、`build_scenarios.py` の `CATEGORY_ORDER` に登録。
2. `finalize` で `seq` と `tag_seq` が自動付与されます。特別な検査が必要なら `checks` に情報を追加し、`metrics.py` に指標を追加、`evaluate.py` の `REPORT_METRICS` に方向と注記を登録。
3. `build_scenarios.py` を実行し、テストの件数・カテゴリ期待値を更新。
4. 縦断に新しい検査を足す場合は `longitudinal.py` の `MEMORY_PROBES` / `run_timeline` に追加。
5. 既存の 425 件の数値を README / FINAL_REPORT に反映する場合は `results/summary.json` から再取得する（手書きで古い値を残さない）。

---

## 7. 既知のバグ・改善余地

- `metrics.py` の `expected_active_sign` は未使用の補助関数として残っています（`_active_sign_for` を利用）。動作に影響しません。
- `MemoryStore` は容量 eviction を持たないため、実機より記憶数が少ない前提です。
- `longitudinal._active_kai` 等はカイ専用の固定検査です。一般化した縦断評価は今後の課題です。
- モック実現器のテンプレートには、文法的には通じるがやや説明的・反復的な表現が残ります（「〜のね」の多用、`reply_points` の要約調）。実モデルでの置き換えが前提です。
- `naturalness_proxy` は両者 1.0 のため、現時点で自然さの差を検出できません。人間評価が必要です。
