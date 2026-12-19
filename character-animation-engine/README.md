# Engawa キャラクター表現エンジン (`feature/character-animation-engine`)

Stage 1 (`ea30874`) の顔同一性、Stage 2 (`0e66a13`) の単体HTML素材27種・53動作登録簿、Stage 3 (`c68478f`) の原画質感維持方針を統合し、CPUのみでリアルタイム動作するキャラクター表現エンジンを実装したディレクトリです。既存のAndroidアプリ本体（`engawa/`）は変更していません。

## 成果物

1. **リアルタイムHTMLプレビュー & 36秒共同鑑賞デモ**
   - [Engawa-Animation-Engine.html](Engawa-Animation-Engine.html)（オフライン単体動作、`build.py` で生成）
   - 8チャンネル独立制御（表情・瞬き・口パク・視線・眉・耳・髪・身体）と27表情・53動作（54定義）をリアルタイム操作可能。
   - 「▶ 36秒 共同鑑賞デモ」で7場面の連続動作を再生可能。
2. **確認用動画（36秒GIF）**
   - [demo_coviewing_36s.gif](demo_coviewing_36s.gif)（CPU・Pillow/NumPyで生成、360フレーム / 36.0秒 @ 10fps）
3. **Android Canvas移植可能な描画実装 & 53動作ブリッジ**
   - [android/CharacterRigState.java](android/CharacterRigState.java): 8チャンネル独立スプリング状態と27表情スタイル
   - [android/Action53Bridge.java](android/Action53Bridge.java): 既存53動作（54定義）をすべて維持。正面安全動作は連続リグへ、遮蔽・横顔・画面端ポーズ（`tea`, `read`, `walk`, `hide_peek`, `lifted` 等）は `PASSTHROUGH_ORIGINAL` として原画維持を通知。
   - [android/CanvasAdapter.java](android/CanvasAdapter.java) / [android/EngawaCharacterRenderer.java](android/EngawaCharacterRenderer.java): `android.graphics.Canvas` 互換の描画実装
   - [android/EngineTest.java](android/EngineTest.java): JDK 17 単体テスト

## 再現コマンド

```bash
# 1. 単体HTMLプレビューの再ビルド
python character-animation-engine/build.py

# 2. 36秒共同鑑賞デモGIFの再生成
python character-animation-engine/render_demo_gif.py

# 3. Android移植Java層のコンパイルとテスト
javac -d character-animation-engine/android/.build character-animation-engine/android/*.java
java -cp character-animation-engine/android/.build dev.engawa.anim.EngineTest
```

東北イタコ © 株式会社SSS LLC。非公式・非商用の研究実装であり、リポジトリの [ASSET_LICENSE.md](../ASSET_LICENSE.md) の利用条件を維持しています。
