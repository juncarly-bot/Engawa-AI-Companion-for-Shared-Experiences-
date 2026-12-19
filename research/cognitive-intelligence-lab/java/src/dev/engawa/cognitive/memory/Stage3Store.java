package dev.engawa.cognitive.memory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;

/**
 * Persistence boundary for the Stage 3 engine. The engine serializes its compact segment
 * (compressed chunk bodies + delta-varint postings, see Stage3Engine#encodeSnapshot) and
 * hands the bytes to one of these stores:
 * <ul>
 *   <li>{@link MemorySnapshotStore}: in-memory (tests / per-request evaluation)</li>
 *   <li>{@link FileSnapshotStore}: single compact binary file (pure JDK, no external dependency)</li>
 *   <li>{@link SqliteSnapshotStore}: one SQLite BLOB row (index blob cache in memory after open;
 *       compared against Stage 2 row/ chunk SQLite storage in the reports)</li>
 * </ul>
 */
public interface Stage3Store extends AutoCloseable {
    byte[] readSnapshot();
    void writeSnapshot(byte[] data);
    long sizeBytes();
    void vacuum();
    @Override void close();

    final class MemorySnapshotStore implements Stage3Store {
        private byte[] data;
        @Override public byte[] readSnapshot() { return data; }
        @Override public void writeSnapshot(byte[] d) { this.data = d == null ? null : d.clone(); }
        @Override public long sizeBytes() { return data == null ? 0 : data.length; }
        @Override public void vacuum() {}
        @Override public void close() {}
    }

    final class FileSnapshotStore implements Stage3Store {
        private final Path path;
        public FileSnapshotStore(Path path) { this.path = path; }
        public Path path() { return path; }
        @Override public byte[] readSnapshot() {
            try { return Files.exists(path) ? Files.readAllBytes(path) : null; }
            catch (IOException e) { throw new IllegalStateException("snapshot read failed", e); }
        }
        @Override public void writeSnapshot(byte[] data) {
            try {
                if (path.getParent() != null) Files.createDirectories(path.getParent());
                Path tmp = path.resolveSibling(path.getFileName() + ".tmp");
                Files.write(tmp, data);
                try { Files.move(tmp, path, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE); }
                catch (IOException atomicFailed) { Files.move(tmp, path, StandardCopyOption.REPLACE_EXISTING); }
            } catch (IOException e) { throw new IllegalStateException("snapshot write failed", e); }
        }
        @Override public long sizeBytes() {
            try { return Files.exists(path) ? Files.size(path) : 0; } catch (IOException e) { return 0; }
        }
        @Override public void vacuum() {
            // one snapshot file is already compact; rewrite removes any filesystem slack
            byte[] d = readSnapshot();
            if (d != null) writeSnapshot(d);
        }
        @Override public void close() {}
    }

    final class SqliteSnapshotStore implements Stage3Store {
        private final Path path;
        private Connection conn;
        public SqliteSnapshotStore(Path path) {
            this.path = path;
            try {
                if (path.getParent() != null) Files.createDirectories(path.getParent());
                conn = DriverManager.getConnection("jdbc:sqlite:" + path.toAbsolutePath());
                try (Statement st = conn.createStatement()) {
                    st.execute("PRAGMA journal_mode=DELETE");
                    st.execute("PRAGMA synchronous=NORMAL");
                    st.execute("CREATE TABLE IF NOT EXISTS stage3_segment (id INTEGER PRIMARY KEY CHECK (id=1), data BLOB NOT NULL)");
                }
            } catch (Exception e) { throw new IllegalStateException("sqlite open failed: " + e.getMessage(), e); }
        }
        private Connection conn() {
            if (conn == null) throw new IllegalStateException("store closed");
            return conn;
        }
        @Override public byte[] readSnapshot() {
            try (PreparedStatement ps = conn().prepareStatement("SELECT data FROM stage3_segment WHERE id=1");
                 ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getBytes(1) : null;
            } catch (Exception e) { throw new IllegalStateException("sqlite snapshot read failed", e); }
        }
        @Override public void writeSnapshot(byte[] data) {
            try {
                conn().setAutoCommit(false);
                try (PreparedStatement ps = conn().prepareStatement(
                        "INSERT INTO stage3_segment(id,data) VALUES(1,?) ON CONFLICT(id) DO UPDATE SET data=excluded.data")) {
                    ps.setBytes(1, data); ps.executeUpdate();
                }
                conn().commit(); conn().setAutoCommit(true);
            } catch (Exception e) {
                try { conn().rollback(); conn().setAutoCommit(true); } catch (Exception ignored) {}
                throw new IllegalStateException("sqlite snapshot write failed", e);
            }
        }
        @Override public long sizeBytes() {
            long n = 0;
            for (String s : new String[]{"", "-wal", "-shm", "-journal"}) {
                try { Path p = Path.of(path + s); if (Files.exists(p)) n += Files.size(p); } catch (Exception ignored) {}
            }
            return n;
        }
        @Override public void vacuum() {
            try (Statement st = conn().createStatement()) { st.execute("VACUUM"); }
            catch (Exception e) { throw new IllegalStateException("sqlite vacuum failed", e); }
        }
        @Override public void close() {
            try { if (conn != null) { conn.close(); conn = null; } } catch (Exception ignored) {}
        }
    }
}
