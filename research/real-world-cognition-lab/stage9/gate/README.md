# Engawa 自発発話ゲート蒸留 (`feature/spontaneous-speech-policy-distillation`)

DeepSeek API を呼ぶ**前**に、端末内（CPU・数µs・\$0）で以下 3 値を判定する超軽量ポリシーを知識蒸留（Knowledge Distillation）で構築・検証したモジュールです。既存の Android アプリ本体（`engawa/`）は直接変更していません。

> **採用候補評価（2026-12-20 追加）:** 下記の元評価数値は同一生成分布（教師オラクル）に対するもので、独立作者評価では MLP が Accuracy 0.9750 / Macro-F1 0.9682 → **0.8356 / 0.8325** に低下しました。静穏時の誤発話・重要機会見逃しの小幅悪化・無言身体反応の過多/反復も確認済みです。**標準有効化は保留**（既定 LEGACY、SHADOW は開発者設定のみ、DISTILLED は実機/人手評価後）。追加評価・残存不具合・統合契約は [ADOPTION_EVALUATION_REPORT.md](ADOPTION_EVALUATION_REPORT.md)、[INTEGRATION_HANDOFF.md](INTEGRATION_HANDOFF.md)、[SHADOW_EVALUATION_SPEC.md](SHADOW_EVALUATION_SPEC.md)、[REPRODUCE.md](REPRODUCE.md) を参照。

- **`IGNORE` (0)**: 静観（低注目・重複証拠・クールダウン）
- **`SILENT_EMBODIED` (1)**: 無言の身体反応（API 0回・\$0・`EmbodiedBody` へ直送。緊迫場面・再生会話中・読書集中・予算枯渇時に「一緒に観ている気配」を維持）
- **`SPEAK` (2)**: 自発発話（伏線回収・予想的中/外れ・訂正・明確な発話窓で DeepSeek へ相談）

## モデル仕様（蒸留結果）
- **構造**: 2層 Gated MLP（`22 → 24 (ReLU) → 3`）＋温度校正＋決定論的ハード安全ガード
- **パラメータ数**: **627 float32（約 2.51 KB）**、外部ライブラリ依存ゼロ
- **入力（22特徴量）**:
  - Stage 8 知覚（5）: `visual_event_score`, `scene_transition`, `audio_cue_conf`, `audio_available`（Gated Fusion用）, `media_dialogue`
  - Phase 13 認知（7）: `occ_intensity`, `occ_arousal`, `occ_valence_abs`, `expectation_gap`, `foreshadow_payoff`, `prediction_event`, `truth_correction`
  - 共同鑑賞文脈・ペース（7）: `user_speaking`, `tense_scene`, `activity_video/game/reading`, `recency_norm`, `utterance_load_10m`
  - 安全・予算・身体準備（3）: `embodied_ready`, `evidence_duplicate`, `budget_ok`
- **段階的導入モード**: `LEGACY`（既定）→ `SHADOW`（数値カウンタのみ比較記録、`JudgementV4Gate` 同型）→ `DISTILLED`

## 検証結果（CPU完結）

### 1. ベースライン・アブレーション比較（`eval_report.json`）

| 分割 | 手法 | Macro-F1 | Accuracy | ECE | 無駄API呼出 | 安全違反率 |
|---|---|---:|---:|---:|---:|---:|
| `test_clean` (2,000) | Legacy `CompanionPolicy.gate` | 0.4482 | 0.4895 | — | 774 | 18.37% |
| `test_clean` (2,000) | Distilled Linear (69p) | 0.4991 | 0.6870 | 0.1528 | 9 | 2.09% |
| `test_clean` (2,000) | **Distilled MLP + Guard (627p)** | **0.9682** | **0.9750** | **0.0544** | **14 (-98.2%)** | **0.00%** |
| `test_audio_dropout` (100%音響欠落) | Legacy `CompanionPolicy.gate` | 0.4739 | 0.5255 | — | 737 | 18.37% |
| `test_audio_dropout` (100%音響欠落) | **Distilled MLP + Guard (627p)** | **0.9693** | **0.9750** | **0.0525** | **14** | **0.00%** |
| `test_adversarial_edge` (600) | Legacy `CompanionPolicy.gate` | 0.2667 | 0.3333 | — | 300 | 33.33% |
| `test_adversarial_edge` (600) | **Distilled MLP + Guard (627p)** | **1.0000** | **1.0000** | **0.0019** | **0** | **0.00%** |

### 2. センサーノイズ耐性（`noise_stress_report.json`）
上流特徴（視覚・音響・OCC・緊迫度）へガウスノイズを重畳：
- `σ=0.05`: Macro-F1 **0.9538** / Acc 0.9600 / UnsafeSpeak **0.00%**
- `σ=0.10`: Macro-F1 **0.9157** / Acc 0.9190 / UnsafeSpeak **0.00%**
- `σ=0.15`: Macro-F1 **0.8787** / Acc 0.8835 / UnsafeSpeak **0.00%**

### 3. Android 移植 Java 層・一致検証・24時間仮想ベンチマーク（JDK 17）
- **Python ↔ Java 数値一致**: 32/32 ラベル完全一致、`max |p_java - p_py| = 0.0000036`
- **24時間仮想セッション（17,280イベント / 5秒間隔）**:
  - 推論レイテンシ: **p50 = 1.40 µs / p95 = 4.70 µs / p99 = 11.70 µs**
  - API呼出削減: Legacy 12,178回 → Distilled **2,051回（83.2%削減）**
  - 無言身体反応への振替: **12,801回**（`ATTENTIVE_TENSE`, `NOD_LISTENING`, `QUIET_EMPATHY`, `SURPRISE_GLANCE` 等のヒント付与）
  - 安全違反: **0 / 17,280**

## 限界と次のステップ（明記）
- 本蒸留の教師は、`CompanionPolicy`・Phase 12/13・Stage 8 仕様から構成した**ドメイン教師オラクル（合成セッション）**であり、実機（Motorola edge 40）の人手評価済み共同鑑賞ログでの再蒸留は未実施です。
- 製品導入時はまず `Mode.SHADOW`（既定 OFF・比較ログのみ）で実セッションデータを収集し、人手フィードバックを教師へ加えて再蒸留（CPU数秒）する運用を推奨します。

### 4. DeepSeek 委譲ブリッジ (`DeepSeekContextBridge.java`)
- `IGNORE` / `SILENT_EMBODIED` 時は API ペイロードを生成せず、0ms・\$0 で `EmbodiedHint` を返却。
- `SPEAK` 通過時のみ、**prefix cache 維持用の不変システムプロンプト**＋**PII 除去（カード番号・電話番号・OTP・メール）済みの極小 canonical JSON**（FAST: 約130字 / DELIBERATE: 約224字）を生成し、`FAST`（20s / 64 tokens）と `DELIBERATE`（40s / 120 tokens）を自動振分。
- 外部の DeepSeek に開発タスクを委譲するコピー用プロンプト集は [DEEPSEEK_TASK_PROMPTS.md](DEEPSEEK_TASK_PROMPTS.md) に格納。

## 再現手順
```bash
# 1. 蒸留学習・評価・Java重み書き出し（CPU数秒）
python spontaneous-speech-gate/distill.py

# 2. センサーノイズ耐性評価
python spontaneous-speech-gate/stress_eval.py

# 3. Android移植Java層のコンパイル・一致テスト・24時間ベンチマーク・DeepSeekブリッジテスト
javac -encoding UTF-8 -d spontaneous-speech-gate/android/.build spontaneous-speech-gate/android/*.java
java -Dfile.encoding=UTF-8 -cp spontaneous-speech-gate/android/.build dev.engawa.policy.DeepSeekContextBridgeTest
java -Dfile.encoding=UTF-8 -cp spontaneous-speech-gate/android/.build dev.engawa.policy.SpontaneousSpeechGateTest spontaneous-speech-gate/java_parity_vectors.json
```

## 追加評価（2026-12-20・採用候補）

すべて CPU・オフライン・合成データ（有料 API 0 回・$0、GPU なし）。実機・人間評価は未実施です。

- **独立作者評価 2,500 行**（未知場面/感情競合/長時間静穏/伏線回収/ゲーム逆転勝利、`evaluation/independent_eval.csv`）: MLP+Guard Accuracy 0.8356 / Macro-F1 0.8325（同一生成分布 0.9750 / 0.9682 から −13.9pt / −13.6pt）。生成規則・ラベル共有による過大推定を `evaluation/leakage_audit.json` に記録。
- **ベースライン比較:** 独立評価 Macro-F1 は Oracle 0.8729、**MLP 0.8325**、CART 0.8338、ルールリスト 0.6651、Legacy 0.4888、線形 0.5246。MLP は重要機会見逃し 0%（CART 10.95%）・ECE 0.0912 だが、CART に独立 Macro-F1 でわずかに劣る。
- **無言身体反応:** 生 SILENT は 40.1%（5 秒間隔換算 48.1 回/10 分）、同一ヒント 30 秒以内 94.5%。提示前フィルタ（20 秒/60 秒）で 6.82 回/10 分まで削減するシミュレーションを記録。ヒント整合率 91.6% だが読書/会話場面で偏りあり。
- **重要機会喪失:** 独立評価の重要 420 件で MLP 見逃し 0%（Legacy も 0% だが発話量 1,278→607 で −52.5%）。`test_clean` では 3.86% vs Legacy 2.32% で **1.54pt 悪化**（隠さず記録）。
- **API 費用推定:** ゲート対象は 24h 仮想で 12,178→2,051 回（−83.2%）。ゲート分推定削減 $1.47〜$1.63/peak（24h、仮定単価）。**非ゲート呼び出し（ユーザー会話等）は 0% 削減**、実請求は未検証。
- **統合・SHADOW:** `INTEGRATION_HANDOFF.md`（Mode.LEGACY 既定 / SHADOW / DISTILLED、22 特徴マッピング、停止/スレッド/競合ファイル）、`SHADOW_EVALUATION_SPEC.md`（最小化スキーマ、生画面/音声なし、`evaluation/shadow_event_schema.json`・検証器）。詳細は `ADOPTION_EVALUATION_REPORT.md`、再現は `REPRODUCE.md`。
