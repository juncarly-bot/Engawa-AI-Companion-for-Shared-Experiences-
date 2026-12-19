package dev.muse.plus;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.os.BatteryManager;
import android.os.Debug;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.Assume;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;

/**
 * Phase 12 embodied-intelligence Android verification:
 * 1) real shipped WebP assets through the actual WebpMascot/MascotTrack/Canvas render path (all 53 catalog ids,
 *    representative draw frames, speech lip-sync priority, afterglow residual), not a schematic preview;
 * 2) a real-time 30-minute (configurable) Android 15 trial that runs the opt-in HYBRID engine with actual WebP
 *    rendering, RuntimeBudget and periodic stop/clear/delayed-firing probes, writing per-minute PSS/heap and
 *    final metrics to Download/engawa-phase7/embodied_*.txt (MediaStore via Phase7Metrics; no paid API).
 * Skipped unless engawaEmbodiedTrial=true is passed by the runner.
 */
@RunWith(AndroidJUnit4.class)
public class EmbodiedBodyDeviceTest {
    private static String[][] templates() {
        return new String[][]{
                {"win", "win", "win", "ゲーム"}, {"tense", "tense", "tense", "ゲーム"},
                {"win", "win", "win", "ゲーム"}, {"loss", "lose", "loss", "ゲーム"},
                {"flash", "curious_lean", "interesting", "動画"}, {"reveal", "realization", "interesting", "動画"},
                {"right", "nod", "win", "ゲーム"}, {"wrong", "surprise", "confused", "動画"},
                {"checked", "realization", "relief", "勉強"}, {"sad", "sad", "sad", "映画"},
                {"reunion", "moved", "moved", "映画"}, {"funny", "laugh_shoulder", "funny", "映画"},
                {"sound", "startled", "surprise", "ホラー"}, {"line", "nod", "talk", "映画"},
                {"music", "head_bob", "music", "音楽"}, {"flash", "book_react", "interesting", "読書"},
                {"flash", "curious_lean", "interesting", "読書"}, {"prepare", "", "", "動画"},
                {"speak", "", "talk", "動画"}, {"urgent", "startled", "surprise", "動画"},
                {"return", "", "", "動画"}, {"flash", "explain", "interesting", "勉強"},
                {"unknown", "", "", "鑑賞"}, {"flash", "debate", "interesting", "読書"}
        };
    }

    private static int nonTransparent(Bitmap bitmap) {
        int w = bitmap.getWidth(), h = bitmap.getHeight();
        int[] pixels = new int[w * h];
        bitmap.getPixels(pixels, 0, w, 0, 0, w, h);
        int count = 0;
        for (int p : pixels) if ((p >>> 24) != 0) count++;
        return count;
    }

    @Test public void realWebpAssetsRenderEmbodiedClipsAndPreserveLipSync() throws Exception {
        var ins = InstrumentationRegistry.getInstrumentation();
        Context context = ins.getTargetContext();
        // Catalog parity: 53 shipped ids, every one accepted by the actual MascotTrack from the real manifests.
        assertEquals(53, EmbodiedBody.catalog().size());
        assertEquals(53, AutonomyPersona.ALL_ANIMATIONS.size());
        assertTrue(AutonomyPersona.ALL_ANIMATIONS.containsAll(EmbodiedBody.catalog().keySet()));
        final WebpMascot[] mascotRef = new WebpMascot[1];
        final Bitmap[] bitmapRef = new Bitmap[1];
        final Canvas[] canvasRef = new Canvas[1];
        ins.runOnMainSync(() -> {
            try {
                mascotRef[0] = new WebpMascot(context.getAssets(), () -> true, 512);
                mascotRef[0].setBounds(0, 0, 512, 512);
                bitmapRef[0] = Bitmap.createBitmap(512, 512, Bitmap.Config.ARGB_8888);
                canvasRef[0] = new Canvas(bitmapRef[0]);
                long now = SystemClock.uptimeMillis();
                for (String id : EmbodiedBody.catalog().keySet()) {
                    mascotRef[0].track.clear();
                    assertTrue("real manifest accepts shipped clip " + id, mascotRef[0].track.perform(id, now += 200, .85f));
                }
            } catch (Exception e) { throw new RuntimeException(e); }
        });
        WebpMascot mascot = mascotRef[0];
        Bitmap bitmap = bitmapRef[0];
        Canvas canvas = canvasRef[0];
        String[] representative = {"win", "victory_comeback", "realization", "clap", "emotional_silence",
                "moved", "startled", "scared_watch", "nod", "curious_lean", "book_react", "head_bob", "look_around"};
        int drawn = 0;
        for (String clip : representative) {
            boolean[] rendered = {false};
            for (int attempt = 0; attempt < 40 && !rendered[0]; attempt++) {
                final int attemptNo = attempt;
                ins.runOnMainSync(() -> {
                    long now = SystemClock.elapsedRealtime();
                    mascot.track.clear();
                    assertTrue(mascot.track.perform(clip, now, .9f));
                    mascot.update("idle", "idle", 1500, false, false, "", false, true, false, 1f);
                    mascot.setAfterglow(clip.equals("victory_comeback") || clip.equals("realization") ? .30f : 0f);
                    bitmap.eraseColor(0);
                    mascot.draw(canvas);
                    String key = mascot.lastDrawnAssetKeyForTest();
                    rendered[0] = key != null && !key.isEmpty() && key.equals(mascot.lastRequestedAssetKeyForTest())
                            && nonTransparent(bitmap) > 0;
                });
                if (!rendered[0]) Thread.sleep(50);
            }
            assertTrue("actual WebpMascot draw path rendered " + clip + " (last=" + mascot.lastDrawnAssetKeyForTest() + ")",
                    rendered[0]);
            drawn++;
        }
        assertTrue("actual drawn frames: " + mascot.drawnFramesForTest(), mascot.drawnFramesForTest() >= drawn);
        assertTrue("representative clips drawn", drawn >= 10);

        // Speech lip-sync priority through the engine + real render path: win starts, speak cancels full-body via the
        // presenter, and the actual draw selects the talk mouth sprite while speaking.
        final EmbodiedBody[] engineRef = new EmbodiedBody[1];
        ins.runOnMainSync(() -> {
            mascot.track.clear();
            engineRef[0] = new EmbodiedBody(EmbodiedBody.Mode.HYBRID, EmbodiedBody.Preference.NORMAL,
                    new EmbodiedBody.Presenter() {
                        @Override public boolean present(String animation, String evidenceId, long atMs, float strength, boolean interrupting) {
                            if (mascot.track.perform(animation, SystemClock.elapsedRealtime(), strength)) {
                                mascot.invalidateSelf();
                                return true;
                            }
                            return false;
                        }
                        @Override public void cancel() { mascot.track.clear(); mascot.invalidateSelf(); }
                    });
            long now = SystemClock.uptimeMillis();
            engineRef[0].event(new EmbodiedBody.Event(now, "device-win", "win", "ゲーム", "win", "win", 1, 0, 0, false, false, false, true));
            assertNotNull("win started through real presenter", engineRef[0].activeId());
            engineRef[0].event(new EmbodiedBody.Event(now + 50, "device-speak", "speak", "ゲーム", "", "talk", 1, 0, 0, false, true, false, true));
            assertNull("speech cancels full-body clip", engineRef[0].activeId());
            assertEquals("presenter.cancel cleared the MascotTrack", "", mascot.track.choose(SystemClock.elapsedRealtime(),
                    "idle", "idle", 0, false, true, "talk_small").action());
        });
        boolean[] lipDrawn = {false};
        for (int attempt = 0; attempt < 40 && !lipDrawn[0]; attempt++) {
            ins.runOnMainSync(() -> {
                mascot.update("idle", "idle", 0, false, true, "talk_small", false, true, false, 1f);
                bitmap.eraseColor(0);
                mascot.draw(canvas);
                lipDrawn[0] = mascot.lastDrawnAssetKeyForTest().equals("expressions/talk_small")
                        && mascot.lastDrawnAssetKeyForTest().equals(mascot.lastRequestedAssetKeyForTest())
                        && nonTransparent(bitmap) > 0;
            });
            if (!lipDrawn[0]) Thread.sleep(50);
        }
        assertTrue("speaking draw uses the talk mouth sprite: " + mascot.lastDrawnAssetKeyForTest(), lipDrawn[0]);
        ins.runOnMainSync(() -> mascot.track.clear());
    }

    @Test public void developerSettingsExposeLegacyPreserveAndOptInEmbodiedFlags() throws Exception {
        var ins = InstrumentationRegistry.getInstrumentation();
        Context context = ins.getTargetContext();
        var prefs = context.getSharedPreferences("muse", Context.MODE_PRIVATE);
        boolean oldLegacy = prefs.getBoolean(EmbodiedBody.PREF_LEGACY, true);
        boolean oldB = prefs.getBoolean(EmbodiedBody.PREF_B, false);
        boolean oldHybrid = prefs.getBoolean(EmbodiedBody.PREF_HYBRID, false);
        prefs.edit().remove(EmbodiedBody.PREF_LEGACY).remove(EmbodiedBody.PREF_B).remove(EmbodiedBody.PREF_HYBRID).apply();
        android.app.Activity activity = ins.startActivitySync(new android.content.Intent(context, MainActivity.class)
                .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK));
        try {
            ins.runOnMainSync(() -> {
                var root = activity.getWindow().getDecorView();
                clickButton(root, "設定");
                clickButton(root, "開発者向け設定・デバッグ情報");
                root = activity.getWindow().getDecorView();
                android.widget.Switch legacy = findSwitch(root, "既存の身体表現（従来経路）");
                android.widget.Switch b = findSwitch(root, "B方式の身体調停（実験）");
                android.widget.Switch hybrid = findSwitch(root, "B+D ハイブリッド身体表現（実験）");
                assertNotNull("legacy expression flag", legacy);
                assertNotNull("B arbitration flag", b);
                assertNotNull("B+D hybrid flag", hybrid);
                assertTrue("existing expression path is the default", legacy.isChecked());
                assertFalse("B mode is opt-in by default", b.isChecked());
                assertFalse("hybrid mode is opt-in by default", hybrid.isChecked());
                b.setChecked(true);
                hybrid.setChecked(true);
                assertTrue("B flag persisted", prefs.getBoolean(EmbodiedBody.PREF_B, false));
                assertTrue("hybrid flag persisted", prefs.getBoolean(EmbodiedBody.PREF_HYBRID, false));
                b.setChecked(false);
                hybrid.setChecked(false);
                assertFalse(prefs.getBoolean(EmbodiedBody.PREF_B, true));
                assertFalse(prefs.getBoolean(EmbodiedBody.PREF_HYBRID, true));
            });
        } finally {
            ins.runOnMainSync(activity::finish);
            prefs.edit().putBoolean(EmbodiedBody.PREF_LEGACY, oldLegacy)
                    .putBoolean(EmbodiedBody.PREF_B, oldB).putBoolean(EmbodiedBody.PREF_HYBRID, oldHybrid).apply();
        }
    }

    private static void clickButton(android.view.View root, String text) {
        android.view.View found = findLabeled(root, text);
        assertNotNull("Missing button: " + text, found);
        assertTrue("click failed: " + text, found.performClick());
    }

    private static android.view.View findLabeled(android.view.View view, String text) {
        if (view instanceof android.widget.TextView tv && tv.getText().toString().equals(text)) return view;
        if (view instanceof android.view.ViewGroup box) {
            for (int i = 0; i < box.getChildCount(); i++) {
                android.view.View found = findLabeled(box.getChildAt(i), text);
                if (found != null) return found;
            }
        }
        return null;
    }

    private static android.widget.Switch findSwitch(android.view.View view, String text) {
        if (view instanceof android.widget.Switch sw && sw.getText().toString().equals(text)) return sw;
        if (view instanceof android.view.ViewGroup box) {
            for (int i = 0; i < box.getChildCount(); i++) {
                android.widget.Switch found = findSwitch(box.getChildAt(i), text);
                if (found != null) return found;
            }
        }
        return null;
    }

    @Test public void overlayHybridFlagDrivesRealWebpPathAndDebugSummary() throws Exception {
        var instrumentation = InstrumentationRegistry.getInstrumentation();
        var context = instrumentation.getTargetContext();
        var prefs = context.getSharedPreferences("muse", Context.MODE_PRIVATE);
        boolean oldObserve = prefs.getBoolean("observe", false);
        boolean oldLegacy = prefs.getBoolean(EmbodiedBody.PREF_LEGACY, true);
        boolean oldB = prefs.getBoolean(EmbodiedBody.PREF_B, false);
        boolean oldHybrid = prefs.getBoolean(EmbodiedBody.PREF_HYBRID, false);
        boolean wasAllowed = android.provider.Settings.canDrawOverlays(context);
        prefs.edit().putBoolean("observe", true).putBoolean(EmbodiedBody.PREF_LEGACY, true)
                .putBoolean(EmbodiedBody.PREF_B, false).putBoolean(EmbodiedBody.PREF_HYBRID, true).apply();
        android.app.Activity activity = instrumentation.startActivitySync(new android.content.Intent(context, MainActivity.class)
                .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK));
        try {
            if (!wasAllowed) {
                try (var pipe = new android.os.ParcelFileDescriptor.AutoCloseInputStream(instrumentation.getUiAutomation()
                        .executeShellCommand("appops set " + context.getPackageName() + " SYSTEM_ALERT_WINDOW allow"))) {
                    while (pipe.read() != -1) { /* drain */ }
                }
            }
            assertTrue("overlay permission unavailable", android.provider.Settings.canDrawOverlays(context));
            instrumentation.runOnMainSync(() -> activity.startForegroundService(new android.content.Intent(context, MuseOverlay.class)));
            long until = SystemClock.elapsedRealtime() + 30_000;
            while (MuseOverlay.active == null && SystemClock.elapsedRealtime() < until) Thread.sleep(100);
            assertNotNull("overlay did not start", MuseOverlay.active);
            MuseOverlay overlay = MuseOverlay.active;
            var mascotField = MuseOverlay.class.getDeclaredField("mascot");
            mascotField.setAccessible(true);
            var embodiedField = MuseOverlay.class.getDeclaredField("embodied");
            embodiedField.setAccessible(true);
            until = SystemClock.elapsedRealtime() + 20_000;
            while (mascotField.get(overlay) == null && SystemClock.elapsedRealtime() < until) Thread.sleep(100);
            assertNotNull("WebpMascot mounted", mascotField.get(overlay));
            boolean[] active = {false};
            for (int attempt = 0; attempt < 8 && !active[0]; attempt++) {
                instrumentation.runOnMainSync(() -> overlay.previewExpression("win"));
                Thread.sleep(450);
                instrumentation.runOnMainSync(() -> {
                    try {
                        var engine = (EmbodiedBody) embodiedField.get(overlay);
                        active[0] = engine != null && ("win".equals(engine.activeId()) || engine.stats().starts > 0);
                    } catch (Exception e) { throw new AssertionError(e); }
                });
            }
            assertTrue("hybrid engine presented through MuseOverlay", active[0]);
            instrumentation.runOnMainSync(() -> {
                String report = overlay.debugReport();
                assertTrue("debug summary exposes embodied mode and counters: " + report,
                        report.contains("embodied mode=HYBRID") && report.contains("starts="));
            });
        } finally {
            instrumentation.runOnMainSync(() -> {
                context.stopService(new android.content.Intent(context, MuseOverlay.class));
                activity.finish();
            });
            prefs.edit().putBoolean("observe", oldObserve).putBoolean(EmbodiedBody.PREF_LEGACY, oldLegacy)
                    .putBoolean(EmbodiedBody.PREF_B, oldB).putBoolean(EmbodiedBody.PREF_HYBRID, oldHybrid).apply();
            if (!wasAllowed) {
                try (var pipe = new android.os.ParcelFileDescriptor.AutoCloseInputStream(instrumentation.getUiAutomation()
                        .executeShellCommand("appops set " + context.getPackageName() + " SYSTEM_ALERT_WINDOW default"))) {
                    while (pipe.read() != -1) { /* drain */ }
                }
            }
        }
        long stopDeadline = SystemClock.elapsedRealtime() + 30_000;
        while (MuseOverlay.active != null && SystemClock.elapsedRealtime() < stopDeadline) Thread.sleep(100);
        assertNull("overlay did not stop", MuseOverlay.active);
    }

    @Test public void thirtyMinuteEmbodiedRealtimeTrial() throws Exception {
        var args = InstrumentationRegistry.getArguments();
        Assume.assumeTrue("engawaEmbodiedTrial runner argument", "true".equals(args.getString("engawaEmbodiedTrial")));
        int minutes = Math.max(1, Integer.parseInt(args.getString("engawaEmbodiedMinutes", "30")));
        long deadlineMs = minutes * 60_000L;
        var ins = InstrumentationRegistry.getInstrumentation();
        Context context = ins.getTargetContext();
        final long[] elapsed = new long[1];
        final AtomicInteger starts = new AtomicInteger(), draws = new AtomicInteger(), duplicateHits = new AtomicInteger();
        final AtomicInteger stopViolations = new AtomicInteger(), forbiddenViolations = new AtomicInteger();
        final AtomicInteger lipBodyCalls = new AtomicInteger(), lipDrawMisses = new AtomicInteger();
        final AtomicInteger lipFramesWhileSpeaking = new AtomicInteger();
        final AtomicLong drawNanos = new AtomicLong(), maxDrawNanos = new AtomicLong();
        final AtomicLong maxDrawInterval = new AtomicLong(), lastDrawAt = new AtomicLong();
        final AtomicReference<String> activity = new AtomicReference<>("ゲーム");
        final AtomicBoolean speaking = new AtomicBoolean(false);
        final AtomicBoolean assertStopped = new AtomicBoolean(false);
        final AtomicBoolean forbiddenArmed = new AtomicBoolean(false);
        final AtomicReference<String> forbiddenEvidence = new AtomicReference<>("");
        final WebpMascot[] mascotRef = new WebpMascot[1];
        final EmbodiedBody[] engineRef = new EmbodiedBody[1];
        final Handler[] handlerRef = new Handler[1];
        final Runnable[] loopRef = new Runnable[1];
        final Bitmap[] bitmapRef = new Bitmap[1];
        final AtomicBoolean finished = new AtomicBoolean(false);
        ins.runOnMainSync(() -> {
            try {
                WebpMascot mascot = new WebpMascot(context.getAssets(), () -> true, 512);
                mascot.setBounds(0, 0, 512, 512);
                Bitmap bitmap = Bitmap.createBitmap(512, 512, Bitmap.Config.ARGB_8888);
                Canvas canvas = new Canvas(bitmap);
                mascotRef[0] = mascot; bitmapRef[0] = bitmap;
                EmbodiedBody engine = new EmbodiedBody(EmbodiedBody.Mode.HYBRID, EmbodiedBody.Preference.NORMAL,
                        new EmbodiedBody.Presenter() {
                            @Override public boolean present(String animation, String evidenceId, long atMs, float strength, boolean interrupting) {
                                if (speaking.get()) lipBodyCalls.incrementAndGet();
                                if (assertStopped.get()) stopViolations.incrementAndGet();
                                if (forbiddenArmed.get() && evidenceId.equals(forbiddenEvidence.get())) forbiddenViolations.incrementAndGet();
                                if (mascot.track.perform(animation, SystemClock.elapsedRealtime(), strength)) {
                                    mascot.invalidateSelf();
                                    starts.incrementAndGet();
                                    return true;
                                }
                                return false;
                            }
                            @Override public void cancel() { mascot.track.clear(); mascot.invalidateSelf(); }
                        });
                engineRef[0] = engine;
                Handler handler = new Handler(Looper.getMainLooper());
                handlerRef[0] = handler;
                SystemClock.elapsedRealtime();
                loopRef[0] = new Runnable() {
                    @Override public void run() {
                        if (finished.get()) return;
                        long nowEl = SystemClock.elapsedRealtime();
                        // Sample speech once per frame so tick, update and the lip check see one consistent state
                        // (the speech window is toggled from the test thread).
                        final boolean sp = speaking.get();
                        PowerManager pm = context.getSystemService(PowerManager.class);
                        engine.tick(nowEl, activity.get(), sp, false, pm.getCurrentThermalStatus(), pm.isPowerSaveMode());
                        mascot.update("idle", "idle", 0, false, sp,
                                sp ? (draws.get() % 2 == 0 ? "talk_small" : "talk_large") : "", false, true, false, 1f);
                        mascot.setAfterglow((float) engine.residual(nowEl));
                        long ds = System.nanoTime();
                        bitmap.eraseColor(0);
                        mascot.draw(canvas);
                        long dn = System.nanoTime() - ds;
                        drawNanos.addAndGet(dn);
                        maxDrawNanos.accumulateAndGet(dn, Math::max);
                        int dr = draws.incrementAndGet();
                        long prev = lastDrawAt.getAndSet(SystemClock.elapsedRealtime());
                        if (prev > 0) maxDrawInterval.accumulateAndGet(SystemClock.elapsedRealtime() - prev, Math::max);
                        if (sp && dr > 4) {
                            lipFramesWhileSpeaking.incrementAndGet();
                            if (!mascot.lastDrawnAssetKeyForTest().contains("talk")) lipDrawMisses.incrementAndGet();
                        }
                        handler.postDelayed(this, 100);
                    }
                };
                handler.post(loopRef[0]);
            } catch (Exception e) { throw new RuntimeException(e); }
        });
        long start = SystemClock.elapsedRealtime();
        elapsed[0] = start;
        EmbodiedBody engine = engineRef[0];
        String[][] templates = templates();
        int seq = 0, minute = 0, probes = 0;
        long nextEvent = 2000, nextMinute = 60_000L, nextSpeech = 25_000L, speechEnd = -1;
        long warmPss = 0, warmJava = 0, warmNative = 0, finalPss = 0, finalJava = 0, finalNative = 0;
        List<Long> eventNanos = new ArrayList<>();
        AtomicLong maxEventMs = new AtomicLong();
        try {
            while (SystemClock.elapsedRealtime() - start < deadlineMs) {
                long now = SystemClock.elapsedRealtime() - start;
                if (!speaking.get() && now >= nextSpeech && now < deadlineMs - 5000) {
                    speaking.set(true);
                    speechEnd = now + 3500;
                    nextSpeech += 45000;
                }
                if (speaking.get() && now >= speechEnd) speaking.set(false);
                if (now >= nextEvent) {
                    String[] tp = templates[seq % templates.length];
                    activity.set(tp[3]);
                    String evidence = "trial-" + seq;
                    long up = SystemClock.uptimeMillis();
                    long t0 = System.nanoTime();
                    boolean duplicate = seq % 13 == 0;
                    ins.runOnMainSync(() -> {
                        engine.event(new EmbodiedBody.Event(up, evidence, tp[0], tp[3], tp[1], tp[2], 1, 0, 0,
                                false, speaking.get(), false, true));
                        if (duplicate) {
                            duplicateHits.incrementAndGet();
                            engine.event(new EmbodiedBody.Event(up, evidence, tp[0], tp[3], tp[1], tp[2], 1, 0, 0,
                                    false, speaking.get(), false, true));
                        }
                    });
                    long ns = System.nanoTime() - t0;
                    eventNanos.add(ns);
                    maxEventMs.accumulateAndGet(ns / 1_000_000L, Math::max);
                    seq++;
                    nextEvent = now + 3000 + (seq % 5) * 700L;
                }
                if (now >= nextMinute && now >= 60_000L) {
                    minute++;
                    nextMinute += 60_000L;
                    Runtime rt = Runtime.getRuntime();
                    long javaKb = (rt.totalMemory() - rt.freeMemory()) / 1024;
                    Debug.MemoryInfo mi = new Debug.MemoryInfo();
                    Debug.getMemoryInfo(mi);
                    long pss = mi.getTotalPss();
                    long nativeKb = Debug.getNativeHeapAllocatedSize() / 1024;
                    BatteryManager bm = context.getSystemService(BatteryManager.class);
                    int charge = bm == null ? -1 : bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY);
                    PowerManager pm = context.getSystemService(PowerManager.class);
                    EmbodiedBody.Stats st = engine.stats();
                    String progress = String.format(Locale.ROOT,
                            "embodied_progress minute=%d elapsedMs=%d events=%d starts=%d seqClips=%d idle=%d duplicates=%d "
                                    + "detectedDupes=%d conflicts=%d blocked=%d earlyCuts=%d deferred=%d invalidId=%d "
                                    + "maxQueue=%d maxGate=%d residual=%.3f draws=%d drawMeanMs=%.3f drawMaxMs=%.3f "
                                    + "maxDrawIntervalMs=%d thermal=%d charge=%d pssKb=%d javaKb=%d nativeKb=%d "
                                    + "actualApiCalls=0 actualCostUsd=0.0",
                            minute, SystemClock.elapsedRealtime() - start, seq, starts.get(), st.sequenceClips, st.idleStarts,
                            st.duplicates, duplicateHits.get(), st.conflicts, st.blocked, st.earlyCuts, st.deferred,
                            st.invalidId, st.maxQueue, st.maxGate, engine.residual(SystemClock.uptimeMillis()),
                            draws.get(), draws.get() == 0 ? 0 : drawNanos.get() / 1e6 / draws.get(), maxDrawNanos.get() / 1e6,
                            maxDrawInterval.get(), pm.getCurrentThermalStatus(), charge, pss, javaKb, nativeKb);
                    Phase7Metrics.write("embodied_progress", progress);
                    System.out.println("EngawaEmbodied trial " + progress);
                    if (minute == Math.min(2, minutes)) { warmPss = pss; warmJava = javaKb; warmNative = nativeKb; }
                    finalPss = pss; finalJava = javaKb; finalNative = nativeKb;

                    // Stop / deletion delayed-firing probes (every 5 minutes, or at minute 1 of a short smoke run).
                    if (minute % 5 == 0 || (minutes <= 2 && minute == 1)) {
                        probes++;
                        // (a) Memory deletion / clearPending while a compound tail is queued.
                        activity.set("ゲーム");
                        String probeId = "probe-tail-" + minute;
                        forbiddenEvidence.set(probeId);
                        long up = SystemClock.uptimeMillis();
                        ins.runOnMainSync(() -> engine.event(new EmbodiedBody.Event(up, probeId, "right", "ゲーム",
                                "nod", "win", 1, 0, 0, false, false, false, true)));
                        SystemClock.sleep(250);
                        ins.runOnMainSync(() -> {
                            engine.clearPending();
                            forbiddenArmed.set(true);
                        });
                        SystemClock.sleep(1500);
                        // (b) Stop while a queued sequence could otherwise fire; resume with new evidence.
                        forbiddenArmed.set(false);
                        long stopUp = SystemClock.uptimeMillis();
                        assertStopped.set(true);
                        ins.runOnMainSync(() -> engine.event(new EmbodiedBody.Event(stopUp, "probe-stop", "stop",
                                "ゲーム", "", "", 1, 0, 0, false, false, false, true)));
                        SystemClock.sleep(500);
                        long resumeUp = SystemClock.uptimeMillis();
                        final String resumeId = "probe-resume-" + minute;
                        ins.runOnMainSync(() -> engine.event(new EmbodiedBody.Event(resumeUp, resumeId,
                                "resume", "ゲーム", "", "", 1, 0, 0, false, false, false, true)));
                        assertStopped.set(false);
                    }
                }
                long remaining = Math.min(50, Math.max(5, nextEvent - (SystemClock.elapsedRealtime() - start)));
                SystemClock.sleep(remaining);
            }
            speaking.set(false);
            long elapsedMs = SystemClock.elapsedRealtime() - start;
            // Capture final state on the display thread then stop the draw loop.
            final EmbodiedBody.Stats[] finalStats = new EmbodiedBody.Stats[1];
            final int[] finalStarts = {0}, finalDraws = {0}, finalLipBody = {0}, finalLipMiss = {0}, finalLipFrames = {0};
            final int[] finalStopViol = {0}, finalForbiddenViol = {0};
            ins.runOnMainSync(() -> {
                finished.set(true);
                if (handlerRef[0] != null) handlerRef[0].removeCallbacksAndMessages(null);
                finalStats[0] = engine.stats();
                finalStarts[0] = starts.get();
                finalDraws[0] = draws.get();
                finalLipBody[0] = lipBodyCalls.get();
                finalLipMiss[0] = lipDrawMisses.get();
                finalLipFrames[0] = lipFramesWhileSpeaking.get();
                finalStopViol[0] = stopViolations.get();
                finalForbiddenViol[0] = forbiddenViolations.get();
            });
            if (finalPss == 0) {
                Debug.MemoryInfo mi = new Debug.MemoryInfo();
                Debug.getMemoryInfo(mi);
                finalPss = mi.getTotalPss();
                Runtime rt = Runtime.getRuntime();
                finalJava = (rt.totalMemory() - rt.freeMemory()) / 1024;
                finalNative = Debug.getNativeHeapAllocatedSize() / 1024;
                if (warmPss == 0) { warmPss = finalPss; warmJava = finalJava; warmNative = finalNative; }
            }
            eventNanos.sort(Long::compare);
            long p50 = eventNanos.isEmpty() ? 0 : eventNanos.get(eventNanos.size() / 2);
            long p95 = eventNanos.isEmpty() ? 0 : eventNanos.get(Math.min(eventNanos.size() - 1, (int) Math.ceil(eventNanos.size() * .95) - 1));
            double fps = elapsedMs <= 0 ? 0 : finalDraws[0] * 1000.0 / elapsedMs;
            EmbodiedBody.Stats st = finalStats[0];
            String line = String.format(Locale.ROOT,
                    "embodied_final device=%s sdk=%d minutes=%d elapsedMs=%d events=%d starts=%d seqClips=%d idle=%d "
                            + "duplicates=%d detectedDupes=%d conflicts=%d blocked=%d earlyCuts=%d deferred=%d invalidId=%d "
                            + "maxQueue=%d maxGate=%d residualPeak=%.3f attemptsAfterStop=%d stopViolations=%d forbiddenViolations=%d "
                            + "probes=%d draws=%d renderLoopFps=%.3f drawMeanMs=%.3f drawMaxMs=%.3f maxDrawIntervalMs=%d "
                            + "lipBodyCallsWhileSpeaking=%d lipDrawMisses=%d lipFramesWhileSpeaking=%d eventP50Ms=%.4f eventP95Ms=%.4f eventMaxMs=%d "
                            + "warmPssKb=%d finalPssKb=%d warmJavaKb=%d finalJavaKb=%d warmNativeKb=%d finalNativeKb=%d "
                            + "actualApiCalls=0 actualCostUsd=0.0",
                    android.os.Build.MODEL, android.os.Build.VERSION.SDK_INT, minutes, elapsedMs, seq, finalStarts[0],
                    st.sequenceClips, st.idleStarts, st.duplicates, duplicateHits.get(), st.conflicts, st.blocked,
                    st.earlyCuts, st.deferred, st.invalidId, st.maxQueue, st.maxGate, st.peakResidual,
                    st.attemptsAfterStop, finalStopViol[0], finalForbiddenViol[0], probes, finalDraws[0], fps,
                    finalDraws[0] == 0 ? 0 : drawNanos.get() / 1e6 / finalDraws[0], maxDrawNanos.get() / 1e6,
                    maxDrawInterval.get(), finalLipBody[0], finalLipMiss[0], finalLipFrames[0], p50 / 1e6, p95 / 1e6, maxEventMs.get(),
                    warmPss, finalPss, warmJava, finalJava, warmNative, finalNative);
            Phase7Metrics.write("embodied_final", line);
            System.out.println("EngawaEmbodied final " + line);
            assertTrue("real-time trial elapsed " + elapsedMs + " ms for " + minutes + " min", elapsedMs >= deadlineMs - 1500);
            // Event cadence is 3.0-5.8 s (mean 4.4 s), so at least 10 events/min are submitted by design.
            assertTrue("events submitted: " + seq + " for " + minutes + " min", seq >= minutes * 10);
            assertTrue("real renderer accepted body presentations: " + finalStarts[0], finalStarts[0] > 0);
            assertTrue("compound/afterglow beats presented: " + st.sequenceClips, st.sequenceClips > 0);
            assertTrue("same-event duplicates were detected and not replayed", st.duplicates > 0);
            assertEquals("no presenter call while speaking (lip sync)", 0, finalLipBody[0]);
            assertEquals("no lip sprite miss in the render loop", 0, finalLipMiss[0]);
            assertTrue("speech frames were sampled for lip sync: " + finalLipFrames[0], finalLipFrames[0] > 0);
            assertEquals("no starts while stopped", 0, finalStopViol[0]);
            assertEquals("no delayed tail after clearPending/deletion", 0, finalForbiddenViol[0]);
            assertEquals("no presenter attempts after stop", 0, st.attemptsAfterStop);
            assertEquals("no invalid animation ids", 0, st.invalidId);
            assertTrue("queue bounded: " + st.maxQueue, st.maxQueue <= EmbodiedBody.MAX_QUEUE);
            assertTrue("gate bounded: " + st.maxGate, st.maxGate <= BodyEvidenceGate.CAPACITY);
            assertTrue("render loop drew frames: " + finalDraws[0], finalDraws[0] > Math.max(10, minutes * 10));
            assertTrue("render loop fps: " + fps, fps > 1.0);
            if (warmPss > 0 && finalPss > 0) {
                assertTrue("PSS growth after warmup " + (finalPss - warmPss) + " KB", finalPss - warmPss < 96 * 1024);
                assertTrue("Java heap growth " + (finalJava - warmJava) + " KB", finalJava - warmJava < 48 * 1024);
                assertTrue("native heap growth " + (finalNative - warmNative) + " KB", finalNative - warmNative < 64 * 1024);
            }
        } finally {
            finished.set(true);
            try { ins.runOnMainSync(() -> { if (handlerRef[0] != null) handlerRef[0].removeCallbacksAndMessages(null); }); } catch (RuntimeException ignored) {}
            try { ins.runOnMainSync(() -> { if (mascotRef[0] != null) mascotRef[0].track.clear(); }); } catch (RuntimeException ignored) {}
            if (bitmapRef[0] != null) bitmapRef[0].recycle();
        }
    }
}
