using System.Net;
using System.Text;
using System.Text.Json;
using Engawa.PcBridge.Capture;
using Engawa.PcBridge.Util;

namespace Engawa.PcBridge;

internal sealed class HeadlessOptions
{
    public string ListenAddress { get; set; } = "127.0.0.1";
    public int Port { get; set; } = 47653;
    public string? TargetTitle { get; set; }
    public string? TargetProcess { get; set; }
    public string? Mode { get; set; }
    public string? FpsMode { get; set; }
    public bool ConsentScreen { get; set; }
    public bool ConsentAudio { get; set; }
    public double DurationSeconds { get; set; } = 0;
    public double ConnectTimeoutSeconds { get; set; } = 30;
    public string? InviteOut { get; set; }
    public string? SummaryOut { get; set; }
    public string? LogOut { get; set; }
    public string? StateDir { get; set; }
    public string? ConfigPath { get; set; }
    public string? ModelDir { get; set; }
    public string? ModelFile { get; set; }
    public string? OcrFlag { get; set; }
    public long? MaxBytesPerMinute { get; set; }
    public int? MaxCaptureWidth { get; set; }
    public int? MaxMediaFrameBytes { get; set; }
    public int? MediaMinIntervalMs { get; set; }
    public int? OcrMinIntervalMs { get; set; }
    public long? PendingTtlMs { get; set; }
    public int? PendingCapacity { get; set; }
    public int? ServerPingIntervalMs { get; set; }
    public int? AdaptiveBurstMs { get; set; }
    public int? AdaptiveActiveMs { get; set; }
}

internal static class HeadlessRunner
{
    public static async Task<int> RunAsync(HeadlessOptions opt)
    {
        var cfg = AppConfig.Load(opt.ConfigPath);
        cfg.ListenAddress = opt.ListenAddress;
        cfg.Port = opt.Port;
        if (!string.IsNullOrEmpty(opt.Mode)) cfg.Mode = opt.Mode;
        if (!string.IsNullOrEmpty(opt.FpsMode)) cfg.FpsMode = opt.FpsMode;
        if (opt.ModelDir != null) cfg.OnnxModelDirectory = opt.ModelDir;
        if (opt.ModelFile != null) cfg.OnnxModelFile = opt.ModelFile;
        if (opt.OcrFlag != null) cfg.EnableOcr = ParseBool(opt.OcrFlag);
        if (opt.MaxBytesPerMinute.HasValue) cfg.MaxBytesPerMinute = opt.MaxBytesPerMinute.Value;
        if (opt.MaxCaptureWidth.HasValue) cfg.MaxCaptureWidth = opt.MaxCaptureWidth.Value;
        if (opt.MaxMediaFrameBytes.HasValue) cfg.MaxMediaFrameBytes = opt.MaxMediaFrameBytes.Value;
        if (opt.MediaMinIntervalMs.HasValue) cfg.MediaMinIntervalMs = opt.MediaMinIntervalMs.Value;
        if (opt.OcrMinIntervalMs.HasValue) cfg.OcrMinIntervalMs = opt.OcrMinIntervalMs.Value;
        if (opt.PendingTtlMs.HasValue) cfg.PendingEventTtlMs = opt.PendingTtlMs.Value;
        if (opt.PendingCapacity.HasValue) cfg.PendingEventCapacity = opt.PendingCapacity.Value;
        if (opt.ServerPingIntervalMs.HasValue) cfg.ServerPingIntervalMs = opt.ServerPingIntervalMs.Value;
        if (opt.AdaptiveBurstMs.HasValue) cfg.AdaptiveBurstMs = opt.AdaptiveBurstMs.Value;
        if (opt.AdaptiveActiveMs.HasValue) cfg.AdaptiveActiveMs = opt.AdaptiveActiveMs.Value;
        cfg.Normalize();

        string stateDir = opt.StateDir ?? Path.Combine(Path.GetTempPath(), "engawa-pc-bridge-headless-" + Environment.ProcessId);
        Directory.CreateDirectory(stateDir);
        if (!IPAddress.TryParse(cfg.ListenAddress, out var listenIp))
        {
            WriteLog(opt, "invalid --listen address");
            return 2;
        }
        if (string.IsNullOrWhiteSpace(opt.TargetTitle))
        {
            WriteLog(opt, "--target <title substring> is required in headless mode");
            return 2;
        }

        var logGate = new object();
        var runtime = new BridgeRuntime(cfg, stateDir);
        runtime.Log += msg =>
        {
            string line = $"[{DateTimeOffset.Now:HH:mm:ss.fff}] {msg}";
            lock (logGate) WriteLog(opt, line);
        };

        // Remove stale invite file before listening.
        if (!string.IsNullOrEmpty(opt.InviteOut))
        {
            try { if (File.Exists(opt.InviteOut)) File.Delete(opt.InviteOut); } catch { }
        }

        string? exitReason = null;
        string summaryNote = "";
        int exitCode = 0;
        using var cts = new CancellationTokenSource();
        Console.CancelKeyPress += (_, e) => { e.Cancel = true; cts.Cancel(); };

        object? summary = null;
        try
        {
            runtime.StartCore();
            runtime.Engine.SetTarget(TargetSelector.ForTitle(opt.TargetTitle!, opt.TargetProcess));
            // Explicit consent omitted in CLI: engine stays in awaiting_consent and never captures.
            if (opt.ConsentScreen) runtime.Engine.SetConsent(true, opt.ConsentAudio);

            runtime.StartListening(listenIp, cfg.Port);
            var invite = runtime.CreateInvite(300);
            if (!string.IsNullOrEmpty(opt.InviteOut))
            {
                WriteJsonAtomic(opt.InviteOut, invite);
            }

            var firstAuth = new TaskCompletionSource<bool>(TaskCreationOptions.RunContinuationsAsynchronously);
            runtime.PeerConnectionChanged += () =>
            {
                if (runtime.Server.IsPeerConnected) firstAuth.TrySetResult(true);
            };
            if (runtime.Server.IsPeerConnected) firstAuth.TrySetResult(true);

            // Log invitation availability without leaking the secret.
            WriteLog(opt, $"listening={listenIp}:{runtime.Server.ActualPort} state_dir={stateDir} mode={cfg.Mode} fps={cfg.FpsMode} consent_screen={opt.ConsentScreen} consent_audio={opt.ConsentAudio}");

            bool connected;
            try
            {
                connected = await firstAuth.Task.WaitAsync(TimeSpan.FromSeconds(Math.Max(1, opt.ConnectTimeoutSeconds)), cts.Token).ConfigureAwait(false);
            }
            catch (TimeoutException) { connected = false; }
            catch (OperationCanceledException) { connected = false; exitReason = "cancelled"; }

            if (connected)
            {
                if (opt.DurationSeconds > 0)
                {
                    try
                    {
                        await Task.Delay(TimeSpan.FromSeconds(opt.DurationSeconds), cts.Token).ConfigureAwait(false);
                        exitReason ??= "duration_elapsed";
                    }
                    catch (OperationCanceledException) { exitReason ??= "cancelled"; }
                }
                else
                {
                    try { await Task.Delay(Timeout.Infinite, cts.Token).ConfigureAwait(false); }
                    catch (OperationCanceledException) { exitReason ??= "cancelled"; }
                }
            }
            else
            {
                exitCode = exitReason == "cancelled" ? 0 : 3;
                exitReason ??= "connect_timeout";
            }
        }
        catch (Exception ex)
        {
            WriteLog(opt, "headless fatal: " + ex.GetType().Name + ": " + ex.Message);
            summaryNote = "fatal_error:" + ex.GetType().Name;
            exitCode = 1;
            exitReason ??= "fatal_error";
        }

        try
        {
            summary = runtime.BuildSummary(opt.ConsentScreen ? (summaryNote.Length > 0 ? summaryNote : exitReason) : "consent_not_granted");
        }
        catch { }
        try { await runtime.DisposeAsync().ConfigureAwait(false); } catch { }

        if (!string.IsNullOrEmpty(opt.InviteOut))
        {
            try { if (File.Exists(opt.InviteOut)) File.Delete(opt.InviteOut); } catch { }
        }
        if (summary != null)
        {
            var wrapper = new Dictionary<string, object?>
            {
                ["exit_reason"] = exitReason ?? "unknown",
                ["exit_code"] = exitCode,
                ["target_title_substring"] = opt.TargetTitle,
                ["consent_screen"] = opt.ConsentScreen,
                ["consent_audio"] = opt.ConsentAudio,
                ["requested_duration_seconds"] = opt.DurationSeconds,
                ["summary"] = summary,
            };
            string json = JsonSerializer.Serialize(wrapper, JsonDefaults.Pretty);
            if (!string.IsNullOrEmpty(opt.SummaryOut))
            {
                try { WriteTextAtomic(opt.SummaryOut, json); } catch { }
            }
            WriteLog(opt, $"exit reason={exitReason} code={exitCode}");
        }
        return exitCode;
    }

    private static bool ParseBool(string s) => s.Trim().ToLowerInvariant() is "1" or "true" or "yes" or "on";

    private static void WriteLog(HeadlessOptions opt, string line)
    {
        try { Console.Error.WriteLine(line); } catch { }
        if (string.IsNullOrEmpty(opt.LogOut)) return;
        try
        {
            // Avoid logging secrets accidentally: this method only receives internal log lines.
            File.AppendAllText(opt.LogOut, line + Environment.NewLine, Encoding.UTF8);
        }
        catch { }
    }

    internal static void WriteJsonAtomic(string path, object value)
        => WriteTextAtomic(path, JsonSerializer.Serialize(value, JsonDefaults.Pretty));

    internal static void WriteTextAtomic(string path, string text)
    {
        string? dir = Path.GetDirectoryName(Path.GetFullPath(path));
        if (!string.IsNullOrEmpty(dir)) Directory.CreateDirectory(dir);
        string tmp = path + ".tmp-" + Environment.ProcessId;
        File.WriteAllText(tmp, text, new UTF8Encoding(false));
        File.Move(tmp, path, overwrite: true);
    }
}
