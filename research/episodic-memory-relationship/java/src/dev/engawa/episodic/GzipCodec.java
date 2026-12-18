package dev.engawa.episodic;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

/** gzip helpers and the cold-chunk serialization format (JSON array of MemoryRecord -> UTF-8 -> gzip). */
public final class GzipCodec {
    private GzipCodec() {}

    public static byte[] gzip(byte[] raw) {
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream(Math.max(64, raw.length / 2));
            try (GZIPOutputStream gz = new GZIPOutputStream(out, 1 << 14)) { gz.write(raw); }
            return out.toByteArray();
        } catch (IOException e) { throw new IllegalStateException("gzip failed", e); }
    }

    public static byte[] gunzip(byte[] compressed) {
        try (GZIPInputStream gz = new GZIPInputStream(new ByteArrayInputStream(compressed), 1 << 14)) {
            return gz.readAllBytes();
        } catch (IOException e) { throw new IllegalStateException("gunzip failed", e); }
    }

    public static byte[] encodeChunk(Collection<MemoryRecord> records) {
        List<Object> rows = new ArrayList<>(records.size());
        for (MemoryRecord r : records) rows.add(r.toJson());
        return gzip(Json.stringify(rows).getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    public static Map<Long, MemoryRecord> decodeChunk(byte[] blob) {
        String text = new String(gunzip(blob), java.nio.charset.StandardCharsets.UTF_8);
        Object parsed = Json.parse(text);
        Map<Long, MemoryRecord> out = new LinkedHashMap<>();
        if (parsed instanceof List<?> list) {
            for (Object o : list) {
                MemoryRecord r = MemoryRecord.fromJson(Json.map(o));
                if (r.variants.isEmpty() && r.id > 0) r.variants.add(new MemoryRecord.Variant(r.id, r.text));
                out.put(r.id, r);
            }
        }
        return out;
    }
}
