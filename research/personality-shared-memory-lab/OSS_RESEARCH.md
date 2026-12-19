# OSS_RESEARCH.md — 関連 OSS・公開研究の調査と採否

- **調査日:** 2026-12-20 / **範囲:** 人格・共有記憶・ユーモア・内省・長期評価に関連する OSS と公開ベンチマーク。
- **重要な前提:** 本ラボは **新規の外部 OSS コード・モデル重み・公開データセットを取り込んでいない**。以下は既存リポジトリの調査メモ（`engawa/MEMORY_RESEARCH.md`, `engawa/OSS_RESEARCH.md`, `engawa/THIRD_PARTY_NOTICES.md`）と公開情報に基づくデスクトップ調査であり、各リポジトリの最新 HEAD での再検証や法的レビューではない。採用候補のライセンスは必ず原リポジトリの LICENSE / NOTICE 原本で再確認すること。
- **Android 前提:** minSdk 34 / compileSdk 35、JDK 17、追加の大規模 DB・ネイティブライブラリ・端末内汎用 LLM・常駐 Python サービスを持たない。新規 Gradle 依存ゼロ。

## 1. 一覧

| OSS / 研究 | 役割 | ライセンス（確認元） | Android 互換性・依存 | 採否と理由 |
|---|---|---|---|---|
| **Generative Agents** (Park et al., 2023; `joonspk-research/generative_agents`) | memory stream + recency/importance/relevance 検索 + reflection | 既存 `engawa/THIRD_PARTY_NOTICES.md` / `Memory-algorithms-SOURCES.txt` の記載を参照（実装コードは未取得） | Python + 外部 LLM/ゲーム環境依存。そのままでは Android 単体で動かない | **設計参考のみ**。検索スコアと反省の考え方は既存 Engawa がすでに一部採用済み。本ラボは反省を構造化仮説・証拠・反証へ拡張。コード・プロンプトはコピーしない |
| **Mem0** (`mem0ai/mem0`) | 長期記憶の抽出/更新/検索、BM25 正規化、重複排除 | Apache-2.0（`engawa/MEMORY_RESEARCH.md` で固定コミット `50d6f44` を確認済み） | Python/Node サーバまたはライブラリ、ベクトル DB 依存が中心 | **既存 Engawa の採用分を再利用**（BM25 正規化・完全一致統合・entity boost）。本ラボは追加コードを持ち込まない。Android へ Python 実行系を持ち込む案は不採用 |
| **Letta / MemGPT** (`letta-ai/letta`) | 記憶階層・コンテキスト予算・自己編集ツール | Apache-2.0（既存調査メモ `1131535`） | Python サーバ + DB + LLM ツール呼び出しが前提 | **思想のみ参考**（固定ブロック予算は既存 `NarrativeRecall.budget` が採用済み）。モデルによる自己書き換えは事実汚染・削除復活のリスクがあるため不採用 |
| **Project AIRI** (`moeru-ai/airi` / AIRI) | キャラクター会話・記憶・live 感の参照 | 既存 `THIRD_PARTY_NOTICES.md` に MIT 表示（Project AIRI, Copyright (c) 2024-PRESENT Neko Ayaka）。該当コードは既存の Cognition 系のみ | Web/デスクトップ寄り。キャラクター素材・voice は別条件 | **参考・既存採用分のみ**。本ラボは新規コード・素材を取り込まない。キャラクターの人格固定・自己像の設計参考に留める |
| **RAPTOR** (`parthsarthi03/raptor`) | 再帰的要約木・collapsed tree 検索 | MIT（既存 `MEMORY_RESEARCH.md` で固定） | Python + embedding LLM。Android 単体では重い | **抽出型要約の考え方のみ既存採用済み**。本ラボの L4 digest/L5 gist は元 ID を保持する非再帰的要約で、外部 embedding 依存なし。collapsed tree 検索は不採用 |
| **A-MEM** (`agiresearch/A-mem`) | Zettelkasten 的メモリリンク・進化 | MIT（既存 `MEMORY_RESEARCH.md` で固定） | Python + LLM/embedding | **リンク発想のみ参考**。近傍自動書き換えは不採用。本ラボは `related_memories`/`supporting_evidence` を明示 ID で保持 |
| **N.E.K.O.** (`Project-N-E-K-O/N.E.K.O`) | 共同鑑賞・記憶・正負証拠の別減衰 | Apache-2.0（第三者条件あり、既存調査） | 複数 Python サービス/フロントエンド | **数式の参考のみ**（既存 Engawa が証拠減衰を参考）。本ラボは独自の忘却モデル比較を実装。コード・素材は未使用 |
| **MemoryBank** (Zhong et al., 2024, AAAI) | Ebbinghaus 忘却曲線による記憶更新・要約 | 論文・実装ライセンス未確認（本ラボ未使用） | 研究実装は LLM/embedding 前提 | **概念参考のみ**。忘却曲線・再想起・要約の比較対象。コード・データは未使用 |
| **HippoRAG** (Gutiérrez et al., 2024) | 海馬索引に着想した KG + Personalized PageRank | 実装ライセンス未確認（本ラボ未使用） | グラフ DB/embedding/LLM が必要で Android 単体に不向き | **不採用**。100k 記憶・p95 50ms 目標と端末メモリ制約に対し過剰。本ラボは転置索引 + 候補上限で代替 |
| **LongMemEval** (Wu et al., 2024/2025) | 長期会話記憶の 5 能力ベンチマーク | データ・コードのライセンス要確認（本ラボ未使用） | 評価ハーネスは Python/LLM。実データ・個人会話を含み得る | **評価設計の参考のみ**。本ラボは公開データをコミットせず、独自合成プローブで検証。実データ評価は別承認・別ライセンス確認後 |
| **LoCoMo** (Maharana et al., 2024) | 長期会話・イベント要約ベンチマーク | データ・コードのライセンス要確認（本ラボ未使用。既存 episodic-memory-stage2 が参照） | 会話データ・評価スクリプト | **参考のみ**。本ラボは未使用。公開データの再配布条件を確認せずに取り込まない |
| **Miru** (`kiyotakali/Miru`) | 感情慣性・注意信号・記憶の参照 | Apache-2.0（既存 `OSS_RESEARCH.md`）。ただし Live2D Cubism 等は別ライセンス | 既存 Engawa は一部の数式のみ Java 移植済み | **既存採用分を維持**。本ラボは追加の Miru コードを取得しない。本ラボの有界 ODE は独自実装 |
| **xiaokeai** (`liupig/xiaokeai`) | 時系列メディア処理の参照 | Apache-2.0（コード） / NOTICE・第三者素材条件あり（既存調査） | 既存 Engawa が `MediaTimeline` を移植済み | **既存採用分を維持**。本ラボは追加コードなし |
| **Droy** (`moonoops/Droy`) | Android ペット・チャット・記憶の参照 | AGPL-3.0-only（既存 `OSS_RESEARCH.md`） | Android だが AGPL のソース提供義務・第三者条件 | **不採用**。本ラボはコード・素材を取り込まない。AGPL の混入を避ける |
| **mochi-llm-pet** | Windows/PyQt ペット | 再利用許諾の LICENSE が確認できず（既存調査） | デスクトップ依存 | **不採用**。ライセンス不明コードは使用しない |

> 注: 上表の「ライセンス（確認元）」は既存リポジトリ調査時点の記録、または未確認の明示である。本ラボでは新規 OSS を追加していないため、既存の `engawa/THIRD_PARTY_NOTICES.md` と `engawa/OSS_DEPENDENCIES.md` の表示を変更していない。

## 2. 本ラボの依存と Android 適合性

- **Python 研究実装:** Python 3.15 標準ライブラリのみ（`unittest`, `json`, `math`, `random`, `hashlib`, `csv` 等）。numpy すら不要。外部パッケージ・ネットワークなし。
- **Java 移植候補:** JDK 17 標準ライブラリのみ（`java.security.MessageDigest`, `java.util.*`, `java.lang.Math`）。Android API 34+ でそのまま利用可能な API のみ。JNI・TFLite・Room 等の新規依存なし。
- **既存 Engawa への追加:** 本ラボは研究ディレクトリ `research/personality-shared-memory-lab/` のみを追加し、`engawa/` 製品コード・アセット・Gradle 設定を変更していない。Handoff で既存 `NarrativeMemory.Persistence`（SQLite の key/value 行）と `Store.clearEpoch` を再利用する設計を示す。
- **性能:** Python デスクトップの最終実行で 100k 記憶 p50/p95/p99 = 19.9 / 23.0 / 164.1 ms、300k p95 5.5 ms（候補上限 500、実行ごとに p95 20–47 ms 程度で変動）。これは Android 実機値ではなく、Java 移植候補の実機計測が必要。重み・埋め込みモデル・GPU は使わない。

## 3. 採用・不採用の理由（要約）

- **採用した考え方:** 記憶ストリームの recency/importance/relevance（Generative Agents）、BM25 正規化と完全一致重複排除（Mem0、既存 Engawa に実装済み）、固定ブロック予算（Letta、既存）、証拠付き反省・opinion ledger（既存 Autonomy/TruthMaintenance）、Ebbinghaus/べき乗則・検索強度（MemoryBank/認知科学）。
- **再実装・新規設計したもの:** 統一 L0–L6 レコード、adaptively hybrid forgetting、階層的要約と削除世代、内輪ネタ状態機械、構造化反省、キャラ独自嗜好、有界 ODE、独立関係性次元。
- **不採用:** Python サーバ常駐型の Mem0/Letta 本体、グラフ DB/HippoRAG、AGPL の Droy、ライセンス不明の mochi、自動自己書き換え、GPU/LLM 埋め込み必須の検索、公開データの無確認同梱。
- **将来採用の条件:** 実機 A/B で効果・負荷・安全が確認されること、ライセンス・NOTICE を法務確認すること、削除・同意・オフライン・予算の既存契約を壊さないこと。

## 4. 既存研究・OSS の再確認先

- `engawa/MEMORY_RESEARCH.md`（mem0 / Graphiti / Letta / RAPTOR / A-MEM / N.E.K.O. 等の固定コミット・読んだ箇所・採否）
- `engawa/OSS_RESEARCH.md`（Miru / Droy / N.E.K.O. / mochi / xiaokeai のライセンスと Android 適合）
- `engawa/THIRD_PARTY_NOTICES.md`（現在の APK 同梱表示）
- 各外部 OSS の最新 `LICENSE`, `NOTICE`, データセット規約（本ラボでは未取得・未同梱）
