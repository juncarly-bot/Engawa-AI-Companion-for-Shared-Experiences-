# 共同鑑賞の評価

## 再生音の比較

2026-12-12、クラウド Linux、各2 CPUスレッド。tools/audio/evaluate.py が作成した日本語音声をモデルに直接入力。字幕・映像・LLM は使いません。文字誤り率は句読点・空白を除いた編集距離を参照文字数で割ります。数字の正規化やかな漢字変換はしません。

| 入力 | 文字数 | SenseVoice int8 の誤り | whisper.cpp Tiny の誤り |
|---|---:|---:|---:|
| 単独発話 | 12 | 0 | 4 |
| 速度を変えた連続二発話 | 23 | 0 | 5 |
| 発話＋合成和音 | 11 | 0 | 1 |
| 「少し寂しくなりますね」 | 10 | 0 | 2 |
| 合計 | 56 | 0% | 21.4% |

同一合成話者の小標本です。二人の実際の会話、実映画、音楽、自然な泣き声の認識率を表しません。無音で SenseVoice は BGM、Tiny は「ご視聴ありがとうございました」、雑音でそれぞれ Speech（文字なし）と「(笑)」を返しました。無音を事前に除き、文字のない Speech は不明として扱うよう修正しました。笑い声・拍手等はタグの対応試験だけです。十分な正解ラベルがないため実音響イベントの適合率と再現率は未算出です。

音声4件の処理時間は SenseVoice 0.275～0.535秒（初期化済み）、Tiny 5.285～6.153秒（CLI 起動・ロード込み）。並行ビルド中で、計測範囲が異なるため速度倍率は比較できません。SenseVoice の配布元 ja.wav 7.2秒の別試験では Python プロセスの最大常駐メモリ約572 MiB。一括認識の「50円」が4秒分割で「10円」になりました。Android では無音を区切りとして最大8秒に変更しています。境界誤りは残り得ます。

### 再現

Python 3.12、numpy、scipy、pyopenjtalk-plus==0.4.1.post10、sherpa-onnx==1.12.26。Android の AAR は 1.12.14 でありホスト比較と区別します。OSS_DEPENDENCIES.md のモデルを取得し、必要に応じて whisper.cpp v1.7.6 を CPU Release、GGML_NATIVE=OFF でビルドします。Tiny は ggerganov/whisper.cpp の ggml-tiny.bin（SHA-256 be07e048e1e599ad46341c8d2a135645097a538221678b7acdd1b1919c6e1b21）です。

    python tools/audio/evaluate.py /path/to/sensevoice-directory
    python tools/audio/evaluate.py /path/to/ggml-tiny.bin --whisper /path/to/whisper-cli

## アプリの検証範囲

単体試験では仮想150分の作品冒頭の手掛かり、別作品切替と再訪、弱い候補の無視、連敗後の勝利と得点変化、会話中の発声待ち、集中・緊迫・期限切れによる抑制、音響タグと抑揚の変換を検証します。作品名はユーザー指定です。記憶の一致や伏線の意味を AI が正確に推論したことを示すものではありません。

実機試験では台詞区間と発声開始・停止を手作業で時刻付けし、割り込み数、重要場面から表情までの遅延、不要発言と誤想起を数えてください。低電池、権限解除、通信断、ユーザーの割り込みを同じ作品で比較します。Motorola 実機の電力・発熱・RAM・CPU、実コンテンツの正解率・遅延、実 API 料金、VOICEVOX 音質は未測定。ホストの音声試験は生成 AI API を呼びません。

## Android 15 / x86_64

[Actions 48944996027](https://github.com/juncarly-bot/Engawa-AI-Companion-for-Shared-Experiences-/actions/runs/48944996027) は16成功・0失敗・1スキップ。PlaybackTest.jniLoads 0.025秒。japanesePcmWithoutMicrophone 4.353秒はテスト用ファイル転送・初期化・7.2秒の ja.wav 認識・検査・後片付けを含むテスト所要時間です。認識結果に「弁当」と「パン」が含まれることを検証しました。エミュレーターで実際のモデルを使用しましたが、AudioPlaybackCapture のライブ許可・録音は対象外です。画面 fixture と周期字幕の回帰試験も成功しました。
