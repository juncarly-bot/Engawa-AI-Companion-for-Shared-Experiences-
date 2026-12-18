using System.Buffers.Binary;
using System.Net.Sockets;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using Engawa.PcBridge.Util;

namespace Engawa.PcBridge.Protocol;

public sealed class ProtocolException : Exception
{
    public string Code { get; }
    public ProtocolException(string code, string message) : base(message) { Code = code; }
}

/// <summary>
/// AES-256-GCM codec with implicit per-direction sequence numbers.
/// Frame plaintext = [type:1][payload:...]. Nonce = 0x00000000 || uint64_be(seq).
/// AAD = "engawa-bridge-v1|&lt;dir&gt;|&lt;seq&gt;". Out-of-order or replayed frames fail authentication.
/// </summary>
public sealed class SecureFrameCodec : IDisposable
{
    public const byte FrameTypeJson = 1;
    public const byte FrameTypeBinary = 2;
    public const int MaxPlaintextBytes = 512 * 1024;
    private const int TagBytes = 16;

    private readonly byte[] _key;
    private readonly string _direction;
    private readonly AesGcm _aes;
    private ulong _sendSeq;
    private ulong _recvSeq;
    private bool _disposed;

    public SecureFrameCodec(byte[] key, string direction)
    {
        if (key.Length != 32) throw new ArgumentException("AES-256 key must be 32 bytes");
        _key = key;
        _direction = direction;
        _aes = new AesGcm(key, TagBytes);
    }

    public ulong NextSendSeq => _sendSeq;
    public ulong NextRecvSeq => _recvSeq;

    public byte[] Seal(byte type, ReadOnlySpan<byte> payload)
    {
        if (_disposed) throw new ObjectDisposedException(nameof(SecureFrameCodec));
        int plainLen = 1 + payload.Length;
        if (plainLen > MaxPlaintextBytes) throw new ProtocolException("frame_too_large", "plaintext frame exceeds limit");
        byte[] plain = new byte[plainLen];
        plain[0] = type;
        payload.CopyTo(plain.AsSpan(1));
        byte[] nonce = BuildNonce(_sendSeq);
        byte[] cipher = new byte[plainLen];
        byte[] tag = new byte[TagBytes];
        byte[] aad = BuildAad(_direction, _sendSeq);
        _aes.Encrypt(nonce, plain, cipher, tag, aad);
        _sendSeq++;
        byte[] wire = new byte[plainLen + TagBytes];
        Buffer.BlockCopy(cipher, 0, wire, 0, plainLen);
        Buffer.BlockCopy(tag, 0, wire, plainLen, TagBytes);
        return wire;
    }

    public (byte Type, byte[] Payload) Open(ReadOnlySpan<byte> wire)
    {
        if (_disposed) throw new ObjectDisposedException(nameof(SecureFrameCodec));
        if (wire.Length < 1 + TagBytes) throw new ProtocolException("frame_invalid", "encrypted frame too short");
        if (wire.Length > MaxPlaintextBytes + TagBytes) throw new ProtocolException("frame_too_large", "encrypted frame exceeds limit");
        int cipherLen = wire.Length - TagBytes;
        byte[] plain = new byte[cipherLen];
        byte[] nonce = BuildNonce(_recvSeq);
        byte[] aad = BuildAad(_direction, _recvSeq);
        try
        {
            _aes.Decrypt(nonce, wire[..cipherLen], wire[cipherLen..], plain, aad);
        }
        catch (CryptographicException)
        {
            throw new ProtocolException("decrypt_failed", "frame authentication failed (tampered, replayed, or wrong key)");
        }
        _recvSeq++;
        byte type = plain[0];
        byte[] payload = new byte[cipherLen - 1];
        Buffer.BlockCopy(plain, 1, payload, 0, payload.Length);
        return (type, payload);
    }

    private static byte[] BuildNonce(ulong seq)
    {
        byte[] nonce = new byte[12];
        BinaryPrimitives.WriteUInt64BigEndian(nonce.AsSpan(4), seq);
        return nonce;
    }

    private static byte[] BuildAad(string direction, ulong seq)
        => Encoding.UTF8.GetBytes($"{HandshakeCrypto.ProtocolLabel}|{direction}|{seq}");

    public void Dispose()
    {
        if (_disposed) return;
        _disposed = true;
        _aes.Dispose();
        CryptographicOperations.ZeroMemory(_key);
    }
}

/// <summary>Length-prefixed framing over a TCP stream plus byte counters.</summary>
public sealed class SecureTransport
{
    public const int MaxClearFrameBytes = 16 * 1024;
    private readonly Stream _stream;

    public long RawBytesSent { get; private set; }
    public long RawBytesReceived { get; private set; }
    public long PayloadBytesSent { get; private set; }
    public long PayloadBytesReceived { get; private set; }

    public SecureTransport(Stream stream) => _stream = stream;

    public async Task WriteClearJsonAsync(object message, CancellationToken ct)
    {
        byte[] json = JsonSerializer.SerializeToUtf8Bytes(message, JsonDefaults.Wire);
        if (json.Length > MaxClearFrameBytes) throw new ProtocolException("frame_too_large", "handshake frame too large");
        await WriteRawAsync(json, ct).ConfigureAwait(false);
        PayloadBytesSent += json.Length;
    }

    public async Task<JsonDocument?> ReadClearJsonAsync(CancellationToken ct)
    {
        byte[]? frame = await ReadRawAsync(MaxClearFrameBytes, ct).ConfigureAwait(false);
        if (frame == null) return null;
        PayloadBytesReceived += frame.Length;
        try
        {
            return JsonDocument.Parse(frame);
        }
        catch (JsonException)
        {
            throw new ProtocolException("invalid_json", "handshake frame is not valid JSON");
        }
    }

    public async Task WriteSecureAsync(SecureFrameCodec codec, byte type, ReadOnlyMemory<byte> payload, CancellationToken ct)
    {
        byte[] wire = codec.Seal(type, payload.Span);
        await WriteRawAsync(wire, ct).ConfigureAwait(false);
        PayloadBytesSent += 1 + payload.Length;
    }

    public async Task WriteSecureJsonAsync(SecureFrameCodec codec, object message, CancellationToken ct)
    {
        byte[] json = JsonSerializer.SerializeToUtf8Bytes(message, JsonDefaults.Wire);
        await WriteSecureAsync(codec, SecureFrameCodec.FrameTypeJson, json, ct).ConfigureAwait(false);
    }

    public async Task<(byte Type, byte[] Payload)?> ReadSecureAsync(SecureFrameCodec codec, CancellationToken ct)
    {
        byte[]? wire = await ReadRawAsync(SecureFrameCodec.MaxPlaintextBytes + 16, ct).ConfigureAwait(false);
        if (wire == null) return null;
        var (type, payload) = codec.Open(wire);
        PayloadBytesReceived += 1 + payload.Length;
        return (type, payload);
    }

    private async Task WriteRawAsync(byte[] body, CancellationToken ct)
    {
        byte[] header = new byte[4];
        BinaryPrimitives.WriteUInt32BigEndian(header, (uint)body.Length);
        await _stream.WriteAsync(header, ct).ConfigureAwait(false);
        await _stream.WriteAsync(body, ct).ConfigureAwait(false);
        await _stream.FlushAsync(ct).ConfigureAwait(false);
        RawBytesSent += 4 + body.Length;
    }

    private async Task<byte[]?> ReadRawAsync(int maxBytes, CancellationToken ct)
    {
        byte[] header = new byte[4];
        int got = await ReadExactOrEofAsync(header, ct).ConfigureAwait(false);
        if (got == 0) return null;
        if (got != 4) throw new EndOfStreamException("truncated frame header");
        uint len = BinaryPrimitives.ReadUInt32BigEndian(header);
        if (len == 0 || len > (uint)maxBytes) throw new ProtocolException("frame_too_large", $"frame length {len} outside 1..{maxBytes}");
        byte[] body = new byte[len];
        int read = await ReadExactOrEofAsync(body, ct).ConfigureAwait(false);
        if (read != len) throw new EndOfStreamException("truncated frame body");
        RawBytesReceived += 4 + len;
        return body;
    }

    private async Task<int> ReadExactOrEofAsync(byte[] buffer, CancellationToken ct)
    {
        int total = 0;
        while (total < buffer.Length)
        {
            int n = await _stream.ReadAsync(buffer.AsMemory(total, buffer.Length - total), ct).ConfigureAwait(false);
            if (n == 0) return total;
            total += n;
        }
        return total;
    }
}
