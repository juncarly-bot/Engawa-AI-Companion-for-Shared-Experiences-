using System.Net;
using System.Security.Cryptography;
using System.Text.Json;
using System.Text.Json.Serialization;
using Engawa.PcBridge.Protocol;
using Engawa.PcBridge.Util;

namespace Engawa.PcBridge.Security;

public sealed class PairedClientRecord
{
    [JsonPropertyName("client_id")] public string ClientId { get; set; } = "";
    [JsonPropertyName("client_name")] public string ClientName { get; set; } = "";
    [JsonPropertyName("token_sha256")] public string TokenSha256 { get; set; } = "";
    [JsonPropertyName("token_dpapi")] public string TokenDpapi { get; set; } = "";
    [JsonPropertyName("created_at_ms")] public long CreatedAtMs { get; set; }
    [JsonPropertyName("last_seen_at_ms")] public long LastSeenAtMs { get; set; }
    [JsonPropertyName("revoked")] public bool Revoked { get; set; }
}

public sealed class PairedClientsFile
{
    [JsonPropertyName("version")] public int Version { get; set; } = 1;
    [JsonPropertyName("note")] public string Note { get; set; } = "Client reconnect secrets are encrypted with Windows DPAPI (CurrentUser) and never logged. Raw pairing secrets are never persisted.";
    [JsonPropertyName("clients")] public List<PairedClientRecord> Clients { get; set; } = new();
}

public sealed class PairingInvite
{
    [JsonPropertyName("v")] public int V { get; set; } = HandshakeCrypto.Version;
    [JsonPropertyName("kind")] public string Kind { get; set; } = "engawa-pc-bridge-invite";
    [JsonPropertyName("host")] public string Host { get; set; } = "";
    [JsonPropertyName("port")] public int Port { get; set; }
    [JsonPropertyName("server_name")] public string ServerName { get; set; } = "Engawa PC";
    [JsonPropertyName("pairing_id")] public string PairingId { get; set; } = "";
    [JsonPropertyName("pairing_secret")] public string PairingSecret { get; set; } = "";
    [JsonPropertyName("expires_at")] public long ExpiresAt { get; set; }
}

/// <summary>
/// One-time pairing invitations and long-term paired-client records.
/// Pairing secrets are 256-bit random values and are single-use / short-lived.
/// A reconnect token is stored encrypted with Windows DPAPI (CurrentUser scope); the raw
/// pairing secret is never persisted. The token is never written to logs or event streams.
/// </summary>
public sealed class PairingManager
{
    private readonly object _gate = new();
    private readonly string _stateDir;
    private readonly string _registryPath;
    private readonly Dictionary<string, PairedClientRecord> _clients = new(StringComparer.Ordinal);
    private PairingInvite? _activeInvite;
    private byte[]? _activeInviteSecret;
    private int _activeInviteFailures;
    private readonly Dictionary<string, List<long>> _failuresByIp = new();
    private readonly Dictionary<string, long> _lockedUntilByIp = new();
    private const int MaxFailuresPerMinute = 5;
    private const int LockoutSeconds = 30;
    private const int MaxFailuresPerInvite = 5;

    public PairingManager(string stateDir)
    {
        _stateDir = stateDir;
        _registryPath = Path.Combine(stateDir, "paired_clients.json");
        Directory.CreateDirectory(stateDir);
        Load();
    }

    public string StateDirectory => _stateDir;
    public string RegistryPath => _registryPath;

    private void Load()
    {
        lock (_gate)
        {
            _clients.Clear();
            if (!File.Exists(_registryPath)) return;
            try
            {
                var file = JsonSerializer.Deserialize<PairedClientsFile>(File.ReadAllText(_registryPath), JsonDefaults.Wire);
                if (file?.Clients == null) return;
                foreach (var c in file.Clients)
                {
                    if (!string.IsNullOrWhiteSpace(c.ClientId)) _clients[c.ClientId] = c;
                }
            }
            catch (Exception)
            {
                // A corrupt registry must not silently grant access. Start empty and keep a copy for inspection.
                try { File.Copy(_registryPath, _registryPath + ".corrupt", overwrite: true); } catch { }
                _clients.Clear();
            }
        }
    }

    private void Save()
    {
        var file = new PairedClientsFile { Clients = _clients.Values.OrderBy(c => c.CreatedAtMs).ToList() };
        string tmp = _registryPath + ".tmp";
        File.WriteAllText(tmp, JsonSerializer.Serialize(file, JsonDefaults.Pretty));
        File.Move(tmp, _registryPath, overwrite: true);
    }

    public PairingInvite CreateInvite(string host, int port, string serverName, int ttlSeconds = 180)
    {
        lock (_gate)
        {
            byte[] secret = HandshakeCrypto.RandomBytes(32);
            var invite = new PairingInvite
            {
                Host = host,
                Port = port,
                ServerName = serverName,
                PairingId = "pair_" + Convert.ToHexString(HandshakeCrypto.RandomBytes(8)).ToLowerInvariant(),
                PairingSecret = B64Url.Encode(secret),
                ExpiresAt = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds() + ttlSeconds * 1000L,
            };
            _activeInvite = invite;
            _activeInviteSecret = secret;
            _activeInviteFailures = 0;
            return invite;
        }
    }

    public PairingInvite? GetActiveInvite()
    {
        lock (_gate)
        {
            if (_activeInvite == null) return null;
            if (DateTimeOffset.UtcNow.ToUnixTimeMilliseconds() >= _activeInvite.ExpiresAt)
            {
                ClearInvite();
                return null;
            }
            return _activeInvite;
        }
    }

    public void CancelInvite()
    {
        lock (_gate) ClearInvite();
    }

    private void ClearInvite()
    {
        _activeInvite = null;
        if (_activeInviteSecret != null) CryptographicOperations.ZeroMemory(_activeInviteSecret);
        _activeInviteSecret = null;
        _activeInviteFailures = 0;
    }

    public bool IsPairingIdActive(string pairingId)
    {
        lock (_gate)
        {
            if (_activeInvite == null || _activeInviteSecret == null) return false;
            if (DateTimeOffset.UtcNow.ToUnixTimeMilliseconds() >= _activeInvite.ExpiresAt) { ClearInvite(); return false; }
            return CryptographicOperations.FixedTimeEquals(
                System.Text.Encoding.UTF8.GetBytes(_activeInvite.PairingId),
                System.Text.Encoding.UTF8.GetBytes(pairingId));
        }
    }

    /// <summary>Returns the active pairing secret bytes (copy) for proof verification, or null if unavailable.</summary>
    public byte[]? GetActivePairingSecretCopy(string pairingId)
    {
        lock (_gate)
        {
            if (_activeInvite == null || _activeInviteSecret == null) return null;
            if (DateTimeOffset.UtcNow.ToUnixTimeMilliseconds() >= _activeInvite.ExpiresAt) { ClearInvite(); return null; }
            if (!string.Equals(_activeInvite.PairingId, pairingId, StringComparison.Ordinal)) return null;
            return (byte[])_activeInviteSecret.Clone();
        }
    }

    public bool RecordPairingFailure(string pairingId)
    {
        lock (_gate)
        {
            if (_activeInvite == null || _activeInvite.PairingId != pairingId) return false;
            _activeInviteFailures++;
            if (_activeInviteFailures >= MaxFailuresPerInvite)
            {
                ClearInvite();
                return true; // invite invalidated
            }
            return false;
        }
    }

    public (string ClientId, byte[] Token) CompletePairing(string pairingId, string clientName)
    {
        lock (_gate)
        {
            if (_activeInvite == null || _activeInvite.PairingId != pairingId || _activeInviteSecret == null)
                throw new InvalidOperationException("pairing invite is not active");
            if (DateTimeOffset.UtcNow.ToUnixTimeMilliseconds() >= _activeInvite.ExpiresAt)
            {
                ClearInvite();
                throw new InvalidOperationException("pairing invite expired");
            }
            byte[] token = HandshakeCrypto.RandomBytes(32);
            string clientId = "cli_" + Convert.ToHexString(HandshakeCrypto.RandomBytes(8)).ToLowerInvariant();
            long now = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds();
            var record = new PairedClientRecord
            {
                ClientId = clientId,
                ClientName = SanitizeClientName(clientName),
                TokenSha256 = B64Url.Sha256Hex(token),
                TokenDpapi = Convert.ToBase64String(ProtectedData.Protect(token, null, DataProtectionScope.CurrentUser)),
                CreatedAtMs = now,
                LastSeenAtMs = now,
                Revoked = false,
            };
            _clients[clientId] = record;
            ClearInvite(); // single use
            Save();
            return (clientId, token);
        }
    }

    public PairedClientRecord? GetActiveClient(string clientId)
    {
        lock (_gate)
        {
            if (_clients.TryGetValue(clientId, out var rec) && !rec.Revoked) return rec;
            return null;
        }
    }

    /// <summary>Returns the reconnect secret for an active client by unprotecting the DPAPI blob, or null.</summary>
    public byte[]? GetReconnectSecret(string clientId)
    {
        lock (_gate)
        {
            if (!_clients.TryGetValue(clientId, out var rec) || rec.Revoked) return null;
            if (string.IsNullOrEmpty(rec.TokenDpapi)) return null;
            try
            {
                byte[] token = ProtectedData.Unprotect(Convert.FromBase64String(rec.TokenDpapi), null, DataProtectionScope.CurrentUser);
                if (!CryptographicOperations.FixedTimeEquals(
                        System.Text.Encoding.ASCII.GetBytes(B64Url.Sha256Hex(token)),
                        System.Text.Encoding.ASCII.GetBytes(rec.TokenSha256)))
                    return null;
                return token;
            }
            catch { return null; }
        }
    }

    public bool VerifyReconnect(string clientId, byte[] token)
    {
        byte[]? stored = GetReconnectSecret(clientId);
        if (stored == null) return false;
        bool ok = CryptographicOperations.FixedTimeEquals(stored, token);
        CryptographicOperations.ZeroMemory(stored);
        return ok;
    }

    public void TouchClient(string clientId)
    {
        lock (_gate)
        {
            if (_clients.TryGetValue(clientId, out var rec))
            {
                rec.LastSeenAtMs = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds();
                Save();
            }
        }
    }

    public int RevokeAll()
    {
        lock (_gate)
        {
            int n = 0;
            foreach (var c in _clients.Values)
            {
                if (!c.Revoked) { c.Revoked = true; n++; }
            }
            Save();
            return n;
        }
    }

    public int ActiveClientCount
    {
        get { lock (_gate) return _clients.Values.Count(c => !c.Revoked); }
    }

    public List<PairedClientRecord> ListClients()
    {
        lock (_gate) return _clients.Values.Select(Clone).ToList();
    }

    private static PairedClientRecord Clone(PairedClientRecord c) => new()
    {
        ClientId = c.ClientId, ClientName = c.ClientName, TokenSha256 = c.TokenSha256, TokenDpapi = c.TokenDpapi,
        CreatedAtMs = c.CreatedAtMs, LastSeenAtMs = c.LastSeenAtMs, Revoked = c.Revoked,
    };

    public static string SanitizeClientName(string? name)
    {
        if (string.IsNullOrWhiteSpace(name)) return "Android client";
        string filtered = new string(name.Where(ch => !char.IsControl(ch)).ToArray()).Trim();
        if (filtered.Length > 48) filtered = filtered[..48];
        return filtered.Length == 0 ? "Android client" : filtered;
    }

    // ---- per-IP rate limiting ----

    public bool IsIpLocked(string ip, out int retryAfterSeconds)
    {
        lock (_gate)
        {
            long now = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds();
            if (_lockedUntilByIp.TryGetValue(ip, out long until) && until > now)
            {
                retryAfterSeconds = (int)Math.Ceiling((until - now) / 1000.0);
                return true;
            }
            if (until != 0 && until <= now) _lockedUntilByIp.Remove(ip);
            retryAfterSeconds = 0;
            return false;
        }
    }

    public void RecordAuthFailure(string ip)
    {
        lock (_gate)
        {
            long now = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds();
            if (!_failuresByIp.TryGetValue(ip, out var list)) { list = new List<long>(); _failuresByIp[ip] = list; }
            list.Add(now);
            list.RemoveAll(t => now - t > 60_000);
            if (list.Count >= MaxFailuresPerMinute)
            {
                _lockedUntilByIp[ip] = now + LockoutSeconds * 1000L;
                list.Clear();
            }
        }
    }

    public void RecordAuthSuccess(string ip)
    {
        lock (_gate)
        {
            _failuresByIp.Remove(ip);
        }
    }
}
