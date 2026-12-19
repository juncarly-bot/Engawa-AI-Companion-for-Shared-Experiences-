package dev.engawa.episodic;

import java.io.ByteArrayOutputStream;
import java.util.Map;

/**
 * Compact binary codecs for the Stage 2 cold tier:
 * <ul>
 *   <li>Chunk posting lists: sorted chunk ids delta-encoded (unsigned LEB128 varint) and weights quantized to uint8
 *       after a per-list float32 max scale.</li>
 *   <li>Chunk centroid vectors: symmetric-ish int8 quantization with a float32 scale (1 byte/dimension) or fp32.</li>
 * </ul>
 * Pure JDK, deterministic.
 */
public final class PostingCodec {
    private PostingCodec() {}

    public static final class ChunkPostingList {
        public int[] chunkIds;
        public float[] weights;
        public ChunkPostingList(int[] ids, float[] ws) { chunkIds = ids; weights = ws; }
    }

    public static byte[] encodeChunkPostings(int[] ids, float[] weights) {
        if (ids == null || ids.length == 0) return new byte[0];
        int n = ids.length;
        float max = 0f;
        for (int i = 0; i < n; i++) if (weights[i] > max) max = weights[i];
        if (max <= 0f) max = 1f;
        ByteArrayOutputStream out = new ByteArrayOutputStream(n * 3 + 8);
        writeVarint(out, n);
        writeFloat(out, max);
        int prev = 0;
        for (int i = 0; i < n; i++) {
            int delta = i == 0 ? ids[0] : ids[i] - prev;
            if (delta < 0) throw new IllegalArgumentException("chunk ids must be sorted ascending");
            writeVarint(out, delta);
            prev = ids[i];
        }
        for (int i = 0; i < n; i++) {
            int q = Math.round(weights[i] / max * 255f);
            if (q < 0) q = 0; else if (q > 255) q = 255;
            out.write(q);
        }
        return out.toByteArray();
    }

    public static ChunkPostingList decodeChunkPostings(byte[] payload) {
        if (payload == null || payload.length == 0) return new ChunkPostingList(new int[0], new float[0]);
        int[] pos = {0};
        int n = readVarint(payload, pos);
        float max = readFloat(payload, pos);
        int[] ids = new int[n];
        int cur = 0;
        for (int i = 0; i < n; i++) {
            int delta = readVarint(payload, pos);
            cur = i == 0 ? delta : cur + delta;
            ids[i] = cur;
        }
        float[] ws = new float[n];
        for (int i = 0; i < n; i++) {
            int q = payload[pos[0]++] & 0xff;
            ws[i] = max * q / 255f;
        }
        return new ChunkPostingList(ids, ws);
    }

    /** Accumulates query-weighted scores for chunk ids decoded from several token lists. */
    public static void accumulate(byte[] payload, double queryWeight, Map<Integer, Double> scores) {
        ChunkPostingList list = decodeChunkPostings(payload);
        for (int i = 0; i < list.chunkIds.length; i++) {
            scores.merge(list.chunkIds[i], queryWeight * list.weights[i], Double::sum);
        }
    }

    public static void writeVarint(ByteArrayOutputStream out, int value) {
        if (value < 0) throw new IllegalArgumentException("varint must be non-negative");
        while ((value & ~0x7F) != 0) {
            out.write((value & 0x7F) | 0x80);
            value >>>= 7;
        }
        out.write(value);
    }

    public static int readVarint(byte[] data, int[] posRef) {
        int result = 0, shift = 0, p = posRef[0];
        while (true) {
            int b = data[p++] & 0xff;
            result |= (b & 0x7F) << shift;
            if ((b & 0x80) == 0) break;
            shift += 7;
            if (shift > 35) throw new IllegalArgumentException("corrupt varint");
        }
        posRef[0] = p;
        return result;
    }

    private static void writeFloat(ByteArrayOutputStream out, float v) {
        int bits = Float.floatToRawIntBits(v);
        out.write(bits >>> 24); out.write((bits >>> 16) & 0xff); out.write((bits >>> 8) & 0xff); out.write(bits & 0xff);
    }

    private static float readFloat(byte[] data, int[] posRef) {
        int p = posRef[0];
        int bits = ((data[p] & 0xff) << 24) | ((data[p + 1] & 0xff) << 16) | ((data[p + 2] & 0xff) << 8) | (data[p + 3] & 0xff);
        posRef[0] = p + 4;
        return Float.intBitsToFloat(bits);
    }

    /** int8 vector: [float scale][dim signed bytes]; value = q * scale. */
    public static byte[] encodeInt8Vector(float[] v) {
        if (v == null || v.length == 0) return new byte[0];
        float max = 0f;
        for (float x : v) max = Math.max(max, Math.abs(x));
        float scale = max <= 0f ? 1f : max / 127f;
        byte[] out = new byte[4 + v.length];
        int bits = Float.floatToRawIntBits(scale);
        out[0] = (byte) (bits >>> 24); out[1] = (byte) (bits >>> 16); out[2] = (byte) (bits >>> 8); out[3] = (byte) bits;
        for (int i = 0; i < v.length; i++) {
            int q = Math.round(v[i] / scale);
            if (q < -127) q = -127; else if (q > 127) q = 127;
            out[4 + i] = (byte) q;
        }
        return out;
    }

    public static float[] decodeInt8Vector(byte[] data) {
        if (data == null || data.length < 4) return new float[0];
        int bits = ((data[0] & 0xff) << 24) | ((data[1] & 0xff) << 16) | ((data[2] & 0xff) << 8) | (data[3] & 0xff);
        float scale = Float.intBitsToFloat(bits);
        float[] v = new float[data.length - 4];
        for (int i = 0; i < v.length; i++) v[i] = data[4 + i] * scale;
        return v;
    }

    /** fp32 vector little/big-endian explicit (4 bytes/dim) for storage comparisons. */
    public static byte[] encodeFp32Vector(float[] v) {
        if (v == null || v.length == 0) return new byte[0];
        byte[] out = new byte[v.length * 4];
        for (int i = 0; i < v.length; i++) {
            int bits = Float.floatToRawIntBits(v[i]);
            out[i * 4] = (byte) (bits >>> 24); out[i * 4 + 1] = (byte) (bits >>> 16);
            out[i * 4 + 2] = (byte) (bits >>> 8); out[i * 4 + 3] = (byte) bits;
        }
        return out;
    }

    public static float[] decodeFp32Vector(byte[] data) {
        if (data == null || data.length < 4) return new float[0];
        int n = data.length / 4;
        float[] v = new float[n];
        for (int i = 0; i < n; i++) {
            int p = i * 4;
            int bits = ((data[p] & 0xff) << 24) | ((data[p + 1] & 0xff) << 16) | ((data[p + 2] & 0xff) << 8) | (data[p + 3] & 0xff);
            v[i] = Float.intBitsToFloat(bits);
        }
        return v;
    }
}
