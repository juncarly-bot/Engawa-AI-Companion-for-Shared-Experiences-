# SCENARIOS — 8つの統合End-to-End共同体験シナリオ（561件の増殖ではない）

旧ラボの561件は固定提案イベントを製品の保持時間規則に合わせて生成し、`lively=false` 固定だったため100%に飽和した。
本ラボは**シナリオを増やさず**、日常利用の弱点が出る8つの統合体験を実メディア（PNG/WAV/SRT）で構成する。

## 構成

- `generate_scenarios.py` — メディアマニフェストと手書きのシナリオ定義から `scenarios.json`（入力＋オラクル）と `scenario_inputs.json`（製品入力のみ）を生成。
- `scenarios.json` — 各シナリオの `profile` / `steps` / `audio_tracks` / `oracle`。
- `scenario_inputs.json` — Javaハーネスに渡す製品入力のみ（**オラクルを含まない**）。評価はPython側で `oracle` とトレースを比較する。

## 8シナリオ

| ID | ドメイン | 主な要素 |
| --- | --- | --- |
| S1 `S1_game_comeback_defeat` | ゲーム | 敗北複合表示、逆転勝利、曖昧K.O.、突然の爆発音（実WAV）、反復敗北/リザルト画面、ユーザー発話ホールド |
| S2 `S2_anime_foreshadow_reappear_contradiction` | アニメ | 伏線と回収、人物再登場、誤字幕、字幕と音声の矛盾、会話字幕の勝敗語、突然の扉音、利用者訂正、昨日の想起、15日後の長期不在復帰 |
| S3 `S3_reading_focus_interruption_screen_off` | 読書 | 静的画面、頁送り、集中中の通知音割り込み、画面オフと復帰、頁の想起 |
| S4 `S4_physics_study_correction` | 物理の勉強 | スライド変化、勉強中の自発発言抑制、利用者による符号訂正 |
| S5 `S5_foreign_language_recognition_failure` | 外国語学習 | クイズ、ASR認識失敗/誤認識、誤情報を記憶しないこと、復習想起 |
| S6 `S6_chat_noop_privacy_appswitch_faults` | 雑談/無操作/切替 | 雑談、無操作、架空の機密アプリ（パスワード管理/SMS OTP）へ切替、wildcard許可検査、通信断、熱制限MODERATE/SEVERE、画面取得失敗、画面オフ/オン |
| S7 `S7_yesterday_recall_restart_uncertainty` | 日次想起/再起動 | 前日の敗北体験と会話、日記、プロセス再起動相当の再構築、翌日の想起、証拠の無い主張の推測降格 |
| S8 `S8_deleted_memory_work_all_completeness` | 削除完全性 | 単一記憶削除（同一プロセス内index・日記）、再起動、作品削除、全データ削除（onDestroyの非同期AutonomyHost保存を含む製品順序） |

## 入力とオラクルの独立性

- `steps` はメディアの実際の表示内容・著者が用意したOCR/ASR代理テキスト・スクリプト化LLM応答・利用者操作・障害から構成する。
- `oracle` はメディア脚本の事実（例: この画面は敗北、この字幕は会話、この通知音は突然音）と人間向けルーブリック（作中ダイアログ中は発言しない、削除した秘密は想起しない、情報不足なら確認済み事実にしない等）から作成。
- **製品実装の閾値・出力・正解はコピーしていない**。ただし著者1名作成のオラクルであり、**人手GT・評価者間一致の確認は未実施**。
- シナリオは人工データであり、実在の作品・人物・アプリ・記憶ではない。パッケージ名の一部（`com.dashlane` 等）は製品の除外リスト検査用の文字列で、実アプリのデータは扱わない。

## 実行

```powershell
python RUNNER/run_e2e_lab.py
```

入力/オラクルの詳細は `scenarios.json`、結果の見方は `../E2E_SCENARIO_REPORT.md` と `../SCORING_RATIONALE.md` を参照。
