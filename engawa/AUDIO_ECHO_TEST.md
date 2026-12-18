# 音声経路とエコー対策（Phase 9 item 4）

## 1. 既存経路の監査

- **端末の再生音声**: `PlaybackService` が `MediaProjection` 同意下で `AudioPlaybackCaptureConfiguration`（対象 UID の `USAGE_MEDIA` / `USAGE_GAME`）から 16 kHz モノラル PCM を取得。前面アプリが 1 つに確定し、`PlaybackGate.allowed`（設定・前面・同意・利用者発話からのクールダウン）を満たす間だけ動作する。
- **ユーザーのマイク音声**: 現行の Engawa は**常時マイク入力を行っていない**。`RECORD_AUDIO` 権限は `AudioPlaybackCapture` と `PlaybackGate` の条件に含まれるが、`AudioRecord` は再生音キャプチャ設定のみで生成される。マイク経路は未実装（将来の会話音声入力で追加する場合の防御を今回用意）。
- **Engawa 自身の音声**: `Voice` / `SpeechOutput` による TTS 出力。再生音キャプチャの対象 UID は Engawa 自身を除外しているが、端末スピーカー経由でマイクへ回り込む可能性は将来のマイク経路で問題になる。
- **周囲の環境音**: マイク経路が無い現行では取得しない。マイクを追加する場合も「環境音」を発話と断定しない。
- **既存の音声ML**: Silero VAD v5（sherpa-onnx、16 kHz、閾値は `SileroVadGate`）、SenseVoice Small（VAD 済み区間のみ、`PlaybackWords`）、YAMNet（TFLite、`AcousticEvents` 経由で 9 カテゴリへ写像）。VAD/ASR/YAMNet は `AudioFanout` の有界キューで分離され、実デコードと擬似負荷は `AudioPipelineStats` で区別される（Phase 8）。
- **制約**: DRM / `allowAudioPlaybackCapture=false` / 通話・アラート音は Android がキャプチャを拒否する。拒否・無音時は `PlaybackService.failed()` または無音として扱い、音響イベントを捏造しない。`FLAG_SECURE` は画面側の制約。

## 2. 追加した対策（`AudioEchoGuard`）

Stage 5 の proxy では、スピーカー再生音のエコー尾 3000 ms・エコー率 1.0 で VAD 音声反応が .17→.000 に低下した一方、非言語反応は .833 維持された。これを踏まえ、マイク経路を追加したときに再生音・ユーザー発話・Engawa 自身・環境音を混同しない純 Java のガードを実装した。

- 入力: `micAvailable`, `aecAvailable`, `route`（SPEAKER/HEADSET/BLUETOOTH/UNKNOWN）, `playbackActive`, `playbackSpeechProb`, `playbackRmsDb`, `micSpeechProb`, `micRmsDb`, `engawaSpeaking`, `correlation`, `micOnset`。
- 出力: `source`（PLAYBACK / USER_MIC / ENGAWA_VOICE / AMBIENT）、`userSpeaking`、`allowSpeechOutput`、`suppressForEcho`、`keepBodyReaction`、`echoProbability`、理由。
- ルール:
  - Engawa 自身の音声は常に `ENGAWA_VOICE`。自己割り込みを許さず、身体反応は維持。
  - マイク未取得（現行経路）は発話と断定せず `PLAYBACK` / `AMBIENT`。`allowSpeechOutput=true`。
  - エコー尾: スピーカー 3000 ms、Bluetooth 1200 ms、ヘッドセット 250 ms。再生音の発話確率が上がった時点から尾を更新。
  - エコー判定: 尾の期間、マイク/再生音量比（mic − playback ≥ −3 dB）、相関 ≥ 0.55、AEC なし、スピーカー経路を組み合わせる。エコー中は `USER_MIC` にせず、`suppressForEcho=true`、身体反応は維持。
  - ヒステリシス: ユーザー発話は 0.55 で進入、0.32 で終了。中間値では直前の状態を維持。
  - AEC: `AcousticEchoCanceler.isAvailable()` を `PlaybackService` で取得。使える場合でも相関が高ければエコー寄りに判定（保守的）。実機での AEC 実効性は未検証。
  - イヤホン経路で再生音が無い場合は短い発話として扱い、スピーカーより誤抑制しにくくする。
- `PlaybackService` への接続: 起動時に出力ルート（`AudioManager.getDevices(GET_DEVICES_OUTPUTS)`）と AEC 可否を取得し、250 ms ブロックごとに `echoGuard.observe(...)` を実行。`micAvailable=false`（現行はマイクを取得しない）で再生音を `PLAYBACK` として分類する。`echoDecision()` / `echoSummary()` は診断用で UI には出さない。
- ユーザー発話中の割り込み抑制は既存の `PlaybackGate` / `SpeechTiming` / `CoViewingDirector` が担当し、本ガードは音声経路の判定のみを担う（表情・身体反応は維持）。

## 3. 検証

- JVM `AudioEchoGuardTest`: スピーカー 3 秒尾でマイク発話を誤認しない・身体反応維持、テール終了後 AEC/イヤホンでユーザー発話へ復帰、マイク未取得フォールバック、Engawa 自身の音声、ヒステリシス、音量比と環境音。
- Android 15 `Phase9DeviceTest`: 端末上で `AudioEchoGuard` のスピーカーエコー入力が `userSpeaking=false` / `keepBodyReaction=true` になることを確認。
- Android 15 実機・エミュレーターの AudioPlaybackCapture 実測・AEC 実効性・スピーカー/イヤホン切替・実際のマイク回り込みは**未検証**（実機 Motorola edge 40 で確認する項目、`DEVICE_TEST_REPORT.md`）。Stage 5 の数値は合成 proxy であり実機測定ではない。
- プライバシー: 生 PCM は保存しない。`PlaybackGate` の同意・停止世代・前面アプリ限定は維持。`AcousticEchoCanceler` は取得可否のみで、マイクを新規に開くものではない。
