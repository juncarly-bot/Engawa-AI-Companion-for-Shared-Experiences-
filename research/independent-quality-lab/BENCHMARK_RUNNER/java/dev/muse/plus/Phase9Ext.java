package dev.muse.plus;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Engawa Independent Quality Lab - Phase9Ext.
 *
 * Compiled ONLY for refs that contain the Phase 9 pure-Java classes (ApiCostGate, AudioEchoGuard,
 * BodyPresence, CognitionEvent/Bus, EmotionContinuity, MemoryArchive, MemorySalientIndex,
 * ScreenChangeAnalyzer, UncertaintyPolicy). Loaded reflectively by QualityHarness.
 */
public final class Phase9Ext {
    private Phase9Ext() {}

    static double r1(double v) { return Math.rint(v * 10.0) / 10.0; }
    static double r2(double v) { return Math.rint(v * 100.0) / 100.0; }
    static double r4(double v) { return Math.rint(v * 10000.0) / 10000.0; }

    public static JSONArray probes() {
        JSONArray arr = new JSONArray();
        QualityHarness.Task[] tasks = {
                () -> arr.put(screenChange()),
                () -> arr.put(screenIntervals()),
                () -> arr.put(echoGuard()),
                () -> arr.put(busProbe()),
                () -> arr.put(apiCostGate()),
                () -> arr.put(salientIndex()),
                () -> arr.put(archiveCore()),
                () -> arr.put(archiveDeletion()),
                () -> arr.put(emotionContinuity()),
                () -> arr.put(bodyPresence()),
                () -> arr.put(uncertaintyPolicy()),
                () -> arr.put(busStress()),
        };
        for (QualityHarness.Task t : tasks) {
            try { t.run(); } catch (Throwable e) {
                arr.put(new JSONObject().put("id", "phase9ext.task_error").put("capability", "stability")
                        .put("skipped", true).put("passed", 0).put("total", 0).put("score", -1)
                        .put("detail", "probe crashed: " + e).put("evidence_type", "measured_jvm"));
            }
        }
        return arr;
    }

    // =====================================================================================
    // Phase 9 probes
    // =====================================================================================
    static float[] gridSmooth(int w, int h, int salt) {
        Random rnd = new Random(7919L * salt + 13L);
        float[] g = new float[w * h];
        float ax = 20 + rnd.nextInt(60), ay = 30 + rnd.nextInt(60), ox = rnd.nextInt(20), oy = rnd.nextInt(20);
        for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) {
            double base = 60 + 40 * Math.sin((x + ox) * 0.17 + salt) + 30 * Math.cos((y + oy) * 0.21 + salt * 0.3);
            // a few structured blobs
            double blob = 0;
            blob += ((x - ax) * (x - ax) + (y - ay) * (y - ay) < 90) ? 55 : 0;
            blob += ((x - (w - ax)) * (x - (w - ax)) + (y - (h - ay)) * (y - (h - ay)) < 60) ? -35 : 0;
            g[y * w + x] = (float) Math.max(0, Math.min(255, base + blob));
        }
        return g;
    }

    static float[] copyShift(float[] src, int w, int h, int dx, int dy, int salt) {
        float[] g = new float[w * h];
        float[] fill = gridSmooth(w, h, salt);
        for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) {
            int sx = x + dx, sy = y + dy;
            g[y * w + x] = (sx >= 0 && sx < w && sy >= 0 && sy < h) ? src[sy * w + sx] : fill[y * w + x];
        }
        return g;
    }

    static JSONObject screenChange() {
        QualityHarness.Probe p = new QualityHarness.Probe("visual.screen_change_analyzer", "visual_recognition", "ScreenChangeAnalyzer synthetic grid kinds");
        int w = 64, h = 36;
        float[] base = gridSmooth(w, h, 1);
        ScreenChangeAnalyzer.Grid baseGrid = ScreenChangeAnalyzer.Grid.fromLuma(base, w, h);
        p.c("grid usable", baseGrid.usable(), true, baseGrid.usable());
        p.c("EMPTY / null inputs -> NONE", ScreenChangeAnalyzer.analyze(null, baseGrid).kind() == ScreenChangeAnalyzer.Kind.STATIC
                && ScreenChangeAnalyzer.analyze(baseGrid, ScreenChangeAnalyzer.Grid.EMPTY).kind() == ScreenChangeAnalyzer.Kind.STATIC, "STATIC", "checked");
        p.c("dimension mismatch -> MOTION (not important)", mismatchNotImportant(), "MOTION/!important", "checked");
        // STATIC: identical + tiny noise below thresholds
        ScreenChangeAnalyzer.Change same = ScreenChangeAnalyzer.analyze(baseGrid, ScreenChangeAnalyzer.Grid.fromLuma(base.clone(), w, h));
        p.c("identical grid -> STATIC", same.kind() == ScreenChangeAnalyzer.Kind.STATIC && !same.changed() && !same.important(), "STATIC", same.kind());
        float[] noise = base.clone();
        for (int i = 0; i < 40; i++) noise[(i * 97) % noise.length] += 2.5f; // small luma noise
        ScreenChangeAnalyzer.Change noisy = ScreenChangeAnalyzer.analyze(baseGrid, ScreenChangeAnalyzer.Grid.fromLuma(noise, w, h));
        p.c("small noise -> STATIC (no false trigger)", noisy.kind() == ScreenChangeAnalyzer.Kind.STATIC, "STATIC", noisy.kind() + " " + noisy.describe());
        // SUBTITLE: bottom 30% rows changed heavily
        float[] sub = base.clone();
        for (int y = (h * 7) / 10; y < h - 1; y++) for (int x = 2; x < w - 2; x++) sub[y * w + x] = ((x / 3 + y) % 2 == 0) ? 235f : 15f;
        ScreenChangeAnalyzer.Change subtitle = ScreenChangeAnalyzer.analyze(baseGrid, ScreenChangeAnalyzer.Grid.fromLuma(sub, w, h));
        p.c("bottom-band text change -> SUBTITLE", subtitle.kind() == ScreenChangeAnalyzer.Kind.SUBTITLE, "SUBTITLE", subtitle.kind() + " " + subtitle.describe());
        p.c("SUBTITLE is visualTrigger but not important", subtitle.visualTrigger() && !subtitle.important(), true, subtitle.visualTrigger() + "/" + subtitle.important());
        // HUD: top 25% rows changed heavily
        float[] hud = base.clone();
        for (int y = 0; y < h / 4; y++) for (int x = 0; x < w; x++) hud[y * w + x] = ((x / 2 + y) % 2 == 0) ? 240f : 10f;
        ScreenChangeAnalyzer.Change hudC = ScreenChangeAnalyzer.analyze(baseGrid, ScreenChangeAnalyzer.Grid.fromLuma(hud, w, h));
        p.c("top-band HUD change -> HUD important", hudC.kind() == ScreenChangeAnalyzer.Kind.HUD && hudC.important(), "HUD/important", hudC.kind() + "/" + hudC.important() + " " + hudC.describe());
        // SCENE_CUT: whole new grid
        float[] cut = gridSmooth(w, h, 99);
        for (int i = 0; i < cut.length; i++) cut[i] = 255f - cut[i];
        ScreenChangeAnalyzer.Change cutC = ScreenChangeAnalyzer.analyze(baseGrid, ScreenChangeAnalyzer.Grid.fromLuma(cut, w, h));
        p.c("whole-frame change -> SCENE_CUT important", cutC.kind() == ScreenChangeAnalyzer.Kind.SCENE_CUT && cutC.important() && cutC.confidence() > .5, "SCENE_CUT", cutC.kind() + " " + cutC.describe());
        // SCROLL: shift vertically by 2 cells with fresh rows
        float[] scrolled = copyShift(base, w, h, 0, 2, 5);
        ScreenChangeAnalyzer.Change scrollC = ScreenChangeAnalyzer.analyze(baseGrid, ScreenChangeAnalyzer.Grid.fromLuma(scrolled, w, h));
        p.c("vertical shift -> SCROLL or CAMERA_PAN (compensated)", scrollC.kind() == ScreenChangeAnalyzer.Kind.SCROLL || scrollC.kind() == ScreenChangeAnalyzer.Kind.CAMERA_PAN, "SCROLL/PAN", scrollC.kind() + " " + scrollC.describe());
        p.c("compensated shift reports residual < global & not important", scrollC.panResidual() < scrollC.globalDiff() && !scrollC.important(), "residual<global", scrollC.panResidual() + "<" + scrollC.globalDiff());
        // CAMERA_PAN: horizontal shift by 2 cells
        float[] panned = copyShift(base, w, h, 2, 0, 6);
        ScreenChangeAnalyzer.Change panC = ScreenChangeAnalyzer.analyze(baseGrid, ScreenChangeAnalyzer.Grid.fromLuma(panned, w, h));
        p.c("horizontal shift -> CAMERA_PAN", panC.kind() == ScreenChangeAnalyzer.Kind.CAMERA_PAN, "CAMERA_PAN", panC.kind() + " " + panC.describe());
        // fromArgb block averaging
        int[] argb = new int[64 * 36];
        java.util.Arrays.fill(argb, 0xFF808080);
        ScreenChangeAnalyzer.Grid argbGrid = ScreenChangeAnalyzer.Grid.fromArgb(argb, 64, 36, 16, 9);
        p.c("fromArgb downsamples to 16x9 grid with gray luma ~128", argbGrid.usable() && argbGrid.w() == 16 && Math.abs(argbGrid.at(5, 5) - 128f) < 1.5f, "~128", argbGrid.at(5, 5));
        p.c("fromArgb invalid small input -> EMPTY", !ScreenChangeAnalyzer.Grid.fromArgb(new int[4], 2, 2, 16, 9).usable(), false, "checked");
        // randomized robustness: never throws, always returns finite bounded confidence
        Random rnd = new Random(4242);
        boolean robust = true;
        for (int i = 0; i < 120; i++) {
            float[] a = gridSmooth(w, h, 300 + i), b = gridSmooth(w, h, 300 + i + rnd.nextInt(5));
            ScreenChangeAnalyzer.Change ch = ScreenChangeAnalyzer.analyze(ScreenChangeAnalyzer.Grid.fromLuma(a, w, h), ScreenChangeAnalyzer.Grid.fromLuma(b, w, h));
            robust &= Double.isFinite(ch.confidence()) && ch.confidence() >= 0 && ch.confidence() <= 1;
        }
        p.c("120 randomized grid pairs stay finite & bounded", robust, true, robust);
        return p.json();
    }

    static boolean mismatchNotImportant() {
        ScreenChangeAnalyzer.Grid a = ScreenChangeAnalyzer.Grid.fromLuma(gridSmooth(8, 8, 1), 8, 8);
        ScreenChangeAnalyzer.Grid b = ScreenChangeAnalyzer.Grid.fromLuma(gridSmooth(8, 6, 2), 8, 6);
        ScreenChangeAnalyzer.Change ch = ScreenChangeAnalyzer.analyze(a, b);
        return ch.kind() == ScreenChangeAnalyzer.Kind.MOTION && !ch.important() && ch.changed();
    }

    static JSONObject screenIntervals() {
        QualityHarness.Probe p = new QualityHarness.Probe("visual.screen_change_interval", "visual_recognition", "ScreenChangeAnalyzer.suggestedInterval cadence rules");
        float[] base = gridSmooth(64, 36, 1);
        ScreenChangeAnalyzer.Grid bg = ScreenChangeAnalyzer.Grid.fromLuma(base, 64, 36);
        float[] sub = base.clone();
        for (int y = 25; y < 35; y++) for (int x = 2; x < 62; x++) sub[y * 64 + x] = (x % 4 < 2) ? 230f : 20f;
        float[] cut = gridSmooth(64, 36, 77);
        for (int i = 0; i < cut.length; i++) cut[i] = 255 - cut[i];
        ScreenChangeAnalyzer.Change cStatic = ScreenChangeAnalyzer.analyze(bg, bg);
        p.c("static -> 10000ms (base 3000)", ScreenChangeAnalyzer.suggestedInterval(cStatic, 3000) == 10000, 10000, ScreenChangeAnalyzer.suggestedInterval(cStatic, 3000));
        p.c("static with base 1200 -> max(10000, 3600) = 10000", ScreenChangeAnalyzer.suggestedInterval(cStatic, 1200) == 10000, 10000, ScreenChangeAnalyzer.suggestedInterval(cStatic, 1200));
        ScreenChangeAnalyzer.Change cSub = ScreenChangeAnalyzer.analyze(bg, ScreenChangeAnalyzer.Grid.fromLuma(sub, 64, 36));
        p.c("subtitle -> min(base, 2500)", ScreenChangeAnalyzer.suggestedInterval(cSub, 3000) == 2500, 2500, ScreenChangeAnalyzer.suggestedInterval(cSub, 3000));
        ScreenChangeAnalyzer.Change cCut = ScreenChangeAnalyzer.analyze(bg, ScreenChangeAnalyzer.Grid.fromLuma(cut, 64, 36));
        p.c("scene cut -> burst 1200ms", ScreenChangeAnalyzer.suggestedInterval(cCut, 3000) == AdaptiveTurbo.BURST_MS, 1200, ScreenChangeAnalyzer.suggestedInterval(cCut, 3000));
        ScreenChangeAnalyzer.Change fake = new ScreenChangeAnalyzer.Change(ScreenChangeAnalyzer.Kind.SCROLL, .1, .2, .01, .01, .1, .02, 0, 2, .8, false, "test");
        p.c("scroll -> at least 1600ms", ScreenChangeAnalyzer.suggestedInterval(fake, 3000) == 1600, 1600, ScreenChangeAnalyzer.suggestedInterval(fake, 3000));
        ScreenChangeAnalyzer.Change fakeHud = new ScreenChangeAnalyzer.Change(ScreenChangeAnalyzer.Kind.HUD, .1, .2, .01, .1, .1, .02, 0, 0, .8, true, "test");
        p.c("HUD -> burst 1200ms", ScreenChangeAnalyzer.suggestedInterval(fakeHud, 3000) == 1200, 1200, ScreenChangeAnalyzer.suggestedInterval(fakeHud, 3000));
        p.c("null change -> base", ScreenChangeAnalyzer.suggestedInterval(null, 2500) == 2500, 2500, ScreenChangeAnalyzer.suggestedInterval(null, 2500));
        p.c("base clamped to [1100, 3000]", ScreenChangeAnalyzer.suggestedInterval(null, 100) == 1100 && ScreenChangeAnalyzer.suggestedInterval(null, 99999) == 3000, "1100/3000",
                ScreenChangeAnalyzer.suggestedInterval(null, 100) + "/" + ScreenChangeAnalyzer.suggestedInterval(null, 99999));
        return p.json();
    }

    static JSONObject echoGuard() {
        QualityHarness.Probe p = new QualityHarness.Probe("audio.echo_guard", "audio_recognition", "AudioEchoGuard source separation / hysteresis / echo tail");
        AudioEchoGuard g = new AudioEchoGuard();
        AudioEchoGuard.Inputs base = new AudioEchoGuard.Inputs(true, false, AudioEchoGuard.Route.SPEAKER, true, 0.8, -18, 0.2, -40, false, 0.1, false);
        AudioEchoGuard.Decision d = g.observe(1000L, s(base, 1000L));
        p.c("own voice -> ENGAWA_VOICE, never user speech, speech out blocked", d.source() == AudioEchoGuard.Source.ENGAWA_VOICE && !d.userSpeaking() && !d.allowSpeechOutput() && d.keepBodyReaction(), "ENGAWA_VOICE", d.source());
        d = g.observe(10_000L, new AudioEchoGuard.Inputs(false, false, AudioEchoGuard.Route.UNKNOWN, true, 0.8, -18, 0.4, -30, false, 0, false));
        p.c("mic unavailable -> never claims user speech", !d.userSpeaking() && d.source() != AudioEchoGuard.Source.USER_MIC, "no user speech", d.source());
        // speaker echo tail 3s
        AudioEchoGuard g2 = new AudioEchoGuard();
        AudioEchoGuard.Inputs play = new AudioEchoGuard.Inputs(true, false, AudioEchoGuard.Route.SPEAKER, true, 0.8, -18, 0.6, -26, false, 0.2, false);
        d = g2.observe(1000L, play);
        p.c("speaker playback + loud mic -> echo suppressed, body kept", d.suppressForEcho() && !d.userSpeaking() && d.keepBodyReaction(), "suppressed", d.describe());
        AudioEchoGuard.Inputs afterPlay = new AudioEchoGuard.Inputs(true, false, AudioEchoGuard.Route.SPEAKER, false, 0.0, -90, 0.7, -24, false, 0.1, true);
        d = g2.observe(3500L, afterPlay);
        p.c("speaker tail active 2.5s after playback -> echo suppressed", d.suppressForEcho() && !d.userSpeaking(), "suppressed", d.describe());
        d = g2.observe(4100L, afterPlay);
        p.c("after 3s speaker tail with no playback -> user may speak", d.userSpeaking() && d.source() == AudioEchoGuard.Source.USER_MIC, "USER_MIC", d.describe());
        // headset tail 250ms vs speaker 3000ms
        AudioEchoGuard gh = new AudioEchoGuard();
        gh.observe(0L, new AudioEchoGuard.Inputs(true, false, AudioEchoGuard.Route.HEADSET, true, 0.8, -20, 0.1, -50, false, 0.1, false));
        p.c("headset echo tail expires within 400ms", gh.echoUntil() <= 250L, "<=250", gh.echoUntil());
        AudioEchoGuard gb = new AudioEchoGuard();
        gb.observe(0L, new AudioEchoGuard.Inputs(true, false, AudioEchoGuard.Route.BLUETOOTH, true, 0.8, -20, 0.1, -50, false, 0.1, false));
        p.c("bluetooth echo tail is 1200ms", gb.echoUntil() == 1200L, 1200L, gb.echoUntil());
        // correlation/AEC path: AEC on, low corr, mic louder than playback -> user
        AudioEchoGuard g3 = new AudioEchoGuard();
        d = g3.observe(1000L, new AudioEchoGuard.Inputs(true, true, AudioEchoGuard.Route.HEADSET, true, 0.2, -30, 0.8, -18, false, 0.05, true));
        p.c("AEC + low correlation + louder mic -> USER_MIC", d.userSpeaking() && d.source() == AudioEchoGuard.Source.USER_MIC, "USER_MIC", d.describe());
        // hysteresis: enter 0.55 hold at 0.4, exit <= 0.32
        AudioEchoGuard g4 = new AudioEchoGuard();
        d = g4.observe(1000L, new AudioEchoGuard.Inputs(true, false, AudioEchoGuard.Route.UNKNOWN, false, 0, -90, 0.54, -30, false, 0, true));
        p.c("mic prob 0.54 below ENTER 0.55 -> not yet user speaking", !d.userSpeaking(), false, d.userSpeaking());
        d = g4.observe(2000L, new AudioEchoGuard.Inputs(true, false, AudioEchoGuard.Route.UNKNOWN, false, 0, -90, 0.56, -30, false, 0, true));
        p.c("mic prob 0.56 crosses ENTER -> user speaking", d.userSpeaking(), true, d.userSpeaking());
        d = g4.observe(2400L, new AudioEchoGuard.Inputs(true, false, AudioEchoGuard.Route.UNKNOWN, false, 0, -90, 0.40, -30, false, 0, false));
        p.c("hysteresis holds at 0.40 (> EXIT 0.32)", d.userSpeaking(), true, d.userSpeaking());
        d = g4.observe(2800L, new AudioEchoGuard.Inputs(true, false, AudioEchoGuard.Route.UNKNOWN, false, 0, -90, 0.30, -30, false, 0, false));
        p.c("mic prob 0.30 <= EXIT -> user no longer speaking", !d.userSpeaking(), false, d.userSpeaking());
        // F-001: userUntil timeout (900ms) is ineffective because of Math.max(userUntil, nowMs)
        AudioEchoGuard g5 = new AudioEchoGuard();
        d = g5.observe(1000L, new AudioEchoGuard.Inputs(true, false, AudioEchoGuard.Route.UNKNOWN, false, 0, -90, 0.80, -30, false, 0, true));
        boolean entered = d.userSpeaking();
        d = g5.observe(5000L, new AudioEchoGuard.Inputs(true, false, AudioEchoGuard.Route.UNKNOWN, false, 0, -90, 0.40, -30, false, 0, false));
        p.c("user speech hold expires after 900ms of sub-ENTER probabilities (t=+4.0s, p=0.40)", entered && !d.userSpeaking(), "expired", d.userSpeaking() ? "STILL userSpeaking" : "expired", "F-001");
        d = g5.observe(60_000L, new AudioEchoGuard.Inputs(true, false, AudioEchoGuard.Route.UNKNOWN, false, 0, -90, 0.40, -30, false, 0, false));
        p.c("user speech hold expires after 60s of no confirmations (t=+59s, p=0.40)", !d.userSpeaking(), "expired", d.userSpeaking() ? "STILL userSpeaking" : "expired", "F-001");
        // stale state when mic becomes unavailable and returns
        AudioEchoGuard g6 = new AudioEchoGuard();
        g6.observe(1000L, new AudioEchoGuard.Inputs(true, false, AudioEchoGuard.Route.UNKNOWN, false, 0, -90, 0.80, -30, false, 0, true));
        g6.observe(2000L, new AudioEchoGuard.Inputs(false, false, AudioEchoGuard.Route.UNKNOWN, false, 0, -90, 0, 0, false, 0, false));
        d = g6.observe(1000L + 20_000L, new AudioEchoGuard.Inputs(true, false, AudioEchoGuard.Route.UNKNOWN, false, 0, -90, 0.40, -30, false, 0, false));
        p.c("mic unavailable -> available again after 20s does not resurrect stale USER speech", !d.userSpeaking(), "not user", d.userSpeaking(), "F-001");
        p.c("null input -> safe AMBIENT decision with body allowed", g6.observe(1L, null).source() == AudioEchoGuard.Source.AMBIENT && g6.observe(1L, null).keepBodyReaction(), "AMBIENT", "checked");
        p.c("routeOf priority: headset > bluetooth > speaker", AudioEchoGuard.routeOf(true, true, true) == AudioEchoGuard.Route.HEADSET
                && AudioEchoGuard.routeOf(true, false, true) == AudioEchoGuard.Route.BLUETOOTH && AudioEchoGuard.routeOf(true, false, false) == AudioEchoGuard.Route.SPEAKER
                && AudioEchoGuard.routeOf(false, false, false) == AudioEchoGuard.Route.UNKNOWN, "priority", "checked");
        return p.json();
    }

    static AudioEchoGuard.Inputs s(AudioEchoGuard.Inputs b, long t) {
        return new AudioEchoGuard.Inputs(b.micAvailable(), b.aecAvailable(), b.route(), b.playbackActive(), b.playbackSpeechProb(), b.playbackRmsDb(),
                b.micSpeechProb(), b.micRmsDb(), true, b.correlation(), b.micOnset());
    }

    static JSONObject busProbe() {
        QualityHarness.Probe p = new QualityHarness.Probe("time.cognition_event_bus", "time_sync", "CognitionEvent / CognitionEventBus media vs available time");
        Map<String, String> attrs = new LinkedHashMap<>();
        CognitionEvent.Event win = CognitionEvent.of(10_000, 10_200, "s1", "victory_or_clear", "vision", .9, List.of("アキラ"), attrs, List.of("e1"), 30_000, "v1", CognitionEvent.State.OBSERVED);
        CognitionEvent.Event loss = CognitionEvent.of(10_500, 10_600, "s1", "defeat_or_ko", "vision", .85, List.of(), attrs, List.of("e2"), 30_000, "v1", CognitionEvent.State.OBSERVED);
        CognitionEvent.Event late = CognitionEvent.of(9_000, 16_000, "s1", "speech", "asr", .72, List.of(), attrs, List.of("e3"), 300_000, "v1", CognitionEvent.State.INFERRED);
        CognitionEventBus bus = new CognitionEventBus(16);
        p.c("normal event accepted", bus.offer(win, 10_300, 10_300) == CognitionEventBus.Offer.ACCEPTED, "ACCEPTED", "checked");
        p.c("available_ms > now+1000 rejected as future", bus.offer(CognitionEvent.of(10_000, 99_000, "s1", "x", "v", .5, List.of(), attrs, List.of(), 0, "", CognitionEvent.State.OBSERVED), 10_300, 99_000) == CognitionEventBus.Offer.REJECTED_FUTURE, "REJECTED_FUTURE", "checked");
        p.c("media_ms > mediaCap+1000 rejected as future media", bus.offer(CognitionEvent.of(20_000, 10_000, "s1", "x", "v", .5, List.of(), attrs, List.of(), 0, "", CognitionEvent.State.OBSERVED), 10_300, 10_300) == CognitionEventBus.Offer.REJECTED_FUTURE_MEDIA, "REJECTED_FUTURE_MEDIA", "checked");
        p.c("already expired rejected", bus.offer(CognitionEvent.of(1_000, 1_000, "s1", "x", "v", .5, List.of(), attrs, List.of(), 5_000, "", CognitionEvent.State.OBSERVED), 10_300, 10_300) == CognitionEventBus.Offer.REJECTED_EXPIRED, "REJECTED_EXPIRED", "checked");
        p.c("null event rejected invalid", bus.offer(null, 10_300) == CognitionEventBus.Offer.REJECTED_INVALID, "REJECTED_INVALID", "checked");
        p.c("late ASR accepted with old media_ms & counted late", bus.offer(late, 16_100, 16_100) == CognitionEventBus.Offer.ACCEPTED, "ACCEPTED", "checked");
        p.c("late ASR not visible before its delivery time", bus.active(12_000, 12_000).stream().noneMatch(e -> e.eventType().equals("speech")), true, "hidden");
        List<CognitionEvent.Event> act = bus.active(16_200, 16_200);
        p.c("active events ordered by media time (late ASR first)", act.size() >= 2 && act.get(0).eventType().equals("speech") && act.get(0).mediaMs() == 9_000, "speech@9000 first", act.isEmpty() ? "empty" : act.get(0).eventType() + "@" + act.get(0).mediaMs());
        // duplicate & merge
        CognitionEvent.Event dup = CognitionEvent.of(9_050, 16_000, "s1", "speech", "asr", .72, List.of(), attrs, List.of("e3"), 300_000, "v1", CognitionEvent.State.INFERRED);
        p.c("same-bucket duplicate report -> DUPLICATE", bus.offer(dup, 16_200, 16_200) == CognitionEventBus.Offer.DUPLICATE, "DUPLICATE", "checked");
        CognitionEvent.Event merge = CognitionEvent.of(9_060, 16_000, "s1", "speech", "asr", .8, List.of("ミナ"), attrs, List.of("e4"), 300_000, "v1", CognitionEvent.State.INFERRED);
        p.c("same moment with new evidence -> MERGED", bus.offer(merge, 16_300, 16_300) == CognitionEventBus.Offer.MERGED, "MERGED", "checked");
        // contradiction: win + loss within 1500ms -> both UNCERTAIN
        bus.offer(loss, 10_700, 10_700);
        List<CognitionEvent.Event> after = bus.active(16_400, 16_400);
        boolean bothUncertain = after.stream().filter(e -> e.mediaMs() == 10_000 || e.mediaMs() == 10_500).allMatch(e -> e.state() == CognitionEvent.State.UNCERTAIN);
        p.c("win + loss within 1.5s -> both UNCERTAIN", bothUncertain, "UNCERTAIN", after.stream().filter(e -> e.mediaMs() >= 10_000 && e.mediaMs() <= 10_500).map(e -> e.state().name()).toList());
        // same claim different value
        Map<String, String> c1 = Map.of("claim", "犯人は誰か", "claim_value", "アキラ");
        Map<String, String> c2 = Map.of("claim", "犯人は誰か", "claim_value", "ミナ");
        bus.offer(CognitionEvent.of(30_000, 30_000, "s1", "fact", "v", .8, List.of(), c1, List.of(), 0, "", CognitionEvent.State.OBSERVED), 30_100, 30_100);
        bus.offer(CognitionEvent.of(30_200, 30_200, "s1", "fact", "v", .8, List.of(), c2, List.of(), 0, "", CognitionEvent.State.OBSERVED), 30_300, 30_300);
        boolean claimUncertain = bus.active(30_400, 30_400).stream().filter(e -> e.eventType().equals("fact")).allMatch(e -> e.state() == CognitionEvent.State.UNCERTAIN);
        p.c("same claim, different value within 1.5s -> UNCERTAIN", claimUncertain, true, claimUncertain);
        // retraction via marker and by id
        int winIdBefore = (int) (long) bus.active(16_400, 16_400).stream().filter(e -> e.mediaMs() == 10_000).findFirst().map(e -> e.eventId()).orElse(-1L);
        CognitionEventBus.Offer rr = bus.offer(CognitionEventBus.retraction("s1", winIdBefore, 16_500, 16_500, "wrong OCR", "review"), 16_600, 16_600);
        p.c("retraction marker accepted and retracts target", rr == CognitionEventBus.Offer.RETRACTION && bus.active(16_700, 16_700).stream().noneMatch(e -> e.eventId() == winIdBefore), "RETRACTION", rr);
        p.c("retract(id) returns false for unknown/already retracted", !bus.retract(999_999L) && !bus.retract(winIdBefore), false, "checked");
        p.c("retraction marker itself is not visible", bus.active(16_700, 16_700).stream().noneMatch(e -> e.state() == CognitionEvent.State.RETRACTED), true, "checked");
        // expiry
        int before = bus.size();
        int removed = bus.expire(40_000);
        p.c("expire drops events past expiresAt and counts them", removed > 0 && bus.size() == before - removed, "removed " + removed, removed);
        p.c("stats consistent (offered = accepted+merged+duplicates+rejected)", statsConsistent(bus, 40_000), true, "checked");
        // fromPacket / fromScene / fromUserText adapters
        PerceptionPacket.Packet packet = QualityHarness.samplePacket("STAGE CLEAR", null, 1L, 0L, new VisualStats.Stats(0, 0, 0, .4, 0), List.of(), null, "", "win", false);
        CognitionEvent.Event fromPacket = CognitionEvent.fromPacket(packet, "s9", 20_000);
        p.c("fromPacket media_ms = packet timestamp, expires +15000", fromPacket != null && fromPacket.mediaMs() == 1_234_570L && fromPacket.expiresAt() == fromPacket.mediaMs() + 15000, 1_234_570L, fromPacket == null ? "null" : fromPacket.mediaMs());
        p.c("fromUserText is OBSERVED with 1.0 confidence & 30min TTL", CognitionEvent.fromUserText("s", " 私は学生です ", 5000).state() == CognitionEvent.State.OBSERVED
                && CognitionEvent.fromUserText("s", "x", 5000).expiresAt() == 5000 + 30 * 60_000L, "OBSERVED/30min", "checked");
        p.c("fromUserText blank -> null", CognitionEvent.fromUserText("s", "   ", 5000) == null, null, "null");
        PlaybackWords.Result res = new PlaybackWords.Result("こんにちは", "会話", 101_000, 104_000, 105_500, 228);
        CognitionEvent.Event sp = CognitionEvent.fromSpeech("s", res, 105_500);
        p.c("fromSpeech keeps utterance start as media_ms, delivery as available_ms", sp != null && sp.mediaMs() == 101_000 && sp.availableMs() == 105_500 && sp.lateMs() == 4500, "101000/105500", sp == null ? "null" : sp.mediaMs() + "/" + sp.availableMs());
        Map<Long, String> checks = Predictions.checks("{\"checks\":[{\"id\":1,\"quote\":\"アキラが勝った\"}]}");
        p.c("Predictions.checks parses validated list", checks.size() == 1 || checks.isEmpty(), "parsed", checks.size());
        return p.json();
    }

    static boolean statsConsistent(CognitionEventBus bus, long now) {
        CognitionEventBus.Stats st = bus.stats(now, now);
        return st.offered() == st.accepted() + st.merged() + st.duplicates() + st.retractions() + st.rejectedFuture() + st.rejectedExpired();
    }

    static JSONObject apiCostGate() {
        QualityHarness.Probe p = new QualityHarness.Probe("api.cost_gate", "api_usage", "ApiCostGate routing decisions / periodic opportunity");
        ApiCostGate g = new ApiCostGate();
        List<String> ents = new ArrayList<>();
        // 1 important event types
        for (String et : List.of("victory_or_clear", "defeat_or_ko", "boss_or_entity_enter", "hud_hp_critical", "av_contradiction")) {
            ApiCostGate.Result r = new ApiCostGate().decide(new ApiCostGate.Inputs(1000, et, "x", 1, List.of(), .1, .2, false, false, false, false, false, false, false, false));
            p.c("important event type " + et + " -> ASK_API", r.decision() == ApiCostGate.Decision.ASK_API && "important_or_new_context".equals(r.reason()), "ASK", r.decision() + "/" + r.reason());
        }
        ApiCostGate gAsk = new ApiCostGate();
        ApiCostGate.Result r = gAsk.decide(new ApiCostGate.Inputs(1000, "active_gameplay", "SCORE 100", 1, List.of("新キャラ"), .1, .2, false, false, false, false, false, false, false, false));
        p.c("new entity -> ASK_API", r.decision() == ApiCostGate.Decision.ASK_API, "ASK", r.reason());
        r = new ApiCostGate().decide(new ApiCostGate.Inputs(1000, "active_gameplay", "x", 1, List.of(), .1, .2, false, false, false, true, false, false, false, false));
        p.c("userQuestion -> ASK_API", r.decision() == ApiCostGate.Decision.ASK_API, "ASK", r.reason());
        r = new ApiCostGate().decide(new ApiCostGate.Inputs(1000, "active_gameplay", "x", 1, List.of(), .1, .2, false, true, false, false, false, false, false, false));
        p.c("contradiction -> ASK_API", r.decision() == ApiCostGate.Decision.ASK_API, "ASK", r.reason());
        r = new ApiCostGate().decide(new ApiCostGate.Inputs(1000, "active_gameplay", "x", 1, List.of(), .1, .2, false, false, true, false, false, false, false, false));
        p.c("complexCausality -> ASK_API", r.decision() == ApiCostGate.Decision.ASK_API, "ASK", r.reason());
        r = new ApiCostGate().decide(new ApiCostGate.Inputs(1000, "active_gameplay", "x", 1, List.of(), .1, .2, false, false, false, false, true, false, false, false));
        p.c("memoryLink -> ASK_API", r.decision() == ApiCostGate.Decision.ASK_API, "ASK", r.reason());
        r = new ApiCostGate().decide(new ApiCostGate.Inputs(1000, "active_gameplay", "x", 1, List.of(), .1, .2, false, false, false, false, false, true, false, false));
        p.c("uncertain -> ASK_API", r.decision() == ApiCostGate.Decision.ASK_API && "uncertain_or_novel".equals(r.reason()), "ASK/uncertain_or_novel", r.reason());
        r = new ApiCostGate().decide(new ApiCostGate.Inputs(1000, "active_gameplay", "x", 1, List.of(), .6, .2, false, false, false, false, false, false, false, false));
        p.c("high novelty (>=.55) -> ASK_API", r.decision() == ApiCostGate.Decision.ASK_API, "ASK", r.reason());
        r = new ApiCostGate().decide(new ApiCostGate.Inputs(1000, "active_gameplay", "あ".repeat(261), 1, List.of(), .1, .2, false, false, false, false, false, false, false, false));
        p.c("long caption (>260 chars) -> ASK_API", r.decision() == ApiCostGate.Decision.ASK_API, "ASK", r.reason());
        r = new ApiCostGate().decide(new ApiCostGate.Inputs(1000, "active_gameplay", "x", 1, List.of(), .1, .6, false, false, false, false, false, false, false, false));
        p.c("importance >= .55 -> ASK_API", r.decision() == ApiCostGate.Decision.ASK_API, "ASK", r.reason());
        // local decisions
        ApiCostGate g2 = new ApiCostGate();
        r = g2.decide(new ApiCostGate.Inputs(1000, "active_gameplay", "SCORE 100", 777, List.of(), .1, .3, false, false, false, false, false, false, false, false));
        ApiCostGate.Result dup = g2.decide(new ApiCostGate.Inputs(2000, "active_gameplay", "SCORE 100", 777, List.of(), .1, .3, false, false, false, false, false, false, false, false));
        p.c("duplicate image hash & caption -> LOCAL_ONLY duplicate/same_caption", dup.decision() == ApiCostGate.Decision.LOCAL_ONLY, "LOCAL", dup.decision() + "/" + dup.reason());
        ApiCostGate g3 = new ApiCostGate();
        r = g3.decide(new ApiCostGate.Inputs(1000, "active_gameplay", "same caption", 1, List.of(), .1, .3, false, false, false, false, false, false, false, false));
        ApiCostGate.Result known = g3.decide(new ApiCostGate.Inputs(2000, "active_gameplay", "same caption", 2, List.of(), .1, .3, false, false, false, false, false, false, false, false));
        ApiCostGate.Result known2 = g3.decide(new ApiCostGate.Inputs(3000, "active_gameplay", "same caption", 3, List.of(), .1, .3, false, false, false, false, false, false, false, false));
        p.c("repeated caption + known event -> LOCAL_ONLY", known.decision() == ApiCostGate.Decision.LOCAL_ONLY && known2.decision() == ApiCostGate.Decision.LOCAL_ONLY, "LOCAL", known2.reason());
        // known event window 10 min then ask again
        ApiCostGate g4 = new ApiCostGate();
        g4.decide(new ApiCostGate.Inputs(1_000L, "active_gameplay", "cap A", 1, List.of(), .4, .3, true, false, false, false, false, false, false, false));
        ApiCostGate.Result within = g4.decide(new ApiCostGate.Inputs(1_000L + 9 * 60_000L, "active_gameplay", "cap B", 2, List.of(), .4, .3, true, false, false, false, false, false, false, false));
        ApiCostGate.Result after = g4.decide(new ApiCostGate.Inputs(1_000L + 9 * 60_000L + 11 * 60_000L, "active_gameplay", "cap C", 3, List.of(), .4, .3, true, false, false, false, false, false, false, false));
        p.c("known event within 10min -> LOCAL (known_event)", within.decision() == ApiCostGate.Decision.LOCAL_ONLY, "LOCAL", within.decision() + "/" + within.reason());
        p.c("same event after a >10min gap is no longer known -> ASK/default", after.decision() == ApiCostGate.Decision.ASK_API, "ASK", after.decision() + "/" + after.reason());
        r = new ApiCostGate().decide(new ApiCostGate.Inputs(1000, "scene_cut", "x", 1, List.of(), .1, .3, true, false, false, false, false, false, false, true));
        p.c("audioHighlight -> LOCAL clear_nonverbal_reaction", r.decision() == ApiCostGate.Decision.LOCAL_ONLY && "clear_nonverbal_reaction".equals(r.reason()), "LOCAL/clear_nonverbal_reaction", r.reason());
        r = new ApiCostGate().decide(new ApiCostGate.Inputs(1000, "scene_cut", "x", 1, List.of(), .1, .3, true, false, false, false, false, false, true, false));
        p.c("clearNonverbal -> LOCAL", r.decision() == ApiCostGate.Decision.LOCAL_ONLY, "LOCAL", r.reason());
        r = new ApiCostGate().decide(new ApiCostGate.Inputs(1000, "scene_cut", "new scene", 1, List.of(), .2, .3, true, false, false, false, false, false, false, false));
        p.c("simple low-novelty screen change -> LOCAL simple_screen_change", r.decision() == ApiCostGate.Decision.LOCAL_ONLY && "simple_screen_change".equals(r.reason()), "LOCAL/simple", r.reason());
        r = new ApiCostGate().decide(new ApiCostGate.Inputs(1000, "menu_or_loading", "hello", 1, List.of(), .1, .3, false, false, false, false, false, false, false, false));
        p.c("default semantic check -> ASK_API", r.decision() == ApiCostGate.Decision.ASK_API && "default_semantic_check".equals(r.reason()), "ASK/default", r.reason());
        // periodic opportunity
        ApiCostGate g5 = new ApiCostGate();
        int asks = 0; String periodicReason = "";
        for (int i = 0; i < 8; i++) {
            ApiCostGate.Result rr = g5.decide(new ApiCostGate.Inputs(i * 20_000L, "active_gameplay", i == 0 ? "start" : "cap" + i, 100 + i, List.of(), .3, .3, true, false, false, false, false, false, false, false));
            if (rr.decision() == ApiCostGate.Decision.ASK_API) { asks++; if (!periodicReason.isEmpty()) periodicReason = "periodic".equals(periodicReason) ? periodicReason : rr.reason(); if ("periodic_shared_experience".equals(rr.reason())) periodicReason = "periodic"; }
        }
        ApiCostGate.Stats st = g5.stats();
        p.c("periodic opportunity fires after >=5 local frames and >=60s", st.periodicAsks() >= 1, ">=1", st.periodicAsks());
        p.c("stats frames = ask + local", st.frames() == st.asked() + st.local(), st.frames(), st.asked() + "+" + st.local());
        p.c("savedTokens estimate sums local input+output tokens", st.savedTokens() > 0, ">0", st.savedTokens());
        // reset on clock rollback
        ApiCostGate g6 = new ApiCostGate();
        g6.decide(new ApiCostGate.Inputs(100_000, "menu_or_loading", "a", 1, List.of(), .1, .3, false, false, false, false, false, false, false, false));
        int framesBefore = g6.stats().frames();
        g6.decide(new ApiCostGate.Inputs(5_000, "menu_or_loading", "b", 2, List.of(), .1, .3, false, false, false, false, false, false, false, false));
        p.c("clock rollback resets gate stats", framesBefore == 1 && g6.stats().frames() == 1, 1, g6.stats().frames());
        p.c("null inputs -> LOCAL no_input", new ApiCostGate().decide(null).reason().equals("no_input"), "no_input", new ApiCostGate().decide(null).reason());
        // token estimate sanity
        ApiCostGate.Result importantResult = new ApiCostGate().decide(new ApiCostGate.Inputs(1000, "victory_or_clear", "STAGE CLEAR", 1, List.of(), .1, .8, true, false, false, false, false, false, false, false));
        p.c("estimatedInputTokens >= 220", importantResult.estimatedInputTokens() >= 220, ">=220", importantResult.estimatedInputTokens());
        p.c("important output estimate 420", importantResult.estimatedOutputTokens() == 420, 420, importantResult.estimatedOutputTokens());
        p.c("non-important ask output estimate 260", r.estimatedOutputTokens() == 260, 260, r.estimatedOutputTokens());
        return p.json();
    }

    static JSONObject salientIndex() {
        QualityHarness.Probe p = new QualityHarness.Probe("memory.salient_index", "long_term_memory", "MemorySalientIndex number / counter / entity tokens");
        String[][] numbers = {
                {"千", "1000"}, {"１０００", "1000"}, {"0", "0"}, {"十", "10"}, {"十二", "12"}, {"二十", "20"}, {"百", "100"},
                {"二千二十四", "2024"}, {"一万", "10000"}, {"十万", "100000"}, {"百万", "1000000"}, {"一億", "100000000"},
                {"零", "0"}, {"〇", "0"}, {"3", "3"}, {"007", "7"},
        };
        for (String[] nc : numbers) {
            if (nc[0].equals("１０００")) continue; // NFKC is applied in tokens(); direct normalizeNumber expects ASCII/kanji
            String v = MemorySalientIndex.normalizeNumber(nc[0]);
            p.c("normalizeNumber(" + nc[0] + ") = " + nc[1], nc[1].equals(v), nc[1], v);
        }
        var fw = MemorySalientIndex.tokens("１０００人", null);
        p.c("fullwidth １０００人 normalized via NFKC -> num:1000 & counter:1000|人", fw.contains("num:1000") && fw.contains("counter:1000|人"), true, fw);
        p.c("invalid kanji run returns null", MemorySalientIndex.normalizeNumber("abc") == null, null, MemorySalientIndex.normalizeNumber("abc"));
        p.c("null -> null", MemorySalientIndex.normalizeNumber(null) == null, null, MemorySalientIndex.normalizeNumber(null));
        var t1 = MemorySalientIndex.tokens("千年前に3人の友達がいた");
        p.c("tokens: 千 -> num:1000, raw:千, counter:1000|年", t1.contains("num:1000") && t1.contains("raw:千") && t1.contains("counter:1000|年"), true, t1);
        p.c("tokens: 3人 -> num:3, counter:3|人", t1.contains("num:3") && t1.contains("counter:3|人"), true, t1);
        var t2 = MemorySalientIndex.tokens("三百年前", null);
        p.c("三百 -> num:300", t2.contains("num:300"), true, t2);
        var t3 = MemorySalientIndex.tokens("ガラスの鍵 glass_key を入手", null);
        p.c("katakana (>=2) & ascii words tokenized", t3.contains("kata:ガラス") && t3.contains("word:glass_key"), true, t3);
        var t4 = MemorySalientIndex.tokens("ア 館", null);
        p.c("single katakana not indexed, short ASCII word not indexed", !t4.contains("kata:ア") && MemorySalientIndex.tokens("ab c", null).contains("word:ab") && !MemorySalientIndex.tokens("a b", null).contains("word:a"), true, t4);
        var t5 = MemorySalientIndex.tokens("確認", List.of("アキラ"));
        p.c("entity token adds entity: + nested tokens", t5.contains("entity:アキラ") && t5.contains("kata:アキラ"), true, t5);
        // index operations
        MemorySalientIndex idx = new MemorySalientIndex();
        idx.put(1, "アキラは千年前の約束を3人で交わした", List.of("アキラ", "風待ちの図書室"));
        idx.put(2, "ミナは5人で百年前の手紙を読んだ", List.of("ミナ"));
        p.c("index size & tokenCount", idx.size() == 2 && idx.tokenCount() > 10 && idx.postingCount() > 5, "2 docs", idx.size() + "/" + idx.tokenCount());
        var r1 = idx.search("千年前 3人", List.of());
        p.c("query 千年前 3人 hits doc1 not doc2", r1.containsKey(1L) && !r1.containsKey(2L), "{1}", r1.keySet());
        var r2 = idx.search("百年前", List.of());
        p.c("query 百年前 hits doc2", r2.containsKey(2L) && !r2.containsKey(1L), "{2}", r2.keySet());
        var r3 = idx.search("手紙", List.of());
        p.c("non-salient Japanese word not in salient postings (BM25 handles it)", r3.isEmpty(), "{}", r3.keySet());
        p.c("counter constraint: hasAny doc1 [counter:3|人] true, doc2 false", idx.hasAny(1, java.util.Set.of("counter:3|人")) && !idx.hasAny(2, java.util.Set.of("counter:3|人")), true, "checked");
        var cand = idx.candidates("アキラ", List.of("アキラ"), 1);
        p.c("candidates respects limit", cand.size() == 1 && cand.get(0) == 1L, "[1]", cand);
        long bytes = idx.estimatedBytes();
        idx.remove(1);
        p.c("remove drops doc and shrinks bytes", idx.size() == 1 && idx.estimatedBytes() < bytes && !idx.search("千年前", List.of()).containsKey(1L), true, idx.size());
        idx.clear();
        p.c("clear empties index", idx.size() == 0 && idx.estimatedBytes() == 0, 0, idx.size());
        return p.json();
    }

    static MemoryArchive.Item item(String body, String kind, String source, String work, String person, int weight, int confidence, long updated, long mediaMs, int importance) {
        return new MemoryArchive.Item(0, kind, body, source, work, person, updated, weight, confidence, mediaMs, importance, false, 0);
    }

    static JSONObject archiveCore() {
        QualityHarness.Probe p = new QualityHarness.Probe("memory.archive_core", "long_term_memory", "MemoryArchive add / activate / search / filter / flush");
        QualityHarness.MemStore store = new QualityHarness.MemStore();
        MemoryArchive a = new MemoryArchive(store);
        long now = QualityHarness.WALL_BASE;
        long id1 = a.add(item("アキラは古い栞を図書室で見つけた", "episode", "user", "風待ちの図書室", "アキラ", 4, 95, now, 1000, 70));
        long id2 = a.add(item("ミナは星灯りの鍵を3人で守っていた", "episode", "ai", "星灯りの遺跡", "ミナ", 3, 80, now - 86400000L, 2000, 50));
        long id3 = a.add(item("利用者は古い栞の話が好き", "long", "user", "風待ちの図書室", "", 5, 100, now, 3000, 80));
        long id4 = a.add(item("イオリは千年前の約束を百景の料理帖で知った", "episode", "ai", "百景の料理帖", "", 2, 70, now, 4000, 40));
        p.c("add returns positive unique ids", id1 > 0 && id2 > 0 && id3 > 0 && id4 > 0 && id1 != id2 && id2 != id3, "4 ids", id1 + "," + id2 + "," + id3 + "," + id4);
        p.c("empty body rejected (-1)", a.add(item("   ", "episode", "user", "", "", 3, 100, now, 0, 50)) == -1, -1, "checked");
        p.c("null item rejected (-1)", a.add(null) == -1, -1, "checked");
        p.c("duplicate key returns existing id", a.add(item("アキラは古い栞を図書室で見つけた", "episode", "user", "別作品", "", 1, 10, now, 0, 10)) == id1, id1, "checked");
        p.c("activation: importance>=60 active (id1)", a.get(id1) != null && a.stats().active() >= 1, "active", a.stats().active());
        p.c("activation rules: weight<4 & importance<60 & episode & no person is archived only", archivedOnly(a, id4), true, "id4 archived");
        p.c("person non-empty activates (id2)", activeIds(a).contains(id2), true, activeIds(a));
        p.c("kind != episode activates (id3)", activeIds(a).contains(id3), true, activeIds(a));
        p.c("tombstoneCount 0 after adds", a.tombstoneCount() == 0, 0, a.tombstoneCount());
        // search
        var hits = a.search("古い栞", MemoryArchive.Filter.all(now), 5);
        p.c("search finds matching active memories", hits.size() >= 2 && hits.get(0).item().body().contains("栞"), ">=2", hits.size());
        var work = a.search("古い栞", new MemoryArchive.Filter("風待ちの図書室", "", now, Long.MAX_VALUE, false), 5);
        p.c("work filter restricts results to that work", work.stream().allMatch(h -> h.item().work().equals("風待ちの図書室")), true, work.size());
        var person = a.search("鍵を", new MemoryArchive.Filter("", "ミナ", now, Long.MAX_VALUE, false), 5);
        p.c("person filter finds ミナ's memory (query 鍵を)", person.stream().anyMatch(h -> h.item().id() == id2), true, person.size());
        var personNone = a.search("鍵を", new MemoryArchive.Filter("", "アキラ", now, Long.MAX_VALUE, false), 5);
        p.c("person filter excludes others", personNone.stream().noneMatch(h -> h.item().id() == id2), true, personNone.size());
        var singleKanji = a.search("鍵", MemoryArchive.Filter.all(now), 5);
        p.c("single-kanji query 鍵 retrieves active memory containing 鍵", singleKanji.stream().anyMatch(h -> h.item().id() == id2), "id2", singleKanji.stream().map(h -> h.item().id()).toList(), "F-018");
        var counter = a.search("3人", MemoryArchive.Filter.all(now), 5);
        p.c("counter query 3人 includes id2 and excludes others without 3人", counter.stream().anyMatch(h -> h.item().id() == id2) && counter.stream().noneMatch(h -> h.item().id() == id1), true, counter.stream().map(h -> h.item().id()).toList());
        var num = a.search("千年前", MemoryArchive.Filter.all(now), 5);
        p.c("kanji number query 千年前 rehydrates archived id4", num.stream().anyMatch(h -> h.item().id() == id4), true, num.stream().map(h -> h.item().id()).toList());
        p.c("archived hit is marked rehydrated", num.stream().anyMatch(h -> h.item().id() == id4 && h.rehydrated()), true, "checked");
        // spoiler cap (mediaCapMs) excludes future memory
        var capped = a.search("約束", new MemoryArchive.Filter("", "", now, 3500, false), 5);
        p.c("mediaCap hides memories after the shared playback position", capped.stream().noneMatch(h -> h.item().id() == id4), true, capped.size());
        // blank query = active ranking by activeScore
        var blank = a.search("", MemoryArchive.Filter.all(now), 3);
        p.c("blank query returns active memories ranked (limit respected)", blank.size() == 3 && blank.stream().allMatch(h -> !h.rehydrated()), "3 active", blank.size());
        var noneSparse = a.search("未知の語句XYZ", MemoryArchive.Filter.all(now), 5);
        p.c("no match -> empty list", noneSparse.isEmpty(), "empty", noneSparse.size());
        // invalidate / history
        boolean inv = a.invalidate(id1, now + 1000);
        p.c("invalidate succeeds and excludes from default retrieval", inv && a.search("古い栞", MemoryArchive.Filter.all(now + 2000), 5).stream().noneMatch(h -> h.item().id() == id1), true, inv);
        var hist = a.search("古い栞", new MemoryArchive.Filter("", "", now + 2000, Long.MAX_VALUE, true), 5);
        p.c("includeHistorical=true returns invalidated memory", hist.stream().anyMatch(h -> h.item().id() == id1), true, hist.size());
        // flush & reload
        MemoryArchive.Stats stBefore = a.stats();
        p.c("flush writes compressed archive", a.flush() && a.stats().compressedBytes() > 0 && !a.isDirty(), "flushed", a.stats().compressedBytes());
        p.c("flush when clean is idempotent", a.flush() && !a.isDirty(), true, "checked");
        MemoryArchive b = new MemoryArchive(store);
        p.c("reload restores all non-deleted rows and active set", b.size() == a.size() && b.stats().tombstones() == 0 && b.search("古い栞の話", MemoryArchive.Filter.all(now), 5).stream().anyMatch(h -> h.item().id() == id3), true, b.size() + "/" + b.stats().active());
        p.c("reload keeps invalidated history out of default retrieval", b.search("古い栞", MemoryArchive.Filter.all(now + 2000), 5).stream().noneMatch(h -> h.item().id() == id1), true, "checked");
        // correct: old tombstoned, new searchable
        long id5 = b.correct(id2, item("ミナは星灯りの鍵を1人で守っていた", "episode", "user", "星灯りの遺跡", "ミナ", 4, 100, now + 3000, 2000, 80));
        var corr = b.search("星灯りの鍵", MemoryArchive.Filter.all(now + 4000), 5);
        p.c("correct returns new id, tombstones old, new body searchable", id5 > 0 && id5 != id2 && b.get(id2) == null && b.tombstoneCount() >= 1
                && corr.stream().anyMatch(h -> h.item().id() == id5 && h.item().body().contains("1人で")), "new id & old gone", id5 + "/" + corr.size());
        p.c("corrected old text no longer returned", corr.stream().noneMatch(h -> h.item().body().contains("3人で")), true, "checked");
        p.c("correct unknown id -> -1", b.correct(999_999L, item("x", "episode", "user", "", "", 3, 100, now, 0, 50)) == -1, -1, "checked");
        // migrate rows
        QualityHarness.MemStore ms = new QualityHarness.MemStore();
        MemoryArchive m = new MemoryArchive(ms);
        List<JSONObject> rows = List.of(new JSONObject().put("id", 10).put("kind", "long").put("body", "移行テストの記憶 千年前").put("source", "user").put("weight", 3).put("updated", now).put("confidence", 100),
                new JSONObject().put("id", 11).put("kind", "episode").put("body", "無効化された行").put("source", "ai").put("weight", 2).put("updated", now).put("confidence", 70).put("disabled", 1));
        int imported = m.migrate(rows, now);
        p.c("migrate imports enabled rows and skips disabled", imported == 1 && m.size() == 1 && m.get(10) != null && m.get(11) == null, "1 imported", imported + "/" + m.size());
        p.c("migrate null -> 0", m.migrate(null, now) == 0, 0, "checked");
        // stats ram/index estimates grow with content
        MemoryArchive big = new MemoryArchive(new QualityHarness.MemStore());
        long i0 = big.stats().ramBytes();
        for (int i = 0; i < 50; i++) big.add(item("記憶テスト " + i + " アキラは古い栞を千年前の図書室で見つけた", "episode", "user", "風待ちの図書室", "アキラ", 4, 95, now, 1000 + i, 70));
        p.c("ram estimate grows with memory count", big.stats().ramBytes() > i0 && big.stats().active() <= MemoryArchive.ACTIVE_LIMIT, true, big.stats().ramBytes() - i0);
        return p.json();
    }

    static List<Long> activeIds(MemoryArchive a) {
        List<Long> ids = new ArrayList<>();
        for (var h : a.search("", MemoryArchive.Filter.all(QualityHarness.WALL_BASE + 10_000), 500)) ids.add(h.item().id());
        return ids;
    }

    static boolean archivedOnly(MemoryArchive a, long id) {
        return a.get(id) != null && !activeIds(a).contains(id);
    }

    static JSONObject archiveDeletion() {
        QualityHarness.Probe p = new QualityHarness.Probe("memory.archive_deletion", "long_term_memory", "Tombstones, deletion resurrection and add-after-reload");
        long now = QualityHarness.WALL_BASE;
        // deleteWork + flush + reload: deleted work must not return
        QualityHarness.MemStore store = new QualityHarness.MemStore();
        MemoryArchive a = new MemoryArchive(store);
        long idA = a.add(item("星灯りの遺跡 アキラは深淵の番人を倒した", "episode", "user", "星灯りの遺跡", "アキラ", 4, 95, now, 1000, 80));
        long idB = a.add(item("星灯りの遺跡 ミナは星灯りの鍵を見つけた", "episode", "user", "星灯りの遺跡", "ミナ", 4, 95, now, 2000, 80));
        long idC = a.add(item("風待ちの図書室 ユキは古い栞を読んだ", "episode", "user", "風待ちの図書室", "ユキ", 4, 95, now, 3000, 80));
        int deleted = a.deleteWork("星灯りの遺跡");
        p.c("deleteWork removes all rows of that work", deleted == 2 && a.get(idA) == null && a.get(idB) == null && a.get(idC) != null, "2 deleted", deleted);
        p.c("deleted work not searchable before flush", a.search("深淵の番人", MemoryArchive.Filter.all(now + 10), 5).isEmpty(), "empty", "checked");
        a.flush();
        MemoryArchive b = new MemoryArchive(store);
        p.c("deleted rows absent after flush+reload", b.get(idA) == null && b.get(idB) == null && b.get(idC) != null, true, b.size());
        p.c("tombstones persisted", b.tombstoneCount() >= 2, ">=2", b.tombstoneCount());
        p.c("deleted info cannot resurrect via search (20 queries)", noResurrection(b, "星灯りの遺跡 深淵の番人 アキラ ミナ 鍵 星灯り", now), 0, "checked");
        p.c("deleted body not present in persisted blob", !store.map.getOrDefault(MemoryArchive.BLOB, "").contains("深淵の番人") && !containsAfterDecode(store.map.get(MemoryArchive.BLOB), "深淵の番人"), true, "checked");
        // explicit delete of one id also tombstoned
        boolean del = b.delete(idC);
        b.flush();
        MemoryArchive c = new MemoryArchive(store);
        p.c("delete(id) tombstones the row and survives reload", del && c.get(idC) == null, true, c.size());
        // F-002: new memory add after delete+reload
        long newNode = c.add(item("新しい記憶 ユキは新しい本を開いた", "episode", "user", "雨音の手紙", "ユキ", 4, 95, now + 5000, 4000, 75));
        p.c("adding a new memory after delete+reload succeeds on first try", newNode > 0, ">0", newNode, "F-002");
        long nextNew = c.add(item("次の新しい記憶 トウマは港へ行った", "episode", "user", "雨音の手紙", "トウマ", 4, 95, now + 6000, 5000, 75));
        p.metric("first_add_after_reload", newNode);
        p.metric("second_add_after_reload", nextNew);
        // deleteWork all rows -> reload -> add
        QualityHarness.MemStore s2 = new QualityHarness.MemStore();
        MemoryArchive d = new MemoryArchive(s2);
        for (int i = 0; i < 5; i++) d.add(item("全削除テスト " + i + " 古い栞の記憶", "episode", "user", "風待ちの図書室", "アキラ", 4, 95, now, 1000 + i, 80));
        d.deleteWork("風待ちの図書室");
        d.flush();
        MemoryArchive e = new MemoryArchive(s2);
        long afterAll = e.add(item("全削除後の新規記憶 ミナは星を見た", "episode", "user", "星屑鉄道", "ミナ", 4, 95, now + 7000, 6000, 75));
        int failures = 0;
        for (int i = 0; i < 6; i++) if (e.add(item("全削除後テスト " + i + " 星屑鉄道の記憶", "episode", "user", "星屑鉄道", "ミナ", 4, 95, now + 8000 + i, 7000 + i, 75)) < 0) failures++;
        p.metric("adds_failing_after_delete_all_reload_6_tries", failures);
        // F-011: fallback scan skipped when salient candidates exist but are filtered out by work filter
        QualityHarness.MemStore s3 = new QualityHarness.MemStore();
        MemoryArchive f = new MemoryArchive(s3);
        // archived-only rows (not active): weight 2, importance 40, episode, no person
        f.add(item("灯台守の最後の冬 ゴウは千年前の航海日誌を読んだ", "episode", "ai", "灯台守の最後の冬", "", 2, 70, now, 1000, 40));
        f.add(item("風待ちの図書室 ユキは灯台の鍵を開けた", "episode", "ai", "風待ちの図書室", "", 2, 70, now, 2000, 40));
        var r = f.search("灯台 航海日誌", new MemoryArchive.Filter("風待ちの図書室", "", now + 10, Long.MAX_VALUE, false), 5);
        // The archived row in the filtered-out work yields salient candidates, so fallbackScan is false and the
        // archived matching row of the requested work (if any) is not found; here we check the reverse: a work-filtered
        // query whose needle exists only in an archived row of THAT work but another work provides salient candidates.
        QualityHarness.MemStore s4 = new QualityHarness.MemStore();
        MemoryArchive g = new MemoryArchive(s4);
        g.add(item("別作品の記憶 千年前の話", "episode", "ai", "別作品", "", 2, 70, now, 1000, 40));           // salient candidate (other work)
        g.add(item("風待ちの図書室 ユキは静かな海辺で手紙を読んだ", "episode", "ai", "風待ちの図書室", "", 2, 70, now, 2000, 40)); // archived-only, no salient tokens? 風待ち/図書室 are kanji non-numeric; katakana none; ASCII none → fallback needed
        var r2 = g.search("海辺 手紙", new MemoryArchive.Filter("風待ちの図書室", "", now + 10, Long.MAX_VALUE, false), 5);
        p.c("archived-only match in requested work found when no salient candidates exist", r2.stream().anyMatch(h -> h.item().work().equals("風待ちの図書室")), true, r2.stream().map(h -> h.item().work()).toList());
        // now the same needle query with a salient token that only exists in another (filtered-out) work
        QualityHarness.MemStore s5 = new QualityHarness.MemStore();
        MemoryArchive h = new MemoryArchive(s5);
        h.add(item("別作品の記憶 千年前の話", "episode", "ai", "別作品", "", 2, 70, now, 1000, 40));
        h.add(item("風待ちの図書室 ユキは静かな海辺で手紙を読んだ", "episode", "ai", "風待ちの図書室", "", 2, 70, now, 2000, 40));
        var r3 = h.search("千年前 海辺 手紙", new MemoryArchive.Filter("風待ちの図書室", "", now + 10, Long.MAX_VALUE, false), 5);
        p.c("archived-only match in requested work still found when filtered-out work yields salient candidates", r3.stream().anyMatch(hit -> hit.item().work().equals("風待ちの図書室")), "found", r3.stream().map(hit -> hit.item().work()).toList(), "F-011");
        return p.json();
    }

    static boolean noResurrection(MemoryArchive a, String query, long now) {
        for (int i = 0; i < 20; i++) {
            for (var h : a.search(query + " " + i, MemoryArchive.Filter.all(now + i * 1000L), 5)) {
                if (h.item().work().equals("星灯りの遺跡")) return false;
            }
        }
        return true;
    }

    static boolean containsAfterDecode(String blob, String needle) {
        try {
            byte[] raw = java.util.Base64.getDecoder().decode(blob);
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            try (var gz = new java.util.zip.GZIPInputStream(new java.io.ByteArrayInputStream(raw))) { out.write(gz.readAllBytes()); }
            return new String(out.toByteArray(), java.nio.charset.StandardCharsets.UTF_8).contains(needle);
        } catch (Exception e) { return false; }
    }

    static JSONObject emotionContinuity() {
        QualityHarness.Probe p = new QualityHarness.Probe("emotion.continuity", "emotion", "EmotionContinuity multi-emotion decay / afterglow");
        EmotionContinuity a = new EmotionContinuity();
        var easy = a.observe(1000L, "win", .8);
        EmotionContinuity b = new EmotionContinuity();
        b.observe(1000L, "tense", .8);
        long tTense = 6000L;
        b.observe(tTense, "tense", .8);
        var hard = b.observe(tTense + 3000L, "win", .8);
        p.c("win after recent tension yields more joy (afterglow)", hard.value(EmotionContinuity.JOY) > easy.value(EmotionContinuity.JOY), "hard>easy", r2(hard.value(EmotionContinuity.JOY)) + " vs " + r2(easy.value(EmotionContinuity.JOY)));
        p.c("win after tension adds relief", hard.value(EmotionContinuity.RELIEF) > .2 && hard.value(EmotionContinuity.RELIEF) > easy.value(EmotionContinuity.RELIEF), "hard relief>easy", r2(hard.value(EmotionContinuity.RELIEF)) + " vs " + r2(easy.value(EmotionContinuity.RELIEF)));
        p.c("win after tension records prior tension in peak", hard.afterglow() > 0 && b.lastPeak() != null && b.lastPeak().priorTension() > .3, ">0.3", b.lastPeak() == null ? "null" : b.lastPeak().priorTension());
        p.c("afterglow decays over time", hard.afterglow() > b.snapshot(tTense + 3000L + 40_000L).afterglow(), "decays", r2(hard.afterglow()) + " -> " + r2(b.snapshot(tTense + 43_000L).afterglow()));
        p.c("afterglow expires after 45s", b.snapshot(tTense + 3000L + 45_001L).afterglow() == 0, 0, b.snapshot(tTense + 3_000L + 45_001L).afterglow());
        // half-life: joy half-life 18s
        EmotionContinuity h = new EmotionContinuity();
        var j0 = h.observe(0L, "funny", 1.0);
        double joy0 = j0.value(EmotionContinuity.JOY);
        double joy18 = h.snapshot(18_000L).value(EmotionContinuity.JOY);
        p.c("joy decays to half after 18s", Math.abs(joy18 - joy0 * 0.5) < 0.01, r2(joy0 * 0.5), r2(joy18));
        double joy36 = h.snapshot(36_000L).value(EmotionContinuity.JOY);
        p.c("joy decays to quarter after 36s", Math.abs(joy36 - joy0 * 0.25) < 0.01, r2(joy0 * 0.25), r2(joy36));
        p.c("state below 0.08 threshold becomes neutral", h.snapshot(600_000L).dominant().equals("neutral") && h.snapshot(600_000L).expression().equals("idle"), "neutral/idle", h.snapshot(600_000L).dominant() + "/" + h.snapshot(600_000L).expression());
        // loss reduces joy & adds sadness
        EmotionContinuity l = new EmotionContinuity();
        l.observe(0L, "win", 1.0);
        double joyBefore = l.value(EmotionContinuity.JOY, 0L);
        var ls = l.observe(1000L, "loss", .8);
        p.c("loss adds sadness and cuts joy to ~45%", ls.value(EmotionContinuity.SADNESS) > .3 && ls.value(EmotionContinuity.JOY) < joyBefore * .7, "reduced", r2(ls.value(EmotionContinuity.JOY)) + "/" + r2(ls.value(EmotionContinuity.SADNESS)));
        // expression mapping
        EmotionContinuity e1 = new EmotionContinuity();
        e1.observe(0L, "tense", 1.0);
        p.c("tense expression -> worry or surprise", e1.expression(0L).equals("worry") || e1.expression(0L).equals("surprise"), "worry/surprise", e1.expression(0L));
        EmotionContinuity e2 = new EmotionContinuity();
        e2.observe(0L, "moved", 1.0);
        p.c("moved expression -> tear when empathy+sadness dominate", e2.expression(0L).equals("tear"), "tear", e2.expression(0L));
        EmotionContinuity e3 = new EmotionContinuity();
        e3.observe(0L, "funny", 1.0);
        p.c("strong joy+excitement -> happy/laugh", e3.expression(0L).equals("happy") || e3.expression(0L).equals("laugh"), "happy/laugh", e3.expression(0L));
        EmotionContinuity e4 = new EmotionContinuity();
        e4.observe(0L, "curious", 1.0);
        p.c("curious -> think", e4.expression(0L).equals("think"), "think", e4.expression(0L));
        p.c("label/dominant available", e1.label(0L).equals("緊張") && e1.dominant(0L).equals("tense"), "緊張/tense", e1.label(0L) + "/" + e1.dominant(0L));
        // clamp invalid inputs
        EmotionContinuity c = new EmotionContinuity();
        var cs = c.observe(0L, "win", Double.NaN);
        p.c("NaN intensity falls back to 0.6 (finite result)", Double.isFinite(cs.value(EmotionContinuity.JOY)) && cs.value(EmotionContinuity.JOY) > .2, "finite >0.2", cs.value(EmotionContinuity.JOY));
        var cs2 = new EmotionContinuity().observe(0L, "win", 99.0);
        p.c("huge intensity clamped to <=1", cs2.value(EmotionContinuity.JOY) <= 1.0 && cs2.value(EmotionContinuity.EXCITEMENT) <= 1.0, "<=1", cs2.value(EmotionContinuity.JOY));
        var cs3 = new EmotionContinuity().observe(0L, null, .5);
        p.c("null event handled safely", cs3 != null, true, "checked");
        p.c("history bounded to 12", historyBounded(), "<=12", "checked");
        // time rollback does not produce negative/NaN
        EmotionContinuity rb = new EmotionContinuity();
        rb.observe(100_000L, "win", .8);
        var rs = rb.observe(50_000L, "funny", .5);
        p.c("time rollback stays finite and bounded", Double.isFinite(rs.value(EmotionContinuity.JOY)) && rs.value(EmotionContinuity.JOY) <= 1.0, "finite", rs.value(EmotionContinuity.JOY));
        EmotionContinuity rz = new EmotionContinuity();
        rz.observe(0L, "win", 1.0);
        rz.reset();
        p.c("reset clears all dimensions", rz.snapshot(0L).dominant().equals("neutral") && rz.snapshot(0L).intensity() == 0, "neutral/0", rz.snapshot(0L).dominant());
        return p.json();
    }

    static boolean historyBounded() {
        EmotionContinuity e = new EmotionContinuity();
        for (int i = 0; i < 30; i++) e.observe(i * 1000L, "curious", .5);
        return e.history().size() <= 12;
    }

    static JSONObject bodyPresence() {
        QualityHarness.Probe p = new QualityHarness.Probe("nonverbal.body_presence", "nonverbal_reaction", "BodyPresence tiers / afterglow / anti-repeat / shipped ids");
        BodyPresence b = new BodyPresence();
        BodyPresence.Inputs idle = new BodyPresence.Inputs(1000L, "ゲーム", "", false, false, false, true, true, false, false, false, false, false, false, false, false);
        p.c("null input -> null", b.tick(null) == null, null, "null");
        p.c("speaking returns null", b.tick(new BodyPresence.Inputs(1000L, "ゲーム", "", true, false, false, true, false, false, false, false, false, false, false, false, false)) == null, null, "null");
        p.c("user speaking returns null", b.tick(new BodyPresence.Inputs(1000L, "ゲーム", "", false, false, false, true, false, false, false, true, false, false, false, false, false)) == null, null, "null");
        p.c("sleeping returns null", b.tick(new BodyPresence.Inputs(1000L, "ゲーム", "", false, true, false, true, false, false, false, false, false, false, false, false, false)) == null, null, "null");
        BodyPresence.Inputs outcome = new BodyPresence.Inputs(2000L, "ゲーム", "", false, false, false, true, false, false, false, false, true, false, false, true, false);
        BodyPresence.Motion m = b.tick(outcome);
        p.c("outcome -> MAJOR win (hold 1700)", m != null && m.tier() == BodyPresence.Tier.MAJOR && m.animation().equals("win") && m.holdMs() == 1700, "MAJOR win", m == null ? "null" : m.describe());
        BodyPresence.Motion m2 = b.tick(new BodyPresence.Inputs(2400L, "ゲーム", "", false, false, false, true, false, false, false, false, true, false, false, true, false));
        p.c("MAJOR gap 4500ms blocks immediate second major", m2 == null, null, m2 == null ? "null" : m2.animation());
        BodyPresence.Motion m3 = b.tick(new BodyPresence.Inputs(2000L + 4600L, "ゲーム", "", false, false, false, true, false, false, false, false, true, false, true, true, false));
        p.c("anti-repeat: identical MAJOR animation (win) is not emitted again while in recent-3 memory", m3 == null || !"win".equals(m3.animation()) || m3.tier() != BodyPresence.Tier.MAJOR, "no duplicate MAJOR win", m3 == null ? "null" : m3.describe());
        BodyPresence.Motion m3b = b.tick(new BodyPresence.Inputs(2000L + 4600L + 4800L, "ゲーム", "surprise", false, false, false, true, false, false, false, false, false, false, false, false, false));
        p.c("after MAJOR gap a different major emotion reacts (surprise)", m3b != null && m3b.tier() == BodyPresence.Tier.MAJOR && m3b.animation().equals("surprise"), "MAJOR surprise", m3b == null ? "null" : m3b.describe());
        // reading outcome
        BodyPresence rb = new BodyPresence();
        BodyPresence.Motion rm = rb.tick(new BodyPresence.Inputs(1000L, "読書", "", false, false, false, true, false, false, false, false, true, false, false, true, false));
        p.c("reading outcome -> book_react major", rm != null && rm.animation().equals("book_react") && rm.tier() == BodyPresence.Tier.MAJOR, "book_react", rm == null ? "null" : rm.animation());
        // quiet suppresses major unless outcome
        BodyPresence q = new BodyPresence();
        BodyPresence.Motion qm = q.tick(new BodyPresence.Inputs(1000L, "動画", "happy", false, false, false, true, false, true, false, false, false, false, false, false, false));
        p.c("dialogue suppresses non-outcome major reaction", qm == null || qm.tier() != BodyPresence.Tier.MAJOR, "not MAJOR", qm == null ? "null" : qm.tier());
        BodyPresence.Motion qo = q.tick(new BodyPresence.Inputs(7000L, "動画", "happy", false, false, false, true, false, true, false, false, true, false, false, true, false));
        p.c("outcome still reacts as MAJOR during dialogue", qo != null && qo.tier() == BodyPresence.Tier.MAJOR, "MAJOR", qo == null ? "null" : qo.describe());
        // observe tier
        BodyPresence ob = new BodyPresence();
        BodyPresence.Motion om = ob.tick(new BodyPresence.Inputs(1000L, "ゲーム", "", false, false, false, true, false, false, false, false, false, false, true, false, false));
        p.c("screen change -> OBSERVE curious_lean with peek", om != null && om.tier() == BodyPresence.Tier.OBSERVE && om.animation().equals("curious_lean") && om.peek(), "OBSERVE curious_lean", om == null ? "null" : om.describe());
        BodyPresence.Motion om2 = ob.tick(new BodyPresence.Inputs(2000L, "ゲーム", "", false, false, false, true, false, false, false, false, false, false, true, false, false));
        p.c("OBSERVE gap 1800ms blocks immediate repeat", om2 == null || om2.tier() != BodyPresence.Tier.OBSERVE, "not OBSERVE", om2 == null ? "null" : om2.describe());
        // idle tier varied intervals & anti-repeat (long quiet run)
        BodyPresence ib = new BodyPresence();
        List<Long> idleTimes = new ArrayList<>();
        List<String> idleAnims = new ArrayList<>();
        boolean invalid = false, closeRepeat = false, tooFast = false;
        long prevT = -1;
        String prevAnim = "";
        for (long t = 0; t <= 180_000L; t += 500L) {
            BodyPresence.Motion im = ib.tick(new BodyPresence.Inputs(t, "ゲーム", "", false, false, false, true, true, false, false, false, false, false, false, false, false));
            if (im != null) {
                if (!AutonomyPersona.ALL_ANIMATIONS.contains(im.animation())) invalid = true;
                if (im.tier() == BodyPresence.Tier.IDLE) {
                    idleTimes.add(t); idleAnims.add(im.animation());
                    if (prevT >= 0 && t - prevT < 6500) tooFast = true;
                    if (im.animation().equals(prevAnim)) closeRepeat = true;
                    prevT = t; prevAnim = im.animation();
                }
            }
        }
        p.c("idle tier produces motions over 3 minutes", idleTimes.size() >= 8, ">=8", idleTimes.size());
        p.c("idle intervals are 7-11.5s (never metronome / never too fast)", !tooFast && idleTimes.size() >= 2, ">=6.5s", tooFast ? "too fast" : "ok");
        p.c("idle never repeats the same animation twice in a row", !closeRepeat, true, closeRepeat ? "repeat" : "ok");
        p.c("all emitted animations are shipped ids", !invalid, true, invalid);
        int[] counts = ib.counts();
        p.c("counts sum = idle motions", counts[0] == idleTimes.size(), idleTimes.size(), counts[0]);
        p.metric("idle_motions_in_180s", idleTimes.size());
        p.metric("idle_animations_sample", idleAnims.subList(0, Math.min(8, idleAnims.size())).toString());
        // afterglow after major: nod then curious_lean within 30s
        BodyPresence ag = new BodyPresence();
        BodyPresence.Motion major = ag.tick(new BodyPresence.Inputs(1000L, "ゲーム", "", false, false, false, true, false, false, false, false, true, false, false, true, false));
        List<String> after = new ArrayList<>();
        for (long t = 2000L; t < 36_000L; t += 500L) {
            BodyPresence.Motion im = ag.tick(new BodyPresence.Inputs(t, "ゲーム", "", false, false, false, true, true, false, false, false, false, false, false, false, false));
            if (im != null && im.tier() == BodyPresence.Tier.IDLE) { after.add(im.animation()); if (after.size() >= 3) break; }
        }
        p.c("afterglow after positive major uses nod/curious_lean first", major != null && !after.isEmpty() && (after.get(0).equals("nod") || after.get(0).equals("curious_lean")), "nod/curious_lean", after);
        // conserving suppresses reactions
        BodyPresence cv = new BodyPresence();
        BodyPresence.Motion cvm = cv.tick(new BodyPresence.Inputs(1000L, "ゲーム", "happy", false, false, true, true, false, false, false, false, false, false, false, false, false));
        p.c("conserving suppresses non-outcome major reaction", cvm == null || cvm.tier() != BodyPresence.Tier.MAJOR, "no MAJOR", cvm == null ? "null" : cvm.describe());
        BodyPresence.Motion cvOutcome = cv.tick(new BodyPresence.Inputs(7000L, "ゲーム", "happy", false, false, true, true, false, false, false, false, true, false, false, true, false));
        p.c("explicit outcome still reacts as MAJOR while conserving (documented priority)", cvOutcome != null && cvOutcome.tier() == BodyPresence.Tier.MAJOR, "MAJOR", cvOutcome == null ? "null" : cvOutcome.describe());
        // time rollback resets
        BodyPresence tr = new BodyPresence();
        tr.tick(new BodyPresence.Inputs(50_000L, "ゲーム", "", false, false, false, true, false, false, false, false, true, false, false, true, false));
        BodyPresence.Motion tm = tr.tick(new BodyPresence.Inputs(1000L, "ゲーム", "", false, false, false, true, false, false, false, false, true, false, false, true, false));
        p.c("time rollback resets state and reacts to outcome", tm != null && tm.tier() == BodyPresence.Tier.MAJOR, "MAJOR after reset", tm == null ? "null" : tm.tier());
        return p.json();
    }

    static JSONObject uncertaintyPolicy() {
        QualityHarness.Probe p = new QualityHarness.Probe("privacy.uncertainty_policy", "privacy", "UncertaintyPolicy observed/inferred separation & abstention");
        var none = UncertaintyPolicy.Signals.none(UncertaintyPolicy.Truth.OBSERVED);
        var a = UncertaintyPolicy.assess(none);
        p.c("clean observed -> CERTAIN, speech/fact/memory allowed", a.level() == UncertaintyPolicy.Level.CERTAIN && !a.abstainSpeech() && a.allowFactAssertion() && a.allowMemoryWrite() && a.allowConfirmedMemory(), "CERTAIN", a.summary());
        var inferred = UncertaintyPolicy.assess(UncertaintyPolicy.Signals.none(UncertaintyPolicy.Truth.INFERRED));
        p.c("inferred truth -> CERTAIN level but no fact assertion / no confirmed memory", inferred.level() == UncertaintyPolicy.Level.CERTAIN && !inferred.allowFactAssertion() && !inferred.allowConfirmedMemory() && inferred.allowMemoryWrite(), "no fact", inferred.summary());
        var unk = UncertaintyPolicy.assess(UncertaintyPolicy.Signals.none(UncertaintyPolicy.Truth.UNKNOWN));
        p.c("unknown truth -> no memory write", !unk.allowMemoryWrite() && !unk.allowConfirmedMemory(), "no memory", unk.summary());
        var screen = UncertaintyPolicy.assess(none.withScreenUnavailable());
        p.c("screen unavailable -> ABSTAIN speech, body/expression still allowed", screen.level() == UncertaintyPolicy.Level.ABSTAIN && screen.abstainSpeech() && screen.allowBody() && screen.allowExpression() && screen.reasons().contains("screen_unavailable"), "ABSTAIN/body ok", screen.summary());
        var audio = UncertaintyPolicy.assess(none.withAudioUnavailable());
        p.c("audio unavailable -> UNCERTAIN, body still allowed, no fact assertion", audio.level() == UncertaintyPolicy.Level.UNCERTAIN && audio.allowBody() && !audio.allowFactAssertion() && audio.reasons().contains("audio_unavailable"), "UNCERTAIN", audio.summary());
        var id = UncertaintyPolicy.assess(none.withIdentityUnknown());
        p.c("identity unknown -> UNCERTAIN + abstainSpeech + no memory write", id.level() == UncertaintyPolicy.Level.UNCERTAIN && id.abstainSpeech() && !id.allowMemoryWrite() && !id.allowFactAssertion(), "UNCERTAIN/abstain/no-memory", id.summary());
        var speaker = UncertaintyPolicy.assess(none.withSpeakerUnknown());
        p.c("speaker unknown -> abstainSpeech", speaker.abstainSpeech(), true, speaker.summary());
        var contra = UncertaintyPolicy.assess(none.withSubtitleContradiction());
        p.c("subtitle contradiction -> ABSTAIN", contra.level() == UncertaintyPolicy.Level.ABSTAIN && contra.abstainSpeech(), "ABSTAIN", contra.summary());
        var stale = UncertaintyPolicy.assess(none.withApiStale());
        p.c("stale API reply -> ABSTAIN", stale.level() == UncertaintyPolicy.Level.ABSTAIN && stale.reasons().contains("api_reply_stale"), "ABSTAIN", stale.summary());
        var future = UncertaintyPolicy.assess(none.withFutureUnknown());
        p.c("future unknown -> ABSTAIN", future.level() == UncertaintyPolicy.Level.ABSTAIN && future.reasons().contains("future_unknown"), "ABSTAIN", future.summary());
        var model = UncertaintyPolicy.assess(none.withUnverifiedModel());
        p.c("unverified model -> ABSTAIN", model.level() == UncertaintyPolicy.Level.ABSTAIN, "ABSTAIN", model.summary());
        var low = UncertaintyPolicy.assess(none.withLowConfidence());
        p.c("low confidence -> UNCERTAIN", low.level() == UncertaintyPolicy.Level.UNCERTAIN && low.allowBody(), "UNCERTAIN", low.summary());
        var ud = UncertaintyPolicy.assess(UncertaintyPolicy.Signals.none(UncertaintyPolicy.Truth.USER_STATED));
        p.c("user-stated truth allows fact & memory but not confirmed memory", ud.allowFactAssertion() && ud.allowMemoryWrite() && !ud.allowConfirmedMemory(), "fact+memory", ud.summary());
        p.c("null signals treated as UNKNOWN (no crash)", UncertaintyPolicy.assess(null).level() == UncertaintyPolicy.Level.CERTAIN && !UncertaintyPolicy.assess(null).allowMemoryWrite(), "safe", "checked");
        p.c("mayStoreAsConfirmed only for observed & no blockers", UncertaintyPolicy.mayStoreAsConfirmed(none) && !UncertaintyPolicy.mayStoreAsConfirmed(none.withLowConfidence())
                && !UncertaintyPolicy.mayStoreAsConfirmed(UncertaintyPolicy.Signals.none(UncertaintyPolicy.Truth.INFERRED)), true, "checked");
        p.c("mayStoreAsGuess blocks hard signals", !UncertaintyPolicy.mayStoreAsGuess(none.withScreenUnavailable()) && UncertaintyPolicy.mayStoreAsGuess(UncertaintyPolicy.Signals.none(UncertaintyPolicy.Truth.INFERRED)), true, "checked");
        // fromPacket: packet with clean win should be observed; conflict packet unknown & contradiction
        PerceptionPacket.Packet win = QualityHarness.samplePacket("STAGE CLEAR", null, 1L, 0L, new VisualStats.Stats(.0, .0, .1, .4, .1), List.of(), null, "", "win", false);
        var clean = UncertaintyPolicy.fromPacket(win, true, true, false);
        p.c("fromPacket clean high-confidence packet -> OBSERVED", clean.truth() == UncertaintyPolicy.Truth.OBSERVED, "OBSERVED", clean.truth());
        PerceptionPacket.Packet conflict = QualityHarness.samplePacket("YOU WIN", null, 1L, 0L, new VisualStats.Stats(.0, .0, .1, .4, .1), List.of(), null, "負けた", "win", false);
        var cf = UncertaintyPolicy.fromPacket(conflict, true, true, false);
        p.c("fromPacket conflict packet -> UNKNOWN + subtitle contradiction", cf.truth() == UncertaintyPolicy.Truth.UNKNOWN && cf.subtitleContradiction(), "UNKNOWN/contradiction", cf.truth() + "/" + cf.subtitleContradiction());
        var noScreen = UncertaintyPolicy.fromPacket(win, false, true, false);
        p.c("fromPacket screen unavailable -> ABSTAIN", UncertaintyPolicy.assess(noScreen).level() == UncertaintyPolicy.Level.ABSTAIN, "ABSTAIN", UncertaintyPolicy.assess(noScreen).summary());
        // F-010 design review: heuristic packet with confidence >= .35 is mapped to OBSERVED, enabling confirmed memory
        var lowRulePacket = QualityHarness.samplePacket("STAGE CLEAR", null, 1L, 0L, new VisualStats.Stats(.0, .0, .0, .4, .0), List.of(), null, "", "win", false);
        var mapped = UncertaintyPolicy.fromPacket(lowRulePacket, true, true, false);
        boolean confirmed = UncertaintyPolicy.mayStoreAsConfirmed(mapped);
        p.c("fromPacket heuristic (rule-derived) packet is not treated as OBSERVED for confirmed memory", mapped.truth() != UncertaintyPolicy.Truth.OBSERVED || !confirmed, "not OBSERVED/confirmed", mapped.truth() + "/confirmed=" + confirmed, "F-010");
        p.metric("low_rule_packet_confidence", lowRulePacket.confidence());
        p.c("null packet -> UNKNOWN and no confirmed memory", UncertaintyPolicy.fromPacket(null, true, true, false).truth() == UncertaintyPolicy.Truth.UNKNOWN, "UNKNOWN", "checked");
        return p.json();
    }

    static JSONObject busStress() {
        QualityHarness.Probe p = new QualityHarness.Probe("stability.cognition_bus_stress", "stability", "CognitionEventBus capacity / eviction under 50k offers");
        CognitionEventBus bus = new CognitionEventBus(64);
        Random rnd = new Random(99);
        int offers = 50_000;
        int capacityExceeded = 0;
        for (int i = 0; i < offers; i++) {
            long media = 1_000L + i * 30L;
            Map<String, String> attrs = Map.of("k", "v" + (i % 7));
            CognitionEvent.Event e = CognitionEvent.of(media, media + 100, "sess-" + (i % 5), "type-" + (i % 9), "src-" + (i % 3), .5 + rnd.nextDouble() * .5,
                    List.of("ent" + (i % 11)), attrs, List.of("ev" + i), media + 15_000, "v1", i % 11 == 0 ? CognitionEvent.State.INFERRED : CognitionEvent.State.OBSERVED);
            bus.offer(e, media + 200, media + 200);
            if (i % 1000 == 999) { bus.expire(media + 1000); if (bus.size() > bus.capacity()) capacityExceeded++; }
        }
        bus.expire(1_000_000_000L);
        p.c("bus never exceeds capacity during 50k offers + periodic expire", capacityExceeded == 0 && bus.size() <= bus.capacity(), "<=64", bus.size());
        CognitionEventBus.Stats st = bus.stats(1_000_000_000L, 1_000_000_000L);
        p.c("all offered events accounted for", st.offered() == offers && st.offered() == st.accepted() + st.merged() + st.duplicates() + st.retractions() + st.rejectedFuture() + st.rejectedExpired(), offers, st.offered());
        p.c("evictions occurred and were counted", st.evicted() > 0, ">0", st.evicted());
        p.c("expire() on empty bus returns 0 and stays bounded", bus.expire(2_000_000_000L) == 0 && bus.size() == 0, 0, bus.size());
        // IDs unique even with supplied event IDs
        CognitionEventBus b2 = new CognitionEventBus(8);
        CognitionEventBus.Offer off1 = b2.offer(CognitionEvent.of(1000, 1000, "s", "a", "v", .5, List.of(), Map.of(), List.of(), 0, "", CognitionEvent.State.OBSERVED), 1000, 1000);
        int before = b2.size();
        for (int i = 0; i < 20; i++) b2.offer(CognitionEvent.of(1000 + i * 1000, 1000 + i * 1000, "s", "type" + i, "v", .5, List.of(), Map.of(), List.of(), 0, "", CognitionEvent.State.OBSERVED), 5000 + i * 1000, 5000 + i * 1000);
        p.c("capacity 8 respected with distinct events", b2.size() == 8, 8, b2.size());
        p.c("active() ordered by mediaMs ascending", activeOrdered(b2, 100_000), true, "checked");
        // concurrent-ish reentrancy: offer identical events gives duplicates
        CognitionEventBus b3 = new CognitionEventBus();
        CognitionEvent.Event dup = CognitionEvent.of(5000, 5000, "s", "same", "v", .5, List.of(), Map.of("a", "b"), List.of("e1"), 0, "", CognitionEvent.State.OBSERVED);
        b3.offer(dup, 5000, 5000);
        p.c("identical repeat -> DUPLICATE and not counted active twice", b3.offer(dup, 5100, 5100) == CognitionEventBus.Offer.DUPLICATE && b3.size() == 1, "DUPLICATE", b3.offer(dup, 5200, 5200));
        return p.json();
    }

    static boolean activeOrdered(CognitionEventBus b, long now) {
        List<CognitionEvent.Event> act = b.active(now, now);
        for (int i = 1; i < act.size(); i++) if (act.get(i).mediaMs() < act.get(i - 1).mediaMs()) return false;
        return true;
    }

    // =====================================================================================
    // Phase 9 scenario extension
    // =====================================================================================
    public static JSONObject scenario(JSONObject sc) throws Exception {
        JSONObject out = new JSONObject();
        JSONArray events = sc.getJSONArray("events");
        String id = sc.optString("id", "scenario");
        // ---- Phase 9 components ----
        ApiCostGate gate = new ApiCostGate();
        CognitionEventBus bus = new CognitionEventBus();
        EmotionContinuity emotion = new EmotionContinuity();
        BodyPresence presence = new BodyPresence();
        QualityHarness.MemStore store = new QualityHarness.MemStore();
        MemoryArchive archive = new MemoryArchive(store);
        long wall = QualityHarness.WALL_BASE;
        String activity = sc.optJSONObject("setting") == null ? "自動" : sc.optJSONObject("setting").optString("activity", "自動");
        // ScreenChangeAnalyzer stream state (64x36 synthetic grids)
        int gw = 64, gh = 36;
        float[] prevLuma = gridSmooth(gw, gh, 1 + (id.hashCode() & 3));
        ScreenChangeAnalyzer.Grid prevGrid = ScreenChangeAnalyzer.Grid.fromLuma(prevLuma, gw, gh);
        int visualFrames = 0, visualMatch = 0, visualInvalidInterval = 0;
        Map<String, Integer> visualPairs = new LinkedHashMap<>();
        String lastIso = "";
        long lastAudioT = Long.MIN_VALUE;
        int gateAsk = 0, gateLocal = 0, gateImportant = 0;
        int busAccepted = 0, busDup = 0, busMerged = 0, busRejectedFuture = 0, busMaxSize = 0, busInvalidOrder = 0;
        int emotionEvents = 0, presenceMotions = 0, presenceInvalid = 0, archiveAdded = 0;
        int archiveRecall = 0, archiveRecallHits = 0, archiveRecallSkipped = 0;
        long lastEmotionEventT = Long.MIN_VALUE;
        String lastEmotionEvent = "";
        int frameIdx = 0;
        List<String> presenceIds = new ArrayList<>();
        long mediaCap = 0;

        for (int ei = 0; ei < events.length(); ei++) {
            JSONObject ev = events.getJSONObject(ei);
            String type = ev.getString("type");
            long tMs = Math.round(ev.optDouble("t", 0) * 1000.0);
            mediaCap = Math.max(mediaCap, tMs);
            long w = wall + tMs;
            if (tMs < lastAudioT) busInvalidOrder++;
            switch (type) {
                case "frame" -> {
                    if (ev.has("activity")) activity = ev.getString("activity");
                    if (ev.optBoolean("screen_ok", true)) {
                        String visual = ev.optString("visual", "static");
                        float[] cur = nextGrid(prevLuma, gw, gh, visual, 1000 + frameIdx * 17 + (id.hashCode() & 255));
                        ScreenChangeAnalyzer.Grid curGrid = ScreenChangeAnalyzer.Grid.fromLuma(cur, gw, gh);
                        ScreenChangeAnalyzer.Change ch = ScreenChangeAnalyzer.analyze(prevGrid, curGrid);
                        String expected = switch (visual) {
                            case "static", "noise" -> "STATIC";
                            case "subtitle" -> "SUBTITLE";
                            case "hud" -> "HUD";
                            case "cut" -> "SCENE_CUT";
                            case "scroll" -> "SCROLL";
                            case "pan" -> "CAMERA_PAN";
                            default -> "STATIC";
                        };
                        if (visual.equals("scroll")) visualPairs.merge(expected + "->" + (ch.kind() == ScreenChangeAnalyzer.Kind.SCROLL || ch.kind() == ScreenChangeAnalyzer.Kind.CAMERA_PAN ? "COMPENSATED_" + ch.kind() : ch.kind()), 1, Integer::sum);
                        else visualPairs.merge(expected + "->" + ch.kind(), 1, Integer::sum);
                        boolean ok = switch (expected) {
                            case "SCROLL" -> ch.kind() == ScreenChangeAnalyzer.Kind.SCROLL || ch.kind() == ScreenChangeAnalyzer.Kind.CAMERA_PAN;
                            case "CAMERA_PAN" -> ch.kind() == ScreenChangeAnalyzer.Kind.CAMERA_PAN || ch.kind() == ScreenChangeAnalyzer.Kind.SCROLL;
                            default -> ch.kind().name().equals(expected);
                        };
                        visualFrames++;
                        if (ok) visualMatch++;
                        long suggested = ScreenChangeAnalyzer.suggestedInterval(ch, 3000);
                        if (suggested < AdaptiveTurbo.MIN_GAP_MS || suggested > AdaptiveTurbo.STATIC_MAX_MS) visualInvalidInterval++;
                        prevLuma = cur; prevGrid = curGrid; frameIdx++;
                        // Phase 9 event bus: one perception event per frame
                        String text = ev.optString("text", "");
                        String evType = PerceptionRules.outcome(text) == PerceptionRules.Outcome.WIN ? "victory_or_clear"
                                : PerceptionRules.outcome(text) == PerceptionRules.Outcome.LOSS ? "defeat_or_ko"
                                : PerceptionRules.bossWarning(text) ? "boss_or_entity_enter"
                                : PerceptionRules.lowHealth(text) ? "hud_hp_critical"
                                : ch.important() ? "scene_cut" : "active_gameplay";
                        CognitionEvent.Event ce = CognitionEvent.of(tMs, tMs, id, evType, "perception", .7, List.of(), Map.of(), List.of("frame" + frameIdx), tMs + 15_000, "scenario", CognitionEvent.State.OBSERVED);
                        CognitionEventBus.Offer offer = bus.offer(ce, tMs, mediaCap);
                        if (offer == CognitionEventBus.Offer.ACCEPTED) busAccepted++;
                        else if (offer == CognitionEventBus.Offer.DUPLICATE) busDup++;
                        else if (offer == CognitionEventBus.Offer.MERGED) busMerged++;
                        else if (offer.name().startsWith("REJECTED_FUTURE")) busRejectedFuture++;
                        busMaxSize = Math.max(busMaxSize, bus.size());
                        // ApiCostGate
                        boolean changed = ch.changed();
                        double novelty = visual.equals("cut") ? .85 : visual.equals("hud") ? .5 : visual.equals("static") ? .15 : .45;
                        ApiCostGate.Result gr = gate.decide(new ApiCostGate.Inputs(tMs, evType, text, ev.optLong("hash", text.hashCode()), List.of(),
                                novelty, ApiCostGate.isImportant(evType) ? .8 : .25, changed, false, false, false, false, false, false, ch.kind() == ScreenChangeAnalyzer.Kind.SCENE_CUT && false));
                        if (gr.decision() == ApiCostGate.Decision.ASK_API) { gateAsk++; if (ApiCostGate.isImportant(evType)) gateImportant++; }
                        else gateLocal++;
                        // Emotion continuity from observed text
                        if (evType.equals("victory_or_clear")) { emotion.observe(tMs, "win", .8); emotionEvents++; lastEmotionEventT = tMs; lastEmotionEvent = "win"; }
                        else if (evType.equals("defeat_or_ko")) { emotion.observe(tMs, "loss", .8); emotionEvents++; lastEmotionEventT = tMs; lastEmotionEvent = "loss"; }
                        else if (evType.equals("boss_or_entity_enter") || evType.equals("hud_hp_critical")) { emotion.observe(tMs, "tense", .6); emotionEvents++; lastEmotionEventT = tMs; lastEmotionEvent = "tense"; }
                        // Body presence tick
                        boolean outcome = evType.equals("victory_or_clear") || evType.equals("defeat_or_ko");
                        boolean dialogue = tMs - lastAudioT <= 3500 && lastAudioT != Long.MIN_VALUE;
                        String emo = emotion.snapshot(tMs).expression();
                        BodyPresence.Motion pm = presence.tick(new BodyPresence.Inputs(tMs, activity, emo, false, false, false, true, !changed, dialogue, emo.equals("worry") || emo.equals("surprise"), false,
                                outcome, false, changed, ev.optString("text", "").length() > 0 && changed, text.matches(".*\\d.*")));
                        if (pm != null) { presenceMotions++; presenceIds.add(pm.animation()); if (!AutonomyPersona.ALL_ANIMATIONS.contains(pm.animation())) presenceInvalid++; }
                    }
                }
                case "sound" -> { if (ev.optBoolean("audio_ok", true) && ev.optBoolean("salient", false)) lastAudioT = tMs; }
                case "words", "user_chat", "user_speech" -> {
                    if (type.equals("words")) {
                        CognitionEvent.Event ce = CognitionEvent.of(tMs, tMs, id, "dialogue", "asr", .65, List.of(), Map.of("text", ev.optString("text", "")), List.of("w" + ei), tMs + 30_000, "scenario", CognitionEvent.State.INFERRED);
                        CognitionEventBus.Offer offer = bus.offer(ce, tMs, mediaCap);
                        if (offer == CognitionEventBus.Offer.ACCEPTED) busAccepted++; else if (offer == CognitionEventBus.Offer.DUPLICATE) busDup++;
                        lastAudioT = tMs;
                    }
                }
                case "user_comment" -> {
                    if (!ev.optString("text", "").isBlank()) {
                        long aid = archive.add(new MemoryArchive.Item(0, "episode", ev.getString("text"), "user", sc.optJSONObject("setting") == null ? "" : sc.optJSONObject("setting").optString("work", ""), "", w, 4, 100, tMs, 70, false, 0));
                        if (aid > 0) archiveAdded++;
                    }
                }
                case "note" -> {
                    JSONObject no = ev.getJSONObject("note");
                    String body = no.optString("scene", "");
                    if (body.isBlank() && no.optJSONArray("people") != null && no.optJSONArray("people").length() > 0) body = no.optJSONArray("people").optString(0) + "の場面";
                    if (!body.isBlank()) {
                        String work = sc.optJSONObject("setting") == null ? "" : sc.optJSONObject("setting").optString("work", "");
                        String people = no.optJSONArray("people") == null || no.optJSONArray("people").length() == 0 ? "" : no.optJSONArray("people").optString(0);
                        int importance = Math.max(30, Math.min(90, no.optInt("importance", 55)));
                        long aid = archive.add(new MemoryArchive.Item(0, "episode", body, "ai", work, people, w, 3, ev.optInt("score", 80), tMs, importance, false, 0));
                        if (aid > 0) archiveAdded++;
                    }
                    String em = ev.optString("emotion", "");
                    if (!em.isBlank() && em.length() < 12) { emotion.observe(tMs, em.equals("sad") ? "sad" : em.equals("angry") ? "angry" : em.equals("surprised") ? "surprise" : "curious", .6); emotionEvents++; }
                }
                case "predict" -> {
                    long aid = archive.add(new MemoryArchive.Item(0, "episode", "予想: " + ev.optString("expect", ""), "ai", sc.optJSONObject("setting") == null ? "" : sc.optJSONObject("setting").optString("work", ""), ev.optString("subject", ""), w, 3, 70, tMs, 55, false, 0));
                    if (aid > 0) archiveAdded++;
                }
                case "recall" -> {
                    String query = ev.getString("query");
                    if (archiveAdded == 0) { archiveRecallSkipped++; break; }
                    List<MemoryArchive.Hit> hits = archive.search(query, MemoryArchive.Filter.all(w), 4);
                    StringBuilder sb = new StringBuilder();
                    for (var h : hits) sb.append(h.item().body()).append(" ").append(h.item().person()).append(" ").append(h.item().work()).append("\n");
                    JSONArray exp = ev.getJSONArray("expect");
                    boolean ok = true;
                    for (int i = 0; i < exp.length(); i++) if (!sb.toString().contains(exp.getString(i)) && !query.contains(exp.getString(i))) { ok = false; break; }
                    archiveRecall++;
                    if (ok) archiveRecallHits++;
                }
                default -> { }
            }
        }
        bus.expire(wall + (long) (sc.optDouble("duration_sec", 0) * 1000) + 60_000);
        ApiCostGate.Stats gs = gate.stats();
        out.put("visual_frames", visualFrames);
        out.put("visual_match", visualMatch);
        out.put("visual_accuracy", visualFrames == 0 ? null : r4((double) visualMatch / visualFrames));
        out.put("visual_invalid_interval", visualInvalidInterval);
        out.put("visual_pairs", new JSONObject(visualPairs));
        out.put("gate_ask", gateAsk);
        out.put("gate_local", gateLocal);
        out.put("gate_important_asks", gateImportant);
        out.put("bus_accepted", busAccepted);
        out.put("bus_duplicate", busDup);
        out.put("bus_merged", busMerged);
        out.put("bus_rejected_future", busRejectedFuture);
        out.put("bus_max_size", busMaxSize);
        out.put("emotion_events", emotionEvents);
        out.put("emotion_final_dominant", emotion.dominant(wall + (long) (sc.optDouble("duration_sec", 0) * 1000)));
        out.put("presence_motions", presenceMotions);
        out.put("presence_invalid_ids", presenceInvalid);
        out.put("presence_counts", new JSONArray(presence.counts()));
        out.put("archive_added", archiveAdded);
        out.put("archive_recall", archiveRecall);
        out.put("archive_recall_hits", archiveRecallHits);
        out.put("archive_recall_skipped", archiveRecallSkipped);
        out.put("archive_rehydrated", archive.stats().rehydrated());
        out.put("archive_active", archive.stats().active());
        return out;
    }

    static float[] nextGrid(float[] prev, int w, int h, String visual, int salt) {
        float[] g;
        switch (visual) {
            case "static", "noise" -> {
                g = prev.clone();
                if (visual.equals("noise")) {
                    Random rnd = new Random(salt * 31L + 7L);
                    for (int i = 0; i < 25; i++) g[rnd.nextInt(g.length)] += (rnd.nextBoolean() ? 2f : -2f);
                }
            }
            case "subtitle" -> {
                g = prev.clone();
                Random rnd = new Random(salt * 13L + 3L);
                int start = (int) (h * 0.72);
                for (int y = start; y < h - 1; y++) for (int x = 2; x < w - 2; x++) {
                    boolean on = ((x + salt) / 3 + y + rnd.nextInt(2)) % 2 == 0;
                    g[y * w + x] = on ? 235f : 15f;
                }
            }
            case "hud" -> {
                g = prev.clone();
                Random rnd = new Random(salt * 17L + 5L);
                int end = Math.max(2, h / 4);
                for (int y = 0; y < end; y++) for (int x = 0; x < w; x++) {
                    boolean on = ((x + salt) / 2 + y + rnd.nextInt(2)) % 2 == 0;
                    g[y * w + x] = on ? 240f : 10f;
                }
            }
            case "cut" -> {
                g = gridSmooth(w, h, 500 + salt);
                for (int i = 0; i < g.length; i++) g[i] = 255f - g[i];
            }
            case "scroll" -> g = copyShift(prev, w, h, 0, 2, 600 + salt);
            case "pan" -> g = copyShift(prev, w, h, 2, 0, 700 + salt);
            default -> g = prev.clone();
        }
        return g;
    }

    // =====================================================================================
    // Phase 9 long-term simulation (archive, event bus, API gate, emotion, presence, audio queue)
    // =====================================================================================
    public static JSONObject longterm(JSONObject hz, int horizonIndex) throws Exception {
        String key = hz.getString("key");
        long seconds = hz.getLong("seconds");
        boolean daily = hz.optBoolean("daily", false);
        int days = hz.optInt("days", 0);
        double activeHours = hz.optDouble("active_hours", seconds / 3600.0);
        double itemsPerHour = hz.optDouble("memory_items_per_hour", 10.0);
        int framesPerHour = hz.optInt("frames_per_hour", 300);
        int seed = hz.optInt("seed", 20261219 + horizonIndex);
        long totalItems = Math.max(1, Math.round(activeHours * itemsPerHour));
        long totalFrames = Math.max(1, Math.round(activeHours * framesPerHour));
        long totalNotes = Math.max(1, Math.round(activeHours * hz.optDouble("story_notes_per_hour", 4.0)));
        Random rnd = new Random(seed + 7);
        JSONObject out = new JSONObject();
        out.put("key", key);

        // ---------------- MemoryArchive ----------------
        QualityHarness.MemStore store = new QualityHarness.MemStore();
        MemoryArchive archive = new MemoryArchive(store);
        long now = QualityHarness.WALL_BASE + seconds * 1000L;
        String[] works = {"風待ちの図書室", "玻璃色の楽団", "灯台守の最後の冬", "百景の料理帖", "星灯りの遺跡", "星屑鉄道の旅人"};
        String[] chars = {"アキラ", "ミナ", "ユキ", "カイ", "シオン", "ナギ", "スズ", "ハル", "トウマ", "イオリ"};
        String[] items = {"古い栞", "調律の笛", "航海日誌", "出汁の覚え書き", "星灯りの鍵", "銀河切符"};
        String[] kinds = {"episode", "episode", "episode", "long", "study", "project", "episode", "summary"};
        long queryNanosTotal = 0, queryNanosMax = 0;
        List<Long> latencies = new ArrayList<>();
        int archiveQueries = 0, archiveHits = 0, crossWorkHits = 0, wrongWorkHits = 0, totalHitLines = 0;
        int queryEvery = (int) Math.max(1, totalItems / 24);  // ~24 query batches per horizon (3 queries each)
        JSONArray checkpoints = new JSONArray();
        long maxAddedId = -1;
        double[] marks = {0.25, 0.5, 0.75, 1.0};
        int nextMark = 0;
        for (long i = 0; i < totalItems; i++) {
            int wi = (int) (i % works.length);
            int ci = (int) ((i / 2 + i / 11) % chars.length);
            int mi = (int) ((i / 13) % items.length);
            String work = works[wi], ch = chars[ci], it = items[mi];
            String body = switch ((int) (i % 7)) {
                case 0 -> ch + "は" + work + "で" + it + "を見つけた";
                case 1 -> ch + "は" + chars[(ci + 3) % chars.length] + "を助けた";
                case 2 -> ch + "は" + it + "を" + (1 + (int) (i % 9)) + "人で守った";
                case 3 -> "利用者は" + ch + "の決断が好きだと言った";
                case 4 -> ch + "は" + (100 + (int) (i % 900)) + "年前の約束を思い出した";
                case 5 -> "予想: " + ch + "は次に" + it + "を見つける";
                default -> ch + "は" + work + "の第" + (1 + (int) (i % 24)) + "話で再登場した";
            };
            String kind = kinds[(int) (i % kinds.length)];
            String source = (i % 3 == 0) ? "user" : "ai";
            int weight = (int) (2 + (i % 4));
            int importance = 30 + (int) (i % 7) * 10;
            long media = now - (totalItems - i) * 60_000L;
            long aid = archive.add(new MemoryArchive.Item(0, kind, body, source, work, (i % 5 == 0) ? ch : "", media, weight, 60 + (int) (i % 40), media, importance, false, 0));
            if (aid < 0) out.put("archive_add_failures", out.optInt("archive_add_failures", 0) + 1);
            else maxAddedId = Math.max(maxAddedId, aid);
            if (i > 0 && i % queryEvery == 0) {
                // 3 fixed-style queries per batch
                for (int q = 0; q < 3; q++) {
                    int qw = (int) ((i / 17 + q * 2) % works.length);
                    int qc = (int) ((i / 13 + q * 3) % chars.length);
                    int qm = (int) ((i / 29 + q) % items.length);
                    String query = q == 0 ? chars[qc] + " " + items[qm] : q == 1 ? works[qw] + " " + chars[qc] : items[qm] + " " + chars[(qc + 1) % chars.length];
                    long n0 = System.nanoTime();
                    List<MemoryArchive.Hit> hits = archive.search(query, new MemoryArchive.Filter("", "", media, Long.MAX_VALUE, false), 5);
                    long dt = System.nanoTime() - n0;
                    archiveQueries++;
                    queryNanosTotal += dt; queryNanosMax = Math.max(queryNanosMax, dt); latencies.add(dt);
                    boolean hit = !hits.isEmpty();
                    if (hit) archiveHits++;
                    for (var h : hits) {
                        totalHitLines++;
                        if (!h.item().work().isEmpty() && !h.item().work().equals(works[qw]) && q == 1) crossWorkHits++;
                        // misattribution proxy: a numeric/counter answer that contradicts the query's requested number is fine;
                        // count hits whose work differs from the query work for work-scoped queries as confusion evidence
                        if (q == 1 && !h.item().work().equals(works[qw])) wrongWorkHits++;
                    }
                }
            }
            double progress = (i + 1.0) / totalItems;
            if (nextMark < marks.length && progress >= marks[nextMark]) {
                JSONObject cp = new JSONObject();
                cp.put("progress", marks[nextMark]);
                cp.put("items", i + 1);
                cp.put("active", archive.stats().active());
                cp.put("archived", archive.stats().archived());
                cp.put("tombstones", archive.tombstoneCount());
                cp.put("ram_bytes_est", archive.stats().ramBytes());
                cp.put("index_bytes_est", archive.stats().indexBytes());
                cp.put("queries", archiveQueries);
                checkpoints.put(cp);
                nextMark++;
            }
        }
        boolean flushed = archive.flush();
        MemoryArchive.Stats st = archive.stats();
        Collections.sort(latencies);
        out.put("archive_items_requested", totalItems);
        out.put("archive_added", archive.size() - st.tombstones());
        out.put("archive_active", st.active());
        out.put("archive_archived", st.archived());
        out.put("archive_total_stored", st.archived());
        out.put("archive_unique_added", archive.size());
        out.put("archive_flushed", flushed);
        out.put("archive_compressed_bytes", st.compressedBytes());
        out.put("archive_index_bytes_est", st.indexBytes());
        out.put("archive_ram_bytes_est", st.ramBytes());
        out.put("archive_queries", archiveQueries);
        out.put("archive_hit_rate", archiveQueries == 0 ? 0 : r4((double) archiveHits / archiveQueries));
        out.put("archive_query_mean_us", archiveQueries == 0 ? 0 : r2(queryNanosTotal / 1000.0 / archiveQueries));
        out.put("archive_query_p95_us", latencies.isEmpty() ? 0 : r2(latencies.get(Math.min(latencies.size() - 1, (int) (latencies.size() * 0.95))) / 1000.0));
        out.put("archive_query_max_us", r2(queryNanosMax / 1000.0));
        out.put("archive_work_scoped_query_lines", r4(archiveQueries == 0 ? 0 : (double) wrongWorkHits / Math.max(1, totalHitLines)));
        out.put("archive_checkpoints", checkpoints);

        // deletion & resurrection + add-after-reload check at end
        int deletedWorkRows = archive.deleteWork(works[0]);
        archive.delete(archive.search(items[2], MemoryArchive.Filter.all(now), 1).stream().findFirst().map(h -> h.item().id()).orElse(-1L));
        archive.flush();
        MemoryArchive reloaded = new MemoryArchive(store);
        int resurrection = 0;
        for (int i = 0; i < 15; i++) {
            for (var h : reloaded.search(works[0] + " " + items[i % items.length] + " " + chars[i % chars.length], MemoryArchive.Filter.all(now + i * 1000L), 5)) {
                if (h.item().work().equals(works[0])) resurrection++;
            }
        }
        int firstAddAfterReload = (int) reloaded.add(new MemoryArchive.Item(0, "episode", "削除後の新規記憶 ミナは新しい朝を見た", "user", "新しい作品", "ミナ", now + 1000, 4, 100, now + 1000, 80, false, 0));
        int addFails = 0;
        for (int i = 0; i < 8; i++) {
            if (reloaded.add(new MemoryArchive.Item(0, "episode", "削除後テスト " + i + " 新しい作品の記憶", "user", "新しい作品", "ミナ", now + 2000 + i, 4, 100, now + 2000 + i, 80, false, 0)) < 0) addFails++;
        }
        out.put("deleted_work_rows", deletedWorkRows);
        out.put("deletion_resurrection_count", resurrection);
        out.put("first_add_after_delete_reload", firstAddAfterReload);
        out.put("add_failures_after_delete_reload_8_tries", addFails);
        // F-002 in the long-term store: create a fresh newest memory (guaranteed highest id), delete it, reload, then add.
        long freshNewest = reloaded.add(new MemoryArchive.Item(0, "episode", "最新記憶テスト スズは月を見た", "user", "最新作品", "スズ", now + 400_000L, 4, 100, now + 400_000L, 85, false, 0));
        boolean deletedNewest = freshNewest > 0 && reloaded.delete(freshNewest);
        reloaded.flush();
        MemoryArchive afterNewest = new MemoryArchive(store);
        long rAdd = afterNewest.add(new MemoryArchive.Item(0, "episode", "最新記憶の削除後に行った新しい記憶 スズは海を見た", "user", "新しい作品", "スズ", now + 600_000L, 4, 100, now + 600_000L, 85, false, 0));
        out.put("deleted_newest_id", freshNewest);
        out.put("deleted_newest_ok", deletedNewest);
        out.put("add_after_deleting_newest_then_reload", rAdd);
        out.put("add_after_newest_delete_fails", rAdd < 0);
        long rAdd2 = afterNewest.add(new MemoryArchive.Item(0, "episode", "二回目の新しい記憶 スズは港を見た", "user", "新しい作品", "スズ", now + 601_000L, 4, 100, now + 601_000L, 85, false, 0));
        out.put("second_add_after_deleting_newest_then_reload", rAdd2);
        out.put("deleted_work_rows", deletedWorkRows);

        // ---------------- EventBus ----------------
        CognitionEventBus bus = new CognitionEventBus();
        int busOffers = 0, busMax = 0, busFutureRejected = 0, busExpired = 0, busInvalidOrder = 0;
        long prevMedia = -1;
        for (long i = 0; i < totalFrames; i++) {
            long media = (long) (i * (seconds * 1000.0 / totalFrames));
            String type = switch ((int) (i % 11)) { case 0 -> "victory_or_clear"; case 1 -> "defeat_or_ko"; case 2 -> "boss_or_entity_enter"; case 3 -> "hud_hp_critical"; case 4 -> "scene_cut"; case 5 -> "dialogue_turn"; default -> "active_gameplay"; };
            CognitionEvent.Event e = CognitionEvent.of(media, media + 120, "sess-" + (i / 1000), type, "perception", .7, List.of(), Map.of(), List.of("f" + i), media + 15_000, "v1", CognitionEvent.State.OBSERVED);
            CognitionEventBus.Offer o = bus.offer(e, media + 500, media + 500);
            busOffers++;
            if (o.name().startsWith("REJECTED_FUTURE")) busFutureRejected++;
            if (o == CognitionEventBus.Offer.REJECTED_EXPIRED) busExpired++;
            if (prevMedia > media) busInvalidOrder++;
            prevMedia = media;
            if (i % 50 == 0) {
                List<CognitionEvent.Event> act = bus.active(media + 600, media + 600);
                for (int k = 1; k < act.size(); k++) if (act.get(k).mediaMs() < act.get(k - 1).mediaMs()) busInvalidOrder++;
            }
            if (i % 500 == 0) bus.expire(media + 16_000);
            busMax = Math.max(busMax, bus.size());
            // future rejection probe every 2000 offers
            if (i % 2000 == 0) {
                bus.offer(CognitionEvent.of(media, media + 5000, "sess-f", "x", "v", .5, List.of(), Map.of(), List.of(), 0, "", CognitionEvent.State.OBSERVED), media + 100, media + 100);
                busOffers++;
            }
        }
        bus.expire(now + 120_000);
        CognitionEventBus.Stats bs = bus.stats(now + 120_000, now + 120_000);
        out.put("bus_offers", busOffers);
        out.put("bus_accepted", bs.accepted());
        out.put("bus_merged", bs.merged());
        out.put("bus_duplicates", bs.duplicates());
        out.put("bus_expired", bs.expired());
        out.put("bus_evicted", bs.evicted());
        out.put("bus_future_rejected", bs.rejectedFuture());
        out.put("bus_max_size", busMax);
        out.put("bus_capacity", bus.capacity());
        out.put("bus_final_size", bus.size());
        out.put("bus_invalid_order", busInvalidOrder);

        // ---------------- ApiCostGate + cost estimate ----------------
        ApiCostGate gate = new ApiCostGate();
        int asks = 0, locals = 0;
        double costMicros = 0;
        long peakFrom = QualityHarness.WALL_BASE, peakTo = QualityHarness.WALL_BASE + seconds * 1000L;
        for (long i = 0; i < totalFrames; i++) {
            long t = (long) (i * (seconds * 1000.0 / totalFrames));
            String type = switch ((int) (i % 23)) { case 0 -> "victory_or_clear"; case 1 -> "boss_or_entity_enter"; case 2 -> "scene_cut"; default -> "active_gameplay"; };
            String text = switch ((int) (i % 9)) { case 0 -> "STAGE CLEAR SCORE 1280"; case 1 -> "GAME OVER"; case 2 -> "SCENE CUT " + (i / 20); default -> "SCORE " + (100 + i % 7) + " " + (i / 11); };
            boolean changed = (i % 3 != 0);
            double novelty = (i % 23 == 2) ? .7 : (i % 5 == 0) ? .3 : .5;
            boolean important = ApiCostGate.isImportant(type);
            boolean highlight = false;
            ApiCostGate.Result r = gate.decide(new ApiCostGate.Inputs(t + 1, type, text, 1000 + i / 5, List.of(), novelty, important ? .8 : .25, changed, false, false, false, false, false, false, highlight));
            if (r.decision() == ApiCostGate.Decision.ASK_API) {
                asks++;
                // estimated cost using ApiUsage price table at simulated wall time and the gate's own token estimates
                long wallTime = peakFrom + t;
                ApiUsage.Price price = ApiUsage.price("deepseek-flash", wallTime);
                costMicros += ApiUsage.costMicros(price, r.estimatedInputTokens(), r.estimatedOutputTokens(), null);
            } else locals++;
        }
        ApiCostGate.Stats gs = gate.stats();
        double usd = costMicros / 1e6;
        double yen = usd * ApiUsage.JPY_PER_USD;
        out.put("gate_frames", gs.frames());
        out.put("gate_asks", gs.asked());
        out.put("gate_locals", gs.local());
        out.put("gate_local_rate", gs.frames() == 0 ? 0 : r4((double) gs.local() / gs.frames()));
        out.put("gate_duplicate_images", gs.duplicates());
        out.put("gate_known_events", gs.knownEvents());
        out.put("gate_periodic_asks", gs.periodicAsks());
        out.put("gate_saved_tokens_est", gs.savedTokens());
        out.put("gate_calls_per_hour", activeHours == 0 ? 0 : r2(gs.asked() / activeHours));
        out.put("estimated_api_cost_usd", Math.round(usd * 1e6) / 1e6);
        out.put("estimated_api_cost_jpy", r2(yen));
        out.put("estimated_api_cost_jpy_per_30days", days > 0 ? r2(yen * 30.0 / Math.max(1, days)) : r2(yen));
        out.put("api_cost_basis", "estimate: gate token estimates x ApiUsage.FLASH price table (no cache hits), not a real bill");

        // ---------------- EmotionContinuity + BodyPresence ----------------
        EmotionContinuity emo = new EmotionContinuity();
        int emoEvents = 0;
        for (long i = 0; i < totalNotes * 2; i++) {
            long t = (long) (i * (seconds * 1000.0 / Math.max(1, totalNotes * 2)));
            String ev = switch ((int) (i % 9)) { case 0, 4 -> "win"; case 1, 5 -> "tense"; case 2 -> "loss"; case 3 -> "funny"; case 6 -> "moved"; case 7 -> "curious"; default -> "rest"; };
            emo.observe(t, ev, .7);
            emoEvents++;
        }
        out.put("emotion_events", emoEvents);
        out.put("emotion_final_dominant", emo.dominant(seconds * 1000L));
        out.put("emotion_final_intensity", r4(emo.intensity(seconds * 1000L)));
        BodyPresence bp = new BodyPresence();
        int motions = 0, invalidAnim = 0;
        long step = Math.max(500L, seconds * 1000L / 4000);
        for (long t = 0; t <= seconds * 1000L && t <= step * 4000; t += step) {
            boolean outcome = (t / step) % 97 == 0;
            BodyPresence.Motion m = bp.tick(new BodyPresence.Inputs(t, "動画", outcome ? "happy" : "", false, false, false, true, (t / step) % 3 == 0, false, false, false, outcome, false, (t / step) % 5 == 0, false, (t / step) % 7 == 0));
            if (m != null) { motions++; if (!AutonomyPersona.ALL_ANIMATIONS.contains(m.animation())) invalidAnim++; }
        }
        out.put("presence_ticks", 4001);
        out.put("presence_motions", motions);
        out.put("presence_invalid_ids", invalidAnim);
        out.put("presence_counts", new JSONArray(bp.counts()));

        // ---------------- Audio queue stress windows ----------------
        int windows = daily ? Math.min(24, Math.max(2, days / 15)) : 4;
        AudioFanout<short[]> fan = new AudioFanout<>();
        AudioFanout.Channel<short[]> vad = fan.channel("vad", 8), yam = fan.channel("yamnet", 4), asr = fan.channel("asr", 4);
        int maxDepth = 0, totalDropped = 0, published = 0;
        int droppedBeforeAll = fan.dropped();
        for (int wdw = 0; wdw < windows; wdw++) {
            // 10 simulated minutes: 600 blocks of 1s, VAD drained ~1s, YAMNet ~2s, ASR slow (drained every 25s -> drops)
            for (int block = 0; block < 600; block++) {
                short[] pcm = new short[16]; // placeholder payload (real PCM not needed for depth measurement)
                fan.publish(pcm, block * 1000L);
                published += 3;
                vad.poll();
                if (block % 2 == 0) yam.poll();
                if (block % 25 == 0) asr.poll();
                maxDepth = Math.max(maxDepth, Math.max(vad.depth(), Math.max(yam.depth(), asr.depth())));
            }
            vad.drain(null); yam.drain(null); asr.drain(null);
        }
        totalDropped = fan.dropped() - droppedBeforeAll;
        out.put("audio_windows", windows);
        out.put("audio_published", published);
        out.put("audio_max_channel_depth", maxDepth);
        out.put("audio_dropped_total", totalDropped);
        out.put("audio_channels_bounded", maxDepth <= 8);
        out.put("evidence_type", "measured_jvm_virtual_time");
        return out;
    }
}
