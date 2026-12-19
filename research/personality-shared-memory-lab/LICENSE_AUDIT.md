# LICENSE_AUDIT.md — ライセンス・データ・素材の監査

- **監査日:** 2026-12-20
- **対象:** `research/personality-shared-memory-lab/` 配下の全成果物（コード・合成結果・ドキュメント・Android 純 Java 移植候補）
- **結論:** 新規の外部 OSS コード、モデル重み、公開データセット、個人データ、キャラクター素材は **一切取り込んでいない**。本ラボのコードはすべて新規作成（標準ライブラリのみ）である。

## 1. 新規コード

| 種別 | ファイル | 由来・ライセンス |
|---|---|---|
| Python 研究コード | `src/psmlab/*.py` | 本ラボ独自実装。第三者コードのコピーなし。Python 標準ライブラリのみ |
| 実験スクリプト | `scripts/run_experiments.py` | 本ラボ独自 |
| テスト | `tests/test_core.py` | 本ラボ独自（unittest 標準ライブラリ） |
| Java 移植候補 | `android/src/dev/engawa/psm/*.java` | 本ラボ独自。JDK 17 標準ライブラリのみ。Android SDK・第三者 AAR・JNI 依存なし |
| ドキュメント・CSV・JSON | 本ディレクトリ直下・`results/`・`data/` | 本ラボの合成実験出力。個人データなし |

既存 Engawa の研究・製品コード（`engawa/app/...`、`spontaneous-speech-gate/` 等）は本ラボにコピーしていない。アルゴリズムの着想元（Generative Agents, Mem0, Letta, RAPTOR, A-MEM, MemoryBank, 認知科学文献等）は `ACADEMIC_SURVEY.md` / `OSS_RESEARCH.md` に出典を明記し、コード・プロンプト・データを転載していない。著作権法上の保護は表現に及び、抽象的なアルゴリズム・アイデアの独自実装は許容されるという一般的整理に基づくが、最終的な法的判断は法務レビューを要する。

## 2. データ・重み

- **合成データのみ:** シミュレーションの出来事・プロフィール・記憶・会話例はすべて `scripts/run_experiments.py` と `src/psmlab/simulation.py` が固定 seed から生成した架空データ。実ユーザーの会話、画面、音声、記憶、個人情報は含まない。
- **外部モデル重みなし:** 学習済みモデル・埋め込み・GPU 生成物は無い。`SpontaneousSpeechGate` 等の既存研究物も本ラボでは変更・再配布していない。
- **公開ベンチマーク:** LongMemEval / LoCoMo 等のデータはダウンロード・コミットしていない。`ACADEMIC_SURVEY.md` / `OSS_RESEARCH.md` で参照として言及するのみ。
- **入力ファイル:** `data/` に置くのは `DATASET_MANIFEST.json`（生成条件・seed・分割の記述）のみ。生の大規模データはコミットせず、`REPRODUCE.md` の手順で再生成する。

## 3. キャラクター素材・商標

- 既存のキャラクター画像・音声・モデル・フォント・Live2D 部品は追加・変更していない。
- `EmbodiedBody` 等の既存 animation ID 名は研究上の参照文字列として言及するのみで、素材ファイルを複製していない。本ラボの Java/Python プロトタイプは新規アセットを持たない。
- 東北イタコ等の第三者素材の権利条件は既存 `ASSET_LICENSE.md` / `RIGHTS_AND_DISTRIBUTION.md` に従う。本ラボは新たな配布を行わない。

## 4. 既存 OSS への参照と注意

- 本ラボで言及した OSS のライセンス確認元は既存 `engawa/MEMORY_RESEARCH.md` / `engawa/OSS_RESEARCH.md` / `engawa/THIRD_PARTY_NOTICES.md`。最新版のライセンスは変わり得るため、将来コードを取り込む際は原リポジトリの `LICENSE` / `NOTICE` を再確認すること。
- 特に **AGPL-3.0-only（Droy）**、**ライセンス不明（mochi-llm-pet）**、**素材別条件（Miru の Live2D 等、N.E.K.O. の第三者コンポーネント、xiaokeai の NOTICE）** は本ラボで不採用・未使用。将来も安易に混入しない。
- **Mem0 / Letta / RAPTOR / A-MEM** 等の Apache-2.0 / MIT コードを参照・移植する場合は、既存 Engawa の NOTICE と同様に著作権表示・ライセンス本文を APK または配布物へ同梱する義務を再確認する。研究アイデアの参照とコードのコピーは区別する。
- **LongMemEval / LoCoMo** のデータ・評価コードはライセンス・利用規約・会話データのプライバシー条件を確認せずに取り込まない。本ラボは未使用。

## 5. 既存リポジトリ文書との整合

- `engawa/THIRD_PARTY_NOTICES.md`、`engawa/OSS_DEPENDENCIES.md`、ルート `RIGHTS_AND_DISTRIBUTION.md` / `ASSET_LICENSE.md` は未変更。本ラボは研究用追加ディレクトリであり、APK への同梱・配布を前提にしない。
- 既存研究ブランチ・他 worktree・`main` のファイルは変更・削除していない。本ラボの成果物は独立ブランチ `research/personality-shared-memory-lab` にのみ存在する。

## 6. 監査上の残留意事項

1. 本監査は法務専門家による法的意見ではなく、エンジニアリング上の出所・依存・同梱物チェックである。
2. 参照した学術文献の書誌詳細・OSS の最新ライセンスはオンライン再取得していない。採用・公開前に原典・原本を確認すること。
3. 将来 Android 製品へ統合する際、新規フラグ・記憶メタデータ・ユーモア状態の保存は既存のプライバシー監査（削除整合性・同意・保持期間）と `RIGHTS_AND_DISTRIBUTION.md` の再レビューを必須とする。
