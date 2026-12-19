# Phase 12 共同体験品質レポート

- **対象:** 共同体験の診断（Phase 11 30 分試験の `spoken=0`）、世界モデル遷移と既存身体反応の連動、仮想時間 30/60/120 分試験。
- **関連:** `WorldModelSession.java`, `MuseOverlay.java`, `Predictions.java`, `PersonalityLayer.java`, `CoViewingQualityPhase12Test.java`, `Phase12CoViewingLongRunTest.java`
- **制約:** 以下はすべて **JVM の診断・仮想時間試験**。実機・実動画・実ゲーム・実 DeepSeek API での品質は未検証（手順は `PHASE12_DEVICE_TEST_PROCEDURE.md`、API は `API_EVALUATION_PROTOCOL.md`）。

## 1. Phase 11 の `spoken=0` 原因分離

Phase 11 の 30 分実時間試験（オフライン計数モデル、API 0 回）で `spoken=0` だったことを「不具合」や「判断ゲートが発話を全部止めた」と即断せず、オフラインモデル・判断ゲート・発話条件を分離した。`CoViewingQualityPhase12Test` は Phase 11 と同じ **3 秒フレーム × 600 フレーム（30 分相当）** で、`AutonomyEngine` v3（`perception_hygiene=true`）・`NarrativeMemory`・`NarrativeLink`・`CoViewingDirector`・`PerceptionPacket` を同じ条件で動かし、次の 4 条件を比較する。

| 条件 | modelRequests | candidates | spoken | CoViewingDirector adjusted | 主な理由コード（抜粋） |
|---|---:|---:|---:|---:|---|
| オフライン計数モデル（PersonalityLayer なし） | 54 | 1 | 1 | 0 | `CHAT_DELIVERED=1`, `PASS_BELOW_THINK_THRESHOLD=407`, `PASS_MEDIA_DIALOGUE=41`, `PASS_NO_CANDIDATE=24` |
| オフライン計数モデル（PersonalityLayer あり） | 65 | 0 | 0 | 0 | `PERSONALITY_TEMPLATE_PREFIX=10`, `PASS_BELOW_THINK_THRESHOLD=399`, `PASS_MEDIA_DIALOGUE=52` |
| スクリプトモデル（PersonalityLayer なし） | 15 | 8 | 8 | 0 | `CHAT_DELIVERED=8`, `SHORT_REACTION=7` |
| スクリプトモデル（PersonalityLayer あり） | 16 | 9 | 9 | 0 | `CHAT_DELIVERED=9`, `SHORT_REACTION=8` |

（数値は実行ごとのエンジン内部のランダム性・時刻依存で ±1 程度変動し得るため、テストは方向ではなく「オフラインは稀なフォールバックのみ」「PersonalityLayer が定型プレフィックスを抑制」「スクリプトモデルでは十分発話する」を検証する。）

**原因の切り分け:**

1. **オフライン計数モデルはテキストを返さない:** 通常の LLM 発話経路（`think`）は空応答で、30 分で発話候補はごく稀な端末内リサージュ・フォールバック（`AutonomyTopicBuffer` 経由）1 件だけだった。モデル呼び出し自体は 54 回行われている。
2. **判断ゲートは原因ではない:** オフライン条件で `CoViewingDirector` による発話調整（`adjusted`）は 0 件。`PersonalityLayer` なしなら 1 候補がそのまま `spoken=1` で通る。
3. **発話条件（人格ガード）が最後の 1 件を抑制:** `AutonomyTopicBuffer` のフォールバックは固定の書き出し「さっき気になっていたのですが、」を使う。`PersonalityLayer` はこれを `PERSONALITY_TEMPLATE_PREFIX` として抑制する（理由コード 10 回）。その結果 `spoken=0` になる。
4. **実モデル相当では発話できる:** スクリプトモデルがキャラクター内の短いテキストを返す場合、PersonalityLayer ありでも 8〜9 件が発話され、`CoViewingDirector` は 0 件しか抑制しない。したがって `spoken=0` は判断ゲートの過剰抑制ではなく、**オフラインモデルの空応答＋稀なフォールバックの定型プレフィックス抑制**の組み合わせで説明できる。

**修正しなかった点:** フォールバックの書き出しを変化させると研究パリティ（`AutonomyParityTest` / `AutonomyStateTest` の再現一致）が崩れるため、`AutonomyTopicBuffer` は変更しない（一度試作したがパリティ不一致のため戻した）。`CoViewingQualityPhase12Test` は診断結果を回帰として固定し、`PersonalityLayer.suppressionReason("さっき気になっていたのですが、…")` が `PERSONALITY_TEMPLATE_PREFIX` を返すことも直接検証する。

## 2. 世界モデル遷移と身体反応の連動

### 2.1 ハイライト検出（`WorldModelSession`）

`WorldModelSession.Highlight` を追加し、`drainHighlights(nowMs, capMs)` が世界モデルの注目遷移を **既存の同梱アニメーション ID のみ** にマッピングして返す。

| 遷移 | `type` | 既存アニメーション ID | 優先度の目安 |
|---|---|---|---:|
| 信念の更新（値変化・未解決からの確定・不明化・確認） | `belief_revised` | `realization` | 0.72 |
| 信念の矛盾（同刻・独立根拠） | `contradiction` | `debate` | 0.78 |
| 予測的中 | `prediction_hit` | `nod` | 0.82 |
| 予測失敗 | `prediction_miss` | `emotional_silence` | 0.78 |
| 伏線回収（hint） | `foreshadow_payoff` | `realization` | 0.80 |
| 未解決の問いの解決（issue） | `issue_resolved` | `nod` | 0.80 |
| 重要人物の再登場 | `key_person_reappeared` | `curious_lean` | 0.82 |

- スポイラー安全: `available_ms <= nowMs` のイベントのみ対象。未来の展開は含めない。
- 初期学習（未解決→値ありの初回獲得）は改訂として扱わない。
- 読み取りカーソル（`seenRevisions` / `seenContradictions` / `seenResolutions` / `seenForesight`）は再構築時・復元時に同期し、**同じハイライトを二度返さない**。再起動後も消費済みハイライトを再生しない。
- 外部ハイライト（重要人物再登場）は最大 8 件のリングバッファで有界。
- サマリーは最大 160 字程度に clip し、画面テキストの長文をそのまま保持しない。

### 2.2 予測結果・重要人物再登場のブリッジ

- `Predictions` が既存の端末判定で `HIT` / `MISS` を確定した結果を、`MuseOverlay` から `WorldModelSession.recordPredictionOutcome(proposition, hit, confidence, now, work)` に渡す。世界モデル側でも予測イベントと結果イベントを記録し、同じ `prediction_hit` / `prediction_miss` ハイライトと誤り記憶の考察に乗る。
- `v3StoryNote` の再登場検出（`NarrativeMemory.reappearance`）で `WorldModelSession.noteKeyPersonReappearance(person, work, now)` を呼び、`curious_lean` の身体反応ハイライトを生成する。

### 2.3 `MuseOverlay` での実行

- 画面観察後、`world.drainHighlights(now, now)` を呼び、各ハイライトに対して `express(highlight.animation, strength)` を実行する。`express` は既存の同梱アニメーション・生活行動（tea/rest/read）・ネイティブパックのトラックへ委譲するだけで、新規素材は追加しない。
- 発話が `PersonalityLayer` により抑制されている状況でも、身体反応は `express` 直接呼び出しで維持される（`gesture` 経路の `reflex` 条件や `speaking` 条件に依存しない）。
- 判断トレースに `世界モデル: <type>（<animation>）` とサマリーを記録する（秘密情報・長文は含めない）。
- 消費済みハイライトは再起動後に再生されないことを JVM テストで確認。

## 3. 仮想時間 30 / 60 / 120 分試験（`Phase12CoViewingLongRunTest`）

3 秒フレーム契約で、世界モデル観察・予測（OPEN→的中/失敗）・伏線（記録→回収）・信念更新・重要人物再登場・ハイライト drain・`ReflectionTiming`（個人適応 `toneHint`/`timingScale` を明示設定: 低頻度・簡潔・集中時簡潔で有効化）・`WorldModelSession.deliberation` を連続実行した。**すべて JVM 仮想時間**であり、実時間・実機・実コンテンツではない。

| 仮想時間 | frames | highlights | spoken | blocked | predictions | payoffs | worldEvents | worldLogBytes | promptLen | adaptationScale | elapsedMs (JVM) |
|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| 30 分 | 600 | 33 | 6 | 514 | 4 | 3 | 580 | 179,773 | 179 | 1.35 | 1,859 |
| 60 分 | 1,200 | 72 | 12 | 1,068 | 8 | 6 | 555 | 172,384 | 180 | 1.35 | 5,038 |
| 120 分 | 2,400 | 150 | 23 | 2,083 | 15 | 13 | 506 | 157,013 | 148 | 1.35 | 14,430 |

- ハイライト種別（120 分）: `belief_revised=116`, `prediction_hit=8`, `prediction_miss=7`, `foreshadow_payoff=13`, `key_person_reappeared=6`。全アニメーション ID が `AutonomyPersona.ALL_ANIMATIONS` に含まれることをテストで確認。
- 発話反射は `ReflectionTiming` により抑止され続け（120 分で 2,083 件抑止）、発話は 6 / 12 / 23 件と控えめ。個人適応の低頻度設定 `timingScale=1.35` が反映される。
- 世界モデルイベントは上限 600 以下、永続化ログは 600,000 bytes 未満、プロンプトコンテキストは 1,200 字以内に有界。
- テストは「ハイライトが発生する」「予測的中/失敗が含まれる」「発話が 0 でなく、かつレート制限を超えない」「タイミングゲートが一部を抑止する」「低頻度適応が cadence を 1.35 倍にする」「仮想実行が 10 分以内に終わる」を検証する。

## 4. テスト一覧と結果

| テスト | 件数 | 内容 | 結果 |
|---|---:|---|---|
| `CoViewingQualityPhase12Test` | 2 | オフライン/スクリプト × PersonalityLayer 有無の 30 分診断、定型プレフィックス抑制の直接確認、世界モデルハイライトの種別・アニメーション・重複なし・再起動非再生 | 成功 |
| `Phase12CoViewingLongRunTest` | 3 | 仮想 30/60/120 分の世界モデル・予測・伏線・ハイライト・反射抑制・個人適応 cadence・有界性 | 成功 |

## 5. 未検証・制約

- 実機（Motorola edge 40）でのアニメーションの見え方、フレーム時間、発熱、電池は未測定。
- 実動画・実ゲームの画面での予測・伏線・再登場検出の精度、実 LLM の発話品質・抑制バランスは未検証。
- オフライン計数モデル単体では 30 分で発話はほぼ 0（稀なフォールバックのみ）であり、この状態は仕様として維持している。実発話が必要な場合は実モデル（または承認済み DeepSeek 経路）で評価する。
- 仮想時間の JVM 実行時間は性能指標ではなく、機能・有界性の確認用。
