# Stage 3 最終報告（日本語） — Continuous World Understanding & Autonomous Cognition Lab

- ブランチ: `research/continuous-cognition-stage3`（起点 `origin/research/continuous-cognition-stage2`、第二次コミット `33580f3`）
- 作業ディレクトリ: `research/continuous-cognition-lab/stage3/`
- 成果物コミット: **主要成果物コミット `2cc42f51a4e41782f6f4ca8e5109319dcaeb3c3d`（`2cc42f5`）**。本ファイルのコミットハッシュ追記と `results/SHA256SUMS.txt` 再生成のみを後続コミットで行い、その確定ハッシュ（`git log -1`）を最終回答で報告する。
- 注記: 本報告は**合成データの結果と実データの結果を分離**し、未実施・未検証・推定を明記する。Astra 封印評価・人手評価・Android 実機評価は**未実施**。合成結果を実作品性能として扱わない。

---

## 1. 第二次研究から改善した能力
| 能力 | 第二次（基準） | 第三次（実測） | 条件・注意 |
|---|---|---|---|
| 因果・伏線を含む記憶検索 | M_v1_lex work_equal .853（causal .500 / foreshadow .000） | **M_v3_full .860**（causal **.571** / foreshadow **.333**） | Stage2 公開独立パイロット 272 問。因果・伏線は少数質問（14 問・3 問）での**探索的改善**。causal 14 問中 8 問、foreshadow 3 問中 1 問。no_type は .798 に低下 |
| 教師の過剰 remember バイアス | v1 remember=true **93.0%**（共通 314 件） | v2 **51.0%**（多様合成 186 件では 28.0%）、remember 全体 42.4% | Qwen3-VL-8B v2 プロンプト、L4。人手ゴールドなし（v1-v2 κ .132） |
| 教師ラベル生成の速度・JSON 妥当性 | Stage2 v1 2.47 秒/件（254 件） | **1.84 秒/件**、p95 1.92 秒、**JSON 妥当 500/500** | 500 件、L4、短い JSON 出力の効果を含む |
| 自発行動の割り込み抑制 | 2 段階 ASR のみ: ASR 遅延+15%欠落で割り込み率 .417（Stage2 記録） | **即時 VAD ゲートで割り込み率 .000**（同一合成ストリーム再測 .300→.000）、重要カバー率 .833 維持 | **proxy 評価**、VAD は遅延 0・誤検出なしの理想化 |
| 長期記憶の実ストレージ削減＋復元 | Stage2 30/90 日・アクティブ比率中心 | gzip 非破壊アーカイブで**アーカイブ単体 −90.9%**、全体生比 **.772**。選択的再水和で detail_hit .530→**.882**（full_raw .885）、低重要記憶 0→**.849**、順序 .333→**.830** | 合成 QA 5 seed。90/180/365 日で同一値（45 日以降の減衰なし）。number_span .63 は未改善 |
| 物体追跡（新規に統合評価） | 未評価 | 合成 MOT で **Kalman+IoU+appearance 統合** IDF1 **.930** / HOTA .945 / IDSW 0.94 / 再登場識別 .813 / 人物混同 .034 / 2.36 ms/frame / 2.91 MB | **合成 MOT のみ**（64 seq・15,360 frames）。iou_greedy .604、kalman_iou .782、appearance .619 |
| 世界モデル・因果同定・ドリフト（新規） | 未評価 | 合成潜在ルールで構造化モデル Acc .895 / Brier .093 / 因果同定 .969 / ドリフト検出 .875（ルール変化時）/ ECE .0079 | **合成環境のみ**（32×240 step）。介入は因果同定 .906 だが行動成功率 .833 とやや低下 |
| 画面変化検出（新規） | 未評価 | 合成 160×90 で 8×8 領域最大セル F1 **.937**、ローカライズ .911、適応選択 10.4% フレームで捕捉率 .829 | **合成フレームのみ**。dHash 単独 F1 .413 |
| 実音声モデルの L4 実測（新規） | 未評価（音声は記述子中心） | Qwen2-Audio-7B: FLEURS 実音声 10 本で **5.66 秒/clip**、p95 8.41 秒、14.74 tok/s、ピーク VRAM 16.5 GB、GPU util 68.9% | 内容一致は文字 bigram Jaccard **.139** と低く、書き起こし用途は不可 |
| 独立評価提出物 | なし | Astra 公開 interface v1 準拠の**純標準ライブラリ**提出物（JSONL stdin/stdout、ids≤6、ファイル/ネットワーク/ログ/状態なし）。ローカル 272 問変換テストでスキーマ 1.0・id-hit@6 .966・3.96 ms/問 | **封印評価は未実施**。ローカル変換は全件 text 化した甘い条件。png/wav base64 は非対応 |

## 2. 改善しなかった能力・未達成
- **検索の弱点**: prediction_fact は .900 のまま（改善なし）、av_audio .500 のまま、order .889 のまま、causal .571 / foreshadow .333 は依然低い。M_v3 の全体改善は +0.7pt と小さく、公開パイロットの失敗傾向を見た後の探索的結果。
- **教師ラベルの正しさ**: 人手ゴールドがないため教師誤り率は**測定不能**。abstain は 500 件中 1 件しか出ず保留判定は弱い。v1-v2 の remember κ .13、reaction κ .37 と不一致が大きい。
- **教師の音声内容理解**: Qwen2-Audio は FLEURS 10 本で国・話題・効果音の誤りが複数（例: 日本語音声を「ヨーロッパの野球リーグ」）、bigram Jaccard .139。CER は未計測。
- **蒸留モデルの汎化**: ランダム CV .72〜.78 でも source グループ CV .40〜.57、old→new / new→old 交差 .29〜.55、leave-one-genre-out .40〜.63。ルールベース（.45〜.57）に負ける場合もある。実運用の主経路には不適。
- **長期記憶**: number_span_retention .63（full_raw 1.00）は再水和で改善せず。important_detail_hit は再水和で .934→.908 とわずかに低下（競合）。90/180/365 日の差は本設計では生じない（時間減衰なし）。
- **画像/音声モダリティ**: 独立提出物は png/wav の base64 を解釈しない。Stage3 で新規の Qwen3-VL 画像キャプション/VQA 評価は実施せず（テキスト教師ラベルのみ）。
- **データ目標**: 64 作品・32 封印作品・1280 問は**未達**。実作品・人手注釈・封印セットは作っていない。教師ラベル 5000〜15000 件拡張も**未達**（500 件で停止）。
- **実環境・人手・実機**: Astra 封印評価、人手評価（自然さ・感情・教師正解率）、Android 実機評価は**すべて未実施**。15000 件データ・Drive 重みは未取得/未アクセス。
- **失敗・運用**: Qwen2-Audio 初回は WAV が IEEE float で `wave` に読めず 0/10、次に VRAM 残留で OOM、カーネル再起動と `scipy.io.wavfile` で解決。Colab 接続断時はリモートカーネルが動き続けるため CU 消費に注意。

## 3. 使用作品・データ規模
| データ | 規模 | 種別 | 用途 |
|---|---|---|---|
| Stage3 合成開発コーパス `data/dev_worlds/` | **32 作品・16 ジャンル・64 セッション**（各 30 分×2、7 日間隔）、visual_observations 23,040、audio_observations 11,520、av_audio_events 5,760、events 5,760 | **完全合成** `synthetic_oracle` / `train_dev_synthetic_procedural` | 追跡・世界モデル・音声欠落・マニフェスト・教師入力 186 件 |
| Stage2 独立パイロット `stage2/data/independent_v2` | **6 作品・297 records・272 問**（answerable 272、reject 0） | 公開・探索的（実フレーム＋自作テキスト＋FLEURS 記述）。封印ではない | 検索回帰・M_v3 評価・音声欠落・提出物ローカル変換テスト |
| Stage2 統制 v2 `controlled_v2` | 5 seed（42/101/202/303/404） | 合成 QA | 記憶 90/180/365 日・再水和・検索回帰 |
| 教師品質プール | **500 件**（Stage2 既存ユニーク 314＋Stage3 合成 186） | 開発用・モデル教師 | v2 再ラベル・蒸留・OOD 監査 |
| FLEURS ja_jp dev 実音声サブセット | **10 クリップ**（7.74〜19.86 秒） | **実音声**、CC-BY-4.0、公式 tar 179,387,192 B を Colab 一時取得 | Qwen2-Audio レイテンシ・内容一致・VRAM |
| 合成 MOT | 64 シーケンス（32 作品×2）× 240 フレーム = **15,360 フレーム**、GT 検出 933 | 合成 | 追跡 5 方式 |
| 合成画面変化 | 8 シーケンス（train 4 / test 4）× 240 フレーム（160×90）、テスト 960 フレーム | 合成 | 変化検出・領域・適応選択 |
| 合成潜在ルール世界 | 32 ワールド × 240 step = 7,680 評価点 | 合成 | 世界モデル・因果・予測・ドリフト |

- 実データでの定量は FLEURS 実音声 10 本（音声モデルのみ）と Stage2 公開パイロット（既存の実フレーム＋テキスト素材）に限られる。Stage3 で新規に実作品を収集・アノテーションしていない。

## 4. 最も有効だった技術
1. **構造化された型・時間・因果メタデータに基づく検索（M_v1/M_v3）**: work_equal .853（Stage2）、型フィルタ除去で −5.3pt。Stage3 の `cause` 辺・有効期間・伏線モチーフ照合で因果 +7.1pt・伏線 +33.3pt（小標本・探索的）。
2. **即時 VAD による発話抑制ゲート**: ASR 遅延＋欠落時の割り込み率 .300→.000、カバー率 .833 維持（proxy）。
3. **gzip 非破壊アーカイブ＋選択的再水和＋再ランキング**: detail_hit .530→.882、低重要記憶 0→.849、順序 .333→.830、ストレージ全体比 .772（合成）。
4. **Kalman+IoU+appearance の統合追跡**: IDF1 .930、再登場 .813、混同 .034（合成 MOT）。単独方式（Kalman のみ・appearance のみ）より明確に優位。
5. **潜在状態を明示した構造化世界モデル**: Brier .093・Acc .895・因果同定 .969・ECE .0079（合成）。観測相関（Acc .805）より優位。
6. **8×8 領域差分＋パン補正＋適応的フレーム選択**: 合成画面変化 F1 .937、10.4% フレームで捕捉率 .829。
7. **教師プロンプト v2 の remember 厳格化**: remember=true 93%→51%、JSON 妥当 100%、1.84 秒/件。
8. **INT8 量子化した 3 KB 線形重み**: 性能低下実質ゼロ（−0.0003〜−0.006、むしろ微増）。ただし OOD 精度は低い。

## 5. 採用すべきでない技術（現時点の実測に基づく）
- **即時発話**: 割り込み率 1.000（遅延時 .600）、反復違反 4.0、重要カバー率 .269。
- **dHash 単独の画面変化検出**: Recall .26、F1 .413（合成）。微小 UI 変化を取りこぼす。
- **appearance 単独の物体追跡**: IDSW 135.8、人物混同 .242。**Kalman 単独**も再登場識別 0。統合必須。
- **蒸留モデル単独での本番判断**: source グループ CV .40〜.57、OOD .29〜.55。ルール＋構造化に劣る場面がある。学習重みは補助に留める。
- **音声教師出力の詳細書き起こし利用**: FLEURS 10 本で bigram Jaccard .139、国・効果音の誤断定。要約・言語判定の粗い補助以上には使わない。
- **B 系大規模モデルの端末常駐**: Qwen3-VL 8B / Qwen2-Audio 7B は L4 で 16.5〜16.8 GB VRAM（端末非現実的）。教師生成はクラウド GPU のみ。
- **介入を無条件に増やす設計**: 合成世界モデルで介入は因果同定を高めるが行動成功率・後半成功率をやや下げた（.857→.833 / .895→.847）。コスト考慮が必要。
- **「ランダム CV が高い蒸留モデル」の採用**: source グループ CV・OOD を確認せず採用してはならない。

## 6. 未知環境での実測（正直な整理）
- **真の未知環境（Astra 封印テスト）実測: 未実施**。封印データ・正解・非公開素材にはアクセスしていない。よって封印環境での正答率・回答率・キャリブレーションは不明。
- **未知性に近い代理実測**:
  - Stage3 合成開発コーパス 32 作品・16 ジャンル（合成手続き型、未知ジャンル構成を含むが実作品ではない）: 追跡 IDF1 .930、世界モデル Acc .895、画面変化 F1 .937、適応選択捕捉率 .829。
  - FLEURS dev 実音声 10 本（未知の実音声）: Qwen2-Audio 5.66 秒/clip、内容 bigram Jaccard .139（低い）。
  - Stage2 公開独立パイロット（6 作品・272 問、封印ではない）: M_v3 .860、M_v1 .853、Java .608、OldB0 .569。
  - 独立提出物ローカル変換テスト（全件 text 化）: スキーマ 1.0、id-hit@6 .966、3.96 ms/問。実評価条件とは異なる。
- 結論: **未知の実環境での性能は未検証**。合成・公開パイロットの数値を実作品性能として報告しない。

## 7. GPU 時間・CU
- 開始残高 **125.25 CU** → 最終残高 **124.03 CU**、第三次消費 **1.22 CU**（上限 90 CU の約 1.4%）。最低予備 28 CU に対して残り 96.03 CU の余裕。
- L4 実測レート 2.73 CU/hr、GPU セッションは **`engawa-stage3-l4` 1 台のみ**（同時最大 1）、セッション総時間 約 26 分。
- 内訳:
  - Qwen2-Audio-7B（10 実音声クリップ）: ロード 18.0 秒、推論平均 5.66 秒/clip、p95 8.41 秒、14.74 tok/s、ピーク割当 VRAM 16,512.6 MB、GPU util 平均 68.9%、総 81.3 秒。
  - Qwen3-VL-8B（教師ラベル v2 500 件）: ロード 81.9 秒、1.84 秒/件、p95 1.92 秒、13.99 tok/s、ピーク割当 VRAM 16,830.8 MB、総 1,007.1 秒（16.8 分）。
  - モデル download・カーネル再起動・WAV 形式失敗・OOM 復旧を含む。
- 終了時確認: 出力 download → `colab stop -s engawa-stage3-l4` → `sessions` **No active sessions found**、`usage` **Current balance 124.03 / Usage rate 0.00/hr / Active assignments 0**。
- 有料 API 呼び出し 0、追加 CU 購入 0、GCP 追加課金 0、有料データセット 0。CPU 実験はローカル venv（CU 消費なし）。

## 8. 蒸留モデル容量・性能
- タスク: `reaction_non_silent`（pos 160 / neg 340）と `remember_true`（pos 212 / neg 288）、教師 v2 ラベル 500 件。
- 特徴量 289 次元（256 文字ハッシュ＋手作り特徴）、CPU。
| モデル | reaction: ランダムCV / sourceグループCV | remember: ランダムCV / sourceグループCV | 容量 | INT8 |
|---|---|---|---|---|
| Rule | .578 / — | .561 / — | 0 B | — |
| LogisticRegression | .649 / .420 | .692 / .401 | **3,082 B / 3,063 B（JSON）** | 低下なし（−0.0003 / −0.006 はむしろ微増） |
| DecisionTree | .721 / **.529** | .778 / **.573** | 6.5 KB / 6.3 KB | — |
| GBDT | .725 / .469 | **.782** / .454 | 271.9 KB | — |
| MLP | **.729** / .487 | .752 / .414 | 320.4 KB / 319.4 KB | — |
| SmallTransformer（1層 d=32, 4 heads, 60 epoch, CPU） | .691 | 未計測 | 未保存 | — |
- OOD 交差: reaction 線形 old→new .362 / new→old .294、ルール .451 / .567。remember 線形 old→new .546 / new→old .329。leave-one-genre-out 平均は .40〜.63。
- 保存重み: `results/distilled_stage3_reaction_non_silent_linear_weights.json`（3,082 B）、`results/distilled_stage3_remember_true_linear_weights.json`（3,063 B）。独立評価提出物には**未使用**。
- 教師ラベル 500 件の範囲では容量 3 KB の線形＋INT8 が最も実用的だが、OOD 精度は低く、**性能を主張できるのは同一 source 内のランダム CV に限る**。

## 9. Android へ移植可能な成果
- 詳細は `ANDROID_INTEGRATION_HANDOFF.md`（Android 本体は未変更、実機評価は未実施）。
- 有望: (1) Kalman+IoU+appearance 統合追跡（合成 IDF1 .930）、(2) 即時 VAD 発話抑制（遅延時割り込み .300→.000）、(3) gzip 非破壊アーカイブ＋選択的再水和（detail .530→.882、順序 .333→.830、容量比 .772）、(4) 型・`cause`・有効期間を使う因果/目的/伏線リゾルバ、(5) remember 厳格化ルール、(6) 3 KB 線形重み＋INT8（ただし OOD 検証後）。
- 注意: 実カメラ/画面キャプチャ、実 VAD/ASR、端末速度・RAM・電池・プライバシーは未検証。大規模モデルの端末常駐は非現実的。端末内汎用 LLM は不使用。

## 10. 今後の研究
1. **Astra 封印評価の実施**と独立記録（最優先）。
2. **人手ゴールドの小規模厳格評価セット**（因果・伏線・AV・画像のみ質問、60〜120 問）と人手による教師校正。
3. **実作品・実画面の評価**: 追跡・画面変化・世界モデルの合成結果を実映像で検証。
4. **因果・伏線検索の強化**: メタデータ `cause` に依存しない暗黙因果・言い換え、マルチホップ。foreshadow は 3 問しかなく追加評価必須。
5. **記憶再水和の改善**: number_span .63 の解決（数値専用索引）、アーカイブ top-k 拡大、競合解消。
6. **教師品質**: abstain 判定の再設計、confidence 較正、Qwen2-Audio の CER 測定と音響イベント評価。
7. **蒸留/OOD**: 5000〜15000 件拡張の前に、source グループ CV・人手検証で改善を確認。学習モデルは補助に限定。
8. **独立提出物の強化**: png/wav base64 の軽量デコード、不確実時の保留較正。

## 11. 独立評価担当（Astra）への引き継ぎ
- 詳細は `INDEPENDENT_EVALUATION_HANDOFF.md`。提出物は `stage3/independent_submission/`（`predict.py`, `interface.py`, `run.py`, `config.json`）。
- 実行: `cd independent_submission && python run.py < requests.jsonl > responses.jsonl`。
- 準拠: JSONL stdin/stdout、1 行独立、可視フィルタ `available_ms<=now_ms && media_ms<=cap_ms`、出力 `{qid, answer|null, ids<=6}`、保留 `(null, [])`、純標準ライブラリ、ファイル/ネットワーク/ログ/クエリ間状態なし。
- **未実施**: 封印評価は実行していない。**封印データ・正解・非公開素材にはアクセスしていない**。ハッシュは `results/SHA256SUMS.txt` に固定。
- 既知の制限: png/wav base64 非対応（テキスト証拠のみ）、蒸留重み不使用、因果は表層語彙のみ、回答率が高く保留が少ない。封印評価では誤答率・保留・画像/音声質問・レイテンシを独立に測られたい。

## 12. 全成果物の保存先とコミット
- 保存先: `Engawa-research-stage3/research/continuous-cognition-lab/stage3/`（ブランチ `research/continuous-cognition-stage3`）。
- 必須 29 ファイル:
  - `STAGE3_FINAL_REPORT_JA.md`, `STAGE3_RESEARCH_PLAN.md`, `STAGE3_PROGRESS.md`, `STAGE3_BASELINE_AUDIT.md`
  - `DATASET_MANIFEST.json`, `DATASET_LICENSE_AUDIT.md`, `DATA_LEAKAGE_AUDIT.md`
  - `VISUAL_UNDERSTANDING_REPORT.md`, `OBJECT_TRACKING_REPORT.md`, `AUDIO_UNDERSTANDING_REPORT.md`, `MULTIMODAL_FUSION_REPORT.md`
  - `WORLD_MODEL_REPORT.md`, `CAUSAL_REASONING_REPORT.md`, `PREDICTION_REPORT.md`
  - `LONG_TERM_MEMORY_REPORT.md`, `MEMORY_REHYDRATION_REPORT.md`
  - `AUTONOMOUS_REACTION_REPORT.md`, `EMOTION_CONTINUITY_REPORT.md`
  - `TEACHER_QUALITY_REPORT.md`, `DISTILLATION_REPORT.md`, `OOD_GENERALIZATION_REPORT.md`
  - `MODEL_COMPARISON.csv`, `ABLATION_RESULTS.csv`, `FAILURE_ANALYSIS.md`
  - `ANDROID_INTEGRATION_HANDOFF.md`, `INDEPENDENT_EVALUATION_HANDOFF.md`, `REPRODUCE.md`, `CU_USAGE.md`, `RESEARCH_STATE.json`
- 追加成果物: `results/`（全実験 JSON/CSV/ログ、蒸留線形重み 2 件、`SHA256SUMS.txt`）、`scripts/`（再現スクリプト）、`gpu/`（L4 スクリプト、ログ、`outputs/` の教師 v2 500 件・音声キャプション 10 件・指標）、`data/dev_worlds/`（合成コーパス）、`data/teacher_quality_items.jsonl`、`data/audio_clips.json`、`astra_handoff/`（公開 handoff・interface）、`independent_submission/`。
- コミット: 主要成果物コミット **`2cc42f51a4e41782f6f4ca8e5109319dcaeb3c3d`（`2cc42f5`）**、その後に本ハッシュ追記・`SHA256SUMS.txt` 再生成のみのメタコミット（`git log -1`、最終回答で報告）。起点は `33580f3`。研究ブランチのみ push し、Android 本体・第一次研究・監査ブランチは変更していない。
