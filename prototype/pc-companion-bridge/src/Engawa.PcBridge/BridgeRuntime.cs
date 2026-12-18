using System.Net;
using Engawa.PcBridge.Capture;
using Engawa.PcBridge.Diagnostics;
using Engawa.PcBridge.Networking;
using Engawa.PcBridge.Protocol;
using Engawa.PcBridge.Security;

namespace Engawa.PcBridge;

/// <summary>Wires the capture engine, protocol server, metrics and resource sampler together.</summary>
public sealed class BridgeRuntime : IAsyncDisposable
{
    private readonly AppConfig _cfg;
    private readonly CancellationTokenSource _metricsCts = new();
    private Task? _metricsLoop;
    private bool _resourcesStarted;
    private bool _engineStarted;
    private bool _hadPeer;
    private bool _disposed;

    public BridgeServer Server { get; }
    public CaptureEngine Engine { get; }
    public ResourceSampler Resources { get; }
    public AppConfig Config => _cfg.Clone();

    public event Action<string>? Log;
    public event Action? PeerConnectionChanged;
    public event Action<string, string>? EngineStateChanged;

    public BridgeRuntime(AppConfig cfg, string stateDir)
    {
        _cfg = cfg.Clone();
        _cfg.Normalize();
        Server = new BridgeServer(_cfg, stateDir);
        Engine = new CaptureEngine(_cfg, (evt, media, ct) => Server.PublishEventAsync(evt, media, ct));
        Resources = new ResourceSampler();

        Server.Log += m => EmitLog(m);
        Engine.Log += m => EmitLog(m);
        Server.PeerConnected += OnPeerConnected;
        Server.PeerDisconnected += OnPeerDisconnected;
        Server.ControlActionReceived += OnControlAction;
        Engine.StateChanged += (state, reason) =>
        {
            EmitEngineState(state, reason);
            _ = SendCaptureStateAsync();
        };
    }

    private void EmitLog(string message) { try { Log?.Invoke(message); } catch { } }
    private void EmitEngineState(string state, string reason) { try { EngineStateChanged?.Invoke(state, reason); } catch { } }
    private static long NowMs() => DateTimeOffset.UtcNow.ToUnixTimeMilliseconds();

    public void StartCore()
    {
        if (!_resourcesStarted) { Resources.Start(); _resourcesStarted = true; }
        if (!_engineStarted) { Engine.Start(); _engineStarted = true; }
        _metricsLoop ??= Task.Run(() => MetricsLoopAsync(_metricsCts.Token));
    }

    public void StartListening(IPAddress address, int port)
    {
        StartCore();
        Server.Start(address, port);
    }

    public async Task StopListeningAsync()
    {
        await Server.StopAsync().ConfigureAwait(false);
    }

    public PairingInvite CreateInvite(int ttlSeconds = 180) => Server.CreateInvite(ttlSeconds);

    private void OnPeerConnected(PeerConnection peer)
    {
        EmitLog($"接続しました: {peer.ClientName} ({peer.RemoteAddress})");
        if (!_hadPeer)
        {
            _hadPeer = true;
            Resources.Reset();
        }
        Engine.SetPeerConnected(true);
        _ = SendCaptureStateAsync();
        _ = SendMetricsAsync();
        try { PeerConnectionChanged?.Invoke(); } catch { }
    }

    private void OnPeerDisconnected(string reason)
    {
        EmitLog($"接続が切れました ({reason})");
        Engine.SetPeerConnected(false);
        Engine.SetRemotePaused(false);
        try { PeerConnectionChanged?.Invoke(); } catch { }
    }

    private void OnControlAction(string action)
    {
        switch (action)
        {
            case "pause":
                EmitLog("phone requested pause");
                Engine.SetRemotePaused(true);
                break;
            case "resume":
                EmitLog("phone requested resume");
                Engine.SetRemotePaused(false);
                break;
            case "request_frame":
                EmitLog("phone requested one compressed frame");
                Engine.RequestFrame();
                break;
            case "query_status":
                _ = SendCaptureStateAsync();
                _ = SendMetricsAsync();
                break;
        }
    }

    private async Task SendCaptureStateAsync()
    {
        if (!Server.IsPeerConnected) return;
        var snap = Engine.Snapshot();
        await Server.SendControlAsync(new Dictionary<string, object?>
        {
            ["type"] = "capture_state",
            ["state"] = snap.State,
            ["reason"] = snap.StateReason,
            ["paused"] = snap.State is CaptureEngine.StatePaused or CaptureEngine.StatePausedRemote,
            ["session_id"] = snap.SessionId.Length > 0 ? snap.SessionId : null,
            ["consent"] = new Dictionary<string, object?> { ["screen"] = Engine.ConsentScreen, ["audio"] = Engine.ConsentAudio },
            ["ts"] = NowMs(),
        }).ConfigureAwait(false);
    }

    private Dictionary<string, object?> BuildMetricsPayload()
    {
        var cap = Engine.Snapshot();
        var srv = Server.GetStats();
        var res = Resources.Snapshot();
        var budget = Server.Budget.Snapshot();
        return new Dictionary<string, object?>
        {
            ["type"] = "metrics",
            ["ts"] = NowMs(),
            ["session_id"] = cap.SessionId.Length > 0 ? cap.SessionId : null,
            ["state"] = cap.State,
            ["capture"] = new Dictionary<string, object?>
            {
                ["frames_attempted"] = cap.FramesAttempted, ["frames_captured"] = cap.FramesCaptured,
                ["frames_black"] = cap.FramesBlack, ["frames_failed"] = cap.FramesFailed,
                ["capture_fps_actual"] = cap.CaptureFpsActual, ["target_fps_last"] = cap.LastTargetFps,
                ["capture_interval_avg_ms"] = cap.CaptureIntervalAvgMs,
                ["ocr_runs"] = cap.OcrRuns, ["ocr_errors"] = cap.OcrErrors,
                ["onnx_runs"] = cap.OnnxRuns, ["onnx_errors"] = cap.OnnxErrors,
                ["recognition_ms_avg"] = cap.RecognitionMsAvg, ["recognition_ms_p95"] = cap.RecognitionMsP95,
                ["ocr_ms_avg"] = cap.OcrMsAvg, ["onnx_ms_avg"] = cap.OnnxMsAvg,
                ["events_generated"] = cap.EventsGenerated, ["events_accepted"] = cap.EventsAccepted,
                ["events_budget_dropped"] = cap.EventsBudgetDropped, ["media_budget_dropped"] = cap.MediaBudgetDropped,
                ["media_frames_included"] = cap.MediaFramesIncluded,
                ["dedup_suppressed"] = cap.DedupSuppressed, ["rate_limited"] = cap.RateLimited,
                ["change_score_avg"] = cap.ChangeScoreAvg, ["change_score_max"] = cap.ChangeScoreMax,
                ["adaptive_burst_entries"] = cap.AdaptiveBurstEntries, ["adaptive_active_entries"] = cap.AdaptiveActiveEntries,
            },
            ["budget"] = new Dictionary<string, object?>
            {
                ["capacity_bytes_per_minute"] = budget.CapacityBytes, ["tokens_remaining_bytes"] = budget.TokensRemainingBytes,
                ["spent_bytes_total"] = budget.SpentBytesTotal, ["dropped_events"] = budget.DroppedEvents, ["dropped_media"] = budget.DroppedMedia,
            },
            ["resources"] = new Dictionary<string, object?>
            {
                ["bridge_cpu_pct_one_core"] = res.BridgeCpuAvgPctOneCore, ["bridge_cpu_pct_all_cores"] = res.BridgeCpuAvgPctAllCores,
                ["bridge_ram_mb"] = res.BridgeRamAvgMb, ["bridge_ram_peak_mb"] = res.BridgeRamPeakMb,
                ["system_ram_used_pct"] = res.SystemRamUsedPct,
            },
            ["pending_events"] = srv.PendingEvents,
        };
    }

    private async Task SendMetricsAsync()
    {
        if (!Server.IsPeerConnected) return;
        await Server.SendControlAsync(BuildMetricsPayload()).ConfigureAwait(false);
    }

    private async Task MetricsLoopAsync(CancellationToken ct)
    {
        try
        {
            while (!ct.IsCancellationRequested)
            {
                await Task.Delay(2000, ct).ConfigureAwait(false);
                if (Server.IsPeerConnected) await SendMetricsAsync().ConfigureAwait(false);
            }
        }
        catch (OperationCanceledException) { }
    }

    public object BuildSummary(string? note = null)
    {
        var cap = Engine.Snapshot();
        var srv = Server.GetStats();
        var res = Resources.Snapshot();
        var budget = Server.Budget.Snapshot();
        return new
        {
            note,
            generated_at_ms = NowMs(),
            server = new
            {
                listening = Server.IsListening,
                bound_address = Server.BoundAddress?.ToString(),
                port = Server.ActualPort,
                connected_seconds = srv.ConnectedSeconds,
                outbound_raw_bytes = srv.OutboundRawBytes,
                outbound_payload_bytes = srv.OutboundPayloadBytes,
                inbound_raw_bytes = srv.InboundRawBytes,
                inbound_payload_bytes = srv.InboundPayloadBytes,
                events_sent = srv.EventsSent,
                events_replayed = srv.EventsReplayed,
                pending_events = srv.PendingEvents,
                last_rtt_ms = srv.LastRttMs,
                last_clock_offset_ms = srv.LastClockOffsetMs,
                media_frames_sent = srv.MediaFramesSent,
                budget_capacity_bytes = budget.CapacityBytes,
                budget_spent_bytes_total = budget.SpentBytesTotal,
                budget_dropped_events = budget.DroppedEvents,
                budget_dropped_media = budget.DroppedMedia,
            },
            capture = new
            {
                state = cap.State, state_reason = cap.StateReason, target_app = cap.TargetApp,
                mode = cap.Mode, fps_mode = cap.FpsMode, session_id = cap.SessionId,
                observing_seconds = cap.ObservingSecondsTotal,
                frames_attempted = cap.FramesAttempted, frames_captured = cap.FramesCaptured,
                frames_black = cap.FramesBlack, frames_failed = cap.FramesFailed,
                capture_fps_actual = cap.CaptureFpsActual, target_fps_last = cap.LastTargetFps,
                capture_interval_avg_ms = cap.CaptureIntervalAvgMs,
                ocr_runs = cap.OcrRuns, ocr_errors = cap.OcrErrors, ocr_engine = cap.OcrEngine,
                onnx_runs = cap.OnnxRuns, onnx_errors = cap.OnnxErrors, onnx_available = cap.OnnxAvailable == 1, onnx_model_version = cap.OnnxModelVersion,
                audio_running = cap.AudioRunning, audio_events = cap.AudioEvents, audio_error = cap.AudioError,
                events_generated = cap.EventsGenerated, events_accepted = cap.EventsAccepted,
                events_budget_dropped = cap.EventsBudgetDropped, media_budget_dropped = cap.MediaBudgetDropped,
                media_frames_included = cap.MediaFramesIncluded, media_encode_skipped = cap.MediaEncodeSkipped,
                dedup_suppressed = cap.DedupSuppressed, rate_limited = cap.RateLimited,
                change_score_avg = cap.ChangeScoreAvg, change_score_max = cap.ChangeScoreMax,
                adaptive_burst_entries = cap.AdaptiveBurstEntries, adaptive_active_entries = cap.AdaptiveActiveEntries,
                capture_ms_avg = cap.CaptureMsAvg, diff_ms_avg = cap.DiffMsAvg,
                ocr_ms_avg = cap.OcrMsAvg, ocr_ms_p95 = cap.OcrMsP95,
                onnx_ms_avg = cap.OnnxMsAvg, onnx_ms_p95 = cap.OnnxMsP95,
                recognition_ms_avg = cap.RecognitionMsAvg, recognition_ms_p95 = cap.RecognitionMsP95,
                recognition_ms_last = cap.RecognitionMsLast,
            },
            resources = new
            {
                bridge_cpu_avg_pct_one_core = res.BridgeCpuAvgPctOneCore,
                bridge_cpu_avg_pct_all_cores = res.BridgeCpuAvgPctAllCores,
                bridge_cpu_last_pct_one_core = res.BridgeCpuLastPctOneCore,
                bridge_ram_avg_mb = res.BridgeRamAvgMb, bridge_ram_peak_mb = res.BridgeRamPeakMb,
                bridge_ram_last_mb = res.BridgeRamLastMb, bridge_private_last_mb = res.BridgePrivateLastMb,
                system_ram_total_mb = res.SystemRamTotalMb, system_ram_used_mb = res.SystemRamUsedMb,
                system_ram_used_pct = res.SystemRamUsedPct, sample_seconds = res.SampleSeconds,
                sample_count = res.SampleCount, logical_processors = res.LogicalProcessors,
            },
        };
    }

    public async ValueTask DisposeAsync()
    {
        if (_disposed) return;
        _disposed = true;
        try { _metricsCts.Cancel(); } catch { }
        if (_metricsLoop != null) { try { await Task.WhenAny(_metricsLoop, Task.Delay(800)).ConfigureAwait(false); } catch { } }
        await Engine.DisposeAsync().ConfigureAwait(false);
        await Server.DisposeAsync().ConfigureAwait(false);
        Resources.Dispose();
        _metricsCts.Dispose();
    }
}
