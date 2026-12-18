package dev.muse.plus;

import java.util.List;
import org.junit.Test;
import static org.junit.Assert.*;

/** Phase 9 item 2: 1,000 / 10,000 / 50,000-row capacity, latency, RAM, gzip ratio and restart consistency. */
public class MemoryBenchmarkTest {
    @Test public void scaleBenchmark1k10k50k() throws Exception {
        for (int size : new int[]{1_000, 10_000, 50_000}) bench(size);
    }

    private void bench(int size) throws Exception {
        var store = new MemoryArchiveTest.MapStore();
        var archive = new MemoryArchive(store);
        long now = 1_800_000_000_000L;
        long t0 = System.nanoTime();
        archive.add(new MemoryArchive.Item(1, "episode", "固有の証言 億 の場面", "user", "作品A", "ミナ",
                now, 5, 100, now, 95, false, 0));
        for (int i = 2; i <= size; i++) {
            archive.add(new MemoryArchive.Item(i, "episode", "作品A の場面 " + i + " の記録 です", "ai", "作品A", "",
                    now - i * 1000L, 3, 80, now - i * 1000L, 40, false, 0));
        }
        long addMs = (System.nanoTime() - t0) / 1_000_000L;
        long f0 = System.nanoTime();
        assertTrue(archive.flush());
        long flushMs = (System.nanoTime() - f0) / 1_000_000L;
        var filter = MemoryArchive.Filter.all(now + 1000);
        var first = archive.search("億", filter, 4);
        assertFalse("query must find target at " + size, first.isEmpty());
        assertEquals(1L, first.get(0).item().id());
        long s0 = System.nanoTime();
        for (int i = 0; i < 20; i++) archive.search("億", filter, 4);
        long searchUs = (System.nanoTime() - s0) / 1000L / 20L;
        var stats = archive.stats();
        assertTrue(stats.compressedBytes() < stats.ramBytes());
        long r0 = System.nanoTime();
        var reloaded = new MemoryArchive(store);
        long reloadMs = (System.nanoTime() - r0) / 1_000_000L;
        assertEquals(size, reloaded.size());
        var again = reloaded.search("億", filter, 4);
        assertFalse(again.isEmpty());
        assertEquals(1L, again.get(0).item().id());
        assertTrue(reloaded.delete(1));
        assertTrue(reloaded.flush());
        var afterDelete = new MemoryArchive(store);
        assertEquals(size - 1, afterDelete.size());
        assertTrue(afterDelete.search("億", filter, 4).isEmpty());
        System.out.println("EngawaPhase9 memory_bench size=" + size + " addMs=" + addMs + " flushMs=" + flushMs
                + " reloadMs=" + reloadMs + " searchUs=" + searchUs + " active=" + stats.active() + " archived="
                + stats.archived() + " indexBytes=" + stats.indexBytes() + " ramBytes=" + stats.ramBytes()
                + " gzipBase64Bytes=" + stats.compressedBytes() + " afterDelete=" + afterDelete.size()
                + " stats=\"" + stats.summary() + "\"");
    }
}
