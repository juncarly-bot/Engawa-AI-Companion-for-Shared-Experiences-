# Long-Video Teacher Lab 研究計画（Stage7 独立研究）

## 0. 位置づけと制約
- リポジトリ: `kizoku777/Engawa-AI-Companion-for-Shared-Experiences-`
- 起点: `origin/research/perception-stage6` 固定コミット `4ce1af3736bcb82070041771b3093e065d343c3a`
- 新規ブランチ: `research/long-video-teacher-lab`
- 独立作業環境: 別ディレクトリ `Engawa-long-video-teacher-lab` を新規 clone（Stage7 の `Engawa-research-stage7` / ブランチ `research/multimodal-stage7` とは作業ツリー・未追跡ファイル・セッションを共有しない）
- 保存先: `research/long-video-teacher-lab/`
- GPU 予算: **追加最大 20 CU**（Stage7 とは別枠）。Stage7 の上限 40 CU と合わせても開始残高 121.00 CU から最低予備 **28 CU** を割らないよう、各セッション前後で Colab CLI `usage`/`sessions` を記録し、`CU_USAGE.md` で台帳管理する。Stage7 のセッションには一切触れない（停止・exec・upload しない）。
- 有料 API・追加課金: **禁止（未使用）**。Colab GPU 上のオープンソースモデル推論のみ。
- Astra 封印評価: **アクセスしない**。使用データは公開評価データ（LongVideoBench validation の公開サブセット）と、公開 CC/パブリックドメイン映画から作った開発用ナラティブスイートのみ。
- 生メディア・大容量モデル重み・字幕 tar はコミットしない（Colab 上で一時取得・破棄）。コミットするのは自作コード、選択した QA マニフェスト、数値結果、イベント fixture、文書、SHA256。
- すべての数値で **実測 / 開発用 / 公開評価 / 未検証** を明記する。Android 実機検証は行わない。

## 1. Stage7 との非重複（独立した研究軸）
| 項目 | Stage7 の学習・評価作業 | 本ラボ |
|---|---|---|
| 追跡・ReID | MOT17 検出器/追跡器/ReID 学習 | 扱わない |
| 実ゲーム HUD・画面変化 | ゲーム HUD CNN / フレーム選択 HGB 学習 | 扱わない |
| 音響イベント学習 | CRNN/Conformer 等の再学習・蒸留 | **再学習しない**。Stage6 公開済み `s6_audio_crnn_v2.onnx` を音響イベントタグ抽出の既存ツールとして推論利用するのみ |
| ASR 改善 | 音声強調・ASR 比較 | ASR モデル改善はしない（字幕チャネル実験のための文字起こしに既存 Whisper を使う場合のみ） |
| 世界モデル・保留 v4 | ルール/GRU/Temporal Transformer、reject v4 | 長編映像 VLM の能力比較・情報量スケーリング・教師出力→構造化イベント変換 |
| 軽量化・蒸留 | 生徒モデル学習・量子化 | 教師 VLM は推論のみ。Android 軽量認知エンジン向けの **構造化イベント変換方式** と参照実装を研究 |
| データ | MOT17/ESC-50/FLEURS/ゲーム等 | LongVideoBench validation 公開サブセット（15動画・40問、5/15/30分）＋公開映画の開発用ナラティブスイート（18問） |

## 2. 研究質問
- **RQ1 モデル比較**: Colab GPU で動かせるオープンソース動画対応 VLM（SmolVLM2-2.2B / Qwen2.5-VL-3B / Qwen3-VL-4B / Qwen3-VL-8B 等、実測で動いたものを採用）は、5/15/30 分映像の人物・場面・過去・関係/因果 proxy をどの程度理解するか。
- **RQ2 情報量スケーリング**: フレーム数（8/16/32/64）、字幕、音響イベント、時系列メタデータ（タイムスタンプ/チャンク境界）を段階的に変化させ、入力情報量と正解率・推論コストの関係を測る。
- **RQ3 教師→Android 構造化イベント変換**: 大規模 VLM の理解出力を、Android の軽量認知エンジンが読める構造化イベント（Engawa Common Event v1 互換エンベロープ＋物語イベントプロファイル）へ変換・検証・圧縮する方式を設計し、スキーマ妥当性、イベント被覆、テキスト量削減、イベントのみ文脈での QA 保持、CPU 変換コストを測る。単一パスと 5 分チャンク階層抽出を比較する。
- **RQ4 ナラティブ能力（探索）**: 因果・伏線・予測・過去の出来事について、公開映画 3 本（5/15/30 分）の開発用プローブで、フレームのみ vs 字幕/音響/時系列付与、および prefix 条件（伏線・予測は未来を見せない）を比較する。著名映画の学習汚染は限界として明記する。

## 3. 使用データ
### 3.1 公開評価（LongVideoBench validation サブセット）
- 公式: LongVideoBench (NeurIPS 2024), validation split, CC-BY-NC-SA 4.0（非商用研究）。HF ミラー `Jialuo21/LongVideoBench` の動画・注釈、`lccshunli/LongVideoBench` の公式字幕 tar を **Colab 上で一時取得**（リポジトリには生ファイルを置かない）。
- 選定: `scripts/select_public_eval.py` で 5 分帯（270–390s）・15 分帯（840–1020s）・30 分帯（1500–2100s）から各 5 動画、計 15 動画・40 問。カテゴリ/トピック/ファイルサイズ/Level の多様性で固定し、プロンプト調整には使わない held-out 公開評価とする。
- 公式 question_category は 17 種の関係コード。明示的な因果・伏線・予測ラベルは無いため、6 能力への対応は **proxy マッピング**（`scene`/`person`/`past_causal`/`scene_causal`/`scene_past`）として提示し、L1/L2 別の内訳も併記する。
- 字幕: 公式字幕 JSON（`{start,end,line}`）を字幕チャネルに使用。

### 3.2 開発用ナラティブスイート
- `data/dev_narrative_suite.json`: 公開 CC/パブリックドメイン映画 3 本（Tears of Steel 0–300s / Sintel 全 888s / Night of the Living Dead 1968 0–1800s）について、6 能力（人物・場面・因果・伏線・予測・過去）各 3 問、計 18 問を公開字幕・公開あらすじから著者が作成。
- 伏線・予測の設問は未来の展開を見せない prefix 動画（TOS 0–40s、Sintel 0–300s、NOTLD 0–600s）で評価し、他はクリップ全体で評価する。
- 限界: 著名作品のため事前学習汚染の可能性、著者 1 名による小規模開発セット、主観的判断が入る設問。**封印評価ではなく探索用**と明記。

## 4. 実験条件（RQ2）
動画は全モデル共通の前処理（恒等なフレーム時刻・最大辺リサイズ）で統一し、画像リスト＋テキスト文脈として入力する（モデル間で同一フレーム・同一プロンプト）。条件:
1. `frames8` / `frames16` / `frames32` / `frames64`（フレームのみ、時系列メタなし）
2. `frames32+time`（各フレームにタイムスタンプ＋動画長/チャンク境界）
3. `frames32+subs`（公式字幕/文字起こし）
4. `frames32+audio`（Stage6 CRNN v2 による音響イベントタグ列）
5. `frames32+subs+audio+time`（全チャネル）
6. 原則として `frames64+subs+audio+time`（大モデル比較の既定条件）
- 主要比較は 2 モデル（例: Qwen2.5-VL-3B と Qwen3-VL-4B）で全条件、他モデルは代表性条件で比較。GPU 予算・時間に応じて条件数を調整し、実際に測った条件のみ報告する（未実施を実施と書かない）。
- 指標: 正解率（全体・length bucket・level・ability proxy・category）、有効回答率、入力フレーム数/文字数/推定トークン、推論時間、VRAM。
- 限定: フレームは均等サンプリング（音声・動きの連続情報は失う）、多肢選択、40 問で CI は広い。ブートストラップ/Wilson 区間を併記。

## 5. 教師→Android 構造化イベント変換（RQ3）
- 既存 `stage6/EVENT_SCHEMA.json`（Engawa Common Event v1）の必須エンベロープ（event_id/session_id/media_ms/available_ms/source/confidence/entity_ids/attributes/evidence_ids/expires_at/model_version/state）を維持しつつ、教師 VLM の物語理解を表す `Engawa Narrative Event Profile v1` を定義（event_type: person_appearance, scene_state, action_event, causal_link, foreshadow_hint, prediction, past_reference, summary など）。Android 既存 Common Event v1 へは `importance_event`/`visual_object`/`memory_item` + `attributes.narrative_type` の crosswalk で流せるようにする。
- 教師プロンプト: チャンク（例: 5 分窓）または全体から JSON 配列のみを出力。構造化は「教師の自由文→ローカル CPU の決定論的コンバータ」で正規化（JSON 抽出、必須フィールド補完、時刻 clamp、信頼度割当、entity 正規化、evidence_id 紐付け、state 分離、重複統合、推移リンク）。
- 比較: (a) 単一パス全体抽出 vs (b) 5 分チャンク抽出→決定論的マージ。3 長さ帯から代表動画（例: 各帯 1 本＋ナラティブ開発 1–2 本）で実施。
- 評価: JSON 妥当率、イベント数/分、エンティティ数、元字幕比の文字/推定トークン削減率、イベント被覆（公式 position や gold answer 語との照合は proxy と明記）、イベント JSON のみを文脈にしたテキスト専用 QA（同一教師のテキスト推論）と字幕全文文脈・動画文脈の比較、ローカル CPU 変換・検索レイテンシ、JSONL/zlib サイズ。
- 成果物: `docs/EVENT_CONVERSION_SPEC.md`, `data/narrative_event_schema.json`, `scripts/convert_teacher_events.py`, `scripts/eval_event_consumer.py`, `event_fixtures/*.jsonl`, `ANDROID_HANDOFF.md`。純 Java 参照コンシューマ（JDK 17、Android 非依存）でイベント読込・タイムライン検索・根拠参照の CPU 実測も行う（Android 実機ではないと明記）。

## 6. 成果物
- 計画・進捗・CU 台帳: `RESEARCH_PLAN.md`, `PROGRESS.md`, `CU_USAGE.md`, `RESEARCH_STATE.json`
- データ/ライセンス/漏洩監査: `DATASET_MANIFEST.json`, `LICENSE_AUDIT.md`, `DATA_LEAKAGE_AUDIT.md`
- 実験: `scripts/`, `gpu/`, `results/*.json`, `results/*.csv`, `MODEL_COMPARISON.csv`, `ABLATION_RESULTS.csv`
- 報告書: `MODEL_COMPARISON_REPORT.md`, `INFORMATION_SCALING_REPORT.md`, `NARRATIVE_DEV_REPORT.md`, `EVENT_CONVERSION_REPORT.md`, `FAILURE_ANALYSIS.md`, `ANDROID_HANDOFF.md`, `FINAL_REPORT_JA.md`, `REPRODUCE.md`
- 再現性: `results/SHA256SUMS.txt`、ログ（UTF-8 変換済み）、fixture。
- commit・push: `research/long-video-teacher-lab` を origin に push。

## 7. 実行順序（CPU 優先、GPU は短時間セッション）
1. CPU: データ選定・マニフェスト・dev suite・スクリプト作成、計画/台帳記録。
2. GPU セッション 1（T4 予定）: 環境/モデル疎通プローブ → メディア準備（動画一時取得、フレーム/字幕/音響イベント/文字起こしキャッシュ）→ モデル別評価（出力を逐次保存・download）。必要なら同一セッション内で exec を分け、各段階で download。
3. 必要に応じ GPU セッション 2（L4/T4）: 大型モデル追加または不足条件。各セッション後に必ず stop・usage・sessions 確認。
4. CPU: 集計・イベント変換・Java 参照コンシューマ検証・文書・SHA256・commit/push。
5. 最終確認: 残高 ≥ 28 CU、本ラボ消費 ≤ 20 CU（同時実行時は残高差を保守的上限として計上）、Stage7 セッション未干渉、sessions 空（Stage7 分を除く）。
