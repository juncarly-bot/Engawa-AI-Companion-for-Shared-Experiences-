# Stage 7 データリーク・独立性監査（DATA_LEAKAGE_AUDIT）

## 1. 実験別の分割と独立性
| 実験 | 学習（dev/train） | 検証（閾値校正・選択） | 新規独立評価 | 独立性の確認 | 残る注意・循環性 |
|---|---|---|---|---|---|
| 検出器・追跡・ReID | MOT17 train `02,04,05,09,10,13` GT（ReID 22,257クロップ・427 ID、ID分割でtrain 19,005/363、val 3,252/64）。YOLO11s-FTは同6シーケンス奇数フレーム2,162枚。`MOT17-11`は**学習に不使用** | `MOT17-10`/`13`（Stage6評価済み=開発用）。検出F1閾値、ByteTrack score_highスイープ、ReIDギャラリー閾値/age、BoT-SORT選択、最良検出器選択に使用 | **`MOT17-11-FRCNN`**（Stage7で初評価、900フレーム・75 ID・GT 9,436箱）。全閾値・追跡器選択を固定して評価 | 学習/評価で**シーケンス・人物ID・フレームが完全に別**。11のGTはReID学習・YOLO学習・閾値選択に不使用 | MOT17は同一データセット内の別監視映像。公開FRCNN検出はMOT17向け学習済み（ドメイン内）。test 11の閾値転移リスクは残る。GT検出上限はStage6値のみ（診断用） |
| 実ゲーム画面理解 | 実オープンソースゲーム**開発3タイトル**（SuperTux, Hedgewars, Minetest）のOCR-proxy HUD数値変化ラベル。視覚モデルはMobileNetV3-small特徴＋フレーム差分 | 開発3タイトル内で単一フレームMLP/GRU/Transformerを学習し閾値を校正（title単位ではなくサンプル分割のため、 dev内チューニング） | **未見2タイトル**（0 A.D. 2本、SuperTuxKart 1本）。学習・閾値校正後に固定評価 | タイトル・映像・ジャンルが分離。testタイトルのOCRラベル・映像は学習に不使用 | ラベルは**OCR由来の自動proxy**（人手GTでない、OCRノイズ・見逃しを含む）。ゲーム動画は6本（計19.4分）で統計的厚みは薄い。視覚モデル評価はOCR-proxyに対する一致度であり意味的正解性能ではない。Stage6合成ゲームは結果に混ぜていない |
| 画面変化HGB・軽量MLP | **OLD映画3本**（bbb, tos, ed、33.07分）の2fpsフレーム＋ffmpeg scene>0.25 proxy参照。v2合成イベント（通知/字幕/HUD/パン/ズーム/スクロール）の**OLD映画クリップに注入**した学習標本。MLP蒸留もOLDのみ | OLD映画フレーム・F1最適閾値（F1はOLD内、合成イベント閾値はOLDの映画F1+合成recall目的） | **NEW映画5本**（sintel, spring, cosmos, spritefright, agent327、49.07分・未見）。NEW映画フレームに対するproxy参照評価＋NEWクリップへの合成イベント注入（テスト） | 映画単位で完全分離（学習はOLD3本のみ、NEW5本は特徴抽出・評価のみ）。合成注入は学習・テストで別クリップ | 参照カットはffmpeg scene>0.25の**機械支援proxy**で人手GTでない（学習特徴と同系シグナルの循環性）。合成イベントはテンプレート描画・幾何変換であり、実際の通知/字幕/パンの人手アノテーションではない |
| 音響イベント（Conformer・教師ヘッド） | ESC-50公式**fold1-2**（800実録音）＋人工混合（fold1-2のみ、clip単位） | **fold3**（400、Stage6学習歴あり=開発用）で閾値・デコード選択（per-vocab閾値、smoothing、hysteresis、予測校正式選択） | **fold4-5**（800clean実録音＋Stage6同一seed607混合285本）。Stage7学習に不使用 | 公式fold・クリップ単位で学習/検証/テスト分離。混合は各プール内のみで構築。AST/CLAPはzero-shot〜公開AudioSet事前学習（ESC-50教師なし） | fold3はStage6学習に使用歴があるため厳密には未見でない（Stage7の閾値校正のみに使用）。混合は**人工混合物**（実同時収録でない）。AST/CLAPの事前学習にESC-50類似データが含まれる可能性は排除不能 |
| ASR・音声強調 | 事前学習Whisper/faster-whisper/DeepFilterNet/Demucs/SenseVoiceを**追加学習なし**で使用。選択ロジックもdev FLEURSで設計せず固定（同一方式で比較） | Stage6のFLEURS ja dev 40本は**開発用（既知）**でありStage7の主評価に不使用 | **FLEURS test split**（新規：ja_jp/en_us/cmn_hans_cn各16クリップ、test.tsv等間隔抽出・未使用）＋BBB映画BGMの人工混合（clean/SNR10/5/0）。全方式同一音声 | test splitはStage7で初取得・学習/選択に不使用。SNR混合は決定的オフセット | 公開事前学習モデルのためFLEURS testが事前学習に含まれた可能性（汚染）は排除できない。FLEURS dev（Stage6）を使った方式選択は行っていないが、Stage6でWhisper-small・U-Net等の知見は既知 |
| 時間的世界モデル | テンプレート生成dev 30シナリオ600問（seed 7101系・dev固有名詞/属性プール） | dev上でGRU/Transformer学習（model選択なし、固定アーキ・70エポック）。構造化ルールは設計のみ | test 12シナリオ240問（別seed・別固有名詞/属性プール） | dev/testでシナリオ・固有名詞・属性値・seedを分離。**QA正解は生成器の隠れ状態**でモデル回答不使用 | 合成テンプレートの意味事実であり実映画の人手意味QAではない。ルールはスキーマに厳密一致するため天井1.0（過度に易しい可能性） |
| 保留判断v4 | 公開Stage2パイロット272（既知・回帰用）＋v4 **dev**構築195問（seed5101・devプール）。ルール設計・デバッグに使用 | v4パラメータはv3凍結値＋事前固定スキーマ規則（評価での閾値調整なし） | v4 **test**構築195問（seed6202・別プール/属性）。凍結v4で1回評価 | dev/testでテンプレート固有名詞・属性プール・seedを分離。v2/v3/v4に同一テスト入力 | 構築セットのみで人手ゴールド・封印評価でない。answerable期待値は生成器隠れ状態。v4ルール開発時にdev失敗を確認して一般則を1点修正（類似イベント規則のentity_ids条件） |
| 連続統合試験 | — | — | 7本のCC-BY映画タイムライン（78.3分）先頭15/30/60分（60分は実映画の連結、ループなし）。real-time 15分は壁時計900秒ペーシング、offline 15/30/60は無ペーシング | 典型例: `MOT17-11`・NEW映画5本・ESC-50 fold4-5・FLEURS test・v4 testはStage7学習/選択に不使用 | 音量・イベント閾値（HGBはOLD選択済み、音響0.6は固定）は調整していない。統合試験はスループット/整合性の検証で精度評価ではない |

## 2. 未来情報・時間制約の検証
- 世界モデル全QA（dev 600＋test 240＝840問）で、各ソルバー入力の可視イベントに `available_ms > now_ms` または `media_ms > cap_ms` は **0件**（`results/world_model_s7.json` の `future_leak_check`）。遅延観測（media過去・available未来）を含むシナリオでも質問時点前に利用不可。
- ASRのBGM混合・音響混合・ゲーム学習/評価・画面変化OLD/NEWはclip/film/title単位で分離し、同一クリップの学習/評価重複なし。

## 3. 禁止事項・境界
- **Astra封印データ・正解・非公開素材へのアクセスなし**。封印評価・封印閾値調整は未実施。
- Stage6で凍結したreaction/rememberモデル（Stage3/5由来）はStage7の本番判断・学習・データ拡張に不使用。Stage5/6成果物はread-only参照。
- 生メディアは非コミット。Android本体・main・Stage1〜6ディレクトリは未変更。
- 有料API・追加課金なし。GPUはColab T4のみ。
