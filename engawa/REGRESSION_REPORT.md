# REGRESSION_REPORT — Phase 14 検証結果

- **ブランチ:** `integration/phase14-unified-companion`（独立 worktree: `C:\Users\junca\AppData\Local\Temp\opencode\phase14`）
- **環境:** Windows / JDK 17 / Android SDK platform 35 / ビルドは完全オフライン（`--offline`）、`ANDROID_HOME=C:\Users\junca\AppData\Local\Android\Sdk`。有料 API **0 回**、GPU なし、新規外部依存なし。
- **最終ビルドコマンド:** `.\gradlew.bat --offline :app:testDebugUnitTest :app:lintDebug :app:assembleDebug :app:assembleDebugAndroidTest :app:compileReleaseJavaWithJavac --console=plain` → **BUILD SUCCESSFUL（2m 50s）**

## 1. JVM 単体テスト

- **結果:** **119 テストクラス / 623 テスト / 失敗 0 / エラー 0 / スキップ 0**（`app/build/test-results/testDebugUnitTest/TEST-*.xml` 集計）。
- Phase 13 統合時点の 541 テストから、既存テストを削除せず増加（Phase 14 追加分を含む全テスト成功）。
- **新規・変更テスト:**
  - `dev.muse.plus.SpontaneousSpeechIntegrationTest`（14 件）: モード解決（LEGACY 既定・debug 限定 SHADOW・DISTILLED/未知値/release fail-closed）、22 特徴の正本マッピング、OCC `peek` 読み取り専用、LEGACY/SHADOW の Gate 不変・カウンタのみ、身体ヒント写像、`deliver` の DISTILLED 限定、`embodiedReady` の fail-closed、`projectForDistilled`、DeepSeek 契約。
  - `dev.muse.plus.FeatureParityTest`（2 件）: Python 参照 21 ケース一致（**最大誤差 0.0000000**、許容 1e-5）、NaN/Inf/範囲外/負時間のサニタイズ。標準出力: `feature parity: 21/21 cases, max error 0.0000000`。
  - `dev.muse.plus.HybridSpontaneousSpeechPolicyTest` は `dev.engawa.policy` パッケージ（7 件）: 調整値一致、56 parity ベクタ全一致（base/quiet_suppress/narrative_preserve/ambivalent_downgrade）、安全ブロック非 SPEAK、ambivalent の SILENT/IGNORE、ヒント v2 順序、null fail-closed。
  - `dev.muse.plus.Stage8GateSignalStateTest`（15 件）: UT-03/05/06/07（一部）/08/09/10/11、HGB8 枠と legacy fallback、Gated Fusion、並行アクセス。
  - `dev.muse.plus.EmbodiedReactionSchedulerTest`（9 件）: 活動別クールダウン、ローテーション、200 回連続同一クリップなし、既存 53 ID 不変、COOLDOWN_PRESENCE 可視クリップなし、`deliverNaturally` の DISTILLED 限定。
  - `dev.muse.plus.ShadowEvaluationLogTest`（7 件）: 17 キー allowlist/スキーマ意味規則、2,200 回追記で 2,000 行・1 MiB 以下、7 日保持境界、clear/reset/外部削除、並行追記、禁止文字列なし。
  - `dev.muse.plus.Phase14LongRunTest`（1 件）: **72 時間仮想**（5 秒ステップ 51,840 回、24 時間時点チェックポイント含む、リセット 17 回、SHADOW 評価 51,840 回、スケジューラ受理 10,588 回・既存クリップ 9 種・ヒント 4 種、例外 0・範囲外 0・ガード違反 0）。
  - Phase 13 の両ブランチ固有テスト: `SpontaneousSpeechGateContractTest` 5 件（32 ベクタ parity、安全ガード、LEGACY/SHADOW、**24 時間仮想**ベンチ）、`DeepSeekContextBridgeContractTest` 4 件、`SpontaneousSpeechIntegrationTest` に 4e の 7 テスト内容を統合。すべて成功。
- **主要な既存回帰:** `Stage8AdoptionPolicyTest` 3 件、`Stage7AdoptionPolicyTest`、`PerceptionConflictAbstentionTest`、`VictoryTearsPolicyTest`、`EmbodiedBodySafetyTest` / `EmbodiedBodyPerformanceTest`（24h）/ `EmbodiedBodyScenarioTest`、`Phase12CoViewingLongRunTest`、`Phase13CognitiveCompanionTest`、`RuntimeBudgetTest`、`Store`/privacy 系を含む全 119 クラスが成功。

## 2. Python / Java parity・スキーマ検証

| 検証 | コマンド | 結果 |
|---|---|---|
| 22 特徴量 parity | `python engawa/tools/phase14/feature_parity_reference.py` → `FeatureParityTest` | 21/21 ケース、最大誤差 0.0000000（`feature_parity_vectors.json` 再生成済み） |
| ハイブリッドポリシー parity | `python phase14_parity_extend.py`（56 ベクタ）→ `HybridSpontaneousSpeechPolicyTest` | 56/56 一致（Java 7/7 テスト成功） |
| 32 ベクタ蒸留ゲート parity | `SpontaneousSpeechGateContractTest` | 32/32、最大誤差 1e-4 以内 |
| SHADOW JSONL 公式検証 | `python spontaneous-speech-gate/evaluation/shadow_spec_validate.py engawa/app/build/phase14/shadow_sample.jsonl` | `{"total": 5, "invalid": 0, "errors": []}`（Java が書いた実ファイル） |
| データ分離ハッシュ | `manifest.json` と `Get-FileHash` | tuning `94b401f9…a15`、final `d74c01c0…43f` 一致（2,500 行ずつ） |
| 音響欠落 | `final_eval_audio_dropped` | Hybrid Acc .8576 / F1 .8535、重要見逃し 0、quietFP 0/720（詳細 `SPEECH_POLICY_EVALUATION.md`） |
| 感情競合 | final `conflict` / locked `conflicting_emotion` | Hybrid Acc .832 / .826（legacy .298 / .306、MLP .794 / .756） |
| 停止/削除/同意撤回 | `ShadowEvaluationLogTest`、`Phase14DeviceTest.developerModeSwitch...`、コード確認 | SHADOW ログ・カウンタは `setDeveloperMode` / `Store.clearAll` / `observe` OFF / 数値ログ OFF / `onDestroy` で消去。※PS-02/03 のメモリ削除問題は別途残存（§5） |
| SHADOW 副作用ゼロ | `SpontaneousSpeechIntegrationTest`、`SpontaneousSpeechGateContractTest`、`Phase14DeviceTest`、`Phase14LongRunTest` | legacy 決定不変、Gate 不変、OCC `peek` 不変、SHADOW の身体/API 配送拒否、カウンタのみ、ログは数値のみ |

## 3. Lint・ビルド・APK

- **`lintDebug`:** **0 errors / 40 warnings**（既存バックログと同数。ClickableViewAccessibility 5、DefaultLocale 12、RtlHardcoded 1、SetTextI18n 11、UseCompatLoadingForDrawables 1、UseSwitchCompatOrMaterialCode 7、ViewConstructor 3）。新規エラー・新規警告なし。
- **`assembleDebug`:** 成功。`app/build/outputs/apk/debug/app-debug.apk`
  - サイズ **108,870,533 bytes**
  - SHA-256 **`56acb4149098968ce8f6e3e47ace3fc34226750bc7f9ac6274f0d152a368f841`**
  - 検証済みコピー: `C:\Users\junca\AppData\Local\Temp\opencode\phase14\verified_apk\Engawa-0.6.0-phase14-debug.apk`（同一 SHA-256）
- **`assembleDebugAndroidTest`:** 成功。`app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk` 2,230,406 bytes、SHA-256 `2a1cc8192d82b24ac7e6959b5a0734217159c29250db69e95f17e117e9c080b7`。コピー: `...\verified_apk\Engawa-0.6.0-phase14-debug-androidTest.apk`。
- **Release コンパイル:** `:app:compileReleaseJavaWithJavac` 成功（署名・release APK パッケージングは未実施。debug ビルドのみ検証 APK）。
- APK は `.gitignore` の `**/build/` 配下でリポジトリにコミットしていない（ローカル成果物と SHA-256 を記録）。

## 4. Android 15 エミュレーター検証（IT-01 一部）

- **競合確認:** `adb devices` で `emulator-5556`（AVD `MuseCI10`、Android 15 / API 35、`sys.boot_completed=1`）のみ。トップはランチャー、`dev.muse.plus` プロセス・instrumentation プロセスなし、他 Gradle テストワーカーなしを確認してから使用。使用前にパッケージの既存状態を確認し、テスト後に SharedPreferences・ログファイルを復元するテスト設計（`Phase14DeviceTest`）。
- **インストール:** 最終 debug APK と androidTest APK を `adb install -r -t` でインストール成功。
- **実行結果（計 24 テスト、失敗 0）:**
  - `dev.muse.plus.Phase14DeviceTest`（**3/3 成功**、2.178 s、最終 APK で再実行）: SHADOW 数値ログのファイル生成・17 キー検証・2,000 件上限・`clearAll`、実 Store での SHADOW `observe` 配線と LEGACY 不変、`setDeveloperMode` と `Store.clearAll` によるカウンタ/ログ/prefs 消去。
  - 既存回帰 14 件成功（18.269 s）: `ConsentDeviceTest`, `StoreTest`, `Phase13CognitiveCompanionDeviceTest`, `Phase12PersonalCompanionDeviceTest`, `ActivityTest`, `PerceptionTest`。
  - 既存回帰 7 件成功（5.322 s）: `Phase10MemoryDeviceTest`, `Phase11MemoryStage2DeviceTest`。
- **未実行:** 全 androidTest スイート、長時間ソーク（`ContinuousSoakTest`, `Phase10LongHorizonDeviceTest`, 30 分 embodied トライアル等）、実機 Motorola edge 40。エミュレーターは CPU 仮想環境であり、実機の電池・発熱・レンダリング性能・実再生音/DRM・センサー入力の代替にはならない。

## 5. 既知の失敗・未達・残存不具合（隠さず記録）

1. **プライバシー High 3 件は未修正:** PS-01（`Rules.confidential` キーワード限定・生 PII が観測/記憶/API に到達し得る、DeepSeekContextBridge は production 未使用）、PS-02（episodic DB の非同期消去が kill で失われ復活し得る）、PS-03（wipe 後 `saveNarrative` が work/bond/predictions を再作成し得る）。`fix/privacy-audit-high3` 不在のため監査・残存リスク明記で代替（`SHADOW_PRIVACY_REPORT.md` §5）。PS-04/07 も残存。
2. **Stage 8 モデル未実装:** UT-01/02/04（S8-CNN 推論・4ch 前処理・HGB8 200 特徴/木評価）は重み・実行基盤・抽出器が非同梱のため未実施。production は `visual_event_score=0`、HGB8 は常に無効で legacy `SCENE_CUT` fallback のみ。`evidence_duplicate` は production で `false` 固定、残予算分数は未提供（-1→1.0）。UT-12 は Stage 8 のイベント発行経路がなく対象外。
3. **ハイブリッドポリシーは封印候補:** 製品経路から未呼び出し・`DISTILLED` 到達不能。`original_test_clean` / `audio_dropout` と教師データでは Accuracy/Macro-F1 が MLP+guard より低く（例: clean .9655/.9556 vs .9750/.9682）、重要見逃し 0 とのトレードオフがある。合成データのみで実機・実利用の検証なし。
4. **身体反応の限界:** final の最大連続同一クリップは 2 まで改善したが、最大連続同一ヒントは 60（game）。locked 5f7 は study イベント 0 件で game/video が目標外（参考値）。活動別目標は設計仮説で、実機での自然さ・飽和・ユーザー体感は未検証。スケジューラは封印候補（DISTILLED 未解禁）。
5. **SHADOW ログの保持期間はファイル単位:** 壁時計時刻を保存しないスキーマのため、7 日判定は `lastModified` ベース。レコード単位 TTL は未実装（通常は停止で全消去される）。
6. **実機未検証:** Motorola edge 40 未接続。実機性能・電池・発熱・長時間連続・実再生音キャプチャ・DRM・実 YAMNet/ASR 分布校正・人手評価は未実施。エミュレーター試験は CPU 仮想環境の範囲。
7. **リリースビルド:** release の Java コンパイルのみ確認。release APK の署名・パッケージング・実機起動は未実施（本リポジトリの署名手順・秘密鍵に触れていない）。
8. **その他:** 全 instrumentation テストは未実行。Stage 8 の `HgbScreenChangeModel` / `Hgb7Shadow` は既存のまま。`RuntimeBudget` 自体は変更していない。

## 6. 再現手順（要約）

```powershell
$env:ANDROID_HOME = "C:\Users\junca\AppData\Local\Android\Sdk"
cd C:\Users\junca\AppData\Local\Temp\opencode\phase14\engawa
.\gradlew.bat --offline :app:testDebugUnitTest :app:lintDebug :app:assembleDebug :app:assembleDebugAndroidTest :app:compileReleaseJavaWithJavac --console=plain
# 特徴量・ハイブリッド・身体評価（CPUのみ）
cd tools\phase14
python feature_parity_reference.py
python phase14_parity_extend.py
python phase14_policy_eval.py
python phase14_embodied_eval.py
# SHADOW スキーマ検証（テストが app/build/phase14/shadow_sample.jsonl を生成）
python ..\..\..\spontaneous-speech-gate\evaluation\shadow_spec_validate.py ..\..\app\build\phase14\shadow_sample.jsonl
# エミュレーター（競合確認後）
adb -s emulator-5556 install -r -t app\build\outputs\apk\debug\app-debug.apk
adb -s emulator-5556 install -r -t app\build\outputs\apk\androidTest\debug\app-debug-androidTest.apk
adb -s emulator-5556 shell am instrument -w -r -e class dev.muse.plus.Phase14DeviceTest dev.muse.plus.test/androidx.test.runner.AndroidJUnitRunner
```

`phase14_policy_eval.py` の再実行は評価 JSON・parity ベクタを再生成する（凍結パラメータ・乱数固定）。既存 `spontaneous-speech-gate/` 配下は読み取りのみで書き換えない。
