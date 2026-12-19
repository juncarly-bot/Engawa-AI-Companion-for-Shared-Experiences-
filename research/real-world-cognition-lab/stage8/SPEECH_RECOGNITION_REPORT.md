# Stage 8 音声認識レポート（SPEECH_RECOGNITION_REPORT）

- 実行: `gpu/s8_asr.py`（Colab T4、Whisper 12条件＋SenseVoice 12条件＋映画＋環境音保持、実測 153 秒＋初回 Whisper 約800秒）、結果: `results/asr/asr_s8.json`
- **区分**: FLEURS test は実録音（CC-BY-4.0）だが**読み上げ音声**であり自然会話ではない。映画音声は Tears of Steel（CC-BY-3.0）の英語音声＋公式英字幕（字幕は完全な発話転記ではなく WER は上界気味の参考値）。日本語・中国語の映画音声/自然会話の独立評価は**未実施**。BGM は BBB 映画音声との人工混合、realnoise は FSD50K 実録音（CC0/CC-BY）との人工混合。

## 1. データ
- **FLEURS test 新規クリップ**: Stage7 が使った16本（等間隔）と**非重複**の64本/言語を seed808 で一様抽出。
  - ja_jp: 64本 917.5秒 / en_us: 64本 661.2秒 / cmn_hans_cn: 64本 781.7秒（合計 192本 2,360.4秒）。
  - 条件: clean、BBB BGM SNR5 / SNR0、FSD50K実録音ノイズ SNR0（16並列? クリップ毎に決定論的オフセット）。
- **映画音声**: Tears of Steel 公式英字幕 SRT の 2–12秒区間から等間隔40本を選び、0.5秒未満等を除いた **35区間 87.0秒**。SRT にない台詞・BGM・重なりがあるため WER は厳密な正解率ではない（参考値）。

## 2. 結果（CER: ja/zh、WER: en、マイクロ平均）

| 手法 | ja clean | ja snr5 | ja snr0 | ja realnoise0 | en clean | en snr5 | en snr0 | en realnoise0 | zh clean | zh snr5 | zh snr0 | zh realnoise0 |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| Whisper-small (HF, fp16 T4) | .1354 | .1556 | .1839 | .2412 | **.0658** | **.0924** | .1304 | .2361 | .2491 | .3043 | .3278 | .3427 |
| **SenseVoiceSmall (funasr, T4)** | **.0869** | **.0898** | **.1066** | **.1474** | .0956 | .1057 | **.1291** | **.2032** | **.0819** | **.0920** | **.1069** | **.1637** |

- 平均レイテンシ（クリップ毎、T4）: SenseVoice **0.100–0.114 s**、Whisper-small **0.546–0.901 s**（SenseVoice が約5–8倍高速）。両者とも GPU 推論であり Android実機ではない。
- **映画音声（TOS 英語、35区間、WER参考値）**: Whisper-small **.1503**（0.279s/区間）、SenseVoice **.1715**（0.085s/区間）。英語の映画対話では Whisper がやや優位、SenseVoice は高速。字幕揺れ・BGMを含むため絶対値は参考。
- **Stage7 との比較**: Stage7 は FLEURS test 16本/言語で SenseVoice ja SNR0 **.0786**、Whisper ja .1272。Stage8 は非重複64本で SenseVoice ja clean .0869 / SNR0 .1066、Whisper ja clean .1354 / SNR0 .1839。Stage7 の16本標本より難しい/大きい標本で数値は上昇したが、**SNR0 CER/WER ≤ .18 の目標は SenseVoice で ja .1066 / en .1291 / zh .1069 と全言語で達成**（Whisper は ja .1839 で未達、en .1304 達成、zh .3278 未達）。Stage7 の 16本での低い値は小さな標本による楽観バイアスを含む可能性がある。
- **言語別優位**: 日本語・中国語は全条件で SenseVoice が Whisper を大幅に上回る（zh は約3倍良好）。英語は clean/SNR5 で Whisper が優位、SNR0/realnoise0 では SenseVoice が優位。

## 3. 環境音保持と経路分離
- 設計: **ASR 経路は音声強調・音源分離を適用しない**（Stage7 でスペクトルサブ・Demucs が悪化したため）。環境音認識経路（Stage8 音響生徒）は元音声をそのまま使用するため、経路分離により環境音情報の劣化は構造上 0。
- 実測（`ambient_preservation`）: 音声（FLEURS en）＋FSD50Kイベント（SNR0）混合80本で、Stage8 音響生徒の FSDヘッド Top1 平均確信度は original **.8047**。仮にスペクトルサブを適用した場合 **.8261**、Top1 一致率 **.825**（17.5%で予測が変化）。スペクトルサブは音響イベント経路の予測を変えてしまうため、ASR のみに限定する分離設計が妥当。ただし本測定は Top1確信度であり、環境音の正解ラベルに対する recall 低下の直接測定ではない（混合物の正解イベントは speech+FSD clip）。
- 笑い・ため息・驚き等の音響的手がかりは Phase 5 音響レポートの FSD クラス別結果を参照（Laughter F1 .245、Sigh/Gasp 0 等、弱い）。**音声特徴から内心を断定しない**。

## 4. 目標判定と限界
| 目標 | 結果 | 判定 |
|---|---|---|
| SenseVoice 日本語の独立データ再評価（SNR0 CER≤.18） | 新規64本 ja clean .0869 / SNR0 .1066 / realnoise0 .1474 | **達成**（読み上げ音声。自然会話・映画音声は未評価） |
| 英語・中国語の実会話/映画音声検証 | en/zh FLEURS 新規64本＋TOS 英語映画のみ。自然会話・ja/zh 映画は未実施 | **一部・未実施あり** |
| 環境音保持 | ASR強調なし（構造上保持）。spectral-sub は音響予測の17.5%を変化 | 分離設計は妥当、正解ラベルでの保持率は未測定 |
| 話者交代の検出 | 未実装・未評価（VAD/話者ダイアライゼーションなし） | **未実施** |

- 実会話コーパス（雑談・会議・映画の日本語/中国語対話）は利用許諾と取得の観点で今回は確保できず未実施。FLEURS は読み上げであり、自然会話の CER/WER はこれより悪化する可能性が高い。
- 強調/分離（DeepFilterNet, RNNoise, Demucs 等）は Stage8 では再試行していない（Stage7 の失敗と時間配分による）。
- SenseVoice は HF ミラー `FunAudioLLM/SenseVoiceSmall` をローカル展開して使用（modelscope hub のダウンロードがこの環境で停止したため）。モデル重みのライセンス条項は ModelScope/HF のモデルカードで再確認が必要（`LICENSE_AUDIT.md`）。
- 速度・CER は Colab T4 実測であり、Android 実機速度ではない。
