# Stage 9 失敗・限界分析（FAILURE_ANALYSIS）

失敗・未達・事故を隠さず記録する。数値は各結果 JSON の実測値。合成/制御/代理評価は明記する。

## 1. Stage 8 再監査・HGB8 fixture（Phase 0）
- **HGB8 fixture の完全精度化は「元の記録値の再現」としては失敗**: Stage 8 の `visual_fixture.json` は入力を小数5桁丸めして保存しており、再ロード HGB8 は期待値と max diff **0.0296**（閾値 1e-4 で fail）。L4 上で Sintel 映画から同じ 8 クリップを完全精度で再計算すると、特徴量が丸め fixture と最大 **0.0030** ずれ、HGB8 出力差は **0.0544** に拡大した。原因は重み破損ではなく、フレームデコード/ffmpeg/torch 実行系のプラットフォーム差による入力特徴のドリフトと判断。Stage 8 記録値は L4 でビット再現できない。
- **対策（成功）**: 生 uint8 フレーム + 完全精度 float32 特徴量 + 期待値を含む canonical fixture `fixtures/s9_visual_fixture_full.npz`（4.09MB）を新規構築し、再ロード・再計算差 **0.0** を確認。今後はこの fixture で検証する。

## 2. 視覚改善（Phase 3）の未達・失敗
- **部分蒸留（DINOv2-small 変化スコアを陰性フレームに軟蒸留）は改善しなかった**: S9-CNN-Distill は val F1 .9608（base .9670）、Sintel S8 スタイル precision .9057（base .9412）、benign trigger .0926（base .0555）と悪化。S9 スタイル recall .9583 は base と同等だが、精度・良性誤発火で劣る。陰性フレームへの変化スコア蒸留は「映画の自然な変化」と重要イベントの分離を改善せず、むしろ過敏化した。
- **hard-negative mining は僅かに悪化**: HN モデルは val F1 .9653 vs base .9670、Sintel S9 recall .9271 vs .9583。閾値は .175 と低くなり、recall が低下。hard negative の重み付け（2.0, 4 epoch）が過剰だった可能性。
- **MobileNetV3-small（1.52M params）は高精度だが軽量性で劣る**: Sintel S9 R .9688/P .9588、hard R .9792/P 1.0、R@3 .7604 と base CNN より hard/R@3 が良い一方、パラメータ 3.15 倍、val benign trigger .0884（base .0202）と良性誤発火が多い。Android のサイズ・遅延次第で採用判断が必要。
- **strict Recall@3 は依然低い**: base CNN の S9 スタイル R@3 .7291、hard .6041、MobileNet .7604 で、Stage 9 目標の Recall@3 .90（参考）には届かない。フレーム単位検出が主で、clip 内の正確な onset 順位づけは弱い。
- **ゲームUIへの転移は失敗**: 実ゲーム13動画1,050フレーム（OCR数値変化 proxy、人手GTではない）で、S9 モデルの AUROC は **.519–.556** と偶然水準。Stage 8 HGB8 .5838、S8-CNN .6674、単純 frame-diff .7074 に劣る。合成オーバーレイ学習は実ゲームの小さいHUD変化・OCR変化へ転移しなかった。**Stage 9 の視覚改善は「映画フレーム+制御オーバーレイ」の範囲に限定され、実ゲーム汎化は未達**。
- ドメイン転移（night/hgf、S8スタイル注入238クリップ）は S9-CNN R 1.0/P .9106、HN R1.0/P .9655 と高かったが、これは Stage 8 互換スタイルの注入であり、未知ゲームの自然UI変化とは別物。過大解釈しない。
- **合成制御ベンチの楽観性**: S9 テストは held-out 映画（Sintel）だが注入スタイルは学習分布（S9ランダムスタイル）と同族。自然映像の「重要な物語的出来事」の検出精度ではない。

## 3. 音響（Phase 4）の未達・失敗
- **イベント precision/誤発火は悪化**: Stage 9 生徒（Conformer-lite 597,706 params, 8,000 steps, mixup .3, FSD背景混合 .35, teacher soft loss）は検証 val mix macro-F1 .4368（Stage 8 レシピ .4243 相当を上回る）、テスト clean top1 **.6913**（Stage 8 .6275）、mix global-val-threshold **.4595**（.4405）、FSD eval mAP **.2552**（.2356）、test_val macro-F1 .2057（.1934）と改善した。一方、**mix default macro-F1 .4253（Stage 8 .4368）と FSD mix .1091（.1211）は低下**。イベント評価は recall .5222（Stage 8 .5）と微増だが **precision .3511（Stage 8 .3962）に低下、false alarms 2.13/mix = 25.56/min（Stage 8 1.67/mix = 20.08/min）と悪化**。onset MAE は .454s（Stage 8 .471s）と改善したが目標 .40s 未達。
- **原因**: mixup と FSD 背景混合によりモデルが敏感になり、val 全体閾値が .325（Stage 8 .475）へ低下。ISO 的イベント precision/FA は改善せず、統合パイプラインでは閾値 .325 が映画音声で大量の誤発火を生んだ（audio_event 233/439/900、window FA 23.5/min）。閾値はクリップ macro-F1 目的で選ばれており、イベント precision / FA 目的の校正が別途必要。**「改善」は clean 精度・校正・未知音・onset に限定され、イベント検出実用性能は未達**。
- 校正: Top-1 ECE .0681→.0323（温度 .7302）、テスト mix clip ECE .0365→.0148。未知音 AUROC max confidence .6495 / neg entropy .5811 / prototype cosine .6996（Stage 8 .6247）。いずれも実用水準には低い。
- 教師: AST/CLAP 埋め込み＋MLPヘッドの ESC clean top1 .925/.945/ensemble .9537、mix val-thr macro-F1 AST .632 / CLAP .5833 / ens .6471。FSD teacher mAP ens .4717（test default macro .0797 は低い）。教師の FSD default 閾値は低く、生徒蒸留時の soft target はクラス不均衡の影響を受ける。
- Silero VAD: FSD speech + ESC 背景の構築混合物で segment recall .025（SNR10）〜.325（SNR0）〜.275（SNR-5）と低く、背景のみ誤検出 0.2 segments/min。FSD の多様で短い音声（ささやき・子供・断片）と閾値0.5の組み合わせで会話区間検出には不十分。**自然会話・話者交代・台湾華語ASRの新規評価は未実施**（Stage 8 の日本語・英語・北京官話 FLEURS 評価を再利用）。

## 4. 教師比較（Phase 2）の限界
- **埋め込み変化教師は重要/良性を識別できない**: CLIP ViT-B/32・SigLIP-base・DINOv2-small・VideoMAE-base のフレーム/区間埋め込み変化スコアは、val で閾値調整すると test の重要な重要イベント recall は 1.0/1.0/1.0/.771 だが benign trigger rate は 1.0/1.0/1.0/.870 とほぼ全良性クリップで発火。clip AUROC（important vs benign）は .364/.172/.233/.409 と**偶然以下**（良性の動き・カットの方が埋め込み変化が大きいため）。汎用埋め込みの「変化量」はUIイベントの意味的重要度と結びつかない。
- **VLM 教師**: Qwen3-VL-4B は 51クリップ（Sintel S9 style）で JSON valid .9804、detection acc .902、important recall .7917、benign specificity 1.0、type accuracy .375（8種の細分類は弱い）、説明 keyword proxy .9216、latency 2.744s/clip、VRAM 9.01GB。Qwen3-VL-2B は valid .9216 だが detection acc .4706（important recall 1.0 / benign specificity **0.0** = 良性も全部 important と判定）、type .4583、latency 2.406s。Qwen2.5-VL-3B は連続ロードで **CUDA OOM（21.94GB/22.03GiB使用中）で失敗**し比較未完了（研究限定ライセンスのため優先度を下げた）。51クリップは小標本で信頼区間が広い（重要24/良性27）。
- **教師イベントの内容検証**: Stage 8 由来の 171 イベントは schema 1.0 だが grounding proxy .275、人手GTではない。Stage 9 の新規教師イベントも frames-only で subtitles なし、検証は schema と自己一貫性に留まる。

## 5. 統合・融合・非同期・QA（Phase 5/6/10）
- **統合（offline L4、15min Sintel / 30min HGF / 60min Night、制御注入）**: 視覚 recall **1.0 / 1.0 / 1.0**（strict onset 1.0/1.0/.9792、平均遅延 0.36/0.46/0.45s）と Stage 8（recall .27–.44、遅延 2.3–3.7s）から大幅改善。しかし precision（matched/total detections）は .6024/.4062/.5405、未一致検出 2.23/5.07/2.93 per min、strict onset precision .1325/.0938/.1227 と低く、視覚イベント数 83/256/383 と過剰。1.5秒クールダウンでは持続イベント窓内で複数検出が発生する。
- **音響は統合でさらに悪化**: 音響 recall 0/.1667/.125、window precision .0/.0056/.0043、window false alarms 23.5/min、audio_event 233/439/900（Stage 8 192/389/234）。閾値 .325 と 5秒窓 top1 が映画BGM/環境音で大量発火。**音響イベントは世界モデルへ流す前に大幅な校正・選別が必要**。
- OCR 字幕 recall は 1.0/.875/1.0 で安定（Stage 8 と同水準）。イベント総数は 435/1040/1753（Stage 8 361/809/903）と過多。
- **v4 スクリプトQA**: answerable 正答 .4167/.1667/.50、unanswerable 棄却 .333/.333/.333。ASR 断片・OCR 誤読への偶然一致や、逆に棄却失敗が残る。v4 は意味理解の検証ではない。
- **Context Compiler（Phase 6）**: ルール重複統合＋ゲート＋コンパイラで raw 689/1705/2852 → 207/409/757 イベント（削減率 .73）、推定文脈トークン 18,491/47,739/77,551 → 5,753/11,651/20,238（約3.2–4.1倍削減）、duplicate reduction 1.0、visual injected retention .986、OCR subtitle retention .958 を維持。しかし **important event retention は .577/.607/.616（平均 .60）で目標 .90 未達**（audio recall の低さが主因、audio retention .090）。**Compiled context の v4 QA は answerable を維持したが abstention は .50/.167/.333 と低くターゲット .85 未達**。学習ロジスティック選択は 15min の少数正例（7%）で学習し 30/60 で retention .286/.214 と過学習で失敗。temporal attention も retention .34–.40 と低下。**矛盾ルール（同一2.5秒窓・高確信度で異なる音響ラベル）は自然の重複音響イベントで 100% 誤検知**し、単純ルールは使えない（同一ソース/同一窓の発火に限定する必要）。構築矛盾80件では検出率1.0だが、これは自明な検査。
- **実時間シミュレーション（Phase 5）**: 実測 Stage 9 レイテンシに基づく離散イベント・シミュレーションでは、sync_fixed2 は 15分で frame drop rate 0.00113（0.113%、最大遅延 0.635s）と目標 <0.1% を僅かに超過、30/60分は 0%。async_bounded / adaptive_event_driven は全タイムラインで drop 0.0、queue drop 0。adaptive は追加 OCR で busy .05→.068–.082 に増加。**これはシミュレーションであり Android 実機・実ライブキャプチャの実時間性能ではない**。Stage 8 の重い視覚特徴（45ms/frame）が Stage 9 CNN（3.2–3.4ms/frame）で高速化したことで同期でもほぼ落ちなくなったが、CPU 端末では別。
- **CPU/GPU**: S9 visual 3.2–3.4ms/frame、OCR 178–265ms/call（p95 224–508）、ASR 85–87ms/10s、audio 4.1–5.8ms/window。offline wall 46.3/83.2/145.1s、38–50 fps、RTF .012–.025（Stage 8 .154–.190 から約 8倍高速）。RSS ピーク 10,431MB、VRAM ピーク 23.29GB（SenseVoice含む実行プロセスの累積ピークで、L4 23GB の大半を使用し危険域）。

## 6. 長期叙事（Phase 7）
- Stage 8 教師イベント（Qwen3-VL-4B 出力、人手GTではない）に基づく評価では、v4 予測器は時刻付きイベント文を与えると what_at_time 97–100%・棄却 100% を達成したが、**これはイベントDB検索の評価であり、映像理解・因果推論の証明ではない**。temporal order は決定論的 reasoner で .72–.83、教師イベントに因果/伏線の正解GTは存在しない。
- 未来漏洩テスト: masked context では未来質問 44/44 を棄却したが、全イベントを与える leaky 対照では 44/44 を回答（漏洩が検出可能）。評価系では available_ms マスクが必須と確認。

## 7. 自発発話ゲート（Phase 8）
- Stage 9 統合トレースへの 22 特徴写像では Phase 13 認知特徴（OCC appraisal, expectation gap, foreshadow payoff, prediction event, truth correction, scene transition）と user_speaking が**欠損（0固定）**であり、DISTILLED（raw/guarded）は important フレームでの SPEAK 率が **0.0**（legacy .106/.038/.023）、API 呼び出し削減率 1.0（＝全抑制）、important speak opportunity loss **1.0** となった。**欠損特徴を0埋めしたままでの DISTILLED 有効化は不適切**で、Phase 13 認知層の実測特徴接続が必須。EmbodiedBody シミュレーションでは distilled の SILENT_EMBODIED が legacy よりやや増加（reduction −.09〜−.27）。trace-mapped 結果は構築シミュレーションであり、実機・実ユーザーでのゲート性能ではない。

## 7b. Android 変換・量子化の失敗（Phase 9）
- Phase 9 の Android 変換でも確認: (a) ONNX 出力で `S9EventCNN` の `adaptive_avg_pool2d((2,3))` が非対応→2×3領域の明示スライス平均へ変更（PyTorch と等価）、(b) `ConformerLite` の `nn.MultiheadAttention` が legacy exporter で `aten::_native_multi_head_attention` 非対応→`torch.backends.mha.set_fastpath_enabled(False)` で回避、(c) `torch.onnx.export` で GPU モデルを直接渡すとデバイス不一致→CPU クローンで export、(d) static INT8 校正入力は rank 4 必須（rank 3 で InvalidArgument）→修正後生成成功。
- **量子化の破綻**: S9-Audio の dynamic/static INT8 は parity .89、subset top1/macro-F1 0.0 に破綻。S9-MobileNet の dynamic/static は recall .4167/.1042 に低下。S9-CNN の dynamic INT8 は FP32 の 8.3倍遅く（6.82ms vs 0.82ms）parity .192、static INT8 は parity .139・F1 .9792/AUROC .9946 で条件付き候補。**Stage 8 の旧モデルで動いた量子化が新モデルで動くとは限らない**。
- 未取得: MobileNet/Audio の ONNX バイナリはセッション停止と並行した Pull のためローカル未回収（`results/phase9/android_s9.json` にサイズ・精度・レイテンシを記録、スクリプトで再生成可能）。S9-CNN の 4変種のみ `weights/phase9/` に保存。

## 8. データ・環境・インフラ事故
- **A100 確保失敗**: `colab new --gpu A100` → HTTP 503（容量不足）。L4 へ切替（残高・予算内）。
- **Colab exec 接続切断**: `s9_setup.py` 中に night/hgf の archive.org ダウンロードが停滞（.part 309/325MB）。HTTP Range 再開で解決。その後 `s9_phase4_audio.py` 起動時にクライアントが Connection lost（複数回）→ `restart-kernel`・stale client PID kill・別ログで再実行。VM 側の出力ファイルは保持された。
- **FSD50K ダウンロード失敗**: 24並列で 367/5,576 が失敗（レート制限/切断と推定）。8並列 retry で全 367 回復（5,576/5,576）。
- **アカウント上の他担当セッション**: `engawa-psm-cpu`（CPU）が並行稼働。停止せず、残高減少には 0.08 CU/hr が含まれる。当方の L4 は 2.73 CU/hr。他担当セッションには一切干渉していない。
- **L4 セッションの再接続/待ち時間**: 停止→再作成は 1回（調査・計画中）。再接続の colab exec 起動待ち数十秒が複数回。すべて CU に計上。
