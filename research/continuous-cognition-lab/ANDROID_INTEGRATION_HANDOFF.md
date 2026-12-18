# ANDROID_INTEGRATION_HANDOFF — Android側エージェントへの引き継ぎ

対象: `feature/perception-integration` 以降のEngawa Android本体。本研究ではAndroidコードを変更していない。以下は研究結果に基づく実装仕様・優先順位・受け入れテスト。

## 1. 最優先（モデル追加なし・JVMのみで実装可能）
1. **二重時間軸と状態フィルタ**: `StoryGraph.Fact` の `validFrom/invalidAt` に加え、記憶検索時に `now_ms`（情報到着時刻）と `capPos`（視聴位置）を必ず渡す。`recordedAt > now_ms` の記憶を検索候補から除外する。状態質問（「今」「第N話時点」）では `valid_at(capPos)` なレコードのみを候補にし、閉じた旧状態は履歴として低順位にする。
2. **型分離（事実/予想/意見/感情）**: 検索クエリの意図（fact / prediction / opinion / order / general）を判定し、fact意図では `prediction` を候補から除外、prediction意図では `prediction` のみ、opinion意図では `holder`（user/ai）で絞る。推測・予想は `observed_facts` に混ぜない。
3. **作品スコープと未観測話のabstention**: 検索結果を `workKey` で分離（同名別人対策）。クエリが「第N話」を含み、その作品・話の観測が1件も無ければ空結果＋理由 `unobserved_episode` を返す（LLMに推測させない）。
4. **削除カスケード**: `forgetEvent` / 利用者削除で、レコード本体・`NarrativeRecall`索引・埋め込み/キャッシュ・グラフ辺・`Digest.summaryOf` 由来の要約を再構築または除去する。テストで再出現0件を保証。
5. **B0の字句規則を長文に使わない**: 本研究の青空文庫で `Rules.relevance` ベースB0は Recall@5 0.118（BM25 0.979）。既存 `NarrativeRecall` のBM25＋相対正規化を主検索にし、`MemoryRank` は短い生活記憶のフォールバックに限定する。
6. **検索スコアから忘却減衰を外す**: `P1_no_forgetting` が制御コーパスで Recall@5 0.938 vs 減衰あり 0.842。忘却は保存時の段階的圧縮に分離する。
7. **順序質問の軽量ソルバ**: 「AとBのどちらが先/後」はLLMに聞かず、引用された2レコードの `pos`（作品内タイムライン）を比較して答える/候補順を決める。制御コーパスで順序正答率 35.3%→99.3%。

## 2. 推奨データスキーマ（SQLite / JSON共通）
```json
{
  "id": "string",
  "kind": "observed_fact|episode|prediction|inference|emotion|user_opinion|ai_opinion|summary|visual_observation|audio_observation",
  "work_key": "string",
  "episode": 0,
  "pos": 0,
  "recorded_at": 0,
  "valid_from": 0,
  "valid_to": -1,
  "status": "active|closed|predicted|observed|retracted|deleted",
  "holder": "user|ai|environment|",
  "speaker": "string",
  "source": "user|ai",
  "confidence": 0,
  "importance": 0,
  "emotion": 0,
  "approved": false,
  "text": "string",
  "entities": ["work/entity"],
  "cause_id": "string",
  "keyframe_ref": "string",
  "summary_of": ["id"],
  "modality": "text|visual|audio",
  "deleted": false
}
```
- `pos`: 作品内の出来事時刻（話番号×1e9＋話内ms等）。`recorded_at`: AIが知った壁時計ms。UIの視聴位置 `capPos` とは別物。`valid_from/valid_to`: その事実・状態が有効な作品内区間（`-1` は現在も有効）。
- 検索クエリ入力: `{text, work_key, cap_pos, now_ms, intent?, top_k}`。
- 検索出力: `{hits:[{id, kind, text, score, pos, valid_from, valid_to, recorded_at, holder, keyframe_ref}], abstained:boolean, reason:"unobserved_episode|...", elapsed_ms}`。
- 保存先: 既存SQLite（FTS5非依存）。検索索引は既存 `NarrativeRecall`（5,000件上限＋SQLite LIKE第2段）を維持。ベクトルは任意・研究用。ONNX Runtime AARを新規追加しない。

## 3. 検索パイプライン案（既存クラス対応）
1. `NarrativeMemory` から作品・時点に応じた候補を取得（既存 `NarrativeRecall.search` を拡張）。
2. 追加フィルタ: `recorded_at <= now_ms`、`work_key`一致、`valid_at(cap_pos)`、意図別kindフィルタ、未観測話チェック。
3. スコア: BM25相対正規化＋作品一致＋重要度/感情/確信度/承認＋（必要なら）クエリが言い換え・曖昧な場合のみ密ベクトル補助。完全一致・数値・固有名詞・引用符付きクエリではBM25優先（ruri単独はID検索が弱い）。
4. 順序意図は `pos` 比較リランク。結果上位4〜10件をプロンプト/DecisionTraceへ。
5. 削除済み・未観測は返さない。失敗時は理由コードを返す。

## 4. 段階的導入と優先順位（研究結果ベース）
| 優先 | 機能 | 根拠（実測） | 追加コスト |
|---:|---|---|---|
| P0 | 二重時間軸＋recorded_atカットオフ＋型分離＋作品スコープ＋未観測abstention＋削除カスケード | 制御5seed: 古い状態誤認69.9→0%、予想/事実混同49.4→0%、未来情報漏洩100→0%、誤想起84→0%、削除再出現0 | 純Java、モデル不要 |
| P1 | BM25主検索化（既存NarrativeRecallの活用拡大）と順序リランカー | 青空文庫 Recall@5 0.118→0.979、順序35.3→99.3% | 純Java、既存BM25活用 |
| P2 | 段階的忘却圧縮（重要・承認・反復は保持、低重要度episodeのみ要約＋キーフレーム参照） | 30日で容量18.2%減・重要hit87%。ただし詳細損失大のため閾値/対象は要調整 | 純Java＋SQLite |
| P3 | 2段階自発反応（即時ジェスチャ→発話ギャップで短評、予想答え合わせ、反復抑止） | 代理評価: 割り込み100→0%、重要カバレッジ0.8→0.9、反復4→0（ToSタイムライン） | 純Javaルール |
| P4 | 任意の日本語埋め込み（ruri-v3-30m等）を言い換え検索の補助に | 制御R@5 0.842 vs 密なし0.750（寄与）、実文完全一致では−0.01〜−0.03 | モデル同梱/変換・RAM・実機計測が必要。**未検証** |
| 不採用 | Android端末内の一般LLM、FTS5必須化、検索時忘却減衰、外部ベクトルDB、要約のみ検索 | 本研究・既存研究の実測 | — |

## 5. 絶対に守る制約
- 画面・音声取得の停止ゲート（`PlaybackGate`）、同意（`CloudConsent`）、除外アプリ、クラウド送信同意を必ず経由。停止・同意撤回時に遅延コールバック・キュー内ブロックを無効化。
- 生の画面画像・音声・個人情報を長期保存しない。代表キーフレームは参照のみ、必要なら利用者承認と削除経路を用意。
- ユーザーの明示的保存・訂正・削除を優先。AIの推測・予想を事実として固定しない。
- DeepSeek API呼び出しは既存のCallBudget/UsageBudget/同意を維持し、検索だけでは呼ばない。端末内LLMを再導入しない。
- 本研究のローカルCPU/Colab L4の速度をAndroid実機性能として報告しない。

## 6. Android側で追加すべきテストケース（JVM単体＋可能ならAndroid計測）
1. `temporalStateAtEpisode`: 第3話時点で第4話以降の状態・後日判明事実が返らない。`now_ms < recorded_at` の記憶が除外される。
2. `predictionFactSeparation`: fact意図クエリのtop-kに `kind=prediction` が含まれない。prediction意図では逆。混同率0%。
3. `sameNameDifferentWork`: 作品Dの「ユウキ」検索に作品Aの「ユウキ」記憶が混ざらない。
4. `unobservedEpisodeAbstention`: 「第6話」の未観測作品で空結果＋`reason=unobserved_episode`。
5. `orderComparison`: 引用2イベントの「先/後」が `pos` で正しく決まる（同時刻・未知posは回答保留）。
6. `deleteCascade`: 削除後に本体・要約・索引・グラフ・ベクトルから消え、同一クエリで再出現0件。
7. `forgettingPolicy`: 承認済み・重要・関係・予想は圧縮されず、低重要度episodeのみ要約化。削除対象は残らない。
8. `opinionHolder`: 「ユーザーは…どう思っている？」にユーザー意見のみ、「Engawaは…」にAI意見のみ。
9. `latencyBudget`: 既存 `NarrativeTest` の端末内検索p50閾値（既存目標100ms以内）を維持。今回の研究値はホストCPUなので端末で再計測。
10. `stopAndConsent`: 検索・記憶書き込み中に停止/同意撤回しても次操作で書き込まれない（既存StopGate/Consentテスト維持）。

## 7. Android側が実機で再計測すべき未検証項目
- ARM64実機での検索p50/p95（1k/10k/50k件、SQLite段階実行）、常駐RAM（目標450MB以内のうち記憶索引寄与）、電池・発熱。
- ruri-v3-30m等を導入する場合のONNX/TFLite変換サイズ・INT8精度低下・推論時間。**本研究では未測定**。
- 実ゲーム/アニメでの教師観測精度と、人間が感じる反応自然さの評価（モデル自己採点ではない人手評価）。
