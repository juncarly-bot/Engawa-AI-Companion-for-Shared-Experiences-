using System.Globalization;
using System.Runtime.InteropServices;
using System.Text.Json;

namespace Engawa.GpuSampler;

/// <summary>
/// Lightweight PDH sampler for "\GPU Engine(*)\Utilization Percentage" (English counter path).
/// Streams one JSON object per line so a benchmark can align samples with a measurement trigger.
/// GPU Engine utilization is summed across engine instances (e.g. engtype_3D); multiple engines
/// and processes can make the sum exceed 100%, so it is reported as a relative load indicator.
/// </summary>
internal static class Program
{
    private const uint PDH_FMT_DOUBLE = 0x00000200;
    private const uint PDH_MORE_DATA = 0x800007D2;

    [DllImport("pdh.dll", CharSet = CharSet.Unicode)]
    private static extern uint PdhOpenQueryW(string? dataSource, IntPtr userData, out IntPtr query);

    [DllImport("pdh.dll", CharSet = CharSet.Unicode)]
    private static extern uint PdhAddEnglishCounterW(IntPtr query, string fullCounterPath, IntPtr userData, out IntPtr counter);

    [DllImport("pdh.dll")]
    private static extern uint PdhCollectQueryData(IntPtr query);

    [DllImport("pdh.dll", CharSet = CharSet.Unicode)]
    private static extern uint PdhGetFormattedCounterArrayW(IntPtr counter, uint format, ref uint bufferSize, out uint itemCount, IntPtr buffer);

    [DllImport("pdh.dll")]
    private static extern uint PdhCloseQuery(IntPtr query);

    [StructLayout(LayoutKind.Sequential)]
    private struct PDH_FMT_COUNTERVALUE
    {
        public uint CStatus;
        public double DoubleValue; // union starts at offset 8 on x64 (4 bytes padding after CStatus)
    }

    [StructLayout(LayoutKind.Sequential)]
    private struct PDH_FMT_COUNTERVALUE_ITEM
    {
        public IntPtr Name;
        public PDH_FMT_COUNTERVALUE Value;
    }

    private static async Task<int> Main(string[] args)
    {
        string outPath = "", readyPath = "";
        int samples = 20, intervalMs = 1000, bridgePid = 0;
        for (int i = 0; i < args.Length; i++)
        {
            string a = args[i];
            string? v = i + 1 < args.Length ? args[i + 1] : null;
            if (a == "--out" && v != null) { outPath = v; i++; }
            else if (a == "--ready-file" && v != null) { readyPath = v; i++; }
            else if (a == "--samples" && v != null && int.TryParse(v, out int s)) { samples = Math.Clamp(s, 1, 3600); i++; }
            else if (a == "--interval-ms" && v != null && int.TryParse(v, out int ms)) { intervalMs = Math.Clamp(ms, 200, 10000); i++; }
            else if (a == "--bridge-pid" && v != null && int.TryParse(v, out int p)) { bridgePid = p; i++; }
        }
        if (outPath.Length == 0) { Console.Error.WriteLine("--out required"); return 2; }
        Directory.CreateDirectory(Path.GetDirectoryName(Path.GetFullPath(outPath))!);
        if (File.Exists(outPath)) File.Delete(outPath);
        if (readyPath.Length > 0 && File.Exists(readyPath)) File.Delete(readyPath);

        uint status = PdhOpenQueryW(null, IntPtr.Zero, out IntPtr query);
        if (status != 0) { Console.Error.WriteLine($"PdhOpenQuery failed 0x{status:X8}"); return 3; }
        try
        {
            status = PdhAddEnglishCounterW(query, @"\GPU Engine(*)\Utilization Percentage", IntPtr.Zero, out IntPtr counter);
            if (status != 0) { Console.Error.WriteLine($"PdhAddEnglishCounter failed 0x{status:X8}"); return 3; }
            PdhCollectQueryData(query); // prime rate counter
            using var writer = new StreamWriter(new FileStream(outPath, FileMode.Append, FileAccess.Write, FileShare.ReadWrite)) { AutoFlush = true };
            for (int i = 0; i < samples; i++)
            {
                await Task.Delay(intervalMs).ConfigureAwait(false);
                uint collect = PdhCollectQueryData(query);
                long ts = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds();
                if (collect != 0) continue;
                var items = ReadItems(counter);
                double sumAll = 0, sum3d = 0, bridgeAll = 0, bridge3d = 0;
                int valid = 0;
                foreach (var (name, value) in items)
                {
                    if (double.IsNaN(value) || double.IsInfinity(value) || value < 0) continue;
                    valid++;
                    sumAll += value;
                    bool is3d = name.Contains("engtype_3d", StringComparison.OrdinalIgnoreCase);
                    if (is3d) sum3d += value;
                    if (bridgePid > 0 && ParsePid(name) == bridgePid)
                    {
                        bridgeAll += value;
                        if (is3d) bridge3d += value;
                    }
                }
                var line = new Dictionary<string, object?>
                {
                    ["timestamp_ms"] = ts,
                    ["gpu_3d_util_sum_pct"] = Math.Round(sum3d, 3),
                    ["gpu_all_util_sum_pct"] = Math.Round(sumAll, 3),
                    ["bridge_gpu_util_sum_pct"] = Math.Round(bridgeAll, 3),
                    ["bridge_gpu_3d_util_sum_pct"] = Math.Round(bridge3d, 3),
                    ["engine_instances"] = valid,
                };
                writer.WriteLine(JsonSerializer.Serialize(line));
                if (i == 0 && readyPath.Length > 0)
                {
                    try { File.WriteAllText(readyPath, ts.ToString(CultureInfo.InvariantCulture)); } catch { }
                }
            }
            return 0;
        }
        finally { PdhCloseQuery(query); }
    }

    private static int ParsePid(string instanceName)
    {
        // Instance names look like pid_12345_luid_0x00000000_0x0000EA76_phys_0_eng_0_engtype_3D
        if (!instanceName.StartsWith("pid_", StringComparison.OrdinalIgnoreCase)) return -1;
        int end = instanceName.IndexOf('_', 4);
        if (end < 0) return -1;
        return int.TryParse(instanceName.AsSpan(4, end - 4), NumberStyles.Integer, CultureInfo.InvariantCulture, out int pid) ? pid : -1;
    }

    private static List<(string Name, double Value)> ReadItems(IntPtr counter)
    {
        var result = new List<(string, double)>();
        uint size = 0;
        uint count = 0;
        uint st = PdhGetFormattedCounterArrayW(counter, PDH_FMT_DOUBLE, ref size, out count, IntPtr.Zero);
        if (st != PDH_MORE_DATA || size == 0) return result;
        IntPtr buffer = Marshal.AllocHGlobal((int)size);
        try
        {
            st = PdhGetFormattedCounterArrayW(counter, PDH_FMT_DOUBLE, ref size, out count, buffer);
            if (st != 0) return result;
            int stride = Marshal.SizeOf<PDH_FMT_COUNTERVALUE_ITEM>();
            for (int i = 0; i < count; i++)
            {
                IntPtr itemPtr = IntPtr.Add(buffer, i * stride);
                var item = Marshal.PtrToStructure<PDH_FMT_COUNTERVALUE_ITEM>(itemPtr);
                string? name = Marshal.PtrToStringUni(item.Name);
                if (string.IsNullOrEmpty(name)) continue;
                if ((item.Value.CStatus & 0xC0000000) != 0) continue; // PDH_CSTATUS_VALID_DATA / NEW_DATA only
                result.Add((name, item.Value.DoubleValue));
            }
        }
        finally { Marshal.FreeHGlobal(buffer); }
        return result;
    }
}
