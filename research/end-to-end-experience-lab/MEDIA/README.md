# MEDIA — CC0 実メディア入力パック（架空作品・合成音）

このディレクトリの PNG / WAV / SRT / VTT は、Engawa End-to-End Experience Lab のために新規に生成した
**評価用の架空メディア**である。実在の作品・人物・アプリ・音声・映像・フォントファイルは含まない。

## ライセンス

- 生成された作品・画像・音声・字幕・マニフェストは **CC0-1.0**（`LICENSE_CC0.txt`、パブリックドメイン提供）とする。
- 画像は Windows 標準フォント（MS Gothic 等）でテキストを**ラスタライズ**したもので、フォントファイル自体は同梱しない。
- 音声はすべて数値合成した信号（正弦波・帯域ノイズ・インパルス・減衰ノイズ等）で、**人間の肉声・既存楽曲・第三者の音源ではない**。
- アニメの作中発話は「著者が用意したASR代理テキスト」であり、音声WAVに日本語の肉声は入っていない。

## 内容

| クリップ | 作品（架空） | ドメイン | 内容 |
| --- | --- | --- | --- |
| `game` | 星灯りの塔 — STAGE 3 | ゲーム | HUD/低HP、敗北複合表示（YOU LOSE + K.O. + GAME OVER）、反復DEFEATED、CRITICAL HIT!（HP危険ではない）、曖昧K.O.（BOTH DOWN）、逆転勝利(BOSS DEFEATED)、STAGE CLEAR、静的RESULTS反復。爆発音WAV。 |
| `anime` | 風待ちの図書館 第3話「風の栞」 | アニメ/動画 | 伏線（栞の仕掛け）、ミナがカイを助ける、鍵の会話、**意図的に誤った字幕**（海 vs 発話代理は金庫）、会話字幕に勝敗語「負けね」、突然の扉音WAV、ミナ再登場と回収、クレジット静的。 |
| `reading` | 静かなページ 第4章 | 読書 | 表紙、頁1/頁2、読書中の通知音WAVと割り込み表示、頁へ復帰、静的頁。字幕なし。 |
| `physics` | 物理 演習（運動量保存則） | 勉強 | 公式→例題→解答途中→利用者訂正→修正版→まとめ。字幕・発話代理つき。 |
| `language` | English Quiz | 外国語学習 | Q1 librarian/司書、Q2 read /red/、復習。発話代理の誤認識（リード）とシナリオでの認識失敗を想定。 |
| `misc` + extra | 雑談・待機・架空機密画面 | 雑談/プライバシー | 縁側・無操作、架空 VaultNote（パスワード管理を想定した文字列）、架空SMS OTP画面、IME変換候補画面。 |

## 再生成

```powershell
python MEDIA/generate_media.py
python SCENARIOS/generate_scenarios.py
```

- 依存: Python 3.10+、Pillow（PNG描画）。WAVは標準ライブラリで生成。日本語フォントはOS標準のMS Gothic等を探索し、無ければPIL既定フォントにフォールバック（その場合日本語は描画されないがテキスト代理はJSONに保持）。
- 生成は決定的（乱数seed固定）。`media_manifest.json` に各PNG/WAVのSHA-256、キーフレームの `ocr_text`/`lower`、字幕、ASR代理、音響イベント、著者オラクルラベルを記録する。
- `media_manifest.json` の `important_labels` と `SCENARIOS/scenarios.json` の `oracle` はメディア脚本から著者が作成した**オラクル**であり、製品実装の出力や閾値からコピーしていない。**人手GTではない**。
