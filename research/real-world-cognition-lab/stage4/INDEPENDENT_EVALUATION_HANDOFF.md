# Stage 4 独立評価担当（Astra）への引継ぎ

## 1. 状態
- **Astra 封印評価は未実施**。公開 handoff / `interface.py` のみ参照し、封印テスト・正解・非公開素材にはアクセスしていない。
- Stage4 では独立評価提出物の新規改善（PNG/WAV入力対応、画像のみ質問、音声のみ質問、複合質問）は**未実装・未検証**。Stage3 の提出物をそのまま維持し、Stage4 の結果でチューニングしていない。
- 提出物の場所（研究ブランチ内）: `research/continuous-cognition-lab/stage3/independent_submission/`（`predict.py`, `interface.py`, `run.py`, `config.json`）。Stage3 最終コミット `4d00f9d` で固定。Stage4 では変更していない。
- 実行: `cd research/continuous-cognition-lab/stage3/independent_submission && python run.py < requests.jsonl > responses.jsonl`。

## 2. 公開プロトコル（維持）
- JSONL stdin/stdout、1行独立クエリ、可視フィルタ `available_ms <= now_ms && media_ms <= cap_ms`、出力 `{qid, answer|null, ids<=6}`、保留 `(null, [])`、純標準ライブラリ、ファイル/ネットワーク/ログ/クエリ間状態なし、`modality png/wav` の `text` は base64。
- 現提出物の制限（Stage3記載のまま）: png/wav base64 を**デコードしない**（テキスト証拠のみで回答、なければ保留）。蒸留重みは不使用。因果・伏線は表層語彙のみ。回答率が高く保留が少ない。Stage4 の実データ研究（Whisper/ESC-50/CLAP/COCO/実本記憶）は提出物に組み込んでいない。

## 3. Stage4 で得た独立評価向けの知見（提出物には未反映）
- 実音声認識: Whisper-small が FLEURS 40本で CER .118（L4、平均0.70秒/clip）。音声理解の入力品質は small 以上が望ましい（base .263）。
- 音響イベント: ESC-50 2,000本で CLAP zero-shot Macro-F1 .920 / 線形プローブ .967、AST .938。効果音・環境音のイベント検出は実データで有力（ただしESC-50内、CC BY-NC）。
- 実画像検出: COCO val120枚で YOLOS-tiny AP50-95 .407 / 16.7ms、DETR-R50 .497 / 80.6ms（T4、COCO事前学習済み・同ドメイン）。
- 実本長期記憶: 730日・1,252チャンク・121問で rehyd_indexed detail .942、数値 .893、順序 .857（自動生成検索クエリ）。
- 実テキスト因果: 人手ゴールドではなく自動接続表現ラベル。M_v3 の cause辺配線確認のみ（1.0は因果理解の証拠ではない）。

## 4. 独立評価担当への依頼
- 封印環境で、テキストのみ・PNG画像のみ・WAV音声のみ・複合質問を含む評価を独立実施し、回答率・正答率・誤答率・保留率・ID予算・レイテンシを記録されたい。
- 評価結果は研究側のコード・重み選択にフィードバックしていない。結果を見る前に提出物をハッシュ固定している。
- Stage4 のコード/データ/モデルは `research/real-world-cognition-lab/stage4/` にあり、結果ハッシュは `results/SHA256SUMS.txt` に固定（コミット時）。
- 次回改訂候補: PNG/WAVの軽量デコード＋小型音声/画像モデルの統合、保留較正、実作品ラベルで検証済みの軽量モデル導入。
