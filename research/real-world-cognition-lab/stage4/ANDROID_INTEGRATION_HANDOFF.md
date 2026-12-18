# Stage 4 Android 統合への引継ぎ

> Android本体・main・過去研究ブランチは未変更。Android実機/エミュレータ評価は未実施。以下は Stage4 実測と Stage3 知見に基づく移植候補・設計提言。

## 1. 分類（A: 常時端末内 / B: 必要時端末内 / C: 外部API・研究GPU）
- **A 常時候補**: ルール＋289/578次元線形ゲート（JSON 3〜6KB、INT8 314〜618B、デスクトップCPU 0.07ms/sample/289次元）、Silero VAD（約2MB、未検証）、ML Kit OCR（システム提供、未検証）、領域差分/パン補正/適応フレーム選択（Stage3合成F1 .937、選択率10.4%）。
- **B 必要時端末候補**: YOLOS-tiny（6.49M、約25MB fp32、COCO実画像AP50-95 .407、T4 16.7ms/枚）→ 量子化・TFLite/ONNX化と実機検証が必要。小型CLAP/AST蒸留、量子化Whisper tiny/base、軽量画像埋め込み（MobileNet/MobileViT）。
- **C サーバ/研究GPU**: DETR-R50（41.5M、AP50-95 .497、T4 80.6ms/枚）、AST（86.7M、ESC-50 macro-F1 .938）、CLAP HTSAT（約150M、F1 .967・zero-shot .920、T4 6.4ms/clip）、Whisper small（244M、FLEURS CER .118）、Qwen2-Audio-7B（16.6GB VRAM、FLEURS内容Jaccard .28）、Qwen3-VL-8B（16.8GB、教師）。端末常駐非現実的。

## 2. 実データで確認した統合方針
1. **音声**: ローカル VAD（Silero等）→ 必要時のみ Whisper tiny/base（量子化）またはクラウドASR。環境音・効果音は CLAP/AST 系の軽量蒸留モデルでイベント分類（ESC-50でCLAP .967の実績、ただし実機モデルは未作成）。音響のみで感情を断定しない。
2. **画面**: ML Kit OCR で字幕・HUD数値・メニューをテキスト化し、画面変化検出（領域差分＋パン補正）と不確実性・重要イベントでVLM呼び出しを間引く。Stage3合成の10.4%選択率は実画面未検証。COCO検出は汎用物体向けでHUDには不十分。
3. **記憶**: gzip非破壊アーカイブ＋salient-token（数値・固有名詞）転置インデックス＋質問時再水和。実本730日で detail .942 / 数値 .893 / 順序 .857、容量比 .524（`LONG_TERM_MEMORY_REPORT.md`）。数字・固有名詞はアーカイブ側でも索引を保持し、アーカイブ検索は時刻バイアスを外す。
4. **自発行動**: 即時VADゲート＋非言語優先＋クールダウン。Stage3合成proxyで遅延+15%欠落時の割り込み .300→.000（カバー .833）。実ユーザー評価は未実施。
5. **プライバシー**: 画面・音声はローカル前処理優先、生データ非保存、外部APIはユーザー許可時のみ派生テキスト送信、機密UIのリダクション。API費用推計は `API_COST_REPORT.md`（仮定単価で均等0.5fps＋ASR $0.547/hr、適応選択 $0.380/hr、ローカルのみ $0）。

## 3. 移植時の必須スキーマ（Stage2/3継承）
- 記憶: `recorded_at/available_ms`, `pos/media_ms`, `valid_from/valid_to`, `kind`, `holder`, `source`, `confidence`, `importance`, `emotion`, `cause_id`, `outcome_of`, `summary_of`, `modality`, `deleted`。
- 可視性: `available_ms <= now_ms && media_ms <= cap_ms`（先読み禁止）。
- 削除: `summary_of` 連鎖削除＋DB再起動で再出現0（Stage3合成）。数値・proper_nouns のフィールドを保持しインデックスへ。

## 4. 実機検証チェックリスト（未実施）
- APK増加量（ルール/線形は3〜6KB、ONNX Runtime Mobile同梱時は推定8〜15MB）、RAM、CPU使用率、電池、発熱、推論遅延、VAD/OCRの実機精度。
- 量子化線形・OCR・VAD・画面差分の常時実行での1時間/3時間の電池・メモリ安定性。
- 外部API利用時の同意・機密除去・送信ログ監査・費用上限。
- Android本体へのマージは実機検証と独立評価後に別判断。
