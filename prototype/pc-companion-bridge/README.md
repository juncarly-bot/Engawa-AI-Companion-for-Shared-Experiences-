# Engawa PC Companion Bridge（独立試作）

Windows PC のゲーム・動画・読書・作業ウィンドウと再生音声のレベルを、ローカルネットワーク経由で Android 側の Engawa に共有するための独立試作です。

- リポジトリ: `kizoku777/Engawa-AI-Companion-for-Shared-Experiences-`
- ブランチ: `prototype/pc-companion-bridge`
- 保存先: `prototype/pc-companion-bridge/`（専用 git worktree 上で作業）
- 既存の Android 本体・`main`・研究ブランチは変更していません。
- 有料 API は不使用です（OCR は Windows 標準 OCR、認識はローカル処理のみ）。

> **検証範囲の要約（誇張なし）**
> - 実測はすべて **このホスト PC**（Ryzen 5 8645HS / Radeon 760M / Windows 11 / 16GB 搭載・13.81GB 認識）上の **ループバック** で取得しました。
> - 対象ゲームは **自作の合成ターゲット**（`Engawa.TargetGame`、GDI+ 描画）です。商用 GPU ゲームでの実測ではありません。
> - **Motorola edge 40 実機・Android 接続は未検証**です。Android SDK / adb / 実機がこの環境になかったため、独立した Python 模擬受信側（`clients/receiver_client.py`）でループバック検証しました。実機接続成功は主張しません。
> - Android 本体への組み込みは行っていません。移植手順は [docs/ANDROID_PORTING.md](docs/ANDROID_PORTING.md) にまとめています。

![UI 起動直後の画面](docs/images/ui-startup.png)

## すぐ試す（Windows・UI）

必要環境: Windows 10 19041 以降 / .NET 10 SDK / Windows OCR の言語パック（日本語または英語）。初回ビルドのみ NuGet 復元のためネットワークを使います。

```powershell
cd prototype\pc-companion-bridge
.\scripts\build.cmd          # または powershell -NoProfile -ExecutionPolicy Bypass -File .\scripts\build.ps1
.\scripts\run_ui.cmd         # または powershell -NoProfile -ExecutionPolicy Bypass -File .\scripts\run_ui.ps1
```

1. 「1. 対象ウィンドウ」で対象を選ぶ（機密アプリ・DRM 系は `[除外]` と表示され開始できません）。
2. 「2. 観察の許可」で **画面の観察を許可する** をチェック（再生音声のレベルも見る場合のみ音声もチェック）。
3. 「同意して観察を開始」を押す。この操作をするまで画面・音声は取得しません。
4. 「4. 接続とペアリング」で待受アドレス（この PC のみなら Loopback、Android から使うならプライベート LAN の IP）を選び「接続待機を開始」。
5. 「ペアリング招待を発行（3分有効）」→ 表示された招待 JSON をコピーして受信側へ渡す（ログ・共有先に残さない）。
6. `clients/receiver_client.py pair --invite <invite.json> ...` を実行すると接続・認証し、イベント受信と ACK・ping を開始します。

設定値の例は [config.example.json](config.example.json)、詳しい起動手順・引数・トラブルシュートは [docs/STARTUP.md](docs/STARTUP.md) を参照してください。

## 3 方式（比較対象）

| 方式 | PC 側処理 | 送るもの | 既定 | ホスト実測の傾向（16.1 秒・2 fps・合成ゲーム） |
|---|---|---|---|---|
| **A. 軽量認識** | フレーム差分 + Windows OCR | EVENT_SCHEMA 準拠イベントのみ | **既定（推奨）** | CPU 34.2%（1 コア基準）/ 259 kB/分 / 32 イベント / RAM 83 MB |
| B. 圧縮画像 | フレーム差分 + 必要時のみ JPEG 化 | イベント + 圧縮 JPEG（暗号化バイナリフレーム） | 任意 | CPU 15.9% / 1.21 MB/分 / 11 画像 / RAM 60 MB（認識はスマホ側の責務・Android 側未実装） |
| C. 構造化認識 | OCR + Stage6 HUD CNN (ONNX) | 構造化イベント（`game_state` / `game_event` は `uncertain`） | 任意 | CPU 41.7% / 337 kB/分 / 46 イベント / RAM 107 MB。ONNX は 1.07 ms/回だが対象タイトルでは未校正 |

観察頻度は `0.5 / 1 / 2 / 5 fps` と `adaptive` を比較しました。**既定は A + adaptive** です。ただし連続的に動き続ける合成ゲームでは adaptive はほぼ 2 fps に落ち着き（30.8% CPU）、静止画面では 0.53 fps まで下がることを別試験で確認しています（[results/adaptive_quiet_test.json](results/adaptive_quiet_test.json)）。

## 主な成果物

| 成果物 | 場所 |
|---|---|
| Windows 側 UI 兼ヘッドレス試作（C# / .NET 10 WinForms） | [src/Engawa.PcBridge/](src/Engawa.PcBridge/) |
| 合成ターゲットゲーム（検証用・商用ゲームではない） | [src/Engawa.TargetGame/](src/Engawa.TargetGame/) |
| GPU 利用量サンプラ（PDH、ベンチマーク用） | [src/Engawa.GpuSampler/](src/Engawa.GpuSampler/) |
| Stage6 ONNX ウェイトのホスト検証ツール | [src/Engawa.Stage6Probe/](src/Engawa.Stage6Probe/) |
| 独立した受信テストクライアント（Python、プロトコル独立実装） | [clients/receiver_client.py](clients/receiver_client.py), [clients/requirements.txt](clients/requirements.txt) |
| 通信プロトコル仕様 | [docs/PROTOCOL.md](docs/PROTOCOL.md) |
| 認証・暗号・プライバシー設計 | [docs/SECURITY_PRIVACY.md](docs/SECURITY_PRIVACY.md) |
| アーキテクチャ・3 方式・二重認識の考え方 | [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) |
| 起動手順・引数・トラブルシュート | [docs/STARTUP.md](docs/STARTUP.md) |
| 性能比較（ホスト実測と他環境推計を区別） | [docs/BENCHMARK_REPORT.md](docs/BENCHMARK_REPORT.md) |
| 障害時の復旧試験 | [docs/RECOVERY_TEST_REPORT.md](docs/RECOVERY_TEST_REPORT.md) |
| Stage6 ONNX モデル比較 | [docs/MODEL_COMPARISON.md](docs/MODEL_COMPARISON.md) |
| Android 移植手順 | [docs/ANDROID_PORTING.md](docs/ANDROID_PORTING.md) |
| 最終報告 | [FINAL_REPORT.md](FINAL_REPORT.md) |
| イベントスキーマ（Stage6 から変更せずコピー） | [protocol/EVENT_SCHEMA.json](protocol/EVENT_SCHEMA.json), [protocol/PROVENANCE.md](protocol/PROVENANCE.md) |
| 実測結果 | [results/](results/) |

## テストと再現

```powershell
# Python 仮想環境（例）
python -m venv .venv
.\.venv\Scripts\python.exe -m pip install -r clients\requirements.txt

# 1) 暗号プリミティブの単体テスト
.\.venv\Scripts\python.exe tests\test_crypto_vectors.py

# 2) 障害・認証・プライバシー復旧試験（実プロセス + ループバック、約 2.5 分）
.\.venv\Scripts\python.exe scripts\recovery_tests.py --out results\recovery_tests.json

# 3) ループバック音声レベル試験（合成 440Hz 音を既定出力へ再生）
.\.venv\Scripts\python.exe scripts\audio_test.py

# 4) 静止画面での adaptive 試験（約 15 秒）
.\.venv\Scripts\python.exe scripts\adaptive_quiet_test.py

# 5) ホストベンチマーク（全 9 本 + ベースライン 2 本、15 秒窓で約 5 分）
.\.venv\Scripts\python.exe scripts\benchmark.py --duration 15 --out-dir results\benchmark
```

`benchmark.py` の Mode C は、既定で隣接する Stage6 worktree の `weights` を参照します。別の場所にある場合は `--weights <stage6\weights>` を指定してください（Stage6 の重みは本ブランチには含めていません）。

## ホスト実測のハイライト

- 合成ターゲット（60 fps 指定）のベースライン: 平均 **60.00 fps**（2 回のベースライン平均）。
- 全 9 条件で平均 FPS は **59.58〜60.02 fps**（差分 −0.42〜+0.03、p99 差分 −0.24〜+0.73 ms）。この合成 GDI+ ターゲットでは有意な FPS 低下は観測されませんでした。**GPU 負荷の高い実ゲームでの影響は未検証**です。
- ループバック RTT 平均 **0.56〜1.06 ms**、時刻ずれ最大絶対値 **0.5〜1.5 ms**（各 16 サンプル）。
- 受信した全イベントは `EVENT_SCHEMA.json` 検証エラー **0 件**、プロトコルエラー **0 件**。
- 復旧・認証・プライバシー試験 **10 / 10 合格**（誤ペアリング拒否、改ざん検知、再接続、未 ACK リプレイ＋重複排除、一時停止、通信量上限、同意なし取得ゼロ、機密ウィンドウ拒否、対象再起動復帰、ワイルドカード／公開アドレス bind 拒否）。
- 音声は WASAPI ループバックでレベルイベント 4 件（開始・要約 2・終了）を受信。音声ファイル等の生メディアは保存されませんでした。
- Stage6 ONNX: fp32 の HUD CNN は 1.1 ms/回で動作。一方、既存の動的 INT8 エクスポートは `ConvInteger` 未実装のためホストの ONNX Runtime 1.23.2 CPU EP では実行不能、音声蒸留モデルは外部データファイル欠落でロード不能でした（詳細は [docs/MODEL_COMPARISON.md](docs/MODEL_COMPARISON.md)）。

## セキュリティ・プライバシーの要点

- 画面取得は「対象選択 + チェックによる明示同意 + 開始ボタン」の 3 操作後、かつ **認証済みピア接続中** のみ。同意は保存しません。音声はさらに別チェックが必要です。
- 生の映像・音声はディスクに保存しません。保留イベント（最大 64 件・60 秒）と画像はメモリのみ。受信側も既定で画像を破棄します。
- 認証: 256-bit 使い捨てペアリング秘密 → ECDH P-256 → HKDF-SHA256 → HMAC-SHA256 相互証明 → AES-256-GCM（方向別カウンタ）。招待は 1 回限り・3 分（ヘッドレスは 300 秒）。再開トークンは PC 側では Windows DPAPI (CurrentUser) で暗号化保存。
- 待受は明示的な loopback / プライベート IP のみ（`0.0.0.0`・公開 IP は拒否）。接続元も loopback / プライベート / リンクローカルのみ許可。UPnP・NAT 越え・外部公開なし。
- パスワード管理・認証・金融・DRM ストリーミング等のブロックリスト、タイトルキーワード、OS の Display Affinity、黒画面検出で保護コンテンツを除外。ただしブロックリストは完全ではありません（[docs/SECURITY_PRIVACY.md](docs/SECURITY_PRIVACY.md) の限界を参照）。
- OS の保護機能やゲームの不正対策を回避する実装はありません。取得できない画面は黒画面／失敗として扱い、イベントを出しません。

## 既知の制約

- **Android 実機接続・Android アプリへの組み込みは未実施**（受信側は Python 模擬クライアントのみ）。
- 合成ターゲットでの結果であり、商用ゲーム・GPU 負荷の高いゲーム・長時間運用・スマホの発熱/電池は未検証。
- 画面取得は `PrintWindow`（クライアント領域優先）とウィンドウ DC の `BitBlt` のみ。排他フルスクリーンや取得拒否する GPU サーフェスでは黒画面になることがあります。`Windows.Graphics.Capture` への拡張は将来課題。
- OCR は Windows 標準 OCR。日本語エンジンは英語 HUD を誤読することがあります（設定で `en` 優先に変更可能）。OCR テキストは機密を含み得るため、送信後は端末側でも慎重に扱ってください。
- モード C の ONNX HUD CNN は Stage6 の合成ミニゲーム学習モデルで、対象タイトルでの精度は未校正です。出力は `state: "uncertain"` としています。
- 動的 INT8 の Stage6 ONNX は本ホストの ONNX Runtime で動きません（fp32 を使用）。音声 CRNN は log-mel 前処理と精度検証が別途必要なため未統合です。

## ライセンス・出典

- 本試作のコードはリポジトリの既存方針に従います。詳細はリポジトリ直下の `RIGHTS_AND_DISTRIBUTION.md` を参照してください。
- `protocol/EVENT_SCHEMA.json` は Stage6 研究ブランチのファイルを変更せずコピーしたものです（SHA-256 は [protocol/PROVENANCE.md](protocol/PROVENANCE.md)）。
- Stage6 の重み（HUD CNN 等）は研究用・一部は非商用限定のため本ブランチに含めていません。実行時にローカルの Stage6 worktree を参照します。
- 使用 OSS: NAudio（MIT）、Microsoft.ML.OnnxRuntime（MIT）、Python `cryptography`（Apache-2.0 / BSD）、`jsonschema`（MIT）、.NET 10 / Windows SDK 投影。
