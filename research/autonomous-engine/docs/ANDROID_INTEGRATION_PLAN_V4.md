# Engawa Android 統合提案（v2 / v3 / v4 ハイブリッド対応版）

> **原則**: 本設計書は研究ブランチ（`research/autonomous-engine`）内の提案であり、`engawa/app/` および `main` ブランチには一切手を付けていません。Android 本体への統合は、**① 実 DeepSeek API 検証**および **② ブラインド人間評価**での承認後に段階的に着手します。

---

## 1. 推奨する 2 段階 Android アーキテクチャ（現実解）

Phase 3・4 の実測結果に基づき、Android 本体への統合は「**全端末向けの純 Java v3 エンジン（Tier 1）**」と「**高スペック／オフライン希望者向けの任意オンデバイス小モデル拡張（Tier 2）**」に明確に分離することを推奨します。

### Tier 1（推奨・デフォルト）：純 Java 自律人格エンジン v3（M1–M10）＋ DeepSeek API
- **追加ストレージ**: **< 100 KB**（APK サイズ実質増なし）
- **追加 RAM**: **< 1 MB**（記憶・意見・関心・話題バッファ・トークンキャッシュすべて合わせて数百 KB）
- **バッテリー・ゲーム競合**: 極小（GPU/NPU を占有せず、画面観察の合間に数ミリ秒の CPU 計算のみで完結）
- **効果**: 90 日評価で既存 Engawa `calm` 比 総合 `0.7442 → 0.8955`、見逃し率 `0.576 → 0.034〜0.051`、割り込み率 `0.000`、v1 比 API 費用 **−53%〜−61%**。
- **Java 実装難易度**: **低〜中**（既存の `CompanionPolicy.java`, `MiruEmotionDynamics.java`, `Predictions.java`, `MemoryRank.java`, `StoryGraph.java` と高い親和性。外部ネイティブ依存ゼロ）。

#### Tier 1 の主要 Java 追加・改修ポイント（v2/v3 アルゴリズム対応）
1. **M1 強化 (`Cognition.java` / `MiruAttentionSignals.java`)**:
   - 6 ティック新奇性リングバッファ、数値マスク型 ABAB HUD 振動フィルタ、因果 EMA サプライズ、日英プロンプトインジェクション正規表現サニタイザを純 Java で追加。
2. **M2 + M7 (`ThoughtScorer.java` + `TopicBuffer.java`)**:
   - `think_threshold` / `speak_threshold` 分離、未発話思考熟成マップ、ローカル優先 API 抑制ゲート、`avoid:` 直後 90 秒クールダウン、セッション開始時の落ち着き配慮を追加。
3. **M3 (`DriveState.java`)**:
   - 平衡点付き飽和ホメオスタシスと `localHour` 概日リズムを `MiruEmotionDynamics` の上位層として追加（`drivesoid` の CC BY-NC-SA コードは引き続き完全除外）。
4. **M4 (`Opinions.java`)**:
   - ベイズ精度加重根拠台帳・重複減衰・噂耐性（`reliability=0.20`）・不変 `REVISED` 履歴チェーンを `CompanionData` バックアップ対象へ統合。
5. **M5 + M6 + M10 (`Interests.java` + `TopicAssociator.java` + `MemoryRank.java`)**:
   - エビングハウスべき乗定着・`satiation` 飽き抑制、軽量ハッシュ文字 n-gram＋概念クラスタ埋め込み（または任意で ONNX Runtime 量子化 `multilingual-e5-small` 約 120 MB）によるハイブリッド検索・IQR ロバスト正規化・重要度ベース選択的忘却を実装。
6. **M8 + M9 (`ConversationFlow.java` + `AntiRepeatCorpus.java`)**:
   - 6 段階会話アーク、3 日不在再会検知、FG-TTL BM25＋埋め込み重複抑制、勝敗・重要展開ファストパス、実機 53 動作への感情忠実マイクロ表情マッピング。

---

### Tier 2（任意ダウンロード・オプション機能）：オンデバイス小型 LLM ハイブリッド（v4）
- **対象ユーザー**: API 費用をさらに半減（−57%）させたいユーザー、または機内・オフライン環境でも会話継続したいユーザー（RAM 8 GB 以上・空き容量 1.5 GB 以上推奨）。
- **モデル選定の推奨（Phase 4 実測に基づく判断）**:
  - **品質優先（推奨）**: **`Qwen/Qwen3-1.7B`**（Apache-2.0、Q4_K_M 約 **1.1 GB**）。日本語イベント分類 `0.78`・DeepSeek 委譲判断 `0.92`・日本語流暢さ `0.94`・連想ドラフト `1.00`。
  - **省容量・低 RAM 優先（代替）**: **`openbmb/MiniCPM5-1B`**（Apache-2.0、公式 `MiniCPM5-1B-Q4_K_M.gguf` **656 MB**、GQA 2 KV heads で KV キャッシュ極めて軽量）。ただし日本語イベント分類（`0.33`）と委譲判定（`0.38`）が弱いため、**ルーティングとイベント分類は純 Java の M1/M2 に任せ、MiniCPM5-1B はオフライン時の短い相槌・軽連想ドラフト補助に限定する**こと。
- **Android 実装方式**:
  - `llama.cpp` Android NDK/JNI（または LiteRT-LM / MediaPipe LLM Inference API）を動的機能モジュール（Play Feature Delivery / 任意モデルダウンロード）として分離し、ベース APK を肥大化させない。
  - **絶対的ガードレール**: 画面テキストは必ず M1 インジェクション隔離を通過させてからローカル LLM へ渡し、ローカル LLM の出力は M4/M7/M9 の検証ゲートを通らない限り人格状態や記憶へ書き込まない。
- **Java/NDK 実装難易度**: **高**（JNI ライフサイクル管理、バックグラウンド OOM 回避、ゲーム起動時の自動アンロード制御、端末別 SoC/NPU 最適化が必要）。

---

## 2. Android 実機での後続検証必須事項（Colab 未検証）

Colab（Tesla T4 FP16）での測定値はスマートフォン実機性能と同一視できません。実機（例: Snapdragon / Dimensity 搭載 Android 14–15 端末）で以下を別途検証する必要があります：
1. **Q4_K_M 量子化後の日本語品質劣化**（FP16 対比での JSON 崩れ・敬語崩れ）
2. **実測レイテンシ（TTFT・tok/s）と PSS メモリ常駐負荷**
3. **3D ゲーム・高負荷動画再生との RAM/GPU/サーマル競合**（ゲーム中は Tier 2 を自動休止し Tier 1 のみにフォールバックする制御の検証）
4. **連続稼働時のバッテリー消費率・端末発熱・Doze モード時の停止挙動**
