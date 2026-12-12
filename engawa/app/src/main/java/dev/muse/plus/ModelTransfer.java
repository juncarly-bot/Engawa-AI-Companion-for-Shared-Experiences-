package dev.muse.plus;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.util.Locale;
import java.util.function.BooleanSupplier;
import java.util.regex.Pattern;

final class ModelTransfer {
    interface Progress {
        void update(long bytes, long total, long bytesPerSecond, boolean verifying);
    }

    static final class InvalidFile extends IOException {
        InvalidFile(String message) { super(message); }
    }

    private static final Pattern RANGE = Pattern.compile("bytes ([0-9]+)-([0-9]+)/([0-9]+)");
    private static final int BUFFER = 256 * 1024;

    static void fetch(ModelCatalog.FileSpec spec, File part, File destination,
                      BooleanSupplier stopped, Progress progress) throws Exception {
        transfer(spec, part, destination, stopped, progress, false);
    }

    // Loopback is used only in JVM transport tests. Catalog downloads always require HTTPS.
    static void transfer(ModelCatalog.FileSpec spec, File part, File destination,
                         BooleanSupplier stopped, Progress progress, boolean testLoopback) throws Exception {
        if (part.length() > spec.size() && !part.delete()) throw new IOException("一時ファイルを初期化できません");
        IOException last = null;
        for (int retry = 0; part.length() < spec.size() && retry < 4; retry++) {
            checkpoint(stopped);
            try {
                copy(URI.create(spec.url()), spec.size(), part, stopped, progress, testLoopback);
                if (part.length() != spec.size()) throw new IOException("ダウンロードが途中で終了しました");
            } catch (InvalidFile invalid) {
                throw invalid;
            } catch (IOException failure) {
                last = failure;
                checkpoint(stopped);
                if (retry < 3) {
                    for (int tick = 0; tick < (1 << retry) * 5; tick++) {
                        checkpoint(stopped);
                        Thread.sleep(200);
                    }
                }
            }
        }
        if (part.length() != spec.size()) throw last == null ? new IOException("ファイルサイズが違います") : last;
        progress.update(spec.size(), spec.size(), 0, true);
        if (!hasMagic(part) || !digest(part, stopped).equals(spec.sha256())) {
            Files.deleteIfExists(part.toPath());
            throw new InvalidFile("SHA-256 または GGUF ヘッダーが一致しません");
        }
        checkpoint(stopped);
        publish(part, destination);
    }

    private static void copy(URI uri, long total, File part, BooleanSupplier stopped,
                             Progress progress, boolean testLoopback) throws Exception {
        long offset = part.length();
        HttpURLConnection connection = open(uri, offset, testLoopback, stopped);
        try {
            int status = connection.getResponseCode();
            if (status == 206) {
                var range = RANGE.matcher(String.valueOf(connection.getHeaderField("Content-Range")));
                if (!range.matches() || Long.parseLong(range.group(1)) != offset
                        || Long.parseLong(range.group(2)) != total - 1 || Long.parseLong(range.group(3)) != total) {
                    throw new InvalidFile("再開位置を配布元で確認できません");
                }
            } else if (status == 200) {
                offset = 0; // The server ignored Range. Start a fresh file.
            } else {
                throw new IOException("配布元の応答 HTTP " + status);
            }
            long declared = connection.getContentLengthLong();
            if (declared != -1 && declared != total - offset) {
                throw new InvalidFile("配布ファイルのサイズが一致しません");
            }
            byte[] buffer = new byte[BUFFER];
            try (InputStream input = connection.getInputStream();
                 RandomAccessFile file = new RandomAccessFile(part, "rw")) {
                if (offset == 0) file.setLength(0);
                file.seek(offset);
                long bytes = offset;
                long lastBytes = bytes;
                long lastUpdate = System.nanoTime();
                progress.update(bytes, total, 0, false);
                while (bytes < total) {
                    checkpoint(stopped);
                    int count = input.read(buffer, 0, (int) Math.min(buffer.length, total - bytes));
                    if (count < 0) break;
                    file.write(buffer, 0, count);
                    bytes += count;
                    long now = System.nanoTime();
                    if (now - lastUpdate >= 350_000_000 || bytes == total) {
                        progress.update(bytes, total, (long) ((bytes - lastBytes) * 1e9 / (now - lastUpdate)), false);
                        lastBytes = bytes;
                        lastUpdate = now;
                    }
                }
                if (bytes == total && declared == -1 && input.read() != -1) {
                    file.setLength(0);
                    throw new InvalidFile("配布ファイルが指定サイズを超えています");
                }
                if (bytes == total) file.getFD().sync();
            }
        } finally {
            connection.disconnect();
        }
    }

    private static HttpURLConnection open(URI uri, long offset, boolean testLoopback,
                                          BooleanSupplier stopped) throws Exception {
        for (int redirects = 0; redirects <= 8; redirects++) {
            checkpoint(stopped);
            boolean tls = "https".equalsIgnoreCase(uri.getScheme());
            if (uri.getUserInfo() != null || uri.getHost() == null || !tls &&
                    !(testLoopback && "http".equals(uri.getScheme()) && "127.0.0.1".equals(uri.getHost()))) {
                throw new InvalidFile("モデルのダウンロードには HTTPS が必要です");
            }
            var connection = (HttpURLConnection) uri.toURL().openConnection();
            connection.setInstanceFollowRedirects(false);
            connection.setRequestProperty("Accept-Encoding", "identity");
            if (offset != 0) connection.setRequestProperty("Range", "bytes=" + offset + "-");
            connection.setConnectTimeout(12000);
            connection.setReadTimeout(12000);
            try {
                int status = connection.getResponseCode();
                if (status != 301 && status != 302 && status != 303 && status != 307 && status != 308) return connection;
                String location = connection.getHeaderField("Location");
                if (location == null) throw new IOException("ダウンロード先が見つかりません");
                uri = uri.resolve(location);
            } catch (Exception error) {
                connection.disconnect();
                throw error;
            }
            connection.disconnect();
        }
        throw new IOException("ダウンロード先のリダイレクトが多すぎます");
    }

    static boolean hasMagic(File path) throws IOException {
        try (var stream = new FileInputStream(path)) {
            return stream.read() == 'G' && stream.read() == 'G' && stream.read() == 'U' && stream.read() == 'F';
        }
    }

    static String digest(File path, BooleanSupplier stopped) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        try (var input = new DigestInputStream(new FileInputStream(path), digest)) {
            byte[] buffer = new byte[BUFFER];
            while (input.read(buffer) != -1) checkpoint(stopped);
        }
        StringBuilder hex = new StringBuilder(64);
        for (byte value : digest.digest()) hex.append(String.format(Locale.ROOT, "%02x", value & 255));
        return hex.toString();
    }

    static void publish(File part, File destination) throws IOException {
        try {
            Files.move(part.toPath(), destination.toPath(), StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException noAtomicMove) {
            Files.move(part.toPath(), destination.toPath(), StandardCopyOption.REPLACE_EXISTING);
        }
    }

    static void checkpoint(BooleanSupplier stopped) throws InterruptedException {
        if (stopped.getAsBoolean() || Thread.currentThread().isInterrupted()) throw new InterruptedException();
    }
}
