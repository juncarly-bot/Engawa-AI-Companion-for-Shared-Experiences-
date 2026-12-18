using System.Net;
using System.Net.Sockets;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using Engawa.PcBridge.Events;
using Engawa.PcBridge.Networking;
using Engawa.PcBridge.Security;
using Engawa.PcBridge.Util;

namespace Engawa.PcBridge.Protocol;

public sealed class BinaryAttachment
{
    public Dictionary<string, object?> Header { get; init; } = new();
    public byte[] Bytes { get; init; } = Array.Empty<byte>();
}

public sealed class ServerStats
{
    public long OutboundRawBytes { get; init; }
    public long OutboundPayloadBytes { get; init; }
    public long InboundRawBytes { get; init; }
    public long InboundPayloadBytes { get; init; }
    public long EventsSent { get; init; }
    public long EventsReplayed { get; init; }
    public double? LastRttMs { get; init; }
    public double? LastClockOffsetMs { get; init; }
    public double ConnectedSeconds { get; init; }
    public int PendingEvents { get; init; }
    public long BudgetSpentBytes { get; init; }
    public long BudgetDroppedEvents { get; init; }
    public long BudgetDroppedMedia { get; init; }
    public long MediaFramesSent { get; init; }
    public string? ActiveClientName { get; init; }
    public string? ActiveClientId { get; init; }
}

/// <summary>
/// Local-network server implementing Engawa PC Bridge protocol v1:
/// authenticated pairing / reconnect, encrypted frames, clock sync, event delivery with
/// bounded at-least-once replay, traffic budget, pause controls and heartbeats.
/// </summary>
public sealed class BridgeServer : IAsyncDisposable
{
    private readonly AppConfig _cfg;
    private readonly PairingManager _pairing;
    private readonly ByteBudget _budget;
    private readonly PendingEventBuffer _pending;
    private readonly SemaphoreSlim _eventGate = new(1, 1);
    private readonly SemaphoreSlim _handshakeGate = new(8, 8);
    private readonly object _peerGate = new();
    private TcpListener? _listener;
    private CancellationTokenSource? _cts;
    private Task? _acceptLoop;
    private PeerConnection? _activePeer;
    private long _lastSeq;
    private long _eventsSent;
    private long _eventsReplayed;
    private long _mediaFramesSent;
    private long _closedRawSent;
    private long _closedRawReceived;
    private long _closedPayloadSent;
    private long _closedPayloadReceived;
    private long _closedConnectedMs;
    private long _lastPeerDisconnectedAtMs;

    public BridgeServer(AppConfig config, string stateDir, PairingManager? pairing = null)
    {
        _cfg = config.Clone();
        _cfg.Normalize();
        _pairing = pairing ?? new PairingManager(stateDir);
        _budget = new ByteBudget(_cfg.MaxBytesPerMinute);
        _pending = new PendingEventBuffer(_cfg.PendingEventCapacity, _cfg.PendingEventTtlMs);
    }

    public PairingManager Pairing => _pairing;
    public ByteBudget Budget => _budget;
    public IPAddress? BoundAddress { get; private set; }
    public int ActualPort { get; private set; }
    public bool IsListening => _listener != null;
    public AppConfig Settings => _cfg;

    public PeerConnection? ActivePeer { get { lock (_peerGate) return _activePeer; } }
    public bool IsPeerConnected => ActivePeer != null;

    public event Action<PeerConnection>? PeerConnected;
    public event Action<string>? PeerDisconnected;
    public event Action<double, double>? LatencyUpdated;
    public event Action<string>? ControlActionReceived;
    public event Action<string>? Log;

    private void EmitLog(string message) { try { Log?.Invoke(message); } catch { } }
    private static long NowMs() => DateTimeOffset.UtcNow.ToUnixTimeMilliseconds();

    public void Start(IPAddress address, int port)
    {
        if (_listener != null) throw new InvalidOperationException("server already listening");
        AddressPolicy.EnsureBindable(address);
        var listener = new TcpListener(address, port);
        listener.Start(16);
        _listener = listener;
        BoundAddress = address;
        ActualPort = ((IPEndPoint)listener.LocalEndpoint).Port;
        _cts = new CancellationTokenSource();
        var ct = _cts.Token;
        _acceptLoop = Task.Run(() => AcceptLoopAsync(listener, ct));
        EmitLog($"listening on {address}:{ActualPort}");
    }

    public async Task StopAsync()
    {
        var listener = _listener;
        _listener = null;
        try { _cts?.Cancel(); } catch { }
        try { listener?.Stop(); } catch { }
        PeerConnection? peer;
        lock (_peerGate) peer = _activePeer;
        peer?.Close();
        if (_acceptLoop != null)
        {
            try { await Task.WhenAny(_acceptLoop, Task.Delay(1500)).ConfigureAwait(false); } catch { }
        }
        _acceptLoop = null;
        _cts?.Dispose();
        _cts = null;
        BoundAddress = null;
    }

    public PairingInvite CreateInvite(int ttlSeconds = 180)
    {
        if (_listener == null || BoundAddress == null) throw new InvalidOperationException("listener is not started");
        return _pairing.CreateInvite(BoundAddress.ToString(), ActualPort, _cfg.ServerName, ttlSeconds);
    }

    private async Task AcceptLoopAsync(TcpListener listener, CancellationToken ct)
    {
        while (!ct.IsCancellationRequested)
        {
            TcpClient client;
            try
            {
                client = await listener.AcceptTcpClientAsync(ct).ConfigureAwait(false);
            }
            catch (OperationCanceledException) { break; }
            catch (ObjectDisposedException) { break; }
            catch (SocketException) { if (ct.IsCancellationRequested) break; continue; }
            try
            {
                IPAddress remote = ((IPEndPoint)client.Client.RemoteEndPoint!).Address;
                if (!AddressPolicy.IsAllowedAddress(remote))
                {
                    EmitLog($"rejected connection from non-local address {remote}");
                    client.Close();
                    continue;
                }
                if (!_handshakeGate.Wait(0))
                {
                    EmitLog("rejected connection: too many concurrent handshakes");
                    client.Close();
                    continue;
                }
                _ = Task.Run(async () =>
                {
                    try { await HandleClientAsync(client, ct).ConfigureAwait(false); }
                    finally { _handshakeGate.Release(); }
                });
            }
            catch (Exception ex)
            {
                EmitLog("accept error: " + ex.GetType().Name);
                try { client.Close(); } catch { }
            }
        }
    }

    private async Task HandleClientAsync(TcpClient tcp, CancellationToken serverCt)
    {
        PeerConnection? peer = null;
        string closeReason = "disconnected";
        try
        {
            tcp.NoDelay = true;
            tcp.Client.SetSocketOption(SocketOptionLevel.Socket, SocketOptionName.KeepAlive, true);
            string remoteIp = ((IPEndPoint)tcp.Client.RemoteEndPoint!).Address.ToString();
            var stream = tcp.GetStream();
            var transport = new SecureTransport(stream);
            using var handshakeCts = CancellationTokenSource.CreateLinkedTokenSource(serverCt);
            handshakeCts.CancelAfter(TimeSpan.FromSeconds(10));
            var hsCt = handshakeCts.Token;

            if (_pairing.IsIpLocked(remoteIp, out int retry))
            {
                await TrySendClearErrorAsync(transport, "rate_limited", $"retry after {retry}s", hsCt).ConfigureAwait(false);
                return;
            }

            // ---------- hello (clear) ----------
            using JsonDocument? helloDoc = await transport.ReadClearJsonAsync(hsCt).ConfigureAwait(false);
            if (helloDoc == null) return;
            JsonElement hello = helloDoc.RootElement;
            if (hello.ValueKind != JsonValueKind.Object) { await TrySendClearErrorAsync(transport, "invalid_hello", "object expected", hsCt).ConfigureAwait(false); return; }
            string? type = Js.Str(hello, "type");
            if (type != "hello") { await TrySendClearErrorAsync(transport, "invalid_hello", "expected hello", hsCt).ConfigureAwait(false); return; }
            if (!Js.TryInt(hello, "v", out int ver) || ver != HandshakeCrypto.Version) { await TrySendClearErrorAsync(transport, "unsupported_version", "v must be 1", hsCt).ConfigureAwait(false); return; }
            string mode = Js.Str(hello, "mode") ?? "";
            if (mode != "pair" && mode != "reconnect") { await TrySendClearErrorAsync(transport, "invalid_hello", "mode must be pair or reconnect", hsCt).ConfigureAwait(false); return; }
            string clientNonceB64 = Js.Str(hello, "client_nonce") ?? "";
            string clientEphB64 = Js.Str(hello, "client_eph") ?? "";
            string rawClientName = Js.Str(hello, "client_name") ?? "";
            byte[] clientNonce;
            try
            {
                clientNonce = B64Url.Decode(clientNonceB64);
                if (clientNonce.Length != 16) throw new FormatException();
                byte[] ephTmp = B64Url.Decode(clientEphB64);
                if (ephTmp.Length < 80 || ephTmp.Length > 512) throw new FormatException();
                if (clientNonceB64.Length > 64 || clientEphB64.Length > 1024) throw new FormatException();
            }
            catch { await TrySendClearErrorAsync(transport, "invalid_hello", "bad nonce or key encoding", hsCt).ConfigureAwait(false); return; }

            string referenceId;
            byte[] secret;
            PairedClientRecord? existingRecord = null;
            if (mode == "pair")
            {
                string pairingId = Js.Str(hello, "pairing_id") ?? "";
                if (pairingId.Length is < 8 or > 80) { await TrySendClearErrorAsync(transport, "invalid_hello", "pairing_id required", hsCt).ConfigureAwait(false); return; }
                byte[]? s = _pairing.GetActivePairingSecretCopy(pairingId);
                if (s == null) { await TrySendClearErrorAsync(transport, "pairing_unavailable", "invite missing, expired or already used", hsCt).ConfigureAwait(false); return; }
                secret = s;
                referenceId = pairingId;
            }
            else
            {
                string helloClientId = Js.Str(hello, "client_id") ?? "";
                if (helloClientId.Length is < 8 or > 80) { await TrySendClearErrorAsync(transport, "invalid_hello", "client_id required", hsCt).ConfigureAwait(false); return; }
                referenceId = helloClientId;
                existingRecord = _pairing.GetActiveClient(helloClientId);
                byte[]? s = existingRecord != null ? _pairing.GetReconnectSecret(helloClientId) : null;
                // Unknown/revoked client: continue with a dummy secret so failure is only revealed in auth_result.
                secret = s ?? HandshakeCrypto.RandomBytes(32);
            }

            // ---------- challenge (clear) ----------
            using var serverKey = new HandshakeCrypto.EphemeralKey();
            byte[] serverNonce = HandshakeCrypto.RandomBytes(16);
            string serverNonceB64 = B64Url.Encode(serverNonce);
            string connectionId = Convert.ToHexString(HandshakeCrypto.RandomBytes(8)).ToLowerInvariant();
            byte[] shared;
            try { shared = serverKey.DeriveSharedSecret(clientEphB64); }
            catch
            {
                CryptographicOperations.ZeroMemory(secret);
                await TrySendClearErrorAsync(transport, "invalid_hello", "invalid client key", hsCt).ConfigureAwait(false);
                return;
            }
            string transcript = HandshakeCrypto.BuildTranscriptString(HandshakeCrypto.Version, mode, referenceId, clientNonceB64, clientEphB64, serverNonceB64, serverKey.PublicKeyB64, connectionId);
            byte[] transcriptHash = HandshakeCrypto.TranscriptHash(transcript);
            string transcriptHashHex = Convert.ToHexString(transcriptHash).ToLowerInvariant();
            byte[] salt = HandshakeCrypto.Concat(clientNonce, serverNonce);
            byte[] prk = HandshakeCrypto.HkdfExtract(shared, salt);
            CryptographicOperations.ZeroMemory(shared);
            byte[] hsC2SKey = HandshakeCrypto.BuildHandshakeKey(prk, transcriptHash, clientToServer: true);
            byte[] hsS2CKey = HandshakeCrypto.BuildHandshakeKey(prk, transcriptHash, clientToServer: false);
            var challenge = new Dictionary<string, object?>
            {
                ["type"] = "challenge",
                ["v"] = HandshakeCrypto.Version,
                ["connection_id"] = connectionId,
                ["server_nonce"] = serverNonceB64,
                ["server_eph"] = serverKey.PublicKeyB64,
                ["server_name"] = _cfg.ServerName,
            };
            await transport.WriteClearJsonAsync(challenge, hsCt).ConfigureAwait(false);

            using var hsRecv = new SecureFrameCodec(hsC2SKey, "c2s");
            using var hsSend = new SecureFrameCodec(hsS2CKey, "s2c");
            CryptographicOperations.ZeroMemory(hsC2SKey);
            CryptographicOperations.ZeroMemory(hsS2CKey);

            // ---------- auth (encrypted with handshake keys) ----------
            var authFrame = await transport.ReadSecureAsync(hsRecv, hsCt).ConfigureAwait(false);
            if (authFrame == null) { CryptographicOperations.ZeroMemory(secret); return; }
            if (authFrame.Value.Type != SecureFrameCodec.FrameTypeJson) { await TrySendAuthFailureAsync(transport, hsSend, "bad_message", remoteIp, mode, referenceId, hsCt).ConfigureAwait(false); CryptographicOperations.ZeroMemory(secret); return; }
            byte[] clientProofRaw = Array.Empty<byte>();
            long lastAckSeq = 0;
            string authContext = HandshakeCrypto.BuildAuthContext(mode, referenceId, transcriptHashHex);
            bool ok = false;
            try
            {
                using var authDoc = JsonDocument.Parse(authFrame.Value.Payload);
                var auth = authDoc.RootElement;
                if (auth.ValueKind == JsonValueKind.Object && Js.Str(auth, "type") == "auth")
                {
                    string proofB64 = Js.Str(auth, "client_proof") ?? "";
                    clientProofRaw = B64Url.Decode(proofB64);
                    if (Js.TryLong(auth, "last_ack_seq", out long ack) && ack >= 0) lastAckSeq = ack; else lastAckSeq = 0;
                    byte[] expected = HandshakeCrypto.ComputeProof(secret, authContext, server: false);
                    ok = clientProofRaw.Length == 32 && CryptographicOperations.FixedTimeEquals(expected, clientProofRaw);
                }
            }
            catch { ok = false; }

            if (!ok)
            {
                await TrySendAuthFailureAsync(transport, hsSend, "auth_failed", remoteIp, mode, referenceId, hsCt).ConfigureAwait(false);
                CryptographicOperations.ZeroMemory(secret);
                try { await Task.Delay(120, hsCt).ConfigureAwait(false); } catch { }
                closeReason = "auth_failed";
                return;
            }

            byte[] serverProofRaw = HandshakeCrypto.ComputeProof(secret, authContext, server: true);
            string? issuedTokenB64 = null;
            string clientId;
            string clientName;
            try
            {
                if (mode == "pair")
                {
                    var (newId, token) = _pairing.CompletePairing(referenceId, rawClientName);
                    clientId = newId;
                    clientName = PairingManager.SanitizeClientName(rawClientName);
                    issuedTokenB64 = B64Url.Encode(token);
                    CryptographicOperations.ZeroMemory(token);
                }
                else
                {
                    if (existingRecord == null) throw new InvalidOperationException("client not active");
                    _pairing.TouchClient(existingRecord.ClientId);
                    clientId = existingRecord.ClientId;
                    clientName = existingRecord.ClientName;
                }
            }
            catch
            {
                await TrySendAuthFailureAsync(transport, hsSend, "auth_failed", remoteIp, mode, referenceId, hsCt).ConfigureAwait(false);
                CryptographicOperations.ZeroMemory(secret);
                return;
            }
            _pairing.RecordAuthSuccess(remoteIp);
            CryptographicOperations.ZeroMemory(secret);

            var authResult = new Dictionary<string, object?>
            {
                ["type"] = "auth_result",
                ["ok"] = true,
                ["v"] = HandshakeCrypto.Version,
                ["client_id"] = clientId,
                ["client_name"] = clientName,
                ["server_proof"] = B64Url.Encode(serverProofRaw),
                ["server_time_ms"] = NowMs(),
            };
            if (issuedTokenB64 != null) authResult["token"] = issuedTokenB64;
            await transport.WriteSecureJsonAsync(hsSend, authResult, hsCt).ConfigureAwait(false);
            issuedTokenB64 = null;

            byte[] sessC2SKey = HandshakeCrypto.BuildSessionKey(prk, transcriptHash, clientProofRaw, serverProofRaw, clientToServer: true);
            byte[] sessS2CKey = HandshakeCrypto.BuildSessionKey(prk, transcriptHash, clientProofRaw, serverProofRaw, clientToServer: false);
            CryptographicOperations.ZeroMemory(prk);

            peer = new PeerConnection(tcp, transport,
                sendCodec: new SecureFrameCodec(sessS2CKey, "s2c"),
                recvCodec: new SecureFrameCodec(sessC2SKey, "c2s"),
                clientId, clientName, remoteIp, connectionId);
            CryptographicOperations.ZeroMemory(sessC2SKey);
            CryptographicOperations.ZeroMemory(sessS2CKey);

            // First session-epoch frame: session_open.
            await peer.SendJsonAsync(BuildSessionOpen(), serverCt).ConfigureAwait(false);

            // Promote peer and replay unacknowledged events while holding the event gate,
            // so no live event can overtake the replay sequence.
            await _eventGate.WaitAsync(serverCt).ConfigureAwait(false);
            PeerConnection? oldPeer;
            try
            {
                lock (_peerGate)
                {
                    oldPeer = _activePeer;
                    _activePeer = peer;
                }
                // Recording last ack before replay.
                _pending.Ack(lastAckSeq);
                foreach (var item in _pending.GetReplay(lastAckSeq, NowMs()))
                {
                    await peer.SendEventWithOptionalMediaAsync(item.EventJson, item.MediaHeaderJson, item.MediaBytes).ConfigureAwait(false);
                    _eventsReplayed++;
                    _eventsSent++;
                    if (item.MediaBytes != null) _mediaFramesSent++;
                }
            }
            finally { _eventGate.Release(); }
            oldPeer?.Close();

            EmitLog($"peer authenticated: {clientName} ({clientId[..Math.Min(12, clientId.Length)]}…) via {remoteIp} mode={mode} connection={connectionId}");

            try { PeerConnected?.Invoke(peer); }
            catch (Exception ex) { EmitLog("PeerConnected handler error: " + ex.GetType().Name); }

            await RunSessionAsync(peer, serverCt).ConfigureAwait(false);
        }
        catch (OperationCanceledException) { closeReason = "timeout_or_shutdown"; }
        catch (ProtocolException ex) { closeReason = ex.Code; EmitLog($"protocol error: {ex.Code}"); }
        catch (IOException) { closeReason = "io_closed"; }
        catch (SocketException) { closeReason = "socket_closed"; }
        catch (ObjectDisposedException) { closeReason = "closed"; }
        catch (Exception ex)
        {
            closeReason = "error";
            EmitLog("connection error: " + ex.GetType().Name);
        }
        finally
        {
            if (peer != null)
            {
                peer.Close();
                bool wasActive;
                lock (_peerGate)
                {
                    wasActive = ReferenceEquals(_activePeer, peer);
                    if (wasActive) _activePeer = null;
                }
                var t = peer.Transport;
                _closedRawSent += t.RawBytesSent;
                _closedRawReceived += t.RawBytesReceived;
                _closedPayloadSent += t.PayloadBytesSent;
                _closedPayloadReceived += t.PayloadBytesReceived;
                _closedConnectedMs += Math.Max(0, NowMs() - peer.ConnectedAtMs);
                _lastPeerDisconnectedAtMs = NowMs();
                if (wasActive)
                {
                    EmitLog($"peer disconnected: {peer.ClientName} ({closeReason})");
                    try { PeerDisconnected?.Invoke(closeReason); } catch { }
                }
                try { peer.Dispose(); } catch { }
            }
        }
    }

    private async Task TrySendClearErrorAsync(SecureTransport transport, string code, string message, CancellationToken ct)
    {
        try { await transport.WriteClearJsonAsync(new Dictionary<string, object?> { ["type"] = "error", ["code"] = code, ["message"] = message }, ct).ConfigureAwait(false); }
        catch { }
    }

    private async Task TrySendAuthFailureAsync(SecureTransport transport, SecureFrameCodec hsSend, string code, string remoteIp, string mode, string referenceId, CancellationToken ct)
    {
        try
        {
            await transport.WriteSecureJsonAsync(hsSend, new Dictionary<string, object?> { ["type"] = "auth_result", ["ok"] = false, ["error"] = code }, ct).ConfigureAwait(false);
        }
        catch { }
        _pairing.RecordAuthFailure(remoteIp);
        EmitLog($"authentication failed ({code}) from {remoteIp} mode={mode}");
        if (mode == "pair")
        {
            bool invalidated = _pairing.RecordPairingFailure(referenceId);
            if (invalidated) EmitLog("pairing invite invalidated after repeated failures");
        }
    }

    private Dictionary<string, object?> BuildSessionOpen() => new()
    {
        ["type"] = "session_open",
        ["v"] = HandshakeCrypto.Version,
        ["server_name"] = _cfg.ServerName,
        ["server_time_ms"] = NowMs(),
        ["heartbeat_interval_ms"] = _cfg.ServerPingIntervalMs,
        ["transport"] = HandshakeCrypto.ProtocolLabel,
        ["max_frame_bytes"] = SecureFrameCodec.MaxPlaintextBytes,
        ["features"] = new[] { "events", "media_frame", "clock_sync", "pause_control", "replay_dedup", "traffic_budget" },
    };

    private async Task RunSessionAsync(PeerConnection peer, CancellationToken serverCt)
    {
        using var sessionCts = CancellationTokenSource.CreateLinkedTokenSource(serverCt);
        var ct = sessionCts.Token;
        var pinger = Task.Run(() => PingLoopAsync(peer, ct));
        try
        {
            while (!ct.IsCancellationRequested)
            {
                var frame = await peer.ReadAsync(ct).ConfigureAwait(false);
                if (frame == null) break;
                if (frame.Value.Type != SecureFrameCodec.FrameTypeJson) throw new ProtocolException("unexpected_frame", "session frames from client must be JSON");
                await HandleMessageAsync(peer, frame.Value.Payload, ct).ConfigureAwait(false);
                if (peer.IsClosed) break;
            }
        }
        finally
        {
            peer.Close();
            try { await Task.WhenAny(pinger, Task.Delay(1000)).ConfigureAwait(false); } catch { }
        }
    }

    private async Task HandleMessageAsync(PeerConnection peer, byte[] payload, CancellationToken ct)
    {
        using JsonDocument doc = JsonDocument.Parse(payload);
        var root = doc.RootElement;
        if (root.ValueKind != JsonValueKind.Object) throw new ProtocolException("bad_message", "object expected");
        string? type = Js.Str(root, "type");
        switch (type)
        {
            case "ack":
                if (Js.TryLong(root, "last_seq", out long lastSeq) && lastSeq >= 0)
                {
                    peer.LastAckSeq = Math.Max(peer.LastAckSeq, lastSeq);
                    _pending.Ack(lastSeq);
                }
                break;
            case "ping":
                if (Js.TryLong(root, "t0", out long t0))
                {
                    long t1 = NowMs();
                    await peer.SendJsonAsync(new Dictionary<string, object?> { ["type"] = "pong", ["t0"] = t0, ["t1"] = t1, ["t2"] = NowMs() }, ct).ConfigureAwait(false);
                }
                break;
            case "pong":
                HandlePong(peer, root);
                break;
            case "control":
                string? action = Js.Str(root, "action");
                if (action is "pause" or "resume" or "request_frame" or "query_status")
                {
                    try { ControlActionReceived?.Invoke(action); } catch (Exception ex) { EmitLog("control handler error: " + ex.GetType().Name); }
                }
                else
                {
                    await peer.SendJsonAsync(new Dictionary<string, object?> { ["type"] = "error", ["code"] = "unsupported_control", ["message"] = "unknown control action" }, ct).ConfigureAwait(false);
                }
                break;
            case "goodbye":
                peer.Close();
                break;
            default:
                await peer.SendJsonAsync(new Dictionary<string, object?> { ["type"] = "error", ["code"] = "unsupported_message", ["message"] = "unknown message type" }, ct).ConfigureAwait(false);
                break;
        }
    }

    private void HandlePong(PeerConnection peer, JsonElement root)
    {
        long t3 = NowMs();
        if (!Js.TryLong(root, "t0", out long t0) || !Js.TryLong(root, "t1", out long t1) || !Js.TryLong(root, "t2", out long t2)) return;
        if (t1 < t0 || t2 < t1 || t2 > t3 + 5) return; // monotonic sanity (same host may have tiny clock jitter)
        double rtt = (t3 - t0) - (t2 - t1);
        if (rtt < -1) return;
        if (rtt < 0) rtt = 0;
        double offset = ((t1 - t0) + (t2 - t3)) / 2.0;
        peer.LastPongAtMs = t3;
        peer.LastRttMs = rtt;
        peer.LastClockOffsetMs = offset;
        Interlocked.Exchange(ref peer.OutstandingPings, 0);
        try { LatencyUpdated?.Invoke(rtt, offset); } catch { }
    }

    private async Task PingLoopAsync(PeerConnection peer, CancellationToken ct)
    {
        try
        {
            while (!ct.IsCancellationRequested)
            {
                await Task.Delay(_cfg.ServerPingIntervalMs, ct).ConfigureAwait(false);
                if (peer.OutstandingPings >= 3)
                {
                    EmitLog("peer heartbeat timeout");
                    peer.Close();
                    break;
                }
                Interlocked.Increment(ref peer.OutstandingPings);
                long t0 = NowMs();
                peer.LastPingSentMs = t0;
                await peer.SendJsonAsync(new Dictionary<string, object?> { ["type"] = "ping", ["t0"] = t0 }, ct).ConfigureAwait(false);
            }
        }
        catch (OperationCanceledException) { }
        catch (Exception) { peer.Close(); }
    }

    /// <summary>
    /// Handles budget, pending buffer, sequencing and optional binary media in one serialized step.
    /// Returns whether the event was accepted (sent or queued for reconnect) or dropped by the budget.
    /// </summary>
    public async Task<PublishResult> PublishEventAsync(EngawaEvent evt, BinaryAttachment? media = null, CancellationToken ct = default)
    {
        await _eventGate.WaitAsync(ct).ConfigureAwait(false);
        try
        {
            byte[] evtJson = JsonSerializer.SerializeToUtf8Bytes(evt, JsonDefaults.Wire);
            if (!_budget.TryConsume(evtJson.Length, isMedia: false))
                return new PublishResult { EventDroppedBudget = true, MediaDroppedBudget = media != null };

            long proposedSeq = _lastSeq + 1;
            byte[]? mediaHeaderJson = null;
            byte[]? mediaBytes = null;
            bool mediaIncluded = false, mediaDropped = false;
            if (media != null)
            {
                var header = new Dictionary<string, object?>(media.Header) { ["seq"] = proposedSeq };
                byte[] headerJson = JsonSerializer.SerializeToUtf8Bytes(header, JsonDefaults.Wire);
                long cost = 4 + headerJson.Length + media.Bytes.Length;
                if (_budget.TryConsume(cost, isMedia: true))
                {
                    mediaHeaderJson = headerJson;
                    mediaBytes = media.Bytes;
                    mediaIncluded = true;
                }
                else mediaDropped = true;
            }

            long seq = ++_lastSeq;
            long now = NowMs();
            byte[] prefix = Encoding.UTF8.GetBytes($"{{\"type\":\"event\",\"seq\":{seq},\"event\":");
            byte[] suffix = Encoding.UTF8.GetBytes($",\"sent_at_ms\":{now}}}");
            byte[] outer = new byte[prefix.Length + evtJson.Length + suffix.Length];
            Buffer.BlockCopy(prefix, 0, outer, 0, prefix.Length);
            Buffer.BlockCopy(evtJson, 0, outer, prefix.Length, evtJson.Length);
            Buffer.BlockCopy(suffix, 0, outer, prefix.Length + evtJson.Length, suffix.Length);

            _pending.Add(new PendingEvent
            {
                Seq = seq, EventId = evt.EventId, EventJson = outer, MediaHeaderJson = mediaHeaderJson,
                MediaBytes = mediaBytes, CreatedAtMs = now,
            }, now);

            bool sent = false;
            PeerConnection? peer = ActivePeer;
            if (peer != null)
            {
                try
                {
                    await peer.SendEventWithOptionalMediaAsync(outer, mediaHeaderJson, mediaBytes).ConfigureAwait(false);
                    sent = true;
                    _eventsSent++;
                    if (mediaIncluded) _mediaFramesSent++;
                }
                catch (Exception)
                {
                    peer.Close();
                }
            }
            return new PublishResult
            {
                EventAccepted = true, EventSent = sent, Queued = !sent, MediaIncluded = mediaIncluded,
                MediaDroppedBudget = mediaDropped, Seq = seq,
            };
        }
        finally { _eventGate.Release(); }
    }

    public async Task SendControlAsync(object message, CancellationToken ct = default)
    {
        var peer = ActivePeer;
        if (peer == null) return;
        try { await peer.SendJsonAsync(message, ct).ConfigureAwait(false); }
        catch { peer.Close(); }
    }

    public ServerStats GetStats()
    {
        PeerConnection? peer = ActivePeer;
        long now = NowMs();
        long rawSent = _closedRawSent, rawRecv = _closedRawReceived, paySent = _closedPayloadSent, payRecv = _closedPayloadReceived;
        long connected = _closedConnectedMs;
        if (peer != null)
        {
            rawSent += peer.Transport.RawBytesSent;
            rawRecv += peer.Transport.RawBytesReceived;
            paySent += peer.Transport.PayloadBytesSent;
            payRecv += peer.Transport.PayloadBytesReceived;
            connected += Math.Max(0, now - peer.ConnectedAtMs);
        }
        var budget = _budget.Snapshot();
        return new ServerStats
        {
            OutboundRawBytes = rawSent, OutboundPayloadBytes = paySent, InboundRawBytes = rawRecv, InboundPayloadBytes = payRecv,
            EventsSent = Interlocked.Read(ref _eventsSent), EventsReplayed = Interlocked.Read(ref _eventsReplayed),
            LastRttMs = peer?.LastRttMs, LastClockOffsetMs = peer?.LastClockOffsetMs,
            ConnectedSeconds = Math.Round(connected / 1000.0, 3), PendingEvents = _pending.Count,
            BudgetSpentBytes = budget.SpentBytesTotal, BudgetDroppedEvents = budget.DroppedEvents, BudgetDroppedMedia = budget.DroppedMedia,
            MediaFramesSent = Interlocked.Read(ref _mediaFramesSent),
            ActiveClientId = peer?.ClientId, ActiveClientName = peer?.ClientName,
        };
    }

    public async ValueTask DisposeAsync()
    {
        await StopAsync().ConfigureAwait(false);
        _eventGate.Dispose();
        _handshakeGate.Dispose();
    }
}

/// <summary>Defensive JSON helpers for untrusted handshake/session payloads.</summary>
internal static class Js
{
    public static string? Str(JsonElement obj, string name)
    {
        if (!obj.TryGetProperty(name, out var v)) return null;
        return v.ValueKind == JsonValueKind.String ? v.GetString() : null;
    }

    public static bool TryLong(JsonElement obj, string name, out long value)
    {
        value = 0;
        if (!obj.TryGetProperty(name, out var v) || v.ValueKind != JsonValueKind.Number) return false;
        if (v.TryGetInt64(out value)) return true;
        if (v.TryGetDouble(out double d) && double.IsFinite(d) && d >= long.MinValue && d <= long.MaxValue)
        {
            value = (long)Math.Truncate(d);
            return true;
        }
        return false;
    }

    public static bool TryInt(JsonElement obj, string name, out int value)
    {
        value = 0;
        if (!TryLong(obj, name, out long l) || l < int.MinValue || l > int.MaxValue) return false;
        value = (int)l;
        return true;
    }
}
