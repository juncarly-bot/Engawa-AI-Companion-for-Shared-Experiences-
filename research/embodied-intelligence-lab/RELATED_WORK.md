# 既存技術から選んだ機構

一次資料のうち Motion Graphs は著者ページ、SpringForce は公式仕様を確認。DOIリンクはCrossrefで題名を照合した書誌参照で、各論文の実験再現や全文精査は行っていない。以下の採否は本研究の判断。

|系統と参照先|採用部分と見送り理由|
|---|---|
|身体性対話エージェント [Relational agents](https://doi.org/10.1145/365024.365304)、SAIBA と [BML](https://doi.org/10.1007/11821830_17)|意図、行動計画、実現を分離。発話準備、開始、終了を同期点として共有。端末にXML実行系を追加しない。長期の親しみは別途人手評価する。|
|[Statecharts](https://doi.org/10.1016/0167-6423(87)90035-9)、[BehaviorTree.CPP](https://github.com/BehaviorTree/BehaviorTree.CPP)|上位の停止・休止を通常動作より優先。行動木の再走査で同一結果を再生しないようイベント単位の履歴を持つ。少数の優先度を固定して監査可能にした。Utility AI の効用重みを自然さの正解なしで最適化する方法は見送る。|
|[Motion Graphs](https://research.cs.wisc.edu/graphics/Gallery/kovar.vol/MoGraphs/)、[Godot](https://github.com/godotengine/godot)|クリップと許容接続を分ける考え方を採用。WebPには骨格や接地ラベルがないので姿勢距離による自動接続や骨格ブレンドは使わない。接続候補は台帳、実行列は手設計。|
|[Lasseter](https://doi.org/10.1145/37402.37407)、[SpringForce](https://developer.android.com/reference/androidx/dynamicanimation/animation/SpringForce)|予備動作、追従、二次運動を強度包絡と減衰振動で表す手続き型制御。画像間は既存の不透明度遷移を維持。物理ライブラリの追加なし。|
|[情動と認知](https://doi.org/10.1016/j.cogsys.2008.03.002)、既存 Appraisal と EmotionContinuity|評価理論に沿い、同じ結果でも過去の緊張と再評価で系列を変える。Laban / Lawrence『Effort』の重さ・空間・時間・流れは強弱、方向、立上り、余韻を点検する語彙に限定。心理尺度や自動採点には使わない。|
|[視線の総説](https://doi.org/10.1111/cgf.12603)（二次資料）|共同注意と対話の切替を分ける。驚きは短い注目、悲しみはうつむき。顔を向け続けない間合いを設ける。画面の方向、物体位置、ユーザーの実際の注視は別物。|

距離を詰める表現は覗き込み候補に限定し、利用者との物理距離や感情を推論しない。各秒数は試作値であり論文由来の人間の標準値ではない。
