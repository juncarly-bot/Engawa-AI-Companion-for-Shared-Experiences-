# FAILURE_ANALYSIS.md — 失敗・未達・限界（重要）

本ラボは合成評価で高い数値を得たが、公開実データ・Android・人間評価では未達・未検証が多い。
以下を隠さず記録する。

## 1. 長期記憶 Stage 3

1. **公開 LongMemEval S cleaned の目標未達**（既閲覧公開; 最終実行値）
   - session hit@10 **0.844**（目標 .95、Stage2 .830 から微増）、evidence hit@10 **0.780**（目標 .88、Stage2 .788 から微減）、
     reject recall **0.300**（目標 .80）、over-abstention **0.130**（目標 .08）。
   - 独立合成スイートの verifier 閾値（focusCovTop10 .44 / OOV .58 / sentenceCov .22）をそのまま適用した結果、
     LME の言い換え質問・推薦質問・複数セッション質問で OOV や低 coverage になり過剰棄権した。
   - 非棄権時の retrieval は強い（LME dev 探索で ~.98 session / ~.94 evidence）が、verifier の分布汎化が課題。
2. **独立合成スイートの飽和とバイアス**
   - answerable session/evidence 1.000 はテンプレート語彙とクエリの重なりが高く、実会話の難しさを反映しない。
   - reject recall は dev .800 / test .800 と目標境界ちょうど。合成テンプレートの難易度に強く依存。
   - 汎用 date parser バグ修正（"o'clock" 等の時刻表現追加）が TIME 質問の reject recall を test .9385→.800 に低下させた。
     修正後に test を再評価しており、もはや完全な未見 hold-out ではない（DATA_LEAKAGE_AUDIT 参照）。
3. **LoCoMo 未再評価**、**LongMemEval oracle 未実行**、**question decomposition は既定 OFF**（dev で有効な改善を確認できず）。
4. **semantic/embedding 検索**: Stage 2 の外部埋め込み(512MB)不採用を踏襲し、Stage 3 も既定は lexical のみ。
   意味検索・小規模多言語埋め込みの新規比較は限定的（Stage 2 probe の参照に留まる）。
5. **100k のメモリ**: p95 6.9–7.9 ms, DB 15.8–23.7 MB は達成だが heap used 284–465 MB (desktop JVM)。
   Android では過大な可能性が高く、postings のオブジェクト/配列オーバーヘッド削減が必要。
   SQLite 実行の wall time 126s は他 JVM 並列実行の影響を受けている（p95/DB は参考値としても測定条件を明記）。
6. **vacuum の回収量**: 小規模データでは gzip chunk の再圧縮差が小さく 5 B しか減らないケースがある。
   大規模 100k では file 157 KB / sqlite 8.04 MB 回収を確認。削除復活 0 は全ケースで確認。
7. **Stage 1/2 互換**: Stage 2 の SQLite row schema からの移行スクリプトは無い。`Stage3Store` は別形式。

## 2. Dynamic World Model

1. **raw 抽出の実データ性能が低い**: Aozora 注釈文 event-type recall **0.346** / slot **0.231**、
   long-video teacher evidence_quote event-type recall **0.333** (2/6)。パターンベースで比喩・文語・主語省略・雑談字幕に弱い。
2. **raw synthetic 100% は単純テンプレート**: 真の汎化性能ではない。字幕/ASR/OCR も合成ノイズのみ。
3. **代名詞解決**: recency のみで性別・談話構造・視覚手がかり不使用。曖昧フラグは立てるが誤解決しうる。
4. **Java EventExtractorLite** は Python 抽出器のサブセットでパリティ未検証。日本語人名の hiragana 名は対象外。
5. **long-video 因果被覆 2/4**、raw payoff/issue 抽出未評価、因果候補は保留のままで asserted 0（慎重側）。
6. **Aozora/long-video は既存ラボからのコピー**で、本ラボで新規に人手注釈したものではない。単一注釈者・弱教師ラベル。
7. **WorldModel の decay**: 統合アーキテクチャでは長期状態維持のため `beliefs.decay=false` に変更した。
   世界モデル単体の本来の時間減衰評価とは条件が異なる。

## 3. Personal Adaptation

1. **合成ユーザーのみ**: 実ユーザー・公開会話での検証なし。静的 6 ドメインは answered accuracy が飽和 (0.995–1.0) し、
   手法間の差は coverage/Brier とドリフト/文脈シナリオにしか出ない。
2. **ドリフト**: 明示訂正なし・正の証拠のみのストリームでは、EMA (8日) と ADWIN 風 (60日) 以外は late accuracy 0。
   ADWIN 風は疎な証拠のため検出が遅い。Contextual bandit / DLTS は負のフィードバックがないと旧嗜好を更新できず 0。
3. **文脈バンディット**: contextual accuracy 1.0 は 4 種の合成文脈・固定線形報酬テーブルに対する結果。実世界の非定常・
   非線形報酬での性能ではない。LinUCB/DLTS のハイパーパラメータ探索は未実施。
4. **永続化**: 明示設定・hidden・pause のみ export/import 対応。学習済み戦略内部重みは再起動で失われる。
5. **安全契約**: 「沈黙を好意/拒絶と解釈しない」「明示優先」「inspect/correct/delete/pause」「AI 人格分離」は
   ユニットテスト 96/96 で検証したが、UI・実運用での誤用防止は Android 統合側の責務。

## 4. Personality & Spontaneous Thought

1. **合成 24 シナリオ・テンプレート文のみ**。自然さ・ユーモア・間合いの人間評価なし。LLM 生成文ではない。
2. **発話の意味**: 意見・記憶・質問・予測のテキストは固定テンプレートで、実際の文脈依存生成ではない。
3. **事実と意見の区別**: PersonaEngine は意見台帳中心で、Stage 3 記憶や World Model との深い統合は
   統合パイプライン側で行う。意見台帳・共有体験・予測の永続化は未実装。
4. **質問予算/タイミング**: 固定閾値 (3/session, 連続不可, relevance .40, cooldown 14日)。ユーザー適応との
   ドメイン別ルーティングは限定的（style のみ統合）。
5. **ablation の解釈**: `no_memory_gating` で curiosity 質問が 0 になるなど、候補選択順序の影響が大きく、
   単純な「精度寄与」と読まないこと。`baseline_eager` は故意に作った対照で、実際の既存アプリの性能ではない。

## 5. Adaptive Learning

1. **合成学習者のみ**、IRT 寄り生成モデルのため IRT が Brier 0.189 で最良、BKT 0.274。生成モデル依存の結論。
2. **FSRS 風が fixed 3d に敗北**: 合成指数忘却・4 reviews/day 上限・未最適化重みのため FSRS .656 / SM-2 .651 < fixed .728。
   公式 FSRS の優位性は主張できない。
3. **IRT は既知項目難度前提**で項目パラメータ推定なし。BKT パラメータ固定。
4. **概念グラフは 16 概念の手作り**。科目非依存の設計だが実データ検証なし。ヒント内容は汎用テンプレート。
5. **直接回答要求は常に許可**（拒否 0）をテストで確認。学習方針による不必要な拒否は実装していない。

## 6. Cognitive Architecture

1. **統合 end-to-end 評価は合成ストリームのみ**。公開対話データでのパイプライン全体評価は未実施
   （コンポーネントの公開評価は memory=LongMemEval, world=Aozora/long-video のみ）。
2. **状態 QA の world 依存**: world model / event extraction を無効化すると、BM25 記憶検索は最新状態ではなく
   短い古い記述 (harbor) を上位に返し factual=0 になる。記憶側に時間的状態解決がないため。
3. **モジュール間カップリング**: `no_memory_gating` や `baseline_eager` では persona が direct question より
   共有体験を優先するなど、単一モジュール無効化の影響が他モジュールへ波及する。ablation は独立寄与ではなく
   システム全体の感度として解釈する。
4. **再起動永続化の範囲**: memory snapshot と adaptation 明示設定/hidden/paused のみ。学習済み適応重み、
   WorldModel イベント列、意見台帳・共有体験、学習 FSRS/BKT 状態は再起動で失われる。完全なプロセス再起動
   永続化は未実装。
5. **トークン削減の定義**: `estimatedTokens = 20 + ceil(chars/4)`、RAG baseline = `120 + ceil(top10 text chars/4)`。
   実 LLM のトークナイザや system prompt 全体ではなく、コンテキスト選択部分の近似。有料 API は 0 回で実測していない。
6. **遅延**: 平均 1 ms/turn は小規模インメモリ合成。100k 記憶をロードした状態での統合パイプライン end-to-end は
   Stage3 単体 p95 6.9–7.9 ms + パイプライン処理の合算を別途実機で測る必要がある。
7. **Android 実機・人間評価・エミュレータ検証は未実施**。Heap 使用量大 (100k で数百 MB) は端末リスク。
8. **日付パーサ修正後の test 再評価**: 独立合成 test の完全未見性は初回評価後に失われた。
