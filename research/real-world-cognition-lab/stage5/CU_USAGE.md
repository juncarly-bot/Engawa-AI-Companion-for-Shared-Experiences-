# Stage 5 CU 使用実績（最終確認）

## 1. 残高と消費
| 項目 | 値 |
|---|---|
| 第五次研究 開始時残高 | **122.45 CU** |
| 最終残高 | **122.20 CU** |
| 第五次研究 新規消費 | **0.25 CU** |
| 新規消費上限 | 25 CU（遵守、消費率 約1.0%） |
| 最低予備残量 | 28 CU（最終残高 122.20 CU、余裕 94.20 CU） |
| 使用GPU | **T4 のみ**（実測レート 1.32 CU/hr）。L4は未使用 |
| 最終 `sessions` | **No active sessions found on server.** |
| 最終 `usage` | **Active assignments 0、Usage rate 0.00/hr** |
| 有料API呼び出し | **0**（未使用） |
| 追加課金・追加CU購入・有料データセット | 0 |

- 残高の実測推移: 122.45（開始）→ **122.25**（T4セッション1: 映像シーン評価＋音声VAD/Whisper/CLAP/ONNX・TFLite変換、約0.20 CU）→ **122.23**（T4追跡セッション2: fp16修正後、Hungarian行列向きバグで失敗、約0.02 CU）→ **122.20**（T4追跡セッション3: バグ修正版で映画3本の追跡proxy・メディアSHA取得、約0.03 CU）。合計 **0.25 CU** で残高差 122.45−122.20＝0.25 と一致。
- セッション時間はT4レート1.32 CU/hr換算で合計約11〜12分相当（実作業・再試行込み）。Stage4のようなセッション放置・孤立ランタイム課金は発生せず、各exec直後に全出力をdownload・存在/サイズ確認してから次へ進み、終了時に必ず `colab stop` を実行した。
- CPU実験（Phase 0監査、低次元蒸留、ミニGT構築、記憶更新・保留、VADエコーproxy、v2ローカルテスト、manifest/比較表生成）はすべてローカル venv 実行で **CU消費 0**。

## 2. GPU セッション内訳（すべてT4）
| セッション | 作業 | 実測内容 | 残高差分 |
|---|---|---|---:|
| `engawa-stage5-t4` | 映像シーン・音声ストリーム | 映画3本一時取得（約670MB）・2fpsシーン指標・ffmpeg参照カット・Silero VAD（3映画＋FLEURS40本）・Whisper tiny/base/small（FLEURS40＋映画音声SNR混合）・ESC-50 zip一時取得＋CLAP単発/バッチ/重複/onset/映画タグ・ONNX/TFLite変換 | 0.20 CU |
| `engawa-stage5-tr` | 追跡proxy（1回目） | YOLOS/CLIPロード・45s×3フレーム抽出まで。fp16 cast修正後、Hungarian行列向きIndexErrorで失敗（出力なし） | 0.02 CU |
| `engawa-stage5-tr2` | 追跡proxy（2回目） | バグ修正後、映画3本の45s@4fps追跡proxy・YOLOS COCO外ドメイン挙動・CLIP特徴コスト・メディアSHA-256を取得、`tracking_metrics.json` download確認 | 0.03 CU |

- 終了確認コマンド: `colab sessions` → `No active sessions found on server.`、`colab usage` → `Current balance: 122.20 compute units / Usage rate: 0.00/hr / Active assignments: 0`。
- Stage4 の CU差分（0.13 CU の二重計上）は `BASELINE_AUDIT.md` に記録済み。Stage5 はその教訓に従い、内訳合計＝残高差（0.25 CU）で整合している。
