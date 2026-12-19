# PHASE14_INTEGRATION_REPORT — Unified Integration & Policy Reliability

- **作業ブランチ:** `integration/phase14-unified-companion`（独立 clone/worktree `C:\Users\junca\AppData\Local\Temp\opencode\phase14`、origin は Engawa リポジトリ）。`main`・既存タグ・研究ブランチ・他セッション worktree は未変更。force push なし。
- **起点:** `eb378c5`（`integration/phase13-embodied-speech-gate-2`）→ `d8bdc20`（`71f58df` の Stage 8 仕様取込）→ `cfbde7e`（`5f7cd87` の評価・SHADOW 仕様・レポート群をマージ）。Phase 14 の変更は本レポートを含む一連のコミット。
- **参照:** `4e84057`（Phase 13 統合その 1）、`5f7cd87`（スピーチゲート採用評価・SHADOW 仕様）、`71f58df`（Stage 8 Android 仕様）、`7b54684`（Stage 8 最終成果）、`505e3eb`（独立プライバシー監査）。
- **制約遵守:** 有料 API **0 回 / $0**、GPU なし、新規外部依存なし、通常ユーザー設定の追加なし、既定は **LEGACY**、`SHADOW` は debug 開発者設定のみ、`DISTILLED` は製品設定から選択不可、既存テスト削除なし、実機未検証の機能を既定有効化せず、`main` へ直接マージせず、追加研究は開始していない。
- **`fix/privacy-audit-high3`:** remote（84 ブランチ）・local のいずれにも存在せず。PS-01/02/03 は現行コードで再監査し、**未修正の High 残存リスク**として記録した（`SHADOW_PRIVACY_REPORT.md` §5）。

## 1. 成果物

| 成果物 | 内容 |
|---|---|
| `BRANCH_RECONCILIATION.md` | `4e84057` と `eb378c5` の差分・機能別比較・採用理由・テスト統合対応・不採用事項 |
| `FEATURE_PARITY_MATRIX.csv` | 22 特徴量の定義・供給元・単位・正規化・更新頻度・TTL・欠損/NaN/Inf・値域・近似/実測・Java/Python 参照 |
| `SPEECH_POLICY_EVALUATION.md` | データ分離、6 ポリシー比較、チューニング/最終/locked/音響欠落/教師/シナリオ別結果、失敗とトレードオフ |
| `EMBODIED_DIVERSITY_REPORT.md` | 6 方式比較、活動別目標（設計仮説）、final/locked 結果、181 連続解消、Java スケジューラとテスト |
| `SHADOW_PRIVACY_REPORT.md` | SHADOW 不変条件、数値ログ仕様、保持/消去/上限、PS-01/02/03 再監査と残存リスク |
| `STAGE9_INTEGRATION_HANDOFF.md` | `71f58df` と `7b54684` の再照合、接続点、UT-01〜14 の状態、Stage 9 差替えインターフェース、実機検証項目 |
| `PHASE14_INTEGRATION_REPORT.md` | 本レポート（全体総括・OSS/ライセンス・統合手順） |
| `REGRESSION_REPORT.md` | JVM 623 テスト、parity、lint、ビルド、APK、エミュレーター、残存不具合、再現手順 |
| `PROGRESS.md` | Phase 14 セクションを追記 |
| `RESEARCH_STATE.json` | Phase 14 の状態・検証結果・残存リスク・成果物を機械可読化 |
| 検証済み APK | `app/build/outputs/apk/debug/app-debug.apk`（コピー: `temp\opencode\phase14\verified_apk\Engawa-0.6.0-phase14-debug.apk`）。108,870,533 bytes、SHA-256 `56acb4149098968ce8f6e3e47ace3fc34226750bc7f9ac6274f0d152a368f841`。androidTest APK 2,230,406 bytes、SHA-256 `2a1cc8192d82b24ac7e6959b5a0734217159c29250db69e95f17e117e9c080b7` |
| 新規コード/ツール | `Stage8GateSignals.java`, `Stage8GateSignalState.java`, `Stage8RuntimePolicy.java`, `HybridSpontaneousSpeechPolicy.java`, `EmbodiedReactionScheduler.java`, `ShadowEvaluationLog.java`、`tools/phase14/` 一式、テスト 8 ファイル + `Phase14DeviceTest.java` |

## 2. 実装内容（Phase 別）

### Phase 1 — 2 統合ブランチの比較統合
- `eb378c5` を構造的ベースに採用（`SpontaneousSpeechIntegration`、`SpontaneousEmbodiedBridge`、`OccAppraisal.peek`、契約テスト 20 件、正しい `recency_norm`）。`4e84057` の DISTILLED ゲート投影は `SpontaneousSpeechIntegration.projectForDistilled`（封印・product 非呼び出し）として意味を保持し、固有テスト内容は統合テスト群へ移植。**重複クラス `SpontaneousSpeechGateBridge` と重複開発者設定トグルは追加していない**。詳細 `BRANCH_RECONCILIATION.md`。

### Phase 2 — 22 特徴量の正本化と Stage 8 統合
- `Stage8GateSignals`（数値のみ・clamp01・NaN/Inf→0・source allowlist・`audio_available<0.5` で音響 0）。`Stage8RuntimePolicy`（FULL/LIGHT/MODERATE/SEVERE・画面消灯・バックプレッシャー・opt-in・conserveBattery・privacy）。`Stage8GateSignalState`（1500 ms visual 窓、2500 ms HGB8 窓＋video/FULL 限定＋legacy `SCENE_CUT` 1500 ms fallback、YAMNet strong 6 分類 2500 ms ヒット窓・TTL `max(3000, 2*interval+975)`、audio evidence 5000 ms、VAD/ASR/5000 ms、ASR media_dialogue 3500 ms で 0.90 / hold 0.85、generation による遅延結果破棄、synchronized、SEVERE/privacy で全 0 とクリア）。
- `SpontaneousSpeechIntegration.features` を Python `features.py` 正本に一致（`recency_norm=sinceUtterance<0?1:clamp(sinceUtterance/90000)`、`activity_reading` は読書＋勉強、`expectation_gap` は abs、`occ_arousal` は Reading のみ、`budget_ok` は予算なし 0／ありは残余分数（未提供 -1 → 1.0、NaN → 0）／preferSilent で 0.1 上限、`evidence_duplicate` は実重複のみで未接続時 false、`embodied_ready` は有効かつエンジン生存時のみ 1 の fail-closed）。すべて `[0,1]`、NaN/Inf→0。`MuseOverlay` で YAMNet / SenseVoice ASR / VAD / legacy scene cut / RuntimeBudget / WorldModelSession/OccAppraisal を接続（Stage 8 snapshot は SHADOW 時のみ）。新規特徴量・モデルは既定 OFF／非同梱。
- Python 参照 `feature_parity_reference.py` → `feature_parity_vectors.json` 21 ケース、Java 一致（最大誤差 0.0000000）。`FEATURE_PARITY_MATRIX.csv` に 22 行を文書化。UT-03/05〜11/14 をテスト化、UT-01/02/04 はモデル非同梱のため未実施、UT-12 は Stage 8 イベント発行なしのため対象外、UT-13 は既存テスト成功。

### Phase 3 — 自発発話ポリシー追加評価
- 新規合成データ `tuning_eval.csv`（2,500 行、seed 5100）と `final_eval.csv`（2,500 行、seed 6100、非交差）を生成。チューニングは **tuning_eval + 新規教師 seed 7001/7101 のみ**。既存 `locked_5f7_independent`・`original test_clean/dropout`・教師 7201 は凍結後の最終評価のみ。既存研究ブランチ・独立評価セットは未変更。
- 6 ポリシー比較: Legacy / synthetic oracle / CART / 蒸留 MLP raw / MLP+安全ガード / **ルール+MLP ハイブリッド**（quiet_suppress / narrative_preserve / ambivalent_downgrade、調整値 11 個）。
- **主結果（final_eval 2,500 行）:** Legacy Acc .5672 / F1 .5008 / wasted API 857、Oracle .9024 / .8871、CART .8236 / .8277、MLP+guard .8540 / .8520（quietFP 17/720、重要見逃し 0）、**Hybrid .8724 / .8741（quietFP 0/720、重要見逃し 0、wasted 111）**。final 音響欠落 Hybrid .8576/.8535（MLP .8312/.8237、音響欠落でも quietFP 0）。locked 5f7 独立: Hybrid .8628/.8646、quietFP **0/720**（MLP 25/720）、重要見逃し 0。original test_clean/dropout: 重要見逃し **10/259 (3.86%)→0** / **7/283 (2.47%)→0**。
- **失敗・トレードオフ:** original test_clean は Hybrid の Accuracy/F1 が MLP+guard より低い（.9655/.9556 vs .9750/.9682、dropout も .9660/.9578 vs .9750/.9693）。教師データでも全体 Accuracy は MLP が上（final teacher .9815 vs .9645）。合成教師への過適合可能性と重要機会見逃し 0 のトレードオフを明記。Hybrid は **封印候補**（`HybridSpontaneousSpeechPolicy`）で製品経路から未呼び出し、`DISTILLED` は不可のまま。`SpontaneousSpeechGate` 本体・32 ベクタ parity は不変。Java/Python parity 56 ベクタ全一致（`HybridSpontaneousSpeechPolicyTest` 7 件成功）。

### Phase 4 — 身体反応多様性
- `EmbodiedReactionScheduler`（純 Java）: 文脈順ヒント選択 v2（tense > dialogue > reading > surprise > empathy > presence）、活動別クールダウン（game 5s / video 5s / reading 30s / study 45s / idle 15s / unknown 30s）、既存 53 ID 内の互換クリップローテーション（tense↔nervous、nod↔curious_lean、book_react/book_sad/emotional_silence、read/book_react、emotional_silence/moved/book_sad、surprise/curious_lean/look_around 強度別）。COOLDOWN_PRESENCE は可視クリップを生成せず、瞬き・呼吸・微細視線（`idle_alive`）は既存経路の別枠を維持。新規素材/ID なし。
- 6 方式比較（`natural_switching` が final で全 5 活動目標達成）: final rate/10min = game **42.87**、video **33.54**、reading **9.40**、study **6.61**、idle **10.04**（目標: 25–50 / 15–35 / 5–15 / 3–10 / 5–15）、actions 406、整合率 **1.0**、最大連続同一クリップ **2**（locked の `none` は 181）、ユニーククリップ 11 種、最大連続同一ヒント 60（game）。locked 5f7 は study 0 件・game/video 目標外の参考値。`EmbodiedReactionSchedulerTest` 9 件成功、`Phase14LongRunTest` で 10,588 受理・既存クリップ 9 種。スケジューラは封印候補（DISTILLED 未解禁）。詳細 `EMBODIED_DIVERSITY_REPORT.md`。

### Phase 5 — SHADOW 安全性と数値ログ
- LEGACY 既定、SHADOW は `BuildConfig.DEBUG` の開発者設定のみ、DISTILLED は設定文字列から到達不能。`observe` は既存 Gate を置換・変更せず、API/身体/発話/記憶/OCC/予算/クールダウンに副作用なし。SHADOW カウンタは `onCreate` / `onDestroy` / `setDeveloperMode` / `Store.clearAll` でリセット。
- `ShadowEvaluationLog`（`engawa-shadow-v1` minimal、17 キー allowlist、`features_q` なし）: アプリ内部 `filesDir/shadow-eval/shadow_events.jsonl`、`session_id` 16 hex ランダム・セッションごと再生成、5 秒相対バケット、`activity_coarse` 列挙、上限 2,000 件 / 1 MiB（最古 100 件バッチ削除）、7 日保持（ファイル `lastModified`、境界テスト済み）、停止/削除/同意撤回/モード OFF/数値ログ OFF で消去、自動送信なし、失敗は製品経路に波及させない。オプトインは debug/SHADOW 限定の開発者トグル（既定 OFF）。
- 検証: `ShadowEvaluationLogTest` 7 件、`Phase14DeviceTest` 3 件（実機相当）、公式 `shadow_spec_validate.py` で Java 生成 JSONL 5 行 `invalid=0`、72h 仮想で SHADOW 51,840 回。詳細 `SHADOW_PRIVACY_REPORT.md`。

### Phase 6 — Stage 8 仕様再照合・接続整備
- `STAGE8_ANDROID_INTEGRATION_SPEC.md`（71f58df）を `7b54684` 最終成果と照合: S8-CNN/HGB8/音響の確定値、realtime 15/30/60（wall 888/1800/3600 s、RTF 1.0、busy .150–.187、drop 34/10/3）と offline（drop 0）、ゲーム HGB8 禁止、Conformer 不採用、SHA256SUMS 184 エントリ・最終 CU 95.47 を確認。S8 モデルは**無条件同梱せず**、`acceptVisual` / `acceptHgb8` の世代付き差替えインターフェースと `Stage8RuntimePolicy` で Stage 9 接続可能にした。詳細 `STAGE9_INTEGRATION_HANDOFF.md`。

### Phase 7 — プライバシー監査再確認
- `fix/privacy-audit-high3` 不在。現行コードで **PS-01**（キーワード限定 `Rules.confidential`、生 PII が観測/記憶/`Ai.online` の `context_data` に到達し得る、`DeepSeekContextBridge` は production 未使用）、**PS-02**（episodic 非同期消去・起動時照合なし）、**PS-03**（wipe ウィンドウの `saveNarrative` 復活、`onDestroy` の `ownsState` は部分緩和のみ）が**未修正で残存**することを確認。PS-04/07 も残存。Phase 14 の SHADOW ログ・Stage 8 状態は本文を保持しないが、既存経路全体を安全とは主張しない。詳細と推奨修正は `SHADOW_PRIVACY_REPORT.md` §5。

## 3. 検証サマリ（詳細 `REGRESSION_REPORT.md`）

| 検証 | 結果 |
|---|---|
| JVM 全テスト（Gradle offline） | **119 クラス / 623 テスト / 失敗 0 / エラー 0 / スキップ 0** |
| Python/Java 特徴量 parity | 21/21 ケース、最大誤差 0.0000000 |
| ハイブリッド parity | 56/56 ベクタ一致（Java 7/7 テスト成功） |
| 蒸留ゲート parity | 32/32（契約テスト 5 件成功、不変） |
| 24h 仮想 | `SpontaneousSpeechGateContractTest.twentyFourHourVirtualBenchmark...` 成功（既存）、`Phase14LongRunTest` は 24h チェックポイント含む 72h 仮想成功（51,840 評価、例外 0） |
| 72h 仮想 | `Phase14LongRunTest` 成功（steps 51,840 / resets 17 / scheduled 10,588 / clips 9 / hints 4） |
| センサー欠落・音響欠落 | Stage 8 単体テスト 15 件、`final_eval_audio_dropped` Hybrid .8576/.8535・quietFP 0 |
| 感情競合 | final conflict .832 / locked conflicting_emotion .826、`PerceptionConflictAbstentionTest` 等成功 |
| 停止/削除/同意撤回 | `ShadowEvaluationLogTest`、`Phase14DeviceTest`、コード確認（SHADOW ログ・カウンタは消去。PS-02/03 のメモリ削除は未修正残存） |
| SHADOW 副作用ゼロ | 専用テスト群成功（legacy 決定・Gate・OCC `peek` 不変、身体/API へ非配送） |
| `lintDebug` | **0 errors / 40 warnings**（既存バックログと同数、新規警告なし） |
| `assembleDebug` | 成功。APK 108,870,533 bytes、SHA-256 `56acb4149098968ce8f6e3e47ace3fc34226750bc7f9ac6274f0d152a368f841` |
| `assembleDebugAndroidTest` | 成功。2,230,406 bytes、SHA-256 `2a1cc8192d82b24ac7e6959b5a0734217159c29250db69e95f17e117e9c080b7` |
| Release コンパイル | `:app:compileReleaseJavaWithJavac` 成功（release 署名/APK は未実施） |
| Android 15 エミュレーター | AVD `MuseCI10` / `emulator-5556`（競合確認済み、ランチャー idle・他 instrumentation なし）。`Phase14DeviceTest` 3/3＋既存回帰 21/21＝**24/24 成功** |
| 実機 Motorola edge 40 | **未実施（未接続）** |

## 4. OSS 採用・不採用理由とライセンス注意

- **新規外部依存の採用: なし。** 追加コードはすべてリポジトリ内の純 Java（`dev.engawa.policy` / `dev.muse.plus`）と既存 Android フレームワーク・JDK 17 API。テストは既存の JUnit 4 / org.json / AndroidX Test のみ。オフライン評価は既存 `numpy` と既存 `spontaneous-speech-gate/evaluation` コードのみで、新しいライブラリ・モデル・素材を追加していない。
- **採用（既存の仕組みを再利用）:** `SpontaneousSpeechGate` 蒸留ゲート（既存 627 パラメータ・32 parity 不変）、`EmbodiedBody` 既存 53 ID と `BodyEvidenceGate`、既存 YAMNet/SenseVoiceSmall/Silero VAD/ScreenChangeAnalyzer、既存 `RuntimeBudget`（変更なし）、既存 `OccAppraisal`/`WorldModelSession`、`org.json`。
- **不採用・保留理由:**
  - **S8-CNN ONNX / S8-HGB8 JSON の同梱:** Stage 8 研究モデルは実機未検証・200 特徴抽出器未移植・実行基盤（ONNX Runtime/TFLite）のサイズ/ライセンス未決のため、本ブランチでは非同梱・opt-in も未公開。Stage 9 でモデル受入ゲート（サイズ・SHA-256・parity・ライセンス）を通してから差替え。
  - **Conformer-lite 音響生徒・ReID/YOLO 追跡・蒸留時系列モデル:** 精度目標未達・ライセンス/サイズ課題・既存検証済み経路（YAMNet 等）で代替可能なため不採用。`audio_cue_conf` は YAMNet のみ。
  - **新規アニメーション素材・新規 ID:** 既存 53 ID のローテーションで多様性を確保できるため不採用（`EmbodiedBody.catalog().size()==53` をテストで固定）。
  - **新しい音声ダイアライザー/ASR/VAD:** 既存 SenseVoiceSmall/PlaybackWords/VAD で足りるため追加せず、既存経路のみ接続。
  - **Graph Memory / 100k 目標の新規採用:** Phase 13 の方針どおり保留（影響範囲外）。
- **ライセンス注意:** 本ブランチは研究モデル重み・新規第三者コードを持ち込んでいないため、新規同梱ライセンスは発生しない。既存の `THIRD_PARTY_NOTICES.md` / `OSS_DEPENDENCIES.md` は未変更（既存依存のみ）。Stage 9 で S8-CNN/HGB8 重み、ONNX Runtime/TFLite、MobileNetV3 等を持ち込む際は、重み・学習データ・ランタイムの再配布条件と `PerceptionModelAcceptance`・`THIRD_PARTY_NOTICES.md` の更新が必須。DeepSeek API は本フェーズで 0 回呼び出し。

## 5. 残存不具合・未達・実機検証必要項目

1. **PS-01 / PS-02 / PS-03（High）未修正:** 詳細は `SHADOW_PRIVACY_REPORT.md` §5。DeepSeekContextBridge の PII フィルタは canonical JSON 用で、既存の全経路安全の根拠にならない。`fix/privacy-audit-high3` は存在しなかった。
2. **Stage 8 モデル未実装:** UT-01/02/04 未実施、production は visual=0・HGB8 無効・legacy scene fallback のみ。`evidence_duplicate` false 固定、残予算分数 -1（1.0）。UT-12 は対象外。
3. **Hybrid ポリシーのトレードオフ:** original test_clean/dropout と教師データで Accuracy/F1 が MLP+guard より低い。重要見逃し 0 と引き換えの SPEAK 増。合成データのみで実機未検証。封印候補で製品未採用。
4. **身体反応:** 最大連続同一ヒント 60（game）は残る。locked 5f7 は study 0 件・game/video 目標外。活動別目標は設計仮説で人手評価なし。封印候補。
5. **SHADOW ログ:** 保持期間はファイル単位（レコード単位 TTL なし）。生 PII キーワード限定問題は legacy 経路に残存。
6. **Android 実機（Motorola edge 40 / Android 14+）未検証:** S8 モデル導入時のレイテンシ・RAM・熱・電池・30/60 分連続・画面消灯/復帰・アプリ切替・停止/削除/権限撤回、実再生音キャプチャ/DRM、実 YAMNet/ASR 分布校正、SHADOW 実配布ログ、人手による自然さ・過剰発話評価。エミュレーター 24 テストは CPU 仮想環境の範囲。
7. **全 instrumentation スイート・長時間ソーク・release APK 署名:** 未実施。

## 6. 他ブランチへの統合手順（提案）

1. `integration/phase14-unified-companion` を remote から取得し、統合先ブランチ（例: 次期統合ブランチ）へ `--no-ff` でマージする。**`main` へは直接マージしない。**
2. 競合が想定されるのは `MainActivity.java`（`developerSettings`）・`MuseOverlay.java`（フィールド、`acoustic`/`words`/`vad`/screen change/`evaluate`/`resetScene`/`onDestroy`）・`Store.java`（`clearAll`）。`BRANCH_RECONCILIATION.md` の方針（単一の `SpontaneousSpeechIntegration`、単一のモード pref、単一の開発者設定ボタン＋数値ログ opt-in）を維持する。
3. オフラインで `ANDROID_HOME` を設定し、`.\gradlew.bat --offline :app:testDebugUnitTest :app:lintDebug :app:assembleDebug :app:assembleDebugAndroidTest :app:compileReleaseJavaWithJavac --console=plain` を実行。JVM 623 テスト・lint 0 errors を確認する。
4. `python spontaneous-speech-gate/evaluation/shadow_spec_validate.py` で SHADOW サンプル JSONL を検証し、`tools/phase14` の評価スクリプトで parity を再確認する。APK の SHA-256 を `REGRESSION_REPORT.md` と照合する。
5. エミュレーターで `Phase14DeviceTest` と既存回帰サブセットを実行（競合確認必須）。実機検証は別承認・実機接続後に `STAGE9_INTEGRATION_HANDOFF.md` §5 と `STAGE8_ANDROID_INTEGRATION_SPEC.md` §12 に従って行う。
6. PS-01/02/03 の修正は別ブランチで行い、本統合の完了条件に含める前にプライバシー監査の再検証を通す。

## 7. 完了チェック

- [x] 2 統合ブランチの比較・採用理由・テスト統合（重複クラス/設定なし）
- [x] 22 特徴量の正本整合・Python/Java parity・Stage 8 配置/TTL/Gated Fusion 実装
- [x] ポリシー追加評価（Legacy/Oracle/CART/MLP/MLP+guard/Hybrid、データ分離、音響欠落・感情競合・静かストリーム）
- [x] 身体反応多様性（6 方式比較、活動別目標、既存 53 ID、瞬き/呼吸/視線の別枠維持）
- [x] SHADOW 安全性・数値ログ（既定 OFF、debug 限定、上限/保持/消去、副作用ゼロ）
- [x] Stage 8 仕様再照合と Stage 9 引き継ぎ（モデル非同梱・差替え構造）
- [x] プライバシー監査 PS-01/02/03 の再監査と残存リスク明記
- [x] JVM 623 テスト・lint・debug/androidTest ビルド・release コンパイル・エミュレーター 24 テスト
- [x] 成果物文書・PROGRESS・RESEARCH_STATE・検証済み APK の記録
- [x] 追加研究を開始せず停止（実機検証・PS 修正・DISTILLED 解禁は次フェーズ/別承認）
