# 研究進捗（PROGRESS）

- ブランチ: `research/personality-shared-memory-gpu-lab`
- worktree: `C:\Users\junca\AppData\Local\Temp\opencode\psm-gpu-lab`
- 基点: `origin/integration/phase13-embodied-speech-gate-2` = `eb378c5`（最新 remote を確認。Phase 13/12/自発発話ゲート統合済み）
- 開始: 2026-12-20 01:26 JST 頃 / 終了: 下記最終 commit 参照
- 参照のみ: `research/active-perception-stage8` (`7b54684`)、`research/personality-conversation-lab` (`251edd1`)、`research/cognitive-intelligence-lab` (`7f4e7ff`)、`research/episodic-memory-stage2` (`785f42f`)、`research/dynamic-world-belief-lab` (`9d1a17d`)、`spontaneous-speech-gate` (`eb378c5`)、他 worktree は未変更。

## 1. 完了した作業
1. **環境・リモート確認（Phase 0）**: 最新 remote、worktree、既存研究レポート、Android 統合ベースを確認。**別セッションが `research/personality-shared-memory-lab` ブランチと worktree を同時使用中**だったため、衝突回避のため本研究は独立した `research/personality-shared-memory-gpu-lab` / `Temp/opencode/psm-gpu-lab` を使用した。
2. **既存システム監査**: `EXISTING_SYSTEM_AUDIT.md` を作成。Stage 3 100k 6.86/7.87ms、LongMemEval S cleaned .844/.780/.300/.130、heap 284–465MB、raw 抽出低性能、永続化不足、Personality Lab 425 シナリオ/365 日/モック依存/ユーモア・多言語・人間評価不足を整理。分類（製品実装済み/研究試作/未達/不採用/未検証）を明記。
3. **学術・OSS 調査**: `ACADEMIC_SURVEY.md`、`OSS_ADOPTION_MATRIX.csv`。MemoryBank/Mem0/A-MEM/MemGPT/Letta/RAPTOR/Generative Agents、Qwen3 Embedding/BGE-M3/蒸留、日本語笑い・大喜利・Chumor・ユーモア理論、LongMemEval/LoCoMo/PersonaMem とライセンスを確認。
4. **CPU 研究実装（`src/engawa_psm/`）**:
   - `schema.py` / `data_gen.py`: 12 ペルソナ・254 記憶・160 クエリ・ユーモア 72 シナリオの合成データ。
   - `retrieval.py`: SQLite FTS5 語彙/意味(model2vec)/ハイブリッド/蒸留 reranker、棄権 coverage、削除・再起動テスト。
   - `forgetting.py`: 9 忘却方針 × 365 日、階層要約デモ。
   - `humor.py`: 11 候補タイプ、proxy 3 評価器、必要性ゲート・候補選択・安全ガード。
   - `inside_joke.py`: 8 方針の内輪ネタ形成・成熟・休止・削除/拒否安全。
   - `reflection.py`: 構造化仮説 A–D 比較（E は A100 未実施）、未来情報リーク検査。
   - `personality.py`: OCC 17 感情 + 時間減衰 + 意見台帳 + 不在非拒絶の 6 バリアント。
   - `long_term.py`: 1k–300k イベント × 1,095 日軽量シミュレーション、会話比較、スケールベンチ。
   - `tiny_models.py`: 4 小型線形モデルを JSON/TSV 出力、Java parity 用。
5. **実験実行と結果**:
   - `results/memory_retrieval.json`: 合成 test で semantic evidence .9219、蒸留 reranker .9531（session .9844）、lexical .8594。削除復活 0。
   - `results/locomo_eval.json`: 公開 LoCoMo 1,977 問で lexical hit@10 .4568、semantic .350、hybrid .4588（英語・検索のみ）。
   - `results/scale_benchmark.json`: 100k で semantic p95 6.13ms / FTS 202.77ms / hybrid 187.59ms。**FTS は 50ms 目標未達**、semantic は 97.7MB 行列 + 512MB モデルで Android 不適。
   - `results/forgetting.json`: `adaptive` 重要保持 1.0、`exponential`/`power_law` 0.4545、削除保持 0。
   - `results/humor.json`: gate acc .857（test n=21）、selector oracle 比 .9935、安全違反 0（決定論ガード後）。すべて作者テンプレート＋proxy。
   - `results/inside_joke.json`: `topic_cooldown` 鮮度 .9254 / 近接反復 0 / 拒否違反 0。`uncontrolled_baseline` 拒否違反 20。
   - `results/reflection.json`: B/C .8559、D .8536、grounded 1.0、未来リーク 0（E は A100 未実施）。
   - `results/personality.json`: `full_evolving` 残存 .1857 / 迎合耐性 1.0 / 不在非拒絶 1.0。
   - `results/long_term.json`: 1k–300k、1,095 日、重要保持 365d 1.0→.96、近接反復 0、拒否違反 0。
   - `results/tiny_models.json`: 4 モデル合計 4,268 B。Java parity 16 ベクトル全合格（float/int8 誤差 <1e-4）。
6. **教師モデル pilot**: A100 は 4 回拒否（Stage 9 L4 稼働中、干渉せず）。CPU Colab で Qwen3-0.6B / Qwen3-1.7B × 15 プロンプトを実行。0.6B pass .933 / safety violation 1件（緊迫場面で発話推奨）、1.7B pass 1.0 / safety 0（ただし n=15、代理ルーブリック）。A100 14B/32B/Gemma 3 27B は未実施を CSV/レポートに明記。
7. **成果物**: 必須 25 ファイル＋`CONVERSATION_COMPARISON.md`、README、configs、requirements、data manifest、human eval templates、Java parity、`results/`一式を作成。SHA256SUMS 生成・commit・push は最終節。

## 2. 失敗・未実施（詳細は FAILURE_CASES.json）
- A100 割当拒否 → 大規模教師比較・1,000–2,000 件生成・10k–50k 拡張は未実施。
- CPU teacher 初回 connection lost、Qwen3-0.6B 過剰棄権、0.6B 安全違反、keyword ルーブリックの言い換え誤判定。
- Python FTS5 100k p95 203ms（目標未達）、model2vec 512MB、memory_reranker int8 誤差 .613。
- LongMemEval/PersonaMem 未実行、LoCoMo は検索のみ・cat5 除外、Android 実機/API/人間評価は未実施。
- 他セッションの `research/personality-shared-memory-lab` worktree は未変更・未読込（衝突回避）。

## 3. 次の作業（本研究完了後は自動開始しない）
- A100 が利用可能になったら `TEACHER_GENERATION_REPORT.md` の手順で Qwen3-14B/32B/Gemma3-27B の VRAM/tok/s/CU・品質比較 → 1k–2k 生成 → 10k–50k 拡張（予算上限 37 CU、予備 18 CU 維持）。
- 実機 Motorola edge 40 での `ANDROID_INTEGRATION_HANDOFF.md` に沿った SHADOW 評価、実 LLM API 評価（別途承認）、人間評価（`HUMAN_EVALUATION_PROTOCOL.md`）。
