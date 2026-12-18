# Engawa Episodic Memory & Relationship Intelligence

数か月〜数年間の共同体験を保持し、現在の状況に関連する記憶を自然に取り出すための独立研究です。Android 本体への統合は行わず、Java/Kotlin 移植可能な独立ライブラリ、評価ハーネス、移植仕様を `research/episodic-memory-relationship/` に保存します。

- 基準: `feature/phase9-cognition` `19bef46`
- ブランチ: `research/episodic-memory-relationship`
- 研究計画: [RESEARCH_PLAN.md](RESEARCH_PLAN.md)
- 進捗: [PROGRESS.md](PROGRESS.md) / [RESEARCH_STATE.json](RESEARCH_STATE.json)
- 最終報告: [FINAL_REPORT.md](FINAL_REPORT.md)（完成後）
- 移植仕様: [ANDROID_INTEGRATION_SPEC.md](ANDROID_INTEGRATION_SPEC.md)（完成後）
- 再現手順: [REPRODUCE.md](REPRODUCE.md)

## ディレクトリ

| パス | 内容 |
|---|---|
| `java/src/dev/engawa/episodic/` | 独立ライブラリ本体（JDK 標準ライブラリのみ） |
| `java/test/dev/engawa/episodic/` | 依存なしのテストスイート |
| `java/bench/dev/engawa/episodic/` | 合成ベンチマーク・公開データ評価（sqlite-jdbc を一時依存として使用） |
| `scripts/` | 依存取得・コンパイル・評価・集計・チェックサム |
| `results/` | 実測結果（JSON/CSV/ログ、生データは含まない） |
| `data/` | マニフェストのみ（生データ・生メディアはコミットしない） |
