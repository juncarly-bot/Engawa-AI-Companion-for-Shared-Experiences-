using System.Diagnostics;
using System.Text;
using Engawa.PcBridge.Security;

namespace Engawa.PcBridge.Capture;

public sealed class WindowInfo
{
    public IntPtr Handle { get; init; }
    public string Title { get; init; } = "";
    public int ProcessId { get; init; }
    public string ProcessName { get; init; } = "";
    public string? BlockReason { get; init; }
    public bool IsBlocked => BlockReason != null;
    public string DisplayName => IsBlocked
        ? $"[除外] {ProcessName} — {Truncate(Title, 50)}"
        : $"{ProcessName} — {Truncate(Title, 70)}";

    public string StableProcessKey
    {
        get { string p = ProcessName.ToLowerInvariant(); return p.EndsWith(".exe") ? p[..^4] : p; }
    }

    private static string Truncate(string s, int max) => s.Length <= max ? s : s[..(max - 1)] + "…";
}

public sealed class TargetSelector
{
    public long HandleValue { get; set; }
    public string? TitleContains { get; set; }
    public string? ProcessName { get; set; }

    public static TargetSelector ForWindow(WindowInfo w) => new()
    {
        HandleValue = w.Handle.ToInt64(),
        ProcessName = w.ProcessName,
    };

    public static TargetSelector ForTitle(string titleContains, string? processName = null) => new()
    {
        TitleContains = titleContains,
        ProcessName = processName,
    };
}

public static class WindowEnumerator
{
    public static List<WindowInfo> ListObservableWindows(SensitiveContentPolicy policy, int ownPid)
    {
        var results = new List<WindowInfo>();
        var seenHandles = new HashSet<IntPtr>();
        NativeMethods.EnumWindows((hwnd, _) =>
        {
            try
            {
                if (!seenHandles.Add(hwnd)) return true;
                if (!NativeMethods.IsWindowVisible(hwnd) || NativeMethods.IsCloaked(hwnd)) return true;
                int len = NativeMethods.GetWindowTextLength(hwnd);
                if (len <= 0 || len > 2048) return true;
                var sb = new StringBuilder(len + 2);
                NativeMethods.GetWindowText(hwnd, sb, sb.Capacity);
                string title = sb.ToString().Trim();
                if (title.Length == 0) return true;
                if (title is "Program Manager" or "Windows Input Experience" or "Default IME" or "MSCTFIME UI") return true;
                NativeMethods.GetWindowThreadProcessId(hwnd, out uint pid);
                if (pid == 0 || (int)pid == ownPid) return true;
                string proc = GetProcessName((int)pid);
                if (proc is "TextInputHost" or "ShellExperienceHost" or "StartMenuExperienceHost" or "SearchHost") return true;
                if (!NativeMethods.GetWindowRect(hwnd, out var rect) || rect.Width < 100 || rect.Height < 80) return true;
                string? reason = policy.GetBlockReason(proc, title, hwnd);
                results.Add(new WindowInfo { Handle = hwnd, Title = title, ProcessId = (int)pid, ProcessName = proc, BlockReason = reason });
            }
            catch { /* a window can disappear while enumerating */ }
            return true;
        }, IntPtr.Zero);
        return results.OrderByDescending(w => w.IsBlocked == false).ThenBy(w => w.ProcessName, StringComparer.OrdinalIgnoreCase).ThenBy(w => w.Title, StringComparer.OrdinalIgnoreCase).ToList();
    }

    public static WindowInfo? Resolve(TargetSelector selector, SensitiveContentPolicy policy, int ownPid)
    {
        var windows = ListObservableWindows(policy, ownPid);
        if (selector.HandleValue != 0)
        {
            var byHandle = windows.FirstOrDefault(w => w.Handle.ToInt64() == selector.HandleValue);
            if (byHandle != null) return byHandle;
            if (string.IsNullOrEmpty(selector.TitleContains)) return null;
        }
        if (!string.IsNullOrEmpty(selector.TitleContains))
        {
            var matches = windows.Where(w =>
                    w.Title.Contains(selector.TitleContains, StringComparison.OrdinalIgnoreCase) &&
                    (string.IsNullOrEmpty(selector.ProcessName) || w.ProcessName.Equals(selector.ProcessName, StringComparison.OrdinalIgnoreCase)))
                .ToList();
            return matches.FirstOrDefault(w => !w.IsBlocked) ?? matches.FirstOrDefault();
        }
        return null;
    }

    public static string GetProcessName(int pid)
    {
        try
        {
            using var p = Process.GetProcessById(pid);
            return p.ProcessName;
        }
        catch { return $"pid{pid}"; }
    }
}
