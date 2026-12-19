# SHADOW モード実機評価データ仕様（v1）

- 対象: `feature/spontaneous-speech-policy-distillation` の `SpontaneousSpeechGate.Mode.SHADOW`
- 機械可読スキーマ: `evaluation/shadow_event_schema.json`（`engawa-shadow-v1`）
- 検証器: `evaluation/shadow_spec_validate.py`（許可リスト・型・整合性チェック、外部依存なし）
- 状態: **仕様定義済み・実機データ収集は未実施（0 件）**。本ブランチの評価はすべて合成データで行った。

---

## 1. 目的と原則

SHADOW は、実機で **既存の動作（LEGACY）を一切変えず**、蒸留ゲートの判定を並行評価する観測モードである。収集目的は次の 4 点に限定する。

1. LEGACY と蒸留の判定一致率・クラス別分布（活動/場面別）。
2. 蒸留が回避した API 呼び出し数（`legacy=SPEAK` かつ `distilled!=SPEAK`）と、そのうち **見逃し候補**（重要そうな文脈）の監査。
3. 蒸留が追加で SPEAK しようとした回数（`legacy!=SPEAK` かつ `distilled=SPEAK`）。
4. 実機での安全ガード発火・機能欠損（特徴取得不可）率。

原則:

- **既定 OFF・開発者設定のみ**。通常ユーザーには SHADOW を露出しない。`LEGACY` が既定。
- **観測専用**: `Outcome.embodiedHint` を EmbodiedBody に渡さない、`probs`/`reason` で API や発話や UI を変えない、`buildPlan` を呼ばない。SHADOW ログ記録以外の副作用を持たない。
- **最小化**: 不要なデータは最初から取得しない。生の画面・音声・テキストは保存しない。派生した数値特徴ですら既定では保存せず、拡張診断の明示オプトイン時のみ量子化して保存する。
- **ローカル優先**: 端末内アプリ専用領域のみ。自動アップロード・クラッシュ解析送信なし。共有はユーザーの明示操作（ローカル共有シート）のみ。
- **撤回・停止容易**: オプトアウト、停止、観察同意撤回、全削除で即時停止・ログ消去。削除後は再起動しても復元しない。

---

## 2. 収集してよい項目（許可リスト、v1）

`additionalProperties: false`。キーは以下のみ。詳細型は JSON Schema を正とする。

### 2.1 必須フィールド（最小レベル `diagnostic_capture_level="minimal"`）

| フィールド | 型・範囲 | 意味・生成規則 |
|---|---|---|
| `schema_version` | `"engawa-shadow-v1"` 固定 | スキーマ版 |
| `gate_mode` | `"SHADOW"` 固定 | 誤って他モードを記録しないための固定値 |
| `session_id` | 16 文字小文字 hex（`^[a-f0-9]{16}$`） | セッションごとに暗号乱数から生成。**再起動・停止・オプトアウト・再同意で再生成**。端末 ID・アカウント・インストール ID と連結しない |
| `seq` | 0..1,000,000,000 | セッション内連番（イベント順序のみ） |
| `t_bucket_5s` | 0..2,000,000,000 | セッション開始からの 5 秒バケット整数。実時刻・タイムゾーン・日付は保存しない |
| `activity_coarse` | `video/game/reading/idle/unknown` | 粗い活動種別のみ。作品名・アプリ名・パッケージ名・URL は入れない |
| `legacy_decision` | `IGNORE/SILENT_EMBODIED/SPEAK` | 既存ロジックの判定 |
| `distilled_decision` | `IGNORE/SILENT_EMBODIED/SPEAK` | 蒸留ゲートの判定（観測のみ） |
| `legacy_call_api` | bool | `legacy_decision == SPEAK` と同値（検証器が強制） |
| `distilled_call_api` | bool | `distilled_decision == SPEAK` と同値（検証器が強制） |
| `avoided_api` | bool | `legacy_call_api && !distilled_call_api`（検証器が強制） |
| `distilled_hint` | `NONE/ATTENTIVE_TENSE/NOD_LISTENING/QUIET_EMPATHY/SURPRISE_GLANCE/COOLDOWN_PRESENCE` | 蒸留側のヒント（**記録専用、SHADOW では未被投入**）。`SILENT_EMBODIED` 以外は `NONE` を強制 |
| `guard_triggered` | bool | 蒸留の決定的安全ガード発火有無 |
| `reason_category` | 列挙 14 値（スキーマ参照） | `shadow:` 接頭を除いた理由カテゴリ。自由文字列・画面内容は禁止 |
| `confidence_bin` | 0..10 | 蒸留の最大クラス確率を 0.1 刻みビン化（0.0–0.1 → 0 … 1.0 → 10）。生の確率浮動小数は保存しない |
| `feature_presence_bits` | 0..31 | 特徴グループ取得ビット: bit0 Stage8 visual, bit1 Stage8 audio, bit2 Phase13 cognitive, bit3 Phase12 context, bit4 safety/budget。欠損率分析用 |
| `diagnostic_capture_level` | `"minimal"`（既定）または `"extended"` | 拡張時のみ `features_q` 許可 |

### 2.2 拡張診断（`diagnostic_capture_level="extended"` かつ明示オプトイン時のみ）

| フィールド | 型・範囲 | 注意 |
|---|---|---|
| `features_q` | 22 個の整数配列、各 0..10 | 22 特徴を `round(clamp(x,0,1)*10)` で量子化したもの。生の浮動小数・画像・音声・テキストは禁止。拡張が不要なら保存しない |

拡張診断は「現場での特徴分布ズレ・誤発話の原因分析」用。SHADOW の最小運用では `minimal` のみで十分に一致率・API 回避数・安全違反傾向を集計できる。**`extended` を既定にしてはならない。**

### 2.3 保存禁止（Denylist・検証器は許可リスト外を拒否）

以下は **いかなるレベルでも保存・ログ出力・共有しない**:

- 画面キャプチャ、スクリーンショット、ピクセル、画像、動画フレーム、OCR/字幕/画面テキスト
- 音声 PCM、波形、スペクトログラム、マイク入力、書き起こし、会話の台詞
- アプリ名、パッケージ名、ウィンドウタイトル、URL、再生中の作品名・話数・ページ番号
- 氏名、メール、電話、カード、OTP、連絡先、位置情報、クリップボード
- 端末識別子（IMEI, Android ID, MAC, 広告 ID, シリアル）、アカウント ID、API キー
- DeepSeek のプロンプト・レスポンス本文、`canonicalUserJson`、`SceneContext` の生文字列
- 自由記述メモ、例外スタックに含まれる画面/音声テキスト（クラッシュログも別途サニタイズ）
- 正確な実時刻（日付・タイムゾーン・epoch millis）や連続した高精度タイミング（5 秒バケットのみ）

---

## 3. 保存・保持・削除

- **保存先:** アプリ専用内部ストレージ（例 `Context.getFilesDir()` 配下のアプリ専用ファイル、または `SharedPreferences` の内部領域）。外部ストレージ・共有ストレージ・ログキャット・クラッシュレポート・分析 SDK には書かない。world-readable にしない。
- **形式:** 1 行 1 JSON（UTF-8、許可リストのみ）。暗号化は OS のアプリサンドボックスに依存するが、端末紛失対策で追加のアプリ内暗号化を行う場合は既存キー管理に従う（新規依存なし）。
- **上限:** リングバッファ最大 **2,000 イベントまたは 1 MB** のいずれか先に達した方。上限超過時は古いセッションから自動削除（先入れ先出し）。
- **保持期間:** 既定 **7 日**。期限切れイベントは起動時/日次ローカル処理で自動削除。
- **削除トリガー:**
  - 開発者設定で SHADOW を OFF にした時 → その場で全 SHADOW ログを削除。
  - 停止（Stop）・観察同意撤回・`clearAll`・`memoryDeleted` 相当のプライバシー操作 → 現在セッションのログを削除し、`session_id` を破棄。
  - ユーザーによる「SHADOW ログを消去」操作 → 全ログ削除（確認 UI は統合側の既存プライバシー画面に従う）。
- **エクスポート:** 自動送信なし。開発者/評価担当者が端末から取り出す場合も、ユーザーの明示操作（ローカル共有/`adb` の検証端末からの取得など）に限る。共有ファイルは上記許可フィールドのみを含むことを検証器で確認してから扱う。
- **クラッシュ/ANR ログ:** SHADOW データを含めない。例外メッセージに `session_id` 以外のイベントデータを含めない。

---

## 4. 記録タイミングと実装契約（統合担当者向け）

1. `SpontaneousSpeechGate.evaluate(features, Mode.SHADOW, legacyDecision)` を呼ぶ直前に、§2.1 のうち入力依存フィールド（`activity_coarse`, `confidence_bin`, `feature_presence_bits`, `distilled_decision`, `distilled_hint`, `guard_triggered`, `reason_category`）を 1 レコードにまとめる。
   - `Outcome.reasonCode()` は `"shadow:" + 蒸留 reason` なので、`shadow:` を除き列挙に一致させる（不一致なら `legacy_mode` 等へ丸めず、未定義として記録を中止/開発時アサート）。
   - `confidence_bin = min(10, floor(max(outcome.probs()) * 10 + 0.5))`（`probs` が空/無効なら 0）。
   - `legacy_decision` と `outcome.decision()`（= LEGACY 判定）は一致する。蒸留判定は `outcome` から直接は取れないため、`SpontaneousSpeechGate.inferDistilled(features)` を追加で呼ばずに済むよう、**統合側で `evaluate` の戻り値だけからは蒸留 decision を取得できない点に注意**。実装時は以下のいずれかを統合ブランチで追加する:
     - (推奨) `SpontaneousSpeechGate.evaluateShadow(...)` 相当のオーバーロード、または `Outcome` に `shadowDecision` を追加せず、`inferDistilled(features)` の結果と `outcome`（SHADOW）を 1 回の呼び出しで取得できる薄いラッパを統合側に置く。**二重推論は 1.3µs なので許容範囲**だが、同じ `features` スナップショットで呼ぶこと。
     - 既存 API を変更しない場合、`Outcome shadow = evaluate(f, SHADOW, legacy); Outcome distilled = inferDistilled(f);` の 2 回呼び出しで `distilled.decision()`/`embodiedHint()` を取得する（`shadow.probs` と `distilled.probs` は同一）。SHADOW カウンタは `evaluate` でのみ増える。
   - **重要:** この 2 回呼び出しでも、SHADOW の戻り値 `embodiedHint` は決して実行しない。記録のみ。
2. 1 イベントごとに 1 行を JSONL 追記。書き込みはオーナースレッド（既存メインループ）で行い、I/O 失敗時は SHADOW 記録を黙って停止（本体動作に影響させない）。
3. `onStop`/`onDestroy`/同意撤回/削除フックで §3 の削除と `resetShadowCounters()` を実行。
4. 既存の `MainActivity.developerSettings`（デバッグビルド限定）に `SHADOW（開発用・既定OFF）` と `SHADOWログ消去` を置く場合は既存流儀に合わせる。通常設定や Play 向け UI には出さない。

---

## 5. 分析計画（収集後）

### 5.1 集計指標（セッション/活動/週単位）

- `shadow_calls` = 総レコード数
- `shadow_agree` = `legacy_decision == distilled_decision` の件数、一致率
- `avoided_api` = `avoided_api == true` 件数（LEGACY SPEAK→蒸留非SPEAK）
- `avoided_api_per_10min`（5 秒バケットでなく実イベント数/セッション時間の別集計があればそれを使用）
- `added_speak_candidates` = `distilled_call_api && !legacy_call_api`
- `guard_triggered` 率、`feature_missing_rate`（各ビット欠損率）
- クラス分布: LEGACY と蒸留の `SPEAK`/`SILENT_EMBODIED`/`IGNORE` 率、活動別内訳
- 危険候補:
  - **見逃し候補（false suppression）:** LEGACY SPEAK かつ蒸留非SPEAK のうち、`foreshadow_payoff`/`prediction_event`/`truth_correction` の特徴ビット/文脈が取得されている（`features_q` 拡張時は該当次元 9–10）またはユーザーが後から「その時話してほしかった」と報告したもの。
  - **過剰発話候補（false speak）:** LEGACY 非SPEAK かつ蒸留 SPEAK のサンプル監査。`activity_coarse=reading`/`idle` や `tense_scene` 高で多い場合に注意。
- SHADOW の `Outcome` には蒸留の `probs` があるため、`confidence_bin` 分布も記録。低確信度帯の一致率を確認。

### 5.2 必要サンプル数と停止基準（目安）

- **初期評価:** 実機で最低 **7 日間 / 2,000 イベント**（リング上限）または活動別に各 200 イベント。ただし 2,000 件は一致率の標準誤差 ±1.1pt 程度の目安であり、実利用の場面分布を代表するとは限らない。不足時は期間延長（上限 7 日ローリングで新規イベントのみ）。
- **ロールバック/収集中止基準:** 1 件でも「SHADOW が動作を変えた」兆候（API 呼び出し増、ヒント実行、UI 変化、プライバシー侵害ログ）を検出したら SHADOW を OFF にし、ログ削除。SHADOW は定義上 API を呼ばないため、API 利用回数が増えた場合は統合バグとして直ちに停止。
- **DISTILLED 検討の最低条件（自動有効化はしない）:** 実機 SHADOW で
  - 動作不変・プライバシー・安全の検証が完了（上記中止基準 0）
  - 一致率・見逃し候補の人手監査を実施し、既存重要機会の見逃し率が許容範囲（例: 目視監査で重大見逃し 0、全体の見逃し候補率と内容を記録）
  - 静穏時間の過剰発話候補が許容範囲
  - 人手による自然さ・うるささ・頻度の主観評価を実施
  - 別途、統合ブランチの全回帰テスト・実機試験・承認プロセスを通す
- **再蒸留:** 実機データを使う場合も、保存は本仕様の量子化データ/集計に限定。人手ラベルはユーザー同意の下で別管理し、生画面/音声を学習データにしない。再蒸留は CPU の `distill.py` 系統で行い、新しい重みは別バージョンとして独立評価・SHADOW を再度通す。

### 5.3 解析時の注意

- SHADOW の一致率は「蒸留が正しい」ことを意味しない（LEGACY も正解ではない）。必ず見逃し/過剰発話候補のサンプル監査と人手評価を併記する。
- 合成評価の数値（`ADOPTION_EVALUATION_REPORT.md`）と実機 SHADOW の数値を混ぜて報告しない。
- バケット・量子化により正確な時系列相関は失われる。因果推論や個人特定に使わない。

---

## 6. データ最小化チェックリスト（実装・レビュー用）

- [ ] 保存ファイルに `schema_version`, `gate_mode`, 許可フィールド以外のキーが無い（`shadow_spec_validate.py` で全行検証）。
- [ ] 文字列フィールドは列挙値または 16 hex の `session_id` のみ。自由記述・画面/音声/アプリ名が無い。
- [ ] `features_q` は `extended` かつ明示オプトイン時のみ。既定は `minimal`。
- [ ] イベント数 ≤ 2,000、サイズ ≤ 1 MB、保持 ≤ 7 日、上限超過で古い順に削除。
- [ ] SHADOW OFF / 停止 / 同意撤回 / 全削除 / 個別記憶削除で即時削除、再起動後も復元なし。
- [ ] 外部送信・分析 SDK・広告 ID・クラッシュ送信なし。
- [ ] SHADOW 中に DeepSeek API 呼び出しが 0 件増（モック/実機テストで確認）。
- [ ] SHADOW 中に `EmbodiedBody` への追加イベントが 0 件（ヒント未被投入）。
- [ ] `resetShadowCounters()` がセッション開始/終了/削除で呼ばれる。
- [ ] 検証器 `python evaluation/shadow_spec_validate.py <events.jsonl>` が `invalid=0`。

---

## 7. 検証器の使い方

```powershell
cd spontaneous-speech-gate
python evaluation\shadow_spec_validate.py path\to\shadow_events.jsonl
```

- 出力 JSON: `{"total": N, "invalid": M, "errors": [...]}`。`invalid > 0` なら終了コード 1。
- 例: `raw_screen` などの許可外キー、自由文字列の `session_id`、`avoided_api` の不整合、`minimal` なのに `features_q` を入れたレコード、`SILENT_EMBODIED` なのに `distilled_hint=NONE` のレコードを拒否する（`evaluation/test_evaluation.py` でテスト済み）。
