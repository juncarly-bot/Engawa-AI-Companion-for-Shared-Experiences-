# 作業順と競合管理

1. **P0、機能追加前**。9b9745eから修正単位で分岐。PS-01はRules.java:103の語句検知を補い、画面・手入力・取込・再検索・送信直前の数列/メール/電話/識別番号と対象アプリを検査。単独数列は確認まで自動保存・外送停止。privacy.txtは合成5形式を通しラベル付きだけ検出した単体試験。誤検出率も記録。
2. **PS-02/03**。Store.java:406、CompanionMemory.java:61,318の非同期消去を永続バリアで囲む。MuseOverlay.java:316,1989のsaveNarrative、画面消灯と停止時のflush、NarrativeMemory・EventTimeline・WorldModelSessionも予約時と保存直前にepoch照合。clearEpoch単体は再起動を跨げない。先行監査RR-01/02のkill試験を通すまで記憶統合禁止。
3. **P1**。SourceGraph、RecallView、topic vetoを機能別に追加。DBは追加表のみ、旧版へのダウングレード時も消去完了確認が必須。StoreとMuseOverlayはP0担当が先に確定し、その上へ小差分を積む。既存研究のディレクトリ同士のマージ禁止。
4. **P2**。HypothesisAdapterとExperiencePreferenceを追加。TruthMaintenanceLayer、StanceLedger、AdaptiveProfile側の更新担当を一本化。重複台帳は作らない。Phase14のHybridSpontaneousSpeechPolicyを維持。RR-03はAi.javaとdev.engawa.policy.DeepSeekContextBridge、SpontaneousSpeechIntegrationを一組で回帰。
5. **P3**。内部フラグp15_mode=OFF既定。SHADOWはdebugかつ同意下で既存スナップショットのみ読取。新規通信、発話、身体、記憶更新なし、数値集計のみ。受入後OPT_INは既存同意を前提に一つの追加選択で段階公開。拒否・停止・撤回で即OFF、未処理候補廃棄。安全修正はモード非依存。問題発生時はOFFに戻し消去バリアを維持。

各段階の完了条件は受入試験の該当行。既存研究のモデル4種はこの初版には載せない。
