namespace Engawa.PcBridge.Networking;

public sealed class PendingEvent
{
    public long Seq { get; init; }
    public string EventId { get; init; } = "";
    public byte[] EventJson { get; init; } = Array.Empty<byte>();
    public byte[]? MediaHeaderJson { get; init; }
    public byte[]? MediaBytes { get; init; }
    public long CreatedAtMs { get; init; }
}

public sealed class PublishResult
{
    public bool EventAccepted { get; init; }
    public bool EventSent { get; init; }
    public bool Queued { get; init; }
    public bool EventDroppedBudget { get; init; }
    public bool MediaIncluded { get; init; }
    public bool MediaDroppedBudget { get; init; }
    public long Seq { get; init; }
}

/// <summary>
/// Bounded in-memory buffer of events not yet acknowledged by the phone. It enables
/// at-least-once replay after reconnects (the client deduplicates). Raw media bytes, if any,
/// live only in this bounded memory buffer and are never written to disk by the server.
/// </summary>
public sealed class PendingEventBuffer
{
    private readonly object _gate = new();
    private readonly List<PendingEvent> _items = new();
    private readonly int _capacity;
    private readonly long _ttlMs;
    private long _bytes;

    public PendingEventBuffer(int capacity, long ttlMs)
    {
        _capacity = capacity;
        _ttlMs = ttlMs;
    }

    public int Count { get { lock (_gate) return _items.Count; } }
    public long MaxSeq { get { lock (_gate) return _items.Count == 0 ? 0 : _items[^1].Seq; } }
    public long TotalBytes { get { lock (_gate) return _bytes; } }

    public void Add(PendingEvent item, long nowMs)
    {
        lock (_gate)
        {
            Prune(nowMs);
            _items.Add(item);
            _bytes += SizeOf(item);
            while (_items.Count > _capacity)
            {
                _bytes -= SizeOf(_items[0]);
                _items.RemoveAt(0);
            }
        }
    }

    public int Ack(long lastSeq)
    {
        lock (_gate)
        {
            int removed = 0;
            for (int i = _items.Count - 1; i >= 0; i--)
            {
                if (_items[i].Seq <= lastSeq)
                {
                    _bytes -= SizeOf(_items[i]);
                    _items.RemoveAt(i);
                    removed++;
                }
            }
            if (_bytes < 0) _bytes = 0;
            return removed;
        }
    }

    public List<PendingEvent> GetReplay(long afterSeq, long nowMs)
    {
        lock (_gate)
        {
            Prune(nowMs);
            return _items.Where(i => i.Seq > afterSeq).OrderBy(i => i.Seq).ToList();
        }
    }

    public int Prune(long nowMs)
    {
        lock (_gate)
        {
            int removed = 0;
            for (int i = _items.Count - 1; i >= 0; i--)
            {
                if (nowMs - _items[i].CreatedAtMs > _ttlMs)
                {
                    _bytes -= SizeOf(_items[i]);
                    _items.RemoveAt(i);
                    removed++;
                }
            }
            if (_bytes < 0) _bytes = 0;
            return removed;
        }
    }

    public List<PendingEvent> Snapshot()
    {
        lock (_gate) return _items.ToList();
    }

    private static long SizeOf(PendingEvent e) => e.EventJson.Length + (e.MediaHeaderJson?.Length ?? 0) + (e.MediaBytes?.Length ?? 0) + 64;
}
