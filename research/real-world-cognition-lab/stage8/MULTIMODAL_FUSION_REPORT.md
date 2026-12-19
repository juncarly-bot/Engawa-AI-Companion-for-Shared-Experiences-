# Stage 8 信頼度付きマルチモーダル融合レポート（MULTIMODAL_FUSION_REPORT）

対象: (A) 長編VLM QA（VMME 45問）での字幕・ASR・音響タグ融合の実測（`LONG_VIDEO_UNDERSTANDING_REPORT.md` の詳細）、(B) 実モデル出力を用いた表現レベル融合シミュレーション（`gpu/s8_fusion_sim.py` → `results/fusion/fusion_sim_s8.json`, `fusion_results.csv`）。
- **区分**: (A) は公開QAに対する実VLM応答（人手GTではない公開アノテーション、n=45）。(B) は Stage8 実モデル出力（S8-HGB8 の NEW クリップ確率・領域変化証拠、Stage8 音響生徒の ESC 混合フレーム確率）を組み合わせた**構築シミュレーション**であり、人手マルチモーダルGTやVLM QAではない。音声アラインメント・ラベルは制御されている。

## A. VMME 45問でのVLM融合（Qwen3-VL-4B fp16, T4）
| 条件 | 正解/45 | 正解率 | frames32比 | 備考 |
|---|---:|---:|---:|---|
| frames32 | 26/45 | .5778 | — | 映像のみ |
| subs_only_ideal | 24/45 | .5333 | −4.4pt | 公式SRTのみ（invalid 1） |
| frames32_subs_ideal | 28/45 | .6222 | +4.4pt | 理想字幕併用（p=.625） |
| asr_only | 24/45 | .5333 | −4.4pt | 実ASR（SenseVoice）のみ |
| frames32_subs_asr | 26/45 | .5778 | 0.0pt | 映像＋実ASR |
| frames32_subs_ideal + audio_raw | 28/45 | .6222 | +4.4pt | 実音響タグ（信頼度付き・30秒block top3） |
| frames32_subs_ideal + audio_gated | 29/45 | **.6444** | +6.7pt | 信頼度≥0.5ゲート（非有意） |
| frames32_subs_ideal + audio_random | 28/45 | .6222 | +4.4pt | 矛盾・ランダム低信頼タグ対照 |

- 実ASRは理想字幕の代替にならない（frames32_subs_ideal .6222 → frames32_subs_asr .5778、−4.4pt）。音響タグは悪化させず、gated が最も高いが **45問では有意差なし**（gated vs raw p=1.0、gated vs random p=1.0）。低信頼ランダムタグでも同点であり、**音響タグの寄与は確認できない**。入力トークンは frames32 3,748 → +字幕 4,973 → +音響 5,153（レイテンシ 2.91→3.73→3.87s）。
- 長編ラボ（Long-Video Teacher Lab）で報告された字幕 +17.78pt は45問の理想字幕では +4.44pt に留まり、QA-520 520問では字幕追加 −0.58pt だった（`LONG_VIDEO_UNDERSTANDING_REPORT.md`）。**字幕・音響の単純付加は条件依存で、常時有効ではない**。

## B. 表現レベル融合シミュレーション（`gpu/s8_fusion_sim.py`）
- 入力: 視覚 = S8-HGB8（閾値 .38）の NEW クリップ765本（test）／OLD train+calib 646本（train）のフレーム確率。字幕 = 同クリップの領域変化証拠（bottom+hf_top+corners）を OLD train でロジスティック回帰した擬似字幕確率 [T=24]。音響 = Stage8 音響生徒の ESC 混合フレーム確率（`audio_eval_data.npz` の `esc_frame_probs` 90混合）を24フレームへ最大プールし、陽性の65%は onset にピーク整列、他はランダム。閾値・融合モデルは train/clean で学習・校正（test は NEW クリップのみ）。
- 学習モデル: visual_only / subtitle_only / audio_only / visual+subtitle / visual+subtitle+audio_naive（単純連結MLP）/ confidence_gated_fusion（モダリティ別ゲート付きMLP）/ cross_attention_fusion（3モダリティトークンの小型注意融合）。比較に confidence_threshold_audio（音響確信度≥τ=0.2のときだけ音響スコアをブレンド、スコアレベル）と gated+temporal_smoothing（2フレーム因果移動平均）を追加。
- 評価シナリオ（test 765本）: clean / missing_audio / noisy_audio / contradictory_audio（30%で逆方向音響）/ noisy_subtitle（30%で字幕信号シフト）/ missing_audio_noisy_subtitle。指標は clip-level F1（onset〜onset+2 の最大確率≥閾値）、Precision/Recall。

| 手法 | clean F1 | missing_audio | noisy_audio | contradictory_audio | noisy_subtitle | missing_audio+noisy_sub |
|---|---:|---:|---:|---:|---:|---:|
| visual_only | .3491 | .3491 | .3491 | .3491 | .3491 | .3491 |
| subtitle_only | .6400 | .6400 | .6400 | .6400 | .6400 | .6400 |
| audio_only | .6356 | .0000 | .3721 | .6056 | .6533 | .0000 |
| visual+subtitle | .3590 | .3590 | .3590 | .3590 | .3590 | .3590 |
| visual+subtitle+audio_naive | .3734 | **.1849** | **.1642** | .3362 | .3478 | .1849 |
| confidence_gated_fusion | .2530 | .2488 | .2446 | .2619 | .2613 | .2488 |
| cross_attention_fusion | **.4008** | .0935 | .1773 | **.3632** | **.3848** | .0935 |
| confidence_threshold_audio（τ=.2） | .3170 | .3590 | .2062 | .2960 | .3004 | .3590 |
| gated+temporal_smoothing | .2530 | .2488 | .2446 | .2619 | .2613 | .2488 |

- 主な差分（`summary`）: clean で naive は visual+subtitle 比 +1.4pt、cross-attn +4.2pt だが、**missing_audio では naive −17.4pt、cross-attn −26.6pt** と崩壊。noisy_audio でも naive −19.5pt、cross −18.2pt。contradictory_audio では naive −2.3pt、gated −9.7pt。信頼度ゲートは missing_audio で visual+subtitle と同等（0.0pt）を維持し、noisy_audio でも naive より良い（.206 vs .164）が、**clean では visual+subtitle より −4.2pt 低い**。学習型 confidence_gated_fusion は全シナリオで visual+subtitle を下回り（−9.7〜−11.4pt）、この規模・設計では有効でなかった。
- **限界**: (1) 本シミュレーションでは字幕信号（HGB8の領域変化とイベントの相関）が非常に強く（subtitle_only F1 .64, recall 1.0）、視覚単体（.349）より優位。出力は「融合の一般的優位性」ではなく、**弱い視覚＋強い代理字幕信号＋制御された音響信号**という条件での挙動を示す。(2) 音響信号は正常時もラベルとの整列が65%のみに制御され、不完全。 (3) 学習データは646本のみで、train 精度に過適合しうる。 (4) モデル選択・閾値は OLD/train のみ、test は NEW クリップ。 (5) 人手GTなし。
- 実務的結論: この条件では **単純連結や小型注意融合はモダリティ欠落・ノイズに脆弱**。**モダリティ別に信頼度でフォールバックするスコアレベル設計（音響を欠落時に無効化できる）**の方が頑健だが、clean 性能を落とすため、信頼度校正と欠落検知（モダリティ別有効性判定）が別途必要。VLM QA 側でも実ASR・音響タグの寄与は限定的であり、融合の重みは小さく保つべき。
