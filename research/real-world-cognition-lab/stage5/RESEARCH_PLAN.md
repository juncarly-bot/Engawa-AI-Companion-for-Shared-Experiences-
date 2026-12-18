# Stage 5 研究計画 — 実作品縦貫パイプラインの統合検証と保留較正

## 目的
Stage4 までの個別部品（Whisper / CLAP / YOLOS / salient-token 索引＋gzip＋再水和）を、**小さくても縦貫した実作品ストリーム**上で接続し、OOD・誤検出・BGM被り・保留失敗・コスト支配項を実測で露出させる。単体ベンチの枚数増や合成の水増しは行わない。

## 絶対ルール
- すべての数値に 実測／研究試作／代理評価／推計／未検証／未実施 を明記。合成・自動ラベル・同ドメイン単体ベンチを実作品性能として扱わない。
- 起点 `research/real-world-cognition-stage4` 最終コミット `c40e1ae` → 新規ブランチ `research/integrated-real-world-stage5`。Android本体・main・Stage1-4ディレクトリ・Stage3 `independent_submission/` は変更しない。Astra封印素材にはアクセスしない（公開手順のみ）。
- `.gitattributes * -text` 維持。音声・動画・画像の生メディアは非保存（出典URL・ライセンス・ハッシュ・商用可否を記録）。
- CU開始残高 122.45、予備28 CU以上、Stage5消費上限25 CU、有料API 0。GPUはT4を基本に最小限、**各exec直後に出力をdownload・存在確認**、終了時 sessions 空/Active 0/rate 0.00 を確認。

## Phase 構成
| Phase | 内容 | 状態・成果物 |
|---|---|---|
| 0 | 実本730日 数値3問失敗原因、索引込み容量と10k外挿、低次元30特徴＋強L2で蒸留のp>n検証、Stage4 CU 0.13差分監査（すべてCPU・0 CU） | 完了 `results/phase0_audit.json`, `phase0_lowdim_distill.json`, `BASELINE_AUDIT.md` |
| 1 | 実作品ミニGT: 公開CC映像3本（Big Buck Bunny, Tears of Steel, Elephants Dream、各約10-12分）を一時取得。映像カット/変化、VAD発話区間、CLAP音響タグ、YOLOS検出、統一QA（answerable＋future/nonexistent reject 20-33%）を機械支援＋単一著者限定確認で構築。生メディア非保存 | 構築・評価（`gpu/s5_video_gpu.py`, `s5_audio_gpu.py`, `s5_tracking_gpu.py`、`scripts/build_mini_gt.py`） |
| 2 | 縦貫実測: 実映像の画面変化・適応フレーム選択（ffmpeg scene参照は機械支援）、YOLOS+CLIP追跡proxy（特徴抽出コスト込み）、YOLOSのアニメ/実写/2D挙動、Silero VADとASR費用再推計、Whisper tiny/base/smallの実音声＋実映像BGM混合CER、CLAP連続ストリームonset・重複音源・単発/バッチ、実本記憶の更新・訂正・類似混同・削除再起動、混合answerable+rejectでの保留較正、VADエコー（マイク回り込み）ストレス | 実測・代理評価を各レポートへ |
| 3 | 独立評価提出物v2（`independent_submission_v2/`）: 保留較正、純stdlib PNG/WAV安全デコード、salient-token完全一致ブースト。ローカル変換テスト（answerable＋疑似reject＋PNG/WAV/破損入力）。Androidハイブリッド設計・ONNX/TFLite変換可否・実機チェックリスト | 実装・ローカル検証・文書化 |
| 4 | 必須成果物18＋独立提出物v2、SHA256SUMS、commit/push、最終報告15項目 | 実施 |

## 評価上の区分
- **実測**: 実CC映像の映像/音声処理（一時取得）、実公開音声（FLEURS/ESC-50）のモデル評価、実本テキストの記憶、CPUベンチ、Colab GPU実測。
- **代理評価**: 実映像のカット参照（ffmpeg scene）、追跡pseudo-GT（高信頼YOLOS＋Hungarian）、自動生成QA/reject、語彙更新テンプレート、VADエコー注入、FastRanker近似。
- **未実施/未検証**: 人手独立アノテーション、Astra封印評価、Android実機・電池・発熱、実機VAD/ASR、セマンティックな因果・伏線・予測の実作品人手ゴールド、実ユーザー主観評価。
