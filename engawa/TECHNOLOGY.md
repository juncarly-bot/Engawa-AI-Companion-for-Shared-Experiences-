# Engawa の技術ガイド

[概要](../README.md) · [評価とブランチ索引](DEVELOPMENT_STATUS.md) · [次の検証](ENGAWA_ROADMAP.md)

2026年12月20日。対象は [統合版 4e84057](https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-/blob/4e840575fdbb6b5bd3e72ede9ccd37a805daac21/engawa/PHASE13_EMBODIED_SPEECH_GATE_INTEGRATION.md)。追加機能は有効化したときの動作を記載します。

## 逆転勝利の場面を例に

画面が光っただけでは、敵を倒したのか、自分が倒されたのか分かりません。字幕や結果表示、直前の展開に照らして、どの反応に十分な根拠があるかを判断します。歓声だけなら視線を向ける。勝利が確かで、会話の切れ目なら感想を添える。これは設計例です。未知のゲームでの成功率は未測定です。

```mermaid
flowchart TD
  V["許可した画面・文字"] --> E["出来事と根拠"]
  A["再生音声・環境音"] --> E
  E --> W["世界モデル・記憶"]
  W --> P["既存の行動判断"]
  W -.-> S["SHADOW 比較"]
  S --> C["数値カウンタのみ"]
  P --> I["静観"]
  P --> B["表情・動き"]
  P --> D["同意・予算を確認"]
  D --> L["DeepSeek に相談"]
```

図は情報の役割を示します。発話判断と身体動作は独立しており、クラウド応答を待たずに動けます。

## 1　画面と音を読み取る

| 入力 | 技術 | 役割と限界 |
| --- | --- | --- |
| 画面 | Android アクセシビリティ、画面差分、ML Kit OCR（日本語モードは日本語＋英語等のラテン文字、中国語モードは中国語＋英語等のラテン文字） | 変化や字幕を抽出。読めた文字だけで人物や因果関係は確定しない |
| 再生中の言葉 | PCM、音声区間検出（VAD）、sherpa-onnx、SenseVoiceSmall int8 | 話し声の部分を選んで文字にする。音楽や重なり発話では誤認識が起こり得る |
| 言葉以外の音 | YAMNet（TensorFlow Lite） | 環境音の候補を出す。音だけで人物の気持ちを断定しない |
| 処理負荷 | RuntimeBudget | FULL、LIGHT、MODERATE、SEVERE の4段階で OCR 再利用、音響判定間隔、音声認識、描画頻度を調整。画面消灯時は SEVERE、負荷制限の解除には60秒待つ |

英語は両モードで認識可能です。ただし、英語だけの専用モードは実装しておらず、Engawa 上での英語 OCR 精度は未測定です。[ML Kit 日本語モード](https://developers.google.com/android/reference/com/google/mlkit/vision/text/japanese/JapaneseTextRecognizerOptions) · [中国語モード](https://developers.google.com/android/reference/com/google/mlkit/vision/text/chinese/ChineseTextRecognizerOptions)

[Android 依存関係](https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-/blob/4e840575fdbb6b5bd3e72ede9ccd37a805daac21/engawa/app/build.gradle) · [既存経路と追加案の比較](https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-/blob/71f58dffa4d2f5cd8f6394070f66847debb4702e/engawa/STAGE8_ANDROID_INTEGRATION_SPEC.md)

### Stage 8 で選んだもの

33ファイルを選別した仕様です。実験の入力と正解の作り方が異なるため、表の数字を単一の精度ランキングとして比較できません。

| 技術 | 何を測ったか | Android での判断 |
| --- | --- | --- |
| S8-CNN（79,537パラメータ、ONNX 約327 KB） | 制御した36クリップで種類別再現率の平均98.89%、適合率90.36% | 重要な画面変化の候補。映画カットの F1 は0.3825。新規搭載は保留 |
| HGB8（勾配ブースティング） | 映画5本で ffmpeg のカット判定を代理正解にして F1 0.7108 | 映画限定候補。200特徴の抽出器が未移植。未知のゲーム UI には転用しない |
| SenseVoiceSmall | 雑音と音声の強さが同じ読み上げ試験で日本語の文字誤り率10.66% | 現行経路を維持。実際のアニメ音声で別途確認 |
| Gated Fusion | 音響欠落を模擬し、使える情報だけを選択 | 信頼度と入力の有無を分ける設計を採用。新たな融合モデルの同梱は見送り |
| Conformer-lite / 蒸留 TCN v2 | 混合音の Macro-F1 0.4606 / 視覚の平均再現率59.72% | 目標未達のため見送り。音響は YAMNet を維持 |

**長時間だと何が変わる？** 映画にイベントを挿入した[連続試験](https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-/blob/20198ca56bd0b8b09fb4507a07b44ff3a95b390a/research/real-world-cognition-lab/stage8/END_TO_END_REPORT.md)では、字幕の再現率は約88〜100%、視覚は27〜44%、音響は0〜25%。静かな時間も含めて毎分24〜31件のイベントが出ました。発話につなげる前に、誤検出と同じ出来事の繰り返しを減らす必要があります。

## 2　覚える、予想する、訂正する

| 機構 | 動き方 |
| --- | --- |
| SQLite / CompanionMemory | チャットや鑑賞で得た記憶を保存。任意の検索モードでは語句と意味の順位を RRF で合わせ、GroundingVerifier が根拠不足なら回答を保留する |
| WorldModelSession | 画面・音・対話を共通イベントに変換。観測した事実、推測、未回収の伏線、予想を分ける |
| TruthMaintenanceLayer | 根拠 ID を追跡。誤認識を撤回すると、その情報に依存する結論を再評価する。別の根拠が生きていれば残せる |
| NarrativeUnderstanding | 人物の目的、対立、未解決の謎、伏線回収を追跡。まだ見ていない時点の情報は使わない |
| OccAppraisal | 期待と結果の差などを17種の感情で評価し、気分や動きに反映。感情の強さで事実の確信度を上げない |
| 個人適応 | 明示的な好みを指数移動平均（EMA）で更新。沈黙や無反応を嫌いという評価に変換しない |

[Phase 11 検索と世界モデル](https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-/blob/1c91ef1b55f419402c7b66565f73e26776ba2bbd/engawa/PHASE11_ANDROID_REPORT.md) · [Phase 12 個人適応](https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-/blob/4e840575fdbb6b5bd3e72ede9ccd37a805daac21/engawa/PHASE12_ANDROID_REPORT.md) · [Phase 13 認知](https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-/blob/70581056cbc60aff52919bf7e546b9afe5d3bd6c/engawa/PHASE13_ANDROID_REPORT.md)。追加認知は `cognitiveCompanion` で既定 OFF。10万件で約150 MB を要した Graph Memory は既定検索に採用していません。

## 3　発話の判断とクラウド費用

従来の CompanionPolicy と、合成した判断規則を学習した小型ニューラルネット（22入力 → 24隠れユニット → 3出力、627パラメータ、重み約2.51 KB）を比較できます。入力は知覚5、認知7、共同鑑賞の状況7、安全・予算3です。

| Stage 8 の入力契約 | 意味 |
| --- | --- |
| `visual_event_score` | 画面で重要な変化が起きた可能性。勝敗のラベルとは区別 |
| `scene_transition` | 場面の切り替わり。映画のカット検出をゲームの勝敗判定に使わない |
| `audio_cue_conf` | 音響イベントの信頼度 |
| `audio_available` | 音響を利用できるか。欠落を「静かだった」という観測と区別 |
| `media_dialogue` | 作品内で会話が続いている手がかり。割り込み抑制に利用 |

統合版は既存の状況・感情から一部を近似しています。新しいモデルを使った値の校正は今後の作業です。

- **LEGACY** が既定。通常版の判断は従来どおりです。
- **SHADOW** はデバッグ設定限定。従来の判断をそのまま返し、比較数・一致数・仮に回避できた相談数だけを数えます。
- **DISTILLED** は試験用。静観、無言の身体反応、API への相談を選びます。製品設定からは選べません。

[仮想24時間試験](https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-/blob/38d4ad559eaedc7407ec6d40ddb43f2ee8173ec3/spontaneous-speech-gate/README.md)では17,280イベントで相談判定が12,178回から2,051回へ減少（83.2%）。合成教師に対する結果です。実際の請求、自然さ、重要な会話を逃す割合は未測定です。

DeepSeekContextBridge は固定の指示文と変化する状況 JSON を分けます。現行 Ai.java と固定文が異なるため、経路間のキャッシュ共有は未確認。LEGACY と SHADOW ではこの新経路から送信しません。

[費用監査](https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-/blob/505e3eb48a43009d98877da9b41d97902bb932ca/research/continuous-independent-audit/API_COST_AUDIT.md)の中央試算は毎日3時間×30日で約367円。自動思考20回/時、チャットと記憶抽出が各6回/時、日記1回/日、内省4回/日という当時の仮定です。現在の請求見込みには実際のモデル、単価、画像・トークン数、キャッシュ利用の計測が必要です。

## 4　言葉を使わずに反応する

[EmbodiedBody](https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-/blob/b7cb0f60e0e334beb173037961c72da8a6b9b2ed/engawa/EMBODIED_INTELLIGENCE_INTEGRATION.md) は優先度に応じて動作を選びます。HYBRID では最初の動きをすぐに出し、後から視線や余韻を加えます。BodyEvidenceGate は表示を受理してから同じ根拠の再生を抑えます（30秒、最大64件）。口形と身体の競合も監視します。従来表現が既定です。

[別の描画試作](https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-/blob/6cfc0c42fe89d6d7e3efa8c6038bbd023006fd2e/character-animation-engine/TEST_RESULTS.md)は27表情、53動作 ID、8独立チャンネルに対応。36秒 GIF は Python による近似で、Android 実画面の録画ではありません。実機では動作中のフレーム間隔と待機中の省電力を分けて測ります。
