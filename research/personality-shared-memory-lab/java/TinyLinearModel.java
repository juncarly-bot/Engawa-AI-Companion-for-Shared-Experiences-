import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

/** Pure-Java portable tiny linear model (zero external dependencies). Reads the TSV export
 * produced by Engawa PSM Lab. Used only for parity verification of JSON-exported tiny models. */
public final class TinyLinearModel {
    final String name;
    final double bias;
    final double scale;
    final double[] weights;
    final int[] weightsInt8;
    final String[] features;

    private TinyLinearModel(String name, double bias, double scale, double[] weights, int[] weightsInt8, String[] features) {
        this.name = name; this.bias = bias; this.scale = scale; this.weights = weights;
        this.weightsInt8 = weightsInt8; this.features = features;
    }

    static TinyLinearModel load(Path tsv) throws IOException {
        String name = ""; double bias = 0, scale = 0; double[] w = new double[0]; int[] q = new int[0]; String[] feats = new String[0];
        for (String line : Files.readAllLines(tsv, StandardCharsets.UTF_8)) {
            if (line.isBlank()) continue;
            String[] p = line.split("\t", 2);
            if (p.length < 2) continue;
            switch (p[0]) {
                case "name" -> name = p[1];
                case "bias" -> bias = Double.parseDouble(p[1]);
                case "scale" -> scale = Double.parseDouble(p[1]);
                case "features" -> feats = p[1].split(",");
                case "weights" -> { String[] a = p[1].split(","); w = new double[a.length]; for (int i = 0; i < a.length; i++) w[i] = Double.parseDouble(a[i]); }
                case "weights_int8" -> { String[] a = p[1].split(","); q = new int[a.length]; for (int i = 0; i < a.length; i++) q[i] = Integer.parseInt(a[i]); }
                default -> { }
            }
        }
        return new TinyLinearModel(name, bias, scale, w, q, feats);
    }

    double score(double[] x, boolean quantized) {
        double s = bias;
        if (quantized) {
            for (int i = 0; i < weightsInt8.length && i < x.length; i++) s += x[i] * (weightsInt8[i] * scale);
        } else {
            for (int i = 0; i < weights.length && i < x.length; i++) s += x[i] * weights[i];
        }
        return s;
    }

    public static void main(String[] args) throws Exception {
        if (args.length < 2) { System.err.println("usage: TinyLinearModel MODEL.tsv VECTORS.tsv"); System.exit(2); }
        Path modelPath = Paths.get(args[0]);
        Path vecPath = Paths.get(args[1]);
        TinyLinearModel m = TinyLinearModel.load(modelPath);
        int n = 0, fail = 0; double maxF = 0, maxQ = 0;
        final double TOL = 1e-4;
        for (String line : Files.readAllLines(vecPath, StandardCharsets.UTF_8)) {
            if (line.isBlank()) continue;
            String[] p = line.split("\t");
            if (p.length < 3 || !p[0].equals(m.name)) continue;
            String[] xs = p[1].split(",");
            double[] x = new double[xs.length];
            for (int i = 0; i < xs.length; i++) x[i] = Double.parseDouble(xs[i]);
            double expF = Double.parseDouble(p[2]);
            double expQ = Double.parseDouble(p[3]);
            double sf = m.score(x, false), sq = m.score(x, true);
            maxF = Math.max(maxF, Math.abs(sf - expF));
            maxQ = Math.max(maxQ, Math.abs(sq - expQ));
            n++;
            if (Math.abs(sf - expF) > TOL || Math.abs(sq - expQ) > TOL) fail++;
        }
        System.out.printf(Locale.ROOT, "MODEL=%s vectors=%d fail=%d max_abs_float=%.8f max_abs_int8=%.8f%n", m.name, n, fail, maxF, maxQ);
        if (fail > 0 || n == 0) System.exit(1);
    }
}
