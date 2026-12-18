# Stage 5 最終報告 — 実作品縦貫パイプラインの統合検証と保留較正

- ブランチ: `research/integrated-real-world-stage5`（起点 `c40e1ae280a907b152b901c23eda1f1d2bd9ccea`）
- 保存先: `research/real-world-cognition-lab/stage5/`
- コミット: 主要成果物コミット **`6465f8a35eb126dca42e741bb49e190deb5dc763`（`6465f8a`）**。本ハッシュ追記と `results/SHA256SUMS.txt` 再生成のみのメタコミットが後続し、最終ハッシュは最終回答で報告する。
- 表記: **実測**（実際に計測）／**代理評価**（pseudo-GT・機械支援参照・構成混合物）／**研究試作**／**推計**／**未検証**／**未実施**を区別。合成・自動ラベル・同ドメイン単体ベンチを実作品性能として扱わない。

---

## 1. Phase 0 監査結果（CPU・0 CU）
1. **実本730日の数値3問（25/28）失敗原因**: 失敗は `botchan/num/千`、`botchan/num/零`、`kokoro/num/零` の3問。文字bigramトークナイザでは文中の「千山」等が bigram になり、**単一漢数字クエリ「千」「零」との語彙重なりが0**。正解チャンクはBM25スコア対象外（完全ランクNone）で、上位10件押し出しではなく**スコア0**。質問テンプレート語（含む/場面）だけに一致する無関係チャンクが上位を占めた。
2. **索引込み容量**: Stage4 の容量比 `.524` は `(active JSON 467,640B + archive gzip 213,887B) / 生JSON 1,299,777B = .5243` で、**salient-token索引は未算入**だった。索引は67ユニークトークン・916 postingsで、JSON **15,013B**／コンパクトバイナリ **4,481B**／Pythonメモリ推定 50,843B。索引込み容量比は **.5359（JSON）／.5278（コンパクト）**。メタデータは active 218,675B・archive 405,035B。**10,000チャンクへの線形外挿（推計）**: 生JSON 約10.38MB、active+gzip 約5.44MB、索引コンパクト 約35.8KB（JSON約120KB）、メモリ推定 約0.39MB、索引込み合計 約5.48MB。索引は10k規模でも1MB未満で軽量。
3. **蒸留 p>n 仮説の最終判定**: 教師v2ラベル500件のまま、30次元の出所非依存な構造・時間特徴＋強L2（C=0.01〜1.0）で再評価。sourceグループCV最高 **.4728（reaction）/ .4729（remember）**、old→new .15〜.51/.22、leave-one-genre-out平均 .34〜.44。目標 .70 に遠く及ばず、**$p/n$ 削減だけでは改善しない**。source間分布差・モデル生成ラベルの半自己整合性が主因と判定し、**蒸留重みの本番判断採用を正式に凍結（補助信号に限定）**。500→2,000件以上の拡張は引き続き停止。
4. **Stage4 CU 0.13差分**: Stage4 の内訳概算 1.71（0.31+1.05+0.13+0.22）と実総消費1.58の差0.13は、**0.13 CU（122.80→122.67）の二重計上**（「初期トラブル0.31」の中に0.18+0.13が含まれ、さらに別項目0.13を加算）。正しい一意内訳は 0.18+1.05+0.13+0.22=1.58 で残高差と一致。Stage4成果物は未変更、本監査ログに記録。

## 2. Stage4 から改善した能力（実測・代理の別記）
- **実映像の縦貫評価基盤（実測＋代理）**: CC映像3本（計約33分）で、シーン変化・VAD・CLAPタグ・YOLOS検出・自動QA 117問（answerable 87＋reject 30=25.6%）を同一時間軸で接続。Stage4の個別部品評価から一歩進み、実映像での破綻点を定量化した。
- **VADによるASRコスト削減（実測＋推計）**: Silero VAD は実映画音声の発話率 BBB .0229 / TOS .1306 / ED .2493（平均 **.1343**）、非発話の約86.6%を削減可能。RTF .0165〜.0172（CPU）。仮定単価でASR費用 60分 $0.36→**$0.0483（−86.6%）**、VAD＋適応フレーム選択で約$0.068/時間（実API費用は$0）。
- **WhisperのBGM被り耐性の実測**: FLEURS 40本＋実映画音SNR混合で、small は clean CER .118→SNR0 **.231**、base .263→**.435**、tiny .430→.798（T4）。clean値はStage4 L4と完全一致（再現性確認）。smallが最も頑健だがBGMでCER約2倍。
- **CLAPの実ストリーム限界の実測**: clean top1 .933→2音源重複 SNR0 **.438**／−6dB **.325**。onset検出は2秒窓・0.25秒ホップで検出率 **.083**、バイアス+2.9秒。単発呼び出し **56〜116ms/window**（T4、前処理込み）で、Stage4のGPU計算のみ6.4ms/clipとは別物。
- **保留較正と安全なPNG/WAVデコード（研究試作・ローカル実測）**: v2提出物で純stdlib PNG（輝度/RGB）・WAV（RMS/音量/尺）base64デコード、破損5種で例外なしフォールバック。salient完全一致ブーストでミニGT answerable id-hit@6 **.9655**、reject保留 recall **.7333**（自動生成reject）。Stage2公開パイロット＋証拠隠しrejectでは answerable id-hit .875・reject recall .275（保留の難しさを露出）。
- **実本記憶の更新・類似・削除**: 構築更新52件で新事実top1 **.8846**・stale .0577、実チャンク類似ペア44件で混同 **0**、削除20件＋gzip再読込で再出現 **0**。
- **ONNX/TFLite変換の実測**: 289次元線形モデルを変換成功。ONNX FP32 1,293〜1,299B／INT8-storage 498〜504B、TFLite FP32 2,188〜2,200B／dynamic-range INT8 1,808B。Colab VM CPUで0.008〜0.010ms/sample（**実機未計測**）。
- **Phase0監査**: 数値3問原因特定、索引込み容量の可視化、蒸留凍結の根拠、CU差分の解消。

## 3. 改善しなかった能力・未達成項目とその理由
- **実映像の画面変化検出**: 合成F1 .937 に対し、実映像（BBB校正→TOS/ED）は global MAE .726/.656、領域最大セル .652/.625、パン補正 .695/.663、dHash .357/.298。適応選択は選択率約10%でも precision .50〜.70、誤発火3.7〜6.5回/分。**人手カットGTなし・ffmpeg参照も機械支援**。
- **実映像追跡**: 合成 combined IDF1 .930 に対し、実映像45秒proxy-IDF1は combined **.304/.313/.239**（BBB/TOS/ED）、IoU単独 .290/.356/.296。TOS/EDではIoU単独がcombinedを上回る。pseudo-GTはYOLOS依存で循環的、人手ID GTなし。特徴込み処理 **40.6/71.6/36.5 ms/フレーム（T4）**。
- **CLAPの連続イベント理解**: 重複音源で top1 .44/.33、2秒窓onset検出率 .083、映画音声zero-shotタグは cow/crying_baby 等の誤り。映画ドメインGTなし。
- **ASRのBGM耐性**: SNR0でCER倍増（small .231 / base .435 / tiny .798）。実映画セリフのCER（人手書き起こし）は未実施。
- **世界モデル・予測**: 実映像のフレーム変化信号からの次1秒カット予測は leave-one-film-out で Brier .208〜.284（多数派 .108〜.163より悪化）、ECE .27〜.35。**合成世界モデルの高精度は実映像に転移しない**。意味的因果・伏線・予測の実作品評価は未実施。
- **保留較正**: 実本混合QAでreject recall .82だがanswerable回答率 .65と過剰保留。v2公開パイロット証拠隠しrejectは recall .23〜.28／過剰回答 .72超。**表層被覆率・salientだけでは保留できない**。
- **未実施**: 人手独立アノテーション（human_verified=0）、Astra封印評価、実ゲーム/2D UI/HUD、話者ダイアリゼーション・映画onset GT、AV意味融合、Android実機/AudioPlaybackCapture/AEC/電池/発熱、蒸留データ拡張（500件凍結）。ミニGTは117問で1280問統合QAではない。

## 4. 構築・使用した実メディアとミニGTの規模・ライセンス・人手検証範囲
- **実映像3作品（CC-BY、商用可・表示必要、Colab一時取得、生メディア非コミット）**:
  - Big Buck Bunny（3Dアニメ、CC-BY-3.0、596.42s、853×480、249,224,577B、SHA-256 `4deeba5c…13fac1`）
  - Tears of Steel（実写SF、CC-BY-3.0、734.17s、1280×534、372,178,639B、SHA-256 `efa9062d…8e8f`）
  - Elephants Dream（3Dアニメ、CC-BY-2.5、653.79s、426×240、47,065,346B、SHA-256 `fd6dc0e9…994c`）
- **ミニGT**: 参照カット324（ffmpeg scene>0.25、機械支援）、VAD発話区間数 13/83/93、CLAPタグ要約、YOLOS検出統計、**QA 117問（answerable 87／reject 30=25.6%: future 15・nonexistent 15）**。内訳: order 15、cut_fact 60、meta_fact 6、audio_fact 6。**すべて機械生成・機械支援**。
- **人手検証範囲**: **0件**（独立・単一著者とも人手ラベルなし）。`results/annotations_review_template.csv`（360行: cut 324、speech_segment 30、vad_summary 3、clap_summary 3）と `scripts/validate_annotations.py`（検証エラー0、human_verified_rows=0）を提供。人手レビュー後に `human_verified=yes` とする運用。
- 再利用実データ: FLEURS ja dev 40本（CC-BY-4.0、音声非保存）、ESC-50 2,000本（CC BY-NC 4.0、非商用、音声非保存）、公共ドメイン小説2冊。教師v2ラベル500件（モデル生成、人手ゴールドなし）。

## 5. 実映像での画面変化・適応フレーム選択・統合追跡の実測（特徴抽出コスト込み）
- **画面変化（2fps・160×90、閾値BBB校正→TOS/ED、参照=ffmpegカットは機械支援）**:
| 手法 | F1 BBB | F1 TOS | F1 ED | 選択率 BBB/TOS/ED | 非参照誤発火/分 |
|---|---:|---:|---:|---|---|
| 全画面MAE | .8458 | **.7260** | **.6557** | 11.0/11.8/7.7% | 2.41/5.48/3.67 |
| 8×8領域最大 | .7126 | .6515 | .6250 | 10.5/9.9/10.8% | 3.72/4.82/6.51 |
| パン補正MAE | .8473 | .6951 | .6631 | 11.7/12.7/8.0% | 2.92/6.54/3.85 |
| dHash≥20 | .5882 | .3574 | .2982 | 22.6/35.4/32.1% | 15.49/33.11/31.65 |
- **適応選択（領域最大セル）**: 選択率 10.48/9.88/10.78%、±1サンプル以内イベント捕捉率 .7705/.7647/.8916、Precision .704/.593/.497、Recall .721/.723/.843、F1 .713/.652/.625、誤発火 3.72/4.82/6.51回/分。
- **YOLOS-tiny COCO外ドメイン（24フレーム/作品、T4）**: 平均検出 3.21/6.33/4.00枚、人物検出 0.29/2.54/2.04枚、人物フレーム率 .167/.708/.500、平均確信度 .620/.636/.605。ラベルは COCO（アニメでbird/dog等混在）。**ドメインGTなし**。追跡時のウォーム済みYOLOSは 22.47/31.94/19.43 ms/枚。
- **統合追跡（45秒・4fps・180フレーム/作品、YOLOS＋CLIP ViT-B/32 crop、T4、pseudo-GT=高信頼YOLOS+Hungarian）**:
| 作品 | iou IDF1 / IDSW | kalman_iou | appearance | combined IDF1 / IDSW / 再登場同ID率 | 合計ms/frame |
|---|---|---|---|---|---|
| BBB | .2901 / 64 | .2829 / 64 | .2819 / 74 | **.3042 / 61 / .2174** | 40.58（YOLOS 22.47＋CLIP 16.61） |
| TOS | **.3561 / 128** | .3303 / 174 | .2981 / 190 | .3133 / 172 / .1860 | 71.56（31.94＋38.12） |
| ED | **.2964 / 91** | .2770 / 91 | .2286 / 138 | .2388 / 127 / .1111 | 36.46（19.43＋15.54） |
- CLIP crop特徴は検出あたり 5.72/4.32/4.01ms、フレームあたり16.61/38.12/15.54ms。**特徴抽出込みで36〜72ms/フレーム**。合成MOT（combined IDF1 .930）は実映像で再現されず、appearance併用はTOS/EDでIoU単独に劣った。

## 6. 実音声ストリームでのVAD圧縮率・Whisper系比較・CLAP onset/単発レイテンシ
- **Silero VAD（実映画音声＋FLEURS、CPU）**: 発話率 BBB .0229 / TOS .1306 / ED .2493（平均 **.1343**）、非発話率 .977/.869/.751。FLEURS 40本平均発話率 .6395（min .3926/max .8268）。RTF .0165〜.0172。**非発話削減率 平均86.6%**（作品依存 .75〜.98）。
- **Whisper CER（FLEURS 40本、実映画音声SNR混合、T4）**:
| モデル | clean CER | SNR10 | SNR5 | SNR0 | clean RTF / ピークVRAM |
|---|---:|---:|---:|---:|---|
| tiny | .4297 | — | — | .7979 | .0277 / 407.2MB |
| base | .2626 | .2959 | .3882 | .4354 | .0314 / 483.3MB |
| small | **.1179** | — | — | **.2313** | .0519 / 860.1MB |
- **CLAP（T4、zero-shot 50クラス）**: clean top1 .9333（60クリップ）。単発平均 **116.22ms**・p95 **271.37ms**／5秒窓・1秒ホップ映画音声で **56.43/85.98/58.88ms**（BBB/TOS/ED）。バッチ平均45.22ms/clip（コールドスタート込み）。重複2音源 top1 **.4375（SNR0）/.3250（−6dB）**、top3 .7375/.6250。onset（2秒窓・0.25秒ホップ・同一クラス2連続）検出率 **.0833**、MAE 2.899秒（失敗）。映画タグは誤りを含む（BBB chirping_birds32/56、TOS footsteps10/glass_breaking9、ED laughing11/crying_baby10 等）。

## 7. 実データ視聴覚融合・世界モデル・因果/伏線/予測の結果
- **視聴覚融合（実映像ミニGT＝テキスト化証拠のモダリティ・アブレーション、機械支援）**: answerable 87問 top1: 全モダリティ **.9425**、text_only .0690、text+visual **.8966**、text+audio .1379。順序15問: 全 .800、text_only .000、text+visual .800。visual 30%欠落で top1 .7011・順序 .40、audio 30%欠落で .9540（音声質問6問のみで標本偏り）。**意味的なAV融合（口パク・HUD・効果音対応）は未実施**。時間ずれ・AV矛盾の実映像注入も未実施（Stage4合成参考: ±0.5秒窓±0.5s、1.0秒窓±1.0s、±3sは3.0秒窓 .974）。
- **v2提出物のミニGTテキスト変換**: answerable回答率 1.000、top1 .9655、id-hit@6 **.9655**、reject保留 recall **.7333**、過剰回答 .2667。
- **世界モデル・イベント予測proxy（実映像信号、leave-one-film-out）**: Brier BBB .2841 / TOS .2075 / ED .2258（多数派 .1627/.1344/.1083より**悪化**）、Accuracy .4246/.6792/.5891、ECE .3507/.2734/.3366。**フレーム変化信号だけでは映画間でカット予測できない**。
- **因果・伏線・予測の意味評価**: **未実施**（実作品の人手ゴールド質問なし）。Stage3/4の合成・公開パイロット・自動接続表現プローブの数値（causal .571、foreshadow .333、M_v3_causal 1.0はcause辺注入の配線確認）は実作品性能として扱わない。

## 8. 長期記憶の更新・訂正・類似混同および保留（reject）較正の性能
- **更新・訂正（実本語彙に構築テンプレート52件）**: 新事実top1 **.8846**、古い記述が上新しい記述より上位のstale **.0577**、新事実top10外 0。
- **類似イベント混同（実チャンク共有トークン対44問）**: 対象top1 **.8182**、類似ディストラクタtop1混同 **.000**。
- **削除連鎖＋gzip再読込**: 20件削除で再出現 **0**。
- **保留較正（実本 answerable 121＋future 30＋nonexistent 30、reject 33.1%）**: 坊っちゃん校正で coverage≥0.3・salient任意を選択。calib: answerable回答 .6543／reject recall .7556／保留precision .5484／balanced .7049。**held-outこころ**: answerable回答 .6500／reject recall 1.0000／過剰回答 .0000／precision .5172／balanced .8250。全データ: answerable .6529／reject recall .8167／過剰回答 .1833。
- **問題点**: answerableの約35%を過剰保留。自動テンプレート語とbigram被覆の影響。証拠隠しrejectでは表層的に別レコードで答えられるため、単純な被覆率・salientルールでは不十分。

## 9. 自発行動・動画音回り込みストレス下の割り込み／無反応トレードオフ
- **proxyシミュレーション（合成autonomyストリーム、実機・実ユーザーではない）**: 映像音声の発話区間をVADエコーとして確率的に複製（尾300/1500/3000ms）。
  - エコー尾300ms: VADの音声反応率・割り込みともエコー率0〜1.0でほぼ不変（on_time音声反応 .17、割り込み .000）。
  - **エコー尾3000ms・エコー率1.0**: on_timeの音声反応率 **.17→.000**、発話数 3.17→0.0（完全誤抑制）だが、ジェスチャを含む何らかの反応は **.833維持**（重要イベントへの非言語反応は残る）、割り込みは計測不能（発話0）。
  - delayed+15%欠落条件・尾3000ms・エコー率1.0: VAD音声反応 .147（エコー0 .189）、割り込み .000、発話数 2.33。ASRのみ参照は音声反応 .189だが割り込み **.183**。
- **含意**: VADエコーが長く続くと発話が誤抑制され無反応化する。非言語反応（ジェスチャ）へのフォールバックとAEC/エコー対策が必須。実機マイク回り込みでの検証は未実施。

## 10. 実測ベースのAPI費用再推計（VAD削減込み）
- **実測有料API費用 0**。仮定単価: ASR $0.006/分、VLM入力$0.20/100万tok・出力$0.80/100万tok・画像258tok（Stage4と同じ低コストtier仮定）。
- ASR: VADなし60分 **$0.36** → VADあり（実映画平均発話率 .1343）**$0.0483（−86.6%）**。映画別1時間費用: BBB $0.0082、TOS $0.0470、ED $0.0897。
- Stage4 1時間推計（均等0.5fps $0.5472／適応選択 $0.3796）にVADを適用すると、**VAD＋適応選択で約$0.068/時間**（フレーム費$0.0196＋ASR$0.0483）。ローカルASR化できればさらに削減。**支配項はASR**であり、VADが最も効く。実際の単価・発話率は作品依存で、費用はすべて推計。

## 11. 独立評価提出物 v2 のローカル検証結果（answerable／疑似reject／PNG・WAV耐性）
- 提出物: `independent_submission_v2/`（`predict.py`, `interface.py`, `run.py`, `config.json`）。純標準ライブラリ、I/O・ネットワーク・ログ・状態なし（静的検査: importsは base64/io/math/re/struct/unicodedata/wave/zlib のみ、File I/O false、`wave.open`はメモリ上のBytesIOのみ）。Stage3提出物は未変更。
- **Stage2公開独立パイロット変換（answerable 272＋evidence-withdrawn疑似reject 80＝reject 22.7%）**:
  - calibration（3作品、128＋32）: answerable回答 .9609／id-hit@6 .9141／reject recall .3438／保留precision .6875／balanced .6523。
  - held-out（3作品、144＋48）: answerable回答 .9167／id-hit@6 **.8403**／reject recall **.2292**／過剰回答 .7708／precision .4783／balanced .5729。
  - 全データ: 回答 .9375／id-hit@6 **.8750**／reject recall .2750／過剰回答 .7250／precision .5641。schema 1.0、ids≤6 1.0、レイテンシ **1.45ms/query**（プロセス内）、`run.py` subprocess 26問 schema 26/26。
- **ミニGT（実映像自動QA、answerable 87＋reject 30）**: 回答率1.000／top1 .9655／id-hit@6 .9655／reject recall **.7333**／過剰回答 .2667。
- **PNG/WAV/破損耐性**: 合成PNG白/黒/赤の明るさ質問、WAV無音/トーンの音量質問は該当時に返答・非該当は保留。不正base64・切り詰めPNG・空WAV・350万文字超・壊れRIFF WAVの**5種すべて例外なしで `(null,[])`**。意味的画像/音声理解は非対応で保留。制限: 8bit非interlace PNG、PCM8/16bit WAV中心、赤は平均輝度.25で「暗い」判定になる等の単純閾値限界。
- **注意**: すべてローカル探索的検証で**封印評価ではない**。証拠隠しrejectの保留失敗が最大の課題。

## 12. Android ハイブリッド構成・ONNX/TFLite変換可否・実機検証チェックリスト
- 詳細 `ANDROID_INTEGRATION_HANDOFF.md`。**実機・エミュレータ評価は未実施**。
- ハイブリッド: **A 端末常駐**＝ルール＋線形ゲート（ONNX/TFLite化で1〜2.2KB）、Silero VAD（CPU RTF .017）、ML Kit OCR（未検証）、画面変化/適応選択、salient索引＋gzip記憶（10kチャンク外挿 索引36KB・メモリ0.39MB）。**B 必要時端末内**＝量子化YOLOS-tiny、量子化Whisper tiny/base、小型CLAP/AST蒸留。**C PC/クラウド**＝Whisper-small、CLAP/AST原モデル、DETR、Qwen2-Audio-7B（16.6GB VRAM）、Qwen3-VL-8B。
- **変換実測（Colab VM CPU、Android実機ではない）**: ONNX 1.24.0/onnxruntime 1.32.0、TFLite TensorFlow 2.21.0。ONNX FP32 **1,293〜1,299B**／INT8-storage **498〜504B**、ORT CPU **0.0085〜0.0102ms/sample**。TFLite FP32 **2,188〜2,200B**／dynamic-range INT8 **1,808B**、CPU **0.0082〜0.0091ms/sample**。変換成功、サイズ極小。
- **Android 14+ 制約**: `AudioPlaybackCapture` は `MediaProjection` 同意下でもアプリの `allowAudioPlaybackCapture=false`・DRM保護・通話/アラーム等は捕捉不可。画面は `FLAG_SECURE` で不可。**取れない場合は幻覚せず保留/非対応を明示**。マイク回り込み（エコー）でVAD誤抑制（proxyで音声反応 .17→.00）が起きるため AEC/フォールバック必須。
- **実機チェックリスト（未実施）**: AudioPlaybackCapture可否（主要アプリ・DRM）、MediaProjection/機密マスク、OCR精度・遅延・電池、VAD＋AECエコー下の誤抑制/割り込み、線形ゲートONNX/TFLiteの実機ms/RAM/60分電池・発熱、量子化YOLOS/Whisper/小型CLAPの実機速度、外部API同意・機密除去・費用上限、記憶索引の実機ストレージ/起動、長時間安定性。

## 13. GPU時間・CU消費・残量（セッション空・Active 0・有料API 0）
- 開始 **122.45 CU** → 最終 **122.20 CU**、消費 **0.25 CU**（上限25 CUの約1.0%、予備28 CUに対し残高122.20 CU）。
- **T4のみ使用**（実測レート1.32 CU/hr）。内訳: T4セッション1（映像シーン＋VAD/Whisper/CLAP/ONNX・TFLite）**0.20 CU**、追跡1回目（バグ失敗）**0.02 CU**、追跡2回目（修正版）**0.03 CU**。合計0.25 CUで残高差と一致。L4は未使用。
- 終了確認: `sessions` **No active sessions found on server.**、`usage` **Current balance 122.20 / Usage rate 0.00/hr / Active assignments 0**。有料API呼び出し **0**、追加課金 0。各exec直後に全出力をdownload・確認してから停止し、セッション放置なし。CPU実験はCU 0。

## 14. 保存先・ブランチ・主要／最終コミットハッシュ・SHA256SUMS 一致結果
- 保存先: `Engawa-research-stage5/research/real-world-cognition-lab/stage5/`。ブランチ `research/integrated-real-world-stage5`。
- 主要成果物コミット: **`6465f8a35eb126dca42e741bb49e190deb5dc763`（`6465f8a`）**。本ハッシュ追記とSHA256SUMS再生成のみの後続メタコミット（`git log -1`、最終回答で報告）。
- 必須成果物: `RESEARCH_PLAN.md`, `PROGRESS.md`, `BASELINE_AUDIT.md`, `DATASET_MANIFEST.json`, `LICENSE_AUDIT.md`, `DATA_LEAKAGE_AUDIT.md`, `REAL_VIDEO_TRACKING_AND_SCENE_REPORT.md`, `STREAMING_AUDIO_AND_VAD_COST_REPORT.md`, `AUDIOVISUAL_FUSION_AND_WORLD_MODEL_REPORT.md`, `MEMORY_UPDATE_AND_REJECTION_REPORT.md`, `DISTILLATION_FEATURE_ABLATION_REPORT.md`, `ANDROID_INTEGRATION_HANDOFF.md`, `INDEPENDENT_EVALUATION_HANDOFF.md`, `MODEL_COMPARISON.csv`, `ABLATION_RESULTS.csv`, `FAILURE_ANALYSIS.md`, `REPRODUCE.md`, `CU_USAGE.md`, `RESEARCH_STATE.json`, `FINAL_REPORT.md`、`independent_submission_v2/`, `scripts/`, `gpu/`, `results/`（JSON/CSV/npz/onnx/tflite/テンプレート/SHA256SUMS.txt）。
- SHA-256: `results/SHA256SUMS.txt` を生成し全件一致を確認（`.gitattributes * -text` 維持）。研究ブランチのみpush、Android本体・main・Stage1-4ディレクトリ・Stage3 `independent_submission/` は未変更。

## 15. Engawa 最終目標に対する到達度と、次回（Astra 封印評価／実機計測）への最短アクション
- **到達度**: Stage5 は実CC映像3本で縦貫パイプラインを接続し、実測で以下の破綻点を露出できた: 実映像の画面変化F1 .63〜.73（合成 .937）、適応選択の誤発火4〜7回/分、実映像追跡proxy-IDF1 .23〜.36（合成 .930）・特徴込み36〜72ms/frame、CLAP重複音源 top1 .44/.33・onset検出率 .08、Whisper-small BGM SNR0 CER .23、実映像次カット予測のBrier悪化、保留過剰回答 .72（証拠隠し）。一方、**VADで86.6%の非発話削減**、**実本記憶の更新/類似/削除（top1 .885/混同0/再出現0）**、**v2の安全なPNG/WAVデコードとミニGT id-hit .966**、**ONNX/TFLite 1〜2.2KB変換**を確認した。意味的因果・伏線・予測・AV融合・ゲーム理解・人手評価・Astra封印評価・Android実機は未達/未実施であり、**ユーザーと同じ世界を継続的に理解し自然に反応できる段階にはまだ到達していない**。
- **最短アクション（次回）**:
  1. **人手GTの最小セット**: 映画2〜3本×5分で、カット・人物ID追跡（遮蔽/再登場含む）・HUD/字幕・発話区間/話者・音響イベントonset・因果/伏線/予測QA各20〜30問を独立アノテータ（可能なら複数）で作成し、本Stage5の機械支援結果を校正する。テンプレート `annotations_review_template.csv` と検証ツールを利用。
  2. **Astra封印評価**: `independent_submission_v2` を封印環境で評価し、保留precision/recall・answerable正答・PNG/WAV複合質問・レイテンシを独立記録。証拠隠しrejectでの過剰回答 .72への対策（根拠の型・不確実性校正）を検証。
  3. **実機計測（Motorola edge 40 / Android 14+）**: AudioPlaybackCapture/DRM/FLAG_SECUREの可否、VAD＋AECエコー下の誤抑制/割り込み、ONNX/TFLite線形ゲート・OCR・VADのCPU/電池/発熱/60分安定性。実機が無い場合はエミュレータ＋CPUベンチで暫定。
  4. **軽量知覚のドメイン適応**: 映画/アニメ/ゲームのラベルでYOLOSより軽量な検出器・追跡（appearance学習）・音響イベントモデル（重複音源対応）を蒸留・評価。BGM下ASRの前処理（音源分離/VAD強化）。
  5. **蒸留は凍結維持**: 実系列ログ付き教師データと独立ソースGTが得られるまで500件拡張を再開しない。
