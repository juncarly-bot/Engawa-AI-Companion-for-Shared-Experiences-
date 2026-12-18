using System.Diagnostics;
using System.Drawing.Drawing2D;
using System.Drawing.Imaging;
using System.Globalization;
using System.Runtime.InteropServices;
using System.Text.Json;
using System.Text.Json.Serialization;
using Microsoft.ML.OnnxRuntime;
using Microsoft.ML.OnnxRuntime.Tensors;

namespace Engawa.Stage6Probe;

/// <summary>
/// On-host probe of existing Stage-6 ONNX artifacts (read-only). Does not modify or
/// redistribute the weights. HUD CNN is run on 12 self-authored synthetic fixtures;
/// audio/ReID models are timed on zero tensors only (no accuracy claim).
/// </summary>
internal static class Program
{
    private static readonly string[] EventLabels = { "none", "damage", "heal", "item_get", "victory", "defeat", "combat_start", "combat_end" };

    private sealed record ModelSpec(string Role, string File, bool EvaluateHudFixtures, int TimedRuns);

    private static int Main(string[] args)
    {
        string weights = "", fixtures = "", outPath = "";
        for (int i = 0; i < args.Length; i++)
        {
            if (args[i] == "--weights" && i + 1 < args.Length) weights = args[++i];
            else if (args[i] == "--fixtures" && i + 1 < args.Length) fixtures = args[++i];
            else if (args[i] == "--out" && i + 1 < args.Length) outPath = args[++i];
        }
        if (weights.Length == 0 || fixtures.Length == 0 || outPath.Length == 0)
        {
            Console.Error.WriteLine("usage: Engawa.Stage6Probe --weights <stage6/weights> --fixtures <dir> --out <json>");
            return 2;
        }

        var manifest = JsonSerializer.Deserialize<FixtureManifest>(File.ReadAllText(Path.Combine(fixtures, "manifest.json")),
            new JsonSerializerOptions { PropertyNameCaseInsensitive = true }) ?? new FixtureManifest();

        var specs = new[]
        {
            new ModelSpec("game_hud_cnn_fp32", "s6_game_hud_cnn.onnx", true, 100),
            new ModelSpec("game_hud_cnn_int8_dynamic", "s6_game_hud_cnn_int8.onnx", true, 100),
            new ModelSpec("audio_crnn_v2_fp32", "s6_audio_crnn_v2.onnx", false, 30),
            new ModelSpec("audio_crnn_v2_int8_dynamic", "s6_audio_crnn_v2_int8.onnx", false, 30),
            new ModelSpec("audio_student_distilled_fp32", "s6_audio_student_distilled.onnx", false, 50),
            new ModelSpec("audio_student_distilled_int8_dynamic", "s6_audio_student_distilled_int8.onnx", false, 50),
            new ModelSpec("reid_mobilenetv3_ce_fp32", "s6_reid_mobilenetv3_ce.onnx", false, 15),
            new ModelSpec("reid_mobilenetv3_ce_int8_dynamic", "s6_reid_mobilenetv3_ce_int8.onnx", false, 15),
        };

        var results = new List<Dictionary<string, object?>>();
        foreach (var spec in specs)
        {
            string path = Path.Combine(weights, spec.File);
            var entry = new Dictionary<string, object?>
            {
                ["role"] = spec.Role, ["file"] = spec.File, ["exists"] = File.Exists(path),
            };
            if (!File.Exists(path)) { results.Add(entry); continue; }
            try
            {
                entry["file_bytes"] = new FileInfo(path).Length;
                entry["file_sha256"] = Sha256File(path);
                ProbeModel(path, spec, fixtures, manifest, entry);
            }
            catch (Exception ex)
            {
                entry["error"] = ex.GetType().Name + ": " + ex.Message;
            }
            results.Add(entry);
        }

        var report = new Dictionary<string, object?>
        {
            ["note"] = "Host ONNX Runtime probe of existing Stage-6 research artifacts. HUD accuracy uses 12 self-authored synthetic fixtures from the SAME renderer grammar as training: sanity/parity check only, NOT real-game accuracy or generalization. Audio/ReID entries are zero-tensor latency measurements, not accuracy evaluations.",
            ["generated_at"] = DateTimeOffset.UtcNow.ToString("O", CultureInfo.InvariantCulture),
            ["host"] = new Dictionary<string, object?>
            {
                ["os"] = RuntimeInformation.OSDescription, ["architecture"] = RuntimeInformation.OSArchitecture.ToString(),
                ["logical_processors"] = Environment.ProcessorCount, ["dotnet"] = RuntimeInformation.FrameworkDescription,
                ["onnxruntime_assembly"] = typeof(InferenceSession).Assembly.GetName().Version?.ToString(),
                ["process_architecture"] = RuntimeInformation.ProcessArchitecture.ToString(),
            },
            ["hud_fixtures"] = new Dictionary<string, object?>
            {
                ["directory"] = fixtures, ["count"] = manifest.Samples.Count,
                ["provenance"] = manifest.Note,
                ["warning"] = "Fixtures use the Stage-6 training renderer grammar; metrics below are not an independent test set.",
            },
            ["models"] = results,
            ["observed_limitations"] = new[]
            {
                "All dynamic-INT8 ONNX exports available in Stage-6 weights use ConvInteger, which ONNX Runtime 1.23.2 CPU EP on this Windows host does not implement. Only the fp32 exports executed here.",
                "s6_audio_student_distilled.onnx references external tensor data (s6_audio_student_distilled.onnx.data) that is absent from the Stage-6 weights folder, so it cannot be loaded as-is.",
                "Audio CRNN and ReID entries were timed on zero tensors only; no audio log-mel front end or accuracy evaluation was performed.",
                "HUD metrics use 12 fixtures generated from the same synthetic renderer grammar as training and processed with GDI+ resampling; they are a sanity check, not a generalization result.",
            },
            ["mobile_suitability_notes"] = new Dictionary<string, object?>
            {
                ["s6_game_hud_cnn"] = "Used by Mode C (PC-side structured events, state=uncertain). 0.33 MB fp32 / 0.096 MB int8.",
                ["s6_audio_crnn_v2"] = "Not integrated: needs 16 kHz log-mel front end; Stage-6 reports low precision (.186) and non-commercial ESC-50 license. Zero-tensor latency measured only.",
                ["s6_audio_student_distilled"] = "Not integrated: research audio event model, ESC-50 non-commercial license; zero-tensor latency measured only.",
                ["s6_reid_mobilenetv3"] = "Not integrated: bridge performs no person detection/tracking; MOT17 non-commercial license. Zero-tensor latency measured only.",
                ["clap_heads_and_speech_unet"] = "No standalone ONNX exported for the bridge; excluded (see docs/MODEL_COMPARISON.md).",
            },
        };
        Directory.CreateDirectory(Path.GetDirectoryName(Path.GetFullPath(outPath))!);
        File.WriteAllText(outPath, JsonSerializer.Serialize(report, new JsonSerializerOptions { WriteIndented = true, Encoder = System.Text.Encodings.Web.JavaScriptEncoder.UnsafeRelaxedJsonEscaping }));
        Console.WriteLine($"wrote {outPath}");
        return 0;
    }

    private static void ProbeModel(string path, ModelSpec spec, string fixturesDir, FixtureManifest manifest, Dictionary<string, object?> entry)
    {
        var swLoad = Stopwatch.StartNew();
        using var session = new InferenceSession(path, new SessionOptions { IntraOpNumThreads = 1, InterOpNumThreads = 1, ExecutionMode = ExecutionMode.ORT_SEQUENTIAL });
        swLoad.Stop();
        entry["load_ms"] = Math.Round(swLoad.Elapsed.TotalMilliseconds, 3);
        string inputName = session.InputMetadata.Keys.First();
        int[] dims = session.InputMetadata[inputName].Dimensions.Select(d => d <= 0 ? 1 : d).ToArray();
        entry["input_name"] = inputName;
        entry["input_shape"] = dims;
        entry["outputs"] = session.OutputMetadata.Select(kv => new Dictionary<string, object?> { ["name"] = kv.Key, ["shape"] = kv.Value.Dimensions }).ToList();

        float[] input = new float[dims.Aggregate(1, (a, b) => a * b)];
        if (spec.Role == "game_hud_cnn_fp32" || spec.Role == "game_hud_cnn_int8_dynamic")
        {
            // Latency on a real fixture image (first fixture), not random noise.
            var first = manifest.Samples[0];
            using var bmp = new Bitmap(Path.Combine(fixturesDir, first.File));
            input = ToHudTensor(bmp, dims);
        }
        // Warm-up
        for (int i = 0; i < 3; i++) RunOnce(session, inputName, dims, input);
        var sw = new Stopwatch();
        var samples = new List<double>();
        for (int i = 0; i < spec.TimedRuns; i++)
        {
            sw.Restart();
            RunOnce(session, inputName, dims, input);
            sw.Stop();
            samples.Add(sw.Elapsed.TotalMilliseconds);
        }
        entry["latency_ms"] = LatencySummary(samples);

        if (spec.EvaluateHudFixtures)
        {
            entry["hud_fixture_metrics"] = EvaluateHud(session, inputName, dims, fixturesDir, manifest);
        }
        else
        {
            entry["evaluation"] = "zero-tensor latency only; accuracy not evaluated";
        }
    }

    private static Dictionary<string, object?>? RunOnce(InferenceSession session, string inputName, int[] dims, float[] data)
    {
        var tensor = new DenseTensor<float>(data, dims);
        using var results = session.Run(new[] { NamedOnnxValue.CreateFromTensor(inputName, tensor) });
        var dict = new Dictionary<string, object?>();
        foreach (var r in results) dict[r.Name] = r.AsEnumerable<float>().ToArray();
        return dict;
    }

    private static Dictionary<string, object?> EvaluateHud(InferenceSession session, string inputName, int[] dims, string fixturesDir, FixtureManifest manifest)
    {
        double errHp = 0, errMp = 0, errRes = 0, errScore = 0, errProgress = 0, errItem = 0;
        int dangerCorrect = 0, eventCorrect = 0, n = 0;
        var predictions = new List<Dictionary<string, object?>>();
        foreach (var sample in manifest.Samples)
        {
            using var bmp = new Bitmap(Path.Combine(fixturesDir, sample.File));
            float[] input = ToHudTensor(bmp, dims);
            var outs = RunOnce(session, inputName, dims, input)!;
            float[] reg = (float[])outs["reg"]!;
            float[] danger = (float[])outs["danger"]!;
            float[] logits = (float[])outs["event"]!;
            double[] probs = Softmax(logits);
            int best = 0;
            for (int i = 1; i < probs.Length; i++) if (probs[i] > probs[best]) best = i;
            string predEvent = EventLabels[Math.Clamp(best, 0, EventLabels.Length - 1)];
            double hp = reg[0] * 100, mp = reg[1] * 100, res = reg[2] * 100, score = reg[3] * 9999, progress = reg[4] * 100, item = reg[5] * 5;
            var gt = sample.Label;
            errHp += Math.Abs(hp - gt.Hp); errMp += Math.Abs(mp - gt.Mp); errRes += Math.Abs(res - gt.Resource);
            errScore += Math.Abs(score - gt.Score); errProgress += Math.Abs(progress - gt.Progress); errItem += Math.Abs(item - gt.ItemCount);
            if ((danger[0] >= 0.5f ? 1 : 0) == gt.Danger) dangerCorrect++;
            if (predEvent == gt.Event) eventCorrect++;
            n++;
            predictions.Add(new Dictionary<string, object?>
            {
                ["file"] = sample.File, ["style"] = sample.Style,
                ["gt"] = new Dictionary<string, object?> { ["hp"] = gt.Hp, ["mp"] = gt.Mp, ["resource"] = gt.Resource, ["score"] = gt.Score, ["progress"] = gt.Progress, ["item_count"] = gt.ItemCount, ["danger"] = gt.Danger, ["event"] = gt.Event },
                ["pred"] = new Dictionary<string, object?> { ["hp"] = Math.Round(hp, 1), ["mp"] = Math.Round(mp, 1), ["resource"] = Math.Round(res, 1), ["score"] = Math.Round(score, 0), ["progress"] = Math.Round(progress, 1), ["item_count"] = Math.Round(item, 2), ["danger_prob"] = Math.Round(danger[0], 4), ["event"] = predEvent, ["event_prob"] = Math.Round(probs[best], 4) },
            });
        }
        n = Math.Max(1, n);
        return new Dictionary<string, object?>
        {
            ["fixture_count"] = n,
            ["mae_hp"] = Math.Round(errHp / n, 3), ["mae_mp"] = Math.Round(errMp / n, 3), ["mae_resource"] = Math.Round(errRes / n, 3),
            ["mae_score"] = Math.Round(errScore / n, 2), ["mae_progress"] = Math.Round(errProgress / n, 3), ["mae_item_count"] = Math.Round(errItem / n, 3),
            ["danger_accuracy"] = Math.Round(dangerCorrect / (double)n, 4),
            ["event_top1_accuracy"] = Math.Round(eventCorrect / (double)n, 4),
            ["note"] = "Same synthetic renderer grammar as training (sanity check, not generalization).",
            ["predictions"] = predictions,
        };
    }

    private static float[] ToHudTensor(Bitmap source, int[] dims)
    {
        const int S = 96;
        using var small = new Bitmap(S, S, PixelFormat.Format32bppArgb);
        using (var g = Graphics.FromImage(small))
        {
            g.InterpolationMode = InterpolationMode.HighQualityBicubic;
            g.PixelOffsetMode = PixelOffsetMode.HighQuality;
            g.DrawImage(source, new Rectangle(0, 0, S, S), 0, 0, source.Width, source.Height, GraphicsUnit.Pixel);
        }
        byte[] bytes = new byte[S * S * 4];
        var data = small.LockBits(new Rectangle(0, 0, S, S), ImageLockMode.ReadOnly, PixelFormat.Format32bppArgb);
        try
        {
            for (int y = 0; y < S; y++) Marshal.Copy(data.Scan0 + y * data.Stride, bytes, y * S * 4, S * 4);
        }
        finally { small.UnlockBits(data); }
        float[] t = new float[3 * S * S];
        for (int y = 0; y < S; y++)
            for (int x = 0; x < S; x++)
            {
                int p = (y * S + x) * 4;
                int idx = y * S + x;
                t[idx] = (float)(bytes[p + 2] / 127.5 - 2.0);
                t[S * S + idx] = (float)(bytes[p + 1] / 127.5 - 2.0);
                t[2 * S * S + idx] = (float)(bytes[p] / 127.5 - 2.0);
            }
        return t;
    }

    private static double[] Softmax(float[] logits)
    {
        double max = logits.Max(), sum = 0;
        double[] e = new double[logits.Length];
        for (int i = 0; i < e.Length; i++) { e[i] = Math.Exp(logits[i] - max); sum += e[i]; }
        for (int i = 0; i < e.Length; i++) e[i] /= sum;
        return e;
    }

    private static Dictionary<string, object?> LatencySummary(List<double> samples)
    {
        var sorted = samples.OrderBy(v => v).ToArray();
        double P(double p) => sorted.Length == 0 ? 0 : sorted[Math.Clamp((int)Math.Ceiling(p * sorted.Length) - 1, 0, sorted.Length - 1)];
        return new Dictionary<string, object?>
        {
            ["runs"] = sorted.Length, ["avg"] = Math.Round(sorted.Average(), 3), ["p50"] = Math.Round(P(0.50), 3),
            ["p95"] = Math.Round(P(0.95), 3), ["min"] = Math.Round(sorted[0], 3), ["max"] = Math.Round(sorted[^1], 3),
        };
    }

    private static string Sha256File(string path)
    {
        using var sha = System.Security.Cryptography.SHA256.Create();
        using var fs = File.OpenRead(path);
        return Convert.ToHexString(sha.ComputeHash(fs)).ToLowerInvariant();
    }

    private sealed class FixtureManifest
    {
        public string Note { get; set; } = "";
        public List<FixtureSample> Samples { get; set; } = new();
    }

    private sealed class FixtureSample
    {
        public string File { get; set; } = "";
        public string Style { get; set; } = "";
        public FixtureLabel Label { get; set; } = new();
    }

    private sealed class FixtureLabel
    {
        public double Hp { get; set; }
        public double Mp { get; set; }
        public double Resource { get; set; }
        public double Score { get; set; }
        public double Progress { get; set; }
        [JsonPropertyName("item_count")] public int ItemCount { get; set; }
        public int Danger { get; set; }
        public string Event { get; set; } = "none";
    }
}
