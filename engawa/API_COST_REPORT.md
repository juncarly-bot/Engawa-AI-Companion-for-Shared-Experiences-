# DeepSeek API 費用最適化レポート（Phase 9 item 7）

## 1. 既存の API 経路監査

- 生成 AI は `Ai.run` 経由の DeepSeek（`deepseek-flash`、モデル・単価は `ApiUsage` の `FLASH_PEAK` / `FLASH_OFF_PEAK`）と、端末内/ローカル URL の選択肢。`Ai.generative` / `CloudConsent` / `UsageBudget` の日額・月額上限・`CallBudget` の時間上限・`AutonomyHost` の `mayCall` が既存の支出制御。
- `ApiUsage` は HTTP に到達した試行ごとに、呼び出し回数・入力/出力トークン・キャッシュヒット（プロバイダー報告）・推定コスト・予約コスト・モデル単価 ID・為替・結果（REPORTED/UNREPORTED/REJECTED）を保存。金額は常に推定で、未報告は 0 ではなく「不明」として扱う。
- `MainActivity` の API タブは、月・日別費用、呼び出し回数、キャッシュヒット率、用途別割合、未報告の注記を表示していた。Phase 9 で **入力トークン（実測）・出力トークン（実測）・画像処理（画面理解）回数・キャッシュ利用（実測）・報告あり/未報告・推計値と実測値の区別** を追加した（`ApiUsage.Detail`）。
- 画像処理回数は `purpose=SCREEN`（画面・状況理解として送信された呼び出し）の回数。既存 DB には画像フラグ列がないため用途ベースの集計であり、注記に明記している。開発用の DeepSeek 利用（研究・検証）はアプリ内集計に含まれない。

## 2. 追加した端末内優先ゲート（`ApiCostGate`）

`AutonomyHost.model().think` の proactive な DeepSeek 呼び出しの直前に判定する。ユーザーターン（会話パネル）は対象外で二重回答を抑える既存挙動を維持。オフライン、同意なし、時間予算超過も従来どおり先に拒否される。

- **API を頼む（ASK_API）**:
  - 重要イベント: `victory_or_clear` / `defeat_or_ko` / `boss_or_entity_enter` / `hud_hp_critical` / `av_contradiction`、`importance >= 0.55`
  - 新しい人物・エンティティ（応答後に既知化）
  - 文脈の矛盾（`abstain_due_to_conflict`）、複雑な因果の手掛かり（解決済みの疑問など）、長期記憶との関連（`storyPos >= 0` または evidence あり）
  - 不確実性が高い（`uncertainty >= 0.7`）、新規性が高い（`novelty >= 0.55`）、長い画面テキスト
- **端末内のみ（LOCAL_ONLY）**:
  - 同じフレームハッシュの重複画像（`duplicate_image`）
  - 同じ画面テキストの繰り返し（`same_caption`）
  - 同一イベント種別が 10 分以内に再発（`known_event`）
  - 明確な非言語反応・音声ハイライト（`clear_nonverbal_reaction`）
  - 新しい人物・矛盾・高新規性を伴わない単純な画面変化（`simple_screen_change`）
- **過剰抑制の防止**: 連続 5 回ローカル判定かつ前回 API から 60 秒以上、かつ重複・同一字幕でなく新規性 0.25 以上なら `periodic_shared_experience` として API を許可する。単純化で共同体験の発言・反応が消えないようにする。
- 判定は数値・理由のみを保持し、API キー・画面テキスト・プロンプトをログへ出さない。`AutonomyHost.summary()` / `costSummary()` と `MuseOverlay.debugReport()` に `apiGate frames= ask= local= saved= ...` を表示。`ai.apiSaved` の既存の判断トレースとも整合する。

## 3. 検証と費用

- JVM `ApiCostGateTest`: 重要・新規・矛盾・複雑・ユーザー質問・不確実・長期記憶で ASK、重複画像/同一字幕/既知イベント/明確な非言語反応/単純変化で LOCAL、周期機会の ASK、統計とリセット。
- JVM `ApiUsageDetailTest`: REPORTED/UNREPORTED/REJECTED、入力/出力/キャッシュ/画像回数、月集計との一致、単価・為替からの推計。
- `Phase9LongRunTest` / `Phase9DeviceTest`: 30/60/120 分相当の連続入力で ask と local の両方が発生し、LOCAL に偏り続けないことを確認。仮想 30/60/120 分の API ask は 10/19/37 回、local は 590/1,181/2,363 回、savedTokens 推計は 284,380/569,242/1,138,966（端末内で節約できたと仮定したトークン量の推計であり、実 API の請求額ではない）。ローカル Android 15 エミュレーターの `Phase9DeviceTest`（120 分相当、2.07 秒）では asks=67 / locals=2,333。
- **有料 API 呼び出しは 0 回・費用 $0**（Phase 9 の検証はすべてオフライン / モック / 保存済み応答、研究ブランチも未使用）。実 DeepSeek API での実測費用・キャッシュヒット率・品質は未検証であり、実機/承認済み予算で確認する。
- 参考: Stage 5 の仮定単価推計では VAD により ASR 送信量を約 86.6% 削減できるが、これは研究 proxy の推計であり、本 Phase 9 の実 API 費用ではない。DeepSeek 呼び出し自体は既存 `ApiUsage` の単価表（deepseek-flash peak/off-peak）に従う。

---

# Phase 10 追記: 統合後の API 費用・呼び出し状況（2026-12-19）

## 4. Phase 10 での変更点と費用への影響

- **有料 API 呼び出しは 0 回・費用 $0。** Phase 10 の全 JVM テスト（471 件）、Android 15 エミュレーター端末テスト
  （54 件）、PCM/VAD/ASR モデルテスト、実時間 15/31/61 分トライアル、仮想 8 時間/30 日/365 日試験は、
  すべてオフライン計数モデル（`AutonomyEngine.Model` が `Reply(null, false)` を返す）またはモックモードで実行し、
  外部 API への HTTP リクエストは 0 件。研究ブランチのコード・重みも未使用（必要なものだけ手動移植）。
- **プロンプト組み立ての変更:** `PersonalityPromptAssembler`（`personalityLabPrompts` 既定 true）により、
  v3 自律エンジンの `think`/`reflect` は `base_persona` + モード別ルールの分割プロンプトを使う
  （基本人格を先頭に固定しプロバイダーのプレフィックスキャッシュを安定させる狙い）。通常チャットは
  `chatSystem()` + 端末操作/画面参照の可否 + `maxTokens("chat")` を設定する。`personalityLabPrompts=false` で
  従来プロンプトに戻せる。
- **文脈量の上限:** 長期記憶の `CompanionMemory.promptContext()` は最大 6 件、関係サマリは好み 4・約束 3・作品 3
  程度に要約。`EventTimeline.promptContext()` は行数上限・長さ上限（既定 1600 文字）・低信頼音響タグ除外・
  重複除去を行い、仮説にはラベルを付ける。入力トークンの増加を抑えつつ、無制限な履歴送信は行わない。
- **API 費用ゲート:** Phase 9 の `ApiCostGate`（ASK/LOCAL 判定、周期機会の過剰抑制防止）はそのまま維持。
  Phase 10 の会話ガード（`PersonalityLayer`）は端末内で発話を抑止するため、モデル呼び出し回数を増やさない。
- **課金経路の不変性:** 実 API の鍵・エンドポイント・モデル単価・`ApiUsage` 集計は変更していない。
  クラウド画像送信（`observeVision` 等）は既定 OFF のまま。`MicInput` のプッシュ・トゥ・トークは端末内処理のみで
  ネットワーク送信しない。
- **VOICEVOX（ローカル TTS）:** 既存のローカル `127.0.0.1:50021` 連携はオプトインであり、本 Phase の
  検証・トライアルでは未使用（費用への影響なし）。

## 5. Phase 10 の試験別 API 使用状況

| 試験 | モデル | 実 API 呼び出し | 費用 |
|---|---|---|---|
| JVM 全テスト（471 件） | モック / 記録済み応答 / オフライン | 0 | $0 |
| 端末テスト（Android 15、54 件） | モック（`mode=mock`） / オフライン | 0 | $0 |
| `PlaybackTest` / `SileroVadDeviceTest` / `AsrRealDecodeDeviceTest` | 端末内モデル（SenseVoice/Silero/YAMNet） | 0 | $0 |
| `Phase10AutonomousDeviceTest` | `mode=offline`（v3 自律経路） | 0 | $0 |
| `Phase10EndToEndTrialDeviceTest` 15/31/61 分 | オフライン計数モデル | 0 | $0 |
| 仮想 8 時間 / 30 日 / 365 日（JVM・端末） | 端末内エンジン・記憶 | 0 | $0 |
| CI（debug-apk / android-tests / upgrade-from-051） | オフライン・モック | 0 | $0 |

## 6. 未検証事項

- 実 DeepSeek API を用いた Phase 10 統合後の費用・遅延・キャッシュヒット率・発言品質は未検証（費用 $0 のため
  未実行）。承認済み予算と実機でのみ検証可能であり、推定費用の比較は行っていない。
- プロンプト分割による実プロバイダー側のプレフィックスキャッシュ効果（ヒット率・削減額）は未測定。
- Stage 5 の研究 proxy（VAD による ASR 送信削減など）は Phase 10 でも実 API 費用としては未検証。
