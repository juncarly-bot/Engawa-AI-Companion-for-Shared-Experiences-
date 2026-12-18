# Stage 6 ASR（BGM下音声認識）レポート

実行: `gpu/s6_enhance_asr.py`（T4）、`results/enhancement_asr_metrics.json`。詳細な音源分離の副作用は `AUDIO_SEPARATION_REPORT.md` を参照。

## 1. 結果（FLEURS ja_jp dev 40本を24 train/16 testにクリップ分割、実映画BGM BBBをSNR混合、人工混合物、T4）
- 正規化文字CER（NFKC・空白/句読点除去、Levenshtein/CER）。テスト16本はStage4/5の40本と同一FLEURS dev集合内だが、Stage6内で厳密にクリップ分割。
| モデル | 条件 | CER（noisy） | CER（spectral_sub） | CER（U-Net） | 目標 .18以下（noisy） |
|---|---|---:|---:|---:|---|
| Whisper-small | clean | .1126 | .1197 | .1102 | 達成 |
| Whisper-small | SNR10 | **.1220** | .1268 | .1197 | 達成 |
| Whisper-small | SNR5 | **.1445** | .1611 | .1718 | 達成 |
| Whisper-small | SNR0 | **.2050** | .2050 | .2180 | **未達（+2.5pt）** |
| Whisper-base | clean | .2962 | .3282 | .2855 | — |
| Whisper-base | SNR0 | .3839 | .3827 | .4254 | — |

- **目標（Whisper-small相当 混合音声CER .18以下）**: SNR10・SNR5では達成（.122/.145）、**SNR0では未達（.205）**。クリーン（.113）はStage4/5の40本値 .1179 と整合。
- スペクトルサブトラクションは全条件で改善せず（clean .113→.120、snr5 .145→.161）。学習U-Netはclean/snr10でわずかに改善（−0.2〜−1.1pt）したが、SNR5/0では悪化（.145→.172、.205→.218）。小規模（24本・320ステップ）の音声強調は低SNRで有効性を示せなかった。
- 処理時間: Whisper-small 平均0.77s/clip（RTF≈.059、T4、平均音声長約13秒）、ロード26.7s、ピークVRAM 561.6MB。Whisper-base 平均0.45s/clip、ロード6.3s、ピークVRAM 194.7MB。U-Net推論は追加コスト小（STFT＋Conv、T4）だが、Whisper全体の時間の一部。
- 環境音イベント保持: U-Net通過でESC-50 CLAP zero-shot top1 .92→**.73（−19pt）**、スペクトルサブトラクション .91（−1pt）。**ASR用強調経路と環境音認識経路を分離**すべき。
- 公開データの事前学習汚染・FLEURS devの公開split性は残る注意。実映画のセリフ書き起こしCER・話者ダイアリゼーション・多言語は未実施。

## 2. 未実施・比較候補の状況
- DeepFilterNet / RNNoise / Demucs / SenseVoice / sherpa-onnx / 量子化Whisperは本セッションで**未導入・未比較**（環境/time制約）。実装・実測したのはWhisper tiny/base/small（Stage4/5/6）、スペクトルサブトラクション、学習U-Netマスクのみ。
- 学習U-Netの重みは `weights/s6_speech_unet.pt`（992KB）。学習データはFLEURS（CC-BY-4.0）＋BBB（CC-BY-3.0）でCC-BYの出典表示対象。端末常駐用途は未検証。

## 3. 結論
- BGM下ASRはSNR10/5では目標を満たすが、**SNR0では未達**。音声強調の単純導入は低SNRで逆効果になり得る。ASRと環境音理解の経路分離、より強力な音声強調/学習、BGM区間のVAD・選択的ASR等、次回の改善が必要。
