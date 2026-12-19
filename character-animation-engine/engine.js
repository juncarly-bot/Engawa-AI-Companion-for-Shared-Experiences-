/**
 * Engawa Character Animation Engine — Phase 2 (Continuous Embodiment & Expressive Behavior)
 * Stage 1 identity + Stage 3 original texture quality + Phase 2 layered motion / emotion dynamics / humor.
 *
 * - 8 independent channels: emotion, blink, mouth (lip-sync), gaze, brow, ear/ornament, hair/ribbon, body/head/stage.
 * - Layering priority: emergency > lip-sync mouth protection > explicit emotion/routine expression > posture action
 *   > blink/breath/micro-motion.
 * - Preserves all 53 legacy action IDs (54 definitions) and 27 expression styles.
 * - Pure update logic works in browsers and Node (render lazily creates its offscreen canvas).
 */
(function (global) {
  'use strict';

  // [aperture, lidAngle, browAngle, browLift, pupilScale, gazeX, gazeY,
  //  mouthCurve, mouthHalfW, mouthGap, flush, tear, asymmetry]
  const STYLES = {
    idle:          [1.00,  0,   0,  0, 1.00,  0,  0,  3,  9,  0, 0.00, 0.00, 0],
    curious:       [1.38, -1,  -3,  7, 1.14,  3, -1,  0,  5,  8, 0.14, 0.00, 3],
    angry:         [0.90,  8,  11, -8, 0.97,  0,  0, -2, 21,  0, 0.38, 0.00, 0],
    confused:      [1.17, -3, -10,  1, 1.05, -3,  0, -2, 15,  0, 0.08, 0.00, 6],
    pout:          [0.78,  1,   5, -3, 1.07, -3,  1, -8, 10,  0, 0.58, 0.00, 1],
    smug:          [0.57,  2,   1,  2, 1.04,  3,  0,  7, 19,  0, 0.18, 0.00, 8],
    blink:         [0.00,  0,   0,  0, 1.00,  0,  0,  3,  9,  0, 0.00, 0.00, 0],
    blush:         [1.06,  0,  -2,  2, 1.05,  0,  0,  4, 11,  0, 1.00, 0.00, 0],
    cry:           [0.73, -5,  -8,  0, 1.15,  0,  2, -4, 19, 10, 0.90, 1.00, 0],
    excited:       [1.28,  0,  -2,  6, 1.20,  0, -1,  5, 17, 15, 0.84, 0.00, 0],
    focus:         [0.74,  5,   6, -6, 0.91,  0,  0, -2,  7,  0, 0.00, 0.00, 0],
    happy:         [0.00,  0,  -2,  4, 1.00,  0,  0,  5, 11,  0, 0.36, 0.00, 0],
    laugh:         [0.00,  0,  -1,  5, 1.00,  0,  0,  5, 12, 13, 0.50, 0.00, 0],
    laugh_big:     [0.00,  0,  -1,  6, 1.00,  0,  0,  7, 21, 16, 0.90, 0.00, 0],
    relaxed:       [0.00,  0,   0,  1, 1.00,  0,  0,  3,  9,  0, 0.27, 0.00, 0],
    sad:           [0.71, -4,  -8, -1, 1.00,  0,  3, -3, 11,  0, 0.18, 0.65, 0],
    serious:       [0.88,  2,   3, -3, 0.97,  0,  0, -3,  7,  0, 0.00, 0.00, 0],
    shy:           [1.01,  0,  -5,  1, 1.08, -3,  2,  3, 12,  0, 0.90, 0.00, 2],
    sleep:         [0.00,  0,  -1,  0, 1.00,  0,  0,  1,  8,  0, 0.05, 0.00, 0],
    sleepy:        [0.13, -2,  -3, -3, 1.00,  0,  3,  0,  5, 11, 0.15, 0.00, 0],
    surprise:      [1.45,  0,   0,  7, 1.00,  0,  0,  0,  5, 10, 0.08, 0.00, 0],
    surprise_mild: [1.24,  0,  -1,  5, 1.09,  0,  0,  0,  5,  8, 0.23, 0.00, 0],
    talk_large:    [1.00,  0,   0,  0, 1.00,  0,  0,  3, 14, 14, 0.00, 0.00, 0],
    talk_small:    [1.00,  0,   0,  0, 1.00,  0,  0,  2,  8,  8, 0.00, 0.00, 0],
    tear:          [1.05, -2,  -5,  1, 1.07,  0,  1, -3, 12,  0, 0.70, 0.86, 0],
    think:         [0.97,  0,   1,  3, 0.94,  3, -4, -1,  4,  0, 0.03, 0.00, 4],
    worry:         [1.10, -1,  -7,  0, 1.04,  0,  1, -3, 12,  0, 0.10, 0.00, 0]
  };

  // All 53 legacy action IDs (54 definitions including both `sad` entries)
  const ACTIONS_53 = [
    { id: 'pet', pack: 'base', mode: 'rig', emotion: 'blush', power: 0.9, body: { tilt: 4, bob: -3 }, ear: 0.7, note: 'なでなで反応' },
    { id: 'win', pack: 'base', mode: 'rig', emotion: 'excited', power: 1.0, body: { bob: -8, sway: 3 }, ear: 0.9, note: '勝利' },
    { id: 'surprise', pack: 'base', mode: 'rig', emotion: 'surprise', power: 1.0, body: { bob: -7, nod: -5 }, ear: 1.0, note: '驚き' },
    { id: 'sad', pack: 'base', mode: 'rig', emotion: 'sad', power: 0.85, body: { nod: 6, tilt: -3 }, ear: -0.7, note: '悲しみ(基本)' },
    { id: 'interesting', pack: 'base', mode: 'rig', emotion: 'curious', power: 0.95, body: { tilt: 5, turn: 4 }, ear: 0.6, note: '興味津々' },
    { id: 'sleep', pack: 'base', mode: 'rig', emotion: 'sleep', power: 1.0, body: { nod: 7, bob: 3 }, ear: -0.5, note: '居眠り' },
    { id: 'tea', pack: 'base', mode: 'passthrough_fallback', emotion: 'relaxed', power: 0.8, body: { bob: 1 }, ear: 0.2, note: 'お茶(茶器遮蔽→原画維持可)' },
    { id: 'read', pack: 'base', mode: 'passthrough_fallback', emotion: 'focus', power: 0.85, body: { nod: 5 }, ear: 0.1, note: '読書(本遮蔽→原画維持可)' },
    { id: 'rest', pack: 'base', mode: 'rig', emotion: 'relaxed', power: 0.9, body: { bob: 2 }, ear: -0.2, note: '休憩' },
    { id: 'laugh', pack: 'base', mode: 'rig', emotion: 'laugh', power: 1.0, body: { bob: -5, sway: 2 }, ear: 0.6, note: '笑い' },
    { id: 'music', pack: 'base', mode: 'rig', emotion: 'happy', power: 0.85, body: { sway: 6, tilt: 4 }, ear: 0.5, note: '音楽鑑賞' },
    { id: 'tense', pack: 'base', mode: 'rig', emotion: 'serious', power: 0.9, body: { bob: -2 }, ear: 0.4, note: '緊張' },
    { id: 'lose', pack: 'base', mode: 'rig', emotion: 'sad', power: 0.95, body: { nod: 8, bob: 4 }, ear: -0.8, note: '敗北' },
    { id: 'walk', pack: 'base', mode: 'passthrough_fallback', emotion: 'idle', power: 0.5, body: { sway: 8, bob: -4 }, ear: 0.3, note: '歩行(全身ポーズ維持)' },
    { id: 'stretch', pack: 'base', mode: 'rig', emotion: 'relaxed', power: 0.8, body: { bob: -9, tilt: -3 }, ear: 0.4, note: '背伸び' },
    { id: 'idle_alive', pack: 'base', mode: 'rig', emotion: 'idle', power: 1.0, body: { sway: 1.5, bob: 0 }, ear: 0.1, note: '待機呼吸(正面承認)' },
    { id: 'victory', pack: 'extra', mode: 'rig', emotion: 'excited', power: 1.0, body: { bob: -9 }, ear: 0.9, note: '大勝利' },
    { id: 'victory_comeback', pack: 'extra', mode: 'rig', emotion: 'laugh_big', power: 1.0, body: { bob: -10, tilt: 5 }, ear: 1.0, note: '逆転勝利' },
    { id: 'victory_double_jump', pack: 'extra', mode: 'rig', emotion: 'excited', power: 1.0, body: { bob: -12 }, ear: 1.0, note: '二段ジャンプ喜び' },
    { id: 'laugh_shoulder', pack: 'extra', mode: 'rig', emotion: 'laugh', power: 0.95, body: { bob: -4, sway: 3 }, ear: 0.5, note: '肩を揺らして笑う(正面承認)' },
    { id: 'laugh_hard', pack: 'extra', mode: 'rig', emotion: 'laugh_big', power: 1.0, body: { bob: -6, tilt: -4 }, ear: 0.7, note: '爆笑' },
    { id: 'angry', pack: 'extra', mode: 'rig', emotion: 'angry', power: 0.95, body: { nod: -3, sway: -2 }, ear: -0.9, note: '怒り' },
    { id: 'angry_big', pack: 'extra', mode: 'rig', emotion: 'angry', power: 1.0, body: { bob: -5, nod: -5 }, ear: -1.0, note: '激怒' },
    { id: 'frustrated', pack: 'extra', mode: 'rig', emotion: 'pout', power: 0.95, body: { tilt: -4, turn: -5 }, ear: -0.6, note: '悔しい' },
    { id: 'head_shake', pack: 'extra', mode: 'rig', emotion: 'confused', power: 0.85, body: { turn: 9, sway: 3 }, ear: -0.3, note: '首振り(正面承認)' },
    { id: 'sad_extra', pack: 'extra', mode: 'passthrough_fallback', emotion: 'sad', power: 1.0, body: { nod: 7 }, ear: -0.8, note: '悲しみ(拡張・遮蔽あり)' },
    { id: 'cry', pack: 'extra', mode: 'rig', emotion: 'cry', power: 1.0, body: { nod: 6, bob: 3 }, ear: -0.9, note: '泣く' },
    { id: 'moved', pack: 'extra', mode: 'rig', emotion: 'tear', power: 0.9, body: { nod: 2, tilt: 2 }, ear: 0.2, note: '感動' },
    { id: 'emotional_silence', pack: 'extra', mode: 'rig', emotion: 'relaxed', power: 0.75, body: { nod: 2 }, ear: -0.1, note: '余韻の沈黙(正面承認)' },
    { id: 'startled', pack: 'extra', mode: 'rig', emotion: 'surprise', power: 1.0, body: { bob: -9, turn: -4 }, ear: 1.0, note: 'びくっ' },
    { id: 'scared_watch', pack: 'extra', mode: 'passthrough_fallback', emotion: 'worry', power: 0.95, body: { bob: 3, tilt: -3 }, ear: -0.7, note: '怖がり鑑賞(遮蔽あり)' },
    { id: 'hide_peek', pack: 'extra', mode: 'passthrough_fallback', emotion: 'shy', power: 0.9, body: { sway: -10 }, ear: 0.4, note: '端から覗く(画面端維持)' },
    { id: 'trembling', pack: 'extra', mode: 'rig', emotion: 'worry', power: 1.0, body: { sway: 2, bob: 2 }, ear: -0.8, note: '震える' },
    { id: 'nervous', pack: 'extra', mode: 'rig', emotion: 'worry', power: 0.8, body: { turn: -4 }, ear: -0.4, note: 'そわそわ(正面承認)' },
    { id: 'curious_lean', pack: 'extra', mode: 'rig', emotion: 'curious', power: 1.0, body: { tilt: 6, bob: -3, turn: 5 }, ear: 0.8, note: '身を乗り出す' },
    { id: 'realization', pack: 'extra', mode: 'rig', emotion: 'surprise_mild', power: 0.95, body: { bob: -5, nod: -3 }, ear: 0.9, note: 'ひらめき' },
    { id: 'explain', pack: 'extra', mode: 'rig', emotion: 'talk_large', power: 0.85, body: { tilt: 3, turn: 3 }, ear: 0.4, note: '説明' },
    { id: 'debate', pack: 'extra', mode: 'passthrough_fallback', emotion: 'serious', power: 0.9, body: { turn: 6 }, ear: 0.3, note: '議論(横顔確認)' },
    { id: 'nod', pack: 'extra', mode: 'rig', emotion: 'happy', power: 0.7, body: { nod: 8 }, ear: 0.3, note: 'うなずき(正面承認)' },
    { id: 'book_react', pack: 'extra', mode: 'passthrough_fallback', emotion: 'curious', power: 0.85, body: { nod: 4 }, ear: 0.4, note: '読書反応(本遮蔽)' },
    { id: 'book_sad', pack: 'extra', mode: 'passthrough_fallback', emotion: 'sad', power: 0.85, body: { nod: 6 }, ear: -0.6, note: '読書・悲(本遮蔽)' },
    { id: 'dance', pack: 'extra', mode: 'rig', emotion: 'happy', power: 0.95, body: { sway: 8, bob: -5, tilt: 5 }, ear: 0.7, note: 'ダンス' },
    { id: 'dance_excited', pack: 'extra', mode: 'rig', emotion: 'excited', power: 1.0, body: { sway: 10, bob: -8, tilt: 6 }, ear: 0.9, note: 'ノリノリダンス' },
    { id: 'music_end', pack: 'extra', mode: 'rig', emotion: 'relaxed', power: 0.85, body: { nod: 3 }, ear: 0.1, note: '演奏後の余韻' },
    { id: 'head_bob', pack: 'extra', mode: 'rig', emotion: 'happy', power: 0.8, body: { nod: 5, bob: -2 }, ear: 0.4, note: 'リズム取り' },
    { id: 'walk_left', pack: 'extra', mode: 'passthrough_fallback', emotion: 'idle', power: 0.6, body: { sway: -8, bob: -3 }, ear: 0.2, note: '左へ歩く(全身ポーズ)' },
    { id: 'sit_down', pack: 'extra', mode: 'rig', emotion: 'relaxed', power: 0.8, body: { bob: 8 }, ear: 0.0, note: '座る' },
    { id: 'stand_up', pack: 'extra', mode: 'rig', emotion: 'idle', power: 0.8, body: { bob: -8 }, ear: 0.3, note: '立ち上がる' },
    { id: 'look_around', pack: 'extra', mode: 'rig', emotion: 'curious', power: 0.85, body: { turn: 10, tilt: 3 }, ear: 0.6, note: '見渡す(正面承認)' },
    { id: 'tea_hot', pack: 'extra', mode: 'passthrough_fallback', emotion: 'surprise_mild', power: 0.9, body: { bob: -4 }, ear: 0.7, note: '熱いお茶(茶器遮蔽)' },
    { id: 'pet_shy', pack: 'extra', mode: 'rig', emotion: 'shy', power: 1.0, body: { tilt: -5, turn: -5 }, ear: 0.5, note: '照れなでなで' },
    { id: 'ticklish', pack: 'extra', mode: 'rig', emotion: 'laugh', power: 0.95, body: { sway: 6, tilt: 6, bob: -4 }, ear: 0.8, note: 'くすぐったい' },
    { id: 'lifted', pack: 'extra', mode: 'passthrough_fallback', emotion: 'surprise', power: 0.9, body: { bob: -10 }, ear: 0.9, note: '持ち上げられ(画面端)' },
    { id: 'clap', pack: 'extra', mode: 'rig', emotion: 'happy', power: 0.95, body: { bob: -4, sway: 2 }, ear: 0.6, note: '拍手' }
  ];
  const ACTION_BY_ID = {};
  ACTIONS_53.forEach(a => { ACTION_BY_ID[a.id] = a; });

  // 36-second Phase 1 co-viewing demo (kept for backward compatibility)
  const COVIEWING_DEMO = [
    { t0: 0.0,  t1: 5.0,  label: '1. 導入・縁側であいさつ', emotion: 'happy', power: 0.75, talk: 0.65, gaze: [0, 0], turn: 0, nod: 2, tilt: 2, ear: 0.4, action: 'nod',
      subtitle: '「あ、もう始まりますね！一緒に観ましょうか」' },
    { t0: 5.0,  t1: 11.0, label: '2. 作品に集中・視線追従', emotion: 'curious', power: 0.95, talk: 0.20, gaze: [5, -2], turn: 6, nod: -1, tilt: 4, ear: 0.7, action: 'curious_lean',
      subtitle: '「おお……この場面、すごく綺麗に描かれてますね」' },
    { t0: 11.0, t1: 15.5, label: '3. 急展開に驚き', emotion: 'surprise', power: 1.00, talk: 0.75, gaze: [2, -3], turn: -3, nod: -5, tilt: -2, ear: 1.0, action: 'startled',
      subtitle: '「えっ！？今の見ました！？びっくりしたぁ！」' },
    { t0: 15.5, t1: 21.5, label: '4. 笑顔で語り合い', emotion: 'laugh', power: 0.95, talk: 0.85, gaze: [-2, 0], turn: -4, nod: 3, tilt: 5, ear: 0.6, action: 'laugh_shoulder',
      subtitle: '「あはは、そこツッコむところですよね！面白いです！」' },
    { t0: 21.5, t1: 26.5, label: '5. むっとツッコミ・振り向き', emotion: 'pout', power: 0.95, talk: 0.70, gaze: [-6, 1], turn: -8, nod: -1, tilt: -5, ear: -0.7, action: 'frustrated',
      subtitle: '「ちょっと、そこで笑うのはひどくないですか〜？」' },
    { t0: 26.5, t1: 31.5, label: '6. しんみり・感動シーン', emotion: 'tear', power: 0.90, talk: 0.30, gaze: [1, 3], turn: 2, nod: 4, tilt: 2, ear: -0.4, action: 'moved',
      subtitle: '「うぅ……こういう静かな別れ、弱いんですよね……」' },
    { t0: 31.5, t1: 36.0, label: '7. 余韻・微笑み', emotion: 'relaxed', power: 0.85, talk: 0.50, gaze: [0, 0], turn: 0, nod: 3, tilt: 3, ear: 0.3, action: 'emotional_silence',
      subtitle: '「いい作品でしたね。また一緒に観ましょうね」' }
  ];

  // ---------------------------------------------------------------------------------------------
  // Phase C: numeric temporal emotion catalog (20 scenarios, 6 phases)
  // ---------------------------------------------------------------------------------------------
  const EMOTION_SPECS = [
    { id: 'joy_small', label: '小さな喜び', family: 'positive', style: 'happy', stylePower: 0.75, valence: 0.55, arousal: 0.45,
      attack: 0.18, peak: 0.15, sustain: 1.20, release: 0.70, afterglow: 0.80, afterglowLevel: 0.25,
      posture: { sway: 0.4, bob: -1.5, tilt: 1.5, turn: 0.3, nod: 0.4, ear: 0.25, gazeX: 0.2, gazeY: 0.0, browLift: 0.6, browAngle: 0.2 } },
    { id: 'joy_big', label: '大きな喜び', family: 'positive', style: 'excited', stylePower: 0.95, valence: 0.85, arousal: 0.80,
      attack: 0.14, peak: 0.20, sustain: 2.00, release: 0.90, afterglow: 1.20, afterglowLevel: 0.30,
      posture: { sway: 1.5, bob: -4.0, tilt: 2.0, turn: 0.5, nod: 0.8, ear: 0.5, gazeX: 0.3, gazeY: -0.2, browLift: 1.0, browAngle: 0.4 } },
    { id: 'comeback_victory', label: '逆転勝利', family: 'positive', style: 'laugh_big', stylePower: 1.0, valence: 0.90, arousal: 0.95,
      attack: 0.10, peak: 0.35, sustain: 2.40, release: 1.00, afterglow: 1.50, afterglowLevel: 0.32,
      posture: { sway: 2.2, bob: -6.0, tilt: 3.0, turn: -1.5, nod: 1.0, ear: 0.7, gazeX: 0.2, gazeY: -1.0, browLift: 1.2, browAngle: 0.6 } },
    { id: 'unexpected_defeat', label: '予想外の敗北', family: 'negative', style: 'sad', stylePower: 0.95, valence: -0.80, arousal: 0.35,
      attack: 0.35, peak: 0.20, sustain: 1.80, release: 1.10, afterglow: 1.40, afterglowLevel: 0.28,
      posture: { sway: -0.4, bob: 2.5, tilt: -2.5, turn: -0.4, nod: 2.5, ear: -0.45, gazeX: -0.4, gazeY: 1.4, browLift: -1.0, browAngle: -1.2 } },
    { id: 'anger', label: '怒り', family: 'negative', style: 'angry', stylePower: 0.92, valence: -0.70, arousal: 0.80,
      attack: 0.12, peak: 0.15, sustain: 1.10, release: 0.80, afterglow: 0.70, afterglowLevel: 0.20,
      posture: { sway: -0.8, bob: -1.2, tilt: 1.0, turn: 0.4, nod: -0.8, ear: -0.3, gazeX: 0.0, gazeY: 0.0, browLift: -0.8, browAngle: 1.5 } },
    { id: 'disappointment', label: '落胆', family: 'negative', style: 'sad', stylePower: 0.75, valence: -0.60, arousal: 0.30,
      attack: 0.45, peak: 0.15, sustain: 1.50, release: 1.00, afterglow: 1.20, afterglowLevel: 0.26,
      posture: { sway: -0.2, bob: 1.5, tilt: -1.5, turn: -0.2, nod: 1.8, ear: -0.35, gazeX: 0.0, gazeY: 1.0, browLift: -0.6, browAngle: -0.8 } },
    { id: 'surprise', label: '驚き', family: 'surprise', style: 'surprise', stylePower: 1.0, valence: 0.10, arousal: 0.90,
      attack: 0.06, peak: 0.18, sustain: 0.45, release: 0.55, afterglow: 0.70, afterglowLevel: 0.22,
      posture: { sway: 0.0, bob: -3.0, tilt: 0.5, turn: -0.4, nod: -0.8, ear: 0.7, gazeX: 0.0, gazeY: -0.8, browLift: 1.2, browAngle: 0.0 } },
    { id: 'tension', label: '緊張', family: 'tension', style: 'serious', stylePower: 0.90, valence: -0.15, arousal: 0.75,
      attack: 0.20, peak: 0.20, sustain: 2.80, release: 0.90, afterglow: 0.80, afterglowLevel: 0.20,
      posture: { sway: -0.2, bob: -1.5, tilt: 0.8, turn: 0.5, nod: -0.5, ear: 0.2, gazeX: 0.0, gazeY: -0.2, browLift: -0.6, browAngle: 1.0 } },
    { id: 'relief', label: '安堵', family: 'calm', style: 'relaxed', stylePower: 0.82, valence: 0.40, arousal: 0.25,
      attack: 0.28, peak: 0.15, sustain: 1.20, release: 0.90, afterglow: 1.10, afterglowLevel: 0.24,
      posture: { sway: 0.3, bob: 1.4, tilt: 0.8, turn: 0.2, nod: 0.8, ear: 0.1, gazeX: 0.0, gazeY: 0.4, browLift: 0.2, browAngle: -0.3 } },
    { id: 'moved', label: '感動', family: 'negative', style: 'tear', stylePower: 0.90, valence: 0.20, arousal: 0.45,
      attack: 0.55, peak: 0.25, sustain: 2.40, release: 1.30, afterglow: 1.80, afterglowLevel: 0.30,
      posture: { sway: 0.2, bob: 0.8, tilt: 1.2, turn: 0.2, nod: 1.8, ear: -0.15, gazeX: 0.0, gazeY: 0.8, browLift: 0.4, browAngle: -0.8 } },
    { id: 'confusion', label: '困惑', family: 'curious', style: 'confused', stylePower: 0.85, valence: -0.10, arousal: 0.45,
      attack: 0.25, peak: 0.15, sustain: 1.30, release: 0.85, afterglow: 0.80, afterglowLevel: 0.22,
      posture: { sway: 0.2, bob: 0.2, tilt: 2.0, turn: 1.5, nod: 0.3, ear: 0.2, gazeX: 1.8, gazeY: 0.6, browLift: 0.8, browAngle: -0.8 } },
    { id: 'curiosity', label: '好奇心', family: 'curious', style: 'curious', stylePower: 0.88, valence: 0.25, arousal: 0.55,
      attack: 0.25, peak: 0.20, sustain: 1.80, release: 0.80, afterglow: 0.90, afterglowLevel: 0.22,
      posture: { sway: 0.3, bob: -1.2, tilt: 2.4, turn: 1.8, nod: 0.2, ear: 0.4, gazeX: 1.5, gazeY: -0.2, browLift: 1.0, browAngle: 0.2 } },
    { id: 'shyness', label: '照れ', family: 'calm', style: 'shy', stylePower: 0.92, valence: 0.10, arousal: 0.45,
      attack: 0.35, peak: 0.18, sustain: 1.20, release: 0.90, afterglow: 1.00, afterglowLevel: 0.24,
      posture: { sway: -0.2, bob: 0.4, tilt: -1.8, turn: -1.2, nod: 0.6, ear: -0.2, gazeX: -2.0, gazeY: 1.0, browLift: 0.3, browAngle: -0.6 } },
    { id: 'suspicion', label: '疑い', family: 'tension', style: 'think', stylePower: 0.86, valence: -0.15, arousal: 0.50,
      attack: 0.30, peak: 0.20, sustain: 1.80, release: 0.90, afterglow: 0.90, afterglowLevel: 0.20,
      posture: { sway: 0.0, bob: 0.2, tilt: 1.2, turn: 0.8, nod: 0.0, ear: 0.15, gazeX: -1.8, gazeY: 0.4, browLift: 0.4, browAngle: 1.0 } },
    { id: 'joke_idea', label: '冗談を思いつく', family: 'positive', style: 'surprise_mild', stylePower: 0.82, valence: 0.50, arousal: 0.70,
      attack: 0.08, peak: 0.15, sustain: 0.35, release: 0.55, afterglow: 0.70, afterglowLevel: 0.20,
      posture: { sway: 0.2, bob: -2.0, tilt: 0.8, turn: 0.3, nod: -0.4, ear: 0.5, gazeX: 0.3, gazeY: -1.0, browLift: 1.4, browAngle: 0.3 } },
    { id: 'mischievous_smile', label: 'いたずらっぽい笑顔', family: 'positive', style: 'smug', stylePower: 0.90, valence: 0.45, arousal: 0.50,
      attack: 0.30, peak: 0.20, sustain: 1.60, release: 0.85, afterglow: 1.00, afterglowLevel: 0.24,
      posture: { sway: 0.4, bob: -0.4, tilt: 1.8, turn: 0.8, nod: 0.2, ear: 0.35, gazeX: 1.8, gazeY: 0.0, browLift: 0.8, browAngle: 0.8 } },
    { id: 'exasperated', label: '呆れた反応', family: 'tension', style: 'pout', stylePower: 0.90, valence: -0.30, arousal: 0.50,
      attack: 0.20, peak: 0.15, sustain: 1.20, release: 0.80, afterglow: 0.80, afterglowLevel: 0.20,
      posture: { sway: -0.2, bob: 0.3, tilt: -1.5, turn: -1.2, nod: 0.6, ear: -0.25, gazeX: -1.2, gazeY: 0.2, browLift: -0.4, browAngle: 0.6 } },
    { id: 'prediction_miss', label: '過去の予想が外れた反応', family: 'negative', style: 'confused', stylePower: 0.90, valence: -0.25, arousal: 0.55,
      attack: 0.14, peak: 0.18, sustain: 1.10, release: 0.95, afterglow: 1.00, afterglowLevel: 0.24,
      posture: { sway: -0.2, bob: 0.8, tilt: -1.2, turn: -0.8, nod: 0.5, ear: -0.2, gazeX: -1.5, gazeY: 0.6, browLift: 1.0, browAngle: -1.0 } },
    { id: 'focus', label: '集中', family: 'calm', style: 'focus', stylePower: 0.90, valence: 0.10, arousal: 0.30,
      attack: 0.45, peak: 0.25, sustain: 3.20, release: 1.00, afterglow: 1.00, afterglowLevel: 0.22,
      posture: { sway: 0.0, bob: -1.2, tilt: 0.6, turn: 0.0, nod: -0.3, ear: 0.15, gazeX: 0.0, gazeY: 0.2, browLift: -0.4, browAngle: 0.6 } },
    { id: 'quiet_empathy', label: '静かな共感', family: 'calm', style: 'relaxed', stylePower: 0.80, valence: 0.25, arousal: 0.25,
      attack: 0.65, peak: 0.25, sustain: 3.00, release: 1.40, afterglow: 1.60, afterglowLevel: 0.26,
      posture: { sway: 0.2, bob: 0.9, tilt: 1.0, turn: 0.2, nod: 1.3, ear: -0.1, gazeX: 0.4, gazeY: 0.7, browLift: 0.2, browAngle: -0.5 } }
  ];
  const EMOTION_BY_ID = {};
  EMOTION_SPECS.forEach(s => { EMOTION_BY_ID[s.id] = s; });

  // ---------------------------------------------------------------------------------------------
  // Phase D: non-verbal humor / tsukkomi routines (pre / during / post)
  // All offsets are additive on existing 8-channel rig; no new art is bundled.
  // ---------------------------------------------------------------------------------------------
  const HUMOR_ROUTINES = [
    { id: 'side_glance_pause', label: '一瞬の沈黙からの横目', pre: 0.45, during: 0.65, post: 0.55,
      styleNote: 'existing face/eyes/gaze/brow/ear/body only',
      needsNewArt: '手を腰に当てる/人差し指を立てる等の腕ポーズや「…」吹き出しは新規原画が必要',
      steps: [
        { t0: 0.00, t1: 0.34, style: 'idle', stylePower: 0.35, amplitude: 0.45, browLift: -0.2, sway: 0.0 },
        { t0: 0.28, t1: 1.08, style: 'smug', stylePower: 0.55, gazeX: -4.8, gazeY: 0.4, browLift: 1.8, browAngle: 0.8, tilt: 2.6, turn: 1.2, ear: 0.25 },
        { t0: 1.00, t1: 1.65, style: 'relaxed', stylePower: 0.35, gazeX: -1.8, browLift: 0.5, tilt: 0.8 }
      ] },
    { id: 'exasperated_shake', label: '呆れた顔と小さな首振り', pre: 0.20, during: 0.95, post: 0.75,
      styleNote: 'pout + head-shake oscillation + brow', needsNewArt: '肩をすくめる/ため息マークは新規原画が必要',
      steps: [
        { t0: 0.12, t1: 1.32, style: 'pout', stylePower: 0.85, tilt: -2.0, browLift: -0.5, browAngle: 0.7, ear: -0.25 },
        { t0: 0.16, t1: 0.50, turn: -3.5, nod: -0.4 },
        { t0: 0.40, t1: 0.75, turn: 3.5, nod: 0.3 },
        { t0: 0.65, t1: 1.08, turn: -2.5 },
        { t0: 1.00, t1: 1.72, style: 'relaxed', stylePower: 0.35, tilt: -0.8 }
      ] },
    { id: 'frozen_fail', label: '予想外の失敗で固まる', pre: 0.08, during: 0.62, post: 0.75,
      styleNote: 'surprise freeze -> worry recovery', needsNewArt: '全身の硬直ポーズや漫画的「ガーン」背景は新規原画が必要',
      steps: [
        { t0: 0.00, t1: 0.70, style: 'surprise', stylePower: 0.90, bob: -2.5, tilt: -0.8, browLift: 1.5, gazeY: -0.7, ear: 0.6 },
        { t0: 0.62, t1: 1.40, style: 'worry', stylePower: 0.55, bob: 0.5, browLift: 0.2, ear: -0.2, tilt: 0.4 }
      ] },
    { id: 'look_away_laugh', label: '視線を外してから笑う', pre: 0.35, during: 0.90, post: 0.75,
      styleNote: 'shy/smug gaze-away -> laugh bounce', needsNewArt: '口元を隠す手や肩を揺らす腕の動きは新規原画が必要',
      steps: [
        { t0: 0.00, t1: 0.55, style: 'shy', stylePower: 0.60, gazeX: -3.5, gazeY: 0.6, tilt: -1.5, turn: -0.8 },
        { t0: 0.45, t1: 0.98, style: 'smug', stylePower: 0.50, gazeX: -3.0, tilt: -0.5 },
        { t0: 0.78, t1: 1.68, style: 'laugh', stylePower: 0.95, bob: -1.8, sway: 1.2, tilt: 1.4, browLift: 0.8, ear: 0.4, nod: 0.4 },
        { t0: 1.50, t1: 2.00, style: 'happy', stylePower: 0.50, tilt: 0.6 }
      ] },
    { id: 'idea_spark', label: '思いついた瞬間に表情が変わる', pre: 0.12, during: 0.40, post: 0.48,
      styleNote: 'surprise_mild brow lift -> small smile', needsNewArt: '電球アイコンや指を鳴らす手の原画は新規が必要',
      steps: [
        { t0: 0.00, t1: 0.48, style: 'surprise_mild', stylePower: 0.85, bob: -2.4, browLift: 1.6, gazeY: -1.0, ear: 0.55, tilt: 0.4 },
        { t0: 0.34, t1: 0.98, style: 'happy', stylePower: 0.60, bob: -0.6, browLift: 0.7, tilt: 0.8 }
      ] },
    { id: 'smug_pride', label: '得意げな表情', pre: 0.20, during: 0.85, post: 0.75,
      styleNote: 'smug + one-sided brow / tiny nod', needsNewArt: '腕組みや胸を張る全身ポーズは新規原画が必要',
      steps: [
        { t0: 0.14, t1: 1.36, style: 'smug', stylePower: 0.90, tilt: 1.8, turn: 0.8, nod: -1.2, browLift: 0.8, gazeX: 1.5, ear: 0.35 },
        { t0: 1.20, t1: 1.80, style: 'relaxed', stylePower: 0.35, tilt: 0.6 }
      ] },
    { id: 'wry_chuckle', label: '冗談を言った後の含み笑い', pre: 0.15, during: 0.80, post: 0.65,
      styleNote: 'smug -> restrained laugh + shoulder bob', needsNewArt: '肩を震わせる腕・口元を隠す手は新規原画が必要',
      steps: [
        { t0: 0.00, t1: 0.52, style: 'smug', stylePower: 0.55, tilt: 1.0, gazeX: 1.0 },
        { t0: 0.36, t1: 1.16, style: 'laugh', stylePower: 0.65, bob: -1.2, sway: 1.0, nod: 1.2, browLift: 0.6, ear: 0.3, tilt: 0.8 },
        { t0: 1.05, t1: 1.60, style: 'happy', stylePower: 0.40 }
      ] },
    { id: 'silent_tsukkomi', label: '言葉を使わないツッコミ', pre: 0.22, during: 0.78, post: 0.65,
      styleNote: 'pout + side gaze + small head shake (no speech required)', needsNewArt: '手刀ツッコミ・指差し・呆れマークは新規原画が必要',
      steps: [
        { t0: 0.10, t1: 1.35, style: 'pout', stylePower: 0.82, gazeX: -3.0, tilt: -1.5, browAngle: 0.8, browLift: -0.4, ear: -0.3 },
        { t0: 0.18, t1: 0.52, turn: -2.8, nod: -0.6 },
        { t0: 0.44, t1: 0.78, turn: 2.8, nod: 0.4 },
        { t0: 0.70, t1: 1.02, turn: -2.0 },
        { t0: 1.05, t1: 1.65, style: 'relaxed', stylePower: 0.35, tilt: -0.4 }
      ] },
    { id: 'awkward_pause', label: '予想が外れた際の気まずさ', pre: 0.25, during: 0.95, post: 0.80,
      styleNote: 'confused -> worry gaze-away + small shrink', needsNewArt: '後ろ頭を掻く手・冷や汗マークは新規原画が必要',
      steps: [
        { t0: 0.00, t1: 0.45, style: 'confused', stylePower: 0.60, gazeX: -1.5, tilt: -0.8 },
        { t0: 0.30, t1: 1.25, style: 'worry', stylePower: 0.80, gazeY: 1.2, gazeX: -2.2, tilt: -1.8, bob: 0.8, browLift: 0.6, browAngle: -0.8, ear: -0.25 },
        { t0: 1.10, t1: 2.00, style: 'shy', stylePower: 0.35, gazeX: -1.0, tilt: -0.6 }
      ] },
    { id: 'inside_joke_smile', label: '内輪ネタを思い出したような微笑み', pre: 0.30, during: 0.95, post: 0.85,
      styleNote: 'relaxed -> soft happy + gaze aside/up + gentle nod', needsNewArt: 'くすっと笑う口元を隠す手は新規原画が必要',
      steps: [
        { t0: 0.00, t1: 0.40, style: 'relaxed', stylePower: 0.40, gazeY: -0.8, tilt: 1.0 },
        { t0: 0.26, t1: 1.52, style: 'happy', stylePower: 0.58, gazeX: 1.8, gazeY: -0.8, tilt: 1.4, nod: 0.8, browLift: 0.6, ear: 0.25 },
        { t0: 1.40, t1: 2.10, style: 'relaxed', stylePower: 0.35, tilt: 0.6 }
      ] }
  ];
  const HUMOR_BY_ID = {};
  HUMOR_ROUTINES.forEach(r => { HUMOR_BY_ID[r.id] = r; });

  // ---------------------------------------------------------------------------------------------
  // Phase E: four co-viewing scenarios (used by HTML preview and the headless demo capture)
  // ---------------------------------------------------------------------------------------------
  const DEMO_SCENARIOS = [
    {
      id: 'game_coplay', title: 'A. ゲーム共同プレイ', duration: 38.0, background: '#171522', accent: '#7dd3fc',
      scenes: [
        { start: 0.0, end: 4.5, label: '通常プレイ' },
        { start: 4.5, end: 9.5, label: '緊迫' },
        { start: 9.5, end: 14.0, label: 'ピンチ' },
        { start: 14.0, end: 19.0, label: '無謀な行動へのツッコミ' },
        { start: 19.0, end: 23.0, label: '逆転への手応え' },
        { start: 23.0, end: 30.5, label: '逆転勝利' },
        { start: 30.5, end: 38.0, label: '喜びの余韻' }
      ],
      lines: [
        { start: 0.5, end: 4.0, text: '「いい調子ですね。落ち着いていきましょう」', talk: 0.55 },
        { start: 5.0, end: 9.2, text: '「このボス、なかなか手強いですね…」', talk: 0.35 },
        { start: 10.2, end: 13.6, text: '「あっ、危ない！避けてください！」', talk: 0.85 },
        { start: 14.6, end: 18.6, text: '「ええっ、そこで突っ込むんですか！？」', talk: 0.9 },
        { start: 19.6, end: 22.6, text: '「まだ終わりませんよ…落ち着いて」', talk: 0.45 },
        { start: 23.6, end: 29.8, text: '「やったー！逆転です！すごいすごい！」', talk: 0.95 },
        { start: 31.2, end: 36.8, text: '「本当に、かっこよかったです…」', talk: 0.4 }
      ],
      events: [
        { t: 0.0, type: 'manual', style: 'relaxed', power: 0.55 },
        { t: 0.3, type: 'action', id: 'idle_alive' },
        { t: 4.5, type: 'emotion', spec: 'tension', intensity: 0.85, durationScale: 1.0 },
        { t: 5.0, type: 'action', id: 'tense' },
        { t: 9.6, type: 'emotion', spec: 'tension', intensity: 1.0, durationScale: 1.05 },
        { t: 10.2, type: 'emergency', style: 'surprise', power: 0.9, duration: 0.85, recovery: 0.7 },
        { t: 10.4, type: 'action', id: 'trembling' },
        { t: 13.4, type: 'emotion', spec: 'exasperated', intensity: 0.95, durationScale: 1.0 },
        { t: 14.2, type: 'humor', id: 'exasperated_shake', amplitude: 1.0 },
        { t: 14.7, type: 'action', id: 'frustrated' },
        { t: 19.0, type: 'emotion', spec: 'tension', intensity: 0.9, durationScale: 1.0 },
        { t: 19.5, type: 'action', id: 'curious_lean' },
        { t: 21.6, type: 'humor', id: 'smug_pride', amplitude: 0.55 },
        { t: 23.0, type: 'emotion', spec: 'comeback_victory', intensity: 1.0, durationScale: 1.0 },
        { t: 23.2, type: 'action', id: 'victory_comeback' },
        { t: 25.6, type: 'stage', x: 0, y: -3, scale: 1.035 },
        { t: 27.0, type: 'humor', id: 'idea_spark', amplitude: 1.0 },
        { t: 30.5, type: 'emotion', spec: 'joy_small', intensity: 0.85, durationScale: 1.25 },
        { t: 31.0, type: 'action', id: 'clap' },
        { t: 33.0, type: 'stage', x: 0, y: 0, scale: 1.0 },
        { t: 35.0, type: 'action', id: 'laugh_shoulder' }
      ]
    },
    {
      id: 'anime_coview', title: 'B. アニメ共同鑑賞', duration: 40.0, background: '#141923', accent: '#e879a0',
      scenes: [
        { start: 0.0, end: 5.0, label: '静かな鑑賞' },
        { start: 5.0, end: 10.5, label: '人物への関心' },
        { start: 10.5, end: 16.0, label: '伏線に気づく' },
        { start: 16.0, end: 21.0, label: '疑い' },
        { start: 21.0, end: 27.5, label: '予想外の展開' },
        { start: 27.5, end: 34.5, label: '感動' },
        { start: 34.5, end: 40.0, label: '余韻' }
      ],
      lines: [
        { start: 0.8, end: 4.4, text: '「静かな始まりですね…」', talk: 0.3 },
        { start: 5.4, end: 10.0, text: '「この人、何か秘密がありそうですね」', talk: 0.5 },
        { start: 10.8, end: 15.3, text: '「あれ、さっきの場面と同じものが…」', talk: 0.5 },
        { start: 16.4, end: 20.4, text: '「もしかして、あの人の仕業ですか？」', talk: 0.45 },
        { start: 21.4, end: 26.8, text: '「えっ！？そんなはずじゃ…！」', talk: 0.8 },
        { start: 28.2, end: 33.6, text: '「……そういうことだったんですね」', talk: 0.35 },
        { start: 35.0, end: 39.2, text: '「いいお話でしたね。一緒に観られてよかった」', talk: 0.35 }
      ],
      events: [
        { t: 0.0, type: 'manual', style: 'relaxed', power: 0.45 },
        { t: 0.4, type: 'action', id: 'idle_alive' },
        { t: 5.0, type: 'emotion', spec: 'curiosity', intensity: 0.9, durationScale: 1.0 },
        { t: 5.4, type: 'action', id: 'curious_lean' },
        { t: 10.5, type: 'emotion', spec: 'suspicion', intensity: 0.8, durationScale: 1.0 },
        { t: 11.0, type: 'humor', id: 'idea_spark', amplitude: 0.55 },
        { t: 12.4, type: 'action', id: 'nod' },
        { t: 16.0, type: 'emotion', spec: 'suspicion', intensity: 0.95, durationScale: 1.1 },
        { t: 16.8, type: 'action', id: 'look_around' },
        { t: 19.0, type: 'humor', id: 'side_glance_pause', amplitude: 0.55 },
        { t: 21.2, type: 'emergency', style: 'surprise', power: 1.0, duration: 0.95, recovery: 0.85 },
        { t: 21.4, type: 'action', id: 'startled' },
        { t: 22.6, type: 'emotion', spec: 'surprise', intensity: 0.8, durationScale: 0.9 },
        { t: 27.5, type: 'emotion', spec: 'moved', intensity: 0.95, durationScale: 1.15 },
        { t: 27.8, type: 'action', id: 'moved' },
        { t: 30.8, type: 'humor', id: 'inside_joke_smile', amplitude: 0.55 },
        { t: 34.5, type: 'emotion', spec: 'quiet_empathy', intensity: 0.8, durationScale: 1.3 },
        { t: 34.8, type: 'action', id: 'emotional_silence' },
        { t: 38.0, type: 'stage', x: 0, y: 0, scale: 1.0 }
      ]
    },
    {
      id: 'study_focus', title: 'C. 勉強共同体験', duration: 38.0, background: '#151b18', accent: '#a7f3d0',
      scenes: [
        { start: 0.0, end: 6.0, label: '読書中の静かな見守り' },
        { start: 6.0, end: 13.0, label: '集中' },
        { start: 13.0, end: 19.0, label: '問題を解けず困惑' },
        { start: 19.0, end: 24.0, label: '理解した瞬間の喜び' },
        { start: 24.0, end: 30.0, label: '励まし' },
        { start: 30.0, end: 38.0, label: '再び静かな状態へ復帰' }
      ],
      lines: [
        { start: 0.8, end: 5.2, text: '「静かに見守っていますね。いい集中です」', talk: 0.25 },
        { start: 6.5, end: 12.4, text: '「その調子です。焦らなくて大丈夫ですよ」', talk: 0.3 },
        { start: 13.6, end: 18.4, text: '「うーん、ここは少し難しいところですね」', talk: 0.45 },
        { start: 19.4, end: 23.4, text: '「あっ、そういうことか！」', talk: 0.8 },
        { start: 24.4, end: 29.4, text: '「すごい、ひらめきましたね！」', talk: 0.8 },
        { start: 30.8, end: 37.0, text: '「ゆっくりで大丈夫ですよ。一緒に続けましょう」', talk: 0.3 }
      ],
      events: [
        { t: 0.0, type: 'manual', style: 'relaxed', power: 0.5 },
        { t: 0.4, type: 'action', id: 'idle_alive' },
        { t: 3.0, type: 'action', id: 'book_react' },
        { t: 6.0, type: 'emotion', spec: 'focus', intensity: 0.9, durationScale: 1.0 },
        { t: 6.4, type: 'action', id: 'read' },
        { t: 10.0, type: 'action', id: 'nod' },
        { t: 13.0, type: 'emotion', spec: 'confusion', intensity: 0.9, durationScale: 1.0 },
        { t: 13.5, type: 'action', id: 'nervous' },
        { t: 15.6, type: 'humor', id: 'awkward_pause', amplitude: 0.55 },
        { t: 19.0, type: 'emotion', spec: 'joy_big', intensity: 0.9, durationScale: 0.85 },
        { t: 19.3, type: 'humor', id: 'idea_spark', amplitude: 1.0 },
        { t: 20.2, type: 'action', id: 'realization' },
        { t: 24.0, type: 'emotion', spec: 'joy_small', intensity: 0.9, durationScale: 1.25 },
        { t: 24.3, type: 'action', id: 'clap' },
        { t: 26.5, type: 'action', id: 'nod' },
        { t: 30.0, type: 'emotion', spec: 'quiet_empathy', intensity: 0.85, durationScale: 1.3 },
        { t: 30.3, type: 'action', id: 'rest' },
        { t: 34.0, type: 'action', id: 'emotional_silence' }
      ]
    },
    {
      id: 'humor_inside_joke', title: 'D. ユーモア・内輪ネタ', duration: 34.0, background: '#1d1722', accent: '#fbbf24',
      scenes: [
        { start: 0.0, end: 4.5, label: 'ユーザーの失敗' },
        { start: 4.5, end: 7.5, label: '一瞬の間' },
        { start: 7.5, end: 12.5, label: '呆れ' },
        { start: 12.5, end: 17.5, label: 'ツッコミ' },
        { start: 17.5, end: 24.0, label: '笑顔' },
        { start: 24.0, end: 29.0, label: '内輪ネタの微笑み' },
        { start: 29.0, end: 34.0, label: '平常状態への復帰' }
      ],
      lines: [
        { start: 0.5, end: 4.0, text: '「あれ？大丈夫ですか？」', talk: 0.45 },
        { start: 7.8, end: 12.0, text: '「もう、何やってるんですか〜」', talk: 0.55 },
        { start: 12.8, end: 17.0, text: '「そこは押しちゃダメですってば！」', talk: 0.8 },
        { start: 17.9, end: 23.2, text: '「あはは、でも面白かったから許します」', talk: 0.85 },
        { start: 24.5, end: 28.6, text: '「前に似たようなことありましたね」', talk: 0.4 },
        { start: 29.6, end: 33.2, text: '「さあ、続きをやりましょうか」', talk: 0.4 }
      ],
      events: [
        { t: 0.0, type: 'manual', style: 'relaxed', power: 0.55 },
        { t: 0.3, type: 'action', id: 'idle_alive' },
        { t: 4.2, type: 'emergency', style: 'surprise', power: 0.6, duration: 0.55, recovery: 0.55 },
        { t: 4.5, type: 'humor', id: 'side_glance_pause', amplitude: 0.55 },
        { t: 7.5, type: 'emotion', spec: 'exasperated', intensity: 0.9, durationScale: 1.0 },
        { t: 7.8, type: 'humor', id: 'exasperated_shake', amplitude: 1.05 },
        { t: 8.4, type: 'action', id: 'frustrated' },
        { t: 12.5, type: 'emotion', spec: 'exasperated', intensity: 0.95, durationScale: 0.9 },
        { t: 12.7, type: 'humor', id: 'silent_tsukkomi', amplitude: 1.0 },
        { t: 13.0, type: 'action', id: 'head_shake' },
        { t: 17.5, type: 'humor', id: 'look_away_laugh', amplitude: 1.0 },
        { t: 18.2, type: 'emotion', spec: 'joy_big', intensity: 0.8, durationScale: 1.0 },
        { t: 18.6, type: 'action', id: 'laugh_shoulder' },
        { t: 24.0, type: 'emotion', spec: 'joy_small', intensity: 0.7, durationScale: 1.0 },
        { t: 24.2, type: 'humor', id: 'inside_joke_smile', amplitude: 0.55 },
        { t: 27.0, type: 'humor', id: 'wry_chuckle', amplitude: 0.55 },
        { t: 29.0, type: 'manual', style: 'relaxed', power: 0.55 },
        { t: 29.2, type: 'action', id: 'emotional_silence' },
        { t: 31.5, type: 'stage', x: 0, y: 0, scale: 1.0 }
      ]
    }
  ];
  const SCENARIO_BY_ID = {};
  DEMO_SCENARIOS.forEach(s => { SCENARIO_BY_ID[s.id] = s; });

  const PRIORITY = { EMERGENCY: 100, ROUTINE: 55, EMOTION: 50, ACTION: 40, AMBIENT: 10 };
  const STYLE_KEYS = Object.keys(STYLES);
  const STYLE_BOUNDS = STYLES.idle.map((_, i) => {
    const vals = STYLE_KEYS.map(k => STYLES[k][i]);
    const lo = Math.min(...vals), hi = Math.max(...vals);
    const pad = Math.max(0.05, (hi - lo) * 0.12);
    return [lo - pad, hi + pad];
  });

  // ---------------------------------------------------------------------------------------------
  // deterministic helpers (same algorithms are mirrored in Java)
  // ---------------------------------------------------------------------------------------------
  function clamp(v, lo, hi) { return v < lo ? lo : v > hi ? hi : v; }
  function lerp(a, b, t) { return a + (b - a) * t; }
  function smoothstep(t) { t = clamp(t, 0, 1); return t * t * (3 - 2 * t); }
  function easeOutCubic(t) { t = clamp(t, 0, 1); const u = 1 - t; return 1 - u * u * u; }
  function finite(v, fallback = 0) { return Number.isFinite(v) ? v : fallback; }
  function hash32(text, seed) {
    let h = (seed >>> 0) || 0x811c9dc5;
    for (let i = 0; i < text.length; i++) {
      h ^= text.charCodeAt(i);
      h = Math.imul(h, 0x01000193) >>> 0;
    }
    return h >>> 0;
  }
  function hashUnit(text, seed) { return (hash32(text, seed) % 100000) / 100000; }
  function lerpVec(a, b, t) { return a.map((v, i) => lerp(v, b[i], t)); }
  function styleVec(name) { return STYLES[name] || STYLES.idle; }
  function blendStyleTarget(idle, emotionVec, routine) {
    // routine = {influence, vec} or null
    let out = emotionVec.slice();
    if (routine && routine.influence > 0.001) {
      const w = clamp(routine.influence, 0, 1);
      for (let i = 0; i < out.length; i++) out[i] = lerp(emotionVec[i], routine.vec[i], w);
    }
    for (let i = 0; i < out.length; i++) out[i] = clamp(out[i], STYLE_BOUNDS[i][0], STYLE_BOUNDS[i][1]);
    return out;
  }
  function variationParams(actionId, variation) {
    const v = (variation == null ? 1 : variation) | 0;
    const u = [
      hashUnit(actionId + ':' + v + ':amp', 0x1234567),
      hashUnit(actionId + ':' + v + ':time', 0x2345678),
      hashUnit(actionId + ':' + v + ':side', 0x3456789),
      hashUnit(actionId + ':' + v + ':tilt', 0x456789a),
      hashUnit(actionId + ':' + v + ':gaze', 0x56789ab),
      hashUnit(actionId + ':' + v + ':dur', 0x6789abc)
    ];
    return {
      amplitude: 0.88 + 0.24 * u[0],
      timeScale: 0.90 + 0.20 * u[1],
      sideBias: (u[2] * 2 - 1) * 0.18,
      tiltBias: (u[3] * 2 - 1) * 0.15,
      gazeBias: (u[4] * 2 - 1) * 0.12,
      durationScale: 0.92 + 0.16 * u[5],
      variation: v
    };
  }
  function actionProfile(actionId, def, params) {
    let hold = 0.95;
    if (['nod', 'blink'].includes(actionId)) hold = 0.42;
    else if (['startled', 'surprise', 'realization', 'pet', 'ticklish'].includes(actionId)) hold = 0.60;
    else if (['laugh_hard', 'victory_comeback', 'victory_double_jump', 'cry', 'dance', 'dance_excited', 'laugh_shoulder'].includes(actionId)) hold = 1.65;
    else if (['moved', 'emotional_silence', 'sad', 'sad_extra', 'book_react', 'book_sad'].includes(actionId)) hold = 1.45;
    else hold = 0.70 + 0.45 * (def.power || 0.8);
    const attack = 0.13 * params.timeScale;
    const release = 0.36 * params.timeScale;
    const afterglowSec = 0.75 * params.timeScale;
    return { attack, hold: hold * params.durationScale * params.timeScale, release, afterglowSec, total: attack + hold * params.durationScale * params.timeScale + release };
  }

  // ---------------------------------------------------------------------------------------------
  // Spring
  // ---------------------------------------------------------------------------------------------
  class Spring {
    constructor(v = 0, stiffness = 95, damping = 14) {
      this.v = v; this.vel = 0; this.target = v; this.k = stiffness; this.d = damping;
    }
    step(dt) {
      const f = (this.target - this.v) * this.k - this.vel * this.d;
      this.vel += f * dt;
      this.v += this.vel * dt;
      if (!Number.isFinite(this.v) || !Number.isFinite(this.vel)) { this.v = finite(this.target, 0); this.vel = 0; }
      return this.v;
    }
  }

  // ---------------------------------------------------------------------------------------------
  // EmotionDynamics: 6-phase temporal episodes + residue modulated reactions
  // ---------------------------------------------------------------------------------------------
  class EmotionDynamics {
    constructor() {
      this.active = null; // {spec, start, intensityScale, durationScale}
      this.lastSpecId = '';
      this.residue = { positive: 0, negative: 0, tension: 0, surprise: 0, calm: 0 };
      this.residueDecay = { positive: 10, negative: 12, tension: 9, surprise: 5, calm: 14 };
      this.lastReactionScale = 1.0;
    }
    clear() { this.active = null; }
    isActive() { return this.active !== null; }
    trigger(specId, now, intensityScale = 1.0, durationScale = 1.0) {
      const spec = EMOTION_BY_ID[specId];
      if (!spec) return null;
      const is = clamp(finite(intensityScale, 1), 0.05, 1.5);
      const ds = clamp(finite(durationScale, 1), 0.25, 3.0);
      this.active = { spec, start: finite(now, 0), intensityScale: is, durationScale: ds };
      this.lastSpecId = spec.id;
      const fam = spec.family;
      if (Object.prototype.hasOwnProperty.call(this.residue, fam)) {
        this.residue[fam] = clamp(this.residue[fam] + 0.55 * is, 0, 1);
      }
      return spec;
    }
    triggerFromOcc(intensity, valence, arousal, expectationGap, payoff, hit, miss, correction, now) {
      const i = clamp(finite(intensity, 0), 0, 1);
      const v = clamp(finite(valence, 0), -1, 1);
      const a = clamp(finite(arousal, 0), 0, 1);
      const g = clamp(finite(expectationGap, 0), 0, 1);
      let id;
      if (correction) id = 'surprise';
      else if (payoff) id = v < -0.15 ? 'moved' : (a >= 0.65 || i >= 0.75 ? 'comeback_victory' : 'joy_big');
      else if (hit) id = (v >= 0.2 ? 'joy_big' : 'relief');
      else if (miss) id = 'prediction_miss';
      else if (v <= -0.4 && a >= 0.55) id = 'anger';
      else if (v <= -0.25) id = i >= 0.65 ? 'unexpected_defeat' : 'disappointment';
      else if (v >= 0.45 && a >= 0.65) id = 'joy_big';
      else if (g >= 0.6 && a >= 0.55) id = 'surprise';
      else if (g >= 0.5) id = 'confusion';
      else if (a >= 0.7 && i >= 0.55) id = 'surprise';
      else if (v >= 0.2) id = 'joy_small';
      else if (i <= 0.35 && a <= 0.45) id = 'focus';
      else id = 'curiosity';
      this.trigger(id, now, 0.75 + 0.35 * i, 1.0);
      return id;
    }
    step(dt) {
      dt = clamp(finite(dt, 0), 0, 0.1);
      for (const k of Object.keys(this.residue)) {
        this.residue[k] = clamp(this.residue[k] * Math.exp(-dt / this.residueDecay[k]), 0, 1);
        if (this.residue[k] < 0.0005) this.residue[k] = 0;
      }
    }
    evaluate(now) {
      const ep = this.active;
      if (!ep) {
        return { active: false, done: true, phase: 'baseline', specId: '', style: 'idle', weight: 0, stylePower: 0,
          effectivePower: 0, intensity: 0, valence: 0, arousal: 0, afterglow: 0, localTime: 0, totalDuration: 0, spec: null };
      }
      const s = ep.spec;
      const a = s.attack, p = s.peak, su = s.sustain, r = s.release, ag = s.afterglow;
      const total = (a + p + su + r + ag) * ep.durationScale;
      const nowVal = finite(now, 0);
      if (nowVal < ep.start) {
        return { active: false, done: false, phase: 'baseline', specId: s.id, style: 'idle', weight: 0, stylePower: 0,
          effectivePower: 0, intensity: 0, valence: 0, arousal: 0, afterglow: 0, localTime: 0, totalDuration: total, spec: s, intensityScale: ep.intensityScale };
      }
      const local = Math.max(0, nowVal - ep.start);
      if (local >= total) {
        this.active = null;
        return { active: false, done: true, phase: 'baseline', specId: s.id, style: 'idle', weight: 0, stylePower: 0,
          effectivePower: 0, intensity: 0, valence: 0, arousal: 0, afterglow: 0, localTime: total, totalDuration: total, spec: s };
      }
      let phase, w, afterglow = 0;
      if (local < a * ep.durationScale) {
        phase = 'onset'; w = easeOutCubic(local / (a * ep.durationScale));
      } else if (local < (a + p) * ep.durationScale) {
        phase = 'peak'; w = 1.0;
      } else if (local < (a + p + su) * ep.durationScale) {
        phase = 'sustain';
        const u = (local - (a + p) * ep.durationScale) / (su * ep.durationScale);
        w = lerp(1.0, 0.82, smoothstep(u));
      } else if (local < (a + p + su + r) * ep.durationScale) {
        phase = 'release';
        const u = (local - (a + p + su) * ep.durationScale) / (r * ep.durationScale);
        w = lerp(0.82, s.afterglowLevel, smoothstep(u));
        afterglow = w / Math.max(0.001, s.afterglowLevel);
      } else {
        phase = 'afterglow';
        const u = (local - (a + p + su + r) * ep.durationScale) / (ag * ep.durationScale);
        w = s.afterglowLevel * (1 - smoothstep(u));
        afterglow = 1 - smoothstep(u);
      }
      const stylePower = clamp(s.stylePower * w, 0, 1.2);
      return {
        active: true, done: false, phase, specId: s.id, style: s.style, weight: w, stylePower,
        effectivePower: clamp(s.stylePower * ep.intensityScale * w, 0, 1.5),
        intensity: clamp(ep.intensityScale * w, 0, 1.5), valence: s.valence, arousal: s.arousal,
        afterglow, localTime: local, totalDuration: total, spec: s, intensityScale: ep.intensityScale
      };
    }
    reactionScale(actionId, def) {
      const emo = def && def.emotion ? def.emotion : '';
      const r = this.residue;
      let scale = 1.0;
      if (['happy', 'laugh', 'laugh_big', 'excited'].includes(emo)) {
        scale += 0.18 * r.positive - 0.22 * r.negative - 0.08 * r.tension;
      } else if (['surprise', 'worry', 'serious'].includes(emo)) {
        scale += 0.12 * r.tension + 0.06 * r.positive - 0.05 * r.negative;
      } else if (['sad', 'tear', 'relaxed', 'sleep'].includes(emo)) {
        scale += 0.10 * r.negative + 0.04 * r.calm - 0.08 * r.positive;
      } else {
        scale += 0.05 * r.positive + 0.04 * r.calm;
      }
      this.lastReactionScale = clamp(scale, 0.65, 1.25);
      return this.lastReactionScale;
    }
  }

  // ---------------------------------------------------------------------------------------------
  // CharacterAnimationEngine
  // ---------------------------------------------------------------------------------------------
  class CharacterAnimationEngine {
    constructor(artMap, options = {}) {
      this.art = artMap || {};
      this.time = 0;
      this.paused = false;
      this.stopped = false;
      this.lowPower = false;
      this.faceCanvas = null;
      this.faceCtx = null;

      // 1. Emotion (manual + dynamics)
      this.emotion = 'idle';
      this.emotionPower = 1.0;
      this.manualEmotion = true;
      this.dynamics = new EmotionDynamics();
      this.styleSprings = STYLES.idle.map(v => new Spring(v, 70, 13));
      this.styleTargetVector = STYLES.idle.slice();

      // 2. Blink / natural timing
      this.autoBlink = true;
      this.blinkTimer = 2.4;
      this.blinkProgress = 0;
      this.manualBlink = 0;
      this.blinkMode = 'auto';
      this.blinkSeed = options.blinkSeed == null ? 0x51ed270b : (options.blinkSeed >>> 0);
      this.blinkRngState = this.blinkSeed >>> 0;
      this.blinkCount = 0;
      this.doubleBlinkPending = 0;
      this.blinkIntervalLast = 0;
      this.blinkFreeze = 0;
      this.blinkDuration = 0.15;

      // 3. Lip-sync
      this.talkLevel = 0;
      this.talkOpen = new Spring(0, 140, 16);
      this.talkAuto = false;
      this.talkManaged = false;
      this.speaking = false;
      this.lipsyncProtected = false;
      this.mouthOpenEffective = 0;
      this.mouthWidthEffective = 9;

      // 4. Gaze
      this.gazeOffsetX = new Spring(0, 110, 12);
      this.gazeOffsetY = new Spring(0, 110, 12);
      this.saccadeTimer = 1.8;
      this.saccadeX = 0;
      this.saccadeY = 0;

      // 5. Brow
      this.browLiftOffset = new Spring(0, 85, 13);
      this.browAngleOffset = new Spring(0, 85, 13);

      // 6. Ear / ornament
      this.earMood = new Spring(0, 90, 11);
      this.earTwitch = 0;

      // 7. Hair / ribbon secondary motion
      this.hairSway = new Spring(0, 42, 6.5);
      this.hairBounce = new Spring(0, 55, 7.5);
      this.ribbonSway = new Spring(0, 36, 6.0);
      this.ribbonBounce = new Spring(0, 44, 6.5);

      // 8. Body / head / stage
      this.bodySwayX = new Spring(0, 45, 9);
      this.bodyBobY = new Spring(0, 55, 10);
      this.bodyTilt = new Spring(0, 50, 9);
      this.headTurnX = new Spring(0, 65, 11);
      this.headNodY = new Spring(0, 65, 11);
      this.stageX = new Spring(0, 45, 10);
      this.stageY = new Spring(0, 45, 10);
      this.stageScale = new Spring(1, 50, 11);
      this._applied = { sway: 0, bob: 0, tilt: 0, turn: 0, nod: 0, ear: 0, gazeX: 0, gazeY: 0, browLift: 0, browAngle: 0 };

      // Layered action state
      this.activeAction = 'idle_alive';
      this.activeActionMode = 'rig';
      this.actionState = null;
      this.actionVariationCounter = 0;
      this.lastVariation = null;
      this.reactionScale = 1.0;
      this.afterglow = 0;
      this.actionPhase = 'baseline';

      // Humor routine / emergency
      this.routineState = null;
      this.humorPhase = 'none';
      this.routineVariationCounter = 0;
      this.emergencyState = null;
      this.recovery = 0;
      this.emergencyActive = false;
      this.lastEmergencyStyle = '';
      this.lastActionDef = null;

      // Stage 1 demos
      this.demoPlaying = false;
      this.demoTime = 0;
      this.demoDuration = 36.0;
      this.demoSubtitle = '';
      this.demoSceneLabel = '';
      this.scenario = null;
      this.scenarioTime = 0;
      this.scenarioEvents = [];
      this.scenarioLines = [];
      this.scenarioScenes = [];
      this.scenarioEventIndex = 0;
      this.activeDemoId = '';
      this.activeDemoKind = ''; // 'legacy36' | 'scenario'
      this.lastTalk = 0;
    }

    // ----- state controls ---------------------------------------------------------------------
    setPaused(paused) { this.paused = !!paused; }
    setLowPower(low) { this.lowPower = !!low; }
    stop() {
      this.stopped = true; this.demoPlaying = false; this.scenario = null;
      this.actionState = null; this.routineState = null; this.emergencyState = null;
      this.emergencyActive = false; this.afterglow = 0; this.talkLevel = 0; this.speaking = false;
      this.dynamics.clear();
    }
    resetAll() {
      this.stopped = false; this.paused = false; this.time = 0;
      this.manualEmotion = true; this.emotion = 'idle'; this.emotionPower = 1.0;
      this.dynamics = new EmotionDynamics();
      this.styleSprings = STYLES.idle.map(v => new Spring(v, 70, 13));
      this.actionState = null; this.activeAction = 'idle_alive'; this.activeActionMode = 'rig';
      this.routineState = null; this.humorPhase = 'none'; this.emergencyState = null;
      this.emergencyActive = false; this.recovery = 0; this.afterglow = 0; this.actionPhase = 'baseline';
      this.talkLevel = 0; this.speaking = false; this.lipsyncProtected = false; this.talkManaged = false;
      this.talkOpen.v = 0; this.talkOpen.vel = 0; this.talkOpen.target = 0;
      this.manualBlink = 0; this.blinkProgress = 0; this.blinkTimer = 2.4; this.doubleBlinkPending = 0;
      ['gazeOffsetX','gazeOffsetY','browLiftOffset','browAngleOffset','earMood','hairSway','hairBounce','ribbonSway','ribbonBounce','bodySwayX','bodyBobY','bodyTilt','headTurnX','headNodY'].forEach(k => {
        const sp = this[k]; sp.v = 0; sp.vel = 0; sp.target = 0;
      });
      this.stageX.v = 0; this.stageX.vel = 0; this.stageX.target = 0;
      this.stageY.v = 0; this.stageY.vel = 0; this.stageY.target = 0;
      this.stageScale.v = 1; this.stageScale.vel = 0; this.stageScale.target = 1;
      this._applied = { sway: 0, bob: 0, tilt: 0, turn: 0, nod: 0, ear: 0, gazeX: 0, gazeY: 0, browLift: 0, browAngle: 0 };
      this.scenario = null; this.demoPlaying = false; this.scenarioTime = 0; this.demoTime = 0;
      this.demoSubtitle = ''; this.demoSceneLabel = ''; this.activeDemoId = ''; this.activeDemoKind = '';
    }

    /** Manual steady emotion (compatibility with Phase 1 API). Clears a dynamic episode. */
    setEmotion(name, power = 1.0) {
      if (!STYLES[name]) return;
      this.dynamics.clear();
      this.manualEmotion = true;
      this.emotion = name;
      this.emotionPower = clamp(power, 0, 1.5);
      // manual emotions also leave a small afterglow residue for later reaction modulation
      const fam = ({ happy: 'positive', excited: 'positive', laugh: 'positive', laugh_big: 'positive',
        sad: 'negative', tear: 'negative', cry: 'negative', angry: 'negative', pout: 'negative',
        serious: 'tension', worry: 'tension', shy: 'calm', relaxed: 'calm', focus: 'calm' })[name];
      if (fam && this.dynamics.residue[fam] != null) {
        this.dynamics.residue[fam] = clamp(this.dynamics.residue[fam] + 0.15 * this.emotionPower, 0, 1);
      }
    }

    /** Temporal emotion episode: onset -> peak -> sustain -> release -> afterglow -> baseline. */
    triggerEmotion(specId, intensityScale = 1.0, durationScale = 1.0) {
      const spec = this.dynamics.trigger(specId, this.time, intensityScale, durationScale);
      if (!spec) return null;
      this.manualEmotion = false;
      this.emotion = spec.style;
      return spec;
    }

    triggerEmotionFromOcc(intensity, valence, arousal, expectationGap, payoff, hit, miss, correction) {
      const id = this.dynamics.triggerFromOcc(intensity, valence, arousal, expectationGap, payoff, hit, miss, correction, this.time);
      const spec = EMOTION_BY_ID[id];
      if (spec) { this.manualEmotion = false; this.emotion = spec.style; }
      return spec || null;
    }

    /** Starts a 53-compatible action with layered additive blending, variation and afterglow. */
    triggerAction53(actionId, variation, withEmotion = true) {
      const def = ACTION_BY_ID[actionId];
      if (!def) return null;
      let varIndex = variation;
      if (varIndex == null) varIndex = ++this.actionVariationCounter;
      const params = variationParams(actionId, varIndex);
      const profile = actionProfile(actionId, def, params);
      const rScale = this.dynamics.reactionScale(actionId, def);
      this.reactionScale = rScale;
      this.lastVariation = params;
      this.lastActionDef = def;
      this.activeAction = def.id;
      this.activeActionMode = def.mode;
      const start = this.time;
      this.actionState = {
        actionId: def.id, def, variation: varIndex, params, profile, start,
        amplitude: def.power * params.amplitude * rScale,
        activeUntil: start + profile.total, afterglowUntil: start + profile.total + profile.afterglowSec
      };
      this.actionPhase = 'onset';
      if (withEmotion && !this.dynamics.isActive() && !this.routineState && !this.emergencyActive) {
        this.setEmotion(def.emotion, clamp(def.power * rScale, 0, 1.5));
      }
      return def;
    }

    /** Humor / tsukkomi non-verbal routine (10 catalog entries). */
    playHumorRoutine(routineId, amplitude = 1.0, variation) {
      const routine = HUMOR_BY_ID[routineId];
      if (!routine) return null;
      const varIndex = variation == null ? ++this.routineVariationCounter : variation;
      const amp = clamp(finite(amplitude, 1.0), 0.3, 1.3);
      const timeScale = 0.94 + 0.12 * hashUnit(routineId + ':' + varIndex + ':time', 0x7711aa);
      const dur = routine.pre + routine.during + routine.post;
      this.routineState = {
        routine, routineId, start: this.time, amplitude: amp, variation: varIndex,
        timeScale, total: dur * timeScale,
        offsetBias: (hashUnit(routineId + ':' + varIndex + ':side', 0x7711bb) * 2 - 1) * 0.12
      };
      this.actionState = null; // routine gesture has priority over lower posture action
      this.actionPhase = 'baseline';
      this.afterglow = 0;
      return routine;
    }

    /** Emergency override: fast onset, interrupts lower priorities, then smooth recovery. */
    triggerEmergency(style = 'surprise', power = 1.0, durationSec = 1.0, recoverySec = 0.9) {
      const s = STYLES[style] ? style : 'surprise';
      const dur = clamp(finite(durationSec, 1.0), 0.25, 4.0);
      const rec = clamp(finite(recoverySec, 0.9), 0.2, 3.0);
      const attack = 0.055;
      this.emergencyState = {
        style: s, power: clamp(finite(power, 1.0), 0.2, 1.5), start: this.time,
        attack, hold: Math.max(0.05, dur - attack), release: 0.28, recovery: rec,
        total: dur + 0.28 + rec
      };
      this.emergencyActive = true;
      this.recovery = 0;
      this.routineState = null;
      this.humorPhase = 'none';
      this.actionState = null; // emergency cancels posture action (not restored)
      this.actionPhase = 'baseline';
      this.afterglow = 0;
      this.lastEmergencyStyle = s;
      this.blinkFreeze = Math.max(this.blinkFreeze, 0.28);
      return this.emergencyState;
    }

    setLookTarget(gazeX, gazeY, turn = 0, nod = 0) {
      this.gazeOffsetX.target = clamp(finite(gazeX), -8, 8);
      this.gazeOffsetY.target = clamp(finite(gazeY), -8, 8);
      this.headTurnX.target = clamp(finite(turn), -14, 14);
      this.headNodY.target = clamp(finite(nod), -14, 14);
    }

    setStageTransform(x = 0, y = 0, scale = 1.0) {
      this.stageX.target = clamp(finite(x, 0), -64, 64);
      this.stageY.target = clamp(finite(y, 0), -64, 64);
      this.stageScale.target = clamp(finite(scale, 1), 0.8, 1.25);
    }

    setTalkLevel(level) {
      this.talkAuto = false;
      this.talkManaged = true;
      this.talkLevel = clamp(finite(level, 0), 0, 1);
      this.speaking = this.talkLevel > 0.015;
    }
    setSpeechLevel(level) { this.setTalkLevel(level); }
    blinkNow() { this.blinkProgress = 1.0; this.blinkCount++; }

    // ----- demo/scenario drivers --------------------------------------------------------------
    startDemo() {
      this.demoPlaying = true; this.demoTime = 0; this.scenario = null;
      this.activeDemoKind = 'legacy36'; this.activeDemoId = 'coviewing_36s';
      this.resetForDemo();
    }
    stopDemo() {
      this.demoPlaying = false; this.scenario = null; this.activeDemoKind = ''; this.activeDemoId = '';
      this.talkAuto = false; this.talkLevel = 0; this.speaking = false;
      this.demoSubtitle = ''; this.demoSceneLabel = '';
    }
    resetForDemo() {
      const manual = this.manualEmotion, emotion = this.emotion, power = this.emotionPower;
      this.dynamics.clear(); this.actionState = null; this.routineState = null; this.emergencyState = null;
      this.emergencyActive = false; this.recovery = 0; this.afterglow = 0; this.humorPhase = 'none';
      this.actionPhase = 'baseline'; this.activeAction = 'idle_alive'; this.activeActionMode = 'rig';
      this.talkLevel = 0; this.speaking = false; this.talkAuto = false;
      if (manual) { this.emotion = emotion; this.emotionPower = power; }
      this.setStageTransform(0, 0, 1);
    }
    startScenario(id) {
      const sc = SCENARIO_BY_ID[id];
      if (!sc) return null;
      this.stopDemo();
      this.resetAll();
      this.scenario = sc;
      this.scenarioTime = 0;
      this.scenarioEvents = sc.events.slice().sort((a, b) => a.t - b.t);
      this.scenarioLines = sc.lines || [];
      this.scenarioScenes = sc.scenes || [];
      this.scenarioEventIndex = 0;
      this.activeDemoKind = 'scenario';
      this.activeDemoId = sc.id;
      this.demoDuration = sc.duration;
      this.demoTime = 0;
      this.demoSubtitle = '';
      this.demoSceneLabel = (this.scenarioScenes[0] || {}).label || sc.title;
      this.speaking = false;
      this.talkLevel = 0;
      this.lipsyncProtected = false;
      return sc;
    }

    activeDemoLabel() { return this.demoSceneLabel || (this.activeDemoId || ''); }
    activeDemoSubtitle() { return this.demoSubtitle || ''; }

    _applyEvent(ev) {
      if (!ev || typeof ev !== 'object') return;
      switch (ev.type) {
        case 'manual': this.setEmotion(ev.style, ev.power == null ? 1 : ev.power); break;
        case 'emotion': this.triggerEmotion(ev.spec, ev.intensity == null ? 1 : ev.intensity, ev.durationScale == null ? 1 : ev.durationScale); break;
        case 'action': if (ev.withEmotion === false) this.triggerAction53(ev.id, ev.variation, false); else this.triggerAction53(ev.id, ev.variation); break;
        case 'humor': this.playHumorRoutine(ev.id, ev.amplitude == null ? 1 : ev.amplitude, ev.variation); break;
        case 'emergency': this.triggerEmergency(ev.style || 'surprise', ev.power == null ? 1 : ev.power, ev.duration == null ? 1 : ev.duration, ev.recovery == null ? 0.9 : ev.recovery); break;
        case 'stage': this.setStageTransform(ev.x == null ? 0 : ev.x, ev.y == null ? 0 : ev.y, ev.scale == null ? 1 : ev.scale); break;
        case 'look': this.setLookTarget(ev.gazeX || 0, ev.gazeY || 0, ev.turn || 0, ev.nod || 0); break;
        case 'talk': this.setTalkLevel(ev.level == null ? 0 : ev.level); break;
        default: break;
      }
    }

    _advanceScenario(dt) {
      const sc = this.scenario;
      if (!sc) return;
      const prev = this.scenarioTime;
      this.scenarioTime = Math.min(sc.duration, this.scenarioTime + dt);
      const now = this.scenarioTime;
      while (this.scenarioEventIndex < this.scenarioEvents.length && this.scenarioEvents[this.scenarioEventIndex].t <= now + 1e-9) {
        const ev = this.scenarioEvents[this.scenarioEventIndex++];
        if (ev.t >= prev - 1e-9) this._applyEvent(ev);
      }
      // scene label + subtitle + deterministic lipsync envelope
      let sceneLabel = sc.title, subtitle = '';
      for (const s of this.scenarioScenes) if (now >= s.start && now < s.end) { sceneLabel = s.label; break; }
      let line = null;
      for (const l of this.scenarioLines) if (now >= l.start && now < l.end) { line = l; subtitle = l.text; break; }
      this.demoSceneLabel = sceneLabel;
      this.demoSubtitle = subtitle;
      this.demoTime = now;
      if (line) {
        const env = Math.max(0, Math.sin(now * 13.5) * 0.55 + Math.sin(now * 7.3 + 0.7) * 0.45);
        this.setTalkLevel(clamp(line.talk * (0.28 + 0.72 * env), 0, 1));
      } else {
        this.setTalkLevel(0);
      }
      if (now >= sc.duration - 1e-9) {
        // loop scenario
        this.scenarioTime = 0;
        this.scenarioEventIndex = 0;
        this.demoTime = 0;
        this.resetForDemo();
        this.activeDemoId = sc.id;
      }
    }

    _advanceLegacyDemo(dt) {
      this.demoTime += dt;
      if (this.demoTime >= this.demoDuration) this.demoTime = 0;
      const td = this.demoTime;
      const seg = COVIEWING_DEMO.find(s => td >= s.t0 && td < s.t1) || COVIEWING_DEMO[0];
      this.demoSceneLabel = seg.label;
      this.demoSubtitle = seg.subtitle;
      this.manualEmotion = true;
      this.dynamics.clear();
      this.emotion = seg.emotion;
      this.emotionPower = clamp(seg.power, 0, 1.5);
      this.activeAction = seg.action;
      this.activeActionMode = (ACTION_BY_ID[seg.action] || {}).mode || 'rig';
      this.gazeOffsetX.target = seg.gaze[0];
      this.gazeOffsetY.target = seg.gaze[1];
      this.headTurnX.target = seg.turn;
      this.headNodY.target = seg.nod;
      this.bodyTilt.target = seg.tilt;
      this.earMood.target = seg.ear;
      const env = Math.max(0, Math.sin(this.time * 13.5) * 0.55 + Math.sin(this.time * 7.3) * 0.45);
      this.talkLevel = seg.talk * (0.25 + 0.75 * env);
      this.talkManaged = true;
      this.speaking = this.talkLevel > 0.015;
      this.demoTime = td;
    }

    // ----- blink scheduler -------------------------------------------------------------------
    _nextBlinkInterval() {
      this.blinkRngState = (Math.imul(this.blinkRngState, 1664525) + 1013904223) >>> 0;
      const u = this.blinkRngState / 4294967296;
      let factor = 1.0;
      const e = this.dynamics.isActive() ? this.emotion : this.emotion;
      if (['focus', 'serious', 'think'].includes(e)) factor = 1.18;
      else if (['sleepy', 'relaxed', 'tear'].includes(e)) factor = 0.86;
      else if (this.emergencyActive) factor = 1.25;
      if (this.lowPower) factor *= 1.05;
      return clamp((2.5 + u * 2.6) * factor, 1.9, 6.4);
    }
    _stepBlink(dt) {
      if (this.blinkFreeze > 0) this.blinkFreeze = Math.max(0, this.blinkFreeze - dt);
      if (this.autoBlink && !this.stopped && !this.paused) {
        if (this.doubleBlinkPending > 0) {
          this.doubleBlinkPending -= dt;
          if (this.doubleBlinkPending <= 0) {
            this.doubleBlinkPending = 0;
            this.blinkProgress = 1.0;
            this.blinkCount++;
            this.blinkDuration = 0.14;
          }
        } else if (!['sleep'].includes(this.emotion) || !this.manualEmotion) {
          this.blinkTimer -= dt;
          if (this.blinkTimer <= 0 && this.blinkFreeze <= 0) {
            this.blinkIntervalLast = this._nextBlinkInterval();
            this.blinkTimer = this.blinkIntervalLast;
            this.blinkProgress = 1.0;
            this.blinkCount++;
            this.blinkDuration = 0.13 + 0.05 * hashUnit('blink:' + this.blinkCount, this.blinkSeed);
            if (this.blinkMode === 'auto' && hashUnit('dbl:' + this.blinkCount, this.blinkSeed ^ 0x9e37) < 0.13) {
              this.doubleBlinkPending = this.blinkDuration + 0.11;
            }
          }
        }
      }
      if (this.blinkProgress > 0) {
        this.blinkProgress = Math.max(0, this.blinkProgress - dt / Math.max(0.06, this.blinkDuration));
      }
      const manual = clamp(finite(this.manualBlink, 0), 0, 1);
      return Math.max(manual, Math.sin(this.blinkProgress * Math.PI));
    }

    // ----- layer envelopes -------------------------------------------------------------------
    _actionLayer(now) {
      const st = this.actionState;
      if (!st) return null;
      const t = now - st.start;
      if (t >= st.profile.total + st.profile.afterglowSec) {
        this.actionState = null; this.actionPhase = 'baseline'; this.afterglow = 0; return null;
      }
      if (t >= st.profile.total) {
        const ag = 1 - (t - st.profile.total) / st.profile.afterglowSec;
        this.afterglow = clamp(ag * Math.abs(ag), 0, 1);
        this.actionPhase = 'afterglow';
        return null; // offsets already released; afterglow is residual only
      }
      let env, phase;
      if (t < st.profile.attack) { phase = 'onset'; env = smoothstep(t / st.profile.attack); }
      else if (t < st.profile.attack + st.profile.hold) { phase = 'hold'; env = 1.0; }
      else {
        phase = 'release';
        env = 1 - smoothstep((t - st.profile.attack - st.profile.hold) / st.profile.release);
      }
      this.actionPhase = phase;
      this.afterglow = 0;
      const b = st.def.body || {};
      const amp = st.amplitude * env;
      const v = st.params;
      return {
        sway: ((b.sway || 0) + 0.8 * v.sideBias) * amp,
        bob: (b.bob || 0) * amp,
        tilt: ((b.tilt || 0) + 0.7 * v.tiltBias) * amp,
        turn: ((b.turn || 0) + 0.9 * v.sideBias) * amp,
        nod: (b.nod || 0) * amp,
        ear: ((st.def.ear || 0) + 0.08 * v.tiltBias) * amp,
        gazeX: 0, gazeY: 0, browLift: 0, browAngle: 0,
        phase
      };
    }

    _routineLayer(now) {
      const rs = this.routineState;
      if (!rs) { this.humorPhase = 'none'; return null; }
      const t = now - rs.start;
      if (t >= rs.total) { this.routineState = null; this.humorPhase = 'none'; return null; }
      const local = t / rs.timeScale; // routine catalog time
      const ms = local;
      const pre = rs.routine.pre, during = rs.routine.during;
      this.humorPhase = ms < pre ? 'pre' : ms < pre + during ? 'during' : 'post';
      const amp = rs.amplitude;
      const out = { sway: rs.offsetBias, bob: 0, tilt: 0, turn: 0, nod: 0, ear: 0, gazeX: 0, gazeY: 0, browLift: 0, browAngle: 0 };
      const styleSteps = [];
      for (const step of rs.routine.steps) {
        if (ms < step.t0 || ms >= step.t1) continue;
        const fade = Math.min(0.10, (step.t1 - step.t0) * 0.28);
        const pin = smoothstep((ms - step.t0) / fade);
        const pout = smoothstep((step.t1 - ms) / fade);
        const pulse = Math.min(pin, pout) * (step.amplitude == null ? 1 : step.amplitude);
        if (step.style) {
          styleSteps.push({ style: step.style, weight: pulse * (step.stylePower == null ? 0.6 : step.stylePower) * amp });
        }
        for (const k of Object.keys(out)) {
          if (k === 'sway' && step.sway == null) continue;
          if (k !== 'sway' && step[k] == null) continue;
          if (k === 'sway') out.sway += finite(step.sway, 0) * pulse * amp;
          else out[k] += finite(step[k], 0) * pulse * amp;
        }
      }
      let routine = null;
      if (styleSteps.length) {
        let totalW = 0;
        const acc = new Array(STYLES.idle.length).fill(0);
        for (const s of styleSteps) {
          const sv = styleVec(s.style);
          totalW += s.weight;
          for (let i = 0; i < acc.length; i++) acc[i] += sv[i] * s.weight;
        }
        const influence = clamp(totalW, 0, 0.95);
        const vec = acc.map(v => v / Math.max(totalW, 1e-9));
        // normalize so it blends as a style vector
        routine = { influence, vec };
      }
      // Overall envelope for non-style offsets is per-step pulse, already applied (including amplitude)
      out.routineStyle = routine;
      out.phase = this.humorPhase;
      return out;
    }

    _emergencyLayer(now) {
      const es = this.emergencyState;
      if (!es) { this.emergencyActive = false; return null; }
      const t = now - es.start;
      if (t >= es.total) {
        this.emergencyState = null; this.emergencyActive = false; this.recovery = 0;
        return null;
      }
      const attackEnd = es.attack, holdEnd = es.attack + es.hold, relEnd = holdEnd + es.release;
      let env, styleWeight, phase;
      if (t < attackEnd) { phase = 'emergency_onset'; env = easeOutCubic(t / es.attack); styleWeight = env; }
      else if (t < holdEnd) { phase = 'emergency_hold'; env = 1; styleWeight = 1; }
      else if (t < relEnd) {
        phase = 'emergency_release'; const u = (t - holdEnd) / es.release; env = 1 - smoothstep(u); styleWeight = env;
      } else {
        phase = 'recovery'; const u = (t - relEnd) / es.recovery; env = 0; styleWeight = 0; this.recovery = 1 - smoothstep(u);
      }
      this.emergencyActive = t < relEnd;
      if (t < relEnd) this.recovery = 0;
      const p = Math.max(0, env * es.power);
      // emergency offsets scale by style family; default startle posture
      const offsets = es.style === 'sad' || es.style === 'worry'
        ? { sway: 0, bob: 2.5 * p, tilt: -1.2 * p, turn: -0.6 * p, nod: 2.0 * p, ear: -0.5 * p, gazeX: 0, gazeY: 1.2 * p, browLift: -0.8 * p, browAngle: -1.1 * p }
        : es.style === 'angry'
          ? { sway: -0.8 * p, bob: -1.0 * p, tilt: 1.0 * p, turn: 0, nod: -0.8 * p, ear: -0.3 * p, gazeX: 0, gazeY: 0, browLift: -0.8 * p, browAngle: 1.5 * p }
          : { sway: 0, bob: -4.0 * p, tilt: 0.8 * p, turn: -0.8 * p, nod: -1.0 * p, ear: 0.8 * p, gazeX: 0, gazeY: -1.0 * p, browLift: 1.4 * p, browAngle: 0.2 * p };
      return { offsets, styleWeight, env, power: es.power, style: es.style, phase, t, total: es.total };
    }

    // ----- main update -----------------------------------------------------------------------
    update(dtRaw) {
      if (this.paused || this.stopped) return;
      let dt = clamp(finite(dtRaw, 0.016), 0.001, 0.05);
      this.time += dt;

      if (this.scenario) this._advanceScenario(dt);
      else if (this.demoPlaying) this._advanceLegacyDemo(dt);
      else if (this.talkAuto) {
        const env = Math.max(0, Math.sin(this.time * 14.0) * 0.5 + Math.sin(this.time * 8.2) * 0.5);
        this.talkLevel = 0.2 + 0.8 * env;
        this.speaking = this.talkLevel > 0.015;
      }

      // Emotion dynamics / manual state
      this.dynamics.step(dt);
      let out = null;
      if (!this.manualEmotion) {
        out = this.dynamics.evaluate(this.time);
        if (out.active) {
          this.emotion = out.style;
          this.emotionPower = clamp(out.effectivePower, 0, 1.5);
        } else {
          // completed -> return to baseline idle (steady)
          this.manualEmotion = true;
          this.emotion = 'idle';
          this.emotionPower = 1.0;
        }
      }
      if (this.manualEmotion) {
        out = { active: false, phase: 'baseline', style: this.emotion, stylePower: 0, effectivePower: this.emotionPower,
          valence: 0, arousal: 0, afterglow: 0, spec: null, intensityScale: 0 };
        if (!STYLES[this.emotion]) { this.emotion = 'idle'; this.emotionPower = 1; }
      }

      // Layers
      const em = this._emergencyLayer(this.time);
      const routine = this._routineLayer(this.time);
      const action = this._actionLayer(this.time);
      const emergencyActive = !!em && (em.phase !== 'recovery');
      const routineActive = !!routine;

      // Style target composition: emotion + routine, emergency overrides
      const idle = STYLES.idle;
      const targetStyle = STYLES[this.emotion] || idle;
      const power = clamp(this.emotionPower, 0, 1.5);
      let emotionVec = idle.map((v, i) => v + (targetStyle[i] - v) * power);
      let styleVecFinal = blendStyleTarget(idle, emotionVec, routine && routine.routineStyle ? routine.routineStyle : null);
      let stylePowerForOut = 1;
      if (em && em.styleWeight > 0.001) {
        const ev = idle.map((v, i) => v + (STYLES[em.style][i] - v) * clamp(em.power, 0, 1.5));
        styleVecFinal = lerpVec(styleVecFinal, ev, clamp(em.styleWeight, 0, 1));
      }
      this.styleTargetVector = styleVecFinal;
      for (let i = 0; i < 13; i++) {
        this.styleSprings[i].target = styleVecFinal[i];
        this.styleSprings[i].step(dt);
      }

      // Layer offsets (priority resolution)
      const zero = { sway: 0, bob: 0, tilt: 0, turn: 0, nod: 0, ear: 0, gazeX: 0, gazeY: 0, browLift: 0, browAngle: 0 };
      const combined = { ...zero };
      if (em && emergencyActive) {
        for (const k of Object.keys(combined)) combined[k] = em.offsets[k] || 0;
      } else {
        if (routine) {
          for (const k of Object.keys(combined)) if (k !== 'routineStyle' && k !== 'phase') combined[k] += finite(routine[k], 0);
        }
        if (action && !routineActive) {
          for (const k of Object.keys(combined)) combined[k] += finite(action[k], 0);
        }
        // dynamic emotion posture accent (manual emotions do not move body)
        if (!this.manualEmotion && out && out.active && out.spec && out.spec.posture) {
          const post = out.spec.posture;
          const weight = out.intensity;
          for (const k of Object.keys(combined)) combined[k] += finite(post[k], 0) * weight;
        }
      }
      // apply layered offsets on top of external targets (preserves direct .target assignment API)
      const applyLayer = (key, spring, offset, lo, hi) => {
        const applied = this._applied[key] || 0;
        const external = spring.target - applied;
        spring.target = clamp(external + finite(offset, 0), lo, hi);
        this._applied[key] = finite(offset, 0);
      };
      applyLayer('sway', this.bodySwayX, combined.sway, -18, 18);
      applyLayer('bob', this.bodyBobY, combined.bob, -20, 20);
      applyLayer('tilt', this.bodyTilt, combined.tilt, -14, 14);
      applyLayer('turn', this.headTurnX, combined.turn, -14, 14);
      applyLayer('nod', this.headNodY, combined.nod, -14, 14);
      applyLayer('ear', this.earMood, combined.ear, -1.5, 1.5);
      applyLayer('gazeX', this.gazeOffsetX, combined.gazeX, -9, 9);
      applyLayer('gazeY', this.gazeOffsetY, combined.gazeY, -9, 9);
      applyLayer('browLift', this.browLiftOffset, combined.browLift, -8, 8);
      applyLayer('browAngle', this.browAngleOffset, combined.browAngle, -12, 12);

      // Saccades
      this.saccadeTimer -= dt;
      if (this.saccadeTimer <= 0) {
        this.saccadeTimer = 1.6 + Math.abs(Math.sin(this.time * 2.3)) * 1.8;
        const lowFactor = this.lowPower ? 0.55 : 1.0;
        this.saccadeX = Math.sin(this.time * 5.1) * 1.3 * lowFactor;
        this.saccadeY = Math.cos(this.time * 3.7) * 0.8 * lowFactor;
      }

      // Lip-sync
      if (this.talkManaged) this.talkOpen.target = clamp(this.talkLevel, 0, 1);
      this.talkOpen.step(dt);
      this.speaking = this.talkLevel > 0.015 || this.talkOpen.value > 0.03;
      this.gazeOffsetX.step(dt); this.gazeOffsetY.step(dt);
      this.browLiftOffset.step(dt); this.browAngleOffset.step(dt);
      this.earMood.step(dt);
      this.earTwitch = Math.max(0, this.earTwitch - dt * 3.2);

      // Body/head
      const prevSway = this.bodySwayX.v, prevBob = this.bodyBobY.v, prevTilt = this.bodyTilt.v, prevTurn = this.headTurnX.v;
      this.bodySwayX.step(dt); this.bodyBobY.step(dt); this.bodyTilt.step(dt);
      this.headTurnX.step(dt); this.headNodY.step(dt);

      // Secondary hair / ribbon / costume motion (spring chain with velocity coupling + breeze + lag)
      const sec = this.lowPower ? 0.55 : 1.0;
      const breeze = Math.sin(this.time * 1.6) * 1.8 + Math.sin(this.time * 3.1) * 0.6;
      const velX = (this.bodySwayX.v - prevSway) / dt;
      const velY = (this.bodyBobY.v - prevBob) / dt;
      const velTilt = (this.bodyTilt.v - prevTilt) / dt;
      const velTurn = (this.headTurnX.v - prevTurn) / dt;
      this.hairSway.target = clamp((-velX * 0.14 - this.bodyTilt.v * 0.35 + breeze) * sec, -10, 10);
      this.hairBounce.target = clamp((-velY * 0.12 - this.headNodY.v * 0.10) * sec, -8, 8);
      // ribbon lags hair (slightly softer spring, coupled to head turn and tilt velocity)
      this.ribbonSway.target = clamp((-velTurn * 0.55 - this.headTurnX.v * 0.12 + this.hairSway.v * 0.35 + breeze * 0.5) * sec, -8, 8);
      this.ribbonBounce.target = clamp((-velTilt * 0.35 - velY * 0.08 + this.hairBounce.v * 0.30) * sec, -7, 7);
      this.hairSway.step(dt); this.hairBounce.step(dt);
      this.ribbonSway.step(dt); this.ribbonBounce.step(dt);

      // Stage / overall placement
      this.stageX.step(dt); this.stageY.step(dt); this.stageScale.step(dt);

      // Blink
      this.effectiveBlinkValue = this._stepBlink(dt);

      // Effective mouth (lip-sync protection)
      const styleGap = this.styleSprings[9].v;
      const styleWidth = this.styleSprings[8].v;
      const speech = clamp(this.talkOpen.v, 0, 1);
      const rawH = lerp(styleGap, 14, speech);
      const rawW = lerp(styleWidth, 14, speech * 0.72);
      this.mouthOpenEffective = Math.max(rawH, speech * 9.5);
      this.mouthWidthEffective = Math.max(2, rawW);
      this.lipsyncProtected = this.speaking && speech > 0.02;
      // keep telemetry / UI fields coherent
      this.telemetryOut = out;
      this.lastEmotionOut = out;
      this.lastEmergencyLayer = em;
      this.lastRoutineLayer = routine;
      this.lastActionLayer = action;
    }

    // ----- render ----------------------------------------------------------------------------
    _ensureFaceCanvas() {
      if (this.faceCanvas || typeof document === 'undefined') return;
      this.faceCanvas = document.createElement('canvas');
      this.faceCanvas.width = 512; this.faceCanvas.height = 512;
      this.faceCtx = this.faceCanvas.getContext('2d');
    }

    effectiveBlink() { return this.effectiveBlinkValue == null ? Math.max(clamp(this.manualBlink || 0, 0, 1), Math.sin(this.blinkProgress * Math.PI)) : this.effectiveBlinkValue; }

    render(ctx, width, height) {
      if (!this.art || !this.art.idle) return;
      this._ensureFaceCanvas();
      const t = this.time;
      const blinkAmt = this.effectiveBlink();
      this._composeFace512(blinkAmt);

      ctx.save();
      ctx.clearRect(0, 0, width, height);
      const breath = Math.sin(t * 2.1);
      const breathY = breath * 2.2;
      const breathScaleY = 1.0 + breath * 0.006;
      const scale = Math.min(width, height) / 512;
      ctx.translate(width * 0.5, height * 0.5);
      ctx.scale(scale, scale);
      // stage channel (overall placement / scale)
      const stX = this.stageX.v, stY = this.stageY.v, stS = this.stageScale.v;
      if (Math.abs(stX) > 0.001 || Math.abs(stY) > 0.001 || Math.abs(stS - 1) > 0.001) {
        ctx.translate(stX, stY);
        ctx.scale(stS, stS);
      }

      const swayX = this.bodySwayX.v + Math.sin(t * 0.9) * 1.8;
      const bobY = this.bodyBobY.v + breathY;
      const tiltRad = (this.bodyTilt.v + Math.sin(t * 0.7) * 0.6) * Math.PI / 180;
      ctx.translate(swayX, 204 + bobY);
      ctx.rotate(tiltRad);
      ctx.scale(1.0, breathScaleY);
      ctx.translate(-256, -460);

      // Base 512 face (already includes all native 8-channel face deformation)
      if (this.faceCanvas) ctx.drawImage(this.faceCanvas, 0, 0);

      // Ear / side ornament reactive overlay
      const earDeg = (this.earMood.v * 6.5 + Math.sin(t * 18) * this.earTwitch * 4.5) * Math.PI / 180;
      const earOff = this.lowPower ? 0.7 : 1.0;
      if (Math.abs(earDeg) > 0.005 || Math.abs(this.ribbonSway.v) > 0.01) {
        for (const side of [-1, 1]) {
          const px = side === -1 ? 228 : 374;
          const py = 178;
          ctx.save();
          ctx.translate(px + this.ribbonSway.v * 0.08 * earOff, py + this.ribbonBounce.v * 0.06 * earOff);
          ctx.rotate(side * earDeg * earOff);
          ctx.beginPath();
          ctx.ellipse(0, 0, 26, 20, 0, 0, Math.PI * 2);
          ctx.clip();
          ctx.drawImage(this.art.idle, px - 26, py - 20, 52, 40, -26, -20, 52, 40);
          ctx.restore();
        }
      }

      // Hair secondary motion (bangs & side-locks)
      const hSway = this.hairSway.v * (this.lowPower ? 0.7 : 1.0);
      const hBounce = this.hairBounce.v * (this.lowPower ? 0.7 : 1.0);
      ctx.save();
      ctx.translate(hSway * 0.32 + this.ribbonSway.v * 0.10, hBounce * 0.25 + this.ribbonBounce.v * 0.08);
      ctx.clip(new Path2D(HAIR_MASK_PATH));
      ctx.drawImage(this.art.idle, 0, 0);
      ctx.restore();

      // Right side lock / ribbon secondary lag (drawn from original art, no new texture)
      if (Math.abs(this.ribbonSway.v) > 0.02 || Math.abs(this.ribbonBounce.v) > 0.02) {
        ctx.save();
        ctx.translate(this.ribbonSway.v * 0.22, this.ribbonBounce.v * 0.16);
        ctx.clip(new Path2D(HAIR_MASK_PATH));
        ctx.drawImage(this.art.idle, 0, 0);
        ctx.restore();
      }
      ctx.restore();
    }

    _composeFace512(blinkAmtIn) {
      if (!this.faceCtx) return;
      const c = this.faceCtx;
      const s = this.styleSprings.map(sp => sp.v);
      let [open, slant, brow, lift, size, gx, gy, curve, width, gap, flush, tear, asym] = s;

      const blinkAmt = clamp(finite(blinkAmtIn, 0), 0, 1);
      const smileEye = this.blinkMode === 'smile' ||
        (this.blinkMode === 'auto' && ['happy', 'laugh', 'laugh_big'].includes(this.emotion));
      if (this.blinkMode === 'normal') open = 0;
      else open = open * (1.0 - blinkAmt);

      const turnX = this.headTurnX.v;
      const nodY = this.headNodY.v;
      gx = clamp(gx + this.gazeOffsetX.v + this.saccadeX + turnX * 0.22, -7.5, 7.5);
      gy = clamp(gy + this.gazeOffsetY.v + this.saccadeY + nodY * 0.18, -5.5, 5.5);
      lift += this.browLiftOffset.v;
      brow += this.browAngleOffset.v;
      const speech = clamp(this.talkOpen.v, 0, 1);

      const ink = '#300e20';
      const skin = '#fee8dd';
      const stroke = (path, w, col = ink) => { c.strokeStyle = col; c.lineWidth = w; c.stroke(new Path2D(path)); };
      const fill = (path, col) => { c.fillStyle = col; c.fill(new Path2D(path)); };
      const ellipse = (x, y, a, b, col) => { c.beginPath(); c.ellipse(x, y, a, b, 0, 0, Math.PI * 2); c.fillStyle = col; c.fill(); };

      c.clearRect(0, 0, 512, 512);
      c.drawImage(this.art.idle, 0, 0);
      c.lineCap = 'round'; c.lineJoin = 'round';
      fill(SAFE_FACE_PATH, skin);
      fill('M317 202 L319 177 L343 181 L342 199Z', skin);

      const faceShiftX = turnX * 0.35;
      const faceShiftY = nodY * 0.30;
      const emoName = this.emotion;
      for (const d of [1, -1]) {
        const x = (d === 1 ? 277 : 343) + faceShiftX;
        const y = (d === 1 ? 227 : 223) + faceShiftY;
        c.save(); c.translate(x, y); c.scale(d, 1);
        const cheek = c.createRadialGradient(0, 16, 0, 0, 16, 16);
        cheek.addColorStop(0, 'rgba(245,75,112,' + clamp(flush * 0.64, 0, 1).toFixed(3) + ')');
        cheek.addColorStop(1, 'rgba(245,75,112,0)');
        ellipse(0, 16, 16, 7, cheek);
        for (let k = -1; k <= 1; k++) stroke('M' + (k * 5 - 2) + ' 15 l2 2', 1, '#c0687388');

        const a = Math.max(0, open * (1 + d * asym * (emoName === 'smug' ? 0.035 : 0.018)));
        const top = -10 * a, bottom = 10 * a, end = 18;
        const rise = (smileEye ? 10 : ['sleep', 'sleepy'].includes(emoName) ? -4 : 4) * (1 - Math.min(1, a));
        const outer = -slant * Math.min(1, a * 2), inner = slant * Math.min(1, a * 2);
        const upper = 'M-19 ' + (outer + top * 0.6) + ' Q-5 ' + (top * 1.45 - rise) + ' ' + end + ' ' + (inner + top * 0.55);
        const socket = upper + ' Q7 ' + (bottom * 2.62 - rise) + ' -19 ' + (outer + top * 0.6) + 'Z';
        if (a > 0.03) {
          fill(socket, '#fff7ef');
          c.save(); c.clip(new Path2D(socket)); c.scale(d, 1); c.translate(gx, gy);
          c.beginPath(); c.ellipse(0, 0, 11.7 * size, 12.5 * size, 0, 0, Math.PI * 2); c.clip();
          const irisSrc = this.art.curious || this.art.idle;
          c.drawImage(irisSrc, 330, 210, 27, 27, -12 * size, -13 * size, 24 * size, 26 * size);
          if (emoName === 'surprise' && this.emotionPower > 0.3) {
            c.globalAlpha = clamp(this.emotionPower * 0.85, 0, 1);
            ellipse(0, 0, 15, 16, '#fff7ec');
            c.beginPath(); c.ellipse(0, 0, 11, 12, 0, 0, Math.PI * 2); c.lineWidth = 2.1; c.strokeStyle = ink; c.stroke();
          }
          if (emoName === 'excited' && this.emotionPower > 0.3) {
            c.globalAlpha = clamp(this.emotionPower, 0, 1);
            fill('M0 -13 L2 -2 L12 0 L2 2 L0 12 L-2 2 L-12 0 L-2 -2Z', '#fff');
          }
          c.restore();
          stroke('M-9 ' + (bottom * 0.78 - rise * 0.5) + ' Q0 ' + (bottom - rise * 0.5 + 1) + ' 9 ' + (bottom * 0.78 - rise * 0.5), a * 1.16, '#7b3343');
        }
        stroke(upper, 4.2 + Math.max(0, 1 - a) * 0.7);
        stroke('M-20 ' + (outer + top * 0.6 - 2) + ' l3 5', 1.7);
        if (tear > 0.02) {
          c.globalAlpha = clamp(tear, 0, 1);
          ellipse(-9, 10, 6, 3, '#fff');
          stroke('M-15 10 Q-9 17 -3 10', 1);
          if (emoName === 'cry') stroke('M-11 12 q2 5 1 11', 2, '#b7dbe7');
          c.globalAlpha = 1;
        }
        c.restore();
      }

      c.save(); c.clip(new Path2D(HAIR_MASK_PATH)); c.drawImage(this.art.idle, 0, 0); c.restore();
      c.save(); c.clip(new Path2D(BROW_CLIP_PATH));
      for (const d of [1, -1]) {
        const y = 194 - lift + d * asym + faceShiftY * 0.7;
        c.save(); c.translate((d === 1 ? 274 : 340) + faceShiftX * 0.8, y); c.scale(d, 1);
        stroke('M-19 ' + (-brow) + ' Q-5 -7 16 ' + brow, 1.7 + Math.abs(brow) * 0.076, '#482032');
        c.restore();
      }
      c.restore();

      c.save(); c.clip(new Path2D(LEFT_GUARD_PATH)); c.drawImage(this.art.idle, 0, 0); c.restore();
      fill('M365 197 Q368 214 361 225 Q373 217 373 201 Z', '#e7ddeb');
      stroke('M365 197 Q368 214 361 225 Q373 217 373 201', 1, '#543641');
      stroke('M' + (316 + faceShiftX * 0.85) + ' ' + (239 + faceShiftY * 0.85) + ' l1 0.45', 1.2, '#996566');

      // Mouth (lip-sync protected: speech opens to 14 px minimum, emotional curve remains)
      c.save();
      c.translate(313 + faceShiftX * 0.9, 253 + faceShiftY * 0.95);
      const w = Math.max(2, lerp(width, 14, speech * 0.72));
      const h = Math.max(lerp(gap, 14, speech), speech * 9.5);
      const skew = emoName === 'smug' ? 5 * clamp(this.emotionPower, 0, 1.5) : 0;
      const wave = ['angry', 'confused', 'cry', 'worry', 'sad', 'tear'].includes(emoName) ? clamp(this.emotionPower, 0, 1.5) * 3.6 : 0;
      const edge = (q, back) => {
        let path = '';
        for (let k = 0; k <= 32; k++) {
          const u = (back ? 16 - k : k - 16) / 16;
          const y = (curve * (0.5 - u * u) - skew * u + wave * (1 - 0.72 * speech) * Math.sin(u * 3 * Math.PI) * (1 - u * u) * 0.6) + q * Math.sqrt(Math.max(0, 1 - u * u));
          path += (k === 0 && !back ? 'M' : 'L') + (w * u).toFixed(2) + ' ' + y.toFixed(2) + ' ';
        }
        return path;
      };
      const lips = edge(-h * 0.5, false) + edge(h * 0.5, true) + 'Z';
      if (h > 0.2) {
        fill(lips, '#842940');
        c.save(); c.clip(new Path2D(lips));
        ellipse(0, 4, w * 0.92, h * 0.6, '#ec8085');
        if (emoName === 'laugh_big' || (emoName === 'laugh' && h > 9)) ellipse(0, -5, Math.min(17, w * 0.85), 4, '#fff7eb');
        c.restore();
      }
      stroke(lips, 1.5 + Math.abs(brow) * 0.045);
      c.restore();
    }

    // ----- telemetry / introspection ---------------------------------------------------------
    getTelemetry() {
      const em = this.lastEmotionOut || {
        active: false, phase: 'baseline', weight: 0, style: this.emotion, stylePower: this.emotionPower,
        effectivePower: this.emotionPower, valence: 0, arousal: 0, spec: null
      };
      return {
        time: +this.time.toFixed(3),
        emotion: this.emotion,
        power: +clamp(this.emotionPower, 0, 1.5).toFixed(2),
        blink: +this.effectiveBlink().toFixed(2),
        mouth: +clamp(this.talkOpen.v, 0, 1).toFixed(2),
        gazeX: +this.gazeOffsetX.v.toFixed(1),
        gazeY: +this.gazeOffsetY.v.toFixed(1),
        browLift: +this.browLiftOffset.v.toFixed(1),
        browAngle: +this.browAngleOffset.v.toFixed(1),
        ear: +this.earMood.v.toFixed(2),
        hairSway: +this.hairSway.v.toFixed(1),
        hairBounce: +this.hairBounce.v.toFixed(1),
        ribbonSway: +this.ribbonSway.v.toFixed(1),
        headTurn: +this.headTurnX.v.toFixed(1),
        headNod: +this.headNodY.v.toFixed(1),
        bodySway: +this.bodySwayX.v.toFixed(1),
        bodyTilt: +this.bodyTilt.v.toFixed(1),
        stageX: +this.stageX.v.toFixed(2),
        stageY: +this.stageY.v.toFixed(2),
        stageScale: +this.stageScale.v.toFixed(3),
        action: this.activeAction,
        actionMode: this.activeActionMode,
        actionPhase: this.actionPhase,
        afterglow: +this.afterglow.toFixed(2),
        routine: this.routineState ? this.routineState.routineId : '',
        routinePhase: this.humorPhase,
        emergency: this.emergencyActive,
        recovery: +this.recovery.toFixed(2),
        emotionPhase: (!this.manualEmotion ? em.phase : 'baseline'),
        emotionWeight: +((em.weight || 0)).toFixed(3),
        mouthOpenEffective: +(this.mouthOpenEffective || 0).toFixed(2),
        lipsyncProtected: this.lipsyncProtected,
        reactionScale: +this.reactionScale.toFixed(3),
        residuePositive: +this.dynamics.residue.positive.toFixed(3),
        residueNegative: +this.dynamics.residue.negative.toFixed(3),
        residueTension: +this.dynamics.residue.tension.toFixed(3),
        blinkCount: this.blinkCount,
        lowPower: this.lowPower,
        paused: this.paused
      };
    }
  }

  const SAFE_FACE_PATH = 'M252 218 L263 211 L273 212 L291 215 L309 225 L326 215 L335 207 L357 205 L371 210 L365 224 L357 233 L354 245 L340 251 L336 263 L317 270 L299 268 L288 260 L285 252 L267 249 L259 238Z';
  const HAIR_MASK_PATH = 'M249 172 L286 169 L307 185 L314 218 L303 209 L306 222 L286 213 L274 213 L272 194 L272 213 L261 213 L254 218 L250 220 Z M345 171 L371 173 L365 204 L356 206 L345 208 Z';
  const BROW_CLIP_PATH = 'M311 170 L343 178 L343 203 L313 210 Z M257 188 L270 186 L270 204 L255 211Z';
  const LEFT_GUARD_PATH = 'M244 200 L251 200 Q254 230 263 245 L246 242Z';

  global.EngawaEngine = {
    STYLES, ACTIONS_53, COVIEWING_DEMO, EMOTION_SPECS, HUMOR_ROUTINES, DEMO_SCENARIOS,
    PRIORITY, CharacterAnimationEngine, EmotionDynamics, Spring,
    // pure helpers exported for tests / parity
    _helpers: { clamp, lerp, smoothstep, easeOutCubic, hash32, hashUnit, variationParams, actionProfile }
  };
  if (typeof module !== 'undefined' && module.exports) module.exports = global.EngawaEngine;
})(typeof window !== 'undefined' ? window : globalThis);
