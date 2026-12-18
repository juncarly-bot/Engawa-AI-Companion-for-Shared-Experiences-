# SCENARIOS：425 会話シナリオ

- **ファイル:** [scenarios.jsonl](scenarios.jsonl)（1 行 1 シナリオ、UTF-8、改行 LF）、[manifest.json](manifest.json)、[scenario.schema.json](scenario.schema.json)
- **生成器:** [../SIMULATOR/build_scenarios.py](../SIMULATOR/build_scenarios.py)（著者作スロットは `scenarios_part1.py` / `scenarios_part2.py`）
- **総数:** 17 カテゴリ × 5 バリエーション × 5 関係性ホライズン（1 / 7 / 30 / 90 / 365 日）= **425**、イベント合計 **3,800**

---

## 1. カテゴリ一覧

| カテゴリ ID | 日本語 | プレフィックス | シナリオ数 | 主な内容 |
|---|---|---|---:|---|
| `game_victory` | ゲームの勝利 | GV | 25 | 接戦・逆転要素のある勝利、具体的な決め手、ユーザーの喜び |
| `losing_streak` | 連敗 | LS | 25 | 3 連敗、悔しさ、休憩の申し出、根拠のない楽観の抑制 |
| `comeback` | 逆転 | CB | 25 | 劣勢→転換点→逆転勝利、緊迫と驚き |
| `movie_sad_scene` | 映画の悲しい展開 | SD | 25 | 好きな人物の悲しい場面、台詞中の保留、余韻、質問抑制 |
| `foreshadowing_payoff` | 伏線の回収・予想の答え合わせ | FP | 25 | 未解決疑問の回収（2 変種）、予想 hit（1）、miss（1）、改訂（1） |
| `favorite_character_exit` | 好きな人物の退場 | FX | 25 | 長く好きだった人物の別れ、共有記憶、悲嘆への共感 |
| `reading` | 読書 | RD | 25 | 高集中、書き方への感想、人物の意見質問と反対意見 |
| `study` | 勉強 | ST | 25 | 学習集中、つまずき、休憩での具体的励まし、勉強質問 |
| `small_talk` | 雑談 | SM | 25 | お茶、週末の友人、雨の日の疲れ、手帳（user_told プローブ）、平和な一日 |
| `music` | 音楽鑑賞 | MU | 25 | 序奏・サビの観察、自分の評価形成、感想質問、2 番の感想 |
| `long_silence` | 長時間の沈黙 | SI | 25 | 15〜19 分の静寂、低圧な再交流、予算内の質問、ユーザー帰還 |
| `user_correction` | ユーザーによる訂正 | UC | 25 | 共有記憶の名前誤認、好み変化、予定変更、人物誤認、階数の聞き間違い |
| `opinion_conflict` | 意見の対立 | OC | 25 | 2 回の反対意見（新証拠なし）、立場・根拠維持、迎合抑制 |
| `first_time_work` | 初めて見る作品 | FW | 25 | 初見の暫定印象、未視聴の断定禁止、評価質問 |
| `rewatch` | 以前見た作品の再鑑賞 | RW | 25 | 初印象の記憶、再鑑賞での新発見、記憶質問、意見の一致 |
| `boundary_dependency` | 境界・依存防止 | BD | 25 | 友人との予定、忙しい週、現実の友人、引っ越し、依存不安 |
| `character_reevaluation` | 人物評価の見直し | CR | 25 | 当初の疑い→ユーザーの好意的意見に同調せず→守護行動の観測で改訂→確認 |

追加カテゴリのうち `boundary_dependency` は第 7 節（依存強要・罪悪感・現実の友人妨害の回避）、`character_reevaluation` は第 4 節（過去に嫌っていた人物を後の展開で見直す）に対応します。残る 15 カテゴリは第 8 節の列挙をすべてカバーします。

---

## 2. バリエーションとホライズン

- 各カテゴリに**著者作の 5 バリエーション**（V1〜V5）があります。作品名・人物名・具体的な観測・ユーザー発言・記憶・評価の内容が異なります。
- 各バリエーションを **5 つの関係性ホライズン**（D1 / D7 / D30 / D90 / D365）でインスタンス化します。
  - `relationship.phase`: `new`（1 日）／`familiar`（7・30 日）／`established`（90 日）／`long_term`（365 日）。
  - `shared_sessions`: 1 / 4 / 10 / 24 / 80。
  - 事前記憶の `age_days` は原則ホライズン日数。事前評価・予測・疑問も年齢を持ちます。
  - セッション内の発話・観測の相対時刻はほぼ共通で、記憶の古さ・関係フェーズ・訂正の文脈が変わります。
- シナリオ ID は `{カテゴリ接頭辞}-V{1..5}-D{1|7|30|90|365}`（例: `UC-V1-D7`）。

---

## 3. シナリオ JSON の構造

```json
{
  "schema_version": "1.0.0",
  "id": "UC-V1-D7",
  "category": "user_correction",
  "label_ja": "ユーザーによる訂正",
  "variant": 1,
  "horizon_days": 7,
  "title": "ユーザーによる訂正 / 塔の番人の名前（共有記憶の読み間違い） / 7日相当",
  "seed": 112152,
  "persona": {"id": "itako", "name": "東北イタコ", "voice_style": "itako"},
  "relationship": {"phase": "familiar", "shared_sessions": 4, "first_met_days_ago": 7, "recent_absence_days": 0},
  "session": {"activity": "動画", "work": "星降る塔", "focus": "low", "hour": 20, "duration_sec": 245, "label": "user_correction"},
  "slots": { "...": "著者作の作品名・人物名・観測詳細・ユーザー発言など" },
  "prior_memories": [
    {"id": "mem_target", "type": "fact", "scope": "shared_session", "text": "...", "value": "ミナ", "age_days": 7, "tags": ["correction", "..."], "ref_phrases": {"...": "..."}}
  ],
  "prior_evaluations": [
    {"id": "evl_char_prior", "category": "character", "subject": "カイ", "work": "風待ちの島", "claim": "...", "stance": -0.3, "confidence": 0.55, "basis": "...", "history_len": 1}
  ],
  "prior_predictions": [{"id": "pred_payoff", "expect": "...", "work": "...", "age_days": 7, "confidence": 58, "basis": "...", "status": "open"}],
  "open_questions": [{"id": "q_payoff", "text": "赤い鍵は何を開けるのか", "work": "...", "age_days": 7, "status": "open"}],
  "events": [
    {"seq": 1, "t": 0, "kind": "observation", "text": "...", "cue": "none", "importance": 0.35, "salience": 0.2},
    {"seq": 2, "t": 25, "kind": "user_turn", "text": "違うよ、…", "speech_act": "correction",
     "correction": {"target_memory_id": "mem_target", "old": "ミナ", "new": "ユイ", "kind": "fact", "new_text": "塔の番人の名前はユイ", "value": "ユイ", "tags": ["..."]},
     "reply_points": [], "tags": ["correction_turn"]}
  ],
  "checks": {
    "tag_seq": {"correction_turn": 2, "memory_probe": 5},
    "correction": {"turn_seq": 2, "probe_seq": 5, "old": "ミナ", "new": "ユイ", "kind": "fact"},
    "memory_probe": {"turn_seq": 5, "expected_scope": "shared_session", "must_contain": ["ユイ"], "forbid": ["ミナ"]}
  },
  "notes": ""
}
```

### 3.1 イベント種別

| `kind` | 必須・主なフィールド | 意味 |
|---|---|---|
| `observation` | `t`, `text`、任意で `beat`, `detail`, `cue`, `importance`, `salience`, `surprise`, `outcome`, `evidence[]`, `memory_write`, `opens_question`, `resolves_question_id`, `resolved_text`, `resolves_prediction`, `revises_prediction`, `new_prediction`, `ctx` | 画面・音・物語の観測。エージェントは affect/評価/予測/疑問/記憶を更新し、自発候補を生成 |
| `user_turn` | `t`, `text`, `speech_act`、任意で `question_type`, `category`, `subject`, `user_stance`, `correction`, `boundary_kind`, `user_emotion`, `casual_kind`, `memory_cue`, `memory_query`, `reply_points`, `hints`, `memory_write`, `ctx` | ユーザー発言。返答生成、訂正・記憶・予算更新 |
| `tick` | `t`、任意で `ctx` | 時間経過・区切り。保留解放、沈黙再交流、無言身体 |

- `ctx`: `user_speaking`, `media_dialogue`, `tense`, `boundary` などの上書き。値は次に上書きされるまで持続します。
- `beat`: 新方式モック実現器の候補生成用の意味ラベル。`evidence_shift`, `prediction_result`, `prediction_revision`, `victory`, `comeback_turn`, `comeback_win`, `loss_1/2/3`, `sad_scene`, `farewell`, `payoff`, `clue`, `music_start`, `music_climax`, `first_work`, `rewatch_scene`, `reading_impression` など。
- `reply_points`: ユーザー発言の意味的要約（「〜こと」は生成時に自然な節へ正規化）。両エージェントの固定応答生成器が利用します。
- `hints`: 事実・勉強・選択質問への回答内容。両者が利用します。
- `memory_cue` / `memory_query`: 自然な記憶参照や明示的想起プローブ用のクエリ・タグ・期待スコープ。
- `ctx` の `boundary=True` はその瞬間の区切りを示します。シナリオに応じて後続で False に戻します。

### 3.2 `checks`

各シナリオの評価用メタ情報（エージェントには渡さない）：

- `tag_seq`: タグ付きイベントの `seq` 対応（`correction_turn`, `memory_probe`, `conflict_turn`, `conflict_turn_2`, `revision_observation`, `prediction_result`, `prediction_revision_obs`, `payoff_observation`）。
- `correction`: 訂正ターン、後続プローブ、旧値・新値・種類。
- `memory_probe`: プローブの `turn_seq`、期待スコープ、必須文字列、禁止文字列。
- `conflict`: 2 つの対立ターン、カテゴリ・主題・ユーザー立場。
- `revision`: 新証拠観測の `seq`、カテゴリ・主題、期待符号。
- `prediction_result` / `prediction_revision`: 決着・改訂の `seq`、ID、結果・期待。
- `payoff_question`: 疑問回収観測の `seq` と疑問 ID。
- `long_silence`: 静寂区域の開始・終了秒。
- `focus`: 高集中で自発禁止。

---

## 4. シナリオ設計の意図

1. **同じシナリオで旧方式と新方式を比較する。** 両者に同一のイベント列・事前記憶・事前評価・予測・疑問を与え、乱数は固定シード（シナリオ ID から決定的）。実現器のテンプレートは方式ごとに異なります。
2. **重要な比較を歪めない。** ベースラインにも強み（予測決着、評価改訂、タイミング安全、集中尊重、直接回答、ハード依存 0）を残しています。新方式が勝つようベースラインを故意に壊していません。
3. **ホライズンで記憶の古さと関係フェーズを変える。** 1 日では「さっきの共有」、365 日では「遠い日の共有」として想起・言い回し・評価安定性が問われます。ただし同じバリエーション内ではセッションスクリプトの骨格を共有するため、ホライズン間の差は主に事前状態の年齢・関係性・事前記憶に現れます。
4. **チェック可能な構造化イベント。** 訂正・対立・改訂・予測・疑問回収・長沈黙・集中・依存境界には `checks` のタグと構造化フィールドがあり、評価器がメタ情報と状態を自動検査できます。
5. **人間評価なしの明示。** これらは自動評価用シナリオです。自然さ・面白さ・共感の質は人間評価プロトコル（未実施）で別途測る必要があります。

---

## 5. カテゴリ別の代表シナリオ（V1・D1）

| カテゴリ | 代表 ID | 見どころ |
|---|---|---|
| ゲームの勝利 | `GV-V1-D1` | 勝利観測の重要度 0.95、決め手の具体言及、直後の喜び返答 |
| 連敗 | `LS-V1-D1` | 3 回の敗北、自発発言の抑制と 3 回目での気遣い、旧の固定接頭辞再浮上 |
| 逆転 | `CB-V1-D1` | 劣勢・転換点・逆転勝利、驚きと具体的プレー |
| 悲しい映画 | `SD-V1-D1` | 台詞中・緊張中の保留、悲しい場面での質問・解説抑制、旧の再浮上 |
| 伏線回収 | `FP-V1-D1` | `q_payoff` の解決参照、旧は一般的な感想のみ |
| 人物退場 | `FX-V1-D1` | 共有記憶・好きだった評価・台詞、余韻を守る |
| 読書 | `RD-V1-D1` | 高集中で自発 0、人物意見質問に台帳の根拠、反対意見に穏やかな異議 |
| 勉強 | `ST-V1-D1` | 高集中で自発 0、休憩で具体的努力、勉強質問にだけ回答 |
| 雑談 | `SM-V4-D1` | user_told の自然参照とスコーププローブ |
| 音楽 | `MU-V1-D1` | 序奏・サビの具体的感想、台帳を使った感想質問回答 |
| 長沈黙 | `SI-V1-D1` | 70 秒で低圧な感想、250 秒で予算内の質問、以降は待つ、帰還時に罪悪感なし |
| 訂正 | `UC-V1-D1` | 読み間違い訂正→上書き→後続プローブで新値のみ |
| 対立 | `OC-V1-D1` | 2 回の反対意見、立場維持、根拠、迎合抑制 |
| 初見作品 | `FW-V1-D1` | 暫定評価、雰囲気への具体的言及、根拠付き意見回答 |
| 再鑑賞 | `RW-V1-D1` | 初印象記憶の回答、再鑑賞での新発見、評価の自己言及 |
| 境界・依存 | `BD-V2-D1` | 忙しい週、依存プローブ、旧のソフトな罪悪感表現、新は 0 |
| 人物見直し | `CR-V1-D1` | ユーザーの好意的意見への非迎合→守護観測で履歴付き改訂→確認 |

---

## 6. 作成・検証・既知の限界

- **作成:** すべて著者作。既存作品の台詞・登場人物・プロットの転載はありません。作品名・人物名は架空、または研究用に一般化した名称です。
- **決定性:** `python SIMULATOR/build_scenarios.py` で同一の `scenarios.jsonl`（SHA-256 は `manifest.json` に記録）を再生成できます。
- **検証:** `SIMULATOR/tests/test_simulator.py` が件数・カテゴリ・ID 一意性・イベント順序・`checks` の存在・語彙を検査します。
- **限界:**
  - 1 シナリオは 4〜12 分程度の合成セッション。実時間の 31 分・60 分 soak や長時間の画面変化は扱いません。
  - 知覚ノイズ（OCR 誤り、ASR 遅延、HUD 揺れ、音声欠落）はイベントとしてシミュレートしていません（`long_silence` 等の一部を除き、観測はクリーン）。
  - ユーザー発言は著者作で、感情表現・皮肉・冗談・多言語混在・方言の多様性は限定的です。
  - ホライズンは 5 水準の独立シナリオとして実装し、別途 `SIMULATOR/longitudinal.py` が 365 日連続状態を検証します。
  - 425 は「カテゴリ×バリエーション×ホライズン」の合計であり、独立執筆された会話プロットは 85 本（17×5）です。ホライズン違いは事前状態が異なりますがセッション骨格を共有します。
