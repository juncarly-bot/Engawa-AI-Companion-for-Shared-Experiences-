# Android 軽量認知エンジンへの引き継ぎ（Long-Video Teacher Lab）

## 0. 基本方針
- **Android 本体・APK・`engawa/` 配下は一切変更していない**。本ラボは研究成果物（スキーマ、変換器、fixture、参照コンシューマ、仕様書）のみを `research/long-video-teacher-lab/` に置く。
- 大型 VLM（教師）はクラウド/PC 側のオフライン処理で使い、Android には **構造化イベント列（JSONL）** だけを渡す。端末内で教師モデルを動かさない。
- 既存の **Engawa Common Event v1**（`research/real-world-cognition-lab/stage6/EVENT_SCHEMA.json`）を無変更で通る `*.common.jsonl` を必須の受け渡し形式とする。エンベロープ・状態（observed/inferred/uncertain/retracted）・根拠 ID・有効期限の意味は Stage6 の設計を継承する。
- 実機（Android/ART）での計測は**未実施**。以下の CPU/JVM 数値は参照実装での実測であり、端末性能を示さない。

## 1. 受け渡し物
| ファイル | 役割 | Android での扱い |
|---|---|---|
| `data/narrative_event_schema.json` | Narrative Event Profile v1（教師イベント完全形） | 変換・監査用。必要なら JSON Schema 検証 |
| `event_fixtures/*.common.jsonl` | **Common Event v1 厳密投影**（1 行 1 イベント、UTF-8） | **本命の取り込み形式**。既存 Common Event v1 バリデータ/Emitter と互換 |
| `event_fixtures/*.narrative.jsonl` | Narrative Event Profile 完全形 | 因果・伏線・予測リンクを保持した拡張表現 |
| `event_fixtures/*.compact.txt` | 1 イベント 1 行の超軽量 TSV 風索引 | さらに小さいキャッシュ/デバッグ用（列: event_id\|media_ms\|type\|state\|conf\|participants\|text） |
| `event_fixtures/*.summary.json` | 変換・検証メトリクス | 開発時の確認用 |
| `scripts/java/JsonLite.java`, `scripts/java/EngawaEventLite.java` | 外部依存なしの参照コンシューマ（JDK 17） | Android へは `org.json` または同等パーサで移植するための仕様リファレンス |
| `scripts/convert_teacher_events.py` | 教師出力→イベント JSONL 変換（PC/サーバ側） | 端末には載せない（オフライン変換） |
| `docs/EVENT_CONVERSION_SPEC.md` | 変換仕様・crosswalk・状態規則 | 実装仕様 |
| `results/raw/event_lite_java_benchmark.json`, `results/event_conversion_summary.csv` 等 | 実測 | 設計判断の根拠 |

## 2. 取り込みフロー（Android 側の提案）
1. 受信した `*.common.jsonl` を 1 行ずつパース。必須 13 フィールドと enum（`event_type`, `source`, `state`）、型（`media_ms`/`available_ms` 非負整数、`confidence` 0–1、`attributes` object、`entity_ids`/`evidence_ids` string 配列）を検証。無効行は理由付きで隔離し、現在事実に使わない。
2. `media_ms` 昇順で保存し、`event_type` / `entity_id` / `state` の索引を構築（参照実装 `EngawaEventLite` と同様）。
3. 想起・発話・反応判断では:
   - `state="observed"` のイベントを事実として利用可。
   - `state="inferred"`（`causal_link` / `foreshadow_hint` / `prediction`）は**仮説**として扱い、断定発話や「観測した事実」としての記憶保存に使わない。必要なら「〜かもしれない」表現の根拠に使う。
   - `state="uncertain"` は低信頼・矛盾あり。`state="retracted"` および `supersedes_event_id` で置換された旧イベントは現在事実から除外（監査用に保持は可）。
   - `expires_at` が非 null のイベントは wall-clock ミリ秒を過ぎたら現在状態として使わない（本ラボの教師イベントは null だが既存 Common Event v1 の意味を維持）。
4. 再生位置・発話タイミングは `media_ms`、根拠表示は `evidence_ids` / `attributes.evidence_quote` を使う。`available_ms` は本ラボのオフライン replay では `media_ms` と同値（擬似時計）なので、ライブ処理に流す場合は実際の確定時刻で上書きする。
5. `attributes.narrative_type` で叙事種別（人物出現・場面・行動・台詞・過去言及・因果・伏線・予測・回収・要約）を判定でき、`attributes.common_event_v1_type` で元の写像先を確認できる。`attributes.links` は関連 `event_id`（解決済み）または未解決テキスト（要確認）を含む。

## 3. 実測結果（この研究での値）
- 教師抽出: Qwen3-VL-4B（T4, fp16）で 6 動画（公開 3＋dev 3、合計 190.9 分）を単一パス＋5 分チャンクで抽出。教師生出力 60,844 文字から 216 イベントをパース、うち **215 イベントが有効**（不正 1 件は未知型 `audio_event`）。単一 76 件、チャンク 139 件。型内訳: dialogue 84 / action 58 / scene 40 / person 19 / past 8 / causal 4 / foreshadow 1 / prediction 1、state は observed 209 / inferred 6、異なりエンティティ 179。
- スキーマ検証（jsonschema Draft 2020-12）: Narrative Event Profile v1 **215/215 有効**、Common Event v1 投影 **215/215 有効**（12 ファイルずつ、`results/raw/jsonschema_validation.json`）。
- 変換レイテンシ: 1 アイテムあたり 0.87–4.7 ms（ローカル CPU、Python、12 アイテム合計で数十 ms）。GPU・ネットワーク不要。
- 圧縮・保存量: 対象 190.9 分で Narrative JSONL 194,028 バイト（**1,017 B/分**）／zlib 26,063 バイト（**137 B/分 ≒ 8.0 KB/時**）／compact TSV 31,231 バイト（164 B/分）。入力字幕 41,573 文字に対し zlib は 63%、JSONL は 467%。生 JSONL は冗長だが zlib 保存なら 1 時間約 8KB。
- イベントのみ QA（同一 Qwen3-VL-4B のテキスト回答、26 問）: 単一 65.4%（17/26）、**5 分チャンク 76.9%（20/26）**、字幕全文 75.0%（字幕のある 20 問）。字幕と共通の 20 問ではチャンク 75.0%（15/20）＝字幕 75.0%（15/20）、単一 60.0%（12/20）。平均入力トークンはチャンク 7,366 vs 字幕 2,800 とイベント JSONL の方が重い（平均レイテンシ 5.09 秒 vs 1.56 秒、T4 の教師テキスト推論）。**イベント化は保存・検索用であり、そのまま LLM 文脈に入れると字幕より高コスト**。軽量非 LLM エンジン単体の精度は未検証。
- Java 参照コンシューマ（JDK 17）: 39 イベント・33,642 バイトの `51dUUxFOjDE__chunked.common.jsonl` を **39/39 検証受理**、索引込みロード 27.45 ms。時間範囲検索 0.0038 ms（p95 0.0061）、エンティティ検索 0.0006 ms、型検索 0.0010 ms、キーワード走査 0.0483 ms。複製スケーリングは 10,000 イベントで索引 7.28 ms・エンティティ検索 0.030 ms（`results/raw/event_lite_java_benchmark.json`）。
- 変換上の必須対策: 教師が `[05:00, 05:23]` の MM:SS 表記を多用し、素の JSON ではチャンクの半数が失敗した。正規表現で秒へ正規化して回収。トークン上限による配列 truncation は完全オブジェクト救助で対応（単一 6/6・チャンク全 22 が上限近くで終了）。本番では数値秒固定・JSON Schema/constrained decoding・十分な max_new_tokens が必要。

## 4. ストレージ・帯域の目安
- 実測から: Narrative JSONL 約 1.0 KB/分（60 KB/時）、**zlib 圧縮で約 137 B/分（約 8 KB/時）**、compact TSV 約 164 B/分（約 10 KB/時）。字幕全文より zlib で約 37% 小さい。
- 10 時間分の長編ライブラリでもイベント JSONL は約 0.6 MB、zlib で約 80 KB 程度。SQLite/SharedPreferences へそのまま保存可能（実機計測は未実施）。
- イベントは 1 件あたりテキスト約 55–80 文字・1 分あたり 0.6–2.4 件（30 分動画の単一パスは 0.4–0.6 件/分と疎、5 分チャンクは 0.5–2.4 件/分）。

## 5. 既存 Engawa Android モジュールとの接続案（変更は行っていない）
- `engawa/ENGINE_INTERFACES.md` の既存契約（`EventDetector`/`SceneEvent`、`NarrativeMemory`/`StoryGraph`、`ContextEngine.Situation`、`CompanionPolicy`、`Cognition` 等）とは、Common Event v1 を介して接続するのが最小変更。
- 教師イベントは Stage6 の共通イベントエンベロープと同じフィールド名・状態語彙を使うため、既存のイベント検証・記憶候補・物語メモの流れに `source="teacher_model"` のイベントとして注入できる想定。ただし本ラボでは Android コードの改変・ビルド・APK 検証は行っていないため、結合には Android 側担当の実装・実機検証が必要。
- 因果・伏線・予測を物語記憶（`StoryGraph` 等）へ入れる場合は、既存の「未信頼の AI 出力を検証してから保存」という方針に合わせ、`state="inferred"` を保持したまま扱い、確定事実と混在させないこと。

## 6. 未検証・制約
- Android 実機でのパース速度・メモリ・SQLite/FTS 格納・電池消費は未計測。
- 参照コンシューマは Java 17 JVM 上でのみ動作確認。Android の `org.json` 実装差・ART 最適化・難読化は未検証。
- イベントのみ QA は教師モデル自身をテキスト文脈で使う代理評価であり、軽量な非 LLM 認知エンジン単体での QA 精度ではない（ルールベース回答器での精度は未実測）。
- 教師イベントの因果・伏線・予測は推定であり、正解ラベルとの体系的な人手照合は行っていない。
- データ・既存 Stage6 音響モデルのライセンスは非商用研究限定（`LICENSE_AUDIT.md` 参照）。
