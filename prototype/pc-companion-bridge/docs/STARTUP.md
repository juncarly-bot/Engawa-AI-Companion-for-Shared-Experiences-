# 起動手順・運用手順

## 1. 必要な環境

| 用途 | 要件 |
|---|---|
| Windows 側試作 | Windows 10 19041 以降 / Windows 11、.NET 10 SDK（検証時 10.0.400）、x64 |
| OCR | Windows 標準 OCR の言語パック（検証機は `en-US` と `ja`）。「設定 → 時刻と言語 → 言語」から追加可能 |
| 受信テストクライアント / 検証スクリプト | Python 3.10 以降（検証時 3.15.2）、`clients/requirements.txt`（`cryptography`, `jsonschema`） |
| モード C の ONNX | ローカルの Stage6 worktree にある `weights/s6_game_hud_cnn.onnx`（リポジトリには含めません） |
| ネットワーク | ローカルネットワークのみ。初回ビルドの NuGet 復元以外にインターネット接続は不要。有料 API なし |

検証環境: Ryzen 5 8645HS（6C/12T）、Radeon 760M、RAM 16GB 搭載（Windows 認識 13.81GB）、Windows 11 Home（10.0.26300）、.NET SDK 10.0.400 / ランタイム 10.0.11、Python 3.15.2、cryptography 51.0.1、jsonschema 4.26.0。

## 2. ビルド

PowerShell の実行ポリシーでスクリプトが拒否される場合があるため、`-ExecutionPolicy Bypass -File` を付けて実行します。

```powershell
cd prototype\pc-companion-bridge
.\scripts\build.cmd
# または: powershell -NoProfile -ExecutionPolicy Bypass -File .\scripts\build.ps1
```

ビルドされるもの:

- `src\Engawa.PcBridge\bin\Release\net10.0-windows10.0.19041.0\Engawa.PcBridge.exe`（UI / ヘッドレス）
- `src\Engawa.TargetGame\bin\Release\net10.0-windows\Engawa.TargetGame.exe`（合成ターゲット）
- `src\Engawa.GpuSampler\bin\Release\net10.0-windows\Engawa.GpuSampler.exe`（PDH GPU サンプラ）
- `src\Engawa.Stage6Probe\bin\Release\net10.0-windows\Engawa.Stage6Probe.exe`（Stage6 ONNX 検証）

`bin/` `obj/` はコミットしません。配布用に単体 exe が必要な場合は `dotnet publish -c Release -r win-x64 --self-contained true` を利用できます（本報告の検証は framework-dependent ビルドで実施）。

## 3. UI での使い方

```powershell
.\scripts\run_ui.cmd
# または: powershell -NoProfile -ExecutionPolicy Bypass -File .\scripts\run_ui.ps1
```

起動直後は「同意待ち（取得停止中）」で、接続待機も取得も自動では始まりません。

### 3.1 対象ウィンドウを選ぶ

- 「1. 対象ウィンドウ」の「更新」で可視トップレベルウィンドウ一覧を取得し、対象を選びます。
- 除外対象（パスワード管理・認証・金融・DRM 配信サービス等）は `[除外]` と表示され、選択しても開始できません。理由は「選択不可: …」に表示されます。
- 対象を切り替えるには、観察中は一度停止します。

### 3.2 明示同意して観察を開始する

1. 「画面の観察を許可する」をチェック。
2. 再生音声のレベルも観測する場合だけ「再生音声のレベル観測も許可する」をチェック（音声は保存・送信されません）。
3. 「同意して観察を開始」を押す。

この時点ではまだピア未接続なら「待機中（取得停止中）」で、画面は取得されません。同意は設定に保存されず、停止またはアプリ終了で無効になります。一時停止ボタンはユーザー操作の一時停止／再開です。

### 3.3 認識設定（任意）

- 方式: A（既定・軽量イベント）、B（圧縮画像）、C（OCR + ONNX 構造化）。
- 観察頻度: adaptive（既定）、0.5 / 1 / 2 / 5 fps。
- OCR 有効/無効（モード B では常に PC 側 OCR なし）。
- ONNX モデルフォルダ: モード C で `s6_game_hud_cnn.onnx`（fp32）があるフォルダを「参照…」で指定。空でも OCR のみで動作します。
- 「設定を反映」で即時反映・設定保存（`%LOCALAPPDATA%\EngawaPcBridge\config.json`）。観察中に反映すると新しいセッションとして再開します。

モード C で Stage6 のウェイトを使う例:

```text
C:\Users\<user>\...\Engawa-research-stage6\research\real-world-cognition-lab\stage6\weights
```

> 動的 INT8 の `s6_game_hud_cnn_int8.onnx` は本ホストの ONNX Runtime で `ConvInteger` 未実装のため使えません。fp32 を指定してください（自動検出も fp32 優先）。

### 3.4 接続待機とペアリング

1. 「4. 接続とペアリング」で待受アドレスを選びます。
   - 同じ PC 上のテスト: `Loopback (this PC only)`（127.0.0.1）
   - Android 実機を LAN 接続する場合: プライベート LAN の IPv4 を選択（例: `Wi-Fi (192.168.x.x)`）。`0.0.0.0` や公開 IP は選べません。
2. ポート（既定 47653）を確認し「接続待機を開始」。ステータスに待機アドレスが表示されます。
3. 「ペアリング招待を発行（3分有効）」を押すと、下のテキストボックスに招待 JSON が表示されます。「招待 JSON をコピー」でクリップボードへ。
4. 受信クライアントに招待 JSON を渡して `pair` を実行します（次節）。
5. 接続に成功すると「接続中: <クライアント名>」になり、対象が有効なら観察が始まります。RTT・時刻差・送信量・CPU/RAM・フレーム数・イベント数が 500ms ごとに更新されます。
6. 「接続を切断」はピア接続だけを切ります（同意は保持。再接続で観察再開）。「全ペアリングを削除」は保存済み端末をすべて無効化し、接続中も切断します。

- 招待 JSON には 256-bit の秘密が含まれます。ログ・チャット・スクリーンショットに残さないでください。ペアリング成功で即無効になります。
- 待機を停止すると招待も破棄されます。

### 3.5 UI のその他の操作

- イベントログ: 直近の状態遷移・接続・エラーを表示。既定ではメモリのみで、ファイル保存は「ログを保存…」を押したときだけ。
- 終了（×）: 同意を取り消し、観察・音声・待受を停止してから終了します。

## 4. 独立受信テストクライアント

Python 仮想環境の用意:

```powershell
python -m venv .venv
.\.venv\Scripts\python.exe -m pip install -r clients\requirements.txt
```

### 4.1 ペアリングして受信

```powershell
.\.venv\Scripts\python.exe clients\receiver_client.py pair `
  --invite C:\path\to\invite.json `
  --state C:\path\to\client_state.json `
  --out C:\path\to\events.jsonl `
  --duration 20 `
  --summary C:\path\to\receiver_summary.json `
  --schema protocol\EVENT_SCHEMA.json
```

- `--state` に `client_id`, 再開トークン, host, port を保存します（**秘密情報**。リポジトリに置かない）。
- `--out` は受信した一意イベントの JSONL（任意）。`--summary` は集計 JSON。
- 画像は既定で破棄します。保存したい場合だけ `--save-media <dir>` を付けます（モード B の検証用）。
- イベントごとに ACK を返し、既定 1 秒ごとに `ping` を送って RTT・時刻差を計測します。
- サーバが先に終了した場合もサマリを出力して終了します。

### 4.2 再開トークンで再接続

```powershell
.\.venv\Scripts\python.exe clients\receiver_client.py reconnect `
  --state C:\path\to\client_state.json --out events2.jsonl --duration 20
```

### 4.3 自己テスト

```powershell
.\.venv\Scripts\python.exe clients\receiver_client.py vector
.\.venv\Scripts\python.exe tests\test_crypto_vectors.py
```

## 5. ヘッドレス実行（検証・ベンチマーク用）

UI を使わずに同じエンジンを動かします。明示同意フラグがない限り取得しません。

```powershell
$exe = "src\Engawa.PcBridge\bin\Release\net10.0-windows10.0.19041.0\Engawa.PcBridge.exe"

# 1) 対象ゲームを起動（合成ターゲットの例）
Start-Process "src\Engawa.TargetGame\bin\Release\net10.0-windows\Engawa.TargetGame.exe" -ArgumentList "--duration","60"

# 2) ブリッジを起動（招待 JSON を一時ファイルへ、20 秒後に終了）
& $exe headless --listen 127.0.0.1 --port 47653 --target "Engawa Target Game" `
  --mode A --fps adaptive --consent-screen --duration 20 --connect-timeout 30 `
  --invite-out "$env:TEMP\engawa-invite.json" --summary-out "$env:TEMP\engawa-summary.json" `
  --log-out "$env:TEMP\engawa-bridge.log" --state-dir "$env:TEMP\engawa-state"

# 3) 別ターミナルで受信（invite が作られてから）
.\.venv\Scripts\python.exe clients\receiver_client.py pair `
  --invite "$env:TEMP\engawa-invite.json" --state "$env:TEMP\engawa-client-state.json" `
  --out "$env:TEMP\engawa-events.jsonl" --duration 20 --summary "$env:TEMP\engawa-receiver.json"
```

- 招待ファイルは終了時に削除されます。
- 同意なしで起動した場合（`--consent-screen` なし）は `awaiting_consent` のまま取得しません。
- 主な引数（`Engawa.PcBridge.exe help` でも表示）:

| 引数 | 説明 |
|---|---|
| `--listen <ip>` | bind アドレス。loopback / プライベート / リンクローカルのみ許可 |
| `--port <n>` | ポート（0 で空きポート自動割当、`invite.json` に実ポートが入る） |
| `--target <部分文字列>` | 対象ウィンドウタイトル（大文字小文字無視の部分一致） |
| `--target-process <名前>` | 追加のプロセス名フィルタ |
| `--mode A\|B\|C` | 方式 |
| `--fps 0.5\|1\|2\|5\|adaptive` | 観察頻度 |
| `--consent-screen` / `--consent-audio` | 明示同意。音声は画面同意も必要 |
| `--duration <秒>` | 初回認証後の実行時間（0 で無期限） |
| `--connect-timeout <秒>` | 初回認証待ちの上限 |
| `--invite-out <path>` / `--summary-out <path>` / `--log-out <path>` | 招待・集計・ログ出力 |
| `--state-dir <dir>` | ペアリング済み端末レジストリ等の保存先 |
| `--model-dir <dir>` / `--model-file <name>` | モード C の ONNX モデル |
| `--ocr true\|false` | モード A/C の OCR 有効/無効 |
| `--max-bytes-per-minute <n>` | 通信量上限（バイト/分） |
| `--max-capture-width <px>` / `--max-media-frame-bytes <n>` | キャプチャ幅・画像上限 |
| `--media-min-interval-ms <ms>` / `--ocr-min-interval-ms <ms>` | 画像送信間隔・OCR 最小間隔 |
| `--pending-capacity <n>` / `--pending-ttl-ms <ms>` / `--server-ping-interval-ms <ms>` | リプレイ・ping 設定 |
| `--adaptive-burst-ms <ms>` / `--adaptive-active-ms <ms>` | adaptive の滞在時間 |

- `Engawa.PcBridge.exe windows --out windows.json` で観察可能ウィンドウ一覧と OCR 言語を確認できます。
- `Engawa.PcBridge.exe ui --state-dir <dir> --config <path> --screenshot <png>` は UI 自己テスト用（スクリーンショットを保存して終了、`docs/images/ui-startup.png` の生成に使用）。

## 6. テスト・検証の再実行

```powershell
.\.venv\Scripts\python.exe tests\test_crypto_vectors.py
.\.venv\Scripts\python.exe scripts\recovery_tests.py --out results\recovery_tests.json
.\.venv\Scripts\python.exe scripts\audio_test.py
.\.venv\Scripts\python.exe scripts\adaptive_quiet_test.py
.\.venv\Scripts\python.exe scripts\benchmark.py --duration 15 --out-dir results\benchmark
```

- 復旧試験とベンチマークは実プロセスを起動し、デスクトップ上に「Engawa Target Game」ウィンドウを表示します。実行中は他の検証スクリプトを同時実行しないでください。
- テスト用の一時ファイルは `%TEMP%\engawa-pc-bridge-*` に作られます。
- ベンチマークの Mode C は Stage6 ウェイトを自動探索します。見つからない場合は `--weights <dir>` を指定してください。

## 7. 生成されるファイルと保存場所

| パス | 内容 |
|---|---|
| `%LOCALAPPDATA%\EngawaPcBridge\config.json` | UI 設定（同意フラグは含まない） |
| `%LOCALAPPDATA%\EngawaPcBridge\paired_clients.json` | ペアリング済み端末。再開トークンは DPAPI (CurrentUser) で暗号化。平文トークン・招待秘密は保存しない |
| ヘッドレス `--state-dir` | 上記レジストリの保存先（検証では一時ディレクトリ） |
| ヘッドレス `--invite-out` | 招待 JSON（秘密を含む。終了時に削除） |
| 受信側 `--state` | クライアントの再開トークン（秘密情報） |
| 受信側 `--out` / `--save-media` | イベント JSONL / JPEG（明示指定時のみ） |

ペアリングを全て忘れたい場合は UI の「全ペアリングを削除」を押すか、UI 終了後に `%LOCALAPPDATA%\EngawaPcBridge\paired_clients.json` を削除してください。

## 8. Android 実機で LAN 接続する場合の手順（未検証・手順のみ）

1. PC と Android を同じプライベート Wi-Fi / テザリング LAN に接続（AP アイソレーションが無効なこと）。
2. Windows ファイアウォールで `Engawa.PcBridge.exe` を **プライベートネットワークのみ** 許可するか、`New-NetFirewallRule` で TCP 47653 を Private プロファイルに限定して許可します（自動では追加しません）。
3. UI で LAN 側 IP を選んで待機し、招待 JSON を発行。
4. Android 側の移植受信モジュール（[ANDROID_PORTING.md](ANDROID_PORTING.md)）に招待を渡します。
5. **本環境には Android SDK / adb / 実機がないため、この LAN 接続と Android アプリの動作は未検証です。**

## 9. トラブルシュート

| 症状 | 確認 |
|---|---|
| `build.ps1 を読み込めない`（実行ポリシー） | `powershell -NoProfile -ExecutionPolicy Bypass -File .\scripts\build.ps1` |
| 招待ファイルが見つからない | ヘッドレス起動ログ（`--log-out`）を確認。bind 拒否・引数不足は終了コード 1〜2 |
| `auth_failed` | 招待の期限切れ・使用済み・秘密の破損。招待を再発行。5 回失敗で招待無効・IP ロック |
| 接続待ちのまま | 対象ウィンドウが存在するか、`--consent-screen` と同意操作があるか、ログの `state:` 行を確認 |
| `waiting_for_peer` のまま | 受信クライアントが接続できていない。bind アドレス・ポート・ファイアウォールを確認 |
| 画面が真っ黒／イベントが出ない | 排他フルスクリーンや保護サーフェスは `PrintWindow` で取得できません。ボーダーレス／ウィンドウモードを試す。ログに `captured surface is black` が出ます |
| 対象が `blocked` | タイトルにブロックキーワードが含まれています。除外対象は観察できません |
| OCR が空になる | `Engawa.PcBridge.exe windows` で OCR 言語を確認。日本語 UI でも英語 HUD を読む場合は設定 `preferred_ocr_language` を `en` に（`config.json` 直接編集） |
| モード C で `ONNX model not configured/found` | モデルフォルダを指定。`s6_game_hud_cnn.onnx`（fp32）が必要 |
| モード C で `ConvInteger` エラー | 動的 INT8 版を指定しています。fp32 版を指定してください |
| 音声イベントが出ない | 既定再生デバイスがミュート／再生音が小さいと dBFS が閾値（-40dB）未満。`--consent-audio` または UI の音声同意が必要 |
| 再接続で `rate_limited` | 認証失敗が続いています。30 秒待つか、UI でペアリングを削除して再ペアリング |
| テストの一時ファイル削除で PermissionError | 直前に終了したプロセスや OneDrive のロック。少し待って再実行（ベンチマークは自動リトライします） |
