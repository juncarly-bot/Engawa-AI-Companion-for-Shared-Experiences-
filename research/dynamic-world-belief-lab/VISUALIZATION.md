# 可視化ツール（VISUALIZATION）

`dwb/viz.py` と `tools/visualize.py` は、動的世界モデルのスナップショット（`WorldModelEngine.snapshot(now_ms, cap_ms)` の JSON）を、外部 CDN・外部 JS を使わない**単一 HTML ファイル（インライン SVG + 最小 JS）**として描画する。追加依存はない。

## 1. 画面構成

| セクション | 内容 |
|---|---|
| Event timeline | `available_ms` を横軸にした可視イベントのタイムライン。伏線・回収・予測・因果・確認・解決を色分けし、`now_ms` に赤い破線。未来イベントは描画されない。ホバーで ID・media/available・本文先頭を表示。 |
| Dynamic scene graph | 人物・場所・物体・組織・概念・イベントのノードを型別列に配置し、関係を色付き曲線で描画。状態関係（実線）/ 因果候補（破線）/ イベント関係（before/agent/patient）をチェックボックスで切替。ノード・辺のホバーで有効期間・観測時刻・信頼度・根拠イベント ID を表示。 |
| Beliefs | 変数ごとに現在値、7 状態バッジ（色分け）、確信度バー、上位仮説と確率、独立証拠数・重複除外数・contested フラグ。保留は `（保留: reason）`。 |
| Contradictions & revisions | 矛盾レコード（既存値 vs 新値、解決、検出時刻、新証拠）と改訂履歴（値・状態・原因イベント・種別）。 |
| Causal candidates | 因果候補ごとに状態、事後確率バー、解釈（「支持（確定事実ではない）」/「候補のみ（保留）」/「反証」）、共通原因、必要/十分条件、独立 root 数。 |
| Forecasts & prediction ledger | 確率予測（P、改訂回数、独立手がかり数、重複除外数、解決状況）、人物予測台帳（改訂・当たり/外れ・Brier・supersedes）、誤り記憶。 |
| Foreshadowing / open questions | 伏線・未解決質問の登録・状態・回収内容・時刻。 |
| Spontaneous deliberation | 候補ごとに会話文（💬 ヘッジ付き）、非言語反応（🎭 種別・強度）、長期記憶候補（🗂 要約・重要度）、根拠・spoiler_safe・確認要否。 |
| Calibration / variant comparison | オプション。信頼度→実測正答率のキャリブレーション曲線（状態・予測）とバリアント比較表。 |

## 2. デモ（コミット済み）

| ファイル | 内容 |
|---|---|
| `docs/demo_synth.html` | 合成 test シナリオ（未見ジャンル `historical`、index 4）を `full`・`now=400000ms` で描画。7 状態・イベントタイムライン・シーングラフ・信念・因果候補・予測・伏線・自発的考察 7 候補・キャリブレーション・バリアント比較表を含む。 |
| `docs/demo_longvideo.html` | Long-Video Teacher Lab `dev_30min_night_of_the_living_dead__chunked.narrative.jsonl` を `full` で描画。教師イベントからのシーングラフ（agent/talks_to/before）、暗黙因果候補（保留）、未回収の伏線質問、考察候補を表示。 |
| `docs/demo_aozora.html` | 青空文庫「藪の中」注釈を `full` で描画。食い違う証言（「夫を殺したのは誰」が未解決）、凶器の証言の重み付き統合、保留中の因果候補、自発的考察候補を表示。 |

## 3. 使い方

```powershell
python -X utf8 tools\visualize.py demo
python -X utf8 tools\visualize.py synth --split test --index 4 --variant full --now-ms 400000 --out docs\demo_synth.html
python -X utf8 tools\visualize.py aozora --work-id yabu_no_naka --variant full
python -X utf8 tools\visualize.py longvideo --file dev_30min_night_of_the_living_dead__chunked.narrative.jsonl --variant full
python -X utf8 tools\visualize.py snapshot --snapshot snapshot.json --out out.html
```

- `demo_synth.html` は `results/calibrators_synth.json` と `results/synth_summary_test.json` が存在する場合、校正器と比較表を自動で埋め込む。存在しなくても描画は可能。
- スナップショット JSON は `WorldModelEngine.snapshot(now_ms)` の戻り値、または `engine.to_json(now_ms)` を保存したものを渡す。
