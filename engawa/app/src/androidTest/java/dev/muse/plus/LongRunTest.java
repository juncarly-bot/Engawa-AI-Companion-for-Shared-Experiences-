package dev.muse.plus;

import android.os.Debug;
import android.os.SystemClock;
import android.util.Log;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;

/**
 * Eight hours of shared viewing (1,440 frames, one every 20 s of story time) through the integrated pipeline on
 * Android 15: per-frame time, CPU time of the thread, retained Java and native heap, process PSS. Emulator figures,
 * not a phone's. Results go to logcat (tag EngawaLongRun) and to the test report.
 */
@RunWith(AndroidJUnit4.class)
public final class LongRunTest {
    @Test public void eightHoursOfViewingStayCheapAndBounded() {
        var context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        AutonomyConfig config = AutonomyHost.config(context);
        Debug.MemoryInfo before = new Debug.MemoryInfo();
        Debug.getMemoryInfo(before);
        long nativeBefore = Debug.getNativeHeapAllocatedSize() / 1024;
        long cpu0 = Debug.threadCpuTimeNanos(), wall0 = SystemClock.elapsedRealtime();
        var r = Phase8LongRun.run(config, 1440, 20);
        long cpuMs = (Debug.threadCpuTimeNanos() - cpu0) / 1_000_000, wallMs = SystemClock.elapsedRealtime() - wall0;
        Debug.MemoryInfo after = new Debug.MemoryInfo();
        Debug.getMemoryInfo(after);
        long nativeAfter = Debug.getNativeHeapAllocatedSize() / 1024;
        String line = r.line() + String.format(java.util.Locale.ROOT, "、CPU %,d ms／経過 %,d ms、ネイティブヒープ %,d → %,d KB、PSS %,d → %,d KB",
                cpuMs, wallMs, nativeBefore, nativeAfter, before.getTotalPss(), after.getTotalPss());
        Log.i("EngawaLongRun", line);
        InstrumentationRegistry.getInstrumentation().sendStatus(0, statusBundle(line));
        assertTrue(line, r.meanMs() < 50);
        assertTrue(line, r.heapAfterKb() - r.heapBeforeKb() < 64 * 1024);
        assertTrue(line, r.engineStateBytes() < 2_000_000);
    }

    private static android.os.Bundle statusBundle(String line) {
        var b = new android.os.Bundle();
        b.putString(android.app.Instrumentation.REPORT_KEY_STREAMRESULT, "EngawaLongRun " + line + "\n");
        return b;
    }
}
