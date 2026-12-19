package dev.muse.plus;

import android.content.Intent;
import android.os.SystemClock;
import android.provider.Settings;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.Assume;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;

/** Requires the separately installed test-reader fixture and enabled Muse accessibility service. */
@RunWith(AndroidJUnit4.class)
public class ScreenObservationTest {
    private static String shell(String command) throws Exception {
        var descriptor = InstrumentationRegistry.getInstrumentation()
                .getUiAutomation(android.app.UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES).executeShellCommand(command);
        try (var input = new android.os.ParcelFileDescriptor.AutoCloseInputStream(descriptor)) {
            return new String(input.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8).strip();
        }
    }

    @Test public void permittedReaderScreenReachesMockObservation() throws Exception {
        var instrumentation = InstrumentationRegistry.getInstrumentation();
        var context = instrumentation.getTargetContext();
        Store store = Store.get(context);
        boolean fixtureMode = "true".equals(InstrumentationRegistry.getArguments().getString("rebindFixtureService"));
        connectScreenService(fixtureMode);
        String oldMode = store.prefs.getString("mode", null), oldAllow = store.prefs.getString("allow", null);
        String oldDeny = store.prefs.getString("deny", null);
        boolean hadObserve = store.prefs.contains("observe"), oldObserve = store.flag("observe");
        try {
            // Since the Phase 10 privacy fail-closed guard (F-007), ScreenAccess.target() requires observe=true.
            store.prefs.edit().putString("mode", "mock").putString("allow", "dev.muse.fixture").putString("deny", "")
                    .putBoolean("observe", true).commit();
            assertMockDecision(instrumentation, context, store, fixtureMode);
        } finally {
            var restore = store.prefs.edit().putString("mode", oldMode).putString("allow", oldAllow).putString("deny", oldDeny);
            if (hadObserve) restore.putBoolean("observe", oldObserve); else restore.remove("observe");
            restore.commit();
        }
    }

    private static void connectScreenService(boolean fixtureMode) throws Exception {
        // Opt-in only on an isolated test emulator. Do not disturb any other enabled services.
        if (fixtureMode) {
            String component = "dev.muse.plus/dev.muse.plus.ScreenAccess";
            String enabled = shell("settings get secure enabled_accessibility_services");
            assertTrue("requires an isolated emulator without any other accessibility services",
                    enabled.isEmpty() || "null".equals(enabled) || component.equals(enabled));
            if (ScreenAccess.active == null) {
                shell("settings delete secure enabled_accessibility_services");
                shell("settings put secure enabled_accessibility_services " + component);
            }
            shell("settings put secure accessibility_enabled 1");
        }
        long serviceDeadline = android.os.SystemClock.elapsedRealtime() + 60000;
        while (ScreenAccess.active == null && android.os.SystemClock.elapsedRealtime() < serviceDeadline) Thread.sleep(200);
        if (fixtureMode) assertNotNull("Fixture service did not connect", ScreenAccess.active);
        else Assume.assumeNotNull(ScreenAccess.active);
    }

    private static void assertMockDecision(android.app.Instrumentation instrumentation, android.content.Context context,
                                           Store store, boolean fixtureMode) throws Exception {
        Intent fixture = new Intent().setClassName("dev.muse.fixture", "dev.muse.fixture.Reader")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK)
                .putExtra("text", "【模擬勝利】ゲーム試験画面");
        try { context.startActivity(fixture); }
        catch (android.content.ActivityNotFoundException missing) {
            if (fixtureMode) throw new AssertionError("fixture is not installed", missing);
            Assume.assumeNoException("fixture is not installed", missing);
        }
        long deadline = android.os.SystemClock.elapsedRealtime() + 30000;
        var done = new CountDownLatch(1);
        var frame = new AtomicReference<ScreenAccess.Frame>();
        var failure = new AtomicReference<String>();
        // A fixture reset can disconnect the previous service after connectScreenService.
        // Check the current instance and begin capture in the same main-loop turn.
        var started = new java.util.concurrent.atomic.AtomicBoolean();
        while (!started.get() && android.os.SystemClock.elapsedRealtime() < deadline) {
            instrumentation.runOnMainSync(() -> {
                var access = ScreenAccess.active;
                if (access == null || !access.stillOn("dev.muse.fixture")) return;
                started.set(true);
                access.capture(false, value -> { frame.set(value); done.countDown(); },
                        value -> { failure.set(value); done.countDown(); });
            });
            if (!started.get()) Thread.sleep(200);
        }
        assertTrue("fixture did not become the permitted window", started.get());
        assertTrue("capture callback timed out", done.await(40, TimeUnit.SECONDS));
        assertNull(failure.get(), failure.get());
        assertNotNull(frame.get());
        assertEquals("dev.muse.fixture", frame.get().app());
        assertTrue(frame.get().text(), frame.get().text().contains("模擬勝利"));
        var answered = new CountDownLatch(1);
        var answer = new AtomicReference<String>();
        instrumentation.runOnMainSync(() -> Ai.run(store, new Ai.Request("observe", "", frame.get().text(), "", ""),
                ignored -> {}, value -> { answer.set(value); answered.countDown(); },
                error -> { failure.set(error); answered.countDown(); }));
        assertTrue("mock callback timed out", answered.await(30, TimeUnit.SECONDS));
        assertNull(failure.get(), failure.get());
        var decision = ObservationDecision.parse(answer.get());
        assertEquals("react", decision.action());
        assertEquals("ゲーム", Rules.activityMode("自動", decision.activity(), decision.activityConfidence()));
        assertEquals("win", Rules.silentEmotion(decision.action(), decision.score(), decision.emotion()));
        assertTrue(decision.text().isEmpty());
    }

    @Test public void periodicViewingReadsBothQuietCaptionsWithoutAnExtraAiEvaluation() throws Exception {
        var instrumentation = InstrumentationRegistry.getInstrumentation();
        Assume.assumeTrue("requires the isolated CI emulator",
                "true".equals(InstrumentationRegistry.getArguments().getString("rebindFixtureService")));
        connectScreenService(true);
        var context = instrumentation.getTargetContext();
        var prefs = Store.get(context).prefs;
        var before = prefs.getAll();
        var values = java.util.Map.<String, Object>of(
                "mode", "mock", "allow", "dev.muse.fixture", "deny", "", "sharedMode", "動画",
                "observe", true, "sampleViewing", true, "quietFrom", 0, "quietTo", 0, "observeSeconds", 120);
        var activity = instrumentation.startActivitySync(new Intent(context, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        boolean overlayAllowed = Settings.canDrawOverlays(context);
        var service = new Intent(context, MuseOverlay.class);
        try {
            if (!overlayAllowed) shell("appops set " + context.getPackageName() + " SYSTEM_ALERT_WINDOW allow");
            var settings = prefs.edit();
            values.forEach((key, value) -> put(settings, key, value));
            settings.commit();
            instrumentation.runOnMainSync(() -> activity.startForegroundService(service));
            long deadline = SystemClock.elapsedRealtime() + 20000;
            while (MuseOverlay.active == null && SystemClock.elapsedRealtime() < deadline) Thread.sleep(100);
            assertNotNull("overlay did not start", MuseOverlay.active);
            var timelineField = MuseOverlay.class.getDeclaredField("recentScenes");
            var evaluationField = MuseOverlay.class.getDeclaredField("lastEvaluation");
            timelineField.setAccessible(true);
            evaluationField.setAccessible(true);
            var overlay = MuseOverlay.active;
            var timeline = (MediaTimeline) timelineField.get(overlay);
            context.startActivity(new Intent().setClassName("dev.muse.fixture", "dev.muse.fixture.Reader")
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK)
                    .putExtra("silentCaptions", true));
            long firstEvaluation = 0;
            String replay = "";
            deadline = SystemClock.elapsedRealtime() + 45000;
            while (SystemClock.elapsedRealtime() < deadline) {
                replay = timeline.context(SystemClock.uptimeMillis(), Long.MAX_VALUE);
                if (firstEvaluation == 0) firstEvaluation = evaluationField.getLong(overlay);
                if (replay.contains("ALPHA") && replay.contains("BETA")) break;
                Thread.sleep(150);
            }
            assertTrue(replay, replay.contains("ALPHA"));
            assertTrue(replay, replay.contains("BETA"));
            assertTrue(replay, replay.indexOf("ALPHA") < replay.indexOf("BETA"));
            assertTrue(firstEvaluation > 0);
            assertEquals(firstEvaluation, evaluationField.getLong(overlay));
            // The evaluation went through the context engine and left a redacted decision trace.
            var report = new AtomicReference<String>();
            var traced = new AtomicReference<java.util.List<DecisionTrace.Entry>>();
            instrumentation.runOnMainSync(() -> { report.set(overlay.debugReport()); traced.set(overlay.recentDecisions(10)); });
            assertTrue(report.get(), report.get().contains("現在の状況") && report.get().contains("観察 AI 呼び出し"));
            assertFalse("no decision was traced", traced.get().isEmpty());
            assertTrue(traced.get().stream().noneMatch(entry -> DecisionTrace.render(entry).contains("CAPTION")));
        } finally {
            instrumentation.runOnMainSync(() -> { context.stopService(service); activity.finish(); });
            shell("am force-stop dev.muse.fixture");
            if (!overlayAllowed) shell("appops set " + context.getPackageName() + " SYSTEM_ALERT_WINDOW default");
            var restore = prefs.edit();
            values.keySet().forEach(key -> put(restore, key, before.get(key)));
            restore.commit();
        }
    }

    private static Object field(Object owner,String name) {
        try{
            var f=(owner instanceof Class<?> type?type:owner.getClass()).getDeclaredField(name);
            f.setAccessible(true);
            return f.get(owner);
        }catch(Exception e){throw new AssertionError(e);}
    }
    private static void await(String label,java.util.function.BooleanSupplier check)throws Exception{
        var ins=InstrumentationRegistry.getInstrumentation();
        long end=SystemClock.elapsedRealtime()+35000;
        var ok=new java.util.concurrent.atomic.AtomicBoolean();
        while(SystemClock.elapsedRealtime()<end){
            ins.runOnMainSync(()->ok.set(check.getAsBoolean()));
            if(ok.get())return;
            Thread.sleep(150);
        }
        fail(label+" / "+(MuseOverlay.active==null?"no overlay":MuseOverlay.active.debugReport()));
    }

    @Test public void oneTapSeesReaderAndConversationOperatesIt()throws Exception{
        Assume.assumeTrue("isolated CI only","true".equals(InstrumentationRegistry.getArguments().getString("rebindFixtureService")));
        var ins=InstrumentationRegistry.getInstrumentation();
        connectScreenService(true);
        var context=ins.getTargetContext();
        var prefs=Store.get(context).prefs;
        boolean granted=Settings.canDrawOverlays(context);
        var before=prefs.getAll();
        var activity=ins.startActivitySync(new Intent(context,MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        try{
            if(!granted)shell("appops set "+context.getPackageName()+" SYSTEM_ALERT_WINDOW allow");
            prefs.edit().putBoolean("joinedV1",true).putBoolean("ordinaryApps",true).putString("allow","")
                .putString("deny","").putBoolean("audioContext",false).putBoolean("observe",true)
                .putBoolean("tools",true).putString("mode","mock").putString("sharedMode","自動")
                .putBoolean("preferSilent",false).putString("talkStyle","lively").remove("spokeAt").commit();
            ins.runOnMainSync(()->ActivityTest.click(activity.getWindow().getDecorView(),"一緒に過ごす"));
            await("start",()->MuseOverlay.active!=null);
            Thread.sleep(1000);
            context.startActivity(new Intent().setClassName("dev.muse.fixture","dev.muse.fixture.Reader")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK|Intent.FLAG_ACTIVITY_CLEAR_TASK).putExtra("controls",true));
            var overlay=MuseOverlay.active;
            await("spontaneous bubble",()->String.valueOf(field(overlay,"bubble")).contains("ガウス"));
            ins.runOnMainSync(()->((android.view.View)field(overlay,"badge")).performClick());
            await("editor",()->field(overlay,"editor")!=null);
            ins.runOnMainSync(()->{
                var bar=(Composer)field(overlay,"editor");
                bar.field.setText("次のページを押して");
                ActivityTest.click(bar,"送信");
            });
            await("confirmation",()->field(PhoneTools.class,"confirmation") instanceof android.app.AlertDialog d && d.isShowing());
            ins.runOnMainSync(()->((android.app.AlertDialog)field(PhoneTools.class,"confirmation"))
                    .getButton(android.app.AlertDialog.BUTTON_POSITIVE).performClick());
            await("verified change in reader",()->{
                var access=ScreenAccess.active;
                return !PhoneTools.running() && access!=null && access.control(access.snapshot(),"前のページ")!=null;
            });
        }finally{
            ins.runOnMainSync(()->{PhoneTools.stop();context.stopService(new Intent(context,MuseOverlay.class));activity.finish();});
            shell("am force-stop dev.muse.fixture");
            if(!granted)shell("appops set "+context.getPackageName()+" SYSTEM_ALERT_WINDOW default");
            var restore=prefs.edit();
            for(String key:new String[]{"joinedV1","ordinaryApps","allow","deny","audioContext","observe","tools","mode","sharedMode","preferSilent","talkStyle"})put(restore,key,before.get(key));
            if(before.get("spokeAt") instanceof Long value)restore.putLong("spokeAt",value);else restore.remove("spokeAt");
            restore.commit();
        }
    }

    /** Device-only mode: the v3 engine reacts to a permitted screen on the device, calls no model and saves its state. */
    @Test public void autonomousEngineReactsOnTheDeviceWithoutAModel() throws Exception {
        Assume.assumeTrue("isolated CI only", "true".equals(InstrumentationRegistry.getArguments().getString("rebindFixtureService")));
        var ins = InstrumentationRegistry.getInstrumentation();
        connectScreenService(true);
        var context = ins.getTargetContext();
        var store = Store.get(context);
        var prefs = store.prefs;
        boolean granted = Settings.canDrawOverlays(context);
        var before = prefs.getAll();
        String[] keys = {"joinedV1", "ordinaryApps", "allow", "deny", "audioContext", "observe", "mode", "sharedMode", "legacyCompanion", "sampleViewing"};
        var activity = ins.startActivitySync(new Intent(context, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        var service = new Intent(context, MuseOverlay.class);
        int responses = Ai.visionResponses.get();
        try {
            if (!granted) shell("appops set " + context.getPackageName() + " SYSTEM_ALERT_WINDOW allow");
            prefs.edit().putBoolean("joinedV1", true).putBoolean("ordinaryApps", true).putString("allow", "").putString("deny", "")
                    .putBoolean("audioContext", false).putBoolean("observe", true).putString("mode", Ai.DEVICE)
                    .putString("sharedMode", "ゲーム").putBoolean("legacyCompanion", false).putBoolean("sampleViewing", true).commit();
            store.narrative().delete(AutonomyHost.KEY);
            ins.runOnMainSync(() -> activity.startForegroundService(service));
            await("start", () -> MuseOverlay.active != null);
            var overlay = MuseOverlay.active;
            assertNotNull("v3 engine is the standard path", overlay.autonomy());
            context.startActivity(new Intent().setClassName("dev.muse.fixture", "dev.muse.fixture.Reader")
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK).putExtra("text", "【模擬勝利】ボス撃破 勝利"));
            await("v3 decision", () -> overlay.recentDecisions(20).stream().anyMatch(e -> DecisionTrace.render(e).contains("自律人格 v3")));
            var traced = new AtomicReference<java.util.List<DecisionTrace.Entry>>();
            ins.runOnMainSync(() -> traced.set(overlay.recentDecisions(20)));
            var v3 = traced.get().stream().map(DecisionTrace::render).filter(r -> r.contains("自律人格 v3")).toList();
            assertTrue(v3.toString(), v3.stream().allMatch(r -> r.contains("（端末内）")));
            assertTrue("screen text must not reach the trace", v3.stream().noneMatch(r -> r.contains("模擬勝利") || r.contains("ボス撃破")));
            assertEquals("no model response in device-only mode", responses, Ai.visionResponses.get());
            ins.runOnMainSync(() -> context.stopService(service));
            await("saved state", () -> store.narrative().read(AutonomyHost.KEY) != null);
            var saved = new org.json.JSONObject(store.narrative().read(AutonomyHost.KEY));
            assertEquals(AutonomyState.VERSION, saved.getInt("version"));
            assertFalse("default retention keeps no screen text", saved.toString().contains("ボス撃破"));
        } finally {
            ins.runOnMainSync(() -> { context.stopService(service); activity.finish(); });
            shell("am force-stop dev.muse.fixture");
            if (!granted) shell("appops set " + context.getPackageName() + " SYSTEM_ALERT_WINDOW default");
            var restore = prefs.edit();
            for (String key : keys) put(restore, key, before.get(key));
            restore.commit();
        }
    }

    private static void put(android.content.SharedPreferences.Editor edit, String key, Object value) {
        if (value instanceof Boolean flag) edit.putBoolean(key, flag);
        else if (value instanceof Integer number) edit.putInt(key, number);
        else if (value instanceof String text) edit.putString(key, text);
        else edit.remove(key);
    }
}
