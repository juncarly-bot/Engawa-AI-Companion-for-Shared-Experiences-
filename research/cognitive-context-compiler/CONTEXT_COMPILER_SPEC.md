# 入出力と責務
Context.java・Adapter.java・Envelope.java は Java 17 標準ライブラリのみ。推論・検索・学習・通信を行わない。上流が選んだ候補を表示と考察へ割り振る。1インスタンスは同意範囲、人格、利用者、作品、観測セッションごとに分離する。

## レコード
E の id は不透明な evidence_id（スコープ内一意）。time は事象のtimestampまたは媒体ms、available はその記述全体が初めて使える available_ms、expires は期限（0は無期限）。time と cap、available と now・expires はそれぞれ同じ時計で比較する。端末のuptimeと暦時刻を混合しない。過去の共同体験は現在の映像とは別に閲覧済み区間を判定し、入力側で共通軸へ写す。

- kind は視覚、音、OCR、ASR、人物、物体、関係、状態、原因、伏線、疑問、予想、意見、感情、訂正など。src が provenance。world、timeline、memory、user、self、knowledge、teacher は別系列。本人の発話とEngawaの意見を同一行にしない。
- type は fact / inference / hypothesis。一般知識は src=knowledge で別表示し、既視聴を裏付ける証拠にしない。未来のあらすじを含まない知識だけを上流で許可する。conf、importance、relevance は信頼、重要度、問い合わせへの関連度。原則0–1。link は同一スコープの関連先IDを1件。複数の競合説は別行で保持。現実装は一段の接続を重くする。推移的な因果推論や人物同定は上流の責務。
- validity=valid のみ。後着、未来媒体、失効を順位付けより前に除く。撤回および派生行の無効化は上流で確定し、古いスナップショットを破棄する。IDと本文を切り離して並べ替えない。

## 実行
Adapter.change で新世代を開く。depth で複雑度を決め、plan に Request と候補を渡す。直接質問は回答経路へ、自発は Ideas で感想・関連・因果・伏線・予想再評価・意見・共同体験・学習を選ぶ。直近64キーの同一目的・正規化本文を60秒抑止。発話中等は defer を返す。時刻を更新して再評価するキューはホスト側。watch は静観、body は身体だけ。Motion は d186021 の Event と同じフィールド順。上流に位置証拠がない例では方向0。表示要求は同意と熱制御を通す。

Packet は固定prefix、目的・質問、選択行の順。各行は ID | 時刻 | 出所 | 種別 | 確度区分 | 信頼度百分率 | 本文。改行・縦棒・逆斜線をエスケープ。上流の採点値は送らない。Envelope.prepare は人格を加えた予算で再構成する。出力契約は {"claim":"…","evidence_ids":["r1"],"uncertain":false}。validate は存在・本文一致と推測の断定を検査。引用なしは不確実表示のみ許可。意味の含意、JSON解析、捏造された本文の真偽は検証しない。
