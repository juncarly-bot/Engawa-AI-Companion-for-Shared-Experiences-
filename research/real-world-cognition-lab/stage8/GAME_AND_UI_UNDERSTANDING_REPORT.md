# Stage 8 ゲーム・UI 理解レポート（GAME_AND_UI_UNDERSTANDING_REPORT）

- 実行: `gpu/s8_games.py`（Colab T4、OCRはTesseract、特徴量はMobileNetV3-small（CUDA）+ OpenCV、HGB8零ショット）。所要 944.9 秒。結果: `results/games/games_s8.json`, `game_proxy_frames.csv`（1,050行）, `game_ui_review_candidates.csv`（レビュー候補）。
- データ: Wikimedia Commons の公開ゲーム動画 **11タイトル・13動画**（Stage7の5タイトル + 新規 Xonotic, OpenArena, Tux Racer×2, Red Eclipse, Gigalomania, Anarch）。各動画の先頭最大90秒を 1fps・960×540 でデコード。`anarch` と `gigalomania` は Wikimedia が原本へ HTTP 429 を返したため **480p vp9 transcoded 版**を使用（他11本は原本・SHA256検証済み）。フレーム数合計 **1,050**（90秒未満の動画: minetest 41, stk 71, tuxracer_ingo 65, tuxracer_path 63）。
- **ラベルは OCR 数値トークン変化 proxy（自動生成・人手GTではない）**: 毎秒の Tesseract OCR（--psm 11、conf≥45、O/0・I/1・L/1補正）の数値トークン集合が前秒と異なれば陽性。OCR誤読・ちらつきも陽性になる限界がある（例: openarena 陽性率 .989, xonotic 1.0）。**人間のゲーム理解（状態変化・危険・目的・進行）のGTではない**。
- モデル: Stage8 S8-HGB8（200特徴、映画+合成オーバーレイのみで学習、**ゲームデータ未学習**）を film 校正閾値 0.38 のまま零ショット適用。比較は単純フレーム差分（global_mae, `diff`）。

## 1. 集計結果（全1,050フレームの遷移）
| 指標 | S8-HGB8 零ショット | フレーム差分ベースライン |
|---|---:|---:|
| AUROC | .5838 | **.7075** |
| Average Precision | .7167 | **.7958** |
| 普遍閾値 .38 での F1（P/R） | .1383（P .800 / R .0757） | — |
| 診断用 best-F1（proxyラベル上で調整・展開値ではない） | .6435 | **.7787** |
| 陽性率（OCR数値変化proxy） | .6543 | — |

- **映画+合成オーバーレイで学習した HGB8 はゲーム画面の OCR-numeric-change proxy にほとんど転移しない**（AUROC .584、閾値 .38 では recall .076）。**単純フレーム差分の方が AUROC/AP/best-F1 すべて上回る**（.708/.796/.779）。映画・合成UIドメインとゲームHUD（点滅する数値・弾薬・タイマー・高速カメラ運動）のドメインギャップが定量的に確認された。
- 診断 best-F1 は同一 proxy ラベル上で閾値・指標を選ぶため展開性能の推定ではない。普遍閾値 .38 の低 recall は、映画で校正した閾値がゲームの変化スコア分布と合わないことを示す（クラス別/ドメイン別校正が必要）。

## 2. 動画別（先頭90秒・各~90フレーム）
| key | タイトル | frames | proxy陽性率 | 数値トークンあり率 | HGB AUROC | HGB best-F1 | diff AUROC | diff best-F1 | OCR領域 (top/mid/bottom) |
|---|---|---:|---:|---:|---:|---:|---:|---:|---|
| hedgewars | Hedgewars | 90 | .382 | .233 | .5824 | .4819 | .5706 | .4935 | 7/7/11 |
| minetest | Minetest/Luanti | 41 | .125 | .122 | .7657 | .5714 | .6629 | .5714 | 9/1/6 |
| stk | SuperTuxKart | 71 | .814 | .704 | .5344 | .7071 | .6289 | .8113 | 99/40/8 |
| 0ad_alpha12 | 0 A.D. | 90 | .787 | .589 | .5195 | .6071 | .4887 | .8028 | 34/31/26 |
| tuxracer_ingo | Tux Racer | 65 | .531 | .339 | .3873 | .6739 | .5314 | .7021 | 21/9/2 |
| openarena | OpenArena | 90 | .989 | .911 | .1364 | .3364 | .6932 | .9944 | 93/27/150 |
| xonotic | Xonotic | 90 | 1.000 | .956 | — (単一クラス) | .9829 | — | 1.000 | 117/12/177 |
| supertux | SuperTux | 90 | .517 | .322 | .5268 | .3385 | .4479 | .6667 | 7/30/20 |
| tuxracer_path | Tux Racer | 63 | .774 | .508 | .4747 | .8235 | .4092 | .8624 | 29/11/6 |
| 0ad_test | 0 A.D. | 90 | .730 | .478 | .4141 | .5536 | .5026 | .5294 | 21/24/26 |
| redeclipse | Red Eclipse | 90 | .899 | .733 | .6125 | .7647 | .7528 | .9367 | 89/57/66 |
| anarch | Anarch (480p) | 90 | .494 | .378 | .4566 | .6612 | .7167 | .7652 | 4/13/28 |
| gigalomania | Gigalomania (480p) | 90 | .303 | .211 | .4492 | .3590 | .6595 | .0000 | 0/15/6 |

- openarena/xonotic はほぼ全フレーム陽性で AUROC が定義不能/不安定（頻繁な数値変化＋OCRノイズ）。supertux/0ad などでも HGB8 AUROC は .41–.53 と偶然水準以下。一方 diff は複数タイトルで .65–.75 と相対的に良好だが、gigalomania では全フレーム同点のため best-F1 0（一定の diff しか出ない）。
- **OCR 数値トークンの領域分布（全1,050フレーム中の出現数）**: top 530 / bottom 532 / middle 277。**上部（スコア・タイマー・HP・資源）と下部（字幕・操作・弾薬）に二峰性**、middle は相対的に少ない。ただしタイトル依存が大きい（STK/レース系は上部、OpenArena/Xonotic/Anarch は下部が多い）。**UI-OCR の領域優先は「上帯+下帯を常時、中央は条件付き」が妥当**で、固定1領域ではない。

## 3. 判定と限界
- ゲーム画面11タイトル・13動画の実映像を処理し、OCR数値変化proxyに対する零ショット転移を定量化: **HGB8はゲームHUD変化に転移せず（AUROC .584）、フレーム差分（.708）に劣る**。ドメイン適合（ゲーム画面での自己教師/弱教師学習、HUD検出・OCR ROI学習、状態変化テンプレート）が必須。
- **未達/未実施**: 勝敗・状態・危険・目的・進行の意味的理解（OCR数値proxyでは評価不能）。HUD/字幕/通知の人間ラベル、アクション価値・目標理解、画面遷移検出、game-internalログとの照合。Android端末でのOCR速度（Tesseractは重い）。
- **データ制約**: 先頭90秒のみ・1fps、`anarch`/`gigalomania` は480p transcoded（原本とフレーム分布が異なる）。OCR proxyの陽性率が.65と高く、ラベルの質が低い。全モデル/閾値は映画ドメイン由来のものをそのまま使用（ゲームでの再校正・再学習は未実施）。レビュー候補は `game_ui_review_candidates.csv` に分離出力したが人手確認は未実施。
