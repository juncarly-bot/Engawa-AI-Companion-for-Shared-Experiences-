# Stage 5 Android 統合引継ぎ（Motorola edge 40 / Android 14+ 向けハイブリッド設計）

> Android本体（`engawa/app/`）・main・過去研究ブランチは未変更。**Android実機・エミュレータ評価は未実施**。以下は Stage4/5 の実測・変換結果に基づく設計と検証チェックリストであり、実機性能・電池・発熱は推計/未計測を明記する。

## 1. ハイブリッド境界（端末常駐 vs PC/クラウド委譲）
| 層 | 配置 | 具体候補 | Stage4/5 根拠（条件） |
|---|---|---|---|
| A 端末常駐（常時） | 端末内 CPU/NPU | ルール＋線形ゲート、Silero VAD、ML Kit OCR、画面変化（領域差分/パン補正/適応選択）、salient-token索引＋gzip記憶、会話/自発行動タイミング制御 | 線形ゲート: ONNX 1.3KB/FP32, 0.50KB INT8ストア、TFLite 2.2KB/1.8KB dynamic-range INT8、CPU 0.008〜0.010 ms/sample（Colab VM CPU、**実機未計測**）。Silero VAD: RTF .0165〜.0172（Colab CPU）、3映画の発話率平均 .134 → ASR送信量 −86.6%可能。記憶索引: 1,252チャンクでJSON 15KB/コンパクト4.5KB、10kチャンク外挿 36KB/0.39MBメモリ。 |
| B 必要時のみ端末内 | 端末内（イベント時・許可時） | YOLOS-tiny 量子化候補、量子化Whisper tiny/base、小型CLAP/AST蒸留、軽量画像埋め込み | YOLOS-tiny 6.49M（T4 16.7ms/枚、Stage4 COCO）。Whisper tiny: clean CER .430（実用不足）、base .263、small .118（VAD後もBGM SNR0で .435/.263/.231に悪化）。CLAP原モデルは1,740MB VRAM・単発56〜116ms/window（T4）で端末常駐不適。蒸留/軽量化は未作成。 |
| C 外部PC/クラウドAPI/研究GPU | 必要時のみ送信 | Whisper-small、CLAP/AST原モデル、DETR、Qwen2-Audio-7B（16.6GB VRAM）、Qwen3-VL-8B（16.8GB）、大規模VLM | 有料APIはStage5未使用（費用0）。仮定単価で1時間: VADなし均等0.5fps+ASR $0.547、VAD+適応選択 約$0.068（`STREAMING_AUDIO_AND_VAD_COST_REPORT.md`）。 |

- **端末内優先の判断**: VAD・OCR・画面差分・記憶索引・線形ゲートは端末内で完結可能。重い音響/視覚/LLMは「VAD発話検出・画面変化・重要イベント・ユーザー許可」でのみPC/クラウドへ送る。送信は生メディアでなく派生テキスト/特徴を優先し、必要時のみ短い音声/フレーム。
- **重要な破綻点（Stage5実測）**: BGM/効果音下でWhisper CERが約2倍に悪化、CLAP zero-shotは重複音源でtop1 .93→.44/.33、2秒窓onset検出は検出率 .083、リアルタイム単発CLAPはT4でも56〜116ms/window。**「小型モデルを入れれば端末で全部動く」わけではない**。VAD・イベントゲート・端末内軽量分類・必要時のみクラウドの段階構成が必須。

## 2. Android 14+ のキャプチャ制約（設計に必須）
1. **画面**: `MediaProjection` はユーザーの明示同意が必要。`FLAG_SECURE` ウィンドウはキャプチャ不可。アプリは `setRecentsScreenshotEnabled(false)` 等で除外可能。画面全体ではなく同意した領域/期間に限定し、通知・パスワード等の機密UIは OCR前/送信前にマスクする（`Accessibility` だけに依存しない）。
2. **アプリ音声（AudioPlaybackCapture）**: Android 10 (API 29) 以降の `AudioPlaybackCaptureConfiguration` で、`MediaProjection` 同意下に `USAGE_MEDIA`/`USAGE_GAME`/`USAGE_UNKNOWN` 等のアプリ音声を捕捉可能。ただし**アプリが `allowAudioPlaybackCapture=false` を設定した場合や、DRM保護/`USAGE_VOICE_COMMUNICATION`・通話・アラーム等は捕捉できない**。動画配信アプリ・ゲームの多くはDRM/オプトアウトで再生音声キャプチャを禁止し得る。その場合はマイク入力のみ（ユーザー許可時）にフォールバックし、**「音声が取れない」ことを明示的に検出して保留/非対応を返す**（幻覚的に音声イベントを断定しない）。
3. **マイク音声とスピーカー回り込み（エコー）**: スピーカー再生音をマイクが拾うと、VADが動画音声を「ユーザー発話」と誤認し、Engawaの発話を誤抑制する。Stage5のproxyシミュレーション（合成ストリーム）では、VADエコー尾3秒・エコー率1.0で重要場面の音声反応が .17→.000 に低下（ジェスチャ反応は .833維持、割り込み .000）。ASRのみの参照は音声反応 .189だが遅延条件で割り込み .183。**実機のAEC（AcousticEchoCanceler）・再生音量・BGMで再検証必須**。エコーキャンセル無効時はVADゲートを弱める/ユーザー発話判定をASRテキスト＋マイクレベルで併用するフォールバックが必要。
4. **バックグラウンド/電池**: 常時マイク・画面キャプチャは電池・プライバシー負荷が大きい。フォアグラウンドサービス＋通知、録音/キャプチャ中インジケータ、ユーザーによる一時停止、無操作時のVAD低電力モードを必須とする。
5. **プライバシー**: ローカル処理優先、生フレーム/生音声の既定非保存、外部送信は明示同意・送信ログの透明化・機密UI除外・保持期間制限。音声から感情を断定しない。

## 3. ONNX / TFLite 変換の実測（Colab VM CPU、**Android実機ではない**）
実行: `gpu/s5_audio_gpu.py`（Task B末尾）、`results/android_conversion.json`。対象: Stage3線形2モデル（289次元）。
| モデル | ONNX FP32 | ONNX INT8-storage（Cast→MatMul） | ONNX Runtime CPU | TFLite FP32 | TFLite dynamic-range INT8 | TFLite CPU |
|---|---:|---:|---:|---:|---:|---:|
| reaction_non_silent | 1,299 B | 504 B | 0.0085 ms/sample | 2,188 B | 1,808 B | 0.0082 ms/sample |
| remember_true | 1,293 B | 498 B | 0.0102 ms/sample | 2,200 B | 1,808 B | 0.0091 ms/sample |
- バージョン: onnx 1.24.0 / onnxruntime 1.32.0、TensorFlow 2.21.0。**変換・量子化は実測成功**。ONNX int8は重み保存のみINT8で計算時にfloatへCast（整数カーネルではない）。TFLite dynamic-rangeは代表的データセットで重みINT8量子化。
- サイズは数百B〜2.2KBと極小。ただし **推論速度はColab VM CPUの値であり、Motorola edge 40のCPU/電池/発熱は未計測**。モデル変換物は `results/*.onnx`, `results/*.tflite`（サンプル）に保存。
- 未実施: YOLOS-tiny/Whisper/CLAPのTFLite/ONNX変換・量子化、MediaPipe LLM/OCR統合、NNAPI/NPU delegateの実測。

## 4. 実機検証チェックリスト（未実施・次回必須）
1. AudioPlaybackCapture の可否を主要動画/音楽/ゲームアプリで検証（DRM/オプトアウト時のフォールバック、無音/非対応の明示）。
2. MediaProjection 画面キャプチャ＋FLAG_SECURE/機密マスク、OCR（ML Kit）レイテンシ・精度・電池。
3. VAD＋AEC の実機エコー下での誤抑制率／割り込み率（Stage5 proxyの実機再現）。
4. 線形ゲート（ONNX/TFLite）の実機CPU ms/sample、RAM、60分連続時の電池・発熱。
5. YOLOS-tiny/量子化Whisper/小型CLAPの実機推論速度・メモリ（候補モデル変換後）。
6. 外部API送信時の同意フロー、機密除去、通信量・費用上限、タイムアウト時保留。
7. 記憶索引の実機ストレージ（10kチャンクで合計約5.5MB、索引約36KB〜120KBの外挿）と起動時間。
8. 長時間（30/60分）安定性とメモリリーク、Doze/画面回転/割り込み通話時の挙動。
