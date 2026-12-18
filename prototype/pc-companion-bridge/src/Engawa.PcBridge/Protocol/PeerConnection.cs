using System.Buffers.Binary;
using System.Net.Sockets;
using System.Text;
using System.Text.Json;
using Engawa.PcBridge.Util;

namespace Engawa.PcBridge.Protocol;

/// <summary>An authenticated session-epoch peer connection. All sends are serialized.</summary>
public sealed class PeerConnection : IDisposable
{
    private readonly TcpClient _tcp;
    private readonly SecureFrameCodec _sendCodec;
    private readonly SecureFrameCodec _recvCodec;
    private readonly SemaphoreSlim _sendGate = new(1, 1);
    private readonly CancellationTokenSource _cts = new();
    private int _disposed;

    public string ClientId { get; }
    public string ClientName { get; }
    public string RemoteAddress { get; }
    public string ConnectionId { get; }
    public SecureTransport Transport { get; }
    public long ConnectedAtMs { get; }
    public long LastAckSeq;
    public long? LastPongAtMs;
    public double? LastRttMs;
    public double? LastClockOffsetMs;
    public long OutstandingPings;
    public long LastPingSentMs;
    public bool IsClosed => Volatile.Read(ref _disposed) != 0;

    public PeerConnection(TcpClient tcp, SecureTransport transport, SecureFrameCodec sendCodec, SecureFrameCodec recvCodec,
        string clientId, string clientName, string remoteAddress, string connectionId)
    {
        _tcp = tcp;
        Transport = transport;
        _sendCodec = sendCodec;
        _recvCodec = recvCodec;
        ClientId = clientId;
        ClientName = clientName;
        RemoteAddress = remoteAddress;
        ConnectionId = connectionId;
        ConnectedAtMs = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds();
    }

    public async Task SendJsonAsync(object message, CancellationToken ct = default)
    {
        byte[] json = JsonSerializer.SerializeToUtf8Bytes(message, JsonDefaults.Wire);
        await SendJsonBytesAsync(json, ct).ConfigureAwait(false);
    }

    public async Task SendJsonBytesAsync(byte[] json, CancellationToken ct = default)
    {
        using var linked = CancellationTokenSource.CreateLinkedTokenSource(ct, _cts.Token);
        await _sendGate.WaitAsync(linked.Token).ConfigureAwait(false);
        try
        {
            await Transport.WriteSecureAsync(_sendCodec, SecureFrameCodec.FrameTypeJson, json, linked.Token).ConfigureAwait(false);
        }
        finally { _sendGate.Release(); }
    }

    /// <summary>Sends an event JSON followed (optionally) by its binary media frame, atomically under the send lock.</summary>
    public async Task SendEventWithOptionalMediaAsync(byte[] eventJson, byte[]? mediaHeaderJson, byte[]? mediaBytes)
    {
        using var linked = CancellationTokenSource.CreateLinkedTokenSource(_cts.Token);
        await _sendGate.WaitAsync(linked.Token).ConfigureAwait(false);
        try
        {
            await Transport.WriteSecureAsync(_sendCodec, SecureFrameCodec.FrameTypeJson, eventJson, linked.Token).ConfigureAwait(false);
            if (mediaHeaderJson != null && mediaBytes != null)
            {
                byte[] payload = BuildBinaryPayload(mediaHeaderJson, mediaBytes);
                await Transport.WriteSecureAsync(_sendCodec, SecureFrameCodec.FrameTypeBinary, payload, linked.Token).ConfigureAwait(false);
            }
        }
        finally { _sendGate.Release(); }
    }

    public async Task SendBinaryAsync(byte[] headerJson, byte[] bytes, CancellationToken ct = default)
    {
        using var linked = CancellationTokenSource.CreateLinkedTokenSource(ct, _cts.Token);
        await _sendGate.WaitAsync(linked.Token).ConfigureAwait(false);
        try
        {
            await Transport.WriteSecureAsync(_sendCodec, SecureFrameCodec.FrameTypeBinary, BuildBinaryPayload(headerJson, bytes), linked.Token).ConfigureAwait(false);
        }
        finally { _sendGate.Release(); }
    }

    public async Task<(byte Type, byte[] Payload)?> ReadAsync(CancellationToken ct)
    {
        using var linked = CancellationTokenSource.CreateLinkedTokenSource(ct, _cts.Token);
        return await Transport.ReadSecureAsync(_recvCodec, linked.Token).ConfigureAwait(false);
    }

    public static byte[] BuildBinaryPayload(byte[] headerJson, byte[] bytes)
    {
        byte[] payload = new byte[4 + headerJson.Length + bytes.Length];
        BinaryPrimitives.WriteUInt32BigEndian(payload.AsSpan(0, 4), (uint)headerJson.Length);
        Buffer.BlockCopy(headerJson, 0, payload, 4, headerJson.Length);
        Buffer.BlockCopy(bytes, 0, payload, 4 + headerJson.Length, bytes.Length);
        return payload;
    }

    public void Close()
    {
        if (Interlocked.Exchange(ref _disposed, 1) != 0) return;
        try { _cts.Cancel(); } catch { }
        try { _tcp.Close(); } catch { }
    }

    public void Dispose()
    {
        Close();
        _sendCodec.Dispose();
        _recvCodec.Dispose();
        _sendGate.Dispose();
        _cts.Dispose();
    }
}
