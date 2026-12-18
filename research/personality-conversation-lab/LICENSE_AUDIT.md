# ライセンス・出所監査（LICENSE_AUDIT）

- **対象:** `research/personality-conversation-lab/` 配下の全成果物（コード、プロンプト、シナリオ、文書、結果、Java 候補）
- **監査日:** 2026-12-19
- **結論:** 本ラボの成果物はすべて**本ラボ用に新規作成した自作コンテンツ**であり、第三者の文章・画像・音声・動画・データセット・モデル重み・コードを新たに同梱していません。新規の外部依存パッケージもありません（Python 標準ライブラリ、JDK 17 標準ライブラリのみ）。

---

## 1. コンポーネント別の出所

| 種別 | ファイル群 | 出所・根拠 | ライセンス／注意 |
|---|---|---|---|
| Python シミュレーター | `SIMULATOR/*.py`, `PROMPT_LIBRARY/assemble_prompt.py` | 本ラボで新規執筆 | 既存リポジトリの権利表示・配布方針に従う研究プロトタイプ。第三者コードのコピーなし |
| Java 移植候補 | `android_candidate/src/**/*.java`, `test/**/*.java` | 本ラボで新規執筆。Phase 9 のクラス名・設計思想を参照しているがコードのコピーではない | 同上。JDK 17 標準ライブラリのみ |
| プロンプトモジュール | `PROMPT_LIBRARY/modules/*.json`, `schemas/*.json` | 本ラボで新規執筆。Phase 9 のプロンプトからの要約・再設計を含む | リポジトリ内の既存自作プロンプトの派生。第三者プロンプトの転載なし |
| ベースライン・プロンプト定数 | `SIMULATOR/baseline_prompts.py` | 同一リポジトリの `fcdd2f5:engawa/.../AutonomyPersona.java`, `Prompts.java`, `CharacterProfile.java`, `Ai.java` から監査・比較用に抽出 | リポジトリ自作コード。配布・変更時の既存権利表示に従う |
| シナリオ 425 件 | `SCENARIOS/scenarios.jsonl`, `scenarios_part*.py` | 本ラボで新規執筆。作品名・人物名・台詞・展開は架空または一般化した創作。既存作品の台詞・あらすじ・人物設定の転載なし | 自作。キャラクター「東北イタコ」の名前・語り口は既存プロジェクトの設定を参照しているが、画像・音声・公式素材は同梱しない |
| 評価結果 | `EVALUATION_RESULTS.csv`, `results/*` | 上記シミュレーターの実行出力 | 自作の合成結果。実ユーザーのログ・個人情報を含まない |
| 文書 | 各 `*.md` | 本ラボで新規執筆 | 自作。引用した既有コードの行番号・短い記述は同一リポジトリ内の監査参照 |
| 例示状態 | `SIMULATOR/examples/personality_state.example.json` | シミュレーター出力 | 合成データ |
| 人間評価テンプレート | `results/human_eval_template.csv` | 空テンプレート | 人間評価は未実施（データなし） |

---

## 2. 外部データ・モデル・API

- **有料 API:** 0 回（DeepSeek / OpenAI / Gemini 等への送信なし）。
- **外部データセット:** なし。MOT17、ESC-50、FLEURS、動画、既存研究の生ログ等は使用・同梱していません。
- **モデル重み:** なし。Stage 6 の重み・蒸留モデル・ONNX 等は使用していません。
- **画像・音声・動画:** なし。キャラクター素材、VOICEVOX 音声、WebP 画像等は新規同梱していません。
- **外部 Python パッケージ:** なし（`unittest`, `json`, `csv`, `pathlib`, `re`, `hashlib`, `math`, `dataclasses`, `collections`, `argparse`, `copy`, `tempfile`, `contextlib`, `io`, `time`, `platform`, `unicodedata` のみ）。
- **Java:** JDK 17 標準ライブラリ（`java.util`, `java.util.regex`, `java.text.Normalizer` 等）のみ。JUnit・Android SDK・org.json 非依存。

---

## 3. キャラクター・名称・既存権利への配慮

- リポジトリ直下の `RIGHTS_AND_DISTRIBUTION.md` は、Engawa が仮称であり、東北イタコが第三者キャラクター IP であること、VOICEVOX 出力・公式イラスト・第三者素材には別途の利用条件があることを述べています。本ラボは**テキストのみ**の研究であり、キャラクター画像・音声・公式素材・VOICEVOX 出力を追加していません。
- 既定キャラクター名「東北イタコ」と語り口は、既存 `CharacterProfile.java` の設定を研究対象として参照したものです。新しい公式提携・承認・商標クリアランスを主張しません。
- シナリオ内の作品名・人物名（星降る塔、風待ちの島、カイ、ミナ等）は本ラボ用の架空名・一般化名です。既存の実在作品・実在人物の物語や台詞を再現したものではありません。
- 実 DeepSeek API で本プロンプトを使う場合、プロバイダの利用規約・データ送信同意・料金・プライバシー要件は既存アプリの `CloudConsent` / `UsageBudget` / 設定に従って別途確認してください。

---

## 4. 既存リポジトリのライセンスとの関係

- 本ラボは同一リポジトリ内の研究ディレクトリであり、リポジトリ全体の権利表示・配布方針を変更しません。
- 既存の OSS ライセンス・第三者通知（`engawa/THIRD_PARTY_NOTICES.md`, `engawa/OSS_DEPENDENCIES.md` 等）はそのまま維持され、本ラボは新しい第三者コンポーネントを追加しません。
- 本ラボの成果物を Android 本体へ移植する場合も、既存の権利・ライセンス・署名・配布レビュー（`RIGHTS_AND_DISTRIBUTION.md`, `engawa/SIGNING.md`）の対象になります。

---

## 5. 監査上の残課題

- 本監査は「新規に第三者の素材・データ・コードを持ち込んでいないこと」の確認であり、法的な完全性・商標クリアランス・商用利用可否を保証するものではありません。
- 将来、実 DeepSeek の応答ログや実ユーザーの長期データを `results/` に追加する場合は、同意・匿名化・保存期間・削除・プロバイダ規約の別途監査が必要です。
