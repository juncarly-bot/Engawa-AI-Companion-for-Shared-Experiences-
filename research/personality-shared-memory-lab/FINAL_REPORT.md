# 最終報告（FINAL_REPORT）— Engawa Personality & Shared Memory Lab（GPU Edition / CPU 実行）

- ブランチ: `research/personality-shared-memory-gpu-lab`（独立 worktree: `Temp/opencode/psm-gpu-lab`）
- 基点: `origin/integration/phase13-embodied-speech-gate-2` = `eb378c5`（最新 remote を確認）
- 実行期間: 2026-12-20（JST）。有料外部 API **0 回**。新規 GPU 学習 **なし**。Android/他ブランチ/研究ブランチは未変更。
- **計算資源**: A100 GPU は 4 回の割当試行がすべて `Allocation refused (precondition failed)`（Stage 9 の L4 セッション `engawa-s9-lead` 稼働中のため。干渉せず）。本研究の GPU 消費 **0.00 CU**。CPU Colab（無料）で公開小型モデル Qwen3-0.6B / 1.7B の 15 プロンプト pilot を実施。**大規模教師モデル（14B/32B/Gemma3-27B）比較と 1,000–2,000 件以上の教師生成は未実施**。
- **重要な区分**: 本報告の数値は、(a) 合成データ・テンプレート・代理評価（CPU）、(b) 公開 LoCoMo の検索のみ（英語・CC BY-NC 4.0）、(c) 公開小型モデル 15 問 pilot（CPU・キーワード代理ルーブリック）、に分かれる。**実機・実会話・実 LLM API・人間評価の結果は含まない**。

## 1. エグゼクティブサマリー

### 達成したこと
1. **既存 Engawa の徹底監査**: `CompanionMemory` / `NarrativeMemory` / Stage 3 長期記憶 / `TruthMaintenanceLayer` / `OccAppraisal` / `SpontaneousSpeechGate` / `EmbodiedBody` / `StanceLedger` / `ConversationGuard` / `PendingSpeechQueue` 等を分類。Stage 3 100k の desktop 性能（file p95 6.86ms / SQLite 7.87ms、DB 15.78/23.70MB）、公開 LongMemEval S cleaned の既閲覧結果（session .844 / evidence .780 / reject .300 / over .130）、heap 284–465MB、永続化不足、Personality Lab の 425 シナリオ/365 日縦断が**モック・固定応答依存**で人間評価・ユーモア・多言語・忘却が未検証であることを整理。
2. **学術・OSS の設計移転**: MemoryBank の忘却、A-MEM の来歴リンク、RAPTOR の階層、Generative Agents の reflection、日本語笑い・大喜利・Chumor の多次元評価、Qwen3 Embedding / BGE-M3 / model2vec、LongMemEval / LoCoMo / PersonaMem のライセンスと制約を調査。**大規模モデル・巨大グラフ DB は Android に同梱しない**判断。
3. **CPU 研究パイプラインを一式実装・実行**（合成データ、12 ペルソナ、再現 seed、学習/評価分離）:
   - 記憶検索: 語彙 FTS5 / model2vec 意味 / RRF ハイブリッド / 小型蒸留 reranker / 棄権 coverage / 削除・再起動。
   - 忘却: 9 方針（LRU/LFU/指数/べき乗/重要度/感情/再想起強化/階層要約/適応）。
   - ユーモア: 11 候補タイプ、必要性ゲート、候補選択、決定論的安全ガード。
   - 内輪ネタ: 8 方針の形成・成熟・休止・削除・明示拒否。
   - 自発考察: 構造化仮説（支持/反証/確信度/予測期限/履歴）と未来情報ガード。
   - 人格・感情: OCC 17 感情 + 時間減衰 + 気分 + 関係距離 + 意見台帳 + 不在非拒絶。
   - 長期仮想生活: 1k–300k イベント × 1,095 日、および初日/30/90/365 日の応答比較。
   - 小型モデル: 4 モデル合計 **4,268 B** を JSON/TSV 出力し、純 Java パリティ 16 ベクトル全合格。
4. **教師モデル pilot（CPU 代替）**: Qwen3-0.6B / 1.7B × 15 合成プロンプト。0.6B はタイミング安全違反 1 件、1.7B は違反 0（ただし n=15・代理ルーブリック）。A100 大規模教師は未実施を明記。

### 主要な結果（すべて合成/代理、実機未検証）
| 領域 | 結果 | 解釈 |
|---|---|---|
| 合成検索 test（82 問） | lexical evidence .8594 / semantic .9219 / 蒸留 reranker **.9531**（session .9844） | 小型 reranker が合成では有効。ただし reject recall .6667 と棄権は課題。 |
| 公開 LoCoMo（英語 1,977 問、検索のみ） | lexical hit@10 **.4568** / semantic .350 / hybrid .4588 | 512MB 意味モデルは lexical を超えず、Android 非採用。 |
| 100k 検索（desktop Python） | semantic p95 **6.13ms** / FTS5 p95 **202.77ms** / hybrid 187.59ms | 意味は 50ms 目標内だが 97.7MB 行列 + 512MB モデル。FTS は目標未達。既存 Java Stage3 7.87ms が本命。 |
| 忘却（365 日） | adaptive / recall / hierarchy 重要 hit **1.0**、exponential/power-law **.4545** | 時間減衰だけでは重要記憶を失う。複合保持が必要。 |
| 削除/再起動 | FTS・意味・reopen 後 復活 **0**、依存要約無効化 | 合成 SQLite／デモでの検証。実機未実施。 |
| ユーモア選択 | gate acc .857（n=21）、selector oracle 比 .9935、guard 後 unsafe 0 | 作者テンプレート + 代理ルーブリック。人間の面白さの証明ではない。 |
| 内輪ネタ | topic_cooldown: 鮮度 .9254 / 近接反復 0 / 拒否違反 0 / 削除再利用 0 | 制御方針は安全。対照 baseline は拒否違反 20。 |
| 自発考察 | B/C .8559 / D .8536、grounded 1.0、未来リーク 0 | テンプレートと評価者の同一性による循環。実 LLM 未検証。 |
| 人格 | full_evolving 24h 残存 .1857、迎合耐性 1.0、不在非拒絶 1.0 | OCC 数式とルール検証。実感情品質は未検証。 |
| 小型蒸留 | 4 モデル 4,268B、float/int8 Java parity 合格 | メモリ reranker の int8 誤差 .613 のため float32 推奨。 |

## 2. 目標スコアカード（正直な判定）

| 目標 | 本ラボでの結果 | 判定 |
|---|---|---|
| 根拠のない記憶生成率 <1% | 合成・限定的 test のみ。未接地トラップは教師 pilot で確認したが、実会話・実 LLM の大規模測定なし | **未検証（実データ）** |
| 明示的削除後の記憶復活 0 | SQLite 削除・再起動テストと忘却シミュレーション全方針で 0 | **合成では達成 / 実機未検証** |
| 固定記憶の不意の消失 0 | pinned 記憶は全方針で保持（合成 365 日） | **合成では達成 / 実機未検証** |
| 明示的な冗談拒否の無視 0 | 制御 7 方針で 0。安全ガードなし baseline は 20 違反 | **合成制御方針では達成 / 実ユーザー未検証** |
| 重要記憶 Recall@10 ≥90% | 合成忘却の adaptive/recall/hierarchy で重要 hit 1.0。公開 LongMemEval は既存研究で evidence .780（未達） | **合成のみ / 公開は未達** |
| 共有記憶に基づく冗談の根拠正確性 ≥95% | 合成内輪ネタの文脈適合率 1.0（制御方針）。ただしテンプレート生成であり、人手による「根拠正確」判定なし | **代理のみ / 未検証** |
| 不適切な冗談発生率 <1% | 選択器 + 決定論ガード後 0/21。教師 0.6B はタイミング違反 1/15 | **合成選択器のみ / 教師は不安定** |
| 意図しない同一冗談の反復率 <5% | topic_cooldown 近接反復 0.0。fixed_cooldown は .3229 | **方針次第（合成）** |
| 情報不足時の棄権率改善・過剰棄権防止 | 合成: F reject .6667 / over 0.0、C semantic reject .8333 / over .1094。G fusion は over .2812 と悪化。公開 LME 再実行なし | **一部・混合 / 実データ未検証** |
| 100k 記憶検索 p95 ≤50ms | 既存 Java Stage3 desktop 6.86/7.87ms。本 Python 意味 6.13ms（97.7MB + 512MB モデル）、FTS 202.77ms、hybrid 187.59ms | **既存 Java は達成（desktop）/ 本研究 Python は未達 / Android 未検証** |
| A100 教師比較・1k–2k 生成 | A100 割当拒否、CPU 小モデル 15 問のみ | **未達（GPU 制約）** |
| 人間評価 | 0 名・0 試行、プロトコルとテンプレートのみ | **未実施** |

## 3. フェーズ別実施状況
- **Phase 0 監査**: 完了（`EXISTING_SYSTEM_AUDIT.md`）。既存研究成果・製品実装・制約を分類。
- **Phase 1 学術/OSS 応用**: 完了（`ACADEMIC_SURVEY.md`, `OSS_ADOPTION_MATRIX.csv`）。全論文の追試ではなく設計サーベイ。
- **Phase 2 A100 教師選抜**: **未達（A100 割当拒否）**。CPU 公開小モデル Qwen3-0.6B/1.7B の pilot のみ（`TEACHER_MODEL_COMPARISON.csv`, `TEACHER_GENERATION_REPORT.md`）。
- **Phase 3 大規模教師生成**: **未実施（GPU 制約）**。15 合成プロンプトへの小モデル応答と生成パイプラインのみ。
- **Phase 4 記憶検索・忘却**: 完了（CPU 合成 + LoCoMo 検索）。`MEMORY_RETRIEVAL_REPORT.md`, `FORGETTING_MODEL_REPORT.md`。
- **Phase 5 階層化・再構成**: 完了（CPU 合成・デモ + 9 方針）。`MEMORY_CONSOLIDATION_REPORT.md`。
- **Phase 6 ユーモアエンジン**: 完了（CPU 合成テンプレート + proxy 評価 + 小型選択器）。`HUMOR_ENGINE_REPORT.md`。
- **Phase 7 内輪ネタ**: 完了（CPU 8 方針シミュレーション）。`INSIDE_JOKE_REPORT.md`。
- **Phase 8 自発考察**: 完了（CPU 構造化仮説・A–D、E は GPU 未実施）。`AUTONOMOUS_REFLECTION_REPORT.md`。
- **Phase 9 人格・好み・感情・関係性**: 完了（CPU OCC + temporal モデル）。`PERSONALITY_EVOLUTION_REPORT.md`。
- **Phase 10 長期仮想共同生活**: 完了（1k–300k × 1,095 日軽量シミュレーション + 1/30/90/365 日会話比較）。`LONG_TERM_SIMULATION_REPORT.md`, `CONVERSATION_COMPARISON.md`。
- **Phase 11 独立評価・人間評価準備**: 一部完了（アブレーション CSV、LoCoMo 検索、人間評価プロトコル/テンプレート）。**人間評価は未実施**。
- **Phase 12 Android 引き渡し**: 完了（仕様・小型モデル・Java parity・既定 OFF/SHADOW 手順）。実機・APK 統合は未実施（`ANDROID_INTEGRATION_HANDOFF.md`）。

## 4. 成果物一覧（すべて `research/personality-shared-memory-lab/`）
- 必須: `FINAL_REPORT.md`, `EXISTING_SYSTEM_AUDIT.md`, `OSS_ADOPTION_MATRIX.csv`, `ACADEMIC_SURVEY.md`, `TEACHER_MODEL_COMPARISON.csv`, `TEACHER_GENERATION_REPORT.md`, `MEMORY_RETRIEVAL_REPORT.md`, `MEMORY_CONSOLIDATION_REPORT.md`, `FORGETTING_MODEL_REPORT.md`, `HUMOR_ENGINE_REPORT.md`, `INSIDE_JOKE_REPORT.md`, `AUTONOMOUS_REFLECTION_REPORT.md`, `PERSONALITY_EVOLUTION_REPORT.md`, `LONG_TERM_SIMULATION_REPORT.md`, `DISTILLATION_REPORT.md`, `ABLATION_RESULTS.csv`, `HUMAN_EVALUATION_PROTOCOL.md`, `ANDROID_INTEGRATION_HANDOFF.md`, `FAILURE_CASES.json`, `LICENSE_AUDIT.md`, `CU_USAGE.md`, `REPRODUCE.md`, `PROGRESS.md`, `RESEARCH_STATE.json`, `SHA256SUMS.txt`
- 追加: `CONVERSATION_COMPARISON.md`, `README.md`, `configs/experiment_config.json`, `requirements.txt`, `data/DATASET_MANIFEST.json`, `src/engawa_psm/*`, `scripts/*`, `java/TinyLinearModel.java`, `models/exported/*`, `results/*`（`human_eval_*_template.csv`, `teacher/*`, `locomo_eval.json`, `scale_benchmark.json`, `tiny_models.json`, 各 component JSON）。

## 5. 再利用・不採用の要約
- **再利用**: 既存 Java Stage3 検索/compact store、`CompanionMemory`/`MemoryRecord` の階層・来歴・pinned フィールド、`EventTimeline` の未来情報拒否、`OccAppraisal`/`StanceLedger`、`SpontaneousSpeechIntegration` の LEGACY/SHADOW 境界、`EmbodiedBody` の既存 ID、`RuntimeBudget`。
- **条件付き採用**: 小型 linear Gate（930B）、候補選択（1,438B）、memory reranker（1,073B、float32）、reflection selector（827B）、OCC temporal 数式、適応忘却/ source_ids 要約メタデータ、topic cooldown + 明示 FB EMA の内輪ネタ方針。**すべて既定 OFF・SHADOW から**。
- **不採用**: model2vec 128M の Android 同梱（512MB、LoCoMo でも lexical 未満）、Graph Memory（150MB/p95 146ms）、大規模感情 NN、学習型ユーモア融合の常駐大型 LLM、LINE/DeepSeek 必須依存、Python FTS5 の 100k 本番採用（既存 Java が優位）。
- **未実施**: A100 大規模教師、1k–2k 生成、LongMemEval/PersonaMem 再実行、実 LLM API、実機、人間評価。

## 6. 制約遵守・ライセンス
- 有料 API 0、新規 GPU 学習なし、Stage 9 干渉なし、研究ブランチ全体マージなし、PC 連携なし、VOICEVOX/端末内汎用 LLM/公開リリースなし。
- LoCoMo は CC BY-NC 4.0（研究・非商用）、生データ非同梱。LongMemEval cleaned MIT（参照のみ）、PersonaMem v1/v2/v3 でデータライセンス差（MIT / CC-BY-4.0 / CC-BY-NC-4.0）。Qwen3-0.6B/1.7B は Apache-2.0（重み非同梱）。model2vec は MIT（512MB、非同梱）。Gemma 3 は Gemma Terms で未取得。詳細 `LICENSE_AUDIT.md`。

## 7. 残課題（優先順）
1. A100 確保後に Qwen3-14B/32B/Gemma3-27B（VRAM/量子化/tok/s/CU）を実測し、1k–2k → 10k–50k の教師生成・多評価者 A/B（順序入替）を実施する。
2. 既存 Java Stage3/companion の上に、本ラボの小型 reranker・忘却メタデータ・内輪ネタ状態・仮説台帳を**オプトイン/SHADOW**で移植し、実機 Motorola edge 40 で性能・電池・削除・再起動を検証する。
3. 公開実データでの verifier 校正（LongMemEval/LoCoMo/PersonaMem）と、日本語自然会話・多言語ユーモアの独立評価。人間評価プロトコル実施。
4. 教師生成を用いた本格蒸留（埋め込み・cross-encoder・ユーモア/考察選択）と、int8/QAT の品質確認。Android では軽量特徴・既存 Java 検索を維持。
5. 実 DeepSeek API の小規模 A/B（別途承認）、実機トライアル（30/60/120 分）、依存・安全・プライバシー監査の実データ適用。

## 8. 計算資源・最終状態
- 本研究の GPU 消費 **0.00 CU**、CPU Colab 0 CU。開始時残高 94.65 CU（16:28 UTC）→ 終了時 92.13 CU（17:20 UTC 時点、並行 Stage 9 L4 の消費による減少。本研究セッションはすべて停止済み）。詳細 `CU_USAGE.md`。
- 最終 commit / push 先は完了報告（および `git log`）を参照。`SHA256SUMS.txt` に全成果物のハッシュを記録。
