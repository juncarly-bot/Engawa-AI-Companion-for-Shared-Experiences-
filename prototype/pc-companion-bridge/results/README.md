# results/ の内容

すべて **このホスト PC 上での実測** です（ループバック、合成ターゲット、Android 実機なし）。他環境の推計は [docs/BENCHMARK_REPORT.md](../docs/BENCHMARK_REPORT.md) §8 にのみ記載しています。

| ファイル | 内容 |
|---|---|
| `benchmark/benchmark_results.json` | ホストベンチマーク全実行の生データ・導出指標・チェック結果（9 キャプチャ条件 + ベースライン 2 回） |
| `benchmark/benchmark_results.csv` | 同・導出指標の CSV |
| `benchmark/benchmark_tables.md` | 自動生成の Markdown 表 |
| `benchmark/raw/*.json` | 各キャプチャ条件の生レコード（ブリッジ集計、受信側集計、ゲームログ、GPU サンプル）。実行時のソケットログ・招待・トークン・一時ファイルは含めていません |
| `recovery_tests.json` | 復旧・認証・プライバシー 10 シナリオの結果と詳細（10/10 合格） |
| `stage6_onnx_probe.json` | Stage6 既存 ONNX ウェイトのホスト検証（fp32 推論時間、12 フィクスチャの HUD サニティ検査、INT8/外部データの失敗記録） |
| `audio_test.json` | WASAPI ループバックの音声レベル試験（合成 440Hz 音、audio_event 4 件、スキーマエラー 0） |
| `adaptive_quiet_test.json` | 静止ターゲットでの adaptive 観察（0.526 fps、イベント 1 件） |
| `SHA256SUMS.txt` | 上記成果物・フィクスチャ・スキーマの SHA-256 |

## 注意

- ベンチマークの対象は自作合成ターゲット（GDI+、60 fps 上限）であり、商用 GPU ゲームではありません。
- FPS の数値は合成ターゲットのもので、実ゲームでの FPS 影響を保証しません。
- Mode C の ONNX 出力は合成ミニゲーム学習モデルによる未校正の予測で、`uncertain` として送信されます。
- Stage6 の重みファイル自体はライセンス・サイズの理由で本ブランチに含めていません。`stage6_onnx_probe.json` にはファイルサイズと SHA-256、集計結果のみを保存しています。
