# 進捗ログ（Long-Video Teacher Lab）

- 2026-12-19 03:16 JST: 独立作業環境 `Engawa-long-video-teacher-lab` を新規 clone（起点 `origin/research/perception-stage6` `4ce1af3`）、ブランチ `research/long-video-teacher-lab` 作成。開始残高 121.00 CU、Stage7 の T4 セッション稼働中を確認。`RESEARCH_PLAN.md` 作成。
- 03:16–03:30: LongVideoBench validation 公開ミラー注釈から 5/15/30 分各 5 動画・計 15 動画 40 問を固定選定（`scripts/select_public_eval.py`, `data/public_eval_manifest.json`）。開発用ナラティブスイート 3 映画 18 問を作成（`data/dev_narrative_suite.json`）。
- 03:30–03:55: Colab GPU セッションは Stage7 稼働中のため allocation refused（同時 GPU セッション上限 1、消費なし）。CPU セッションでメディア準備スクリプトを dry-run し、**LongVideoBench ミラー MP4 に音声トラックが無いこと**を発見。対策として音声付き Video-MME 公開サブセット（15 動画 45 問、ffprobe で全 155 候補の音声有無・長さを実測）を追加選定（`scripts/select_vmme_eval.py`, `data/vmme_public_manifest.json`）。
- 03:55–04:01: CPU セッションで LongVideoBench 15＋Video-MME 15＋dev 6 エントリの準備 dry-run 完了（`prep_summary`: 36/36 OK、全公開 LvB は `has_audio=false`、VMME と dev は `has_audio=true`）。CPU セッション停止。※別 VM のため GPU セッションで再準備が必要。
- 04:01–04:15: 変換器 `scripts/convert_teacher_events.py`、Narrative Event Profile スキーマ、Java 参照コンシューマ `scripts/java/EngawaEventLite.java`、`validate_events.py`、`prepare_event_qa.py`、`analysis/analyze_results.py`、イベント QA/抽出スクリプト、文書・台帳を作成。合成データで変換器・Java 消費者の動作確認済み。
- 04:15–: Stage7 セッション終了を待つバックグラウンドポーラを起動（空き枠確保後に同一 T4 セッションでメディア準備を自動実行）。ローカル CPU で追加作業を継続。
- 07:02–09:32 T4 メインセッション: prep 608s、Qwen2.5-VL-3B（VMME 8 条件 360 問、LvB+dev 58 問）、Qwen3-VL-4B（VMME 8 条件 360 問、LvB+dev 116 問）、SmolVLM2（LvB+VMME 170 問）、イベント抽出（Qwen3-4B、6 動画単一+チャンク 26 回生成、1,391s）、イベントのみ QA 1 回目。
- 09:32–09:43 L4 セッション: キャッシュ復元 0.8s、Qwen3-VL-8B（LvB+VMME full 85 問、381.8s、正解 61.2%）。
- 09:45–09:52 ローカルでコンバータの MM:SS 正規化を追加→イベント 215 件回収（全スキーマ有効）、jsonschema 検証 215/215×2、Java 参照コンシューマ計測。T4 新セッションでイベントのみ QA 再実行（72 項目、正解 72.2%）。
- 09:52 全セッション停止、sessions 空、usage 112.48 CU・rate 0.00/hr を確認。集計・報告書・SHA256・commit/push を実施。
