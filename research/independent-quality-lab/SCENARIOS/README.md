# SCENARIOS — 人工共同体験シナリオ 561件

**すべて人工データです。** 実在の作品・人物・利用者・アプリ・記録ではありません。Astra封印評価データは使用していません。

## 構成

| ファイル | 内容 |
| --- | --- |
| `generate_scenarios.py` | 決定論的ジェネレータ（seed 20261219）。18必須カテゴリ + `multi_mix` を生成 |
| `scenarios.jsonl` | 561行のシナリオ本体（人工明示・1行1シナリオ） |
| `validate_scenarios.py` | 件数・被覆・構造一意性・PIIパターン・カテゴリ根拠を検証 |
| `taxonomy.json` | カテゴリ・レシピ・ドメイン・イベント型の定義 |
| `scenario_manifest.json` | 集計（総数、一意シグネチャ、被覆、イベント数、発言/保留/想起プローブ数） |

## 生成結果（検証済み）

- 総数 **561**（18必須カテゴリ 各28〜35件 + `multi_mix` 36件）
- 一意ID 561 / 構造シグネチャ一意 **561**（重複 0）/ ペイロード重複 0
- 総イベント 約10,200、発言期待 540、保留期待 164、想起プローブ 610

| 必須トピック | カテゴリ | 件数 |
| --- | --- | ---: |
| ゲームの勝敗 | `game_outcome` | 28 |
| 戦況変化 | `battle_shift` | 28 |
| アニメ鑑賞 | `anime_viewing` | 28 |
| 映画鑑賞 | `movie_viewing` | 28 |
| 読書 | `reading` | 28 |
| 音楽 | `music` | 28 |
| 講義 | `lecture` | 28 |
| 雑談 | `chat` | 28 |
| 勉強 | `study` | 28 |
| ユーザーの発話 | `user_utterance` | 28 |
| 長時間の沈黙 | `long_silence` | 35 |
| 以前の作品への復帰 | `return_to_work` | 35 |
| 予測の失敗 | `prediction_failure` | 28 |
| 人物の再登場 | `character_reentry` | 35 |
| 画面取得失敗 | `screen_capture_failure` | 28 |
| 音声取得失敗 | `audio_capture_failure` | 28 |
| API障害 | `api_failure` | 28 |
| ネットワーク切断 | `network_disconnect` | 28 |
| 横断複合（追加） | `multi_mix` | 36 |

## 水増し防止（意味のある多様性）

- レシピは各カテゴリ4〜6種（合計76種）。ゲームの逆転勝利、ボス警告直後の発話保留、アニメの台詞中の割込みガード、映画の静かな対峙、読書の栞復帰、音楽の拍手/無音、講義の休憩/画面失敗、勉強の脱線復帰、予測の外れ/考え直し、別名開示、権限取消、DRM音声不能、APIタイムアウト、機内モード等、**構造の異なる出来事系列**を定義。
- 各レシピは7バリアント（multi_mixは6）。バリアントは名前・数値だけでなく、**冒頭の環境フレーム数（2〜6）と視覚種別、途中に挟まる環境フレーム数（1〜3）と位置、末尾の休止/フレーム形状**を変え、構造シグネチャを全件一意にしている。
- バリデータがカテゴリ固有の根拠（例: `screen_ok=false` の存在、`silence>=600`、`failure kind=api_*`、`network online=false`、`audio_ok=false`）を検査。
- 会話期待は製品の文書化された規則（3.5s台詞ホールド、4s緊張、12sユーザー発話、読書/勉強は質問のみ、重複抑止、古い観測≥12s、発話上限）に合わせ、自動調整で「期限内の発言機会」と「ホールド窓内の保留機会」を明確に分離している。

## 実行

```powershell
cd research/independent-quality-lab/SCENARIOS
python generate_scenarios.py      # 再生成（決定論的）
python validate_scenarios.py      # 検証（VALID / 統計）
```

イベント契約の詳細は `BENCHMARK_RUNNER/engawa_qa/SCENARIO_CONTRACT.md`。
