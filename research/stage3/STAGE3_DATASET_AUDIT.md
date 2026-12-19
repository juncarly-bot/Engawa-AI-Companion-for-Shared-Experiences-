# データ監査　公開開発版

**構築・検証済み456問。封印0問。** 目標64作品の達成は宣言しない。公開データは41の評価単位、17の便宜的カテゴリを持つ。40問を備えた単位は9。うち8つは同一生成系列、1つは混成録音。独立した長時間の32開発作品、32封印作品、16の独立した時系列ジャンルには届いていない。

|区分|構成|短答／保留|評価可能範囲|
|---|---|---:|---|
|real_static_art|Metの実作品32点、8分類。各2問と保留1問|64／32|単一画像の形、色、位置、文字。連続映像・長期記憶の分母から除外|
|synthetic_environment|自作8シナリオ、各15イベント40問|256／64|時刻、状態、表示と音、訂正、行動制約。同一の規則・構図・設問を共有|
|recording_composite|英語朗読5章・3話者の30断片と重畳1件をまとめた1課題|32／8|発話内容、時系列、話者交替、重畳。自然会話ではない|
|合成テキスト単体・実ゲーム録画・実会話|独立した評価単位なし|0／0|未測定。合成環境の説明文も実録扱いしない|

### 取得と権利

STAGE3_PUBLIC_MANIFEST.json は開発専用。work は評価単位のID、file は再構築時の名前、sha256 は正解を含む生成ファイル全体。個別素材の出典は以下。外部ファイルの権利は各配布元条件に従う。モデル訓練には使わない。

* art_sources.json は Met Collection API の個別 objectID、タイトル、画像URL、取得日時UTC、原画像SHA-256を収録。[Open Access](https://www.metmuseum.org/about-the-met/policies-and-documents/open-access) の CC0 表示と各オブジェクトの isPublicDomain=true の両方を確認。The Metropolitan Museum of Art 提供。画像を縮小しPNG化。既存キャッシュの権利情報は取得時のスナップショット。再取得時はフラグとURL、ハッシュの不一致で停止する。
* audio_sources.json は各FLACの話者・章・発話IDを含むパス、取得日時、SHA-256、改変、条件。LibriSpeech (c) 2014 by Vassil Panayotov, [OpenSLR 12](https://www.openslr.org/12/), [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/)。LICENSE.TXTも確認。test-clean.tar.gz のSHA-256は 39fde525e59672dc6d1551919b1478f724438a95aa55f874b576be21967e6c23。配布元MD5とも一致。Boarded Up House、Journey to the Interior of the Earth、The Force of Blood、Weapons of Mystery、Alice's Adventures in Wonderland の一部を選び、PCM化、一部を等振幅で混合。英語書き起こしから質問を作った。録音内容・話者について独立した聴取校正は未完了。広く使われる既存test-cleanであり、モデルにとって未知とはみなさない。
* scenes.tsv と build.py はこの評価用に作成。外部画像・音源の混入なし。自作データへの新規ライセンス付与はしていない。原本の公開範囲は研究リポジトリに従う。sample は合成8件の生成済みコピー。外部原素材、再配布不可のデータ、秘密の評価内容はGitに含めない。

### 品質と不足

目視した縮小画像と資料に基づく初版。設問と正解は独立した二重人手注釈を受けていない。色名、方向、訳語、暗示的な話者、許容解の網羅性に再確認が要る。特に正解不明の理由を、人が実際に知り得ないのか文脈不足なのか区別して再点検する。実作品の3問を類似質問で40問に膨らませない。公開用の台帳と素材を封印群へ移さない。正式評価には別の許諾済み連続素材、独立した出題と裁定、アクセス制御が必要である。
