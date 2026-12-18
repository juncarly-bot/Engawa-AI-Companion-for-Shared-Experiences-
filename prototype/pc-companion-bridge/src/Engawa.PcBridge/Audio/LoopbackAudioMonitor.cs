using System.Diagnostics;
using NAudio.Wave;

namespace Engawa.PcBridge.Audio;

public sealed class AudioLevelFrame
{
    public long TimestampMs { get; init; }
    public double RmsDbfs { get; init; }
    public double PeakDbfs { get; init; }
    public bool HadData { get; init; }
    public int SampleRate { get; init; }
    public int Channels { get; init; }
}

/// <summary>
/// Captures Windows playback audio with WASAPI loopback (NAudio) ONLY when the user has
/// explicitly enabled audio observation. Audio buffers stay in memory, are reduced to
/// RMS/peak dBFS every ~200 ms, and are never written to disk or sent over the network.
/// This is level/activity detection, not speech recognition.
/// </summary>
public sealed class LoopbackAudioMonitor : IDisposable
{
    private readonly object _gate = new();
    private WasapiLoopbackCapture? _capture;
    private CancellationTokenSource? _cts;
    private Task? _publisher;
    private readonly Stopwatch _clock = Stopwatch.StartNew();
    private double _sumSquares;
    private double _peak;
    private long _sampleCount;
    private long _lastDataTickMs = -100000;
    private int _sampleRate;
    private int _channels;
    private bool _running;

    public bool IsRunning => _running;
    public string? LastError { get; private set; }
    public string DeviceName { get; private set; } = "(default playback device)";
    public event Action<AudioLevelFrame>? LevelReported;

    public bool Start()
    {
        if (_running) return true;
        try
        {
            _capture = new WasapiLoopbackCapture();
            var fmt = _capture.WaveFormat;
            _sampleRate = fmt.SampleRate;
            _channels = fmt.Channels;
            DeviceName = $"{fmt.SampleRate} Hz / {fmt.Channels} ch / {fmt.BitsPerSample}-bit {fmt.Encoding}";
            _capture.DataAvailable += OnDataAvailable;
            _capture.RecordingStopped += OnRecordingStopped;
            _capture.StartRecording();
            _cts = new CancellationTokenSource();
            _running = true;
            LastError = null;
            _publisher = Task.Run(() => PublishLoopAsync(_cts.Token));
            return true;
        }
        catch (Exception ex)
        {
            LastError = ex.GetType().Name + ": " + ex.Message;
            CleanupCapture();
            _running = false;
            return false;
        }
    }

    public void Stop()
    {
        if (!_running) return;
        _running = false;
        try { _cts?.Cancel(); } catch { }
        try { _capture?.StopRecording(); } catch { }
        try { _publisher?.Wait(500); } catch { }
        CleanupCapture();
    }

    private void CleanupCapture()
    {
        try
        {
            if (_capture != null)
            {
                _capture.DataAvailable -= OnDataAvailable;
                _capture.RecordingStopped -= OnRecordingStopped;
                _capture.Dispose();
            }
        }
        catch { }
        _capture = null;
        _cts?.Dispose();
        _cts = null;
        _publisher = null;
    }

    private void OnRecordingStopped(object? sender, StoppedEventArgs e)
    {
        if (e.Exception != null) LastError = e.Exception.GetType().Name + ": " + e.Exception.Message;
    }

    private void OnDataAvailable(object? sender, WaveInEventArgs e)
    {
        if (e.BytesRecorded <= 0 || sender is not WasapiLoopbackCapture cap) return;
        var fmt = cap.WaveFormat;
        int bytesPerSample = fmt.BitsPerSample / 8;
        if (bytesPerSample <= 0) return;
        bool isFloat = fmt.Encoding == WaveFormatEncoding.IeeeFloat || (fmt.Encoding == WaveFormatEncoding.Extensible && fmt.BitsPerSample == 32);
        double sumSq = 0;
        double peak = 0;
        int count = 0;
        byte[] buf = e.Buffer;
        if (isFloat && bytesPerSample == 4)
        {
            for (int off = 0; off + 4 <= e.BytesRecorded; off += 4)
            {
                float v = BitConverter.ToSingle(buf, off);
                if (float.IsNaN(v) || float.IsInfinity(v)) continue;
                double d = v;
                sumSq += d * d;
                double a = Math.Abs(d);
                if (a > peak) peak = a;
                count++;
            }
        }
        else if (fmt.BitsPerSample == 16)
        {
            for (int off = 0; off + 2 <= e.BytesRecorded; off += 2)
            {
                double d = BitConverter.ToInt16(buf, off) / 32768.0;
                sumSq += d * d;
                double a = Math.Abs(d);
                if (a > peak) peak = a;
                count++;
            }
        }
        else if (fmt.BitsPerSample == 24)
        {
            for (int off = 0; off + 3 <= e.BytesRecorded; off += 3)
            {
                int v = buf[off] | (buf[off + 1] << 8) | ((sbyte)buf[off + 2] << 16);
                double d = v / 8388608.0;
                sumSq += d * d;
                double a = Math.Abs(d);
                if (a > peak) peak = a;
                count++;
            }
        }
        else if (fmt.BitsPerSample == 32)
        {
            for (int off = 0; off + 4 <= e.BytesRecorded; off += 4)
            {
                double d = BitConverter.ToInt32(buf, off) / 2147483648.0;
                sumSq += d * d;
                double a = Math.Abs(d);
                if (a > peak) peak = a;
                count++;
            }
        }
        if (count == 0) return;
        lock (_gate)
        {
            _sumSquares += sumSq;
            _sampleCount += count;
            if (peak > _peak) _peak = peak;
            _lastDataTickMs = _clock.ElapsedMilliseconds;
        }
    }

    private async Task PublishLoopAsync(CancellationToken ct)
    {
        try
        {
            while (!ct.IsCancellationRequested)
            {
                await Task.Delay(200, ct).ConfigureAwait(false);
                PublishLevel();
            }
        }
        catch (OperationCanceledException) { }
    }

    private void PublishLevel()
    {
        double rms, peak;
        bool hadData;
        long samples;
        lock (_gate)
        {
            samples = _sampleCount;
            hadData = samples > 0 || (_clock.ElapsedMilliseconds - _lastDataTickMs) < 800;
            if (samples > 0)
            {
                rms = Math.Sqrt(_sumSquares / samples);
                peak = _peak;
            }
            else { rms = 0; peak = 0; }
            _sumSquares = 0; _peak = 0; _sampleCount = 0;
        }
        double rmsDb = rms <= 1e-9 ? -90.0 : Math.Clamp(20.0 * Math.Log10(rms), -90.0, 0.0);
        double peakDb = peak <= 1e-9 ? -90.0 : Math.Clamp(20.0 * Math.Log10(peak), -90.0, 0.0);
        try
        {
            LevelReported?.Invoke(new AudioLevelFrame
            {
                TimestampMs = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds(),
                RmsDbfs = Math.Round(rmsDb, 2), PeakDbfs = Math.Round(peakDb, 2), HadData = hadData,
                SampleRate = _sampleRate, Channels = _channels,
            });
        }
        catch { /* listener errors must not kill audio capture */ }
    }

    public void Dispose() => Stop();
}
