# OSS / 既存アニメーション技術の比較と採否 (2026-12-20 時点)

本ブランチでは外部のアニメーションエンジンを **ダウンロード・導入・依存追加していない**。以下は公開されているライセンス文書と仕様の調査に基づく設計比較であり、法的助言ではない。ライセンス全文は各配布元で再確認すること。

## 1. 比較表

| 技術 | 種類 / 主な提供形態 | ライセンス（確認した表記） | Android / 本件素材との適合 | 採用判断 |
| --- | --- | --- | --- | --- |
| Live2D Cubism SDK | 2D パラメータリグ + メッシュ変形。SDK は Cubism Core を含む独自配布 | SDK は Live2D Proprietary Software License Agreement と Live2D Open Software License Agreement。コンテンツ公開時は SDK Release License (Publication License Agreement) が必要で、個人・小規模事業者はアプリ非該当を除き免除。Expandable Application は個別審査 | 既存 27 枚はパラメータ付き PSD/モデルではなく単一 WebP のため、そのままでは使えない。モデル制作・Core 同梱・公開ライセンス確認が別途必要 | **不採用**（設計参考のみ） |
| Spine Runtimes | 2D ボーン/スケルタルアニメーション。公式ランタイムは各種言語向け | Spine Runtimes License Agreement（配布元 4.2 ブランチで "Last updated April 5, 2025"）。利用者ごとに Spine Editor ライセンスが必要で、再配布時はライセンス表示義務 | ボーン付きアセットが必要。ランタイムサイズと編集環境の導入が研究テーマに対して過大 | **不採用**（ボーン/スプリング設計の参考のみ） |
| Rive Runtime | リアルタイム 2D ベクター/状態機械アニメーション | MIT License（`rive-app/rive-runtime` の LICENSE） | ライセンスは緩いが、Rive アセット制作者・ランタイムバイナリ・Rive エディタ由来の資産が別途必要。既存 WebP を活かす方針と合わない | **不採用**（状態機械/レイヤー設計の参考のみ） |
| Godot Engine | ゲームエンジン。`Skeleton2D` / `AnimationTree` / `BlendTree` 等 | MIT License（`godotengine/godot` の LICENSE.txt） | アプリ全体のエンジン置換は非現実的。クラス群だけを移植する利点も薄い | **不採用**（ブレンドツリー/条件遷移の概念参考のみ） |
| Inochi2D | 2D メッシュ/パラメータアニメーション | BSD 2-Clause License（`Inochi2D/inochi2d` の LICENSE） | Rust/D 系実装とモデル形式が前提。既存 WebP 27 枚と 54 動作定義を活かすには別形式への変換が必要 | **不採用**（パラメータ・レイヤー設計の参考のみ） |
| VRM SpringBone | スプリングボーン物理の仕様・実装例 | 仕様リポジトリ `vrm-c/vrm-specification` を公開情報として参照 | 3D ボーン用。2D の髪・リボンばねの設計思想（速度に追従する遅延）のみ流用可能 | **不採用**（二次運動の設計参考のみ） |

参照 URL（2026-12-20 取得）:
- Live2D Cubism SDK Release License: `https://www.live2d.com/en/sdk/license/`
- Spine Runtimes License Agreement: `https://raw.githubusercontent.com/EsotericSoftware/spine-runtimes/4.2/LICENSE`
- Rive Runtime License: `https://raw.githubusercontent.com/rive-app/rive-runtime/main/LICENSE`
- Godot License: `https://raw.githubusercontent.com/godotengine/godot/master/LICENSE.txt`
- Inochi2D License: `https://raw.githubusercontent.com/Inochi2D/inochi2d/main/LICENSE`
- VRM specification: `https://github.com/vrm-c/vrm-specification`

## 2. なぜ外部エンジンを採用しなかったか

1. **素材形式の不一致**: 既存素材は 27 枚の固定 512px WebP。Cubism/Spine/Inochi2D 等が前提とするパラメータ付きメッシュ・ボーンの制作物ではない。新規にモデリング・リギング・追加素材制作を行うには新規原画や外部ツールが必要で、本フェーズの制約（新規素材なし・有料 API 0・新規アセットなし）に反する。
2. **ライセンスと配布条件**: Live2D と Spine はランタイム自体は入手可能でも、公開・再配布に個別ライセンス条件が付く。本プロジェクトは非公式・非商用・無料の研究実装であり、キャラクター素材の権利（© 株式会社 SSS LLC、`ASSET_LICENSE.md`）とコードライセンスを混在させない方針。
3. **APK サイズと依存の最小化**: 既存アプリは依存追加を避けている。新規ランタイムを加えると APK サイズとビルド検証範囲が増える。Phase 2 の Java/JS 実装は外部依存ゼロで、APK 増加は +65,536 バイト（後述の `PERFORMANCE_REPORT.md`）に留まった。
4. **研究目的との整合**: 本フェーズの主題は「既存 27 表情・54 定義の上で、感情の時間変化・層別合成・非言語ユーモアを連続身体性としてどう表現するか」。汎用エンジンへの移行よりも、既存チャンネルと製品モジュール（`OccAppraisal`, `RuntimeBudget`, `EmbodiedBody`, `BodyEvidenceGate`）に接続できる小型の自作実行系が適していた。

## 3. 参考にした設計概念（コード非流用）

- レイヤー/優先度付きブレンドとブレンドツリー（Godot, Rive, Spine の一般概念）
- スプリングによる二次運動・遅延追従（VRM SpringBone の一般概念）
- 状態機械/条件付き遷移（Rive, Godot の一般概念）
- OCC (Ortony–Clore–Collins) 型の評価次元（valence/arousal/expectation/payoff）を数値から時間エンベロープへ写像する考え方
- 手続き型の瞬き・サッケード・視線先行（Live2D 等の一般的なキャラクター演出）

これらはすべて一般的な設計パターンとして自作コード (`engine.js`, `CharacterRigState.java`, `EmotionDynamics.java`, `HumorRoutines.java`, `MotionHash.java`) で再実装した。外部コードのコピー・リンク・同梱はない。

## 4. 採否の要点

| 観点 | 外部エンジン導入 | 本フェーズの自作拡張 |
| --- | --- | --- |
| 既存 27 表情/53 動作 ID の維持 | 変換・再登録が必要 | 無変更で維持（`Action53Bridge.LEGACY_53_IDS` で検証） |
| 追加ライセンス | Live2D/Spine は条件付き | 追加なし（既存コード・素材条件のみ） |
| 追加依存 / APK | ランタイム同梱で増加 | 追加依存なし、+65,536 B |
| 製品への統合難度 | 描画エンジン総取替え | 独立アダプタ + デバッグ限定フラグで段階導入・即ロールバック |
| 実機品質の保証 | 導入しても別途実機検証が必要 | 同様に実機検証は未実施（正直に未検証と記録） |

詳細な項目別判断は `ANIMATION_ADOPTION_MATRIX.csv` を参照。
