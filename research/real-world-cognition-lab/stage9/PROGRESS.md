# Stage 9 進捗ログ（PROGRESS）

- 2026-12-20 00:55 JST: Stage 9 開始。最新 remote 確認（origin/main 4a61653、参照コミット 7b54684/71f58df/b7cb0f6/7058105/38d4ad5/4e84057/505e3eb 全て存在、speech gate 5f7cd87 新規取得）。新規 worktree `Engawa-stage9-integrated-perception`、branch `research/stage9-integrated-perception` を作成。
- 00:56: A100 `colab new --gpu A100` → HTTP 503（容量不足）。フォールバック **L4** 確保（`engawa-s9-lead`, 23,034 MiB, rate 2.73 CU/hr）。GPU不要時間はセッション停止。
- 01:00–01:10: `OSS_TECHNOLOGY_SURVEY.md` 作成。公式GitHub/HF API でライセンス・モデル規模を確認。
- 01:05–01:22: L4で `s9_setup.py`（パッケージ、映画10本、ESC-50、FSD50K 5,576クリップ）。bbb/ed/tos/sintel/spring/cosmos/spritefright/agent327 は SHA 一致でダウンロード完了（各数秒〜1分）。night/hgf は archive.org で途中停滞（.part 309/325MB）。`s9_setup_resume.py` で HTTP Range 再開するも Phase 3 優先のため中断（**.part ファイルは VM に残存**）。
- 01:22–01:26: `s9_phase0.py` 実行 → Stage 8 HGB8 fixture は L4 再計算で特徴量差 0.003、HGB8 差 .0544（丸め入力再生は .0296）。**Stage 8 記録値は L4 でビット再現不可**と判明。`s9_phase0b.py` で生 uint8 フレーム+完全精度特徴量の canonical fixture を構築し、再ロード再計算差 **0.0**（4.09MB）を確認。`results/phase0/` と `fixtures/s9_visual_fixture_full.npz` を回収。
- 01:24–01:36: `s9_phase3.py` 初回は `random.Random.normal` 不在で失敗→修正。2回目は HGB8ベースライン・S9-CNN base (val R .9744/P .9828/benign .0151, 482,329 params, 8 epochs 60s)・S9-CNN-HN (val R .9801/P .9746) まで成功後、MobileNet 出力 [B,1] の squeeze 漏れで失敗。修正して再実行中。
- 01:33–01:34: `s9_phase8` gate 独立評価パートAを local 実行（synthetic 2,500件）: LEGACY acc .5616/macroF1 .4888、DISTILLED raw/guarded acc **.8356**/macroF1 .8325/unsafe speak 0.0。Stage 9 トレース写像パートBは統合結果待ち。
- 01:33–01:35: Phase 7 narrative evaluator を local 実行（Stage 8 teacher events 171、night 30min/tos/LVB）: det reasoner what_at_time 1.0、temporal order .72–.83、abstain 1.0、v4 what_at_time .97–1.0、未来漏洩テストは masked answered 0/44 vs leaky 44/44。Stage 9 教師イベント（Sintel 15min/Night 60min）は L4 で別途抽出予定。
- 01:30–01:37: Phase 6 fusion/compiler、Phase 5 async scheduler sim、Phase 9 Android proxy スクリプトを作成・コンパイル確認。`s9_integrated.py`・`scripts/s9_fusion_compiler.py`・`scripts/s9_async_sim.py`・`scripts/s9_speech_gate_eval.py`・`gpu/s9_phase9_android.py`・`gpu/s9_phase7_teacher_events.py` を準備。
- 現在: Phase 3 再実行中（L4、`s9_phase3.log`）。残: Phase 4 audio（setup_resume で ESC/FSD 復旧後）、Phase 2 teachers、Phase 7 teacher events、integrated 15/30/60（night/hgf・SenseVoice 準備後）、Phase 6/5/8 local 解析、Phase 9 Android、最終レポート/コミット/push。
