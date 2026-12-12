package dev.muse.plus;

import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.provider.OpenableColumns;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.util.concurrent.Executors;

final class ModelManager {
    record Status(String state, long bytes, long total, long speed, String message) {}
    private static final java.util.concurrent.ExecutorService WORK = Executors.newSingleThreadExecutor();
    static final String IMPORTED = "imported";
    private static volatile Status status = new Status("未ダウンロード", 0, 0, 0, "");
    private static Operation current;

    private static final class Operation {
        volatile long nativeId;
        volatile boolean stop;
        volatile boolean cancel;
        void pause(boolean discard) {
            cancel = discard;
            stop = true;
            EmbeddedEngine.stop(nativeId);
        }
    }

    static Status status() { return status; }
    static synchronized boolean busy() { return current != null; }
    static synchronized void pause(boolean discard) { if (current != null) current.pause(discard); }

    static File weights(Context c, String id) { return new File(directory(c, id), "weights.gguf"); }
    static File projection(Context c, String id) { return new File(directory(c, id), "vision.gguf"); }
    private static File directory(Context c, String id) {
        if (!id.equals(IMPORTED) && ModelCatalog.find(id) == null) throw new IllegalArgumentException("モデルが不明です");
        return new File(new File(c.getNoBackupFilesDir(), "qwen"), id);
    }
    private static File partial(File file) { return new File(file.getParentFile(), file.getName() + ".part"); }

    static long remaining(Context c, String id, boolean vision) {
        var model = ModelCatalog.find(id);
        if (model == null) return 0;
        return remaining(weights(c, id), model.weights()) +
                (vision ? remaining(projection(c, id), model.projection()) : 0);
    }
    private static long remaining(File file, ModelCatalog.FileSpec spec) {
        return file.length() == spec.size() ? 0 : spec.size() - Math.min(partial(file).length(), spec.size());
    }

    static void launch(Context context, String id, boolean vision, Uri importUri) {
        if (busy()) return;
        Ai.cancelAll();
        Intent intent = new Intent(context, ModelDownloadService.class).putExtra("model", id).putExtra("vision", vision);
        if (importUri != null) intent.setData(importUri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        context.startForegroundService(intent);
    }

    static synchronized boolean start(ModelDownloadService service, int startId, String id, boolean vision, Uri importUri) {
        if (current != null) return false;
        Operation operation = new Operation();
        current = operation;
        status = new Status(importUri == null ? "準備中" : "インポート中", 0, 0, 0, "");
        WORK.execute(() -> {
            Context context = service.getApplicationContext();
            try {
                String visionNotice = "";
                File model = weights(context, id);
                File mmproj = projection(context, id);
                Files.createDirectories(model.getParentFile().toPath());
                var spec = ModelCatalog.find(id);
                if (importUri != null) {
                    EmbeddedEngine.unload();
                    importFile(context, importUri, model, operation);
                } else if (spec != null) {
                    long missing = remaining(context, id, vision);
                    if (missing > 0 && model.getParentFile().getUsableSpace() < missing + (128L << 20)) {
                        throw new IOException("空きストレージが不足しています");
                    }
                    if (missing > 0 && Store.get(context).flag("offline")) {
                        throw new IOException("ダウンロード時は「完全オフライン」を一時的に解除してください");
                    }
                    long total = spec.weights().size() + (vision ? spec.projection().size() : 0);
                    fetch(spec.weights(), model, 0, total, operation);
                    if (vision) {
                        try { fetch(spec.projection(), mmproj, spec.weights().size(), total, operation); }
                        catch (IOException error) {
                            ModelTransfer.checkpoint(() -> operation.stop);
                            visionNotice = "画像ファイルを準備できなかったため、画面参照には OCR を使います。";
                        }
                    }
                } else if (!model.isFile()) {
                    throw new IOException("インポート済みのモデルがありません");
                }
                ModelTransfer.checkpoint(() -> operation.stop);
                status = new Status("読み込み中", 0, 0, 0, "内蔵 CPU モデルを準備しています");
                operation.nativeId = EmbeddedEngine.job();
                EmbeddedEngine.prepare(context, model, operation.nativeId, () -> operation.stop);
                ModelTransfer.checkpoint(() -> operation.stop);
                Store.get(context).prefs.edit().putString("embeddedModel", id).putString("embeddedChoice", id)
                        .putBoolean("embeddedVision", vision).putString("mode", "embedded").apply();
                status = new Status("使用可能", 0, 0, 0, visionNotice);
            } catch (Exception error) {
                if (operation.stop) {
                    if (operation.cancel) {
                        try {
                            Files.deleteIfExists(partial(weights(context, id)).toPath());
                            Files.deleteIfExists(partial(projection(context, id)).toPath());
                        } catch (IOException ignored) { }
                    }
                    status = new Status(operation.cancel ? "キャンセル済み" : "一時停止中", 0, 0, 0, "");
                } else {
                    String message = error instanceof ModelTransfer.InvalidFile || error instanceof EmbeddedEngine.LocalError
                            ? error.getMessage() : error instanceof IOException && error.getMessage() != null
                            && error.getMessage().matches(".*[ぁ-龯].*") ? error.getMessage()
                            : "モデルの準備に失敗しました。通信、ファイル、空き容量を確認してください。";
                    status = new Status(error instanceof EmbeddedEngine.LocalError e && e.lowMemory
                            ? "メモリ不足" : "エラー", 0, 0, 0, message);
                }
            } finally {
                synchronized (ModelManager.class) { current = null; }
                service.finishDownload(startId);
            }
        });
        return true;
    }

    static synchronized void discardPartial(Context context, String id) {
        if (current != null) return;
        WORK.execute(() -> {
            try {
                Files.deleteIfExists(partial(weights(context, id)).toPath());
                Files.deleteIfExists(partial(projection(context, id)).toPath());
                status = new Status("キャンセル済み", 0, 0, 0, "");
            } catch (IOException error) {
                status = new Status("エラー", 0, 0, 0, "一時ファイルを削除できませんでした");
            }
        });
    }

    static synchronized void delete(Context context, String id) {
        if (current != null) return;
        Ai.cancelAll();
        current = new Operation();
        status = new Status("削除中", 0, 0, 0, "");
        WORK.execute(() -> {
            try {
                EmbeddedEngine.unload();
                for (File file : new File[]{weights(context, id), projection(context, id)}) {
                    Files.deleteIfExists(file.toPath());
                    Files.deleteIfExists(partial(file).toPath());
                }
                status = new Status("未ダウンロード", 0, 0, 0, "");
            } catch (IOException error) {
                status = new Status("エラー", 0, 0, 0, "ファイルを削除できませんでした");
            } finally {
                synchronized (ModelManager.class) { current = null; }
            }
        });
    }

    static void unload() {
        Ai.cancelAll();
        WORK.execute(EmbeddedEngine::unload);
    }

    private static void fetch(ModelCatalog.FileSpec spec, File destination, long preceding, long total,
                              Operation operation) throws Exception {
        if (destination.length() == spec.size()) return; // Published only after verification.
        ModelTransfer.fetch(spec, partial(destination), destination, () -> operation.stop, (bytes, fileTotal, rate, verifying) ->
                status = new Status(verifying ? "整合性を検証中" : "ダウンロード中",
                        preceding + bytes, total, rate, ""));
    }

    private static void importFile(Context c, Uri uri, File destination, Operation operation) throws Exception {
        long total = -1;
        try (var cursor = c.getContentResolver().query(uri, new String[]{OpenableColumns.SIZE}, null, null, null)) {
            if (cursor != null && cursor.moveToFirst() && !cursor.isNull(0)) total = cursor.getLong(0);
        }
        File part = partial(destination);
        if (total > 0 && total + (128L << 20) > part.getParentFile().getUsableSpace()) {
            throw new IOException("インポート用の空きストレージが不足しています");
        }
        try (var input = c.getContentResolver().openInputStream(uri); var output = new FileOutputStream(part)) {
            if (input == null) throw new IOException("GGUF ファイルを開けません");
            long bytes = 0;
            byte[] buffer = new byte[256 * 1024];
            for (int count; (count = input.read(buffer)) != -1;) {
                ModelTransfer.checkpoint(() -> operation.stop);
                if (bytes + count > (10L << 30)) throw new IOException("GGUF の容量が上限を超えています");
                output.write(buffer, 0, count);
                bytes += count;
                status = new Status("インポート中", bytes, total, 0, "");
            }
            if (total > 0 && bytes != total) throw new IOException("GGUF のファイルサイズが一致しません");
            output.getFD().sync();
        }
        if (!ModelTransfer.hasMagic(part)) throw new ModelTransfer.InvalidFile("GGUF ファイルを選択してください");
        String hash = ModelTransfer.digest(part, () -> operation.stop);
        ModelTransfer.checkpoint(() -> operation.stop);
        operation.nativeId = EmbeddedEngine.job();
        try {
            EmbeddedEngine.prepare(c, part, operation.nativeId, () -> operation.stop);
            ModelTransfer.checkpoint(() -> operation.stop);
            ModelTransfer.publish(part, destination);
            Store.get(c).prefs.edit().putString("importHash", hash).apply();
        } finally {
            EmbeddedEngine.unload();
            Files.deleteIfExists(part.toPath());
        }
    }
}
