using System.Security.Cryptography;
using System.Text;
using Engawa.PcBridge.Util;

namespace Engawa.PcBridge.Events;

/// <summary>
/// Time-bounded deduplication of semantic events on the PC side.
/// A key that was emitted recently is suppressed until its TTL expires, which prevents
/// repeated OCR text / repeated pixel-change buckets from flooding the phone.
/// </summary>
public sealed class DedupCache
{
    private readonly object _gate = new();
    private readonly Dictionary<string, long> _expiryByKey = new(StringComparer.Ordinal);
    private readonly int _capacity;

    public DedupCache(int capacity = 512) => _capacity = capacity;

    /// <summary>Registers key for ttlMs. Returns true if new (emit), false if duplicate (suppress).</summary>
    public bool TryRegister(string semanticKey, long nowMs, long ttlMs)
    {
        lock (_gate)
        {
            Prune(nowMs);
            if (_expiryByKey.TryGetValue(semanticKey, out long expiry) && expiry > nowMs)
                return false;
            if (_expiryByKey.Count >= _capacity)
            {
                string? oldest = _expiryByKey.OrderBy(kv => kv.Value).Select(kv => kv.Key).FirstOrDefault();
                if (oldest != null) _expiryByKey.Remove(oldest);
            }
            _expiryByKey[semanticKey] = nowMs + ttlMs;
            return true;
        }
    }

    private void Prune(long nowMs)
    {
        if (_expiryByKey.Count == 0) return;
        var expired = _expiryByKey.Where(kv => kv.Value <= nowMs).Select(kv => kv.Key).ToList();
        foreach (var key in expired) _expiryByKey.Remove(key);
    }

    /// <summary>Opaque 16-hex-character digest sent to the phone as attributes.dedup_key.</summary>
    public static string Digest(string semanticKey)
        => B64Url.Sha256Hex(Encoding.UTF8.GetBytes(semanticKey))[..16];

    public static string NormalizeOcrText(string? text)
    {
        if (string.IsNullOrEmpty(text)) return "";
        var sb = new StringBuilder(text.Length);
        bool lastSpace = false;
        foreach (char raw in text)
        {
            char c = char.IsWhiteSpace(raw) ? ' ' : raw;
            if (c == ' ') { if (!lastSpace && sb.Length > 0) sb.Append(' '); lastSpace = true; }
            else { sb.Append(char.ToLowerInvariant(c)); lastSpace = false; }
        }
        return sb.ToString().Trim();
    }
}
