# 最終報告（日本語） — Long-Video Teacher Lab

## 0. 概要
- ブランチ: `research/long-video-teacher-lab`（起点 `origin/research/perception-stage6` `4ce1af3736bcb82070041771b3093e065d343c3a`）
- 作業環境: 独立 clone `Engawa-long-video-teacher-lab`／保存先 `research/long-video-teacher-lab/`
- Stage7 との関係: Stage7 の学習・評価作業（追跡/ReID、実ゲーム HUD、フレーム選択学習、音響 CRNN 再学習、ASR 改善、世界モデル、保留 v4、蒸留）は行っていない。Stage7 のセッション・ファイルには書き込み・停止操作をしていない。Stage6 公開済み `s6_audio_crnn_v2.onnx` は音響タグの推論にのみ再利用。
- 有料 API: 未使用（0 件）。
- Astra 封印評価: 未アクセス。
- GPU 予算: 追加消費 **約 4.3 CU**（保守的上限でも約 4.9 CU）で上限 20 CU 以内。最終残高 **112.48 CU**（予備 28 CU を大幅に維持）。詳細は `CU_USAGE.md`。
- 使用 GPU: T4（Qwen2.5-VL-3B, Qwen3-VL-4B, SmolVLM2-2.2B の fp16 推論）、L4（Qwen3-VL-8B の bf16 推論）。推論のみで学習・量子化なし。

## 1. 実施した研究
### RQ1 大型 VLM 比較（`MODEL_COMPARISON_REPORT.md`）
- 公開評価 2 セット: **LongVideoBench** validation 15 動画・40 問（5/15/30 分各 5 動画、字幕あり・音声なし）と **Video-MME** test 15 動画・45 問（同帯、音声＋字幕あり）。
- 代表条件 `frames32_full`（32 フレーム＋タイムスタンプ＋字幕＋音響タグ）の正解率（n=40/45、Wilson 95% CI は約 ±10–15pt）:

| モデル | GPU | LongVideoBench | Video-MME | 合計 (85) | 無効回答 |
|---|---|---:|---:|---:|---:|
| Qwen3-VL-8B | L4 bf16 | 55.0% | 66.7% | 61.2% | 0 |
| Qwen2.5-VL-3B | T4 fp16 | 60.0% | 60.0% | 60.0% | 0 |
| Qwen3-VL-4B | T4 fp16 | 50.0% | 68.9% | 60.0% | 0 |
| SmolVLM2-2.2B | T4 fp16 | 47.5% | 42.2% | 44.7% | 3 |

- 8B/3B/4B は 60–61% でほぼ同等（差 1 問）。小標本のため「最強モデル」は特定できない。SmolVLM2 は軽量（VRAM 6.7–7.4GB）だが精度・無効回答で劣る。
- 長さ帯別では VMME 30 分帯が最高（Qwen3-4B 80.0%）、LvB 15 分帯が最低（40–46.7%）と傾向が割れる。小さな帯別標本と問題構成の交絡で、長編だから悪化するという結論は出ない。
- VRAM（実測ピーク）: Qwen2.5-3B 9.5GB、Qwen3-4B 11.7GB、SmolVLM2 7.4GB（T4 16GB に収まる）、Qwen3-8B 20.8GB（L4 24GB 必須）。

### RQ2 情報量・モダリティ・時系列スケーリング（`INFORMATION_SCALING_REPORT.md`）
- Video-MME 45 問で Qwen2.5-VL-3B と Qwen3-VL-4B に 8 条件を完全実施（360 問×2）。主な結果:

| 条件 | Qwen2.5-3B | Qwen3-4B | 平均入力トークン Q25/Q3 |
|---|---:|---:|---:|
| frames8 | 35.6% | 51.1% | 1291 / 1024 |
| frames16 | 46.7% | 51.1% | 2460 / 1937 |
| frames32 | 51.1% | 48.9% | 4796 / 3761 |
| frames64 | 44.4% | 51.1% | 9468 / 7409 |
| frames32 + time | 48.9% | 46.7% | 5081 / 4046 |
| frames32 + subtitles | 55.6% | **66.7%** | 9293 / 8258 |
| frames32 + audio events | 44.4% | 46.7% | 6342 / 5307 |
| frames32 full（time+subs+audio） | **60.0%** | **68.9%** | 11124 / 10089 |

- **フレーム数**: 8→16→32 で改善するが 32→64 は改善せず（Qwen2.5 は -6.7pt、Qwen3 は横ばい）。トークンは約 2 倍。T4 では 32 フレームが基準点。
- **字幕**: 最大の正効果（Qwen3-4B +17.8pt、Qwen2.5 +4.4pt）。ただし LvB では Qwen3 の full が frames32 より低く（50.0% vs 57.5%）、字幕の切り詰め・質・長さ次第で逆効果。
- **時系列メタ（タイムスタンプ）単独**: 改善なし（両モデル -1 問）。
- **音響イベントタグ**: 両モデルで悪化（Qwen2.5 -6.7pt、Qwen3 -2.2pt）。Stage6 CRNN v2 は ESC-50 学習の研究試作（precision 0.186）で映画音声は分布外。VAD・発話区間・校正済みイベントが必要。
- **LongVideoBench ミラー動画には音声トラックが無い**ため、音響・字幕・フレームの完全アブレーションは音声付き Video-MME で実施した（LvB は代表条件）。この非対称は明記する。

### RQ3 教師出力→Android 構造化イベント変換（`EVENT_CONVERSION_REPORT.md`, `ANDROID_HANDOFF.md`）
- 方式: **5 分チャンク教師抽出 → 決定論的ローカル CPU コンバータ → Narrative Event Profile v1＋厳密 Common Event v1 投影 → 軽量索引消費**。
- 実測（Qwen3-VL-4B、6 動画・190.9 分、単一＋チャンク）:
  - 教師生出力 60,844 文字 → パース 216 イベント → スキーマ有効 **215/215**（Narrative・Common 投影とも）、未知型 1 件は拒否。単一 76 件・チャンク 139 件、entities 179。
  - 教師が `[05:00, 05:23]` の MM:SS を多用して生 JSON の半数が壊れたため、時刻正規化を追加（これなしではチャンク 22 中 11 失敗）。トークン上限による truncation はオブジェクト救助で対応。
  - 保存量: JSONL 約 1,017 B/分、**zlib 約 137 B/分（8 KB/時）**、compact 164 B/分。字幕全文の 41,573 文字に対し zlib で 63%。JSONL は字幕の 4.67 倍で冗長。
  - イベントのみ QA（同一教師のテキスト回答、26 問）: 単一 65.4%、**チャンク 76.9%**、字幕全文 75.0%（字幕あり 20 問）。共通 20 問でチャンク 75.0%＝字幕 75.0%。ただし平均入力トークンはチャンク 7,366 対字幕 2,800 で**イベント JSONL の方が高コスト**。チャンク化は単一より +3 問（+11.5pt）。
  - Java 17 参照コンシューマは 39 イベントを 27.45 ms で検証・索引し、時間検索 0.0038 ms・エンティティ検索 0.0006 ms。10,000 イベントでも索引 7.28 ms・検索 0.030 ms。Android 実機は未検証。

### RQ4 開発用ナラティブ探索（`NARRATIVE_DEV_REPORT.md`）
- 公開 CC/パブリックドメイン映画 3 本（Tears of Steel 0–300s、Sintel 888s、Night of the Living Dead 0–1800s）に 6 能力 18 問を作成。
- `frames32_full`: Qwen3-VL-4B **94.4% (17/18)**、Qwen2.5-VL-3B **88.9% (16/18)**。Qwen3-4B は画像のみ `frames32` 83.3% (15/18) で full が +2 問。能力別は両モデルとも因果・伏線・予測・過去で 3/3 が多く、人物・場面で 2/3 が散見。
- **強い汚染証拠**: イベント 0 件のテキスト入力でも 5/6 正解した設問群があり、著名作品の記憶・選択肢バイアスで解ける。dev 数値は能力の証明に使わず、**探索的参考・限界付き**として報告する。

## 2. 成果物一覧
- 計画・台帳: `RESEARCH_PLAN.md`, `PROGRESS.md`, `CU_USAGE.md`, `RESEARCH_STATE.json`, `REPRODUCE.md`
- データ・監査: `DATASET_MANIFEST.json`, `LICENSE_AUDIT.md`, `DATA_LEAKAGE_AUDIT.md`, `data/public_eval_manifest.json`, `data/vmme_public_manifest.json`, `data/dev_narrative_suite.json`, `data/narrative_event_schema.json`
- 実験: `gpu/lv_prep_media.py`, `gpu/lv_core.py`, `gpu/lv_probe.py`, `gpu/lv_run_eval.py`, `gpu/lv_extract_events.py`, `gpu/lv_event_qa.py`, `gpu/lv_restore_cache.py`, `scripts/select_public_eval.py`, `scripts/select_vmme_eval.py`, `scripts/convert_teacher_events.py`, `scripts/validate_events.py`, `scripts/prepare_event_qa.py`, `scripts/java/*.java`, `analysis/analyze_results.py`
- 結果: `results/raw/*`（eval 6 ジョブ 1,149 予測、イベント抽出・変換・QA・検証・Java 計測・準備）、`results/eval_predictions.jsonl`, `results/*.csv`, `results/summary_metrics.json`, `results/logs/*`
- イベント fixture: `event_fixtures/`（12 動画×モードの narrative/common/compact/events/summary）
- 報告書: `MODEL_COMPARISON_REPORT.md`, `INFORMATION_SCALING_REPORT.md`, `NARRATIVE_DEV_REPORT.md`, `EVENT_CONVERSION_REPORT.md`, `FAILURE_ANALYSIS.md`, `ANDROID_HANDOFF.md`, 本ファイル
- チェックサム: `results/SHA256SUMS.txt`

## 3. 達成できたこと・できなかったこと
- 達成: 独立ブランチ・独立環境、Colab GPU での 4 モデル比較、2 モデル完全アブレーション、5/15/30 分公開評価、6 能力 dev 探索、教師→構造化イベント変換の実測、Java 参照コンシューマ、CPU 集計・監査・文書化、予算内・予備維持・封印未アクセス。
- 未達・限界: 統計的に確定的なモデル優劣（n 小・CI 大）、非汚染の因果/伏線/予測ベンチマーク、Android 実機・量子化推論、8B/SmolVLM2 の全条件、イベント QA の非 LLM 軽量回答器評価、字幕チューニング、音響イベントの改善。具体策は `FAILURE_ANALYSIS.md` の各節に記載。
- 次の担当への推奨: (1) 非著名長編＋独立複数注釈で因果・伏線・予測 gold を構築、(2) 5 分数値秒固定・JSON Schema/constrained decoding で教師イベント抽出を再設計、(3) compact イベント＋検索での軽量回答器と Android 実機検証、(4) 校正済み VAD/音響イベントと字幕検索の統合、(5) Qwen3-8B の量子化・L4 条件・フレーム適応サンプリングの比較。

## 4. 予算・残高の最終確認
- 最終確認（2026-12-19 09:52 JST 頃）: 残高 **112.48 CU**、Active assignments **0**、Usage rate **0.00/hr**、`sessions` 空（Stage7 セッションも無し）。開始 121.00 CU から合計 8.52 CU の減少は Stage7（上限 40 CU）と本ラボの合算。
- 本ラボ消費の推定: T4 メイン 2h30m42s × 1.32 = 3.32 CU、L4 約 10.5 分 × 2.73/60 = 0.48 CU、初回 T4 約 14.5 分 = 0.32 CU、T4 再 QA 約 6 分 = 0.13 CU、CPU 約 0.03 CU → **合計約 4.28 CU**。同時稼働区間の残高差を全て本ラボに帰属させる保守的上限でも約 **4.93 CU** で、上限 20 CU 以内・予備 28 CU を大きく上回る残高を維持。
