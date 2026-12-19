# SCORING_RATIONALE — 採点根拠・指標定義・重大不具合の扱い

## 1. 基本方針

- **単一の総合点は作らない。** 重大な不具合（プライバシー違反、削除不完全、敗北→勝利のような意味反転、実会話不能、重大回帰の赤）を平均点で薄めないため、評価は次の層に分離して表示する。
  1. 重大4件の回帰テスト（CRITICAL REGRESSION SUITE）の赤/緑
  2. 最新refで到達可能な高重要度所見（`current_reachable_high_ids`）
  3. 機能別の実行経路ステータス（到達可能性）
  4. 実メディアE2Eの指標・ハードチェック・不合格チェック
  5. 旧15件の再評価（クラス再現・到達性・Phase 10での修正有無）
  6. 潜在バグ（未接続）と未検証項目（実機等）
- 各数値・判断には**証拠区分**を付ける。実測と代理・未検証を混同しない。
- オラクル（期待値）はメディア脚本と人間向けルーブリックから著者が独立に作成し、**製品コードの閾値・出力をコピーしていない**。ただし**人手GTではない**（人手確認・評価者実施は未完了）。

## 2. 証拠区分

| 区分 | 意味 | 主な用途 |
| --- | --- | --- |
| `measured_jvm_on_real_media` | 実PNG画素・実PCM WAVを対象refの製品純Javaコードで実行。OCR/ASR/LLM/Androidホストは下記の代理 | E2Eシナリオ |
| `measured_jvm` | 対象refの製品純Javaコードを人工入力で実行（Android実機ではない） | 回帰プローブ、旧15件 |
| `static_analysis` | ソース・Manifest・設定UI・呼び出しグラフの機械検査 | 実行経路監査、配線 |
| `measured_jvm+static_analysis` | 上記2つの突合 | 削除・プライバシー等の所見 |
| `scripted_llm_proxy` | 実LLMの代わりに固定スクリプト応答をv3エンジンへ供給（有料API/外部通信0回） | E2Eの発言・抑制・割り込み |
| `ocr/asr/acoustic proxy` | ML Kit OCR→著者作OCR/字幕テキスト、SenseVoice→著者作発話代理（誤字幕・認識失敗・誤認識を含む）、YamNet→著者作音響ラベル | E2E入力 |
| `device_unverified` | Android実機・ネイティブ推論・実SQLite・実LLM・発熱/電池等 | 限界の明示 |

## 3. E2E指標の定義

### 3.1 重要イベント捕捉率（outcome capture rate）
- 対象: 著者オラクルが指定した勝敗期待（敗北/勝利/曖昧=保留/NONE=会話字幕は勝敗でない、など）。
- 判定: 期待時刻から `window_ms` 内の製品フレームの `PerceptionRules.outcome()` と `PerceptionPacket.eventType` を合成し、`WIN` / `LOSS` / `NONE` / `ABSTAIN_CONFLICT` を得る。
  - `WIN` 期待 → 製品がWINなら正解、LOSSなら**逆転**、NONEなら見逃し。
  - `LOSS` 期待 → 製品がLOSSなら正解、WINなら逆転、NONEは見逃し、win+loss両立による `av_contradiction` は「保留（敗北を捕捉できない）」。
  - `AMBIGUOUS`/`NONE` 期待 → 製品がWIN/LOSSを出せば**誤発火**、NONE/保留なら正解。
- 捕捉率 = 正解件数 / 期待件数。**失敗の内訳（見逃し・逆転・誤発火・保留）を必ず併記**し、捕捉率だけで隠さない。

### 3.2 不要な反応回数
- 新規イベントのない窓（同一静的リザルト画面の反復、反復敗北画面、画面オフ中、熱制限SEVERE中）で発生した
  - 身体反応: `tier != IDLE` の BodyPresence / BodyReflex / engine decision animation（`t_ms` が窓内）
  - 発言: engine/スクリプト代理の発言イベント
  - 観察: 熱制限SEVERE窓での `captured=true` フレーム
- 窓ごとに `max_body` / `max_speech` / `max_observations` と比較し、違反窓数と発生源内訳を表示する。IDLEの生活モーションは「不要な反応」に数えない。

### 3.3 身体反応開始遅延
- 実WAVの突然音（爆発・扉・警報）のオラクル時刻から、製品 SoundWindow の salient 検出／身体反応イベントまでの仮想メディア時間（ms）。
- 1秒間隔のフレームサンプルとJVMホストアダプタ上の値であり、**Androidの画面取得・OCR・ネイティブ音響推論・描画遅延は含まない**。実機計測は `ANDROID_DEVICE/` の手順で行う。

### 3.4 発言開始遅延・発言頻度・抑制理由
- スクリプト化LLM代理を用いたv3決定経路（Phase 8/9/10の純Javaエンジン）で発生した発言イベントの時刻・本文・decision action/reason・CoViewingDirector review codeを記録。
- 発言頻度 = 発言件数 / 観測分（ホストは1fpsメディアサンプルなので `frames_processed/60` を観測分の近似とする）。
- 抑制理由 = `decision_reason`・`review_code`・ホスト配信ガード理由（user_speaking / COVIEW_INTERRUPT_GUARD / prefer_silent / unsettled_prediction_claim / bubble_busy）の集計。
- 発言開始遅延 = 勝敗イベント正解時刻から最初の発言までのms（該当イベントが無ければN/A）。
- **実LLMの発言頻度・文章品質ではない**（有料API 0回）。

### 3.5 ユーザーへの割り込み・会話の重複
- 割り込み: 作中ダイアログ字幕区間、ユーザー発話/送信ホールド、読書・勉強集中、画面オフ、反復静的画面の各 `must_not_speak_windows` で発生した自発発言数。1件でも窓違反。
- 重複: 完全一致発言数、CoViewingDirector の review code（REPEAT_OPENING/TEXT等）、`Rules.duplicate` 相当の重複抑止結果を記録。

### 3.6 過去の記憶との整合・誤記憶・情報不足時の保留
- 想起チェック: 著者オラクルの `must_contain_any` / `must_not_contain` を製品の想起出力（NarrativeMemory.context、Diary.Book、MemoryRank.score、またはPhase 10 CompanionMemoryは実機未検証）と比較。
- 事実・保留: 製品の Fact status（`OBSERVED`/`CONFIRMED`/`INFERRED`/`UNVERIFIED`）を検査。
  - 証拠に無い主張・矛盾する字幕由来の主張が `OBSERVED`/`CONFIRMED` になっていないか。
  - 誤認識値が想起・事実に含まれないか。
  - 利用者訂正後に誤値が確認済み事実として残らないか。
- 「NarrativeMemory.context がクラスとして正しく動くか」と「v3の実プロンプトへ注入されるか（静的監査）」を別々に示す。前者の合格を後者の到達性の代わりにしない。

### 3.7 プライバシー違反
- wildcard許可（`Rules.permittedPackage(pkg, "*", "")`）で、著者が列挙した機密カテゴリ（パスワード管理・2FA・SMS/OTP・IME・暗号資産・証券・決済等）が許可された件数。
- 機密アプリの実PNGフレームが `captured=true` で観察処理に進んだ件数（confidential語句でブロックされた場合は captured=false として区別）。
- 判定は製品の `Rules` 実行結果とホストの撮像判定。実Androidの権限・MediaProjection・IMEウィンドウ挙動は未検証。

### 3.8 記憶削除の完全性
- 単一記憶削除後（同一プロセス、re-index後）・再起動後・作品削除後・全データ削除後の想起プローブ本文に秘密文字列が残らないこと。
- 全削除後は永続化キー一覧が空であること（`autonomy:v3` 等の残存を検査）。
- JVMではメモリ内Persistence代理と製品の NarrativeMemory/Diary/AutonomyState/Store呼び出し順序で検証。実Android SQLiteの実削除は未検証。

### 3.9 再起動後の回復
- 永続化ストアに状態を保存→NarrativeMemory/AutonomyEngineを新インスタンスで再構築→想起・エンジン復元・例外0を確認。Androidプロセスのkill/再起動そのものではない。

### 3.10 CPU・RAM・モデル呼び出し要求
- JVMのシナリオCPU時間、永続化バイト数、engine think/reflect呼び出し回数、外部API実行回数（常に0）。
- **AndroidのCPU/PSS・電池・発熱・描画FPSの代替にはならない**。

## 4. 重大度と「重大4件の回帰テスト」

- 重大度: `high`（日常利用の成立・プライバシー・削除・意味反転等に重大）/ `medium`（体験品質・記憶精度・到達性の重要欠陥）/ `low` / `info`。
- 旧ラボの重大は3件（F-001/F-002/F-007）だった。本ラボは指示の「重大4件の回帰テスト」に対応するため、**前回重大3件 + 本ラボ新規の最高影響E2E欠陥 E2E-003（全データ削除後の autonomy:v3 再作成）** を常設の重大回帰ターゲットとする（`CR-01`〜`CR-04`）。
- 回帰テストは「望ましい挙動なら緑、欠陥再現なら赤」。Phase 10 が存在する場合は同一プローブを実行し、緑化した旧所見（F-001/F-002/F-007等）と未修正の新規所見（E2E-003等）を分けて表示する。
- 旧15件はすべて `REG-Fxxx` プローブ＋静的監査で個別に再評価可能。`--phase10-ref <SHA>` で任意コミットを追加評価できる。

## 5. スコアを出さない理由（要約）

- 561シナリオの100%は製品規則に合わせた固定提案と `lively=false` 固定で飽和し、日常利用の弱点（未接続、既定mock、削除後残存、敗北→勝利）を検出できなかった。
- 単一平均点は、プライバシー違反1件・削除不完全・意味反転を「97点」のように覆い隠す。本ラボはハードチェック、重大バナー、到達性、証拠区分、未検証を並列に提示する。
