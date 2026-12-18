using System.Net;
using System.Net.NetworkInformation;
using System.Net.Sockets;

namespace Engawa.PcBridge.Networking;

/// <summary>
/// Enforces the local-network-only rule. The listener binds to one explicit loopback or
/// private/link-local address (never 0.0.0.0 / :: / a public address), and accepts only
/// clients whose remote address is also loopback or private/link-local.
/// No UPnP, NAT traversal, relay or port-forwarding code exists in this prototype.
/// </summary>
public static class AddressPolicy
{
    public static bool IsAllowedAddress(IPAddress ip)
    {
        if (ip.IsIPv4MappedToIPv6) ip = ip.MapToIPv4();
        if (IPAddress.IsLoopback(ip)) return true;
        if (ip.AddressFamily == AddressFamily.InterNetwork)
        {
            byte[] b = ip.GetAddressBytes();
            if (b[0] == 10) return true;
            if (b[0] == 172 && b[1] >= 16 && b[1] <= 31) return true;
            if (b[0] == 192 && b[1] == 168) return true;
            if (b[0] == 169 && b[1] == 254) return true;
            return false;
        }
        if (ip.AddressFamily == AddressFamily.InterNetworkV6)
        {
            if (ip.IsIPv6LinkLocal || ip.IsIPv6SiteLocal) return true;
            byte[] b = ip.GetAddressBytes();
            return (b[0] & 0xFE) == 0xFC; // fc00::/7 unique local
        }
        return false;
    }

    public static void EnsureBindable(IPAddress ip)
    {
        if (ip.Equals(IPAddress.Any) || ip.Equals(IPAddress.IPv6Any) || ip.Equals(IPAddress.Broadcast) || ip.Equals(IPAddress.None))
            throw new ArgumentException("Wildcard bind addresses (0.0.0.0 / ::) are forbidden. Select one loopback or private LAN address.", nameof(ip));
        if (!IsAllowedAddress(ip))
            throw new ArgumentException($"Refusing to bind {ip}: only loopback, RFC1918 private, link-local or IPv6 ULA addresses are permitted.", nameof(ip));
    }

    public static List<(string Interface, IPAddress Address)> GetListenCandidates()
    {
        var list = new List<(string, IPAddress)> { ("Loopback (this PC only)", IPAddress.Loopback) };
        try
        {
            foreach (var nic in NetworkInterface.GetAllNetworkInterfaces())
            {
                if (nic.OperationalStatus != OperationalStatus.Up) continue;
                if (nic.NetworkInterfaceType is NetworkInterfaceType.Loopback or NetworkInterfaceType.Tunnel) continue;
                foreach (var ua in nic.GetIPProperties().UnicastAddresses)
                {
                    var addr = ua.Address;
                    if (addr.AddressFamily != AddressFamily.InterNetwork) continue;
                    if (!IsAllowedAddress(addr) || IPAddress.IsLoopback(addr)) continue;
                    list.Add(($"{nic.Name} ({addr})", addr));
                }
            }
        }
        catch { }
        return list;
    }
}
