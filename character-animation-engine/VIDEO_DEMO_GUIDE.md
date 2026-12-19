# ビデオデモガイド (Phase 2)

## 1. 4 本のデモ（すべて 30〜60 秒）

| ID | 内容 | 長さ | v2 元フレーム | v2 MP4 | 旧エンジン比較用 |
| --- | --- | --- | --- | --- | --- |
| A: `game_coplay` | ゲーム共同プレイ（緊張 → ピンチ → ツッコミ → 逆転勝利 → 余韻） | 38 秒 | 911 f @24fps | [demos/phase2/game_coplay_v2.mp4](demos/phase2/game_coplay_v2.mp4) | [legacy](demos/phase2/game_coplay_legacy.mp4) / [compare](demos/phase2/game_coplay_compare.mp4) |
| B: `anime_coview` | アニメ共同鑑賞（静かな鑑賞 → 伏線 → 疑い → 驚き → 感動 → 余韻） | 40 秒 | 959 f @24fps | [demos/phase2/anime_coview_v2.mp4](demos/phase2/anime_coview_v2.mp4) | [legacy](demos/phase2/anime_coview_legacy.mp4) / [compare](demos/phase2/anime_coview_compare.mp4) |
| C: `study_focus` | 勉強共同体験（見守り → 集中 → 困惑 → 閃き → 励まし → 復帰） | 38 秒 | 911 f @24fps | [demos/phase2/study_focus_v2.mp4](demos/phase2/study_focus_v2.mp4) | [legacy](demos/phase2/study_focus_legacy.mp4) / [compare](demos/phase2/study_focus_compare.mp4) |
| D: `humor_inside_joke` | ユーモア・内輪ネタ（失敗 → 間 → 呆れ → ツッコミ → 笑顔 → 内輪ネタ → 復帰） | 34 秒 | 815 f @24fps | [demos/phase2/humor_inside_joke_v2.mp4](demos/phase2/humor_inside_joke_v2.mp4) | [legacy](demos/phase2/humor_inside_joke_legacy.mp4) / [compare](demos/phase2/humor_inside_joke_compare.mp4) |

※ キャプチャは `floor(duration*fps)-1` フレームのため、v2 MP4 の実時間は 37.96 / 39.96 / 37.96 / 33.96 秒（旧 12fps は 37.92 / 39.92 / 37.92 / 33.92 秒）。比較 MP4 は 38 / 40 / 38 / 34 秒。

## 2. 生成方法（実エンジン描画であることの説明）

1. `python character-animation-engine/build_demo_runner.py` が `demos/phase2/runner.html` を生成する。中に **27 枚の既存 Stage 2 WebP（data URL）**、Phase 2 `engine.js`、Phase 1 `legacy/engine_v1.js`（`6cfc0c4` の `engine.js` を `EngawaEngineV1` に改名）を埋め込む。
2. `node character-animation-engine/tools/capture_demos.mjs` が **ヘッドレス Edge (CDP)** で `runner.html` を開き、実際の JS エンジン（`CharacterAnimationEngine.update()` + `.render(ctx, 640, 640)`）を 1 フレームずつ進めて Canvas 出力をキャプチャする。
   - v2: 24fps、640×640 の実描画に背景・上部バッジ・下部字幕バー・進捗ラインを合成して JPEG (q=0.9) で保存。
   - legacy: 12fps、Phase 1 エンジンに同じシナリオイベントを Phase 1 の能力へ写像して適用（`applyLegacyEvent`）し、同様に合成。
   - 途中 1 時点で背景・字幕なしの透過 PNG を取得（`*_transparent.png`）。
3. `python character-animation-engine/tools/encode_demos.py` が ffmpeg（`imageio_ffmpeg` 同梱 9.0.2）で H.264 MP4、パレット最適化 GIF、比較 MP4（左=legacy / 右=v2 の並置）、コンタクトシート PNG を生成する。

- **実エンジン描画**: MP4/GIF/コンタクトシートのキャラクター画像はすべてブラウザ内の実 JS エンジンが Canvas 2D で描いたもの。Pillow はコンタクトシートの見出し・ラベル合成と旧 Phase 1 補助にのみ使う。
- **実機キャプチャではない**: デスクトップのヘッドレス Edge による事前レンダリング（フレームステップ）であり、Android 実機の画面録画・リアルタイム FPS の証拠ではない。
- **Phase 1 の `demo_coviewing_36s.gif`**（`render_demo_gif.py` 生成）は Python/Pillow による近似的な静止画合成であり、実エンジン描画ではない。履歴として残すが Phase 2 の証拠には使わない。
- 背景色はシナリオ定義（`#171522`, `#141923`, `#151b18`, `#1d1722`）。透過 PNG は RGBA 640×640、アルファ 0 の領域が約 62%、アルファ範囲 0〜255。

## 3. ファイル一覧とサイズ

### A. `game_coplay`（38 秒）
| ファイル | 内容 | サイズ |
| --- | --- | --- |
| `demos/phase2/game_coplay_v2.mp4` | 新エンジン 38s, 911f @24fps, H.264 | 1,232,098 B |
| `demos/phase2/game_coplay_v2.gif` | 新エンジン 320px 幅, 8fps, ループ | 6,828,319 B |
| `demos/phase2/game_coplay_v2_contact.png` | 8 サンプル時点のコンタクトシート | 835,056 B |
| `demos/phase2/game_coplay_legacy.mp4` | 旧 Phase 1 写像版 455f @12fps | 982,250 B |
| `demos/phase2/game_coplay_compare.mp4` | 左=legacy / 右=v2 並置 8fps, 38s | 722,199 B |
| `demos/phase2/game_coplay_compare.png` | 6 時点 × 上下（旧/新）比較静止画 | 1,098,532 B |
| `demos/phase2/game_coplay_transparent.png` | 透過背景 RGBA 640×640 | 360,807 B |
| `demos/phase2/game_coplay_events.json` | イベント・シーン・字幕タイムライン | 4,892 B |

### B. `anime_coview`（40 秒）
| ファイル | 内容 | サイズ |
| --- | --- | --- |
| `demos/phase2/anime_coview_v2.mp4` | 新エンジン 40s, 959f @24fps | 1,241,823 B |
| `demos/phase2/anime_coview_v2.gif` | 新エンジン GIF | 6,842,515 B |
| `demos/phase2/anime_coview_v2_contact.png` | コンタクトシート | 819,976 B |
| `demos/phase2/anime_coview_legacy.mp4` | 旧 Phase 1 写像版 479f @12fps | 990,552 B |
| `demos/phase2/anime_coview_compare.mp4` | 並置比較 | 718,202 B |
| `demos/phase2/anime_coview_compare.png` | 6 時点比較静止画 | 1,082,316 B |
| `demos/phase2/anime_coview_transparent.png` | 透過背景 RGBA | 363,980 B |
| `demos/phase2/anime_coview_events.json` | タイムライン | 4,674 B |

### C. `study_focus`（38 秒）
| ファイル | 内容 | サイズ |
| --- | --- | --- |
| `demos/phase2/study_focus_v2.mp4` | 新エンジン 38s, 911f @24fps | 1,132,635 B |
| `demos/phase2/study_focus_v2.gif` | 新エンジン GIF | 6,450,537 B |
| `demos/phase2/study_focus_v2_contact.png` | コンタクトシート | 819,510 B |
| `demos/phase2/study_focus_legacy.mp4` | 旧 Phase 1 写像版 455f @12fps | 856,448 B |
| `demos/phase2/study_focus_compare.mp4` | 並置比較 | 642,138 B |
| `demos/phase2/study_focus_compare.png` | 6 時点比較静止画 | 1,096,487 B |
| `demos/phase2/study_focus_transparent.png` | 透過背景 RGBA | 362,288 B |
| `demos/phase2/study_focus_events.json` | タイムライン | 4,095 B |

### D. `humor_inside_joke`（34 秒）
| ファイル | 内容 | サイズ |
| --- | --- | --- |
| `demos/phase2/humor_inside_joke_v2.mp4` | 新エンジン 34s, 815f @24fps | 1,076,300 B |
| `demos/phase2/humor_inside_joke_v2.gif` | 新エンジン GIF | 5,955,119 B |
| `demos/phase2/humor_inside_joke_v2_contact.png` | コンタクトシート | 817,093 B |
| `demos/phase2/humor_inside_joke_legacy.mp4` | 旧 Phase 1 写像版 407f @12fps | 865,119 B |
| `demos/phase2/humor_inside_joke_compare.mp4` | 並置比較 | 643,463 B |
| `demos/phase2/humor_inside_joke_compare.png` | 6 時点比較静止画 | 1,086,201 B |
| `demos/phase2/humor_inside_joke_transparent.png` | 透過背景 RGBA | 362,580 B |
| `demos/phase2/humor_inside_joke_events.json` | タイムライン | 4,566 B |

### 共通ファイル
| ファイル | 内容 | サイズ |
| --- | --- | --- |
| `demos/phase2/runner.html` | 27 WebP + 新旧エンジン埋め込みの実行ランナー | 1,631,615 B |
| `demos/phase2/catalog.json` | ランナーから抽出したカタログ（27 スタイル / 54 動作 / 20 感情 / 10 ルーティン / 4 シナリオ、日本語ラベル含む UTF-8） | 3,097 B |
| `demos/phase2/capture_manifest.json` | ブラウザ、fps、フレーム数、キャプチャ時間 | 1,277 B |
| `demos/phase2/demo_assets_manifest.json` | 各生成ファイルのバイト数 | 2,842 B |

合計約 47.9 MB（47,941,601 bytes）。

## 4. 見方

- **新エンジン単体**: `*_v2.mp4` をそのまま再生。字幕バーにシーン名・経過時間・セリフ、上部に「Phase 2 v2 · シナリオ名」バッジ。
- **旧 vs 新**: `*_compare.mp4` は左半分が「Phase 1 legacy (mapped)」、右半分が「Phase 2 v2」。同じシナリオ時刻の並置。`*_compare.png` は 6 時点 × 上段旧/下段新。
- **コンタクトシート**: `*_v2_contact.png` に 8 時点のフレームと時刻・シーン名。まずこれを見てから動画を開くと差分を追いやすい。
- **オーバーレイなし素材**: `*_transparent.png`（RGBA 640×640、キャラクター＋透過背景）。黒っぽく見えるビューアでは背景色を白/市松に切り替えて確認する。
- **イベント確認**: `*_events.json` の `events[]` と、動画の字幕・時刻を対応させる。

## 5. イベント JSON のスキーマ（`engawa-animation-phase2-demo-events-v1`）

```json
{
  "schema": "engawa-animation-phase2-demo-events-v1",
  "id": "game_coplay",
  "title": "A. ゲーム共同プレイ",
  "durationSec": 38,
  "background": "#171522",
  "accent": "#7dd3fc",
  "capture": { "v2Fps": 24, "v2Frames": 911, "legacyFps": 12, "legacyFrames": 455 },
  "scripts": { "v2": "actual Phase 2 JS engine ...", "v1": "Phase 1 JS engine (6cfc0c4) ..." },
  "scenes": [ { "start": 0, "end": 4.5, "label": "通常プレイ" } ],
  "lines": [ { "start": 0.5, "end": 4, "text": "…", "talk": 0.55 } ],
  "events": [ { "t": 4.5, "type": "emotion", "spec": "tension", "intensity": 0.85, "durationScale": 1 } ],
  "motionIds": { "actions": [], "humorRoutines": [], "emotionScenarios": [], "emergencies": [] }
}
```

4 デモで使う `events[].type` は `manual` / `action` / `emotion` / `humor` / `emergency` / `stage`（エンジンは `look` / `talk` も解釈可能だがデモでは未使用）。`runner.html` の `Phase2Demo.scenarioList()` から同じ定義を取得できる。

## 6. 再生成手順

`REPRODUCE.md` §4 を参照。要約:

```powershell
cd character-animation-engine
python build_demo_runner.py
node tools/capture_demos.mjs          # 約2分（キャプチャ + エンコード）
# 個別: node tools/capture_demos.mjs --only game_coplay
# エンコードのみ: node tools/capture_demos.mjs --no-encode --keep-frames の後 tools/encode_demos.py
```

必要なもの: Edge または Chrome（`tools/cdp_client.mjs` の候補パス、または `EDGE_CANDIDATES` を編集）、Node 22+（グローバル `fetch` / `WebSocket`）、Python 3 + Pillow + `imageio-ffmpeg`（ffmpeg 同梱）。

## 7. 旧エンジン比較の注意

- legacy 側は Phase 1 エンジンに **同じシナリオイベントを写像** して駆動している。Phase 1 に存在しない概念（層別ルーティン、感情の時間フェーズ、舞台変換、口パク保護、低電力）は写像できないため、旧側は該当イベントを単一のスタイル切替や近いアクションへ置き換える（例: `exasperated_shake` → `pout`、`look_away_laugh` → `laugh_shoulder`、`stage` は無視）。
- したがって比較映像は「同じ演出スクリプトを新旧エンジンで動かした場合の表現差」を示すもので、旧エンジンのみを公平に評価するものではない。旧エンジンの完全な機能は Phase 1 の `Engawa-Animation-Engine.html` / `demo_coviewing_36s.gif` を参照。
- 比較の旧側は 12fps、新側は 24fps でキャプチャし、8fps に再サンプリングして並置している。
