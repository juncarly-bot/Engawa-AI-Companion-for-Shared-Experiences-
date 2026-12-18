package dev.muse.plus;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.Test;
import static org.junit.Assert.*;

/**
 * Phase 7 item 8: permanent CRLF fix. The frozen evaluation fixtures are verified by SHA-256 (Phase8EvalTest), so
 * their working-tree bytes must stay LF on every platform (Windows with core.autocrlf=true used to turn them into
 * CRLF and fail two frozen-data checks). engawa/.gitattributes forces eol=lf for tools/eval/**; this test guards both
 * the attribute rule and the checked-out bytes.
 */
public class EvalLineEndingsTest {
    static Path engawaDir() {
        Path dir = java.nio.file.Paths.get("").toAbsolutePath();
        for (int i = 0; i < 8 && dir != null; i++, dir = dir.getParent()) {
            if (Files.isDirectory(dir.resolve("tools/eval"))) return dir;
            if (Files.isDirectory(dir.resolve("engawa/tools/eval"))) return dir.resolve("engawa");
        }
        throw new AssertionError("engawa/tools/eval not found from " + java.nio.file.Paths.get("").toAbsolutePath());
    }

    @Test public void gitAttributesForceLfForFrozenEvaluationData() throws Exception {
        String attributes = new String(Files.readAllBytes(engawaDir().resolve(".gitattributes")), java.nio.charset.StandardCharsets.UTF_8);
        assertTrue("tools/eval/** text eol=lf", attributes.contains("tools/eval/** text eol=lf"));
        assertTrue("gradlew.bat kept as crlf", attributes.contains("gradlew.bat text eol=crlf"));
        assertTrue("gradlew kept as lf", attributes.contains("gradlew text eol=lf"));
    }

    @Test public void noEvaluationJsonContainsCrLfInTheWorkingTree() throws Exception {
        Path eval = engawaDir().resolve("tools/eval");
        List<Path> files = new ArrayList<>();
        try (var walk = Files.walk(eval)) { walk.filter(p -> p.toString().endsWith(".json")).forEach(files::add); }
        assertTrue("evaluation files found", files.size() >= 10);
        List<String> bad = new ArrayList<>();
        for (Path p : files) {
            byte[] bytes = Files.readAllBytes(p);
            for (byte b : bytes) if (b == 0x0d) { bad.add(eval.relativize(p).toString()); break; }
        }
        assertEquals("CRLF found in frozen evaluation JSON (check .gitattributes and re-checkout)", List.of(), bad);
        // The four SHA-checked files from Phase8EvalTest are present and LF-only.
        for (String rel : new String[]{"phase8/judge.json", "phase8/sessions.json", "phase8m/sessions.json", "phase8n/sessions.json"}) {
            byte[] bytes = Files.readAllBytes(eval.resolve(rel));
            assertTrue(rel, bytes.length > 0);
            for (byte b : bytes) assertNotEquals(rel + " has CR", (byte) 0x0d, b);
        }
    }
}
