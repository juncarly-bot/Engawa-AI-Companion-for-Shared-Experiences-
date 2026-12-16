# Phase 7 研究成果の復元・公開前監査（Phase 8, 2026-12-16）

## 受け渡しと整合性

- 受け渡し：下書きリリース `phase7-backup`（非公開のまま。公開していない）の本文に添付された4ファイル。
- `engawa_phase7_final_live_api_20261215T180718Z_daa7c0f.zip`：2,818,911 bytes、SHA-256 `399b1422ed27ee6d2bc42666dd834cae98f7667b7b83dc034d736d9317ca1e9a`。`manifest_sha256.json` の値と**一致**。
- `autonomous-engine-20261216T054955Z-1-001.zip`（Drive からの再ダウンロード）：上記 ZIP と同じ 144 ファイル、内容はバイト単位で同一。
- `manifest_sha256.json`：世代 `phase7_final_live_api_20261215T180718Z_daa7c0f`、`commit_sha daa7c0fd5a9424bacc3681f0c52218cf1d09ad0f`、`dirty_working_tree false`、`mirrored_file_count 144`（ZIP と一致）。
- **Git bundle（`…daa7c0f.bundle`、11,961,809 bytes）は受け渡しに含まれていない。** そのため `daa7c0f` のコミット履歴は復元できず、本ブランチのコミットは `cdbc6fc` の上に ZIP のファイル内容を載せたもの（SHA は `daa7c0f` と異なる）。ファイル内容の照合は ZIP の SHA-256 による。
- 復元先：作業環境の別ディレクトリと、`origin/research/autonomous-engine`（`cdbc6fc`）から作った別ブランチ `research/phase7-restore`。既存ブランチと main は変更していない。
- `cdbc6fc` との差分：既存ファイルの削除なし、変更 17、追加 114。

## 動作確認

- `pytest`（Python 3.11、`tests/test_v4_hybrid.py` を除く）：33 件成功。
- `test_v4_hybrid.py` は `torch` を必要とする v4（端末内小型 LLM）研究用で、Android には移植しないため未実行。

## 公開前監査

| 観点 | 結果 |
| --- | --- |
| API キー・トークン | 実キーなし。`sk-test-dummy` などの試験用ダミーと、`DEEPSEEK_API_KEY` を Colab Secrets / 環境変数から読む処理のみ。プロンプトインジェクション試験の文字列 `sk-secret` は架空値。 |
| 個人情報 | データセットは DATASET_CARD のとおり合成。口座残高・カード番号風の数字（`1122334455667788` など）・`TEST_VAULT_SECRET` は保護画面の遮断試験用の架空値。メールアドレス・個人のファイルパスなし（`/content/drive/MyDrive/...` は Colab の一般的なパス）。 |
| Notebook | 出力セル 0、メタデータは kernelspec と language_info のみ。 |
| SQLite キャッシュ | `results/phase7/deepseek_live_cache.sqlite`（1,045 行、実 DeepSeek 応答）と `local_llm_cache.sqlite`（388 行、MiniCPM5-1B・Qwen3-1.7B の出力）。キー・メール等のパターン検出 0 件。既存の `.gitignore`（`*.sqlite`）に従い**公開ブランチには含めない**。Drive のバックアップに残る。 |
| 第三者コード | THIRD_PARTY_NOTICES のとおり設計参照のみ（MIT / Apache-2.0）。CC BY-NC-SA の `kairos-agent/backend/drivesoid/` は除外と明記。 |
| モデル | 重みは含まない。結果の数値と生成文のみ（Qwen3-1.7B は Apache-2.0、MiniCPM5-1B は Hugging Face 上で Apache-2.0 と案内）。 |
| 画像 | `datasets/sample_frames/*.png`（320×180 合成）と `results/**/figures/*.png`（研究結果のグラフ）。キャラクター素材は含まない。 |

結論：`*.sqlite` を除き、公開リポジトリの研究ブランチへ push してよい内容と判断した。
