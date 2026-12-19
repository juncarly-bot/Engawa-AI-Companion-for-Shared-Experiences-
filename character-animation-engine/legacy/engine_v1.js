/**
 * Engawa Character Animation Engine (Stage 1 Identity + Stage 3 Original Texture Quality)
 * - No full-frame expression swapping: uses common `idle` base face + original WebP iris/eye/mouth textures.
 * - 8 independent continuous channels:
 *   1. emotion (27 expressions, continuous blend)
 *   2. blink (auto + manual + smile-arc)
 *   3. mouth (lip-sync vowel/openness preserving emotional curvature)
 *   4. gaze (gazeX, gazeY, pupilScale with smooth saccades)
 *   5. brow (lift, angle, asymmetry, hair-masked)
 *   6. ear (independent ear/ornament tilt & reactive twitch)
 *   7. hair (secondary spring physics for bangs & side-locks)
 *   8. body (breathing, sway, bob, head turn/nod, tilt)
 * - Preserves all 53 legacy actions (54 definitions from Stage 2 registration.csv).
 */
(function (global) {
  'use strict';

  // 27 expression style targets from Stage 2 portrait.js:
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

  // All 53 legacy action IDs (54 definitions including base/extra `sad`)
  // mode: 'rig' = continuous 8-channel engine; 'passthrough_fallback' = preserves legacy pose when occluded/profile/edge-contact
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

  // 36-second Co-Viewing Demo Script (縁側での共同鑑賞デモ)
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

  const SAFE_FACE_PATH = 'M252 218 L263 211 L273 212 L291 215 L309 225 L326 215 L335 207 L357 205 L371 210 L365 224 L357 233 L354 245 L340 251 L336 263 L317 270 L299 268 L288 260 L285 252 L267 249 L259 238Z';
  const HAIR_MASK_PATH = 'M249 172 L286 169 L307 185 L314 218 L303 209 L306 222 L286 213 L274 213 L272 194 L272 213 L261 213 L254 218 L250 220 Z M345 171 L371 173 L365 204 L356 206 L345 208 Z';
  const BROW_CLIP_PATH = 'M311 170 L343 178 L343 203 L313 210 Z M257 188 L270 186 L270 204 L255 211Z';
  const LEFT_GUARD_PATH = 'M244 200 L251 200 Q254 230 263 245 L246 242Z';

  function clamp(v, lo, hi) { return v < lo ? lo : v > hi ? hi : v; }
  function lerp(a, b, t) { return a + (b - a) * t; }

  class Spring {
    constructor(v = 0, stiffness = 95, damping = 14) {
      this.v = v;
      this.vel = 0;
      this.target = v;
      this.k = stiffness;
      this.d = damping;
    }
    step(dt) {
      const f = (this.target - this.v) * this.k - this.vel * this.d;
      this.vel += f * dt;
      this.v += this.vel * dt;
      return this.v;
    }
  }

  class CharacterAnimationEngine {
    constructor(artMap) {
      this.art = artMap; // { idle: Image, curious: Image, ... }
      this.time = 0;

      // Offscreen 512x512 face compositor
      this.faceCanvas = document.createElement('canvas');
      this.faceCanvas.width = 512;
      this.faceCanvas.height = 512;
      this.faceCtx = this.faceCanvas.getContext('2d');

      // Channel 1: Emotion
      this.emotion = 'idle';
      this.emotionPower = 1.0;
      this.styleSprings = STYLES.idle.map(v => new Spring(v, 70, 13));

      // Channel 2: Blink
      this.autoBlink = true;
      this.blinkTimer = 2.4;
      this.blinkProgress = 0; // 0=open, 1=closed
      this.manualBlink = 0;
      this.blinkMode = 'auto'; // 'auto' | 'normal' | 'smile'

      // Channel 3: Lip-sync (mouth)
      this.talkLevel = 0;
      this.talkOpen = new Spring(0, 140, 16);
      this.talkAuto = false;

      // Channel 4: Gaze
      this.gazeOffsetX = new Spring(0, 85, 13);
      this.gazeOffsetY = new Spring(0, 85, 13);
      this.saccadeTimer = 1.8;
      this.saccadeX = 0;
      this.saccadeY = 0;

      // Channel 5: Brow
      this.browLiftOffset = new Spring(0, 85, 13);
      this.browAngleOffset = new Spring(0, 85, 13);

      // Channel 6: Ear / side ornament
      this.earMood = new Spring(0, 90, 11);
      this.earTwitch = 0;

      // Channel 7: Hair secondary physics
      this.hairSway = new Spring(0, 42, 6.5);
      this.hairBounce = new Spring(0, 55, 7.5);

      // Channel 8: Body & Head
      this.bodySwayX = new Spring(0, 45, 9);
      this.bodyBobY = new Spring(0, 55, 10);
      this.bodyTilt = new Spring(0, 50, 9);
      this.headTurnX = new Spring(0, 65, 11);
      this.headNodY = new Spring(0, 65, 11);

      // Active 53-action state
      this.activeAction = 'idle_alive';
      this.activeActionMode = 'rig';

      // Demo state
      this.demoPlaying = false;
      this.demoTime = 0;
      this.demoDuration = 36.0;
      this.demoSubtitle = '';
      this.demoSceneLabel = '';
    }

    setEmotion(name, power = 1.0) {
      if (!STYLES[name]) return;
      this.emotion = name;
      this.emotionPower = clamp(power, 0, 1);
    }

    triggerAction53(actionId) {
      const act = ACTIONS_53.find(a => a.id === actionId);
      if (!act) return null;
      this.activeAction = act.id;
      this.activeActionMode = act.mode;
      this.setEmotion(act.emotion, act.power);
      this.bodySwayX.target = (act.body && act.body.sway) || 0;
      this.bodyBobY.target = (act.body && act.body.bob) || 0;
      this.bodyTilt.target = (act.body && act.body.tilt) || 0;
      this.headTurnX.target = (act.body && act.body.turn) || 0;
      this.headNodY.target = (act.body && act.body.nod) || 0;
      this.earMood.target = act.ear || 0;
      this.earTwitch = 1.0;
      return act;
    }

    startDemo() {
      this.demoPlaying = true;
      this.demoTime = 0;
    }

    stopDemo() {
      this.demoPlaying = false;
      this.talkAuto = false;
      this.talkLevel = 0;
      this.demoSubtitle = '';
      this.demoSceneLabel = '';
    }

    update(dt) {
      dt = clamp(dt, 0.001, 0.05);
      this.time += dt;

      // 36-second co-viewing demo driver
      if (this.demoPlaying) {
        this.demoTime += dt;
        if (this.demoTime >= this.demoDuration) {
          this.demoTime = 0; // loop seamlessly
        }
        const seg = COVIEWING_DEMO.find(s => this.demoTime >= s.t0 && this.demoTime < s.t1) || COVIEWING_DEMO[0];
        this.demoSceneLabel = seg.label;
        this.demoSubtitle = seg.subtitle;
        this.setEmotion(seg.emotion, seg.power);
        this.activeAction = seg.action;
        this.gazeOffsetX.target = seg.gaze[0];
        this.gazeOffsetY.target = seg.gaze[1];
        this.headTurnX.target = seg.turn;
        this.headNodY.target = seg.nod;
        this.bodyTilt.target = seg.tilt;
        this.earMood.target = seg.ear;
        // Natural speech envelope during demo
        const env = Math.max(0, Math.sin(this.time * 13.5) * 0.55 + Math.sin(this.time * 7.3) * 0.45);
        this.talkLevel = seg.talk * (0.25 + 0.75 * env);
      } else if (this.talkAuto) {
        const env = Math.max(0, Math.sin(this.time * 14.0) * 0.5 + Math.sin(this.time * 8.2) * 0.5);
        this.talkLevel = 0.2 + 0.8 * env;
      }

      // Update emotion style springs (Stage 1 identity + continuous interpolation)
      const targetStyle = STYLES[this.emotion] || STYLES.idle;
      for (let i = 0; i < 13; i++) {
        this.styleSprings[i].target = lerp(STYLES.idle[i], targetStyle[i], this.emotionPower);
        this.styleSprings[i].step(dt);
      }

      // Auto-blink state machine
      if (this.autoBlink) {
        this.blinkTimer -= dt;
        if (this.blinkTimer <= 0) {
          this.blinkTimer = 2.6 + Math.sin(this.time * 1.7) * 0.9 + 0.9;
          this.blinkProgress = 1.0;
        }
      }
      if (this.blinkProgress > 0) {
        this.blinkProgress = Math.max(0, this.blinkProgress - dt * 6.8);
      }

      // Subtle micro-saccades for living gaze
      this.saccadeTimer -= dt;
      if (this.saccadeTimer <= 0) {
        this.saccadeTimer = 1.6 + Math.abs(Math.sin(this.time * 2.3)) * 1.8;
        this.saccadeX = Math.sin(this.time * 5.1) * 1.3;
        this.saccadeY = Math.cos(this.time * 3.7) * 0.8;
      }

      // Step independent channel springs
      this.talkOpen.target = clamp(this.talkLevel, 0, 1);
      this.talkOpen.step(dt);
      this.gazeOffsetX.step(dt);
      this.gazeOffsetY.step(dt);
      this.browLiftOffset.step(dt);
      this.browAngleOffset.step(dt);
      this.earMood.step(dt);
      this.earTwitch = Math.max(0, this.earTwitch - dt * 3.2);

      const prevSway = this.bodySwayX.v;
      const prevBob = this.bodyBobY.v;
      this.bodySwayX.step(dt);
      this.bodyBobY.step(dt);
      this.bodyTilt.step(dt);
      this.headTurnX.step(dt);
      this.headNodY.step(dt);

      // Secondary hair physics driven by body/head velocity + gentle veranda breeze
      const breeze = Math.sin(this.time * 1.6) * 1.8 + Math.sin(this.time * 3.1) * 0.6;
      const velX = (this.bodySwayX.v - prevSway) / dt;
      const velY = (this.bodyBobY.v - prevBob) / dt;
      this.hairSway.target = clamp(-velX * 0.14 - this.bodyTilt.v * 0.35 + breeze, -10, 10);
      this.hairBounce.target = clamp(-velY * 0.12, -8, 8);
      this.hairSway.step(dt);
      this.hairBounce.step(dt);
    }

    render(ctx, width, height) {
      if (!this.art || !this.art.idle) return;
      const t = this.time;

      // 1. Compose the 512x512 face with Stage 1 common identity + Stage 3 original iris/eye texture
      this._composeFace512();

      // 2. Render full character onto target canvas with continuous body/head/hair/ear motion
      ctx.save();
      ctx.clearRect(0, 0, width, height);

      // Breathing cycle (continuous)
      const breath = Math.sin(t * 2.1);
      const breathY = breath * 2.2;
      const breathScaleY = 1.0 + breath * 0.006;

      // Scale to fit target canvas
      const scale = Math.min(width, height) / 512;
      ctx.translate(width * 0.5, height * 0.5);
      ctx.scale(scale, scale);

      // Body transform anchored near lower torso (256, 460)
      const swayX = this.bodySwayX.v + Math.sin(t * 0.9) * 1.8;
      const bobY = this.bodyBobY.v + breathY;
      const tiltRad = (this.bodyTilt.v + Math.sin(t * 0.7) * 0.6) * Math.PI / 180;

      ctx.translate(swayX, 204 + bobY);
      ctx.rotate(tiltRad);
      ctx.scale(1.0, breathScaleY);
      ctx.translate(-256, -460);

      // Draw composed base character
      ctx.drawImage(this.faceCanvas, 0, 0);

      // Channel 6: Ear / side-ornament reactive overlay (subtle articulated wing/hair-ribbon motion)
      const earAngle = (this.earMood.v * 6.5 + Math.sin(t * 18) * this.earTwitch * 4.5) * Math.PI / 180;
      if (Math.abs(earAngle) > 0.005) {
        // Left & right upper-head ornament/ear-region subtle articulation from idle donor
        for (const side of [-1, 1]) {
          const px = side === -1 ? 228 : 374;
          const py = 178;
          ctx.save();
          ctx.translate(px, py);
          ctx.rotate(side * earAngle);
          ctx.beginPath();
          ctx.ellipse(0, 0, 26, 20, 0, 0, Math.PI * 2);
          ctx.clip();
          ctx.drawImage(this.art.idle, px - 26, py - 20, 52, 40, -26, -20, 52, 40);
          ctx.restore();
        }
      }

      // Channel 7: Hair secondary motion (bangs & side-locks swaying smoothly over brow/cheek)
      const hSway = this.hairSway.v;
      const hBounce = this.hairBounce.v;
      ctx.save();
      ctx.translate(hSway * 0.32, hBounce * 0.25);
      ctx.clip(new Path2D(HAIR_MASK_PATH));
      ctx.drawImage(this.art.idle, 0, 0);
      ctx.restore();

      ctx.restore();
    }

    _composeFace512() {
      const c = this.faceCtx;
      const s = this.styleSprings.map(sp => sp.v);
      let [open, slant, brow, lift, size, gx, gy, curve, width, gap, flush, tear, asym] = s;

      // Apply independent channels on top of emotion state
      const blinkAmt = Math.max(this.manualBlink, Math.sin(this.blinkProgress * Math.PI));
      const smileEye = this.blinkMode === 'smile' ||
        (this.blinkMode === 'auto' && ['happy', 'laugh', 'laugh_big'].includes(this.emotion));
      if (this.blinkMode === 'normal') {
        open = 0;
      } else {
        open = open * (1.0 - blinkAmt);
      }

      // Independent gaze + head-turn parallax
      const turnX = this.headTurnX.v;
      const nodY = this.headNodY.v;
      gx = clamp(gx + this.gazeOffsetX.v + this.saccadeX + turnX * 0.22, -7.5, 7.5);
      gy = clamp(gy + this.gazeOffsetY.v + this.saccadeY + nodY * 0.18, -5.5, 5.5);

      // Independent brow offsets
      lift += this.browLiftOffset.v;
      brow += this.browAngleOffset.v;

      // Independent lip-sync
      const speech = clamp(this.talkOpen.v, 0, 1);

      const ink = '#300e20';
      const skin = '#fee8dd';
      const stroke = (path, w, col = ink) => { c.strokeStyle = col; c.lineWidth = w; c.stroke(new Path2D(path)); };
      const fill = (path, col) => { c.fillStyle = col; c.fill(new Path2D(path)); };
      const ellipse = (x, y, a, b, col) => { c.beginPath(); c.ellipse(x, y, a, b, 0, 0, Math.PI * 2); c.fillStyle = col; c.fill(); };

      // Base common donor (Stage 1 identity lock)
      c.clearRect(0, 0, 512, 512);
      c.drawImage(this.art.idle, 0, 0);
      c.lineCap = 'round';
      c.lineJoin = 'round';

      // Clear facial feature zone with base skin tone
      fill(SAFE_FACE_PATH, skin);
      fill('M317 202 L319 177 L343 181 L342 199Z', skin);

      // Slight facial feature parallax from headTurnX / headNodY
      const faceShiftX = turnX * 0.35;
      const faceShiftY = nodY * 0.30;

      // Eyes & cheeks (left & right)
      for (const d of [1, -1]) {
        const x = (d === 1 ? 277 : 343) + faceShiftX;
        const y = (d === 1 ? 227 : 223) + faceShiftY;
        c.save();
        c.translate(x, y);
        c.scale(d, 1);

        // Cheek flush
        const cheek = c.createRadialGradient(0, 16, 0, 0, 16, 16);
        cheek.addColorStop(0, 'rgba(245,75,112,' + (flush * 0.64).toFixed(3) + ')');
        cheek.addColorStop(1, 'rgba(245,75,112,0)');
        ellipse(0, 16, 16, 7, cheek);
        for (let k = -1; k <= 1; k++) stroke('M' + (k * 5 - 2) + ' 15 l2 2', 1, '#c0687388');

        const a = Math.max(0, open * (1 + d * asym * (this.emotion === 'smug' ? 0.035 : 0.018)));
        const top = -10 * a;
        const bottom = 10 * a;
        const end = 18;
        const rise = (smileEye ? 10 : ['sleep', 'sleepy'].includes(this.emotion) ? -4 : 4) * (1 - Math.min(1, a));
        const outer = -slant * Math.min(1, a * 2);
        const inner = slant * Math.min(1, a * 2);
        const upper = 'M-19 ' + (outer + top * 0.6) + ' Q-5 ' + (top * 1.45 - rise) + ' ' + end + ' ' + (inner + top * 0.55);
        const socket = upper + ' Q7 ' + (bottom * 2.62 - rise) + ' -19 ' + (outer + top * 0.6) + 'Z';

        if (a > 0.03) {
          fill(socket, '#fff7ef');
          c.save();
          c.clip(new Path2D(socket));
          c.scale(d, 1);
          c.translate(gx, gy);
          c.beginPath();
          c.ellipse(0, 0, 11.7 * size, 12.5 * size, 0, 0, Math.PI * 2);
          c.clip();
          // Stage 3 texture preservation: sample original high-res iris from `curious` WebP
          const irisSrc = this.art.curious || this.art.idle;
          c.drawImage(irisSrc, 330, 210, 27, 27, -12 * size, -13 * size, 24 * size, 26 * size);
          if (this.emotion === 'surprise' && this.emotionPower > 0.3) {
            c.globalAlpha = this.emotionPower * 0.85;
            ellipse(0, 0, 15, 16, '#fff7ec');
            c.beginPath();
            c.ellipse(0, 0, 11, 12, 0, 0, Math.PI * 2);
            c.lineWidth = 2.1;
            c.strokeStyle = ink;
            c.stroke();
          }
          if (this.emotion === 'excited' && this.emotionPower > 0.3) {
            c.globalAlpha = this.emotionPower;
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
          if (this.emotion === 'cry') stroke('M-11 12 q2 5 1 11', 2, '#b7dbe7');
          c.globalAlpha = 1;
        }
        c.restore();
      }

      // Restore bangs from idle donor, then draw independent brows clipped to skin
      c.save();
      c.clip(new Path2D(HAIR_MASK_PATH));
      c.drawImage(this.art.idle, 0, 0);
      c.restore();

      c.save();
      c.clip(new Path2D(BROW_CLIP_PATH));
      for (const d of [1, -1]) {
        const y = 194 - lift + d * asym + faceShiftY * 0.7;
        c.save();
        c.translate((d === 1 ? 274 : 340) + faceShiftX * 0.8, y);
        c.scale(d, 1);
        stroke('M-19 ' + (-brow) + ' Q-5 -7 16 ' + brow, 1.7 + Math.abs(brow) * 0.076, '#482032');
        c.restore();
      }
      c.restore();

      // Side lock & nose
      c.save();
      c.clip(new Path2D(LEFT_GUARD_PATH));
      c.drawImage(this.art.idle, 0, 0);
      c.restore();
      fill('M365 197 Q368 214 361 225 Q373 217 373 201 Z', '#e7ddeb');
      stroke('M365 197 Q368 214 361 225 Q373 217 373 201', 1, '#543641');
      stroke('M' + (316 + faceShiftX * 0.85) + ' ' + (239 + faceShiftY * 0.85) + ' l1 0.45', 1.2, '#996566');

      // Mouth (independent lip-sync preserving emotional curvature & wave)
      c.save();
      c.translate(313 + faceShiftX * 0.9, 253 + faceShiftY * 0.95);
      const w = lerp(width, 14, speech * 0.72);
      const h = lerp(gap, 14, speech);
      const skew = this.emotion === 'smug' ? 5 * this.emotionPower : 0;
      const wave = ['angry', 'confused', 'cry', 'worry', 'sad', 'tear'].includes(this.emotion) ? this.emotionPower * 3.6 : 0;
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
        c.save();
        c.clip(new Path2D(lips));
        ellipse(0, 4, w * 0.92, h * 0.6, '#ec8085');
        if (this.emotion === 'laugh_big' || (this.emotion === 'laugh' && h > 9)) {
          ellipse(0, -5, Math.min(17, w * 0.85), 4, '#fff7eb');
        }
        c.restore();
      }
      stroke(lips, 1.5 + Math.abs(brow) * 0.045);
      c.restore();
    }

    getTelemetry() {
      return {
        emotion: this.emotion,
        power: +this.emotionPower.toFixed(2),
        blink: +Math.max(this.manualBlink, Math.sin(this.blinkProgress * Math.PI)).toFixed(2),
        mouth: +this.talkOpen.v.toFixed(2),
        gazeX: +this.gazeOffsetX.v.toFixed(1),
        gazeY: +this.gazeOffsetY.v.toFixed(1),
        browLift: +this.browLiftOffset.v.toFixed(1),
        ear: +this.earMood.v.toFixed(2),
        hairSway: +this.hairSway.v.toFixed(1),
        headTurn: +this.headTurnX.v.toFixed(1),
        bodyTilt: +this.bodyTilt.v.toFixed(1),
        action: this.activeAction,
        actionMode: this.activeActionMode
      };
    }
  }

  global.EngawaEngineV1 = {
    STYLES,
    ACTIONS_53,
    COVIEWING_DEMO,
    CharacterAnimationEngine
  };
})(typeof window !== 'undefined' ? window : globalThis);
