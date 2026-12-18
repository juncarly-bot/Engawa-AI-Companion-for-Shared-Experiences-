# Engawa プロンプトライブラリ（DeepSeek 最適化・用途別分離）

- **バージョン:** 1.0.0
- **アセンブラ:** [assemble_prompt.py](assemble_prompt.py)（Python 標準ライブラリのみ、API 呼び出しなし）
- **マニフェスト:** [manifest.json](manifest.json)
- **予算・契約結果:** [../results/prompt_budget.json](../results/prompt_budget.json)、[../results/prompt_budget.csv](../results/prompt_budget.csv)、[../results/prompt_validation.json](../results/prompt_validation.json)

---

## 1. 設計方針

| 方針 | 内容 |
|---|---|
| 用途別分離 | 共通の静的基本人格 1 つ＋用途別モジュール 7 つ（共同鑑賞・ゲーム・読書・勉強・雑談・記憶更新・予想改訂） |
| プレフィックスキャッシュ | システムメッセージは「`base_persona` ＋ 単一モードモジュール」で固定。時刻・観測・ユーザー発言・記憶・気分・保留をシステムに入れない。動的文脈は user メッセージのコンパクト JSON のみ |
| 短く具体的 | 旧 Phase 9 の長いスキーマ・重複原則を整理。各モードは 1 つの明確な契約と短い出力 JSON |
| 出力上限の分離 | モードごとに `max_tokens` を設定（160〜380。基本人格は出力なし） |
| 安全・人格は上位 | 反迎合・来歴区別・未視聴禁止・依存防止・注入防御は基本人格に含め、モードで上書きしない |
| カスタム人格 | `default_bindings` をユーザー設定で差し替え可能。憲法原則は不変 |
| 防御的パース | 出力 JSON は端末でパース失敗・欠落・幻覚に備える。プロンプト契約は端末側強制の代わりではない |

---

## 2. モジュール一覧

| モジュール | ファイル | 用途 | 静的トークン推定（実測） | 出力上限 `max_tokens` | 出力スキーマ |
|---|---|---|---:|---:|---|
| 基本人格 | [modules/base_persona.json](modules/base_persona.json) | 全モード共通の静的プレフィックス。L0 憲法＋L1 キャラクターバインド | 398（base のみ） | — | なし |
| 共同鑑賞 | [modules/co_viewing.json](modules/co_viewing.json) | 動画・映画・音楽・汎用の伴走 | 773（base 含む） | 200 | `co_viewing_response` |
| ゲーム | [modules/game.json](modules/game.json) | 勝利・敗北・連敗・逆転・戦略 | 762 | 200 | `game_response` |
| 読書 | [modules/reading.json](modules/reading.json) | 読書の集中を守る伴走 | 733 | 180 | `reading_response` |
| 勉強 | [modules/study.json](modules/study.json) | 学習集中・休憩励まし・頼まれた質問 | 728 | 160 | `study_response` |
| 雑談 | [modules/chat.json](modules/chat.json) | 直接返答・意見・訂正・境界 | 685 | 360 | `chat_response` |
| 記憶更新 | [modules/memory_update.json](modules/memory_update.json) | 来歴付き記憶操作・訂正・評価証拠 | 832 | 380 | `memory_update_response` |
| 予想・改訂 | [modules/prediction_revision.json](modules/prediction_revision.json) | 新規予想・改訂・settle・疑問 | 760 | 200 | `prediction_revision_response` |

> 静的トークンは `CallBudget.estimateTokens` と同じ推定器（CJK 1 コードポイント ≒ 1、その他 4 文字 ≒ 1）。実測の DeepSeek トークン数・課金額ではありません。

### 2.1 システムメッセージの組み立て

```
[base_persona（プレースホルダ置換済み・出力なし）]
\n\n
[単一モードモジュール（text + "\nJSONのみ: " + output）]
```

- 例: `python PROMPT_LIBRARY/assemble_prompt.py --activity ゲーム --context context.json --show-system`
- モード決定: `ゲーム→game`, `読書→reading`, `勉強→study`, `雑談→chat`, `動画/映画/音楽/自動→co_viewing`。記憶・反省は `memory_update`、予想は `prediction_revision` を明示指定。
- システムメッセージはモードとキャラクターバインドごとに不変。`static_sha256` をキャッシュキーに使える。

### 2.2 動的文脈のコンパクト JSON

- `compact_context(mode, context)` は空値・null を除去し、文字列 220 字・リスト 6 件に切り詰め、浮動小数を 2 桁に丸め、キー順をソートした最小 JSON を返します（例: `{"act":"動画","mem":[...],"obs":"...","op":[...]}`）。
- 呼び出し側は論理キーを短いエイリアス（`act`, `wk`, `obs`, `cue`, `imp`, `sal`, `mem`, `op`, `pred`, `q`, `last`, `closed` 等）で渡します。例は `SIMULATOR/prompt_eval.py` の `NEW_CONTEXTS`。
- モデルに渡す文脈に含めてよいもの: 現在の観測（同意範囲）、直近の関連記憶最大 3 件（ID・スコープ・短い要約・古さ・重要度）、関連するアクティブ評価最大 3 件（ID・主題・stance・confidence・basis の短縮）、未決予測、未解決疑問、直近の発話・保留。
- 含めてはいけないもの: API キー、秘密、生の画面全面テキスト、無関係な全記憶、ユーザーの個人情報、システム内部の長い思考ログ。

---

## 3. 出力スキーマ

`schemas/` に 7 つの JSON Schema（Draft 2020-12）があります。`manifest.json` の `schemas` から参照されます。

| スキーマ | 主な必須 | 特徴 |
|---|---|---|
| `co_viewing_response` / `game_response` / `reading_response` / `study_response` | `ch`, `intent`, `text` | `ch` は `speak|bubble|body|hold|drop`。`predict`, `eval`, `mem` は任意オブジェクト。`intent` は 12 意図＋`silent` 等 |
| `chat_response` | `ch`, `intent`, `text` | `refs`（参照した記憶・評価 ID）、任意 `eval`。返答では出力を短く |
| `memory_update_response` | `ops` | 最大 4 操作。`op` は `add|replace|invalidate`、`type`、`scope`、`text`（50 字以内）、`confidence`、`importance`、`evidence_ids`、任意 `stance`/`basis` |
| `prediction_revision_response` | `predict`, `revise`, `settle`, `question`, `drop` | 新規予想、改訂（旧 ID 指定）、端末判定用 settle、疑問、破棄予測 ID |

- これらは「モデルに期待する出力契約」です。端末側ではパース失敗・未知の値・空文字・禁止表現を必ず検査し、契約違反時はテキストテンプレートや無言にフォールバックします。
- `hold`/`drop` はモデルが「今は言わない方がよい」と判断した場合に使います。ただし実際の遮断・保留期限・ユーザーターン破棄は端末側ゲートが最終決定します（モデルの `speak` をそのまま流さない）。

---

## 4. プロンプト予算の比較（8 用途）

`SIMULATOR/prompt_eval.py` の結果（[results/prompt_budget.json](../results/prompt_budget.json)）:

| 用途 | 旧 入力 | 新 入力 | 入力削減 | 旧 合計※ | 新 合計※ | 合計削減 |
|---|---:|---:|---:|---:|---:|---:|
| 基本人格 | 618 | 398 | 35.6% | 618 | 398 | 35.6% |
| 共同鑑賞 | 1,751 | 959 | 45.2% | 2,171 | 1,159 | 46.6% |
| ゲーム | 1,361 | 926 | 32.0% | 1,781 | 1,126 | 36.8% |
| 読書 | 1,363 | 866 | 36.5% | 1,783 | 1,046 | 41.3% |
| 勉強 | 1,370 | 836 | 39.0% | 1,790 | 996 | 44.4% |
| 雑談 | 732 | 845 | −15.4% | 1,932 | 1,205 | 37.6% |
| 記憶更新 | 1,783 | 1,239 | 30.5% | 2,551 | 1,619 | 36.5% |
| 予想・改訂 | 1,793 | 888 | 50.5% | 2,213 | 1,088 | 50.8% |
| **平均** | | | **31.7%** | | | **41.2%** |

※ 合計 = 入力トークン推定 + 設定上の最大出力トークン。**実測の出力トークン・実費用ではない。**

- 425 シナリオの活動分布で重み付けしたオーバーレイ呼び出し（共同鑑賞 205、ゲーム 85、雑談 85、読書 25、勉強 25）の最悪ケース合計は 2,000 → 1,145 トークン推定（**−42.7%**）。
- **雑談の入力だけ増加**しています（旧 732 → 新 845、+15.4%）。理由: 旧 chat system は 531 トークンと短く、反迎合・訂正・来歴・境界の規則が最小限だったため、新 chat はそれらを明示する分だけ静的入力が増えます。出力上限を 1,200 → 360 にしたこともあり、最悪ケース合計は 37.6% 減です。実運用では会話履歴が長くなるほど入力削減の相対効果が上がりますが、それは本解析では未測定です。
- 旧コンテキストは `AutonomyEngine` の canonical ctx、`reflect` の 12 ノード＋4 意見、chat payload を監査済みスキーマから構築した**代表ペイロード**です。実際のログや API 使用量ではありません。
- 出力上限は設定値であり、モデルは途中で止まるため実測出力はこれより小さい場合があります。逆に、実 API では JSON 再試行・失敗・キャッシュミス・画像入力が費用を増やします。実測は未実施です。

### 4.1 契約・検証結果

`results/prompt_validation.json` と `results/prompt_budget.json#contract_checks`:

- 8 モジュールすべて存在、`id`/`version`/`cacheable`/`text` あり。
- 動的プレースホルダは `base_persona` の許可バインディングのみ。非 base モジュールにプレースホルダなし。
- 各モードで、異なる 3 つの文脈に対して `static_sha256` が同一（システム前置きが文脈で変わらない）。
- 各モードのシステムは `base_persona` レンダリング結果をバイト 0 の先頭に持つ。
- カスタムバインディングで既定人格が置換され、ハッシュが変わる。
- 出力スキーマが 7 つ存在し、必須フィールドを持つ。
- `prompt_eval.py` は有料 API を 0 回しか呼びません（HTTP クライアント自体を持ちません）。

---

## 5. DeepSeek 向け最適化の要点

1. **静的プレフィックスの再利用:** DeepSeek のプレフィックスキャッシュを想定し、`base_persona` を常にバイト 0 に置く。モード切替時も base 部分は不変。動的な値をシステムに混ぜない。
2. **出力 JSON の短縮:** 旧 `THOUGHT_SCHEMA` の `inner_thought`（60 字）＋意見オブジェクト＋animation_hint 等を常時要求しない。新方式では、思考は端末のゲート・状態が担い、モデルには「意図・短い発話・必要な参照だけ」を返させる。予想・評価・記憶の更新は必要な呼び出しでのみ構造化する。
3. **モード分離による指示の集中:** 全活動に共通する長い注意事項を並べる代わりに、その活動に必要な禁止・許可だけを 200〜340 トークンで与える（例: 勉強では「答えを先に言わない」ではなく「頼まれていない答え・クイズ・説教を出さない」）。
4. **コンテキストの蒸留:** 元の記憶・評価テーブルをそのまま入れず、関連上位 3 件だけを ID・スコープ・短いテキストにする。ユーザーは端末側で ID を使い、根拠検査・重複抑止・削除を実行。
5. **出力上限:** モード別に 160〜380 トークン。長文の講義・不要な内部思考を抑える。
6. **キャッシュ無効化の分離:** キャラクター設定変更時のみ base ハッシュが変わる。気分・時刻・保留・観測では変わらない。

### 5.1 旧 Phase 9 との対応

| 旧 | 新 |
|---|---|
| `AutonomyPersona.prefix` + `THOUGHT_SCHEMA`（think） | `base_persona` + 活動モード（`co_viewing` / `game` / `reading` / `study` / `chat`） |
| `AutonomyPersona.prefix` + `REFLECTION_SCHEMA`（reflect） | `base_persona` + `memory_update` |
| `Prompts.PREDICT` を think に追記 | `base_persona` + `prediction_revision`（専用モジュール） |
| `Ai.system("chat")` | `base_persona` + `chat`（台帳・来歴・予測のコンパクト文脈を追加） |
| 旧 `Prompts.LIVELY/CALM/SCHEMA/viewing` | 役割を `co_viewing` 等に統合。旧経路は互換のため残せるが二重化に注意 |

---

## 6. 使い方

```powershell
# 構造検証
python PROMPT_LIBRARY\assemble_prompt.py --validate

# ゲームモードで組み立て（コンテキストは JSON ファイル）
python PROMPT_LIBRARY\assemble_prompt.py --activity ゲーム --context context.json

# システムメッセージを表示
python PROMPT_LIBRARY\assemble_prompt.py --mode co_viewing --context context.json --show-system

# カスタム人格バインディング
python PROMPT_LIBRARY\assemble_prompt.py --mode chat --context context.json --bindings custom_persona.json
```

`custom_persona.json` の例:

```json
{"bindings": {"character_name": "東北イタコ", "character_personality": "...", "voice_style": "...", "interests": "お茶、読書、..."}}
```

Python から:

```python
import sys; sys.path.insert(0, "PROMPT_LIBRARY")
import assemble_prompt as ap
pkg = ap.assemble("game", {"act": "ゲーム", "obs": "...", "cue": "win", "imp": 0.95})
print(pkg["system"])          # キャッシュ可能な静的システム
print(pkg["user"])            # コンパクト JSON
print(pkg["static_sha256"], pkg["input_tokens_est"], pkg["max_output_tokens"])
```

---

## 7. 実 DeepSeek で使う場合の注意（未検証）

- 本ラボは実 API を呼んでいません。実運用では `response_format={"type":"json_object"}` 等の JSON モード、`temperature`、`max_tokens`、リトライ、タイムアウト、利用予算ゲート（既存 `UsageBudget` / `ApiCostGate`）を既存 `DeepSeekProtocol` に合わせて設定してください。
- システムプレフィックスのキャッシュヒット率・入力/出力トークン・実費用は、承認済み予算での小規模 A/B で測定が必要です。`CallBudget.estimateTokens` は保守的な推定であり、実トークナイザではありません。
- モデルが出力契約を破る・幻覚を混ぜる・ユーザー圧力に迎合する可能性は残ります。端末側の検証（ID 実在、スコープ、評価符号、禁止表現、保留期限、質問予算）を必ず通してください。
- プロンプトの日本語は既定キャラクター（東北イタコ）の語り口を前提にしています。カスタム人格では `voice_style` を差し替えても、各モード内の例示的語尾が混ざらないよう、出力例を過度に固定しない設計にしています（現状のモード文は語尾を強制せず、基本人格のバインドに委ねています）。
