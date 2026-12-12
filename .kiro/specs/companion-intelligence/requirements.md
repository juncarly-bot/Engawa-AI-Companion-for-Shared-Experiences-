# 要求仕様：AI コンパニオンの知性・自律性の強化

起点ブランチ：`feature/shared-audio`（`ae255ed`、`feature/character-life` を含む）。作業ブランチ：`feature/companion-intelligence`。VOICEVOX 統合、独自 TTS、大規模 UI 刷新は対象外。

## 0. 着手時の既存実装の分類（2026-12-12 調査）

| 分類 | 機能 | 根拠 |
| --- | --- | --- |
| 実装済み・検証済み（Android 15 エミュレーター / JVM） | 常駐オーバーレイ、許可リスト方式の画面取得＋OCR、モック観察、SQLite 記憶（保存・検索・編集・入出力・削除）、キャラクター ZIP、内蔵 Qwen（0.8B/4B の取得・推論）、気分の永続化、字幕の定期取得、再生音 PCM の SenseVoice 認識（XML 固定音声） | PROGRESS.md の Actions 48944996027 ほか |
| 実装済み・未検証（実機・実 API なし） | DeepSeek 実 API、実ゲーム・実動画での理解、ライブ再生音の取得、TTS と口パクの同期、長時間の電池・発熱 | PROGRESS.md の未完了項目 |
| 部分実装 | 時系列理解（画面文字8件・音響12件の短期記録のみ）、自発発話の判断（モデル任せ・画面変化ごとに毎回呼び出し）、発話抑制（12秒・音量急増のみ）、デバッグ（テキストログのみ） | MuseOverlay.evaluate |
| モック・仮実装 | 観察 AI のモック応答（「ガウス」「【模擬勝利】」のみ）、キャラクター素材は仮表示 | Ai.mock |
| 未実装 | 端末内のイベント検出と呼び出し前の判定、観測と推測の区別、API 呼び出し上限・再試行待ち、判断トレース画面、記憶の確信度・無効化、関係性記憶、感情ラベル | — |
| 技術的負債・既知の不具合 | MuseOverlay に判断ロジックが集中（約1100行）、判断理由が文字列ログのみ、通信エラー後の再試行がない、同じ関連記憶検索を2回実行、`main` と未マージの機能ブランチが3本並行 | — |

## 1. 要求

- R1 統合的な状況理解：画面・再生音・認識結果・利用者の発話・会話を単一の状況として扱う。時系列の変化から出来事を作る。観測と推測を区別する。使えない情報源があっても止まらない。
- R2 自発的な発話判断：重要性、新規性、活動、過去との関連、妨害リスク、経過時間、確信度で判断する。候補は「発話・短い反応・質問・表情・記憶・待機・何もしない」。固定間隔の発話は禁止。
- R3 割り込み防止：利用者の発話中、再生音の会話中、緊迫した場面の直後は話さない。
- R4 共同体験：ゲームの勝敗語・スコア変化、動画の連続変化、読書・学習の集中を汎用ルールで扱う。動画中の発話回数を抑える。
- R5 記憶：作業記憶・エピソード・意味・関係性に分類。重要度、日時、出所、確信度を持つ。関連と重要度で数件だけ送る。推測は確認後のみ保存し、推測として表示する。確認・削除・無効化ができる。
- R6 人格と感情：人格（CharacterProfile）、感情（Mood）、文脈（ContextEngine）を分離。感情は持続し、事実判断に影響させない。
- R7 コスト：端末内イベント検出 → 状況評価 → 呼び出し判定 → 必要時のみ AI → 反映、の段階化。重複排除、上限、再試行待ち、静観キャッシュ。
- R8 デバッグ：観測、状況、出来事、感情、判断と理由、参照記憶、呼び出し回数、推定トークン、処理時間、エラーを表示。画面本文・キー・個人情報は含めない。
- R9 安全性：既存の許可・保護・同意を維持。画面・音声由来の文字を命令として扱わない。

## 2. 受け入れ条件（指示書 13 章との対応）

| 条件 | 検証 | 種別 |
| --- | --- | --- |
| ゲームの重要な変化に反応 | CompanionScenarioTest.importantGameChange… | JVM モック |
| 変化がなければ話さない | CompanionScenarioTest.unchangedScreen… | JVM モック |
| 利用者の発話に割り込まない | CompanionScenarioTest.neverInterruptsTheUser… | JVM モック |
| 動画中に過剰に話さない | CompanionScenarioTest.videoWatching… | JVM モック |
| 過去の共同体験を参照 | CompanionScenarioTest.pastSharedExperience…、StoreTest.sharedExperienceFromSameAppRanksFirst | JVM / Android |
| 誤認識を事実として保存しない | CompanionScenarioTest.uncertainOrAutomatic… | JVM モック |
| 通信・API エラーでクラッシュしない | CompanionScenarioTest.networkFailures…、CompanionSupportTest.backoff… | JVM モック |
| 権限拒否時に縮退 | CompanionScenarioTest.missingScreenPermission… | JVM モック |
| 再起動後も記憶を維持 | StoreTest.disabledAndInferredMemoriesSurvive…、StoreTest.versionOneDatabaseUpgrades… | Android エミュレーター |
| 実ゲーム・実動画・実機 | 未実施 | 実機 |
