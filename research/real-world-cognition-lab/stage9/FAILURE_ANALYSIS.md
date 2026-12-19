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
（Phase 4 実行完了後に追記）

## 4. 教師比較（Phase 2）の限界
（Phase 2 実行完了後に追記）

## 5. 統合・融合・非同期・QA（Phase 5/6/10）
（統合実行・解析後に追記）

## 6. 長期叙事（Phase 7）
- Stage 8 教師イベント（Qwen3-VL-4B 出力、人手GTではない）に基づく評価では、v4 予測器は時刻付きイベント文を与えると what_at_time 97–100%・棄却 100% を達成したが、**これはイベントDB検索の評価であり、映像理解・因果推論の証明ではない**。temporal order は決定論的 reasoner で .72–.83、教師イベントに因果/伏線の正解GTは存在しない。
- 未来漏洩テスト: masked context では未来質問 44/44 を棄却したが、全イベントを与える leaky 対照では 44/44 を回答（漏洩が検出可能）。評価系では available_ms マスクが必須と確認。

## 7. 自発発話ゲート（Phase 8）
- 独立評価 `independent_eval.csv` は **合成シナリオ 2,500件（manifest synthetic=true、実機/人手データではない）**。DISTILLED は accuracy .8356 / macro-F1 .8325 / unsafe speak 0.0 と LEGACY（.5616/.4888）を大きく上回るが、Stage 9 統合トレースへの 22 特徴写像では Phase 13 認知特徴（OCC appraisal, expectation gap, foreshadow payoff, prediction event, truth correction, scene transition）と user_speaking が**欠損（0固定）**であり、ゲート性能は過小/過大評価になり得る。trace-mapped 結果は構築シミュレーション。

## 8. データ・環境・インフラ事故
- **A100 確保失敗**: `colab new --gpu A100` → HTTP 503（容量不足）。L4 へ切替（残高・予算内）。
- **Colab exec 接続切断**: `s9_setup.py` 中に night/hgf の archive.org ダウンロードが停滞（.part 309/325MB）。HTTP Range 再開で解決。その後 `s9_phase4_audio.py` 起動時にクライアントが Connection lost（複数回）→ `restart-kernel`・stale client PID kill・別ログで再実行。VM 側の出力ファイルは保持された。
- **FSD50K ダウンロード失敗**: 24並列で 367/5,576 が失敗（レート制限/切断と推定）。8並列 retry で全 367 回復（5,576/5,576）。
- **アカウント上の他担当セッション**: `engawa-psm-cpu`（CPU）が並行稼働。停止せず、残高減少には 0.08 CU/hr が含まれる。当方の L4 は 2.73 CU/hr。他担当セッションには一切干渉していない。
- **L4 セッションの再接続/待ち時間**: 停止→再作成は 1回（調査・計画中）。再接続の colab exec 起動待ち数十秒が複数回。すべて CU に計上。
