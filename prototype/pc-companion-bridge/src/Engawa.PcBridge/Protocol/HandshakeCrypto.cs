using System.Security.Cryptography;
using System.Text;
using Engawa.PcBridge.Util;

namespace Engawa.PcBridge.Protocol;

/// <summary>
/// Cryptographic core of Engawa PC Bridge protocol v1.
/// P-256 ECDH + HKDF-SHA256 + HMAC-SHA256 proofs + AES-256-GCM secure frames.
/// The same construction is implemented independently in clients/receiver_client.py.
/// </summary>
public static class HandshakeCrypto
{
    public const string ProtocolLabel = "engawa-bridge-v1";
    public const int Version = 1;
    public const int KeyBytes = 32;

    public sealed class EphemeralKey : IDisposable
    {
        private readonly ECDiffieHellman _ecdh;
        public string PublicKeyB64 { get; }

        public EphemeralKey()
        {
            _ecdh = ECDiffieHellman.Create(ECCurve.NamedCurves.nistP256);
            PublicKeyB64 = B64Url.Encode(_ecdh.ExportSubjectPublicKeyInfo());
        }

        public byte[] DeriveSharedSecret(string peerPublicKeyB64)
        {
            byte[] der = B64Url.Decode(peerPublicKeyB64);
            using var peer = ECDiffieHellman.Create();
            int read;
            peer.ImportSubjectPublicKeyInfo(der, out read);
            if (read != der.Length) throw new CryptographicException("trailing bytes in peer public key");
            // Validate that the peer key is on P-256 and is not the point at infinity.
            var p = peer.ExportParameters(false);
            if (p.Curve.Oid?.Value != ECCurve.NamedCurves.nistP256.Oid.Value && p.Curve.Oid?.FriendlyName != "nistP256")
                throw new CryptographicException("peer key is not P-256");
            return _ecdh.DeriveRawSecretAgreement(peer.PublicKey);
        }

        public void Dispose() => _ecdh.Dispose();
    }

    /// <summary>RFC 5869 HKDF-SHA256 for a single 32-byte output block (T(1) = HMAC(PRK, info || 0x01)).</summary>
    public static byte[] Hkdf32(byte[] ikm, byte[] salt, byte[] info)
    {
        // Extract
        using var extract = new HMACSHA256(salt.Length == 0 ? new byte[32] : salt);
        byte[] prk = extract.ComputeHash(ikm);
        // Expand (one block is enough for 32 bytes)
        byte[] input = new byte[info.Length + 1];
        Buffer.BlockCopy(info, 0, input, 0, info.Length);
        input[^1] = 0x01;
        using var expand = new HMACSHA256(prk);
        return expand.ComputeHash(input);
    }

    public static string BuildTranscriptString(int version, string mode, string referenceId, string clientNonceB64,
        string clientEphB64, string serverNonceB64, string serverEphB64, string connectionId)
    {
        return $"{ProtocolLabel}|{version}|{mode}|{referenceId}|{clientNonceB64}|{clientEphB64}|{serverNonceB64}|{serverEphB64}|{connectionId}";
    }

    public static byte[] TranscriptHash(string transcriptString) => SHA256.HashData(Encoding.UTF8.GetBytes(transcriptString));

    public static byte[] BuildHandshakeKey(byte[] prk, byte[] transcriptHash, bool clientToServer)
    {
        byte[] label = Encoding.UTF8.GetBytes($"{ProtocolLabel}|hs|{(clientToServer ? "c2s" : "s2c")}|");
        return HkdfExpand32(prk, Concat(label, transcriptHash));
    }

    // HKDF-Expand with an existing PRK, kept private because the handshake needs two expansions from one Extract.
    private static byte[] Hkdf32WithPrk(byte[] prk, byte[] info)
    {
        byte[] input = new byte[info.Length + 1];
        Buffer.BlockCopy(info, 0, input, 0, info.Length);
        input[^1] = 0x01;
        using var expand = new HMACSHA256(prk);
        return expand.ComputeHash(input);
    }

    public static byte[] HkdfExtract(byte[] ikm, byte[] salt)
    {
        using var extract = new HMACSHA256(salt.Length == 0 ? new byte[32] : salt);
        return extract.ComputeHash(ikm);
    }

    public static byte[] HkdfExpand32(byte[] prk, byte[] info) => Hkdf32WithPrk(prk, info);

    public static string BuildAuthContext(string mode, string referenceId, string transcriptHashHex)
        => $"{ProtocolLabel}|auth|{mode}|{referenceId}|{transcriptHashHex}";

    public static byte[] ComputeProof(byte[] secret, string authContext, bool server)
    {
        byte[] data = Encoding.UTF8.GetBytes(authContext + (server ? "|server" : "|client"));
        using var hmac = new HMACSHA256(secret);
        return hmac.ComputeHash(data);
    }

    public static byte[] BuildSessionKey(byte[] prk, byte[] transcriptHash, byte[] clientProof, byte[] serverProof, bool clientToServer)
    {
        byte[] binding = SHA256.HashData(Concat(clientProof, serverProof));
        byte[] label = Encoding.UTF8.GetBytes($"{ProtocolLabel}|session|{(clientToServer ? "c2s" : "s2c")}|");
        byte[] info = Concat(Concat(label, transcriptHash), binding);
        return HkdfExpand32(prk, info);
    }

    public static byte[] RandomBytes(int count) => RandomNumberGenerator.GetBytes(count);

    public static byte[] Concat(params byte[][] parts)
    {
        int total = 0;
        foreach (var p in parts) total += p.Length;
        byte[] result = new byte[total];
        int offset = 0;
        foreach (var p in parts)
        {
            Buffer.BlockCopy(p, 0, result, offset, p.Length);
            offset += p.Length;
        }
        return result;
    }
}
