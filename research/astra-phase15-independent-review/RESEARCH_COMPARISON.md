# 系統別の境界

extract.sh で同じパスを別の木へ展開した。CPUは状態更新と削除フックを読める参照実装。GPU計画版は合成分割・FTS・特徴採点と小型重みを提供。GPU割当不可で大型教師比較は欠測。両者のRecall、会話品質、時間を横並びにして順位付けしない。

|基点|根拠|扱い|
|---|---|---|
|9b9745e|CompanionMemory.search/promptContext、Store.related|既定LEGACYを維持、Stage3を比較の軸に残す|
|83cbfe0|psmlab memory/humor/personality/reflection|削除依存辺、拒否履歴、意見上限だけ移植候補|
|fa72c5b|results、models/exported、scripts|線形モデルは研究保留、oracle採点の製品化不可|
|5f7cd87|ADOPTION_EVALUATION_REPORT|Phase12由来の627パラメータ候補。Phase14実装へ旧ファイルを上書きしない|
|505e3eb|AUDIT_REPORT、API_COST_AUDIT|旧10dacabのPS指摘を現行ソースで再確認。旧実機値の転用禁止|
|23bd0be|INTEGRATION_HANDOFF RR-01〜03|同じPhase14への削除・API経路修正を先行|
|7b54684|stage8/END_TO_END_REPORT|制御注入・模擬ライブ。知覚信号は時刻付き特徴のみ、自然な笑いの正解にしない|
