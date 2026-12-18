using Engawa.PcBridge.Capture;

namespace Engawa.PcBridge.Security;

/// <summary>
/// Defence-in-depth exclusion rules for credentials, sensitive apps and protected content.
/// This is a blocklist, not a guarantee: users must still select only content they are
/// allowed to share. Known DRM services, password managers, incognito windows, banking /
/// identification keywords and windows with display-affinity protection are excluded.
/// </summary>
public sealed class SensitiveContentPolicy
{
    public static readonly string[] DefaultBlockedProcesses =
    {
        "1password", "bitwarden", "keepass", "keepassxc", "keepassd", "lastpass", "dashlane",
        "nordpass", "roboform", "enpass", "keeper", "protonpass", "authenticator", "credentialuibroker",
        "logonui", "lockapp", "consent", "securityhealthsystray", "securityhealthui",
    };

    public static readonly string[] DefaultBlockedTitleKeywords =
    {
        // Credentials / secrets
        "1password", "bitwarden", "keepass", "lastpass", "dashlane", "nordpass", "password", "passwd",
        "パスワード", "暗証番号", "認証情報", "credential", "secret key", "秘密鍵", "シークレット",
        "incognito", "inprivate", "private browsing", "プライベート ブラウズ", "プライベートブラウズ",
        // Banking / payment / identity
        "銀行", "online banking", "net banking", "口座", "クレジットカード", "credit card", "card information",
        "本人確認", "マイナポータル", "マイナンバー", "mynaportal", "paypay", "証券口座",
        "windows security", "windows セキュリティ", "セキュリティ", "sign-in", "サインイン",
        // DRM / protected streaming services
        "netflix", "disney+", "prime video", "hulu", "unext", "abema", "dazn", "apple tv", "fod", "dmm tv",
        "spotify", "audible", "kindle cloud reader", "ebookjapan", "bookwalker",
    };

    private readonly string[] _blockedProcesses;
    private readonly string[] _blockedTitleKeywords;

    public SensitiveContentPolicy(IEnumerable<string>? extraBlockedProcesses = null, IEnumerable<string>? extraBlockedTitleKeywords = null)
    {
        _blockedProcesses = DefaultBlockedProcesses
            .Concat(extraBlockedProcesses ?? Array.Empty<string>())
            .Where(s => !string.IsNullOrWhiteSpace(s)).Select(s => s.Trim().ToLowerInvariant()).Distinct().ToArray();
        _blockedTitleKeywords = DefaultBlockedTitleKeywords
            .Concat(extraBlockedTitleKeywords ?? Array.Empty<string>())
            .Where(s => !string.IsNullOrWhiteSpace(s)).Select(s => s.Trim().ToLowerInvariant()).Distinct().ToArray();
    }

    public string? GetBlockReason(string processName, string title, IntPtr hwnd)
    {
        string proc = (processName ?? "").ToLowerInvariant();
        if (proc.EndsWith(".exe")) proc = proc[..^4];
        foreach (string p in _blockedProcesses)
            if (proc == p || proc.Contains(p, StringComparison.Ordinal)) return "blocked_process";

        string t = (title ?? "").ToLowerInvariant();
        foreach (string k in _blockedTitleKeywords)
            if (t.Contains(k, StringComparison.Ordinal)) return "blocked_title_keyword";

        if (hwnd != IntPtr.Zero && NativeMethods.IsCaptureExcluded(hwnd)) return "display_affinity_protected";
        return null;
    }

    public bool IsBlocked(string processName, string title, IntPtr hwnd) => GetBlockReason(processName, title, hwnd) != null;

    public static string DescribeReason(string? reason) => reason switch
    {
        "blocked_process" => "除外対象の機密アプリ（パスワード管理・認証・保護ストリーミング等）です",
        "blocked_title_keyword" => "除外対象のキーワード（認証情報・金融・保護コンテンツ等）をタイトルに含みます",
        "display_affinity_protected" => "OS の画面取得保護（Display Affinity）が設定されています",
        _ => "観察可能",
    };
}
