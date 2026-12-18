using System.Diagnostics;
using System.Drawing.Imaging;
using System.Runtime.InteropServices.WindowsRuntime;
using Windows.Globalization;
using Windows.Graphics.Imaging;
using Windows.Media.Ocr;
using Windows.Storage.Streams;

namespace Engawa.PcBridge.Ocr;

public sealed class OcrLineResult
{
    public string Text { get; init; } = "";
    public double X { get; init; }
    public double Y { get; init; }
    public double W { get; init; }
    public double H { get; init; }
}

public sealed class OcrResultData
{
    public bool Ok { get; init; }
    public string Text { get; init; } = "";
    public List<OcrLineResult> Lines { get; init; } = new();
    public string Engine { get; init; } = "";
    public string Language { get; init; } = "";
    public double ElapsedMs { get; init; }
    public string? Error { get; init; }
}

/// <summary>
/// Offline OCR using the OCR engine built into Windows 10/11 (Windows.Media.Ocr).
/// No cloud API, no paid service. The engine for the installed Japanese OCR pack is preferred
/// when available; English is used as a fallback.
/// </summary>
public sealed class WindowsOcrService : IDisposable
{
    private readonly OcrEngine? _engine;
    private readonly string _engineLabel;
    public string? InitializationError { get; }
    public bool IsAvailable => _engine != null;
    public string EngineLabel => _engineLabel;

    public WindowsOcrService(string preferredLanguage = "ja")
    {
        try
        {
            var available = OcrEngine.AvailableRecognizerLanguages.ToList();
            OcrEngine? engine = null;
            Language? chosen = null;
            if (preferredLanguage.StartsWith("ja", StringComparison.OrdinalIgnoreCase))
            {
                chosen = available.FirstOrDefault(l => l.LanguageTag.StartsWith("ja", StringComparison.OrdinalIgnoreCase));
                if (chosen != null) engine = OcrEngine.TryCreateFromLanguage(chosen);
            }
            else if (preferredLanguage.StartsWith("en", StringComparison.OrdinalIgnoreCase))
            {
                chosen = available.FirstOrDefault(l => l.LanguageTag.StartsWith("en", StringComparison.OrdinalIgnoreCase));
                if (chosen != null) engine = OcrEngine.TryCreateFromLanguage(chosen);
            }
            if (engine == null)
            {
                engine = OcrEngine.TryCreateFromUserProfileLanguages();
                chosen = engine?.RecognizerLanguage;
            }
            if (engine == null && available.Count > 0)
            {
                chosen = available[0];
                engine = OcrEngine.TryCreateFromLanguage(chosen);
            }
            _engine = engine;
            _engineLabel = engine == null ? "Windows.Media.Ocr(unavailable)" : $"Windows.Media.Ocr({chosen?.LanguageTag ?? "profile"})";
            if (engine == null) InitializationError = "no OCR language pack installed";
        }
        catch (Exception ex)
        {
            _engine = null;
            _engineLabel = "Windows.Media.Ocr(error)";
            InitializationError = ex.Message;
        }
    }

    public static string DescribeAvailableLanguages()
    {
        try { return string.Join(", ", OcrEngine.AvailableRecognizerLanguages.Select(l => l.LanguageTag)); }
        catch (Exception ex) { return "unavailable: " + ex.Message; }
    }

    public async Task<OcrResultData> RecognizeAsync(Bitmap bitmap)
    {
        if (_engine == null) return new OcrResultData { Ok = false, Engine = _engineLabel, Error = InitializationError ?? "OCR unavailable" };
        var sw = Stopwatch.StartNew();
        try
        {
            using var ms = new MemoryStream();
            bitmap.Save(ms, ImageFormat.Png);
            ms.Position = 0;
            using var ras = new InMemoryRandomAccessStream();
            await ras.WriteAsync(ms.ToArray().AsBuffer());
            ras.Seek(0);
            BitmapDecoder decoder = await BitmapDecoder.CreateAsync(ras);
            using SoftwareBitmap software = await decoder.GetSoftwareBitmapAsync(BitmapPixelFormat.Bgra8, BitmapAlphaMode.Premultiplied);
            OcrResult result = await _engine.RecognizeAsync(software);
            var lines = new List<OcrLineResult>();
            foreach (OcrLine line in result.Lines)
            {
                double minX = double.MaxValue, minY = double.MaxValue, maxX = 0, maxY = 0;
                foreach (OcrWord word in line.Words)
                {
                    var r = word.BoundingRect;
                    minX = Math.Min(minX, r.X);
                    minY = Math.Min(minY, r.Y);
                    maxX = Math.Max(maxX, r.X + r.Width);
                    maxY = Math.Max(maxY, r.Y + r.Height);
                }
                if (minX == double.MaxValue) { minX = 0; minY = 0; }
                lines.Add(new OcrLineResult
                {
                    Text = line.Text,
                    X = Math.Round(minX, 1), Y = Math.Round(minY, 1),
                    W = Math.Round(Math.Max(0, maxX - minX), 1), H = Math.Round(Math.Max(0, maxY - minY), 1),
                });
            }
            sw.Stop();
            return new OcrResultData
            {
                Ok = true, Text = result.Text ?? "", Lines = lines, Engine = _engineLabel,
                Language = _engine.RecognizerLanguage.LanguageTag, ElapsedMs = sw.Elapsed.TotalMilliseconds,
            };
        }
        catch (Exception ex)
        {
            sw.Stop();
            return new OcrResultData { Ok = false, Engine = _engineLabel, ElapsedMs = sw.Elapsed.TotalMilliseconds, Error = ex.Message };
        }
    }

    public void Dispose() { /* OcrEngine has no managed Dispose; WinRT object is released by GC. */ }
}
