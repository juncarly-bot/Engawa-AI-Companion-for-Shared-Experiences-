package dev.muse.plus;

import java.io.BufferedReader;
import java.io.File;
import java.io.InputStreamReader;
import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.file.Files;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

public class ModelTransferTest {
    @Rule public TemporaryFolder files = new TemporaryFolder();
    private static final ModelTransfer.Progress QUIET = (bytes, total, speed, verifying) -> {};

    @Test public void resumesTheExistingPrefixAndPublishesOnlyVerifiedBytes() throws Exception {
        byte[] complete = "GGUFfixture payload for resume".getBytes(StandardCharsets.UTF_8);
        File part = files.newFile("resume.part");
        File destination = new File(files.getRoot(), "weights.gguf");
        int offset = 10;
        Files.write(part.toPath(), Arrays.copyOf(complete, offset));
        try (var server = new Fixture(1, (client, requested, index) -> {
            assertEquals("bytes=" + offset + "-", requested);
            send(client, complete, offset, complete.length - offset);
        })) {
            ModelTransfer.transfer(spec(server, complete), part, destination, () -> false, QUIET, true);
            assertArrayEquals(complete, Files.readAllBytes(destination.toPath()));
            assertFalse(part.exists());
        }
    }

    @Test public void retriesAnInterruptedConnectionWithRange() throws Exception {
        byte[] complete = "GGUFsome data from a split response".getBytes(StandardCharsets.UTF_8);
        File part = files.newFile("retry.part");
        File destination = new File(files.getRoot(), "weights.gguf");
        try (var server = new Fixture(2, (client, requested, index) -> {
            if (index == 0) {
                assertNull(requested);
                send(client, complete, 0, 9);
            } else {
                assertEquals("bytes=9-", requested);
                send(client, complete, 9, complete.length - 9);
            }
        })) {
            ModelTransfer.transfer(spec(server, complete), part, destination, () -> false, QUIET, true);
            assertArrayEquals(complete, Files.readAllBytes(destination.toPath()));
        }
    }

    @Test public void rejectsCorruptCompleteFileAndNeverPublishesIt() throws Exception {
        File part = files.newFile("corrupt.part");
        byte[] file = "GGUFcorrupt".getBytes(StandardCharsets.UTF_8);
        Files.write(part.toPath(), file);
        File destination = new File(files.getRoot(), "result.gguf");
        var spec = new ModelCatalog.FileSpec("https://example.invalid/model", file.length, "0".repeat(64));
        assertThrows(ModelTransfer.InvalidFile.class,
                () -> ModelTransfer.transfer(spec, part, destination, () -> false, QUIET, false));
        assertFalse(destination.exists());
        assertFalse(part.exists());
    }

    @Test public void interruptionRetainsPartialWithoutPublishing() throws Exception {
        var paused = new AtomicBoolean();
        byte[] complete = new byte[700_000];
        System.arraycopy("GGUF".getBytes(StandardCharsets.UTF_8), 0, complete, 0, 4);
        try (var server = new Fixture(1, (client, requested, index) -> send(client, complete, 0, complete.length))) {
            File part = files.newFile("paused.part");
            File destination = new File(files.getRoot(), "result.gguf");
            var spec = spec(server, complete);
            assertThrows(InterruptedException.class, () ->
                    ModelTransfer.transfer(spec, part, destination, paused::get, (bytes, total, speed, verifying) -> {
                        if (bytes == total) paused.set(true);
                    }, true));
            assertEquals(complete.length, part.length());
            assertFalse(destination.exists());
            ModelTransfer.transfer(spec, part, destination, () -> false, QUIET, true);
            assertArrayEquals(complete, Files.readAllBytes(destination.toPath()));
        }
    }

    private ModelCatalog.FileSpec spec(Fixture server, byte[] content) throws Exception {
        File reference = files.newFile();
        Files.write(reference.toPath(), content);
        return new ModelCatalog.FileSpec("http://127.0.0.1:" + server.socket.getLocalPort() + "/model",
                content.length, ModelTransfer.digest(reference, () -> false));
    }

    private static void send(Socket client, byte[] content, int offset, int transmitted) throws IOException {
        String range = offset == 0 ? "" : "Content-Range: bytes " + offset + "-" + (content.length - 1)
                + "/" + content.length + "\r\n";
        String reply = "HTTP/1.1 " + (offset == 0 ? "200 OK" : "206 Partial Content") + "\r\n" + range
                + "Content-Length: " + (content.length - offset) + "\r\nConnection: close\r\n\r\n";
        var output = client.getOutputStream();
        output.write(reply.getBytes(StandardCharsets.US_ASCII));
        output.write(content, offset, transmitted);
        output.flush();
    }

    private interface Handler { void request(Socket client, String range, int index) throws Exception; }

    private static final class Fixture implements AutoCloseable {
        final ServerSocket socket;
        final Thread worker;
        final AtomicReference<Throwable> error = new AtomicReference<>();
        Fixture(int requests, Handler handler) throws IOException {
            socket = new ServerSocket(0, 2, InetAddress.getByName("127.0.0.1"));
            socket.setSoTimeout(7000);
            worker = new Thread(() -> {
                try {
                    for (int i = 0; i < requests; i++) try (Socket client = socket.accept()) {
                        client.setSoTimeout(5000);
                        var input = new BufferedReader(new InputStreamReader(client.getInputStream(), StandardCharsets.US_ASCII));
                        String range = null;
                        for (String line; (line = input.readLine()) != null && !line.isEmpty();) {
                            if (line.regionMatches(true, 0, "Range: ", 0, 7)) range = line.substring(7);
                        }
                        handler.request(client, range, i);
                    }
                } catch (Throwable failure) { error.set(failure); }
            });
            worker.start();
        }
        @Override public void close() throws Exception {
            worker.join(8000);
            socket.close();
            if (error.get() != null) throw new AssertionError(error.get());
            assertFalse(worker.isAlive());
        }
    }
}
