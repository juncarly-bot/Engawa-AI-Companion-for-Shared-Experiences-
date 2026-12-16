package dev.muse.plus;

import java.io.File;
import java.nio.file.Files;
import org.junit.Test;
import static org.junit.Assert.*;

/** Clean-up of the retired on-device LLM never touches anything outside no_backup/qwen. */
public class RetiredModelsTest {
    private static void write(File file, int bytes) throws Exception {
        file.getParentFile().mkdirs();
        Files.write(file.toPath(), new byte[bytes]);
    }

    @Test public void measuresAndDeletesOnlyTheModelDirectory() throws Exception {
        File noBackup = Files.createTempDirectory("no_backup").toFile();
        File models = RetiredModels.directory(noBackup);
        write(new File(models, "4B/weights.gguf"), 1000);
        write(new File(models, "4B/vision.gguf"), 200);
        write(new File(models, "2B/weights.gguf.part"), 30);
        File sound = new File(noBackup, "sense-20240717/model.onnx");
        write(sound, 50);

        assertEquals(1230, RetiredModels.size(models));
        assertTrue(RetiredModels.delete(models));
        assertFalse(models.exists());
        assertEquals(0, RetiredModels.size(models));
        assertTrue("SenseVoice and YAMNet files stay", sound.isFile());
        assertTrue(RetiredModels.delete(models));
    }

    @Test public void symbolicLinksAreRemovedButNeverFollowed() throws Exception {
        File noBackup = Files.createTempDirectory("no_backup").toFile();
        File outside = Files.createTempDirectory("user-data").toFile();
        File precious = new File(outside, "memories.json");
        write(precious, 10);
        File models = RetiredModels.directory(noBackup);
        models.mkdirs();
        try {
            Files.createSymbolicLink(new File(models, "link").toPath(), outside.toPath());
        } catch (UnsupportedOperationException | java.io.IOException unsupported) {
            return; // File system without links: nothing to verify.
        }
        assertEquals(0, RetiredModels.size(models));
        assertTrue(RetiredModels.delete(models));
        assertTrue(precious.isFile());
    }
}
