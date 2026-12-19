# Android 統合仕様・移植手順（独立研究 → Engawa 本体）

- 状態: **研究試作・Android 本体未統合**（このブランチでは `engawa/` 配下を変更していない）
- 対象: Android 14 以上（`minSdk 34`, Java 17 source/target）を想定。Kotlin からもそのまま呼べる。
- 禁止・対象外: 有料 API、端末内汎用 LLM 必須化、VOICEVOX、生画面・生音声の恒久保存、Astra 封印データ。クラウド送信なし。
- 依存: Java コアは **JDK 標準ライブラリのみ**（`java.util`, `java.nio`, `java.util.function` など）。Android では `java.nio.file` を使うのはオフライン評価の `ParityCheck` のみで、ライブラリ本体（`WorldModel` 以下）はファイル API を使わない。

## 1. 移植するもの

| 研究側 | Android 側での扱い |
|---|---|
| `java/src/dev/engawa/world/Json.java` | そのままコピー可（Android では `org.json` に置換してもよい） |
| `Ev.java`, `EvidenceGraph.java`, `BeliefEngine.java`, `CausalEngine.java`, `PredictionEngine.java`, `ForesightEngine.java`, `WorldModel.java`, `TextUtil.java` | **そのままコピー可**。パッケージは `dev.engawa.world` のまま、または `dev.muse.plus.world` に一括変更。 |
| `test/.../TestSuite.java`, `ParityCheck.java` | 移植しない（単体テストへ必要なケースだけ持っていく）。 |
| Python `dwb/` | 参照実装・評価ハーネス。端末には入れない。 |

### 1.1 Java コアの API 対応

| 機能 | Java API |
|---|---|
| イベント投入 | `WorldModel.ingest(Ev)` / `ingestAll(List<Ev>)`（`availableMs` 昇順に並べ替え） |
| 信念参照 | `wm.currentBelief(variable, nowMs, capMs)` → `BeliefEngine.Result`（`value`, `status`, `confidence`, `posterior`, `independentIds`, `duplicateIds`） |
| 初期値・直前値 | `wm.beliefs.initial(var, now, cap)`, `wm.beliefs.previous(var, now, cap)` |
| 因果候補 | `wm.causal.evaluate(now, cap, wm.beliefs.retractedIdsAt(now))` または `toMaps(...)`（`asserted` は `supported/stated_goal` かつ `posterior >= 0.72`、`confirmed_fact` は存在しない） |
| 確率予測 | `wm.prediction.forecast(pid, now, cap)`（`probability==rawProbability`。校正器を付ける場合は `rawProbability` に Platt/isotonic を適用してから UI に渡す） |
| 予測台帳 | `wm.prediction.initialPrediction(predictor, now, cap)`, `latestPrediction(...)`, `recentErrors(now, limit)` |
| 伏線・未解決 | `wm.foresight.openQuestions(now, "hint"|"issue")`, `resolved(label, now)`, `retrievePayoff(query, now, k, entities, hint, structured)` |
| 自発的考察 | `wm.deliberation(now, cap)` → `type, target_key, conversation{text}, nonverbal{type}, memory{summary,importance,kind}, evidence_ids, spoiler_safe` |
| 自然文 QA | Java コアには未移植（構造化 API のみ）。Android では既存の質問分類・スロット抽出の結果を上記 API に渡す。Python `dwb/query.py` が参照仕様。 |

## 2. イベント入力アダプタ

Android 側の既存イベント（Phase 9 の統合認知イベント、字幕 ASR、画面 OCR、ゲーム HUD、記憶検索結果など）を `ObservationEvent`（`data/schemas/event.schema.json`）へ変換する薄いアダプタを置く。

| 入力元 | event_type / attrs への写像 |
|---|---|
| 画面OCR/物体追跡 | `observation`（topic/value）または `location`/`possession`/`relation`。`source=sensor:screen`, `source_type=sensor`。`available_ms` は認識完了時刻、`media_ms` は画面・字幕の表示時刻。 |
| 字幕・ASR・発話 | 発言は `statement`/`claim` + `speaker` + `topic/value`。`source=witness:<speaker>` または `sensor:mic`。確信度は ASR 信頼度。 |
| ゲーム HUD 数値 | `observation` topic=HUD 項目、value=値。`expires_at` で古い HUD を失効。 |
| 記憶検索・要約 | 要約は `derived_from` に元イベント ID を必ず入れ、`state=inferred` にする（元証拠と二重加算しない）。 |
| 教師 VLM の長編イベント | `from_narrative_event` 相当の写像。`causal_link` 等は `causal_claim`（`implicit=true`）として保留扱い。 |

**必須ルール**: すべてのイベントで `available_ms` を「実際にその情報が端末に届いた時刻」に設定する。未来情報を先に ingest しても、クエリ時刻 `now_ms` を超える `available_ms` のイベントは信念・因果・予測・伏線・考察のどこからも参照されない（Java/Python とも `available_ms <= now_ms` を各計算でフィルタ）。

## 3. 統合手順（Phase 10 以降の候補）

1. **独立パッケージ追加**: `engawa/app/src/main/java/dev/muse/plus/world/` に Java コア 8 クラスをコピー。既存 `engawa/` のクラスは変更しない。
2. **イベントバス接続**: 既存の統合認知イベント発行箇所から `WorldModel.ingest` を呼ぶアダプタを 1 つ追加。UI スレッドでは呼ばず、単一ライターの `ExecutorService` 上で `synchronized` に実行（`WorldModel` は可変状態を持つため）。
3. **現在時刻の統一**: 端末の単調時計（`elapsedRealtime`）を ms に変換して `now_ms` とする。`media_ms` は動画再生位置、`available_ms` は認識完了時刻。
4. **状態の永続化**: 最小構成ではエピソード終了時に `events`（正規化 JSON）と `predictions`/`foresight` の状態を JSON で保存し、次回起動時に `ingestAll` で再生する（イベント数は 1 時間あたり数百〜数千なので軽量）。長期運用では既存の Episodic Memory SQLite に `dwb_events` テーブル（`event_id TEXT PRIMARY KEY, available_ms INTEGER, media_ms INTEGER, json TEXT`）を追加し、起動時に復元する。
5. **UI/会話への接続**:
   - 状態質問・関係質問・因果質問は `currentBelief` / `causal.evaluate` の結果をそのままプロンプトや応答テンプレートへ渡す。`value == null`（`unresolved`）は「判断できない」と返す。
   - 因果は `asserted==true` でも「〜の可能性が高い（確定ではない）」と表現する。`candidate` は保留。
   - `deliberation(now)` の候補は `priority` 上位のみ採用し、`conversation.text` は `hedge=true` のとき断定表現へ書き換えない。`requires_confirmation=true` の候補はユーザー確認なしに長期記憶へ確定保存しない。
   - 非言語候補は既存の `MuseOverlay` の表情・モーション ID へ対応付ける（`head_tilt`/`curious_gaze`/`thoughtful_pause`/`quiet_nod`/`thinking_pause`）。`intensity` は 0.1–1.0。
   - 長期記憶候補は `memory.summary` と `memory.importance` を既存の記憶候補キューへ渡す（`evidence_ids` と `confidence` を来歴として保持）。
6. **ネタバレ防止**: 予測・伏線候補・回収検索は `now_ms` 以前のみを参照する。`foresight.resolved(label, now)` は解決時刻が未来なら `null` を返す。動画の先読みバッファや既知作品知識をプロンプトに混ぜない。ユーザーが未来を尋ねた場合は「まだ観測していないので判断できない」と返す。

## 4. 予算・性能（デスクトップ JVM / Python 実測、Android 実機は未検証）

- Python 参照実装の合成ベンチマーク（イベント 151 件/シナリオ、質問 54 問/シナリオ）で **約 18–20 ms/query**（CPU、イベント投入・全モジュール更新・質問応答・リーク監査込み）、スナップショット JSON 約 0.4–0.6 MB/シナリオ（gzip 約 50–70 KB）。詳細は `results/synth_variant_comparison.csv` と `resources_summary.csv`。
- 長編動画 215 イベント（12 fixture 合計）で **約 2.8 ms/event**（Python、CPU）。Java コアは同アルゴリズムで外部依存なし。
- 推奨: 1 フレーム/字幕ごとに全スナップショットを作らず、`ingest` は O(変数あたり証拠数) の軽量更新、UI 向けスナップショット生成は 1–2 秒間隔または発話時のみ。証拠数が数千を超える長時間セッションでは、確定済み古いエピソードを JSON 圧縮してアーカイブする（episodic memory 層へ委譲）。
- 実機での CPU 時間・RSS・電池・発熱は**未検証**。JVM テスト（44 件）と Python/Java パリティ（合成 `test000` 151 イベント、信念 30 プローブ、因果 13 辺、予測 5、予測台帳 5、伏線、考察 7、検索）は一致済み（`results/java_test_results.json`）。

## 5. 既知の制約・移植時の注意

- Java コアは**構造化イベント入力**が境界。英語長編動画の暗黙因果候補抽出（`dwb/extract.py`）と日本語自然文質問パーサ（`dwb/query.py`）は Python 参照実装のみ。Android では上流のイベント抽出・質問分類を既存 Phase 9 資産で代替するか、同じ規則を Kotlin へ移植する。
- Java の `BeliefEngine.contradiction` ログや `revisions` の件数は Python と完全一致しない場合がある（値・状態・確率・重複排除・因果辺・予測・伏線・考察のターゲットはパリティ検証済み）。UI 表示に使う場合は件数を厳密比較しない。
- 校正器（isotonic/Platt）は Java コアに未実装。校正済み確率が必要な場合は Python で fit したパラメータ（`results/calibrators_synth.json`）を Kotlin/Java に定数として持たせ、`Calibrator.apply(raw)` 相当の数式（Platt: `sigmoid(a*logit(p)+b)`、isotonic: 区間テーブル）を適用する。
- 時間減衰の半減期は既定 600,000 ms。作品・用途ごとに `BeliefEngine.halfLifeMs` / `CausalEngine.halfLifeMs` / `PredictionEngine.halfLifeMs` で調整可能（本研究では dev で調整していない固定値）。
