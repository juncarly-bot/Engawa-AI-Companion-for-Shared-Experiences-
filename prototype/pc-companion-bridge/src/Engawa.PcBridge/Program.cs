using System.Globalization;
using System.Text;
using System.Text.Json;
using Engawa.PcBridge.Capture;
using Engawa.PcBridge.Security;
using Engawa.PcBridge.Util;

namespace Engawa.PcBridge;

internal static class Program
{
    [STAThread]
    public static int Main(string[] args)
    {
        string command = args.Length > 0 && !args[0].StartsWith("--", StringComparison.Ordinal) ? args[0].ToLowerInvariant() : "ui";
        string[] rest = args.Length > 0 && !args[0].StartsWith("--", StringComparison.Ordinal) ? args.Skip(1).ToArray() : args;
        try
        {
            switch (command)
            {
                case "headless":
                    return RunHeadless(rest).GetAwaiter().GetResult();
                case "windows":
                    return RunWindows(rest);
                case "help":
                case "--help":
                case "-h":
                    PrintHelp();
                    return 0;
                case "ui":
                default:
                    ApplicationConfiguration.Initialize();
                    return RunUi(rest);
            }
        }
        catch (Exception ex)
        {
            TryWriteError("fatal: " + ex.GetType().Name + ": " + ex.Message);
            if (command == "ui")
            {
                try { MessageBox.Show("起動に失敗しました: " + ex.Message, "Engawa PC Companion Bridge", MessageBoxButtons.OK, MessageBoxIcon.Error); } catch { }
            }
            return 1;
        }
    }

    private static int RunUi(string[] args)
    {
        var map = ParseArgs(args);
        string stateDir = map.TryGetValue("state-dir", out var sd) && !string.IsNullOrWhiteSpace(sd)
            ? sd! : AppConfig.DefaultStateDir;
        string configPath = map.TryGetValue("config", out var cp) && !string.IsNullOrWhiteSpace(cp) ? cp! : Path.Combine(stateDir, "config.json");
        string? screenshot = map.TryGetValue("screenshot", out var ss) ? ss : null;
        var cfg = AppConfig.Load(configPath);
        Application.SetHighDpiMode(HighDpiMode.PerMonitorV2);
        Application.EnableVisualStyles();
        Application.SetCompatibleTextRenderingDefault(false);
        using var form = new MainForm(cfg, stateDir, configPath, screenshot);
        Application.Run(form);
        return 0;
    }

    private static async Task<int> RunHeadless(string[] args)
    {
        var map = ParseArgs(args);
        var o = new HeadlessOptions();
        string? Get(string key) => map.TryGetValue(key, out var v) ? v : null;
        bool Has(string key) => map.ContainsKey(key);
        if (Get("listen") is string listen) o.ListenAddress = listen;
        if (Get("port") is string port && int.TryParse(port, out int p)) o.Port = p;
        o.TargetTitle = Get("target");
        o.TargetProcess = Get("target-process");
        o.Mode = Get("mode");
        o.FpsMode = Get("fps");
        o.ConsentScreen = Has("consent-screen");
        o.ConsentAudio = Has("consent-audio");
        if (Get("duration") is string dur && double.TryParse(dur, NumberStyles.Float, CultureInfo.InvariantCulture, out double d)) o.DurationSeconds = d;
        if (Get("connect-timeout") is string ct && double.TryParse(ct, NumberStyles.Float, CultureInfo.InvariantCulture, out double ctv)) o.ConnectTimeoutSeconds = ctv;
        o.InviteOut = Get("invite-out");
        o.SummaryOut = Get("summary-out");
        o.LogOut = Get("log-out");
        o.StateDir = Get("state-dir");
        o.ConfigPath = Get("config");
        o.ModelDir = Get("model-dir");
        o.ModelFile = Get("model-file");
        o.OcrFlag = Get("ocr");
        if (Get("max-bytes-per-minute") is string bpm && long.TryParse(bpm, out long b)) o.MaxBytesPerMinute = b;
        if (Get("max-capture-width") is string mcw && int.TryParse(mcw, out int mcwi)) o.MaxCaptureWidth = mcwi;
        if (Get("max-media-frame-bytes") is string mmfb && int.TryParse(mmfb, out int mmfbi)) o.MaxMediaFrameBytes = mmfbi;
        if (Get("media-min-interval-ms") is string mmi && int.TryParse(mmi, out int mmii)) o.MediaMinIntervalMs = mmii;
        if (Get("ocr-min-interval-ms") is string omi && int.TryParse(omi, out int omii)) o.OcrMinIntervalMs = omii;
        if (Get("pending-ttl-ms") is string pttl && long.TryParse(pttl, out long ptl)) o.PendingTtlMs = ptl;
        if (Get("pending-capacity") is string pcap && int.TryParse(pcap, out int pcp)) o.PendingCapacity = pcp;
        if (Get("server-ping-interval-ms") is string spi && int.TryParse(spi, out int spii)) o.ServerPingIntervalMs = spii;
        if (Get("adaptive-burst-ms") is string ab && int.TryParse(ab, out int abi)) o.AdaptiveBurstMs = abi;
        if (Get("adaptive-active-ms") is string aa && int.TryParse(aa, out int aai)) o.AdaptiveActiveMs = aai;
        return await HeadlessRunner.RunAsync(o).ConfigureAwait(false);
    }

    private static int RunWindows(string[] args)
    {
        var map = ParseArgs(args);
        var cfg = AppConfig.Load();
        var policy = new SensitiveContentPolicy(cfg.ExtraBlockedProcesses, cfg.ExtraBlockedTitleKeywords);
        var wins = WindowEnumerator.ListObservableWindows(policy, Environment.ProcessId)
            .Select(w => new Dictionary<string, object?>
            {
                ["handle"] = w.Handle.ToInt64(), ["title"] = w.Title, ["pid"] = w.ProcessId, ["process"] = w.ProcessName,
                ["blocked"] = w.IsBlocked, ["block_reason"] = w.BlockReason,
            }).ToList();
        string json = JsonSerializer.Serialize(new Dictionary<string, object?> { ["windows"] = wins, ["ocr_languages"] = Ocr.WindowsOcrService.DescribeAvailableLanguages() }, JsonDefaults.Pretty);
        if (map.TryGetValue("out", out var outPath) && !string.IsNullOrWhiteSpace(outPath)) HeadlessRunner.WriteTextAtomic(outPath!, json);
        TryWriteOut(json);
        return 0;
    }

    private static Dictionary<string, string?> ParseArgs(string[] args)
    {
        var map = new Dictionary<string, string?>(StringComparer.OrdinalIgnoreCase);
        for (int i = 0; i < args.Length; i++)
        {
            string a = args[i];
            if (!a.StartsWith("--", StringComparison.Ordinal)) continue;
            string key = a[2..];
            string? value = null;
            int eq = key.IndexOf('=');
            if (eq >= 0) { value = key[(eq + 1)..]; key = key[..eq]; }
            else if (i + 1 < args.Length && !args[i + 1].StartsWith("--", StringComparison.Ordinal)) { value = args[++i]; }
            else value = "true";
            map[key] = value;
        }
        return map;
    }

    private static void PrintHelp()
    {
        string help = """
Engawa PC Companion Bridge (independent prototype)

  Engawa.PcBridge.exe                 Launch the Windows control panel (explicit consent required)
  Engawa.PcBridge.exe headless ...    Run without UI for verification / benchmarks
  Engawa.PcBridge.exe windows         List observable top-level windows (JSON)

Headless options:
  --listen <private-or-loopback-ip>   Bind address (default 127.0.0.1; public/wildcard rejected)
  --port <port>                       TCP port (default 47653, 0 = ephemeral)
  --target <title substring>          Target window (case-insensitive substring)
  --target-process <name>             Optional process name filter
  --mode A|B|C                        A: lightweight events, B: compressed frames, C: ONNX structured
  --fps 0.5|1|2|5|adaptive            Observation cadence
  --consent-screen                    Explicit screen observation consent (required for capture)
  --consent-audio                     Also observe loopback audio level (requires --consent-screen)
  --duration <seconds>                Run this long after first authentication
  --connect-timeout <seconds>         Exit if no client authenticates in time
  --invite-out <path>                 Write the one-time invite JSON (deleted on exit)
  --summary-out <path>                Write final metrics JSON
  --log-out <path>                    Append diagnostic log lines
  --state-dir <dir>                   Paired-client registry / state directory
  --model-dir <dir>                   Folder with s6_game_hud_cnn.onnx for mode C
  --max-bytes-per-minute <n>          Outbound content budget (events + media)
  --max-capture-width <px>            Downscale captured window before recognition
  --ocr true|false                    Enable/disable OCR in modes A/C (mode B always offloads)
""";
        TryWriteOut(help);
    }

    private static void TryWriteOut(string text)
    {
        try { Console.Out.WriteLine(text); } catch { }
    }

    private static void TryWriteError(string text)
    {
        try { Console.Error.WriteLine(text); } catch { }
    }
}
