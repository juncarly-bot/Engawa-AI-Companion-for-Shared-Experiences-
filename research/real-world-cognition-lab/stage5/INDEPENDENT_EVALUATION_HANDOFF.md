# Stage 5 独立評価担当（Astra）への引継ぎ — 提出物 v2

## 1. 状態
- **Astra 封印評価は未実施**。公開 handoff / `interface.py` のみ参照し、封印テスト・正解・非公開素材には未アクセス。
- 提出物 v2 を `research/real-world-cognition-lab/stage5/independent_submission_v2/` に新規作成。Stage3 の `independent_submission/` は**未変更**で保持。Stage5 のミニGT・公開Stage2パイロットは封印評価ではなく、ローカル探索的検証のみ。
- 構成: `predict.py`（純標準ライブラリ）, `interface.py`（Astra公開protocol v1と同一）, `run.py`, `config.json`。
- 実行: `cd research/real-world-cognition-lab/stage5/independent_submission_v2 && python run.py < requests.jsonl > responses.jsonl`。

## 2. v2 の改善点
1. **保留較正**: クエリ内容語（質問テンプレート語を除去）の top 証拠被覆率 coverage、top スコア margin、salient 完全一致サポートで保留を判定。凍結パラメータ `cov_thr=0.2, margin_thr=0.0, salient_required=true`。数値・引用トークンは top 証拠に**全て含まれる**ことを要求（漢数字・数字・引用句）。カタカナのみの場合は top に1つ以上。
2. **salient-token 完全一致ブースト**: ASCII/全角数字、漢数字連続、カタカナ連続、引用句を抽出し、一致数に応じ BM25 スコアを ×(1+0.35×一致数)。単一漢数字が bigram に埋もれる Stage4 の数値失敗（千・零）への対策。
3. **安全な PNG/WAV base64 デコード**: 純標準ライブラリ（base64/struct/zlib/wave/io）。PNG は IHDR/IDAT 展開＋スキャンラインunfilter（8bit gray/RGB/RGBA/gray-alpha、非interlace、6M画素上限）で平均輝度・平均RGB・明るさラベルを生成。WAV は PCM8/16bit の RMS/peak/音量ラベル、その他形式は RIFFヘッダのフォールバック（秒数・SR・ch・形式）。base64長上限3,000,000文字、例外は全て捕捉し空証拠＋保留（クラッシュしない）。PNG/WAVの意味内容（物体・発話内容）は解釈せず、対応できない質問は保留する。
4. **不変条件**: JSONL stdin/stdout、1行独立、可視フィルタ `available_ms<=now_ms && media_ms<=cap_ms`、出力 `{qid,answer|null,ids<=6}`、ネットワーク・ファイル・ログ・クエリ間状態なし。画像/音声イベントは派生テキストを検索に使うが元の入力は保存しない。

## 3. ローカル検証結果（すべて探索的・封印評価ではない）
### 3.1 公開 Stage2独立パイロット変換（answerable 272＋evidence-withdrawn疑似reject 80＝reject 22.7%）
| 分割 | answerable回答率 | answerable id-hit@6 | reject保留 recall | reject過剰回答率 | 保留precision | 均衡正解率 |
|---|---:|---:|---:|---:|---:|---:|
| calibration（3作品、128 ans＋32 rej） | .9609 | .9141 | .3438 | .6562 | .6875 | .6523 |
| held-out（3作品、144 ans＋48 rej） | .9167 | .8403 | **.2292** | **.7708** | .4783 | .5729 |
| 全データ（272＋80） | .9375 | **.8750** | **.2750** | .7250 | .5641 | .6062 |
- schema妥当率 1.000、ids≤6 1.000。プロセス内レイテンシ **1.45 ms/query**（272問、デスクトップCPU）。`run.py` subprocess 26問: 出力26、schema 26/26、起動込み 34.8 ms/query。
- **保留の失敗**: 「正解証拠を未来時刻に隠す」だけで作った疑似rejectは、他の類似レコードやテンプレート語で表層的に答えられてしまい、保留 recall は held-out .229 と低い。過剰回答率 .771。単純な被覆率・salient ルールでは不十分で、**真の根拠不在質問での封印評価が必須**。
- Stage3提出物（全件回答・abstainなし、id-hit@6 .966）から、回答率を .9375 に下げ id-hit .875 と引き換えに reject の一部を保留できるようになったが、トレードオフは未解決。

### 3.2 ミニGT変換（実映像3作品、answerable 87＋reject 30＝25.6%）
- answerable 回答率 **1.000**、top1正解 **.9655**、id-hit@6 **.9655**。reject 保留 recall **.7333**、過剰回答率 **.2667**。
- ミニGTは自動生成のカット時刻・集計質問で、future/nonexistent reject は salient 数値（例: 第900回）が top にないため v2 の厳格 salient ルールが効いた。実運用の多様な保留質問を代表しない。

### 3.3 PNG/WAV/破損入力の安全性（`results/independent_submission_v2_local_test.json`）
- 合成PNG（白64×64/黒64×64/赤64×64）: 「画面は明るい？」→白で `PNG画像 64x64 平均輝度 0.96 明るい ...` を返答、黒/赤は保留。「画面は暗い？」→黒/赤で返答、白は保留（輝度しきい値: ≥.55明るい、≤.35暗い）。赤は平均輝度 .25 のため「暗い」判定（主観的明るさとは異なるが、平均輝度ベースの限界として明記）。
- 合成WAV（16kHz 1秒）: 無音（RMS 0.000）に「無音ですか？静か？」→返答、トーン（RMS .259）に「大きい音？」→返答。逆条件は保留。
- 破損・境界: 不正base64 PNG、切り詰めPNG、空WAV、3,500,000文字（上限超）PNG、壊れたRIFF WAV — **全5件で例外なし・すべて `(null, [])` に安全フォールバック**。メディアのみで内容質問（「これは何？」）は保留。
- 制限: 16bit以外のPCMやinterlace PNG、画像の意味理解（物体・文字・表情）、音声内容（発話・音楽・イベント）は非対応。WAV/PNGの「何秒？」等の一部属性質問はトークン被覆不足で保留になり得る。

## 4. 静的検査
- `predict.py` のインポートは `base64, io, math, re, struct, unicodedata, wave, zlib` のみ（すべて標準ライブラリ）。`wave.open(io.BytesIO(...))` のみでファイルI/Oなし。ネットワーク/サブプロセス/環境変数/ファイル読込/print/ログなし（`results/v2_static_purity.json`）。

## 5. Astra 評価担当への依頼
- 封印環境で、answerable＋reject（未来情報・根拠不在・矛盾を含む多様な質問）、テキスト/PNG/WAV/複合質問を独立評価し、回答率・正答率・誤答率・保留precision/recall・ID予算・レイテンシを記録されたい。**評価結果を見る前に提出物と設定を固定**しており、Stage5 のローカル探索結果で封印データをチューニングしていない。
- 既知の制限: 意味的画像/音声理解なし、蒸留重み不使用、保留は被覆率・salient依存、証拠を隠しただけの質問で過剰回答しやすい。次回改訂は、実作品の人手ゴールド質問での保留校正と小型知覚モデルの統合。
- ハッシュは `results/SHA256SUMS.txt` に固定（コミット時）。
