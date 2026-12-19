# DeepSeek 委譲用・作業指示プロンプト集

別セッションの DeepSeek（コーディング／設計担当）へ、そのままコピー＆ペーストして任せられる実行指示プロンプトです。各プロンプトは**既存ブランチの正確なハッシュ・監査ID・禁止事項・検証コマンド**を含めています。

---

## プロンプト A（最優先・S）：独立監査 プライバシー High 3件（PS-01 / PS-02 / PS-03）の修正

```markdown
# タスク：Engawa 独立監査 プライバシー High 3件（PS-01 / PS-02 / PS-03）の修正と回帰テスト

リポジトリ: https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-

## 参照する既存成果（変更しないこと）
- 独立監査ブランチ: `research/continuous-independent-audit` (`505e3eb`)
  - `research/continuous-independent-audit/PRIVACY_AUDIT.md`
  - `research/continuous-independent-audit/FAILURE_CASES.json`
  - `research/continuous-independent-audit/probes/AuditPrivacyProbeTest.java`
- ベースとする製品ブランチ: `feature/phase12-personal-companion` (`b7cb0f6`, tag `phase12-embodied-eval-20261219`)

## 新規作業ブランチ
`fix/privacy-audit-high3`（`b7cb0f6` から分岐、`main` および監査ブランチは変更禁止）

## 修正対象（High 3件を必ず完治させること）
1. **PS-01（キーワード依存の PII フィルタ不足）**
   - クレジットカード番号（13〜19桁・ハイフン/スペース区切り含む・Luhn 検証併用可）、電話番号（携帯/固定/国際番号）、OTP/認証コード（4〜8桁）、メールアドレス、トークン/鍵形式を正規表現＋文脈で検出し、保存・プロンプト組立の双方でマスクすること。
2. **PS-02（非同期エピソード削除のプロセス終了時ロスト＋起動時整合なし）**
   - 削除要求を受けたら即座に永続的な削除世代（`clearEpoch` / tombstone）を同期書き込みし、非同期削除がプロセス強制終了で中断されても、次回起動時の整合処理で確実に未削除分を掃き出すこと。
3. **PS-03（古い `saveNarrative` による全削除後の記憶復活）**
   - 全削除前の `clearEpoch` を持つ遅延 `saveNarrative` / デバウンス保存処理が、削除完了後に実行されても絶対に書き込みを棄却する世代ガードを入れること。

## 制約
- CPU・JVM テストのみで完結すること（有料 API 0回・GPU 不使用）。
- 通常ユーザー向け設定項目を増やさないこと。
- 既存 JVM テスト（553テスト）を1件も壊さないこと。

## 完了条件（すべて満たしてから報告）
1. PS-01 / PS-02 / PS-03 を再現する単体・回帰テストを追加し、修正前失敗→修正後全通過を確認すること。
2. 既存 JVM 全テスト＋lint（0 errors）の実行結果を添付すること。
3. 修正ファイル一覧、設計判断、残る Medium/Low（PS-04〜08）の整理を簡潔にまとめること。
```

---

## プロンプト B（優先度 S）：Phase 12 embodied × Phase 13 cognitive 合流 ＋ 自発発話ゲート `SHADOW` 接続

```markdown
# タスク：Phase 12 embodied × Phase 13 cognitive の合流と SpontaneousSpeechGate（SHADOW 既定）接続

リポジトリ: https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-

## 統合対象ブランチ
1. `feature/phase12-personal-companion` (`b7cb0f6`, tag `phase12-embodied-eval-20261219`)
   - `EmbodiedBody` / `BodyEvidenceGate` / 30分トライアル通過済み
2. `feature/phase13-cognitive-companion` (`7058105`)
   - `NarrativeUnderstanding` / `OccAppraisal` / `TruthMaintenanceLayer` / 可逆適応
3. `feature/spontaneous-speech-policy-distillation`
   - `spontaneous-speech-gate/android/SpontaneousSpeechGate.java`（627パラメータ蒸留ゲート）
   - `spontaneous-speech-gate/android/DeepSeekContextBridge.java`（prefix cache 維持＋PII 除去＋FAST/DELIBERATE 振分）

## 新規作業ブランチ
`integration/phase13-embodied-speech-gate`（`main` は変更禁止）

## 実施内容
1. `b7cb0f6` と `7058105` を競合なく統合し、Phase 12 の 553 JVM テスト＋Phase 13 の認知テストをすべて通過させる。
2. `CompanionPolicy.gate` の直前に `SpontaneousSpeechGate` を **`Mode.LEGACY`（既定） / `Mode.SHADOW`（開発者設定のみ）** で接続する。
   - `SHADOW` では既存挙動を一切変えず、`shadowCalls` / `shadowAgree` / `shadowAvoidedApi` の数値カウンタのみ記録する。
   - `SILENT_EMBODIED` 判定時の `EmbodiedHint`（`ATTENTIVE_TENSE`, `NOD_LISTENING`, `QUIET_EMPATHY`, `SURPRISE_GLANCE`）を `EmbodiedBody` の無言反応へマップする設計・テストを書く。
3. `DeepSeekContextBridge` の canonical JSON 形式と `Ai.java` の `deepseek-flash` prefix cache 契約との整合性を検証する。

## 制約
- 新フラグはすべて既定 OFF（`LEGACY`）。実機・人手評価前に標準有効化しないこと。
- 有料 API 呼出 0 回・CPU のみで検証すること。

## 完了条件
- 統合後の全 JVM テスト成功・lint 0 errors。
- `SHADOW` モードで既存挙動が 100% 不変であることの回帰テスト通過。
- コンフリクト解消箇所と次の実機 A/B テスト手順のサマリー。
```

---

## プロンプト C（優先度 S）：Stage 8 知覚成果の「選抜・不採用トリアージ」と Android 受け入れ仕様

```markdown
# タスク：Stage 8 成果の選抜（採用・保留・不採用）と Android 統合仕様書の作成

リポジトリ: https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-

## 参照する既存成果（変更しないこと）
- `research/active-perception-stage8` (`20198ca`)
  - `research/real-world-cognition-lab/stage8/FINAL_REPORT.md`
  - `research/real-world-cognition-lab/stage8/MODEL_COMPARISON.csv`
  - `research/real-world-cognition-lab/stage8/ABLATION_RESULTS.csv`
  - `research/real-world-cognition-lab/stage8/FAILURE_ANALYSIS.md`

## 目的
33モデルすべてを載せるのではなく、**実測値に基づいて Android（Motorola edge 40 想定）に載せるモデルだけを厳選**し、既存 Google 系認識との重複を排除する採用マトリクスと接続仕様を作成する。

## 必ず含める判断軸
1. **採用候補**:
   - 視覚イベント検知: `S8-CNN`（79.6k params, macro recall .9889）
   - 映画・長編シーン遷移: `HGB8`（scene proxy F1 .7108）との役割分担
   - ASR: `SenseVoiceSmall`（ja CER .1066 / en WER .1291 / zh CER .1069）と環境音経路の分離
   - 融合: 音響欠落時に崩壊しない **Gated Fusion**
2. **明確に不採用・保留とすべきもの**:
   - 目標未達の `Conformer-lite` による弱い音響手がかりからの内心断定
   - `S8-CNN` に劣る `v2 蒸留 TCN`
   - 零ショット転移に失敗したゲーム UI proxy 用 `HGB8`
3. **既存 Google 系認識機能との差分・重複排除**:
   - 端末負荷・メモリ（PSS）・発熱予算（`RuntimeBudget`）内に収める配置案。
4. **`SpontaneousSpeechGate`（22特徴量）への入力マッピング**:
   - 各採用モデル出力 → `visual_event_score`, `scene_transition`, `audio_cue_conf`, `audio_available`, `media_dialogue` の変換契約。

## 制約
- 新規 GPU 学習は行わないこと。
- 代理評価・シミュレーション結果と実機未検証項目を明確に区別して記載すること。
```
