using System.Text;

namespace Engawa.PcBridge.Util;

/// <summary>Unpadded base64url encoding (RFC 4648 §5), used for keys, nonces and tokens on the wire.</summary>
public static class B64Url
{
    public static string Encode(ReadOnlySpan<byte> data)
    {
        return Convert.ToBase64String(data).TrimEnd('=').Replace('+', '-').Replace('/', '_');
    }

    public static byte[] Decode(string text)
    {
        if (string.IsNullOrEmpty(text)) return Array.Empty<byte>();
        if (text.Length > 4096) throw new FormatException("base64url value too long");
        string s = text.Replace('-', '+').Replace('_', '/');
        switch (s.Length % 4)
        {
            case 2: s += "=="; break;
            case 3: s += "="; break;
            case 1: throw new FormatException("invalid base64url length");
        }
        return Convert.FromBase64String(s);
    }

    public static string Sha256Hex(ReadOnlySpan<byte> data) => Convert.ToHexString(System.Security.Cryptography.SHA256.HashData(data)).ToLowerInvariant();
    public static string Sha256Hex(string text) => Sha256Hex(Encoding.UTF8.GetBytes(text));
}
