# Engawa Personality & Shared Memory Lab — 研究パイロット

- ブランチ: `research/personality-shared-memory-gpu-lab`（基点 `eb378c5` = `integration/phase13-embodied-speech-gate-2`）
- 目的: 長期共同体験からの記憶整理・忘却・再構成、ユーモア・内輪ネタ、自発考察、人格進化の研究。GPU Edition として A100 教師を計画したが、Stage 9 L4 セッション稼働中のため A100 割当が拒否され、**CPU 研究 + CPU Colab 小モデル pilot** として実施した。
- 有料 API 0、新規 GPU 学習なし、Android 本体・他ブランチ未変更。**実機未検証・人間評価未実施**。

## まず読むファイル
1. [FINAL_REPORT.md](FINAL_REPORT.md) — 全体サマリ・目標スコアカード・未達・制約
2. [EXISTING_SYSTEM_AUDIT.md](EXISTING_SYSTEM_AUDIT.md) — 既存 Engawa の徹底監査
3. [ACADEMIC_SURVEY.md](ACADEMIC_SURVEY.md) / [OSS_ADOPTION_MATRIX.csv](OSS_ADOPTION_MATRIX.csv) — 学術・OSS 調査と採用判断
4. [CU_USAGE.md](CU_USAGE.md) — A100 割当拒否・CPU 代替・残高（本研究 GPU 消費 0 CU）
5. [FAILURE_CASES.json](FAILURE_CASES.json) — 失敗・未達・バグ・限界の一覧
6. [ANDROID_INTEGRATION_HANDOFF.md](ANDROID_INTEGRATION_HANDOFF.md) — Android への条件付き引き渡し
7. [CONVERSATION_COMPARISON.md](CONVERSATION_COMPARISON.md) — 初日/30/90/365 日の応答比較（合成テンプレート）

## 実験・再現
- `scripts/run_cpu_experiments.py` で main CPU 実験を一括実行。
- `scripts/eval_locomo.py` で公開 LoCoMo の検索のみ評価（CC BY-NC 4.0、生データ非同梱）。
- `scripts/score_teacher_pilot.py` で CPU 公開小モデル 15 問 pilot を採点。
- `src/engawa_psm/` に全研究モジュール、`models/exported/` に 4 小型モデル（合計 4,268B）、`java/TinyLinearModel.java` にパリティ検証。
- 詳細手順は [REPRODUCE.md](REPRODUCE.md)。

## 主要結果（要約・すべて合成/代理）
- 合成検索 test: 蒸留 reranker の evidence hit@10 .9531 / session .9844。LoCoMo 英語検索は lexical .4568 / semantic .350 / hybrid .4588 で、512MB 意味モデルは不採用。
- 100k デスクトップ: semantic p95 6.13ms（97.7MB 行列 + 512MB モデル）、Python FTS5 202.77ms（目標未達）。Android は既存 Java Stage3（desktop 7.87ms）が本命。
- 忘却 365 日: 適応/再想起/階層は重要 hit 1.0、指数・べき乗は .4545。削除復活 0。
- ユーモア: gate acc .857（n=21）、selector oracle 比 .9935、安全違反 0（決定論ガード後）。テンプレート＋代理評価であり人間の面白さではない。
- 内輪ネタ: topic_cooldown が鮮度 .9254 / 近接反復 0 / 拒否違反 0 / 削除再利用 0。
- 考察: B/C .8559 / D .8536、grounded 1.0、未来リーク 0（教師 LLM 参照は未実施）。
- 人格: full_evolving 24h 残存 .1857、迎合耐性 1.0、不在非拒絶 1.0（合成ルール検証）。
- 小型モデル: 4 モデル JSON 合計 4,268 B、Java float/int8 parity 16 ベクトル全合格。memory reranker は int8 誤差 .613 のため float32 推奨。
- 教師 pilot: Qwen3-0.6B content pass .933 / timing 安全違反 1/15、Qwen3-1.7B pass 1.0 / 安全違反 0（n=15、代理ルーブリック）。Qwen3-14B/32B/Gemma3-27B は未実施。

## ライセンス・プライバシー
- LoCoMo は CC BY-NC 4.0（研究・非商用、生データ非保存）。LongMemEval cleaned は MIT（参照のみ）。PersonaMem は v1 MIT / v2 CC-BY-4.0 / v3 CC-BY-NC-4.0。Qwen3 は Apache-2.0（重み非保存）。model2vec は MIT（512MB、キャッシュのみ）。詳細 [LICENSE_AUDIT.md](LICENSE_AUDIT.md)。
- 実在ユーザーの会話・秘密・認証情報は不使用。すべて合成プロンプト/データ。
