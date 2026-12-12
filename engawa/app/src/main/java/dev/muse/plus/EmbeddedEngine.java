package dev.muse.plus;

import android.app.ActivityManager;
import android.content.Context;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

final class EmbeddedEngine {
    interface Sink { void emit(byte[] token); }
    static final class LocalError extends IOException {
        final boolean lowMemory;
        LocalError(String message, boolean lowMemory) { super(message); this.lowMemory = lowMemory; }
    }
    private static final AtomicLong IDS = new AtomicLong();
    private static final Object LOCK = new Object();
    private static final java.util.concurrent.ScheduledExecutorService IDLE =
            Executors.newSingleThreadScheduledExecutor();
    private static final boolean AVAILABLE;
    static {
        boolean loaded;
        try {
            System.loadLibrary("muse_local");
            loaded = true;
        } catch (LinkageError unavailable) {
            loaded = false;
        }
        AVAILABLE = loaded;
    }

    record Status(String state, String detail, double tokensPerSec, int contextLength) {}
    private static volatile Status status = new Status("未読み込み", "", 0, 0);
    private static String loadedKey;
    private static int loadedMode;
    private static ScheduledFuture<?> idleUnload;
    static Status status() { return status; }
    static long job() { return IDS.incrementAndGet(); }
    static void stop(long id) { if (AVAILABLE && id != 0) nativeCancel(id); }

    static void unload() {
        synchronized (LOCK) {
            if (AVAILABLE) nativeUnload();
            if (idleUnload != null) idleUnload.cancel(false);
            loadedKey = null;
            loadedMode = 0;
            status = new Status("未読み込み", "", 0, 0);
        }
    }

    static void prepare(Context context, File model, long id, BooleanSupplier stopped) throws Exception {
        synchronized (LOCK) {
            try {
                open(context, model, null, id, stopped);
            } finally { scheduleUnload(); }
        }
    }

    static String describeImage(Context context, File model, File projection, String system,
                                byte[] image, long id, BooleanSupplier stopped) throws Exception {
        synchronized (LOCK) {
            String description = generate(context, model, projection, system, "画面の状況を短く記述してください。",
                    image, false, 80, id, stopped, null);
            // The inference engine may fall back to text when the projector cannot load.
            return "画面画像 + OCR".equals(status.detail()) ? description : "";
        }
    }

    static String generate(Context context, File model, File projection, String system, String payload,
                           byte[] image, boolean structured, int maxTokens, long id,
                           BooleanSupplier stopped, Consumer<String> streaming) throws Exception {
        synchronized (LOCK) {
            try {
                open(context, model, image.length > 0 ? projection : null, id, stopped);
                ModelTransfer.checkpoint(stopped);
                long start = System.nanoTime();
                boolean hasImage = loadedMode == 2 && image.length != 0;
                status = new Status("推論中", hasImage ? "画像処理を試行中" : "CPU / テキスト", 0, status.contextLength());
                ByteArrayOutputStream output = new ByteArrayOutputStream();
                int[] pieces = {0};
                int count;
                try {
                    count = nativeGenerate(utf8(system), utf8(payload), hasImage ? image : null,
                            maxTokens, structured, id, value -> {
                                output.write(value, 0, value.length);
                                if (streaming != null && ++pieces[0] % 4 == 0) {
                                    streaming.accept(Rules.visibleAnswer(output.toString(StandardCharsets.UTF_8)));
                                }
                            });
                } catch (IOException error) {
                    ModelTransfer.checkpoint(stopped);
                    throw new LocalError("内蔵モデルの生成に失敗しました。入力を短くするか小さいモデルを選んでください。", false);
                }
                ModelTransfer.checkpoint(stopped);
                String result = Rules.visibleAnswer(output.toString(StandardCharsets.UTF_8)).strip();
                if (result.isEmpty()) throw new LocalError("内蔵モデルから応答がありません", false);
                boolean usedImage = count >= 10000;
                status = new Status("使用可能", usedImage ? "画面画像 + OCR" : "CPU / テキスト",
                        (count % 10000) * 1e9 / (System.nanoTime() - start), status.contextLength());
                return result;
            } catch (InterruptedException stoppedError) {
                status = new Status("一時停止中", "推論を中断しました", 0, status.contextLength());
                throw stoppedError;
            } catch (LocalError error) {
                status = new Status(error.lowMemory ? "メモリ不足" : "エラー", error.getMessage(), 0, 0);
                throw error;
            } finally { scheduleUnload(); }
        }
    }

    private static void open(Context context, File model, File projection, long id, BooleanSupplier stopped) throws Exception {
        if (!AVAILABLE) throw new LocalError("この端末では内蔵推論ライブラリを起動できません", false);
        if (!model.isFile()) throw new LocalError("「内蔵 Qwen の管理」でモデルを先に取得してください", false);
        ModelTransfer.checkpoint(stopped);
        var manager = context.getSystemService(ActivityManager.class);
        var memory = new ActivityManager.MemoryInfo();
        manager.getMemoryInfo(memory);
        String key = model.getPath() + ":" + model.length() + ":" + model.lastModified();
        boolean visionRequested = projection != null && projection.isFile() && !memory.lowMemory
                && memory.availMem >= Math.max(1200L << 20, model.length() / 2 + (projection.length()));
        if (visionRequested) key += ":" + projection.lastModified();
        if (key.equals(loadedKey) || (projection == null && loadedKey != null && loadedKey.startsWith(key + ":"))) return;
        nativeUnload();
        loadedKey = null;
        loadedMode = 0;
        if (memory.lowMemory || memory.availMem < Math.max(360L << 20, model.length() / 2)) {
            throw new LocalError("メモリ不足です。画像入力をオフにするか、2B / 0.8B に切り替えてください。", true);
        }
        status = new Status("読み込み中", "CPU / mmap", 0, 0);
        int threads = Math.max(1, Math.min(4, Runtime.getRuntime().availableProcessors()));
        int length = 2048;
        try {
            loadedMode = nativeLoad(utf8(model.getPath()), visionRequested ? utf8(projection.getPath()) : null,
                    length, threads, id);
        } catch (IOException failed) {
            ModelTransfer.checkpoint(stopped);
            length = 1024;
            try {
                loadedMode = nativeLoad(utf8(model.getPath()), null, length, threads, id);
            } catch (IOException smallerFailed) {
                ModelTransfer.checkpoint(stopped);
                boolean allocation = String.valueOf(failed.getMessage()).contains("allocation")
                        || String.valueOf(smallerFailed.getMessage()).contains("allocation");
                throw new LocalError(allocation
                        ? "メモリ不足です。2B / 0.8B に切り替えてください。"
                        : "モデルを読み込めません。対応 GGUF を確認するか、2B / 0.8B をお試しください。", allocation);
            }
        }
        loadedKey = key;
        status = new Status("使用可能", loadedMode == 2 ? "CPU / 画像対応" : "CPU / OCR テキスト", 0, length);
    }

    private static void scheduleUnload() {
        if (idleUnload != null) idleUnload.cancel(false);
        if (loadedKey != null) idleUnload = IDLE.schedule(EmbeddedEngine::unload, 120, TimeUnit.SECONDS);
    }

    private static byte[] utf8(String value) { return value.getBytes(StandardCharsets.UTF_8); }
    private static native int nativeLoad(byte[] model, byte[] projection, int context, int threads, long id) throws IOException;
    private static native int nativeGenerate(byte[] system, byte[] user, byte[] jpeg, int maxTokens,
                                             boolean structured, long id, Sink sink) throws IOException;
    private static native void nativeCancel(long id);
    private static native void nativeUnload();
}
