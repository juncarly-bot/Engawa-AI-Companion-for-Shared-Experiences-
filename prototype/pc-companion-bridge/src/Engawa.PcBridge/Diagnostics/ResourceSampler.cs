using System.Diagnostics;
using System.Runtime.InteropServices;
using Engawa.PcBridge.Capture;

namespace Engawa.PcBridge.Diagnostics;

public sealed class ResourceSnapshot
{
    public double BridgeCpuAvgPctOneCore { get; init; }
    public double BridgeCpuAvgPctAllCores { get; init; }
    public double BridgeCpuLastPctOneCore { get; init; }
    public double BridgeRamAvgMb { get; init; }
    public double BridgeRamPeakMb { get; init; }
    public double BridgeRamLastMb { get; init; }
    public double BridgePrivateLastMb { get; init; }
    public double SystemRamTotalMb { get; init; }
    public double SystemRamUsedMb { get; init; }
    public double SystemRamUsedPct { get; init; }
    public double SampleSeconds { get; init; }
    public int SampleCount { get; init; }
    public int LogicalProcessors { get; init; }
}

/// <summary>
/// Samples the bridge process CPU/RAM and system memory in a lightweight background loop.
/// CPU is reported both as "% of one logical core" (can exceed 100% on multi-threaded load)
/// and "% of all logical CPUs" (0..100, whole-machine equivalent).
/// </summary>
public sealed class ResourceSampler : IDisposable
{
    private readonly Process _process = Process.GetCurrentProcess();
    private readonly int _logical = Environment.ProcessorCount;
    private readonly object _gate = new();
    private CancellationTokenSource? _cts;
    private Task? _loop;
    private TimeSpan _lastCpu;
    private long _lastTicks;
    private long _lastSampleAtMs;
    private double _sumCpuOneCore;
    private double _sumRamMb;
    private double _peakRamMb;
    private double _lastCpuOneCore;
    private double _lastRamMb;
    private long _sampleSpanMs;
    private int _samples;
    private double _systemTotalMb, _systemUsedMb;

    public void Start()
    {
        if (_cts != null) return;
        _cts = new CancellationTokenSource();
        _process.Refresh();
        _lastCpu = _process.TotalProcessorTime;
        _lastTicks = Stopwatch.GetTimestamp();
        _lastSampleAtMs = Environment.TickCount64;
        _loop = Task.Run(() => LoopAsync(_cts.Token));
    }

    /// <summary>Clears averages and takes a fresh baseline so measurements cover only the following period.</summary>
    public void Reset()
    {
        lock (_gate)
        {
            _process.Refresh();
            _lastCpu = _process.TotalProcessorTime;
            _lastTicks = Stopwatch.GetTimestamp();
            _lastSampleAtMs = Environment.TickCount64;
            _sumCpuOneCore = 0; _sumRamMb = 0; _peakRamMb = 0; _sampleSpanMs = 0; _samples = 0;
            _lastCpuOneCore = 0; _lastRamMb = RamMb(); _lastSampleAtMs = Environment.TickCount64;
            UpdateSystemMemory();
        }
    }

    private async Task LoopAsync(CancellationToken ct)
    {
        try
        {
            while (!ct.IsCancellationRequested)
            {
                await Task.Delay(250, ct).ConfigureAwait(false);
                SampleOnce();
            }
        }
        catch (OperationCanceledException) { }
    }

    private void SampleOnce()
    {
        try
        {
            _process.Refresh();
            TimeSpan cpu = _process.TotalProcessorTime;
            long ticks = Stopwatch.GetTimestamp();
            double wallDeltaMs = (ticks - _lastTicks) * 1000.0 / Stopwatch.Frequency;
            if (wallDeltaMs < 50) return;
            double cpuDeltaMs = (cpu - _lastCpu).TotalMilliseconds;
            double cpuPctOneCore = Math.Clamp(cpuDeltaMs / wallDeltaMs * 100.0, 0.0, 100.0 * _logical);
            double ram = RamMb();
            _lastCpu = cpu;
            _lastTicks = ticks;
            lock (_gate)
            {
                _lastCpuOneCore = cpuPctOneCore;
                _lastRamMb = ram;
                _sumCpuOneCore += cpuPctOneCore;
                _sumRamMb += ram;
                _peakRamMb = Math.Max(_peakRamMb, ram);
                _sampleSpanMs += (long)Math.Round(wallDeltaMs);
                _samples++;
                UpdateSystemMemory();
            }
        }
        catch { }
    }

    private double RamMb()
    {
        try { return Math.Round(_process.WorkingSet64 / 1048576.0, 2); } catch { return 0; }
    }

    private void UpdateSystemMemory()
    {
        try
        {
            var mem = new NativeMethods.MEMORYSTATUSEX { dwLength = (uint)Marshal.SizeOf<NativeMethods.MEMORYSTATUSEX>() };
            if (NativeMethods.GlobalMemoryStatusEx(ref mem))
            {
                _systemTotalMb = mem.ullTotalPhys / 1048576.0;
                _systemUsedMb = (mem.ullTotalPhys - mem.ullAvailPhys) / 1048576.0;
            }
        }
        catch { }
    }

    public ResourceSnapshot Snapshot()
    {
        lock (_gate)
        {
            double avgCpu = _samples > 0 ? _sumCpuOneCore / _samples : _lastCpuOneCore;
            double avgRam = _samples > 0 ? _sumRamMb / _samples : _lastRamMb;
            return new ResourceSnapshot
            {
                BridgeCpuAvgPctOneCore = Math.Round(avgCpu, 3),
                BridgeCpuAvgPctAllCores = Math.Round(avgCpu / _logical, 3),
                BridgeCpuLastPctOneCore = Math.Round(_lastCpuOneCore, 3),
                BridgeRamAvgMb = Math.Round(avgRam, 2),
                BridgeRamPeakMb = Math.Round(_peakRamMb, 2),
                BridgeRamLastMb = Math.Round(_lastRamMb, 2),
                BridgePrivateLastMb = Math.Round(PrivateMb(), 2),
                SystemRamTotalMb = Math.Round(_systemTotalMb, 1),
                SystemRamUsedMb = Math.Round(_systemUsedMb, 1),
                SystemRamUsedPct = _systemTotalMb > 0 ? Math.Round(_systemUsedMb / _systemTotalMb * 100.0, 1) : 0,
                SampleSeconds = Math.Round(_sampleSpanMs / 1000.0, 2),
                SampleCount = _samples,
                LogicalProcessors = _logical,
            };
        }
    }

    private double PrivateMb()
    {
        try { return _process.PrivateMemorySize64 / 1048576.0; } catch { return 0; }
    }

    public void Dispose()
    {
        try { _cts?.Cancel(); } catch { }
        try { _loop?.Wait(500); } catch { }
        _cts?.Dispose();
        _cts = null;
        _process.Dispose();
    }
}
