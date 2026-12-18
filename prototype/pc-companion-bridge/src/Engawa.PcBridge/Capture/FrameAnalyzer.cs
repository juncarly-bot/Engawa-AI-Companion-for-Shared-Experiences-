using System.Drawing.Drawing2D;
using System.Drawing.Imaging;
using System.Runtime.InteropServices;

namespace Engawa.PcBridge.Capture;

public sealed class FrameDiffResult
{
    public double MeanAbsDiff { get; init; }
    public double ChangedFraction { get; init; }
    public double Score { get; init; }
    public double MeanLuminance { get; init; }
    public bool IsMostlyBlack { get; init; }
}

public sealed class ScaledFrame
{
    public byte[] Gray160x90 { get; init; } = Array.Empty<byte>();
    public int Width { get; init; }
    public int Height { get; init; }
}

public sealed class EncodedImage
{
    public byte[] JpegBytes { get; init; } = Array.Empty<byte>();
    public int Width { get; init; }
    public int Height { get; init; }
    public int Quality { get; init; }
}

/// <summary>Frame resizing, 160x90 luminance diff, HUD tensor creation and opt-in JPEG encoding.</summary>
public static class FrameAnalyzer
{
    public const int DiffWidth = 160;
    public const int DiffHeight = 90;
    public const double BlackLuminanceThreshold = 8.0;
    public const double BlackFrameRatio = 0.97;

    public static Bitmap Resize(Bitmap source, int width, int height)
    {
        var dest = new Bitmap(width, height, PixelFormat.Format32bppArgb);
        using var g = Graphics.FromImage(dest);
        g.InterpolationMode = InterpolationMode.HighQualityBilinear;
        g.PixelOffsetMode = PixelOffsetMode.HighQuality;
        g.CompositingMode = CompositingMode.SourceCopy;
        g.DrawImage(source, new Rectangle(0, 0, width, height), 0, 0, source.Width, source.Height, GraphicsUnit.Pixel);
        return dest;
    }

    public static Bitmap LimitWidth(Bitmap source, int maxWidth)
    {
        if (source.Width <= maxWidth) return source;
        int h = Math.Max(1, (int)Math.Round(source.Height * (maxWidth / (double)source.Width)));
        var scaled = Resize(source, maxWidth, h);
        source.Dispose();
        return scaled;
    }

    public static ScaledFrame ExtractGray160x90(Bitmap source)
    {
        byte[] gray = new byte[DiffWidth * DiffHeight];
        BitmapData data = source.LockBits(new Rectangle(0, 0, source.Width, source.Height), ImageLockMode.ReadOnly, PixelFormat.Format32bppArgb);
        try
        {
            unsafe
            {
                byte* basePtr = (byte*)data.Scan0;
                int stride = data.Stride;
                for (int dy = 0; dy < DiffHeight; dy++)
                {
                    int y0 = dy * source.Height / DiffHeight;
                    int y1 = Math.Max(y0 + 1, (dy + 1) * source.Height / DiffHeight);
                    for (int dx = 0; dx < DiffWidth; dx++)
                    {
                        int x0 = dx * source.Width / DiffWidth;
                        int x1 = Math.Max(x0 + 1, (dx + 1) * source.Width / DiffWidth);
                        // Sample up to 3x3 positions inside the source cell (fast, stable).
                        int accum = 0, count = 0;
                        for (int sy = 0; sy < 3; sy++)
                        {
                            int y = y0 + (y1 - y0 - 1) * sy / 2;
                            byte* row = basePtr + y * stride;
                            for (int sx = 0; sx < 3; sx++)
                            {
                                int x = x0 + (x1 - x0 - 1) * sx / 2;
                                byte* px = row + x * 4;
                                // BGRA -> luma (0.114B + 0.587G + 0.299R), integer approximation.
                                int lum = (29 * px[2] + 150 * px[1] + 77 * px[0]) >> 8;
                                accum += lum;
                                count++;
                            }
                        }
                        gray[dy * DiffWidth + dx] = (byte)(accum / Math.Max(1, count));
                    }
                }
            }
        }
        finally { source.UnlockBits(data); }
        return new ScaledFrame { Gray160x90 = gray, Width = DiffWidth, Height = DiffHeight };
    }

    public static FrameDiffResult ComputeDiff(ScaledFrame current, ScaledFrame? previous, int pixelThreshold = 24)
    {
        int n = current.Gray160x90.Length;
        long luminanceSum = 0;
        for (int i = 0; i < n; i++) luminanceSum += current.Gray160x90[i];
        double meanLum = luminanceSum / (double)Math.Max(1, n);
        int blackPixels = 0;
        for (int i = 0; i < n; i++) if (current.Gray160x90[i] <= BlackLuminanceThreshold) blackPixels++;
        bool mostlyBlack = blackPixels >= n * BlackFrameRatio;
        if (previous == null || previous.Gray160x90.Length != n)
            return new FrameDiffResult { MeanAbsDiff = 0, ChangedFraction = 0, Score = 0, MeanLuminance = meanLum, IsMostlyBlack = mostlyBlack };

        long absSum = 0;
        int changed = 0;
        for (int i = 0; i < n; i++)
        {
            int d = Math.Abs(current.Gray160x90[i] - previous.Gray160x90[i]);
            absSum += d;
            if (d > pixelThreshold) changed++;
        }
        double mad = absSum / (double)n / 255.0;
        double changedFraction = changed / (double)n;
        double score = 0.6 * changedFraction + 0.4 * Math.Min(1.0, mad * 8.0);
        return new FrameDiffResult { MeanAbsDiff = mad, ChangedFraction = changedFraction, Score = score, MeanLuminance = meanLum, IsMostlyBlack = mostlyBlack };
    }

    /// <summary>96x96 RGB NCHW float tensor, RGB/255 then (x-0.5)/0.25 as in Stage-6 s6_game.py.</summary>
    public static float[] ToHudTensor96(Bitmap source)
    {
        const int S = 96;
        float[] tensor = new float[3 * S * S];
        using var small = Resize(source, S, S);
        BitmapData data = small.LockBits(new Rectangle(0, 0, S, S), ImageLockMode.ReadOnly, PixelFormat.Format32bppArgb);
        try
        {
            unsafe
            {
                byte* basePtr = (byte*)data.Scan0;
                for (int y = 0; y < S; y++)
                {
                    byte* row = basePtr + y * data.Stride;
                    for (int x = 0; x < S; x++)
                    {
                        byte* px = row + x * 4;
                        int idx = y * S + x;
                        tensor[0 * S * S + idx] = (float)(px[2] / 255.0 - 0.5) / 0.25f; // R
                        tensor[1 * S * S + idx] = (float)(px[1] / 255.0 - 0.5) / 0.25f; // G
                        tensor[2 * S * S + idx] = (float)(px[0] / 255.0 - 0.5) / 0.25f; // B
                    }
                }
            }
        }
        finally { small.UnlockBits(data); }
        return tensor;
    }

    public static EncodedImage EncodeJpegWithinBudget(Bitmap source, int maxBytes, int initialQuality = 62, int maxWidth = 960)
    {
        using var limited = source.Width > maxWidth ? Resize(source, maxWidth, Math.Max(1, (int)Math.Round(source.Height * (maxWidth / (double)source.Width)))) : null;
        Bitmap bmp = limited ?? source;
        int[] qualities = { initialQuality, 48, 38, 28, 18 };
        int[] scales = { 100, 75, 55 };
        foreach (int scale in scales)
        {
            int w = Math.Max(64, bmp.Width * scale / 100);
            int h = Math.Max(36, bmp.Height * scale / 100);
            using var scaled = (w == bmp.Width && h == bmp.Height) ? null : Resize(bmp, w, h);
            Bitmap target = scaled ?? bmp;
            foreach (int q in qualities)
            {
                byte[] bytes = EncodeJpeg(target, q);
                if (bytes.Length <= maxBytes) return new EncodedImage { JpegBytes = bytes, Width = target.Width, Height = target.Height, Quality = q };
            }
        }
        // Last resort: smallest encoding (caller decides whether to send or drop).
        using var tiny = Resize(bmp, 320, Math.Max(180, 320 * bmp.Height / Math.Max(1, bmp.Width)));
        byte[] last = EncodeJpeg(tiny, 15);
        return new EncodedImage { JpegBytes = last, Width = tiny.Width, Height = tiny.Height, Quality = 15 };
    }

    private static byte[] EncodeJpeg(Bitmap bitmap, long quality)
    {
        ImageCodecInfo? codec = ImageCodecInfo.GetImageEncoders().FirstOrDefault(c => c.FormatID == ImageFormat.Jpeg.Guid);
        using var ms = new MemoryStream();
        if (codec == null) { bitmap.Save(ms, ImageFormat.Jpeg); return ms.ToArray(); }
        using var parameters = new EncoderParameters(1);
        parameters.Param[0] = new EncoderParameter(System.Drawing.Imaging.Encoder.Quality, quality);
        bitmap.Save(ms, codec, parameters);
        return ms.ToArray();
    }

    public static string Sha256Hex(byte[] data) => Convert.ToHexString(System.Security.Cryptography.SHA256.HashData(data)).ToLowerInvariant();
}
