# Stage 8 研究計画 — Active Perception, Temporal Scene Understanding & Reliable Multimodal Learning

- ブランチ: `research/active-perception-stage8`（起点 `research/multimodal-stage7` 固定コミット `3c7b11402918d754f870baec31c1290b8d9d4330`）
- 参考: `research/long-video-teacher-lab` `669436f50eaf28488fe5e989f98cbc404ee7902d` / `research/episodic-memory-relationship` `49727d0` / `research/personality-conversation-lab` `251edd1`
- 保存先: `research/real-world-cognition-lab/stage8/`
- 計算資源: Colab T4 1セッション `engawa-s8` を基本。開始残高 **112.42 CU**（2026-12-19 10:39 JST 頃、`usage`: Active 0 / rate 0.00/hr / `sessions` 空を確認）。消費上限 **35 CU**、最低予備 **28 CU**（残高 ≥ 77.42 CU を維持）。有料API 0、Astra 封印データ 0、端末内汎用LLM 不採用、PC連携/VOICEVOX 対象外。
- 規律: 実測 / 研究試作 / 代理評価 / 推計 / 未検証 / 未実施 を区別。教師自動ラベルを人手GTとして扱わない。生メディアは通常リポジトリに保存しない（取得URL・ライセンス・SHA256・用途を記録）。失敗も記録。学習後は重み→設定/seed→検証出力→指標→特徴量→変換→変換後検証の順で保存し、再ロード照合する。

## Phase 0. Stage 7 / Long-Video 再監査（CPU、ローカル）
- Stage 7 `results/SHA256SUMS.txt` 157件を全件再計算。主要数値を JSON から再計算し報告値と突合:
  HGB7 重要イベント macro recall 0.4389（notification .3667 / subtitle .550 / hud .400）、追跡 test11 IDF1 .5323 / IDSW 36 / 再登場 .440、Conformer-lite event P .4466 / R .5175 / onset .454s、SenseVoice ja SNR0 CER .0786、保留v4 test reject micro .9858 / macro .9917 / answerable .963、世界モデル、統合、Android 量子化。
- Long-Video Teacher Lab (`669436f`) の生評価JSONから字幕効果 **+17.78pt**、音響タグ **−2.22pt** を再計算（136件のSHA256も検証）。
- 蒸留MLP重み復元の監査: `s7_frame_mlp80.pt` SHA256 `c49dd7…` は復元記録と一致するが、元の学習済み重みは復元不能。復元は同一コード/seedの再学習。NEW映画指標は元実行の値であり再計算不能。
- 量子化の破綻: frame MLP dynamic INT8 F1 .7748、static INT8 **F1 0.0**、QAT 環境エラー。原因・再現条件を記録し、Stage8 で適切な校正・QAT/プルーニングを再検証。
- データ漏洩の監査: Stage 7 の ReID fine-tune は dev 10/13 を含む6系列で実施され、dev 評価が楽観的だった。Stage 8 は ReID を 02/04/05/09 のみで再学習し、dev 10/13・test 11 を完全未見化。Stage 7 YOLO FT は dev を含む6系列学習のため dev 結果は楽観的（test 11 は未使用）。Stage 8 は public FRCNN（dev に漏洩なし）も併記。
- 出力: `BASELINE_AUDIT.md`, `results/phase0_audit_stage8.json`。

## Phase 1. 評価データの改善（合法・公開・ライセンス記録、CPU/Colabデータ準備）
- 実映像 15作品以上・合計 3時間以上・複数ドメイン: Blender CC-BY 映画8本（Stage7 参照用）+ CC0/PD 映画 (`Sita Sings the Blues` 81.5分 2Dアニメ/音楽、`Night of the Living Dead` 95.7分 実写対話、`His Girl Friday` 88.2分 実写対話、`The General` 106.8分 無声、`Plan 9 from Outer Space` 78.3分) + Blender短編3本 + NASA教育3本（計19作品、実測合計 10時間超を予定）。各ファイルの URL、ライセンス、SHA256、尺、音声有無を `DATASET_MANIFEST.json` に記録（生メディア非コミット）。
- 実ゲーム: Wikimedia Commons のオープンソースゲームゲームプレイ動画 **11タイトル・13動画**（Stage7 5タイトル + 新規 Xonotic, OpenArena, Tux Racer, Red Eclipse, Gigalomania, Anarch、計 40.8分、ライセンスは GPL/CC BY/CC BY-SA/PD をAPIで取得）。
- 実録音音響イベント 5,000件以上: **FSD50K**（Zenodo 4060432 / HF mirror、200クラス、CC0/CC-BY 3.0 のみを選択、ライセンスはクリップごとに記録）dev 3,276 + eval 2,300 = **5,576実録音クリップ**（30クラス以上/200クラス、非商用 CC-BY-NC と Sampling+ は不採用）。ESC-50 2,000本は非商用研究用にStage7比較のため別枠。
- 独立意味理解QA 500問以上: **LongVideoBench validation 公開アノテーション**（CC-BY-NC-SA 4.0、研究用）から、Long-Video Teacher Lab が使った15動画を除外した未使用動画のみで **520問・212動画（10分以下229問 / 10〜60分291問）** を決定論的に選択。公開字幕 tar を利用。VMME 公開評価セット（研究用）からも音声付き動画24本・72問を fusion 検証用に独立選択。
- 人手ラベルが無い重要イベント・関係・ナラティブは「人手レビュー候補」をCSVで分離し、合成/制御イベントや機械proxyと明確に区別する。

## Phase 2. 視覚的注意・重要イベント検出（T4）
- Stage7 互換の制御イベント（notification / subtitle / hud_change、benign pan/zoom/scroll）を再生成し、Stage7 HGB7 JSONを同一ベンチで再評価。
- Stage8拡張制御イベント 17種: 重要8種（notification, notif_left, badge, popup, subtitle, subtitle_change, hud_change, hud_number — 小さな通知・アイコンバッジ・数値ポップアップ・字幕差し替え・HUD数値変化を含む）+ 良性9種（pan, zoom, scroll, flash, fade, blur, wipe, cut, natural）。
- 分割: 学習 bbb+tos（OLD）+ 合成クリップ、閾値校正 ed（OLD）、新規テスト NEW 5映画（Stage7と同一）+ クロスドメイン追加3作品（Sita 2Dアニメ、Night/HGF 実写）。
- モデル: S7-HGB7 / S8-HGB（200特徴）/ S8-CNN（差分マップCNN, 36k params）/ 因果窓MLP / TCN / GRU / 小型Transformer。教師アンサンブル（S8-HGB+S8-CNN）→ 生徒への蒸留。
- 評価: 重要macro recall/precision、良性誤発火、実映画 proxy F1 / 誤発火エピソード/分、Recall@3、選択フレーム率、閾値スイープの精度-計算量トレードオフ。目標（Recall≥.85, Precision≥.80, 誤発火≤1/min, Recall@3≥.90, 選択率≤15%）を同時達成する動作点を報告。制御イベントは合成アニメーションであり人手GTではないと明記。

## Phase 3. 能動的知覚（CPUシミュレーション）
- 固定間隔（0.5/1/2/4/8秒）、単純フレーム差分トリガ、既存 `AdaptiveTurbo`（Java論理の忠実移植: base 3000ms / burst 1200ms・5s保持 / static backoff 10–20s / min gap 1100ms）、学習動的ポリシー S8-ActiveGaze（不確実性確認・高変化確認・重要時のバースト+領域クロップ優先）を比較。
- 指標: 重要イベント見逃し率、Precision、追加観察回数、推定処理時間、推定API入力削減率（フレーム観察数比、Qwen3-VL-4Bの実測トークンから推定）、領域ターゲティング精度@1、実映画proxy cut recall / FP episodes/min。閾値は OLD calib のみで調整。コストは推定であると明記。

## Phase 4. 動的シーングラフ・追跡（T4）
- ReID を MOT17 train 02,04,05,09 のみで再学習（clean split）。GT ReID rank1/mAP を dev 10/13・test 11 で評価。
- 検出器: public FRCNN / Stage7 YOLO11s-FT（dev漏洩注記）/ WBF融合。dev 10/13 で検出閾値選択、test 11 は選択後に1回評価。
- トラッカー S8Tracker: カメラ運動補正（位相相関）、速度減衰、appearance融合連合、マルチプロトタイプReIDギャラリー。Stage6等価ByteTrack・Stage7風構成と比較。dev でグリッド探索し選択、test 11 で1回評価。IDF1/HOTA近似/IDSW/再登場/処理時間。
- 動的シーングラフ: 4実動画区間（映画2・ゲーム2）で YOLO11s COCO + IoUトラッカー → 人物間 near、人物-物体 interacts_with、トラック出現/退出、会話主体 proxy（推測ラベル）を Common Event 風 JSONL で出力。関係の人手GTが無いため P/R は未評価と明記し、人手レビュー候補60件を分離出力。

## Phase 5. 音声・音響イベント / ASR（T4）
- 音響: ESC-50（train folds1-2, val fold3, test folds4-5 + Stage7同一285混合 seed607）と FSD50K 実録音サブセット（dev 2,900 train/400 val、eval 2,300 test、200クラス、実録音2源混合400本）。教師 AST+CLAP 埋め込み→MLPヘッド（ESC 50 / FSD 200）、生徒 マルチタスク Conformer-lite 250出力（ESC+FSD）を、ハードラベル + 教師ソース確率を活動フレームへ割当てる frame-level 蒸留で訓練。
- 評価: 混合マクロF1、イベントP/R/onset（val校正デコード）、FSD実録音マルチラベル macro-F1/mAP、実録音混合、クラス別ECE/温度校正、未知音保留AUROC、笑い/ため息/驚き等の音響クラス別P/R（内心断定に使わない）。
- ASR: SenseVoiceSmall vs Whisper-small を FLEURS test の Stage7未使用64 clips/言語（ja/en/zh）、clean / BBB BGM SNR5/0 / FSD実録音ノイズSNR0 で再評価。Tears of Steel 公式英字幕区間（映画音声）でWER。ASR経路と環境音経路の分離、環境音保持（スペクトルサブ適用時の生徒Top1変化）を測定。実会話・日本語/中国語映画音声は未実施なら明記。

## Phase 6. 信頼度付きマルチモーダル融合（T4 + 構築シミュレーション）
- VLM QA（Qwen3-VL-4B）: VMME 音声付き新規24動画・72問で frames32 / 字幕のみ / frames32+理想字幕 / ASRのみ / frames32+実ASR / +生音響タグ / +信頼度ゲート音響タグ / +ランダム低信頼タグ（矛盾・ノイズ）を比較。理想字幕と実OCR/ASRを分離。ゲートで音響タグによる劣化を抑制できるか検証。
- 表現レベル融合シミュレーション: 実モデル出力（視覚モデル確率・領域変化・音響生徒のフレーム確率）を組み合わせた制御シミュレーションで visual only / subtitle only / audio only / vis+sub / naive concat / 信頼度閾値付き音響 / gated fusion / cross-attention / 時間平滑化を clean・missing・noisy・contradictory 条件で比較。

## Phase 7. 長編動画理解と教師蒸留（T4）
- QA-520（LongVideoBench val、独立520問）で Qwen3-VL-4B: frames32 / 字幕のみ / frames32+字幕（全520問）。100問サブセットで frames16 / frames64 / frames32+時刻 / adaptive32（シーン変化+均等）/ question-only（汚染対照）。
- 構造化イベント抽出: 5分チャンク・数値秒出力プロンプト・JSON変換/検証（スキーマ妥当率、イベント密度、圧縮率、字幕との根拠整合、人手レビュー候補）。ナラティブ/因果/伏線/予測/関係の小規模自作評価（汚染警告・対照条件付き、AI作問であり人手GTではない）と自由記述キーワード評価。
- 蒸留: 教師（アンサンブル→軽量時系列モデル、Qwen3-VL-4Bのフレーム重要度評価との相関・Top-k一致）を評価。教師出力のJSON妥当性だけでなく内容・根拠の正確さを評価し、限界を明記。

## Phase 8. Android向け軽量化（T4/Colab CPU、実機なし）
- S8視覚モデル（MLP/TCN/GRU/Transformer/CNN）と音響生徒（Conformer 250クラス）を ONNX FP32 / FP16 / 動的INT8 / 静的INT8（QDQ、実特徴で校正）へ変換し、**変換ごとに held-out タスク精度**を測定（CNNは実フレーム入力、音響は実メル入力）。
- 視覚MLPで 50%プルーニング+fine-tune、QAT（FX-QAT試行とSTE fake-quant）、TFLite FP32/dynamic INT8/full INT8（代表データセット）を実タスク精度で検証。
- 3構成バンドル（超軽量≤5MB、標準≤15MB、高精度≤30MB）を異なるファイル構成で構築し、各ファイルのSHA256・ライセンス・オペレータ・入出力仕様・前処理・fixtureを記録。Colab CPU速度はAndroid実機速度として報告しない。

## Phase 9. 統合評価（T4、オフライン/実時間）
- 実映画タイムライン（15分 Sintel、30分 His Girl Friday 先頭、60分 Night of the Living Dead 先頭）に制御イベント（視覚オーバーレイ・ESC音響イベント）を注入した instrumented ベンチで、
  フレーム取得→S8注意特徴+HGB→YOLO人物検出+IoU追跡→OCR（下部領域優先）→SenseVoice ASR→S8音響生徒→構造化イベント→世界状態/矛盾ルール→イベント記憶→保留v4（スクリプト質問20問）→反応候補（8秒クールダウン）を接続。
- offline と realtime（2fps実時間ペーシング）を区別。ステージ別平均/p95遅延、compute busy、最大backlog、ドロップ、CPU/RAM/VRAM、RTF、注入GTに対するイベント精度（視覚Recall/Precision、OCR字幕Recall、音響Recall/Precision/遅延）、v4の回答可能/保留正答、反応数/分を測定。未接続・代理入力（事前抽出音声バッファ等）を明記。

## 必須成果物
`RESEARCH_PLAN.md`, `PROGRESS.md`, `BASELINE_AUDIT.md`, `DATASET_MANIFEST.json`, `LICENSE_AUDIT.md`, `DATA_LEAKAGE_AUDIT.md`, `VISUAL_ATTENTION_REPORT.md`, `ACTIVE_PERCEPTION_REPORT.md`, `TEMPORAL_SCENE_GRAPH_REPORT.md`, `OBJECT_TRACKING_REPORT.md`, `GAME_AND_UI_UNDERSTANDING_REPORT.md`, `AUDIO_EVENT_REPORT.md`, `SPEECH_RECOGNITION_REPORT.md`, `MULTIMODAL_FUSION_REPORT.md`, `LONG_VIDEO_UNDERSTANDING_REPORT.md`, `TEACHER_DISTILLATION_REPORT.md`, `ANDROID_MODEL_HANDOFF.md`, `END_TO_END_REPORT.md`, `MODEL_COMPARISON.csv`, `ABLATION_RESULTS.csv`, `FAILURE_ANALYSIS.md`, `CU_USAGE.md`, `REPRODUCE.md`, `RESEARCH_STATE.json`, `FINAL_REPORT.md`, `results/SHA256SUMS.txt`、コード・重み・設定・fixture・失敗ログ。
