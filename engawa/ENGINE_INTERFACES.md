# エンジンの接続

| 入力と出力 | 実装 |
|---|---|
| 許可されたアプリのウィンドウ → 取得時刻・画像ハッシュ・文字・任意の画像 | ScreenAccess.Frame |
| 画面文字と時刻 → 同一アプリの有効な最近の文脈 | MediaTimeline |
| 画面文脈と記憶 → 検証済みの反応・活動分類 | Ai.Request、ObservationDecision |
| 出来事と日時 → 持続気分と短期表情 | Mood、MiruEmotionDynamics |
| 時刻、気分、活動、人格 → 行動と進行段階 | LifeEngine.Context、Action、Phase |
| 反応・生活行動・素材 → 常駐描画 | MuseOverlay、AnimationSpec、CharacterPack、Voice |
| 確認済みの記憶候補 → 保存・検索・編集・削除 | Store、ContextData |

LifeEngine はネットワークと Android UI に依存しません。CharacterProfile の嗜好を使い、気分と記憶の保存は Android 側が担当します。
