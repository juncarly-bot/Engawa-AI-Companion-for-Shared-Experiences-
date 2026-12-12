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

## 2026-12-12 統合認知版

### YAMNet 実モデル、Linux x86_64 CPU

モデルと依存版は OSS_DEPENDENCIES.md に記載。CI と同じ ja.wav の先頭から重複なしの975ms×7窓で Speech 0.957〜0.988、同じ長さのゼロ入力で0.004。日本語音声で invoke は1.18〜3.24ms。端末の応答速度や会話の認識率とは異なる。

[ESC-50](https://github.com/karolpiczak/ESC-50/tree/33c8ce9eb2cf0b1c2f8bcf322eb349b6be34dbb6)、Karol J. Piczak, ESC: Dataset for Environmental Sound Classification, ACM Multimedia 2015。CC BY-NC、非商用の比較に使用。原音をリポジトリや APK に含めない。各録音の出典は同コミットの meta/esc50.csv の src_file と元の Freesound。fold 1〜3 の laughing、crying_baby、footsteps、clapping、dog、rain 先頭各3本。モノラルのまま16 kHzへ線形補間し、毎秒末尾975msの5窓を推論。録音中に一度でも対象群が残ったら検出。犬は動物群、雨は環境音群で採点。6群に限定した比較で、Android側の上位3件制限、音量ゲート、他ラベルとの競合は含めない。

| fold | 従来閾値 TP/FP/FN | 緩い閾値 TP/FP/FN |
|---|---|---|
| 1 | 11/2/7 | 13/2/5 |
| 2 | 9/0/9 | 11/0/7 |
| 3 | 12/0/6 | 13/0/5 |

初期候補は単発0.56、継続0.29。比較候補は0.38、0.21。合算した適合率94.1%→94.9%、再現率59.3%→68.5%。追加検出は拍手2本、笑い声3本。赤ちゃんの泣き声を笑い・動物と誤る例あり。調整に使った同じ標本での比較なので未知データへの一般化は未検証。実装では改善の見えた2群の弱い候補だけ視線用に採用し、発言、LLM入力、記憶には昇格させない。

### LiteRT-LM と llama.cpp の隔離比較

Qwen3-0.6B で爆発音のみ、勝利＋利用者の発話中、感想を求められた場面を順番に入力した。選択肢は wait、react、speak。日本語だけの初回指示では両者ともコードフェンスなどで厳密な JSON 0/3。例を追加した再試験では両者3/3、期待行動との一致は両者1/3。端末側が発話抑制を担う根拠になる。3問は挙動確認用であり日本語能力の総合評価には使えない。

| 実行系 | モデル | 3試行の経過秒（例あり） | 最大サンプル RSS |
|---|---|---|---|
| llama-simple CPU | Q8_0 GGUF | 1.703 / 1.500 / 1.596 | 716396 KiB |
| litert-lm run CPU | dynamic_wi4b32_afp32 | 3.871 / 3.434 / 3.008 | 735300 KiB |

1件ごとに別プロセスを終了してから次を起動。起動、プロンプト処理、生成、終了の合計。Linux /proc を20ms間隔でサンプリング。モデル量子化、スレッド設定、キャッシュ、CLI 起動費が異なる。TTFT・トークン速度の比較や Android 端末での優劣を意味しない。GPU/NPU、画像処理、ゲーム同時利用、熱、電池は未測定。

### 再現

仮想環境に ai-edge-litert==2.4.1、numpy==2.5.5、litert-lm==0.20.1 を入れる。上記の固定版 llama-simple を PATH に追加する。COG_DATA に検証済みの yam.tflite、ja.wav、qwen.gguf、qwen.litertlm を置く。音声 SHA は ci/pcm-fixture.sh に記載。

```sh
for fold in 1 2 3; do python tools/acoustic_eval.py "$COG_DATA/yam.tflite" "$fold"; done
python tools/cognition_bench.py yam lm
python tools/cognition_bench.py lm few
./gradlew :app:testDebugUnitTest
bash tools/motion-replay.sh
```

### 仮想時計での動作調停

静止画サンプリングと音楽の身振りを別々に計数。後者は1.5秒ごとに音楽候補が入る負荷シナリオ。各動作中に16ms刻みで座標を検査。実時間、実音源への同期、描画 FPS の評価ではない。

| 時間 | 固定10秒→適応取得 | 身振り設定 0 / 25 / 75 / 100 |
|---|---|---|
| 10分 | 60→32 | 0 / 40 / 67 / 200 |
| 60分 | 360→182 | 0 / 240 / 400 / 1200 |
| 180分 | 1080→542 | 0 / 720 / 1200 / 3600 |

実機では同じ許可済み映像を各設定で再生し、同じ音量・輝度・電池条件で、開始前と10分、60分後に adb shell dumpsys meminfo dev.muse.plus、dumpsys thermalservice、dumpsys battery、dumpsys gfxinfo dev.muse.plus を比較する。判断トレースで発話、静観、AI呼び出しを集計し、映像の正解時刻と手作業で照合する。取得時は個人情報を記録しない。

### 共同鑑賞の判断を分離した比較

tools/PolicyReplay.java は35秒ごとに画面差分、3件ごとに音量変化、10件ごとに勝利表示と歓声、そのうち半数に台詞を重ねる。共通の snapshot に対し、PR #2 の gate と今回の dispatchGate を比較。予算は利用可能、キャッシュなし。勝利表示時だけ確信度96の発話案を模擬入力した。

| 仮想時間 | gate → dispatchGate を通る回数 | 勝利表示を判断対象に選んだ数 | 発話採択 / 台詞への割込 |
|---|---|---|---|
| 10分 | 4 → 1 | 1/1 | 1 / 0 |
| 1時間 | 13 → 10 | 10/10 | 5 / 0 |
| 3時間 | 33 → 30 | 30/30 | 15 / 0 |

この比較では既知のタグと画面文字を直接入力し、選択後のネットワーク、音声再生、実際の発話クールダウンや広告・配信の誤検出を測定していない。通過回数は課金回数ではない。

Android 15 の [最終試験](https://github.com/juncarly-bot/Engawa-AI-Companion-for-Shared-Experiences-/actions/runs/48965017566) では、実モデルに ja.wav を与える japanesePcmWithoutMicrophone、字幕を2回取得する periodicViewingReadsBothQuietCaptionsWithoutAnExtraAiEvaluation、合成日中英の数字と位置を検査する multilingualCaptions、motionKeepsTouchTarget がすべて成功した。試験の成否と現実の鑑賞品質は別々に扱う。
