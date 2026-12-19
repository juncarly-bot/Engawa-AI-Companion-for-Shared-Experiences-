# Engawa 自発発話ゲート蒸留 (`feature/spontaneous-speech-policy-distillation`)

DeepSeek API を呼ぶ**前**に、端末内（CPU・数µs・\$0）で以下 3 値を判定する超軽量ポリシーを知識蒸留（Knowledge Distillation）で構築・検証したモジュールです。既存の Android アプリ本体（`engawa/`）は直接変更していません。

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
