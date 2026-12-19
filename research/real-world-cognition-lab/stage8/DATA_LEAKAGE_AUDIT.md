# Stage 8 データ漏洩・分離監査（DATA_LEAKAGE_AUDIT）

- 監査日: 2026-12-19 / ブランチ `research/active-perception-stage8`
- 区分: 学習 / 開発（閾値・校正・選択） / 新規独立テスト を分離し、各実験で何をどこに使ったかを記録する。漏洩を発見した場合は隠さず記録し、可能な範囲で Stage8 で修正する。

## 1. 再監査で発見した既存研究の漏洩・注意点
| 研究 | 発見 | Stage8 の対応 |
|---|---|---|
| Stage7 追跡/ReID | ReID full fine-tune は dev 10/13 を含む MOT17 train 6 系列（02,04,05,09,10,13）で実施され、dev 10/13 が学習に含まれていた（dev 選択が楽観的）。test 11 は未使用。 | **Stage8 で ReID を 02,04,05,09 のみで再学習（clean split）**。dev 10/13・test 11 は完全未見。`s8_tracking.py` は clean ReID を主に使い、Stage7 ReID は比較用に明示。 |
| Stage7 YOLO11s-FT | 検出器学習に dev 10/13 を含む6系列を使用（test 11 は除外）。 | Stage8 では YOLO FT の dev 結果を「楽観的（dev漏洩あり）」と明記。public FRCNN 検出は MOT17 GT 学習ではないため dev 選択に使用。融合検出器も同様に注記。test 11 は YOLO FT 学習に未使用。 |
| Stage7 画面変化 | OLD3本（bbb/tos/ed）に合成制御イベントを学習し、NEW5本で独立評価。閾値は OLD のみ。 | Stage8 は bbb/tos を学習、**ed を閾値校正に分離**、NEW5本（Stage7 新規評価と同一）をテスト、Sita/Night/HGF は追加のクロスドメインクリップ評価のみ（学習・校正不使用）。 |
| Stage7 音響 | ESC-50 folds1-2 train / fold3 val / folds4-5 test、混合 seed607（Stage6と同一）。 | 同一分割・同一混合seedを再現し、教師再学習・校正は val fold3 のみ。**FSD50K は公式 dev/eval（アップローダー非重複）**、dev から 2,900 train / 400 val を決定論分割、eval 2,300 はテストのみ。実録音混合400本も eval のみから構築。 |
| Stage7 世界モデル / 保留v4 | 合成テンプレート・構築セット（封印・人手GTではない）。 | Stage8 は世界モデルを統合試験の状態ルール+保留v4（構築評価で検証済みの既存 v4 をそのまま利用）として接続。構築セットを人手GTとして扱わない。 |
| Long-Video Teacher Lab | LongVideoBench val 15動画・Video-MME 15動画を評価・プロンプト調整に使用。ナラティブ dev は著名作品で汚染証拠あり。 | QA-520 は **Long-Video Teacher Lab の15動画IDを除外**した212動画・520問。VMME fusion サブセットは同ラボと別の15動画・45問を新規選択（当初計画の24動画72問から、音声・字幕付きで取得できた15動画45問に確定。`vmme_fusion_questions.json`の実数）。ナラティブ評価は question_only 対照を追加し汚染警告を明記。 |
| Stage7 統合 trial | イベント正解精度未評価、real-time 15分のみ。 | Stage8 は注入した制御イベント（視覚・音響）の正確な発生時刻を GT として precision/recall を評価。注入イベントのみが GT であり、自然な映画イベントの人手 GT ではないと明記。 |

## 2. Stage 8 実験別データ分離
| 実験 | 学習のみ | 開発（校正・選択）のみ | 新規独立テスト |
|---|---|---|---|
| 視覚注意・重要イベント | OLD bbb, tos フレーム + 合成制御クリップ（17種） | OLD ed（閾値校正） | NEW sintel, spring, cosmos, spritefright, agent327（映画 proxy + 制御クリップ）、追加 Sita/Night/HGF（クリップのみ） |
| 能動的知覚 | （学習ポリシーはなし・閾値のみ） | OLD ed クリップ | NEW クリップ + NEW5 映画タイムライン |
| 追跡・ReID | MOT17 02,04,05,09（ReID clean） | MOT17 10,13 | MOT17 11（選択後1回評価） |
| シーングラフ | なし（YOLO11s COCO 事前学習 + 幾何ヒューリスティック） | なし | night, sintel, 0 A.D., SuperTux の 90 秒区間（GTなし・レビュー候補） |
| 音響イベント | ESC-50 folds1-2 + FSD50K dev train 2,900 | ESC-50 fold3 + FSD50K dev val 400 | ESC-50 folds4-5 + seed607 混合285 + FSD50K eval 2,300 + FSD eval 混合400 |
| ASR | なし（事前学習モデル） | なし | FLEURS test 新規64本/言語（Stage7の16本と非重複）、TOS 映画 SRT 40区間 |
| 融合シミュレーション | OLD train + calib クリップの実モデル出力、融合モデル学習 | 同上 | NEW クリップ + ESC test 混合の実音響出力 |
| 長編動画 QA-520 | なし（Qwen3-VL-4B zero-shot） | なし（100問サブセットは全520問から層化抽出した評価用アブレーションで、閾値・プロンプト選択には不使用） | 全520問（Long-Video Teacher Lab除外動画）+ 100問サブセット×5条件 |
| VMME fusion QA | なし（zero-shot） | なし | 新規15動画・45問（ASR/OCR/音響タグ条件も新規。当初計画24動画72問→取得可能な音声付き動画15本45問） |
| 教師イベント抽出 | なし | なし | 6動画（LVB 4 + TOS + Night 0-30min）。人手レビュー候補40件を分離 |
| ナラティブ評価 | なし | なし | 著名映画 16 MC + 4 自由記述（AI作問、question_only 対照、汚染警告） |
| 統合評価 | なし | なし | 新規注入スケジュール（15/30/60分、Sintel/HGF/Night）。注入イベント=GT、映画内容は学習に未使用 |
| Android 変換 | QAT/プルーニング fine-tune は OLD train クリップ160本 | 校正データは OLD train 特徴 | NEW クリップ・ESC test 混合・FSD eval メル特徴で変換後精度を評価 |

## 3. 投影・汚染リスク
- **事前学習汚染**: Qwen3-VL-4B / Whisper / SenseVoice / AST / CLAP は大規模データで事前学習済み。LongVideoBench/VideoMME 問題が事前学習に含まれる可能性は排除できない。QA-520 の 100 問サブセットで `question_only`（画像・字幕なし）対照を実施し、偶然水準を超える正答がないか確認する。ナラティブ評価は著名映画（TOS/Night/Sintel）であり、Long-Video Teacher Lab が示した通り記憶で解ける可能性が高いため、`question_only` 対照を併記し能力の証明には使わない。
- **教師出力の扱い**: Qwen3-VL-4B のイベント抽出・ナラティブ応答は**モデル生成物であり人手GTではない**。Teacher event の根拠評価は字幕語彙重複による代理指標に留め、人手レビュー候補 CSV を別途出力する。
- **合成・制御イベント**: 視覚制御イベント（S8拡張/Stage7互換）、融合シミュレーション、統合の注入イベントは「合成/制御」であり実世界の自然イベントの人手GTではない。映画の ffmpeg scene proxy は機械proxy。OCR数値変化 proxy は自動proxy。
- **トラッキング**: test 11 は閾値・構成選択に一切未使用（選択は dev 10/13 のみ）。ただし上位 dev 構成の安定性確認のため選択後に test で数構成を評価した場合はその事実を明記し、選択は dev のみに基づく。MOT17 GT は人手GT（公開ベンチマーク）。
- **FSD50K ライセンス**: 学習・評価とも CC0/CC-BY 3.0 のみ（非商用NC・Sampling+は不取得）。ESC-50 は CC BY-NC 4.0 のため、Stage8 音響モデル・統合の一部は非商用研究限定。
- **Stage5 凍結物**: Stage5 の凍結 reaction/remember は未使用（Stage7 と同じ）。封印 Astra データ・独立評価提出物は未変更・未アクセス。
