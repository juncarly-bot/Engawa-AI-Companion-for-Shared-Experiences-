# 設計：作品単位の時間的知識グラフと層別想起

研究・OSS の出典、比較結果、採否は `muse-plus/MEMORY_RESEARCH.md`。

## データの流れ

```
ScreenAccess.Frame ──rememberFrame──▶ NarrativeMemory.bind(作品, 位置)        ← 毎フレーム、AI 不使用
                                        │ 位置 = 画面の「12:34 / 45:00」or 観察時間の積算
                                        │ 15分以上飛んだ区間は gap（未観測）として記録
evaluate ─ CompanionPolicy.gate 通過 ─▶ NarrativeMemory.context(画面文字+音)   ← 想起（発話とは独立）
                                        │ 固定ブロック：作品・位置・未観測・主要人物と事実・印象・未解決の疑問・前話要点
                                        │ 想起ブロック：NarrativeRecall 上位6件（ネタバレ上限で除外済み）
                                        │ 関係性ブロック：好みの推測・繰り返した話題・利用者と Engawa の感想
                                        ▼
                                   Ai.run("observe")  ← 既存の1回の呼び出し。preferences に STORY_INSTRUCTION を追加
                                        ▼
ObservationDecision.parse + .story ─▶ CompanionPolicy.decide（発話判断は従来どおり）
                                    └▶ NarrativeMemory.apply(note, 根拠の文字)   ← 端末内で検証して保存
                                          事実・出来事・疑問・伏線・Engawa の発言・印象
                                          好意を持つ人物の不幸／成功 → Mood.event(sad/win, valence)
ChatPanel 送信（履歴と記憶候補の許可時）─▶ NarrativeMemory.userComment → 利用者の感想・好みの証拠
```

## クラス

| クラス | 内容 | Android 依存 |
|---|---|---|
| `StoryGraph` | 作品ごとの人物（別名・修飾・未特定）、事実（状態、確信度、validFrom/invalidAt、recordedAt/expiredAt、矛盾、取り消し、原因）、出来事（event/question/foreshadow/opinion/gap）、印象と原因、要約（場面・話・作品）、圧縮、JSON | org.json のみ |
| `NarrativeMemory` | 作品の切替と位置、story の検証と適用、利用者の感想、想起とブロック組立、索引の維持、保存・削除の連鎖 | なし（Persistence インターフェース） |
| `NarrativeRecall` | 層をまたぐ検索。BM25（mem0 正規化＋相対値）、作品内の人物 ID 一致、ネタバレ上限、重要度・感情・新しさ・確信度・承認、直近に使った記憶の減点。メモリ上は 5,000 件まで。Letta 型の予算 | なし |
| `MemoryIndex` | 文字 bigram と英数字語の BM25 転置索引 | なし |
| `Bond` | 共同体験（作品・回数・最終位置・感想数）、好みの証拠（半減期 30/180 日、利用者のみ）、繰り返した話題 | org.json のみ |
| `StoryNote` | モデルの story を未信頼データとして検証（人数・件数・文字数の上限） | org.json のみ |
| `Store` | v3：`narrative(key, body, updated)`、`like()` による第2段の候補、タグ付き記憶の連鎖削除 | Android |

## 事実の更新規則（StoryGraph.assertFact）

キーは（主体、関係、相手）。値が同じなら NONE（より強い状態なら UPDATE）。単一値の関係で値が違う場合：

| 条件 | 結果 |
|---|---|
| 既存が利用者の確認済みで、新しい方は確認済みでない | 新しい方を矛盾として追加。確認済みは変えない |
| 物語上で 60 秒以上後、変化しうる関係、新しい方が推測以上 | INVALIDATE：既存の invalidAt を新しい位置に（履歴は残る） |
| 新しい方が強い（観測＞推測） | RETRACT：既存を取り消し（誤認の訂正、記録は残る） |
| 同じ強さ | 両方を矛盾として残す |
| Engawa 自身の発言 | 常に未確認。証拠の加算なし |

## 想起スコア

`lexical + 0.5×人物一致 + 0.15×同作品 + 0.15×重要度 + 0.1×感情 + 0.1×確信度 + 0.08×承認 + 0.12×新しさ − 0.25×閉じた事実 − 0.05×要約`。lexical = 0.5×mem0 シグモイド + 0.5×(raw / 当該クエリの最大値)。0.22 未満は返さない。直近12件に使った記憶は −0.3（返却後の並べ替えのみ）。同じ作品で現在位置より後の記録は返さない。

## 保存・プライバシー

- 既定は無効（設定「作品ごとの物語記憶を端末に保存」）。作品名が空なら何も保存しない。
- 保存するのは端末内で作った出来事の説明、モデルが要約した場面（未信頼データとして検証済み）、事実、印象、感想。画面文字そのもの・画像・音声は保存しない。
- クラウド送信は既存の `shareContext`・`audioContext` の許可に従う（物語の文脈は既存の context_data に入る）。
- 作品の削除は StoryGraph、索引、Bond の証拠と共同体験、作品タグ付きの承認済み記憶を削除。出来事の削除はその出来事が原因の推測・印象の変化を取り消す。事実の「AI に渡さない」は想起と固定ブロックから外す。
- 全データ削除は narrative 表も消す。
