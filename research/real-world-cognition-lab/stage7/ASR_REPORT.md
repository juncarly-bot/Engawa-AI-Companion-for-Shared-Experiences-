# Stage 7 雑音下ASRレポート（ASR_REPORT）

実行: `gpu/s7_asr.py`（本体、T4、ASR本体と並行実行）+ `gpu/s7_asr_addon.py`（アドオン、同一セッションで`results/asr_s7.json`へマージ）。結果: `results/asr_s7.json`。生音声は非コミット。**FLEURSはCC-BY-4.0、BBB音声はCC-BY-3.0**。

## 1. データ・条件（Stage6のdevから新規testへ）
- **FLEURS test split（新規独立・Stage6はdev 40本を使用）**: `ja_jp`/`en_us`/`cmn_hans_cn`各 **16本**を`test.tsv`の行を等間隔サンプリング（チェリーピックなし）。実測: ja 206.8s（平均12.92s/本, 行数650）、en 162.1s（10.13s, 647行）、zh 194.8s（12.18s, 945行）。合計48本・563.7s。
- **条件**: `clean` ＋ **BBB（Big Buck Bunny、CC-BY-3.0）映画音声をBGMとする人工混合** SNR10/5/0 dB（決定的オフセット、RMS正規化、16ビット相当にピーク調整）。1言語あたり16本×4条件=64評価。
- **評価**: NFKC正規化・小文字化後、英語は単語単位のWER（句読点除去）、日本語・中国語は文字単位のCER（文字/数字/漢字/かな）。クリップ平均とマイクロ平均（総編集距離/総参照長）を記録し、表はマイクロ値。**n=16本と小さく、信頼区間・有意差検定は未実施**。
- 追加検証（`s7_asr_addon.py`）: 本体で環境依存の失敗をした方式を、CPUまたは修正実装で再実行し、既存`methods`へマージ（`faster_whisper_small_cpu_int8` ja、`whisper_small_hf+demucs_vocals` ja）。DeepFilterNetは再試行も失敗。

## 2. 方式
| 方式 | 内容 | 対象言語 | 実行時間（クリーン平均, 1本あたり） |
|---|---|---|---|
| `whisper_small_hf` | OpenAI Whisper-small（HF Transformers, T4, greedy, max_new_tokens 200, num_beams=1） | ja/en/zh | ja 0.837s / en 0.504s / zh 0.769s |
| `sensevoice_small_funasr` | SenseVoiceSmall（FunASR, T4, `language=auto`相当の既定呼び出し） | ja/en/zh | ja 0.111s / en 0.092s / zh 0.110s |
| `whisper_small_hf+spectral_sub` | スペクトルサブトラクション（α=1.2, floor=0.08, n_fft=512, hop=128）→ Whisper-small HF | jaのみ | ASR 0.829s（前処理除く） |
| `faster_whisper_small_cpu_int8` | CTranslate2 faster-whisper small。**CUDA実行は`libcublas.so.12`欠落で失敗**したため、アドオンでCPU int8（4スレッド, beam=1）へ変更 | jaのみ | **5.926s（CPU）** |
| `whisper_small_hf+demucs_vocals` | Demucs `htdemucs` のvocalsステム抽出（44.1kHz、モノラルを2ch複製、`shifts=0, split=True`）→ Whisper-small HF。ASRレイテンシは強調処理を除く（強調は約1.5s/本） | jaのみ | ASR 0.803s（強調別途 ~24s/16本） |
| DeepFilterNet3 | 本体・アドオンとも `ModuleNotFoundError: No module named 'df'`（pip導入が時間内に完了せず）。**未実施** | ja予定 | — |
| 選択式（元音声 vs DeepFilterNetをavg_logprobで選択） | DeepFilterNet不在のため**未実行** | ja予定 | — |

## 3. 結果（CER：日/中、WER：英。マイクロ平均、n=16本/条件）
| 方式 | 言語 | clean | SNR10 | SNR5 | SNR0 | 平均クリーン レイテンシ |
|---|---|---:|---:|---:|---:|---:|
| Whisper-small HF | ja_jp | .0898 | .0998 | .0948 | **.1272** | 0.837s (T4) |
| Whisper-small HF | en_us | **.0862** | **.0948** | **.1034** | **.1466** | 0.504s (T4) |
| Whisper-small HF | cmn_hans_cn | .2323 | .2646 | .3000 | .3308 | 0.769s (T4) |
| **SenseVoiceSmall (funasr)** | ja_jp | **.0536** | **.0611** | **.0686** | **.0786** | 0.111s (T4) |
| SenseVoiceSmall (funasr) | en_us | .1207 | .1351 | .1466 | .1782 | 0.092s (T4) |
| SenseVoiceSmall (funasr) | cmn_hans_cn | **.0769** | **.0815** | **.0892** | **.0954** | 0.110s (T4) |
| Whisper-small HF + spectral_sub | ja_jp | .0873 | .0985 | .0935 | .1347 | 0.829s (T4) |
| faster-whisper small CPU int8 | ja_jp | .0823 | .0960 | .0948 | .1347 | 5.926s (CPU, 4 threads) |
| Whisper-small HF + Demucs vocals | ja_jp | .0985 | .1097 | .1160 | .1796 | 0.803s (T4) ＋強調 ~1.5s/本 |
- **目標「SNR0 CER ≤ .18（新規FLEURS test）」は達成**: Whisper-small HF 日本語 **.1272**、SenseVoiceSmall 日本語 **.0786**、英語WER .1466（HF）/.1782（SenseVoice）、中国語CER .0954（SenseVoice。Whisper HFは.3308で未達）。ボックスの小さい日本語・中国語ではSenseVoiceが大幅に良く（日本語clean .054、中国語clean .077）、英語はWhisper-smallが良い。SenseVoiceは約7〜8倍高速（T4）。
- **強調の効果は確認できず（正直な失敗結果）**: スペクトルサブはSNR10/5で-0.1〜-0.2pt程度の誤差範囲の変化、SNR0では **.1347（ベース.1272から+0.75pt悪化）**。Demucs vocals分離は全条件で悪化（clean +0.87pt、SNR5 +2.12pt、SNR0 **+5.24pt**）。Whisper自体がBGMに頑健で、分離・抑圧による音声歪みが上回ったと解釈できる。**採用する強調方式はなし**（パイプラインは元音声を直接ASRへ渡す）。
- faster-whisperのCPU int8はWhisper HFとほぼ同等精度（clean -0.75pt、SNR10 -0.38pt、SNR0 +0.75pt）だがCPUでは約7倍遅い。CUDA経路は環境ライブラリ不足で**未計測**。
- 参考（Stage6、**FLEURS dev 40本**での値・分割が異なるため直接比較不可）: Whisper-small clean .1126→SNR0 .2050。Stage7の新規testでは clean .0898/SNR0 .1272。SNR10(.0998)がSNR5(.0948)より僅かに悪いなど非単調な揺れはn=16本の分散とみられる。
- **環境音経路の維持**: 本Stage7の統合パイプラインはASR強調を音響イベント経路へ適用していないため、環境音イベント認識（Conformer）への影響は設計上ない。一方で**Demucs等の分離出力を環境音認識に通した場合の保持性能は未検証**（Stage6のU-Net強調が環境音・低SNRを悪化させた知見があるため、強調は不採用）。

## 4. エラー・未実施
- `asr_s7.json`の`errors`（4件）: `faster_whisper_small`: `RuntimeError('Library libcublas.so.12 is not found or cannot be loaded')`（本体のCUDA実行）／`deepfilternet`: `ModuleNotFoundError("No module named 'df'")`（本体）／`demucs_vocals:ja_jp:clean`: `RuntimeError('Given groups=1, weight of size [48, 2, 8], expected input[1, 1, 343980] to have 2 channels, but got 1 channels instead')`（本体の初回・モノラル入力バグ。アドオンで2ch複製に修正し成功）／`deepfilternet_addon`: `ModuleNotFoundError("No module named 'df'")`（pip再試行も未導入）。
- モデルロード時間: Whisper-small HF 198.4s（初回HFダウンロード込み）、SenseVoice 344.6s（funasrモデル取得込み）、Demucs 2.0s。
- **未実施**: DeepFilterNet3・RNNoise・sherpa-onnx・選択式パイプライン、Whisper/SenseVoiceのファインチューン、VAD/区間分割、実映画音声（BGMのみでなく効果音・台詞重畳）での評価、複数BGM源・実収録雑音（FLEURSはクリーン読み上げ＋人工BGM混合）、en/zhでの強調比較、環境音保持の分離器適用後測定、信頼区間/ブートストラップ、Stage6と同一正規化による厳密再評価。
- 備考: FLEURSの音声は読み上げ文（映画の演技台詞ではない）。文字CER正規化は英語句読点除去・日本語/中国語の文字種フィルタのみで、漢字かな混在の正規化差（旧字・長音等）は補正していない。
