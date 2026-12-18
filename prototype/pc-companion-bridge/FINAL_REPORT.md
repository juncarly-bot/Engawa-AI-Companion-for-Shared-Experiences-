# FINAL_REPORT — Engawa PC Companion Bridge（独立試作）

- リポジトリ: `kizoku777/Engawa-AI-Companion-for-Shared-Experiences-`
- ブランチ: `prototype/pc-companion-bridge`（起点: `origin/main` 99254f9）
- 保存先: `prototype/pc-companion-bridge/`
- 作業方法: 専用 git worktree を使用。既存の Android 本体（`engawa/`）・`main`・研究ブランチは変更していません。
- 有料 API の利用: **なし（0 回）**。OCR は Windows 標準 OCR、認識は ONNX Runtime、通信はローカル TCP のみ。

## 1. 結論（先に要点）

1. **Windows 側の動作可能な試作を完成させました。** 対象ウィンドウ選択、明示同意、画面取得（クライアント領域の `PrintWindow`、フォールバック付き）、再生音声レベル（WASAPI ループバック）、Windows OCR、160×90 フレーム差分、イベント検出、CPU/RAM 表示、一時停止、接続状態確認を備えた WinForms UI と、同一エンジンのヘッドレス実行を実装しました。
2. **ローカルネットワーク用プロトコル `engawa-bridge-v1` を実装し、独立 Python 受信クライアントとループバックで相互接続できました。** 認証付きペアリング（256-bit 使い捨て招待）、ECDH P-256 + HKDF-SHA256 + HMAC-SHA256 相互認証、AES-256-GCM、方向別カウンタ、切断・再接続、未 ACK リプレイ、重複排除、通信量制限（トークンバケット）、RTT・時刻同期を実装・検証しました。
3. **3 方式（A: 軽量イベント / B: 圧縮画像 / C: OCR+ONNX 構造化）と 5 つの観察頻度（0.5 / 1 / 2 / 5 / adaptive）をホスト実測で比較しました。** 既定は **モード A + adaptive** を推奨します。連続的に変化する合成ゲームでは adaptive はほぼ 2 fps に落ち着きましたが、静止画面では 0.526 fps まで低下しました。Mode B は PC 負荷最小（CPU 15.9%、RAM 60MB）ながら通信量が 1.21 MB/分と最多、Mode C は ONNX 自体は 1.07 ms/回と軽量ですが、未校正の研究モデルのため出力を `uncertain` 扱いとしました。
4. **合成ターゲット（60 fps 上限、GDI+）の平均 FPS は全条件で 59.58〜60.02 fps**（ベースライン 60.00 fps、差 −0.42〜+0.03 fps、p99 差 −0.24〜+0.73 ms）で、このターゲットでは明確な FPS 低下は観測されませんでした。**GPU 負荷の高い実ゲームでの影響は未検証**です。
5. **復旧・認証・プライバシー試験は 10 / 10 合格。** 誤ペアリング拒否、フレーム改ざん検知、再接続と観察再開、未 ACK リプレイ＋重複排除、リモート一時停止、通信量上限、同意なし取得ゼロ、機密ウィンドウ拒否、対象ウィンドウ再起動復帰、ワイルドカード／公開アドレス bind 拒否を確認しました。
6. **Android 実機・Android アプリへの組み込みは未実施です。** この環境に Android SDK / adb / 実機（Motorola edge 40）がありませんでした。検証は PC と独立 Python 模擬受信側のループバックであり、**実機接続成功は主張しません**。移植手順と Keystore・コーディネータの注意点を [docs/ANDROID_PORTING.md](docs/ANDROID_PORTING.md) にまとめました。
7. **Stage6 の既存 ONNX ウェイトをホストで検証しました。** fp32 HUD CNN は動作（1.09 ms/回）。動的 INT8 群は ONNX Runtime 1.23.2 CPU EP が `ConvInteger` 未実装のため実行不能、音声蒸留モデルは外部データファイル欠落でロード不能でした。fp32 の HUD CNN のみモード C に任意統合し、未校正のため `state="uncertain"` で送信します。

## 2. 環境と検証範囲

| 項目 | 内容 |
|---|---|
| ホスト CPU | AMD Ryzen 5 8645HS（6C/12T）— 指定環境と一致 |
| ホスト GPU | AMD Radeon 760M Graphics（iGPU）— 指定環境と一致 |
| RAM | 16GB 搭載、Windows 認識 13.81GB |
| OS | Windows 11 Home 10.0.26300 |
| ツール | .NET SDK 10.0.400 / ランタイム 10.0.11、Python 3.15.2、cryptography 51.0.1、jsonschema 4.26.0、ONNX Runtime 1.23.2 |
| 対象スマホ | Motorola edge 40（Android 14 以上）を想定。**未接続・未検証** |
| ターゲット | 自作合成 `Engawa.TargetGame`（1024×600、GDI+、60 fps 上限）。商用ゲームではない |
| ネットワーク | ループバック（127.0.0.1）のみ。LAN/Wi-Fi 越しの実測なし |
| 実測 / 推計の区別 | 本文の数値はすべてホスト実測。他環境の数値は [docs/BENCHMARK_REPORT.md](docs/BENCHMARK_REPORT.md) §8 に「推計（未実測）」として分離 |

## 3. 成果物一覧

| 区分 | 成果物 | パス |
|---|---|---|
| Windows 試作 | WinForms UI + ヘッドレス + キャプチャ + OCR + 音声 + ONNX + プロトコル（C# / .NET 10） | [src/Engawa.PcBridge/](src/Engawa.PcBridge/) |
| 検証用ターゲット | 合成ゲーム（`--static` で静止画面も可能） | [src/Engawa.TargetGame/](src/Engawa.TargetGame/) |
| 計測補助 | PDH GPU サンプラ、Stage6 ONNX プローブ | [src/Engawa.GpuSampler/](src/Engawa.GpuSampler/), [src/Engawa.Stage6Probe/](src/Engawa.Stage6Probe/) |
| 受信テストクライアント | 独立 Python 実装（pair / reconnect / vector、スキーマ検証・重複排除・ACK・ping） | [clients/receiver_client.py](clients/receiver_client.py) |
| プロトコル仕様 | `engawa-bridge-v1` 詳細 | [docs/PROTOCOL.md](docs/PROTOCOL.md) |
| イベントスキーマ | Stage6 `EVENT_SCHEMA.json` 無変更コピー + 出典 | [protocol/EVENT_SCHEMA.json](protocol/EVENT_SCHEMA.json), [protocol/PROVENANCE.md](protocol/PROVENANCE.md) |
| 認証・プライバシー | 設計・脅威・限界 | [docs/SECURITY_PRIVACY.md](docs/SECURITY_PRIVACY.md) |
| アーキテクチャ | 3 方式・状態機械・二重認識防止 | [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) |
| 起動手順 | ビルド・UI・CLI・受信側・トラブルシュート | [docs/STARTUP.md](docs/STARTUP.md), [README.md](README.md) |
| 性能比較 | ホスト実測・推計の分離 | [docs/BENCHMARK_REPORT.md](docs/BENCHMARK_REPORT.md) |
| 障害復旧試験 | 10 シナリオ | [docs/RECOVERY_TEST_REPORT.md](docs/RECOVERY_TEST_REPORT.md) |
| モデル比較 | Stage6 ONNX の実測と採否 | [docs/MODEL_COMPARISON.md](docs/MODEL_COMPARISON.md) |
| Android 移植 | 手順・Kotlin 参考断片・チェックリスト | [docs/ANDROID_PORTING.md](docs/ANDROID_PORTING.md) |
| 生データ | ベンチマーク・復旧・音声・静止 adaptive・ONNX | [results/](results/) |
| 補助スクリプト | フィクスチャ生成・暗号テスト・ビルド・UI 起動 | [scripts/](scripts/), [tests/](tests/) |

## 4. 実装内容の詳細

### 4.1 Windows 側

- **対象ウィンドウ選択**: `EnumWindows` で可視トップレベルウィンドウを列挙（DWM クローク除外、自プロセス・入力系除外）。プロセス名とタイトルを表示。UI は更新ボタンで再列挙。
- **明示同意**: 同意チェック + 開始ボタン。同意は永続化しない。ヘッドレスは `--consent-screen` 必須。画面同意なしの音声同意は拒否。同意なし・切断中・一時停止中・対象なし・ブロック対象では取得ループを起動しない。
- **画面取得**: クライアント領域優先の `PrintWindow(PW_CLIENTONLY | PW_RENDERFULLCONTENT)` → `PW_CLIENTONLY` → ウィンドウ全体 → ウィンドウ DC の `BitBlt`。デスクトップ DC は使いません。排他フルスクリーン等で取得不能な場合は黒画面検出（97% 以上が輝度 8 以下）でイベントを出しません。
- **再生音声**: NAudio の `WasapiLoopbackCapture`。明示同意時のみ起動し、200ms ごとに RMS/ピーク dBFS を算出。開始・2 秒ごとの要約・終了を `audio_event` として送信。PCM は保存も送信もしません。
- **OCR**: `Windows.Media.Ocr`（オフライン）。日本語パック優先、なければユーザープロファイル言語。テキスト・行数・行ボックス（最大 2000 文字、30 行）をイベントへ。
- **フレーム差分**: 160×90 輝度、平均絶対差・変化画素率・スコア。黒画面判定、HUD 用 96×96 テンソル、予算内 JPEG エンコード（品質段階的縮小）も同一クラス。
- **イベント検出**: OCR 変化、画素変化、高変化 `importance_event`、圧縮画像オファー/要求、ONNX の `game_state`/`game_event`、音声レベル。Stage6 `EVENT_SCHEMA.json` の必須 14 フィールドをすべて出力。
- **CPU/RAM 表示**: UI に Bridge プロセス CPU（1 コア基準、直近・平均）、RAM、システム RAM 使用率、フレーム数、実測 fps、イベント数を 500ms ごとに表示。GPU はヘッドレス計測用サンプラで取得。
- **一時停止**: UI の「一時停止／再開」（ユーザー操作）、スマホからの `control: pause`/`resume`（`paused_remote`）、切断時の自動停止。ユーザー一時停止はスマホの resume では解除されません。
- **接続状態確認**: 未待機、待機中、接続中クライアント名、RTT、時刻差、保留イベント数、送信量・予算残、切断ボタン、全ペアリング削除。
- **保護コンテンツ除外**: プロセス／タイトルキーワードブロックリスト、OS Display Affinity、黒画面検出、タイトル非送信既定。詳細と限界は [docs/SECURITY_PRIVACY.md](docs/SECURITY_PRIVACY.md)。
- **設定**: `config.example.json` と `%LOCALAPPDATA%\EngawaPcBridge\config.json`。UI から方式・頻度・OCR・ONNX フォルダを変更可能。同意状態は保存しません。

### 4.2 通信・認証

- 平文ハンドシェイク（hello → challenge）→ ハンドシェイクエポック（auth → auth_result）→ セッションエポック（session_open 以降）。
- 招待は 256-bit 秘密を含む JSON。UI で 3 分有効、ヘッドレスで 300 秒有効、1 回限り、失敗 5 回で無効化。成功時に 32 バイト再開トークンを 1 回だけ発行。
- PC 側の再開トークンは Windows DPAPI (CurrentUser) で暗号化して `paired_clients.json` に保存。平文トークン・招待秘密は保存しません。テストクライアントの状態ファイルは平文トークンを含むため秘密情報として扱います。
- 暗号フレームは AES-256-GCM。ノンスは `0x00000000 || uint64_be(seq)`、AAD は `engawa-bridge-v1|<dir>|<seq>`。厳密な順序カウンタでリプレイを拒否。方向別キー。
- イベントリプレイは at-least-once。保留バッファはメモリ内 64 件・60 秒。ACK 累積。受信側は `event_id` と `dedup_key`+TTL で重複排除。
- 通信量はトークンバケット（容量＝補充＝`max_bytes_per_minute`、既定 1,000,000 バイト）。制御フレームは予算外。
- bind は loopback / プライベート / リンクローカルの明示アドレスのみ。`0.0.0.0`・公開 IP・外部公開・UPnP なし。

## 5. ホスト実測結果（要約）

全詳細は [docs/BENCHMARK_REPORT.md](docs/BENCHMARK_REPORT.md) と [results/benchmark/benchmark_results.json](results/benchmark/benchmark_results.json)。

### 5.1 観察頻度（モード A、16.1 秒、合成ターゲット）

| 条件 | 実測 fps | フレーム | OCR | 一意イベント | wire kB/分 | CPU（1 コア） | RAM 平均 | 認識 avg / p95 | ターゲット FPS |
|---|---:|---:|---:|---:|---:|---:|---:|---|---:|
| 0.5 fps | 0.49 | 8 | 8 | 8 | 98.3 | 19.1% | 79.9 MB | 108.1 / 197.8 ms | 60.02 |
| 1 fps | 0.99 | 16 | 16 | 16 | 151.7 | 25.3% | 81.3 MB | 105.0 / 231.6 ms | 59.97 |
| 2 fps | 1.98 | 32 | 32 | 32 | 259.3 | 34.2% | 83.0 MB | 99.0 / 106.1 ms | 60.00 |
| 5 fps | 4.82 | 78 | 27 | 42 | 287.2 | 35.1% | 85.6 MB | 57.7 / 104.4 ms | 60.00 |
| adaptive | 1.98 | 32 | 28 | 30 | 241.0 | 30.8% | 82.2 MB | 91.8 / 109.0 ms | 59.91 |

- 5 fps はフレーム数が 2.4 倍でも、OCR 最小間隔 450ms と重複排除（27 件抑止）により一意イベントは 42 件（+31%）、通信量 +11%、CPU は 2 fps と同程度。
- adaptive は連続変化の合成ゲームでほぼ 2 fps に収束（バースト 1 回）。**静止ターゲットでは 0.526 fps（5 フレーム/9.5 秒、OCR 1 回、イベント 1 件）** に低下（[results/adaptive_quiet_test.json](results/adaptive_quiet_test.json)）。

### 5.2 3 方式（16.1 秒）

| 条件 | Mode | 実測 fps | OCR / ONNX | 一意イベント | 画像 | wire kB/分 | CPU（1 コア） | RAM 平均 | 認識 avg | ターゲット FPS |
|---|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| 2 fps | A | 1.98 | 32 / 0 | 32 | 0 | 259.3 | 34.2% | 83.0 MB | 99.0 ms | 60.00 |
| 2 fps | B | 1.98 | 0 / 0 | 11 | 11 | 1,214.5 | 15.9% | 60.0 MB | 38.5 ms | 59.58 |
| 2 fps | C | 1.91 | 31 / 31 | 46 | 0 | 336.8 | 41.7% | 107.2 MB | 98.5 ms | 59.62 |
| adaptive | A | 1.98 | 28 / 0 | 30 | 0 | 241.0 | 30.8% | 82.2 MB | 91.8 ms | 59.91 |
| adaptive | B | 2.04 | 0 / 0 | 11 | 11 | 1,210.2 | 14.6% | 58.7 MB | 36.3 ms | 59.92 |
| adaptive | C | 1.98 | 28 / 32 | 43 | 0 | 314.1 | 40.4% | 106.0 MB | 89.1 ms | 59.97 |

- **A を既定推奨**。PC 負荷と通信量のバランスが良く、OCR テキストという解釈可能なイベントを送れるため。
- **B は PC 負荷最小・通信量最大**。1 画像約 27 kB、11 枚/16 秒。Android 側の画像認識が未実装のため、単独では Engawa の認知に接続できません。
- **C は ONNX が 1.07 ms/回（p95 1.35 ms）と軽量だが OCR が支配的**。A 比 CPU +7.5pt、RAM +24MB、イベント +44%。Stage6 HUD CNN は合成ミニゲーム学習で対象タイトル未校正のため、出力は `uncertain`・信頼度上限 0.70。現時点では A に対する明確な優位は示せませんでした。

### 5.3 ゲーム負荷・遅延・通信

- ターゲット平均 FPS: ベースライン 60.00、全 9 条件 59.58〜60.02（差 −0.42〜+0.03 fps、−0.7%〜+0.0%）。p99 差 −0.24〜+0.73 ms。25ms 超フレーム 69〜76 / 16.1 秒（ベースライン 70.0）。**合成 GDI+ ターゲットでは明確な悪化なし**。
- ブリッジ CPU 最大 41.7%（1 コア基準）＝全 12 論理コアの 3.5% 相当。RAM 平均 58.7〜107.2 MB、ピーク 67.2〜117.4 MB。
- GPU（PDH エンジン合計、1 Hz）: 4.8〜6.5% 平均。ランの後半・adaptive でやや高く、ノイズ大。ブリッジ PID 寄与は 0.0% 観測。**GPU 負荷の評価としては不十分**。
- RTT 平均 0.56〜1.06 ms（ループバック、p95 1〜5 ms）、時刻ずれ最大絶対値 0.5〜1.5 ms。
- 全 9 条件でスキーマエラー 0、プロトコルエラー 0、予算落ち 0（既定 1 MB/分）。
- 音声レベル試験: 合成 440Hz 音で `audio_event` 4 件（開始 1・要約 2・終了 1）、スキーマエラー 0、音声ファイル生成なし（[results/audio_test.json](results/audio_test.json)）。
- **他環境の数値（Motorola edge 40、低性能 PC、GPU バウンド実ゲーム等）はすべて推計であり未実測**です（[docs/BENCHMARK_REPORT.md](docs/BENCHMARK_REPORT.md) §8）。

## 6. 障害時の復旧試験（要約）

全 10 シナリオ合格（[docs/RECOVERY_TEST_REPORT.md](docs/RECOVERY_TEST_REPORT.md)、[results/recovery_tests.json](results/recovery_tests.json)）。

| シナリオ | 結果 | 主な実測 |
|---|---|---|
| 誤ペアリング秘密 → 正規ペアリング | PASS | 誤秘密 `auth_failed`、招待は 1 回失敗後も有効、正規でイベント 2 件 |
| 不正長ヘッダ・改ざん auth フレーム | PASS | 両方とも切断、サーバ継続、正規ペアリング成功 |
| 強制切断 → 誤トークン拒否 → 正規再接続 | PASS | `waiting_for_peer`→`observing`、再接続後 3 イベント、累計 8 フレーム |
| スマホからの pause / resume | PASS | 停止中 2.2 秒の新規イベント 0、再開後 1 件 |
| 未 ACK リプレイ + 重複排除 | PASS | サーバ 6 件リプレイ、再接続側で 5 件重複抑止・新規 4 件 |
| 通信量上限（Mode B、60 kB/分） | PASS | 消費 58,723 B、画像 2 枚予算落ち、ping 7 回応答 |
| 同意なし | PASS | `awaiting_consent`、frames_attempted 0、イベント 0 |
| 機密ウィンドウ（`1Password - Vault`） | PASS | `blocked`、frames_attempted 0、イベント 0 |
| 対象終了 → 再起動 | PASS | `waiting_for_target`→`observing`、復帰後 3 イベント |
| `0.0.0.0` / `8.8.8.8` bind | PASS | 両方終了コード 1 で拒否 |

追加: `tests/test_crypto_vectors.py`（RFC 5869 テストベクタ、AES-GCM 往復・改ざん・リプレイ・方向違い）合格。

## 7. Stage6 ONNX モデル比較（要約）

詳細は [docs/MODEL_COMPARISON.md](docs/MODEL_COMPARISON.md)、[results/stage6_onnx_probe.json](results/stage6_onnx_probe.json)。

- **HUD CNN fp32**（325,873 B）: ロード 130ms（初回）、推論平均 1.09ms / p95 1.32ms。12 枚の合成フィクスチャでイベント top-1 0.667、danger 1.00、HP MAE 23.8、スコア MAE 3333。**同じ合成文法に対するサニティ検査**であり実ゲーム精度ではない。モード C で任意利用、`uncertain` 扱い。
- **動的 INT8 4 モデル**（HUD、CRNN v2、蒸留学生、ReID CE）: すべて `ConvInteger` 未実装でホストの ONNX Runtime 1.23.2 CPU EP では実行不能。
- **音声 CRNN v2 fp32**（1,216,332 B）: ゼロ入力で平均 11.2ms / p95 12.1ms だが、log-mel 前処理が必要で、精度（clean top1 0.54、precision 0.19）と ESC-50 非商用ライセンスの面から未統合。
- **音声蒸留学生 fp32**（43,364 B）: 外部データ `s6_audio_student_distilled.onnx.data` 欠落でロード不能。
- **ReID fp32**（4,449,060 B）: ゼロ入力 1.20ms だが、人物検出・追跡なし、MOT17 非商用、学習ヘッドは未知 ID に弱いため未統合。
- CLAP ヘッド（backbone 約 614MB）と Speech U-Net（低 SNR で ASR 悪化）は対象外。

## 8. 要件チェックリスト

| 要件 | 状態 | 根拠・備考 |
|---|---|---|
| 専用ブランチ・worktree・保存先 | 完了 | `prototype/pc-companion-bridge`、`prototype/pc-companion-bridge/` |
| 既存 Android 本体・研究ブランチ不変更 | 完了 | 変更は本ディレクトリのみ |
| 対象ウィンドウ選択 | 完了 | UI 一覧・ヘッドレス `--target` |
| ユーザー許可による画面取得 | 完了 | UI 同意 + 開始、CLI `--consent-screen`、同意なし frames_attempted=0 を試験 |
| ゲーム画面取得 | 一部 | 合成ゲームで動作。`PrintWindow` ベースのため排他フルスクリーン GPU ゲームは未検証・黒画面の可能性 |
| 再生音声取得 | 一部 | WASAPI ループバックでレベル検出のみ（音声認識なし）。合成音で動作確認 |
| OCR | 完了 | Windows 標準 OCR（ja/en） |
| フレーム差分 | 完了 | 160×90 輝度 |
| イベント検出 | 完了 | OCR 変化・画素変化・重要イベント・画像・HUD・音声レベル |
| CPU/RAM 利用量表示 | 完了 | UI に 500ms 更新、ヘッドレス集計 |
| 一時停止 | 完了 | ユーザー操作・リモート操作・切断時停止 |
| 接続状態確認 | 完了 | UI 接続状態・RTT・時刻差・保留数 |
| ローカルネットワーク | 完了 | loopback / プライベートのみ bind・接続元制限、公開なし |
| 認証付きペアリング | 完了 | 256-bit 招待、相互 HMAC、1 回限り、期限、失敗上限、レート制限 |
| 暗号化通信 | 完了 | AES-256-GCM、P-256 ECDH、HKDF、方向別カウンタ |
| 切断と再接続 | 完了 | ループバックで自動復帰・再接続試験合格 |
| 通信量制限 | 完了 | トークンバケット、上限試験合格 |
| 遅延測定・時刻同期 | 完了 | ping/pong、RTT 0.56〜1.06 ms（loopback） |
| 重複イベント排除 | 完了 | PC 側 DedupCache + 受信側 event_id/dedup_key + リプレイ試験 |
| 外部公開禁止・同意なし取得禁止・生メディア非保存 | 完了 | bind 拒否試験、同意なし試験、音声・画像の保存コードなし |
| 機密アプリ・保護コンテンツ除外 | 一部 | ブロックリスト・Display Affinity・黒画面検出。ブラウザ内の機密ページ等は完全検出不可（限界明記） |
| 不正対策・OS 保護の回避なし | 完了 | 回避コードなし。取得不能は黒画面として処理 |
| EVENT_SCHEMA.json 準拠 | 完了 | 無変更コピー、全送信イベントのスキーマ検証エラー 0 |
| PC/スマホで二重認識しない構成 | 完了（設計・A/C 実装） | A/C は PC 認識済みイベントのみ、B は PC OCR なし。Android 実装は未着手 |
| 既存 ONNX モデル比較 | 完了 | fp32 実行・INT8/外部データ問題・音声/ReID/CLAP/U-Net の採否 |
| 5 頻度の負荷比較（CPU/GPU/RAM/通信/認識遅延/FPS） | 完了（合成ターゲット） | 実ゲームは未検証。GPU は PDH 近似指標 |
| ホスト実測と他環境推計の区別 | 完了 | 推計はベンチマーク報告 §8 のみ |
| Android 接続検証（ループバック + 模擬受信側） | 完了 | 独立 Python 受信側で相互接続、実機成功とは主張しない |
| Android 移植手順 | 完了 | [docs/ANDROID_PORTING.md](docs/ANDROID_PORTING.md)（コード片は未コンパイル） |
| 有料 API 不使用 | 完了 | 0 回 |
| 専用ブランチへ commit・push | 完了 | 本ファイルを含むコミットを `origin/prototype/pc-companion-bridge` へ push |

## 9. 既知の限界と未検証事項

1. **Android 実機・既存 Android アプリへの統合**は未実施。Motorola edge 40 での Wi-Fi 接続、Doze/省電力、Keystore、電池・発熱は未検証。
2. **商用ゲーム・GPU 負荷の高い実ゲーム**での取得可否と FPS 影響は未検証。排他フルスクリーンでは黒画面になる可能性が高い。`Windows.Graphics.Capture` への置き換えは将来課題。
3. **GPU 使用率の測定**は PDH エンジン合計の近似で、ノイズが大きく、ブリッジ由来の増分を分離できていません。
4. **OCR 精度**: Windows OCR の日本語エンジンは英語 HUD を誤読することがあります。UI 設定は `preferred_ocr_language`（既定 `ja`）で、英語優先に変更可能。
5. **モード C の ONNX 出力**は対象タイトルで未校正。Stage6 の動的 INT8 と音声蒸留モデルはホストで実行不能でした。
6. **保護コンテンツ除外**はブロックリスト方式で完全ではありません。ユーザーが共有してよい内容だけを対象にする運用が前提です。
7. **ベンチマークは各条件 1 回**（ベースラインのみ 2 回）で、反復統計・信頼区間はありません。合成ターゲットのフレーム間隔自体が二峰性のジッターを持ちます。
8. **ヘッドレス終了時は `bye` を送らずに切断**します（受信側は EOF を正常終了として処理）。`bye` メッセージ型は予約済みです。
9. UI の「ログを保存」は明示操作時のみテキストを保存します。イベント本文や生メディアは保存しません。

## 10. 次のステップ（推奨順）

1. Motorola edge 40 実機で、[docs/ANDROID_PORTING.md](docs/ANDROID_PORTING.md) に従った Kotlin 受信モジュールを別ブランチで実装・検証（まず暗号ベクタと loopback 相互接続、次に LAN・再接続・電池）。
2. 実ゲーム（ボーダーレス／ウィンドウモード）で取得可否と FPS 影響を計測。必要なら `Windows.Graphics.Capture` 実装を追加。
3. Mode C の HUD CNN を対象ゲームで再評価・校正。音声を使うなら log-mel 前処理と軽量イベントモデルを再検討。
4. ブロックリストのユーザー拡張 UI、OCR 言語選択 UI、ネットワークインターフェース選択の使い勝手改善。
5. 長時間ソーク・反復ベンチマーク・Android 実機を含む復旧試験の拡充。

## 11. 再現コマンド（要約）

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File .\scripts\build.ps1
.\.venv\Scripts\python.exe tests\test_crypto_vectors.py
.\.venv\Scripts\python.exe scripts\recovery_tests.py --out results\recovery_tests.json
.\.venv\Scripts\python.exe scripts\audio_test.py
.\.venv\Scripts\python.exe scripts\adaptive_quiet_test.py
.\.venv\Scripts\python.exe scripts\benchmark.py --duration 15 --out-dir results\benchmark
```

詳細・引数・トラブルシュートは [docs/STARTUP.md](docs/STARTUP.md) を参照してください。
