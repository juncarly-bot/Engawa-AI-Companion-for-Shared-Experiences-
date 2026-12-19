# Engawa 表情の静止画校正

対象は身体性研究 d186021。アプリ側は変更していない。[全27表情](catalog.png) ／ [優先8表情の比較](compare.png) ／ [単体の静止画校正ページ](Engawa-proof.html)。比較は各組の左が元、右が試作。HTMLはダウンロードしてブラウザで開き、表情、口、閉眼、効果、注目方向を選び「静止画を作成」を押す。連続再生機能はない。

**確認できたこと**　同一キャンバスのまま顎を含む土台を固定し、口形だけを変えられる。8表情×閉眼指定2通り×口指定3通りで、口以外の変更と顔外の変化を0にした。静止画での画素検査で、表情の自然さ、実時間のちらつき、全ポーズへの適合、人手承認は未確認。閉眼表情を閉じるなど重複条件も含む。

**未完了**　作品固有の新しい動画・GIF、実キャラクターの連続動作、Android実機、完全な描き分けは未実施。優先外の19表情と個別ポーズは現行絵を維持する。前髪の外側の輪郭と眉の再現は追加校正が必要。実装判断は [監査](AUDIT.md) と [Android移植・性能・失敗分析](ANDROID.md) を参照。

## 再現
同じブランチのリポジトリ内でこのディレクトリに移動。Python 3.12、Pillow、NumPy、SciPy、Playwright、Chromium、Noto CJKが必要。動作台帳は ../embodied-intelligence-lab/ANIMATION_CATALOG.json、画像の入力は ../../engawa/app/src/main/assets/engawa/。

```sh
sha256sum -c SHA256SUMS.txt
python3 audit.py
python3 classify.py
python3 check.py
python3 bundle.py
```

check.py は localhost にリポジトリを一時配信し、GPU無効のChromiumで校正画面を描画する。PNGは同じ表示倍率のキャンバスを記録したもの。時間・フォント差で再実行後のハッシュは変わり得る。Engawa-proof.html は proof.html に compose.js と使用分のWebP・利用条件を埋め込んだ研究用ページ。画像権利は株式会社 SSS LLC。非公式・非商用・無料の二次創作。コードと素材の権利は別。[元の条件](../../ASSET_LICENSE.md)と[公式ガイドライン](https://zunko.jp/guideline.html)を参照。追加の第三者素材はない。
