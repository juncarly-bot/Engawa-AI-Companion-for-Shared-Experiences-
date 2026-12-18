using System.Diagnostics;

namespace Engawa.PcBridge.Networking;

/// <summary>
/// Token-bucket traffic limiter. Capacity and refill rate equal bytesPerMinute, so a burst
/// up to one minute's allowance is possible but the long-run rate cannot exceed the limit.
/// Only content frames (events, media frames) are charged; tiny control frames (ping/ack/
/// capture_state) are exempt so connection health and pause commands still work at zero budget.
/// </summary>
public sealed class ByteBudget
{
    private readonly object _gate = new();
    private readonly double _capacity;
    private readonly double _refillPerMs;
    private readonly Stopwatch _clock = Stopwatch.StartNew();
    private double _tokens;
    private double _lastRefillMs;
    private long _spentBytes;
    private long _droppedEvents;
    private long _droppedMedia;
    private long _chargedFrames;

    public ByteBudget(long bytesPerMinute)
    {
        _capacity = Math.Max(1000, bytesPerMinute);
        _refillPerMs = _capacity / 60_000.0;
        _tokens = _capacity;
        _lastRefillMs = 0;
    }

    public long Capacity => (long)_capacity;

    public bool TryConsume(long bytes, bool isMedia = false)
    {
        if (bytes < 0) bytes = 0;
        lock (_gate)
        {
            Refill();
            if (_tokens >= bytes)
            {
                _tokens -= bytes;
                _spentBytes += bytes;
                _chargedFrames++;
                return true;
            }
            if (isMedia) _droppedMedia++; else _droppedEvents++;
            return false;
        }
    }

    public void NoteDroppedMedia()
    {
        lock (_gate) _droppedMedia++;
    }

    private void Refill()
    {
        double now = _clock.Elapsed.TotalMilliseconds;
        double delta = Math.Max(0, now - _lastRefillMs);
        _tokens = Math.Min(_capacity, _tokens + delta * _refillPerMs);
        _lastRefillMs = now;
    }

    public BudgetSnapshot Snapshot()
    {
        lock (_gate)
        {
            Refill();
            return new BudgetSnapshot
            {
                CapacityBytes = (long)_capacity,
                TokensRemainingBytes = (long)_tokens,
                SpentBytesTotal = _spentBytes,
                DroppedEvents = _droppedEvents,
                DroppedMedia = _droppedMedia,
                ChargedFrames = _chargedFrames,
            };
        }
    }
}

public sealed class BudgetSnapshot
{
    public long CapacityBytes { get; init; }
    public long TokensRemainingBytes { get; init; }
    public long SpentBytesTotal { get; init; }
    public long DroppedEvents { get; init; }
    public long DroppedMedia { get; init; }
    public long ChargedFrames { get; init; }
}
