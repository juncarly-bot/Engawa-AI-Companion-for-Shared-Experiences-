using System.Text.Json;
using System.Text.Json.Serialization;
using Engawa.PcBridge.Util;

namespace Engawa.PcBridge;

/// <summary>User-editable settings (never stores consent flags or credentials).</summary>
public sealed class AppConfig
{
    [JsonPropertyName("listen_address")] public string ListenAddress { get; set; } = "127.0.0.1";
    [JsonPropertyName("port")] public int Port { get; set; } = 47653;
    [JsonPropertyName("server_name")] public string ServerName { get; set; } = "Engawa PC";

    [JsonPropertyName("mode")] public string Mode { get; set; } = "A";                 // A | B | C
    [JsonPropertyName("fps_mode")] public string FpsMode { get; set; } = "adaptive";    // 0.5 | 1 | 2 | 5 | adaptive
    [JsonPropertyName("max_capture_width")] public int MaxCaptureWidth { get; set; } = 1280;
    [JsonPropertyName("enable_ocr")] public bool EnableOcr { get; set; } = true;
    [JsonPropertyName("preferred_ocr_language")] public string PreferredOcrLanguage { get; set; } = "ja";
    [JsonPropertyName("onnx_model_directory")] public string OnnxModelDirectory { get; set; } = "";
    [JsonPropertyName("onnx_model_file")] public string OnnxModelFile { get; set; } = "s6_game_hud_cnn.onnx";

    [JsonPropertyName("max_bytes_per_minute")] public long MaxBytesPerMinute { get; set; } = 1_000_000;
    [JsonPropertyName("max_media_frame_bytes")] public int MaxMediaFrameBytes { get; set; } = 220_000;
    [JsonPropertyName("media_min_interval_ms")] public int MediaMinIntervalMs { get; set; } = 1500;
    [JsonPropertyName("ocr_min_interval_ms")] public int OcrMinIntervalMs { get; set; } = 450;
    [JsonPropertyName("send_window_title")] public bool SendWindowTitle { get; set; } = false;

    [JsonPropertyName("pixel_event_score")] public double PixelEventScore { get; set; } = 0.04;
    [JsonPropertyName("significant_score")] public double SignificantScore { get; set; } = 0.10;
    [JsonPropertyName("high_score")] public double HighScore { get; set; } = 0.14;
    [JsonPropertyName("adaptive_burst_ms")] public int AdaptiveBurstMs { get; set; } = 1200;
    [JsonPropertyName("adaptive_active_ms")] public int AdaptiveActiveMs { get; set; } = 4000;
    [JsonPropertyName("max_events_per_second")] public int MaxEventsPerSecond { get; set; } = 8;

    [JsonPropertyName("audio_activity_threshold_db")] public double AudioActivityThresholdDb { get; set; } = -40.0;
    [JsonPropertyName("audio_silence_threshold_db")] public double AudioSilenceThresholdDb { get; set; } = -52.0;

    [JsonPropertyName("server_ping_interval_ms")] public int ServerPingIntervalMs { get; set; } = 3000;
    [JsonPropertyName("pending_event_capacity")] public int PendingEventCapacity { get; set; } = 64;
    [JsonPropertyName("pending_event_ttl_ms")] public long PendingEventTtlMs { get; set; } = 60_000;

    [JsonPropertyName("extra_blocked_processes")] public List<string> ExtraBlockedProcesses { get; set; } = new();
    [JsonPropertyName("extra_blocked_title_keywords")] public List<string> ExtraBlockedTitleKeywords { get; set; } = new();

    [JsonIgnore] public static string DefaultStateDir => Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "EngawaPcBridge");
    [JsonIgnore] public static string DefaultConfigPath => Path.Combine(DefaultStateDir, "config.json");

    public void Normalize()
    {
        Mode = (Mode ?? "A").Trim().ToUpperInvariant();
        if (Mode is not ("A" or "B" or "C")) Mode = "A";
        FpsMode = (FpsMode ?? "adaptive").Trim().ToLowerInvariant();
        if (FpsMode is not ("0.5" or "1" or "2" or "5" or "adaptive")) FpsMode = "adaptive";
        if (Port is < 1024 or > 65535) Port = 47653;
        MaxCaptureWidth = Math.Clamp(MaxCaptureWidth, 320, 2560);
        MaxBytesPerMinute = Math.Clamp(MaxBytesPerMinute, 1_000, 100_000_000);
        MaxMediaFrameBytes = Math.Clamp(MaxMediaFrameBytes, 8_000, 450_000);
        MediaMinIntervalMs = Math.Clamp(MediaMinIntervalMs, 250, 60_000);
        OcrMinIntervalMs = Math.Clamp(OcrMinIntervalMs, 0, 10_000);
        OcrMinIntervalMs = Math.Max(OcrMinIntervalMs, 0);
        MaxEventsPerSecond = Math.Clamp(MaxEventsPerSecond, 1, 50);
        AdaptiveBurstMs = Math.Clamp(AdaptiveBurstMs, 300, 10_000);
        AdaptiveActiveMs = Math.Clamp(AdaptiveActiveMs, AdaptiveBurstMs, 60_000);
        PixelEventScore = Math.Clamp(PixelEventScore, 0.001, 1.0);
        SignificantScore = Math.Clamp(SignificantScore, PixelEventScore, 1.0);
        HighScore = Math.Clamp(HighScore, SignificantScore, 1.0);
        ServerPingIntervalMs = Math.Clamp(ServerPingIntervalMs, 1000, 60_000);
        PendingEventCapacity = Math.Clamp(PendingEventCapacity, 4, 512);
        PendingEventTtlMs = Math.Clamp(PendingEventTtlMs, 5_000, 600_000);
        ExtraBlockedProcesses ??= new();
        ExtraBlockedTitleKeywords ??= new();
        if (string.IsNullOrWhiteSpace(ServerName)) ServerName = "Engawa PC";
        if (string.IsNullOrWhiteSpace(ListenAddress)) ListenAddress = "127.0.0.1";
    }

    public AppConfig Clone()
    {
        var copy = (AppConfig)MemberwiseClone();
        copy.ExtraBlockedProcesses = new List<string>(ExtraBlockedProcesses ?? new());
        copy.ExtraBlockedTitleKeywords = new List<string>(ExtraBlockedTitleKeywords ?? new());
        return copy;
    }

    public static AppConfig Load(string? path = null)
    {
        try
        {
            path ??= DefaultConfigPath;
            if (File.Exists(path))
            {
                var cfg = JsonSerializer.Deserialize<AppConfig>(File.ReadAllText(path), JsonDefaults.Wire) ?? new AppConfig();
                cfg.Normalize();
                return cfg;
            }
        }
        catch { /* fall back to safe defaults */ }
        var defaults = new AppConfig();
        defaults.Normalize();
        return defaults;
    }

    public void Save(string? path = null)
    {
        try
        {
            path ??= DefaultConfigPath;
            Directory.CreateDirectory(Path.GetDirectoryName(path)!);
            string tmp = path + ".tmp";
            File.WriteAllText(tmp, JsonSerializer.Serialize(this, JsonDefaults.Pretty));
            File.Move(tmp, path, overwrite: true);
        }
        catch { /* settings persistence is best-effort */ }
    }
}
