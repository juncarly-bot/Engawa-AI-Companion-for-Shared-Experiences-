# android_candidate：Android 移植候補（純 Java 17）

`research/personality-conversation-lab` の会話政策・評価台帳・保留キューを、Android 本体に依存せずコンパイル・テストできる形にした移植候補です。パッケージは `dev.muse.plus`、外部ライブラリ・Android SDK・`org.json` に依存しません。

> これは **候補コード** であり、`engawa/` 本体には組み込んでいません。Android Phase 9 への統合手順と対応表は [../ANDROID_HANDOFF.md](../ANDROID_HANDOFF.md) を参照してください。

## ファイル

| ファイル | 対応する研究実装 | 役割 |
|---|---|---|
| `src/dev/muse/plus/ConversationGuard.java` | `SIMULATOR/common.py` + `personality_lab.can_use_question` + `_too_repetitive` | 質問判定（「ですの。」を疑問形と誤認しない）、空疎称賛、依存ハード/ソフト表現、正規化・書き出し・bigram Jaccard、`Budgets`（質問 1/10 分・240 秒間隔・集中時禁止・未応答 2 停止・称賛 300 秒）。Phase 9 の `CoViewingDirector` / `AutonomyActions.AntiRepeat` と併用 |
| `src/dev/muse/plus/PendingSpeechQueue.java` | `SIMULATOR/personality_lab.PendingSpeech` + 新方式 TTL 表 | 意図別 TTL（joke 35 / question 50 / impression 55 / encourage 65 / empathy 70 / 評価改訂 110 / 予想改訂 120 / 予想結果 150 秒 等）、最大 12 件、同一トピック+意図の置換、ユーザーターン全破棄、シーン限定破棄、作業/活動変更・quiet/closed・avoid キーワードでの prune、価値順 eligible、`markSpoken` |
| `src/dev/muse/plus/StanceLedger.java` | `SIMULATOR/stance.py` の核 | カテゴリ付き暫定評価、`prior`/`fresh`、`ingest`（証拠重み・重複割引・事後分布・改訂閾値）、古い評価を残す `revisesId`/`revisedById`/`historyLen` 連鎖、`user_opinion`/`user_pressure`/`social_pressure` を非証拠として無視 |
| `test/dev/muse/plus/PersonalityCandidateSelfTest.java` | 各テスト | 依存なし自己テスト（52 チェック）。JUnit 不要、`main` で実行 |

## ビルドと実行（JDK 17）

PowerShell（`research/personality-conversation-lab` で実行）:

```powershell
$build = "android_candidate\build"
if (Test-Path $build) { Remove-Item -Recurse -Force $build }
New-Item -ItemType Directory -Force $build | Out-Null
$src = Get-ChildItem android_candidate\src,android_candidate\test -Recurse -Filter *.java | ForEach-Object FullName
javac -encoding UTF-8 -d $build $src
java -cp $build dev.muse.plus.PersonalityCandidateSelfTest
# 期待: ANDROID_CANDIDATE_SELF_TEST: PASS (52 checks)
```

- 検証環境: OpenJDK 17.0.20.1（Windows）。`javac -encoding UTF-8` 必須（日本語リテラルを含むため）。
- 実行ログ: [../results/android_candidate_test.txt](../results/android_candidate_test.txt)（`PASS (52 checks)`）。
- `build/` はコミットしません（`.gitignore`）。

## 設計上の注意

- **`PendingSpeechQueue` は保留候補の管理のみ**を行います。話してよいかの最終判定（`user_speaking` / `media_dialogue` / `tense` / 集中 / cooldown / 質問予算 / 反復 / 閾値）は、呼び出し側が `ConversationGuard.Budgets` と既存 `CoViewingDirector` / `AutonomyActions` を組み合わせて行います。
- **`StanceLedger.Evaluation` は可変オブジェクト**です。改訂時は古いオブジェクトの `status` / `revisedById` を更新し、新しい評価オブジェクトを返します。永続化時は呼び出し側が全評価（revised を含む）を保存してください。`isActive()` は `revisedById == null && status != "retracted"` です。
- **`ConversationGuard.Budgets` は短期状態**（質問・称賛・直近発話）で、プロセス終了で失われても大きな問題はありません。永続化する場合は `AutonomyState` 側に `lastQuestionAt` / `questionTimes` 等を保存してください。
- Java 候補は Python シミュレーターと**同一の数式・TTL 代表値**を使いますが、すべての分岐（評価の重複判定、記憶検索、感情減衰など）を移植したものではありません。統合前に `AutonomyParityTest` 相当の追加テストを書いてください。
- 既存の `AutonomyEngine` / `AutonomyActions` / `AutonomyConversation` のパリティ（1,676 tick fixture）を壊さないよう、統合は**新規クラス＋機能フラグ＋段階的配線**を推奨します（[ANDROID_HANDOFF.md](../ANDROID_HANDOFF.md)）。
