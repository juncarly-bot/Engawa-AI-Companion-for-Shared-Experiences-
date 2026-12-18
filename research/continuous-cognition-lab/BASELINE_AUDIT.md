# BASELINE_AUDIT — Phase 0 既存実装・研究成果の監査

- 監査日: 2026-12-18
- 対象リポジトリ: `kizoku777/Engawa-AI-Companion-for-Shared-Experiences-`
- 監査基準コミット:
  - `main` / `origin`: `448f3206e183d63a41083f78dbed1eba52a466ec` (2026-12-18)
  - `feature/perception-integration`: `3887832f0f52fe058cc6e45840c77152f94f34a7` (2026-12-18, Phase 7 soak 結果記録済み) — 研究ブランチの起点
  - `research/perception-lab`: `3058970f3a764b2241fa2d54d23fd1db3a3c220d` (2026-12-17) — `feature/perception-integration` に含まれる
  - `research/autonomous-engine`: `c312ee42806d412f05c0827b656fb08cf7183aff` (2026-12-16)
  - `feature/phase8-memory`: `7b798e65a63a8f1c2942298c9e5ec1631e7b8231` (2026-12-16)
- 作業方法: 既存クローンとは別に `git worktree add -b research/continuous-cognition-lab <worktree> origin/feature/perception-integration` を作成。Android本体・既存ブランチは未変更。
- 認証: `gh auth status` は `kizoku777` で認証済み。`AGENTS.md` / `CLAUDE.md` はリポジトリ内に存在しなかった。

## 1. 環境
| 項目 | 実測値 |
|---|---|
| Colab CLI | `0.8.1`（WSL2 Ubuntu `/home/sou/.local/bin/colab --auth adc`） |
| Colabコマンド | `usage / sessions / new / exec / upload / download / stop / ls / install / run` 等（`--version` は無く `version` サブコマンド） |
| GPU | `colab new --gpu L4/T4/G4/H100/A100`。A100は大型教師・蒸留時のみ、H100は不使用 |
| ローカルCPU | Windows 11, Python 3.15.2 (venv), Java 17。ローカルGPUなし（`nvidia-smi` 不在） |
| ローカルPython | 評価用venvに numpy 2.5.5 / scipy 1.18.1 / scikit-learn 1.10.0 / torch 2.16.0+cpu / transformers 5.27.1 / sentence-transformers 6.3.0 を導入 |
| 開始時CU | 128.56 CU（2026-12-18 確認）。上限100 CU、予備最低28 CU |

## 2. 実装済み機能（ソースコードで確認）
`engawa/app/src/main/java/dev/muse/plus/` を確認。以下のクラスが存在する。
- 知覚・音響: `PerceptionRules`, `PerceptionPacket`, `AdaptiveTurbo`, `SileroVad`, `SileroVadGate`, `YamNet`, `AcousticEvents`, `PhraseBuffer`, `AudioFanout`, `AudioBacklog`, `PlaybackGate`, `PlaybackService`, `PlaybackWords`, `VisualStats`, `ScreenAccess`, `AutonomyPerception`, `PerceptionFeed`, `PerceptionIntegration`.
- 自律人格 v3: `AutonomyEngine`, `AutonomyHost`, `AutonomyBridge`, `AutonomyMemory`, `AutonomyEmotion`, `AutonomyOpinion`, `AutonomyInterest`, `AutonomyTopicBuffer`, `AutonomyTopics`, `AutonomyConversation`, `AutonomyPersona`, `AutonomyThought`, `AutonomyConfig`, `AutonomyTypes`, `AutonomyActions`, `AutonomyEmbedder`, `AutonomyText`, `AutonomyState`, `Cognition`, `CompanionPolicy`, `DecisionTrace`, `BodyMotion`, `Rules`, `CallBudget`, `CloudConsent`.
- 記憶: `NarrativeMemory` (42.5 KB), `StoryGraph` (31.9 KB), `NarrativeRecall` (11.4 KB), `MemoryIndex` (5.8 KB), `MemoryRank` (2.2 KB), `NarrativeLink` (7.5 KB), `Predictions` (25.8 KB), `PredictionJudge` (31.6 KB), `Store`, `Diary`, `DiaryPort`, `Bond`, `LifeEngine`.
- テスト: JVM単体テスト 344件（`feature/perception-integration` の `PHASE7_VERIFICATION_REPORT.md` 実測）。Android 15エミュレーター 44 passed / 0 failed / 2 skipped（同レポート）。**今回、Android実機・エミュレーター再実行は未実施**。

### 記憶検索の実装詳細（Pythonミラー元）
- `Rules.tokens`: NFKC正規化・小文字化後、非英数字で分割し長さ2以上。CJKを含む語は文字bigramも追加。
- `Rules.relevance(query, body)`: 共有トークン数（上限12）。
- `MemoryRank.score`: `3*relevance + weight + sharedAppBonus + recency(kind,updated,now) - confidencePenalty(source,confidence)`。
  - `recency` は episode のみ: 1日未満+3、7日未満+2、30日未満+1、それ以外0。
  - `source=="ai"` は `confidencePenalty = clamp(0..5, (100-confidence)/10)`。
  - `NarrativeBench` では `weight = max(1, importance/20)`。
- `MemoryIndex`: Okapi BM25 (k1=1.2, b=0.75)、CJK文字bigram＋Latin語、mem0由来のsigmoid正規化（クエリ語数で中点変化）。
- `NarrativeRecall`: BM25相対正規化 + entity boost 0.5（作品スコープ）+ work一致0.15 + importance/emotion/confidence/approved/recency加点、spoiler cap、closed fact -0.25、digest -0.05。`Options.FULL = (bm25, entities, spoilerCap, hierarchy=false, links=false, recency, dedupe=true, relative=true)`。容量5,000件。
- `StoryGraph.Fact`: `validFrom/invalidAt`（物語上の位置）と `recordedAt/expiredAt`（壁時計）の二重時間軸、`Status`（観測/推測など）、安定関係 vs 変化する関係の扱い、`Op ADD/UPDATE/NONE/INVALIDATE/RETRACT/CONTESTED/REJECTED`。
- `NarrativeMemory` の削除経路: `delete(key)` / `forgetEvent` / `deleteWork` / 全削除。要約 (`Digest`) は元イベントから再構築する設計。

## 3. 既存研究報告書の再確認（数値と分類）
### `research/perception-lab/reports/PERCEPTION_LAB_REPORT.md`（2026-12-17, A100-SXM4-80GB）
- 凍結評価 1,911件（real_film 562, reading_study 80, fleurs 135, esc50_eval 480, ravdess 150, real_mixed_audio 120, simulated_game_aux 384）。作品・話者・俳優・fold・src_file単位で分離。
- 短時間イベント見逃し率 **86.0% → 13.3%**（Adaptive Turbo）。
- 音声のみ Macro-F1 **0.358**、視覚のみ **0.469**、視聴覚 **0.536**、TCN **0.638 ± 0.010**、時系列Cross-Attention **0.655 ± 0.055**（ただし別タスク・別条件の数値であり単純比較しない）。
- 軽量蒸留モデル（Android観測可能特徴のみ）: OOD **0.662 ± 0.028**、ID **0.596 ± 0.123**、別レイアウトID **0.336 ± 0.167**、TFLite Full-INT8 15.6 KB（seed42: ID 0.841 / OOD 0.745、ホストCPU 0.005 ms ※実機速度ではない）。
- 画像教師 **Qwen3-VL-8B-Instruct (Apache-2.0)**: 重要イベント Macro-F1 **0.947**、distractor FP **0.000**、OOD 8-class **0.820** 等。
- Silero VAD v5 (MIT, ~2 MB ONNX): +3 dB BGM下の話者交代ギャップ検出 **1.00 vs 0.20**、非音声ASR幻覚 **46.7% → 6.7%**。`sherpa-onnx` AARに同梱。
- Demucs は BGM重複下で SenseVoice を悪化（0.088→0.106）し不採用。YOLO11はAGPL-3.0で不採用。SigLIP2-baseはDINOv2/Qwen3-VLに劣り不採用。SenseVoice感情タグは OOD Macro-F1 0.078 で事実扱い禁止。
- **重要な注意**: これらは元報告書の記載であり、今回の研究で再実験した値ではない。今回の研究で再確認したのはコード・レポートの内容のみ。

### その他の既存レポート
- `research/perception-lab/reports/{ANDROID_PERCEPTION_HANDOFF,LICENSE_AUDIT,DATASET_AUDIT,REPRODUCE,MODEL_COMPARISON,PHASE0_AUDIT}.md` を確認。
- `research/perception-lab/reports/DATASET_AUDIT.md`: 生媒体は `/content/perception_lab_cache/` にのみ置きGit未追跡。Gitには `scripts/`, `configs/`, `results/` の一部と `data/FROZEN_MANIFEST.json` が入る。
- **15,000件規模データセット**: 現行リポジトリの全文検索で `15,000` / `15k` に該当する研究データセット記述は見つからなかった。`data/FROZEN_MANIFEST.json` は1,911件の凍結マニフェスト。15kデータセットおよび学習済み重みはアクセス可能な保存先（GitHub）には存在せず、**未取得**として扱う。Google Drive `/content/drive/MyDrive/Engawa_Perception_Lab` は今回の作業環境からは未確認・未アクセス。

### `engawa/MEMORY_RESEARCH.md`（既存の記憶研究）
- 既存フレームワーク（mem0/Graphiti/MemGPT/RAPTOR/A-MEM/Generative Agents/N.E.K.O./AIRI/Miru等）から必要な処理のみJava+SQLiteへ移植。
- `NarrativeBench` は6作品×12話×8場面の人工データ（seed 11）232問。B0（既存 `Rules.relevance` + `MemoryRank`）: recall@4 0.458 → 採用構成: recall@4 0.759、nDCG@4 0.624、MRR 0.578、人物混同0、古い事実が上位0、ネタバレ0、142 µs/検索。
- Android 15エミュレーターのSQLiteはFTS5なし（3.44.3、FTS3/FTS4のみ）。Java索引は5,000件上限＋SQLite LIKE第2段が採用。
- 埋め込み検索は「言い換え10問」の小規模検証のみで未採用（モデル未取得のため）。今回、ruri-v3-30mをローカルCPUで実測し、この未検証部分を追試した。
- **重要**: 既存ベンチはLLM回答精度ではなく検索のみ。実作品の人物抽出・物語生成は未検証との記載あり。

### `engawa/PHASE7_VERIFICATION_REPORT.md`（2026-12-18, feature/perception-integration）
- JVM 344 tests pass、Android 15エミュレーター 44 pass / 2 skip。
- 61分soak: PSS 62,014→62,867 KB、engine 0.81 ms平均、Silero VAD 1.019 ms平均（Android 15 x86_64エミュレーター、**実機ではない**）。
- Silero VAD実測: ローカルエミュレーター平均2.86 ms / CI平均1.42 ms（512サンプル窓）。ASR最大遅延5.5〜5.7秒、30秒120ブロック中 asrDrops=3、YAMNetドロップ0、A/V時間差平均1.4秒・最大3.0秒（3秒周期）。
- `ContinuousSoakTest` は61分実時間、Google Actions x86_64エミュレーター。Motorola edge 40実機は未検証。
- `PlaybackGate` / `CloudConsent` により停止・同意撤回・除外アプリをfail-closedで管理。
- 既存数値は**本番Android実機の性能ではない**。本研究ではストレス条件の参照値としてのみ使用。

## 4. 機能分類（監査時点）
| 分類 | 内容 |
|---|---|
| 実装済み・報告書で検証済み（ただし主にエミュレーター/ホスト） | Autonomy v3 parity 1,676 tick、Silero VAD v5統合、Adaptive Turbo、PerceptionPacket v1・矛盾保留、勝利時泣き声ポリシー、PlaybackGate/CloudConsent、NarrativeMemory/StoryGraph/MemoryRank/MemoryIndex、Predictions/PredictionJudge、SQLite永続化 |
| 実装済みだが本研究で未再評価 | Android実機の上記すべて、DeepSeek API実通信・コスト、表示UI、Astra連携UI、RSS/電池/発熱 |
| 研究済み・Android未採用 | Perception Labの蒸留TFLite（ESC-50 CC-BY-NC由来・単一ゲーム学習のため研究限定）、MobileNetV3埋め込み、multi-frame VLM（frame-bleed問題あり）、話者ダイアライゼーション、軽量物体検出 |
| 未実装・研究対象 | 長期記憶の本格的な意味検索（埋め込み/ハイブリッド）、情報到着時刻と有効期間の分離、忘却・圧縮の実運用、事実/予想の検索レベル分離、未観測範囲の検索時abstention、共通評価基盤（日本語実素材・長時間セッション） |
| 実行不能・未取得 | 15,000件データセット、Drive上の非公開重み・大容量チェックポイント、商用ゲーム実映像、有料APIライブ評価（禁止） |

## 5. 今回の研究で追加する能力（既存との差分）
1. 既存検索 B0 をPythonへ忠実に移植し、日本語実素材（Tears of Steel字幕、FLEURS ja_jp、青空文庫）と統制長時間コーパスで再現可能な評価基盤を構築。
2. 二重時間軸（valid_from/valid_to と recorded_at/now）による状態更新・情報到着漏れの検証。
3. 事実・推測・予想・意見・感情の型分離と、検索意図に基づく混同防止。
4. BM25/埋め込み(ruri-v3-30m)/ハイブリッド/関連グラフ/忘却圧縮の比較とアブレーション。
5. L4 GPU教師（Qwen3-VL-8B / Qwen2-Audio）による映像・音声観測と実測GPUメトリクス、教師ラベルからの軽量蒸留。
6. 削除の派生データ（要約・ベクトル・グラフ）への波及確認、自発的反応タイミングの代理評価。
