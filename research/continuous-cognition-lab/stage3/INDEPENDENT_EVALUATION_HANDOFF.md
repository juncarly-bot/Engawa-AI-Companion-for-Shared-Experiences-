# Stage 3 独立評価担当（Astra）への引継ぎ

## 1. 状態
- **Astra 封印評価は未実施**。本引継ぎは公開 `audit/cognition-stage3-independent` の `STAGE3_RESEARCH_HANDOFF.md` と `interface.py` のみを参照して作成した。封印テスト・正解・非公開素材にはアクセスしていない。
- 独立評価完了扱いにはしない。以下の提出物は「封印評価に投入可能な状態」であることのみを示す。

## 2. 提出物（`stage3/independent_submission/`）
| ファイル | 内容 |
|---|---|
| `predict.py` | `predict(x) -> (answer|None, ids<=6)`。純 Python 標準ライブラリのみ（base64, math, re, unicodedata）。ファイル読込・ネットワーク・ログ出力・クエリ間状態なし。 |
| `interface.py` | Astra 公開プロトコル v1 の `request(events, q)` と `serve(predict)`。公開 handoff のコードと同一。 |
| `run.py` | 実行エントリ。`python run.py < requests.jsonl > responses.jsonl` |
| `config.json` | 方式・制約・最大 ID 数・回答長・重み不使用の明記 |

- Python 3.12+ 想定。標準ライブラリのみで依存なし。外部ファイル・重み・環境変数・時計・乱数は推論に使用しない。
- 可視イベントフィルタ: `available_ms <= now_ms` かつ `media_ms <= cap_ms`、`(available_ms, id)` 昇順（`interface.request` と同じ。predict 内でも再フィルタ）。
- 出力: `{"qid": ..., "answer": short string or null, "ids": [str, ...]}`、`len(ids) <= 6`。保留時は `(None, [])`（predict はテキスト証拠がない場合に保留）。
- **既知の制限（重要）**:
  - `modality == "png"` / `"wav"` の base64 テキストは**デコード・画像/音声理解しない**。そのようなイベントは検索・回答に使わない。テキスト証拠のみで答える。
  - 蒸留済み学習重み（`results/distilled_stage3_*_weights.json`）は**使っていない**。OOD 汎化が弱いため、ルール＋BM25 キャラクタ bigram＋クエリ意図ヒューリスティクス（opinion/prediction/fact/order/causal/foreshadow）＋型マーカーフィルタ＋文字重なりフォールバック＋簡潔回答の節選択のみ。
  - 因果・伏線・順序・言い換えは表層語彙に依存し、未知の言い回し・暗黙因果・画像/音声のみの証拠には弱い。`causal` はクエリ文字列から原因辺を直接辿れない（M_v3 の `cause` メタデータはプロトコル入力に存在しないため）。
  - `answered_rate` は高めに出やすく、根拠不足でも回答する傾向がある（ローカル変換テストで回答率 1.0）。封印評価では誤答率・calibration を重点確認されたい。

## 3. 固定すべきハッシュ・再現コマンド
- コード/設定/重み/SHA-256 は `results/SHA256SUMS.txt` に固定（提出物と蒸留重み・結果・GPU 出力を含む）。
- 推論コマンド:
  ```
  cd research/continuous-cognition-lab/stage3/independent_submission
  python run.py < requests.jsonl > responses.jsonl
  ```
- ローカル疎通（公開 handoff の例）: `{"qid":"r","text":"どの色は？","now_ms":500,"cap_ms":400,"events":[{"id":"e","available_ms":300,"media_ms":200,"modality":"text","text":"白い壁"}]}`
  → `{"qid":"r","answer":"白い壁","ids":["e"]}`。未来イベント (`available_ms > now_ms`) は無視され `(null, [])`、順序質問は時系列で先/後を返すことを確認済み。
- ローカル公開 Stage2 パイロット変換テスト（**封印評価ではない**、`results/independent_submission_local_test.json`）:
  272 リクエスト、スキーマ妥当率 1.0、ids<=6 1.0、回答率 1.0、非 order の id-hit@6 .9658（causal .9286、prediction_fact .95、foreshadow .0、order .8889）、平均 3.96 ms/問（1.078 秒/272 問）。ただし入力イベントは全件 `modality=text` に変換しており、実評価の画像/音声モダリティや難易度分布とは異なる。
- 提出設定の再現: `cd stage3 && python scripts/test_independent_submission_local.py`。

## 4. Astra 評価担当への依頼
- 封印 requests での回答率・正答率（条件付き・全体）・誤答率・保留率・ID 予算遵守・レイテンシ・画像/音声モダリティ質問の成績を独立に記録されたい。
- 封印評価結果は Stage3 のコード・重み選択にフィードバックしていない（チューニング禁止）。結果を見る前に本提出物とハッシュを固定している。
- 評価後の改善候補（参考）: 画像/音声 base64 の軽量デコード、構造化因果辺のプロトコル拡張、不確実時の保留較正、OOD で検証された蒸留モデルの導入。
