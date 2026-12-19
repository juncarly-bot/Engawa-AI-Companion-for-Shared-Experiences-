# Research Plan — Engawa Cognitive Intelligence Laboratory

## 0. 目的とスコープ

従来独立していた 6 研究（episodic memory relationship / stage2, dynamic world belief lab, personality conversation lab,
long-video teacher lab, multimodal stage7）を把握し、重複を避けながら以下の統合研究を新規ブランチ
`research/cognitive-intelligence-lab` の `research/cognitive-intelligence-lab/` 配下で発展させる。

1. 長期記憶 Stage 3（最優先）
2. 動的世界モデル（raw multimodal 抽出と structured oracle の分離）
3. 個人適応システム
4. 人格と自発的思考
5. 学習支援の個人適応
6. 認知アーキテクチャ統合と独立ライブラリ化

制約: Android 本体変更禁止、main/既存研究ブランチ変更禁止、CPU 中心、有料 API 0、GPU 学習なし、
Astra 封印データなし、Stage 5 凍結蒸留モデル再採用なし、個人情報なし。公開・人工データのみ。
既に閲覧済みの公開 held-out（LongMemEval S cleaned, LoCoMo）を新しい未見評価として扱わない。

## 1. 既存研究との関係（重複回避）

| 既存研究 | 再利用したもの | 本ラボでの発展 |
|---|---|---|
| `research/episodic-memory-relationship` (Stage 1) | 記録型・削除・スロット・永続化の契約、回帰テスト | Stage 3 で再実装した検索・検証層の比較基準 |
| `research/episodic-memory-stage2` | `Stage2Text`, `Tokenizer`, `SynonymLexicon`, `MemoryRecord`, `RecallHit/Result`, Stage 2 ベースラインコード | Stage 3 エンジン、compact segment store、検証分離、LongMemEval 相当の独立評価、100k 容量・速度 |
| `research/dynamic-world-belief-lab` | Python `dwb` 全体、Java `dev.engawa.world`、既存評価データ（合成/Stage7/Aozora/long-video） | 生入力 multimodal extractor (`dwb/raw_extract.py`)、structured oracle と raw の分離評価、Java 軽量抽出器 |
| `research/personality-conversation-lab` | 設計原則（意見台帳・自発性・過剰質問抑制・非言語/沈黙）を参照 | 独立 Java `PersonaEngine` として統合、証拠・記憶・適応との接続 |
| `research/long-video-teacher-lab` | 長編動画 narrative events 12 fixture 215 events（弱い教師ラベル） | raw evidence_quote からの抽出評価、因果/伏線/予測の保持評価 |
| `research/multimodal-stage7` | 構造化世界モデル 840 問の参照データ | Java/Python 世界モデルの structured reference 再評価（改造なし） |

## 2. 段階計画（すべて commit で保全）

1. **Stage 3 long-term memory** (`d91009e`): 候補抽出と根拠検証の分離、BM25 ルート比較
   (p9/S2/hybrid/dynamic/char/session/date/stem/synonym)、compact segment store (file / SQLite BLOB + cache)、
   delete/vacuum/reopen、LongMemEval-cleaned 公開評価（既閲覧）、新規独立合成 LongMemEval 相当スイート dev/test、
   100k synthetic capacity/latency、27 unit tests + Stage 2 回帰 24 tests。
2. **Dynamic world model 拡張** (`c302f75`): raw multimodal extractor（自然文・字幕・OCR・ASR、代名詞解決、因果/伏線/予測）、
   synthetic raw suite dev/test（oracle structured vs raw pipeline 分離）、Aozora/long-video raw probe、
   structured reference 再実行、Python 7 tests + Java world 44 tests。
3. **Personal adaptation** (`3c5596a`): 8 手法比較、330 日ドリフト・365 日再学習、文脈バンディット、
   明示設定優先・沈黙非解釈・inspect/correct/delete/pause・AI 人格分離、96 contract tests。
4. **Personality / spontaneous thought** (`0e0b1de`): 意見台帳と変更履歴、証拠更新、迎合抑制、記憶言及ゲーティング、
   質問予算、タイミングゲート、予測登録・答え合わせ、28 tests、9 variant ablation。
5. **Adaptive learning** (`15c73af`): BKT/IRT/EMA 比較、SM-2/FSRS 風/固定間隔/復習なし比較、概念依存グラフ、
   誤解記憶、段階ヒント、直接回答要求の無条件優先、29 tests。
6. **Cognitive architecture integration**: 統合パイプライン、全モジュール無効化アブレーション、basic vs advanced、
   30/90/365/730 日仮想時間、10k/100k 容量・速度（Stage 3 参照）、誤認識・矛盾・欠落耐性、再起動・削除、
   CPU/トークン削減、公開データ独立評価参照、25 tests。
7. **監査・文書・再現性**: 失敗分析、データ漏洩監査、ライセンス監査、SHA-256、再現手順、最終報告。

## 3. 評価原則

- 合成評価と公開実データ評価を常に分離して表記する。
- train/tune/final の分離: Stage 3 検証閾値は独立合成 dev のみで選択し test で凍結。LongMemEval は既閲覧公開ベンチであり
  新規未見 hold-out とは呼ばない。新規独立スイート test は凍結後 1 回評価（その後、汎用日付パーサのバグ修正後に
  一度だけ再実行した事実をデータ漏洩監査に開示）。
- 目標未達は隠さない（FAILURE_ANALYSIS.md）。
