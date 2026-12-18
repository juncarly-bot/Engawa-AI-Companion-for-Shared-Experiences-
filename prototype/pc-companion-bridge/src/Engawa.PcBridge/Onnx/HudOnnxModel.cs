using System.Diagnostics;
using Microsoft.ML.OnnxRuntime;
using Microsoft.ML.OnnxRuntime.Tensors;

namespace Engawa.PcBridge.Onnx;

public sealed class HudPrediction
{
    public double Hp { get; init; }
    public double Mp { get; init; }
    public double Resource { get; init; }
    public double Score { get; init; }
    public double Progress { get; init; }
    public double ItemCount { get; init; }
    public double DangerProb { get; init; }
    public string EventLabel { get; init; } = "none";
    public double EventConfidence { get; init; }
    public double LatencyMs { get; init; }
}

/// <summary>
/// Optional Mode-C structured recognizer using the existing Stage-6 ONNX model
/// weights/s6_game_hud_cnn.onnx (or _int8.onnx). Input: 1x3x96x96 RGB, (x/255-0.5)/0.25.
/// Outputs: reg[6] (already sigmoid: hp/100, mp/100, resource/100, score/9999, progress/100, item/5),
/// danger[1] (sigmoid), event[8] (logits, Stage-6 label order).
/// The model was trained by Stage-6 on self-authored synthetic mini-games only; the bridge
/// therefore marks its outputs as state=uncertain and never claims target-game accuracy.
/// </summary>
public sealed class HudOnnxModel : IDisposable
{
    public static readonly string[] EventLabels = { "none", "damage", "heal", "item_get", "victory", "defeat", "combat_start", "combat_end" };

    private readonly InferenceSession? _session;
    private readonly string _inputName = "image";
    private readonly string _regName = "reg";
    private readonly string _dangerName = "danger";
    private readonly string _eventName = "event";
    private readonly object _gate = new();
    private bool _disposed;

    public string ModelPath { get; }
    public string ModelVersion { get; }
    public long ModelBytes { get; }
    public bool IsAvailable => _session != null;
    public string? LoadError { get; }
    public double LoadMs { get; }

    public HudOnnxModel(string modelPath)
    {
        ModelPath = modelPath;
        var sw = Stopwatch.StartNew();
        try
        {
            if (!File.Exists(modelPath)) throw new FileNotFoundException("ONNX model not found", modelPath);
            var opts = new SessionOptions
            {
                IntraOpNumThreads = Math.Max(1, Math.Min(2, Environment.ProcessorCount / 4)),
                InterOpNumThreads = 1,
                ExecutionMode = ExecutionMode.ORT_SEQUENTIAL,
                GraphOptimizationLevel = GraphOptimizationLevel.ORT_ENABLE_ALL,
            };
            _session = new InferenceSession(modelPath, opts);
            if (!_session.InputMetadata.ContainsKey(_inputName)) _inputName = _session.InputMetadata.Keys.First();
            if (!_session.OutputMetadata.ContainsKey(_regName)) _regName = _session.OutputMetadata.Keys.ElementAtOrDefault(0) ?? "reg";
            if (!_session.OutputMetadata.ContainsKey(_dangerName)) _dangerName = _session.OutputMetadata.Keys.ElementAtOrDefault(1) ?? "danger";
            if (!_session.OutputMetadata.ContainsKey(_eventName)) _eventName = _session.OutputMetadata.Keys.ElementAtOrDefault(2) ?? "event";
            // Compatibility self-check: dynamic-INT8 Stage-6 exports use ConvInteger, which the
            // host ONNX Runtime CPU EP cannot execute. Fail at load with a clear error instead of
            // silently producing zero structured events at runtime.
            try
            {
                var probeTensor = new DenseTensor<float>(new float[3 * 96 * 96], new[] { 1, 3, 96, 96 });
                using var probe = _session.Run(new[] { NamedOnnxValue.CreateFromTensor(_inputName, probeTensor) });
            }
            catch (Exception probeEx)
            {
                _session.Dispose();
                _session = null;
                throw new InvalidOperationException("model is not runnable on this ONNX Runtime CPU EP (use the fp32 export): " + FirstLine(probeEx.Message), probeEx);
            }
            ModelBytes = new FileInfo(modelPath).Length;
            string hash = Convert.ToHexString(System.Security.Cryptography.SHA256.HashData(File.ReadAllBytes(modelPath)))[..12].ToLowerInvariant();
            ModelVersion = $"stage6-game-hud-cnn+{(modelPath.Contains("int8", StringComparison.OrdinalIgnoreCase) ? "int8" : "fp32")}+{hash}";
        }
        catch (Exception ex)
        {
            LoadError = ex.Message;
            ModelVersion = "stage6-game-hud-cnn(unavailable)";
            ModelBytes = 0;
        }
        sw.Stop();
        LoadMs = sw.Elapsed.TotalMilliseconds;
    }

    private static string FirstLine(string text)
    {
        int i = text.IndexOfAny(new[] { '\r', '\n' });
        string s = i >= 0 ? text[..i] : text;
        return s.Length > 240 ? s[..240] : s;
    }

    public static string? FindModelInDirectory(string? directory)
    {
        if (string.IsNullOrWhiteSpace(directory) || !Directory.Exists(directory)) return null;
        string fp32 = Path.Combine(directory, "s6_game_hud_cnn.onnx");
        if (File.Exists(fp32)) return fp32;
        string int8 = Path.Combine(directory, "s6_game_hud_cnn_int8.onnx");
        if (File.Exists(int8)) return int8;
        return null;
    }

    public HudPrediction? Run(float[] nchw96)
    {
        if (_session == null || _disposed) return null;
        var sw = Stopwatch.StartNew();
        try
        {
            lock (_gate)
            {
                var tensor = new DenseTensor<float>(nchw96, new[] { 1, 3, 96, 96 });
                using var results = _session.Run(new[] { NamedOnnxValue.CreateFromTensor(_inputName, tensor) });
                float[] reg = results.First(r => r.Name == _regName).AsEnumerable<float>().ToArray();
                float[] danger = results.First(r => r.Name == _dangerName).AsEnumerable<float>().ToArray();
                float[] logits = results.First(r => r.Name == _eventName).AsEnumerable<float>().ToArray();
                if (reg.Length < 6 || danger.Length < 1 || logits.Length < 1) return null;
                double[] probs = Softmax(logits);
                int best = 0;
                for (int i = 1; i < probs.Length; i++) if (probs[i] > probs[best]) best = i;
                sw.Stop();
                return new HudPrediction
                {
                    Hp = Math.Round(reg[0] * 100.0, 1),
                    Mp = Math.Round(reg[1] * 100.0, 1),
                    Resource = Math.Round(reg[2] * 100.0, 1),
                    Score = Math.Round(reg[3] * 9999.0, 0),
                    Progress = Math.Round(reg[4] * 100.0, 1),
                    ItemCount = Math.Round(reg[5] * 5.0, 2),
                    DangerProb = Math.Round(Math.Clamp((double)danger[0], 0.0, 1.0), 4),
                    EventLabel = EventLabels[Math.Min(best, EventLabels.Length - 1)],
                    EventConfidence = Math.Round(probs[best], 4),
                    LatencyMs = sw.Elapsed.TotalMilliseconds,
                };
            }
        }
        catch (Exception)
        {
            sw.Stop();
            return null;
        }
    }

    public static double[] Softmax(float[] logits)
    {
        double max = logits.Max();
        double sum = 0;
        double[] exps = new double[logits.Length];
        for (int i = 0; i < logits.Length; i++) { exps[i] = Math.Exp(logits[i] - max); sum += exps[i]; }
        for (int i = 0; i < exps.Length; i++) exps[i] /= sum;
        return exps;
    }

    public void Dispose()
    {
        if (_disposed) return;
        _disposed = true;
        _session?.Dispose();
    }
}
