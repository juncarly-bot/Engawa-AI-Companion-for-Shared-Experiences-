# Stage 4 研究計画 — Real-World Continuous Cognition

## 0. 目的・制約
- 第三次研究 `research/continuous-cognition-stage3`（最終コミット `4d00f9d1a2c5de7ef3b4d8bbfa7a356363af548a`）から `research/real-world-cognition-stage4` を作成し、実作品・実データでの継続的認知（視覚・聴覚・時間・世界モデル・長期記憶・自発行動・蒸留・Android移植性）を評価する。
- **合成データの性能を実作品の性能として扱わない**。実作品評価基盤と独立評価（Astra封印）を分離する。
- 予算: 第四次新規消費上限 **90 CU**、最低予備 **28 CU**（開始残量 124.03 CU、終了時残高は `CU_USAGE.md`）。有料外部APIなし、追加課金なし、既存Android本体・main・過去研究ブランチ変更禁止。
- 研究ブランチのみ push。Astra 封印テスト・正解・非公開素材にはアクセスしない（公開 handoff/interface のみ）。

## 1. Phase 計画と実行範囲（現実的制約を明記）
| Phase | 計画 | 本セッションの到達 |
|---|---|---|
| 0 | 第三次研究の監査・SHA検証・主要結果再現・データ資産確認 | 完了（`BASELINE_AUDIT.md`）。M_v1 .853 / M_v3 .860 / causal .5714 / foreshadow .3333 を再現。Stage-3 SHAは元ワークツリーで 86/86 一致、Windows新規チェックアウトで CRLF により53ファイルの生バイトハッシュが変わることを発見し `.gitattributes * -text` を導入 |
| 1 | 実作品・独立評価基盤 | **一部のみ**。実データ4種（FLEURS ja dev 実音声、ESC-50 実環境音2000、COCO val2017 実画像120、公共ドメイン小説2冊）を構築。32実作品/32独立ソース/1280問の統一QAセットは**未達**。ライセンス・出典・非保存方針を `DATASET_MANIFEST.json` / `LICENSE_AUDIT.md` に記録 |
| 2 | 視覚認識・追跡・フレーム選択 | 実画像: COCO val2017 120枚で YOLOS-tiny / DETR-ResNet50 の実測（`REAL_WORLD_VISUAL_REPORT.md`）。実映像追跡・実ゲームHUD・実画面変化の新規GT評価は**未実施**（Stage3合成結果を参考値として分離記載） |
| 3 | 聴覚認識・音響イベント | 実音声: FLEURS 40本 Whisper base/small CER、FLEURS 10本 Qwen2-Audio、ESC-50 2000本 AST/CLAP/log-mel（`AUDIO_RECOGNITION_REPORT.md`） |
| 4 | 視聴覚融合・世界モデル | 実映像+実音声の同時GT融合は**未実施**。Stage3合成の時間ずれ評価と、実音声・実画像の個別結果、実小説の自動因果プローブを分離して報告。実世界モデルは未達 |
| 5 | 因果・伏線・予測 | 公共ドメイン小説から明示的接続表現（ので/ため）で自動抽出した因果ペア160問で M_v3 因果リゾルバを実テキスト検証（自動ラベル、人手ゴールドではない）。伏線・予測の実作品評価は**未実施** |
| 6 | 長期記憶 | 公共ドメイン小説2冊（1252チャンク、121問）で90/180/365/730日漸増記憶・gzipアーカイブ・選択的再水和・ salient-token インデックスを評価。Stage2統制合成5seedでも再検証（`LONG_TERM_MEMORY_REPORT.md`） |
| 7 | 自発的行動・共同体験 | 新規の実ユーザー/実作品評価は**未実施**。Stage3のproxy結果を引き継ぎ、限界を明記（`SPONTANEOUS_BEHAVIOR_REPORT.md`） |
| 8 | 教師品質・蒸留 | Stage3教師v2 500件を再利用し、特徴量改良・sourceグループCV・OOD・INT8・ルール一致を再評価。独立ソース Macro-F1 は目標 .70 未達のため **500→2000以降の拡張は停止**（`DISTILLATION_REPORT.md`, `OOD_EVALUATION_REPORT.md`） |
| 9 | Android向け最適化 | デスクトップCPUベンチマーク・静的モデル容量解析・A/B/C分類・仮定に基づくAPI費用推定（`ANDROID_FEASIBILITY_REPORT.md`, `API_COST_REPORT.md`）。Android実機/エミュレータ評価は**未実施** |
| 10 | 独立評価提出物・総合監査・最終報告 | Astra公開 interface の Stage3 提出物を引継ぎ・固定。PNG/WAV入力対応は**未実装/未検証**。封印評価は**未実施**。全必須31成果物を作成 |

## 2. 目標値に対する姿勢
- 目標（実作品追跡IDF1 .85、画面変化F1 .85、因果 .75、伏線 .65、音声 .75、長期記憶 detail_hit .90、数値保持 .85、発話割り込み .05以下、重要イベント反応率 .85、蒸留独立ソース Macro-F1 .70）は努力目標。
- 実データで測ったものと未実施を分離し、達成/未達をそのまま報告する。合成評価の数値を実作品の数値として流用しない。
- 数合わせの重複・同一生成規則の水増しは行わず、データ規模の不足は `FAILURE_ANALYSIS.md` に明記する。
