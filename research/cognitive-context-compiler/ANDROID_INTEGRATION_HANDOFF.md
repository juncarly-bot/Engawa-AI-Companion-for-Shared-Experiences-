# Phase 11 以降への引き渡し
Context、Adapter、Envelope を純Javaモジュールとして扱う。Java 17 record、switch、List.of 等の利用可否を対象端末とdesugarで確認する。Bench、Phase、データ・ラベルは製品に含めない。設計フラグは全て既定off。製品には未適用。

1. contextShadow で AutonomyHost 350付近と ChatPanel 232 の文字列化前に、CompanionMemory・EventTimeline.visible・WorldModelSessionから候補スナップショットを作る。現作品のメディア上限を渡し、視聴位置不明なら未来混入の恐れがある系列を外す。プロフィール・同意・作品世代を分ける。端末の関連度をE.relevanceにセット。評価用2文字一致は本番検索の代替にしない。
2. contextGuard で phase11.patch の ApiCostGate.acceptContext を最終送信前に使う。これは追加判定メソッドだけの差分で自動接続されない。現行のmayCall・同意・通信・課金ゲートを保つ。無効時は既存経路。世代や同意の失敗時は旧プロンプトにもフォールバックせず送信中止。
3. contextRankE は compile(...,'E',1024,null) のシャドー比較から。固定人格は PersonalityPromptAssembler.baseSystem を使い、モード別ルールと共に必ず予約する。Envelope.prepare の既定は研究用Gのため、Eを有効にする前に選択モードを明示注入し同じ予算を差し引く。Envelope.send のnowは採取スナップショットの照合値。遅延中に期限を越えたら再生成する。
4. contextIdeas は ReflectionTiming を通った自発入力だけ。利用者質問は別経路で回答する。身体のみなら Motion を d186021 Scheduler.Event へフィールド順に渡す。表示側が熱・発話・停止の最終判断を持つ。
5. contextDelta は同一履歴の存在を保証できる接続に限る。通常は完全構築。contextImages は別同意とマスク処理を実装するまで無効。撤回・異なる利用者・引用違反が1件でもあれば該当経路を停止し、保留行とセッションを失効する。

回帰条件は bash run.sh、実機の画面巻戻し、停止中の遅着、設定変更、口調混同、同名、質問と自発の同時到着。候補パッチは一時複製で適用とコンパイルと6条件の確認まで。Gradle、実機、DeepSeek接続は未実施。
