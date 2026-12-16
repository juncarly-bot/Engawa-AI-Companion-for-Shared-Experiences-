package dev.muse.plus;

import java.io.File;

/**
 * Files left by the retired on-device LLM (pre-0.6: no_backup/qwen/&lt;id&gt;/weights.gguf, vision.gguf, *.part).
 * They are only measured and, after the user confirms, deleted. Nothing outside that directory is touched:
 * SenseVoice and YAMNet live in no_backup/sense-*, memories in the database, characters in files/.
 */
final class RetiredModels {
    static final String DIRECTORY = "qwen";

    static File directory(File noBackup) { return new File(noBackup, DIRECTORY); }

    /** Total bytes, without following symbolic links. */
    static long size(File file) {
        if (file == null || !file.exists() || java.nio.file.Files.isSymbolicLink(file.toPath())) return 0;
        if (file.isFile()) return file.length();
        long total = 0;
        File[] children = file.listFiles();
        if (children != null) for (File child : children) total += size(child);
        return total;
    }

    /** Deletes the directory tree; true when nothing is left. Symbolic links are removed, never followed. */
    static boolean delete(File file) {
        if (file == null || !file.exists() && !java.nio.file.Files.isSymbolicLink(file.toPath())) return true;
        if (file.isDirectory() && !java.nio.file.Files.isSymbolicLink(file.toPath())) {
            File[] children = file.listFiles();
            if (children != null) for (File child : children) delete(child);
        }
        return file.delete() || !file.exists();
    }

    private RetiredModels() {}
}
