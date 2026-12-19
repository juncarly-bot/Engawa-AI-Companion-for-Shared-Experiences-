# 再現手順 (Phase 2)

## 0. 前提環境

本フェーズの計測・検証を行った環境:

| 項目 | バージョン / パス（Windows 11） |
| --- | --- |
| JDK | OpenJDK 17.0.20.1 LTS |
| Android SDK | `C:\Users\junca\AppData\Local\Android\Sdk`（`ANDROID_HOME`） |
| Gradle | リポジトリ同梱 `engawa/gradlew.bat`（`--offline` で実行、依存はキャッシュ済み） |
| ブラウザ | Microsoft Edge 159 (`C:\Program Files (x86)\Microsoft\Edge\Application\msedge.exe`, Edg/159.0.4402.55) |
| Node.js | 26.13.0（グローバル `fetch` / `WebSocket` を使用。npm パッケージなし） |
| Python | 3.15（Pillow 13.0, NumPy 2.5.5, `imageio-ffmpeg` 0.8.2 同梱 ffmpeg 9.0.2） |
| フォント | Windows 同梱 `NotoSansJP-VF.ttf` / `meiryo.ttc` / `YuGothM.ttc` 等（コンタクトシート用） |

- 外部ネットワーク・API キー・GPU・Android エミュレータ・実機は不要（というより本フェーズでは未使用）。
- パスはリポジトリルートを作業ディレクトリにしている。PowerShell の例で示す。

## 1. 単体 HTML とデモランナーのビルド

```powershell
cd character-animation-engine
python build.py                 # Engawa-Animation-Engine.html を生成（27 WebP + engine.js）
python build_demo_runner.py     # demos/phase2/runner.html を生成（27 WebP + engine.js + legacy/engine_v1.js）
```

- 入力: `research/character-visual-consistency-lab/stage2/Engawa-Stage2.html`（27 WebP の data URL）と `engine.js`, `template.html`, `demo_runner_template.html`, `legacy/engine_v1.js`。
- 出力は UTF-8。既存の HTML を上書きする。

## 2. JS 回帰テストと UI スモーク

```powershell
cd character-animation-engine
node tests/engine_v2.test.mjs
node tests/ui_smoke.mjs
```

- 期待結果: `engine_v2.test.mjs` は 12 passed / 0 failed。`ui_smoke.mjs` は `"exceptions": 0`、`chips` 4 件、`routineOptions` 10 件。
- `ui_smoke.mjs` は先に §1 の `build.py` を実行して `Engawa-Animation-Engine.html` を最新化しておくこと。ヘッドレス Edge を一時プロファイルで起動し、終了時にプロファイルを削除する。

## 3. 性能・メモリ計測

### 3.1 JVM 仮想時間ハーネス（PowerShell）

```powershell
$out = "$env:TEMP\anim_perf_classes"
New-Item -ItemType Directory -Force -Path $out | Out-Null
$srcs = @(); Get-ChildItem engawa\app\src\main\java\dev\engawa\anim\*.java | ForEach-Object { $srcs += $_.FullName }
$srcs += (Resolve-Path character-animation-engine\perf\CharacterAnimationPerf.java).Path
javac -encoding UTF-8 -d $out @srcs
java -Duser.language=en -cp $out dev.engawa.anim.perf.CharacterAnimationPerf character-animation-engine\measurements\java_perf.json
```

- 約 1〜2 分（2 時間相当 × 60fps = 432,000 フレーム他）。`measurements/java_perf.json` を上書きする。数値はマシン負荷で変動する。
- OpenJDK 17 で動作（`Thread.currentThread().getId()` / `getThreadAllocatedBytes` を使用）。

### 3.2 ヘッドレス Edge 実行性能・メモリ（`character-animation-engine` で実行）

```powershell
cd character-animation-engine
node tools/bench_runtime.mjs   # 約45秒。measurements/edge_perf.json を上書き
node tools/bench_memory.mjs    # 数秒。measurements/edge_memory.json を上書き
```

- `demos/phase2/runner.html` が必要（§1 または §4 の前に生成済みであること）。
- Edge のパスが異なる場合は `tools/cdp_client.mjs` の `EDGE_CANDIDATES` を編集する。
- ポートは `bench_runtime.mjs` が 19800 台、`capture_demos.mjs` が 19500 台、`ui_smoke.mjs` が 19700 台、`bench_memory.mjs` が 19910 台をプロセス ID から選ぶ。衝突時は再実行。

## 4. 4 本のデモ生成（実エンジン描画 → MP4/GIF/比較）

```powershell
cd character-animation-engine
python build_demo_runner.py
node tools/capture_demos.mjs
```

- 4 シナリオ × 2 エンジン（v2 24fps / legacy 12fps）をヘッドレス Edge でキャプチャし、`tools/encode_demos.py` を呼んで `demos/phase2/` に MP4/GIF/PNG/JSON を生成する。全体で約 2〜4 分。
- 個別実行: `node tools/capture_demos.mjs --only game_coplay`
- エンコードを分ける: `node tools/capture_demos.mjs --no-encode --keep-frames` → 表示された一時フォルダを `python tools/encode_demos.py <frames_root> demos/phase2 24 12`。一時フォルダは手動削除。
- 一時フレーム（数 GB になる場合あり）は `--keep-frames` を付けない限り終了時に自動削除される。
- 生成物の一覧は `demos/phase2/demo_assets_manifest.json` と `capture_manifest.json`。既存ファイルは上書きされる。

## 5. Android ビルド・テスト・lint・APK サイズ

```powershell
cd engawa
$env:ANDROID_HOME = "C:\Users\junca\AppData\Local\Android\Sdk"
.\gradlew.bat --offline :app:testDebugUnitTest :app:lintDebug :app:assembleDebug --console=plain
```

- 所要時間: 約 3 分（初回はコンパイルでやや長い）。結果:
  - Unit test: `engawa/app/build/test-results/testDebugUnitTest/TEST-*.xml` → 124 クラス / 664 テスト / 失敗 0 / エラー 0 / スキップ 0（既存 623 + 新規 41）。
  - Lint: `engawa/app/build/reports/lint-results-debug.txt` → `0 errors, 40 warnings`。
  - APK: `engawa/app/build/outputs/apk/debug/app-debug.apk`。
- テスト XML から集計する例:

```powershell
@'
import glob, os, xml.etree.ElementTree as ET
base = r"engawa\app\build\test-results\testDebugUnitTest"
tot = fail = err = skip = 0
for f in glob.glob(os.path.join(base, "TEST-*.xml")):
    r = ET.parse(f).getroot()
    tot += int(r.attrib.get("tests", 0)); fail += int(r.attrib.get("failures", 0))
    err += int(r.attrib.get("errors", 0)); skip += int(r.attrib.get("skipped", 0))
print(tot, fail, err, skip)
'@ | python -
```

- 新規 41 テストのみ実行:

```powershell
.\gradlew.bat --offline :app:testDebugUnitTest --tests "dev.engawa.anim.*" --tests "dev.muse.plus.CharacterAnimationPhase14AdapterTest" --console=plain
```

### 5.1 スタンドアロン `EngineTest`（移設後の Java ソースで実行）

```powershell
$out = "$env:TEMP\anim_engtest"
New-Item -ItemType Directory -Force -Path $out | Out-Null
$srcs = @(); Get-ChildItem engawa\app\src\main\java\dev\engawa\anim\*.java | ForEach-Object { $srcs += $_.FullName }
$srcs += (Resolve-Path character-animation-engine\android\EngineTest.java).Path
javac -encoding UTF-8 -d $out @srcs
java -Dfile.encoding=UTF-8 -cp $out dev.engawa.anim.EngineTest
# 期待: PASS: 27 styles, 54 action defs (53 IDs), 8 independent channels, 36s render (5396 draw ops)
```

## 6. 成果物の検算

```powershell
@'
import pathlib, re, subprocess, imageio_ffmpeg
from PIL import Image
d = pathlib.Path("character-animation-engine/demos/phase2")
exe = imageio_ffmpeg.get_ffmpeg_exe()
for name in sorted(p.name for p in d.glob("*.mp4")):
    r = subprocess.run([exe, "-hide_banner", "-i", str(d / name)], capture_output=True, text=True, encoding="utf-8", errors="replace")
    txt = (r.stderr or "") + (r.stdout or "")
    dur = re.search(r"Duration: ([0-9:.]+)", txt); vid = re.search(r"Video: ([^\n]+)", txt)
    print(f"{name:32s} dur={dur.group(1) if dur else '?'} {vid.group(1)[:60] if vid else '?'}")
for name in sorted(p.name for p in d.glob("*_transparent.png")):
    im = Image.open(d / name)
    print(name, im.mode, im.size, "alpha", im.getchannel("A").getextrema())
'@ | python -
Get-FileHash engawa\app\build\outputs\apk\debug\app-debug.apk -Algorithm SHA256
(Get-Item engawa\app\build\outputs\apk\debug\app-debug.apk).Length
```

- 期待される MP4 時間: v2 37.96 / 39.96 / 37.96 / 33.96 秒、legacy 37.92 / 39.92 / 37.92 / 33.92 秒、compare 38 / 40 / 38 / 34 秒。透過 PNG は RGBA 640×640、アルファ 0〜255。
- 本フェーズ計測時の APK: 108,936,069 bytes、SHA-256 `c788a530af4cea3df1df2febdc633548fe8ee4f82c7a97b94bf2e988b9d582c5`（ビルド環境が同じでも再現時に変わり得る）。

## 7. 生成物・一時物

- 再来実行で上書きされる: `Engawa-Animation-Engine.html`, `demos/phase2/runner.html` と各デモ生成物, `measurements/*.json`。
- 一時フォルダ: `%TEMP%\engawa-anim-edge-*`（通常は終了時削除）、`%TEMP%\engawa-anim-frames-*`（`--keep-frames` 時のみ残る）。手動で削除してよい。
- トラブル時: Edge が起動しない場合は `EDGE_CANDIDATES` に実行ファイルの絶対パスを追加。`ffmpeg not found` は `pip show imageio-ffmpeg` を確認。Gradle で依存不足が出る場合はオンラインで一度同期する（本フェーズでは `--offline` のみ使用）。
