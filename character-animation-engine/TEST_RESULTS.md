# テスト・検証結果 (`feature/character-animation-engine`)

## 1. 単体HTMLビルド検証 (`build.py`)
```text
$ python character-animation-engine/build.py
Built Engawa-Animation-Engine.html: 27 embedded WebP assets, 1,538,947 bytes
```

## 2. 36秒共同鑑賞デモGIF生成 (`render_demo_gif.py`)
```text
$ python character-animation-engine/render_demo_gif.py
Saved demo_coviewing_36s.gif: 360 frames (36.0s @ 10fps), 7,951,682 bytes
```
- **注記**: `demo_coviewing_36s.gif` は、実時間HTMLエンジン（HTML5 Canvas / `Path2D`）の画面録画ではなく、同一のStage 2 WebP素材（`idle` 土台＋`curious` 虹彩）・同一の7場面36秒タイムライン・8チャンネルパラメータを用いて **別途Python（Pillow）で近似生成したもの** です。

## 3. Android移植候補 Java層コンパイル & 単体テスト (`EngineTest.java`)
```text
$ javac -d character-animation-engine/android/.build character-animation-engine/android/*.java
$ java -cp character-animation-engine/android/.build dev.engawa.anim.EngineTest
PASS: 27 styles, 54 action defs (53 IDs), 8 independent channels, 36s render (5040 draw ops)
```
- 確認項目:
  - 27表情スタイルの存在と連続補間
  - 既存53動作ID（54定義）の完全マッピング（`RIG_CONTINUOUS` / `PASSTHROUGH_ORIGINAL` 分岐）
  - 感情状態（`pout`）を維持したままの口パク・瞬き・視線・眉・耳・首振り・身体傾きの独立動作
  - 36秒連続描画（360ステップ・5,040描画命令）の完走
