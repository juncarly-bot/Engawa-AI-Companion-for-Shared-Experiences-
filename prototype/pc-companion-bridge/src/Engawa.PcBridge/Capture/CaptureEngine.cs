using System.Diagnostics;
using System.Globalization;
using System.Text;
using Engawa.PcBridge.Audio;
using Engawa.PcBridge.Events;
using Engawa.PcBridge.Networking;
using Engawa.PcBridge.Ocr;
using Engawa.PcBridge.Onnx;
using Engawa.PcBridge.Protocol;
using Engawa.PcBridge.Security;
using Engawa.PcBridge.Util;

namespace Engawa.PcBridge.Capture;

public sealed class CaptureMetricsSnapshot
{
    public string State { get; init; } = "";
    public string StateReason { get; init; } = "";
    public string SessionId { get; init; } = "";
    public string Mode { get; init; } = "A";
    public string FpsMode { get; init; } = "adaptive";
    public string? TargetApp { get; init; }
    public double ObservingSecondsTotal { get; init; }
    public long FramesAttempted { get; init; }
    public long FramesCaptured { get; init; }
    public long FramesBlack { get; init; }
    public long FramesFailed { get; init; }
    public double CaptureFpsActual { get; init; }
    public double LastTargetFps { get; init; }
    public double CaptureIntervalAvgMs { get; init; }
    public long OcrRuns { get; init; }
    public long OcrErrors { get; init; }
    public long OnnxRuns { get; init; }
    public long OnnxErrors { get; init; }
    public long OnnxAvailable { get; init; }
    public string? OnnxModelVersion { get; init; }
    public string? OcrEngine { get; init; }
    public long AudioEvents { get; init; }
    public bool AudioRunning { get; init; }
    public string? AudioError { get; init; }
    public long EventsGenerated { get; init; }
    public long EventsAccepted { get; init; }
    public long EventsBudgetDropped { get; init; }
    public long MediaBudgetDropped { get; init; }
    public long MediaFramesIncluded { get; init; }
    public long MediaEncodeSkipped { get; init; }
    public long DedupSuppressed { get; init; }
    public long RateLimited { get; init; }
    public double ChangeScoreAvg { get; init; }
    public double ChangeScoreMax { get; init; }
    public long AdaptiveBurstEntries { get; init; }
    public long AdaptiveActiveEntries { get; init; }
    public double CaptureMsAvg { get; init; }
    public double DiffMsAvg { get; init; }
    public double OcrMsAvg { get; init; }
    public double OcrMsP95 { get; init; }
    public double OnnxMsAvg { get; init; }
    public double OnnxMsP95 { get; init; }
    public double RecognitionMsAvg { get; init; }
    public double RecognitionMsP95 { get; init; }
    public double RecognitionMsLast { get; init; }
    public double LastOcrMs { get; init; }
}

/// <summary>
/// Supervises observation state and performs the only screen/audio acquisition in the bridge.
/// Acquisition starts only when ALL hold: explicit screen consent, an authenticated peer,
/// not user-paused, not phone-paused, and a valid non-blocked target window.
/// </summary>
public sealed class CaptureEngine : IAsyncDisposable
{
    public const string StateAwaitingConsent = "awaiting_consent";
    public const string StateWaitingForPeer = "waiting_for_peer";
    public const string StatePaused = "paused";
    public const string StatePausedRemote = "paused_remote";
    public const string StateWaitingForTarget = "waiting_for_target";
    public const string StateBlocked = "blocked";
    public const string StateObserving = "observing";
    public const string StateError = "error";

    private const int MaxLatencySamples = 2000;
    private readonly Func<EngawaEvent, BinaryAttachment?, CancellationToken, Task<PublishResult>> _publish;
    private readonly object _cfgGate = new();
    private AppConfig _cfg;
    private SensitiveContentPolicy _policy;

    private readonly object _stateGate = new();
    private TargetSelector? _selector;
    private volatile bool _consentScreen;
    private volatile bool _consentAudio;
    private volatile bool _peerConnected;
    private volatile bool _userPaused;
    private volatile bool _remotePaused;
    private volatile bool _started;
    private volatile bool _disposed;
    private string _currentState = StateAwaitingConsent;
    private string _currentStateReason = "explicit user consent required";
    private CancellationTokenSource? _observationCts;
    private CancellationTokenSource? _lifetimeCts;
    private Task? _supervisor;
    private readonly SemaphoreSlim _stateSignal = new(0, 1);
    private int _signalPending;

    // Engine-lifetime counters
    private readonly object _metricsGate = new();
    private readonly List<double> _captureIntervals = new();
    private readonly List<double> _captureMsSamples = new();
    private readonly List<double> _diffMsSamples = new();
    private readonly List<double> _ocrMsSamples = new();
    private readonly List<double> _onnxMsSamples = new();
    private readonly List<double> _recognitionMsSamples = new();
    private long _framesAttempted, _framesCaptured, _framesBlack, _framesFailed;
    private long _ocrRuns, _ocrErrors, _onnxRuns, _onnxErrors;
    private long _audioEvents, _eventsGenerated, _eventsAccepted, _eventsBudgetDropped, _mediaBudgetDropped, _mediaFramesIncluded, _mediaEncodeSkipped, _dedupSuppressed, _rateLimited;
    private double _observingMsTotal, _lastTargetFps, _lastIntervalMs, _lastRecognitionMs, _lastOcrMs;
    private double _changeScoreSum, _changeScoreMax;
    private long _burstEntries, _activeEntries;
    private Stopwatch? _activeObservationClock;

    // OCR / ONNX
    private readonly object _ocrGate = new();
    private WindowsOcrService? _ocrService;
    private string? _ocrLanguageRequested;
    private HudOnnxModel? _onnx;
    private string? _onnxLoadPath;
    private string? _lastOnnxLogSignature;

    // Session state (written by supervisor/observation loop)
    private readonly object _sessionGate = new();
    private bool _sessionActive;
    private string _sessionId = "";
    private Stopwatch _sessionClock = new();
    private string _sessionAppEntity = "app:unknown";
    private string _sessionProcessName = "";
    private TargetSelector? _sessionSelector;
    private WindowInfo? _sessionWindow;
    private ScaledFrame? _prevGray;
    private bool _firstFrame;
    private string? _lastOcrNormalized;
    private double _lastOcrAtLoopMs;
    private double _lastMediaAtLoopMs;
    private DedupCache _dedup = new();
    private long _frameSeq;
    private int _blackStreak;
    private double _lastBlackLogAtLoopMs = double.MinValue;
    private double _burstUntilLoopMs;
    private double _activeUntilLoopMs;
    private double _lastFailureLogAtLoopMs = double.MinValue;
    private long _frameRequested;

    // Audio
    private readonly object _audioGate = new();
    private LoopbackAudioMonitor? _audioMonitor;
    private bool _audioIsActive;
    private double _audioActiveStartEpochMs;
    private double _lastAudioSummaryEpochMs;
    private string? _audioError;

    public event Action<string, string>? StateChanged;
    public event Action<string>? Log;

    public CaptureEngine(AppConfig cfg, Func<EngawaEvent, BinaryAttachment?, CancellationToken, Task<PublishResult>> publish)
    {
        _cfg = cfg.Clone();
        _cfg.Normalize();
        _policy = CreatePolicy(_cfg);
        _publish = publish;
    }

    public string CurrentState { get { lock (_stateGate) return _currentState; } }
    public string CurrentStateReason { get { lock (_stateGate) return _currentStateReason; } }
    public string? CurrentSessionId { get { lock (_sessionGate) return _sessionActive ? _sessionId : null; } }
    public bool PeerConnected => _peerConnected;
    public bool RemotePaused => _remotePaused;
    public bool UserPaused => _userPaused;
    public bool ConsentScreen => _consentScreen;
    public bool ConsentAudio => _consentAudio;

    private static SensitiveContentPolicy CreatePolicy(AppConfig cfg) => new(cfg.ExtraBlockedProcesses, cfg.ExtraBlockedTitleKeywords);
    private AppConfig ConfigSnapshot() { lock (_cfgGate) return _cfg.Clone(); }
    private SensitiveContentPolicy PolicySnapshot() { lock (_cfgGate) return _policy; }
    private static long NowMs() => DateTimeOffset.UtcNow.ToUnixTimeMilliseconds();
    private void EmitLog(string message) { try { Log?.Invoke(message); } catch { } }

    // ---------------- public control surface ----------------

    public void Start()
    {
        if (_started) return;
        _started = true;
        _lifetimeCts = new CancellationTokenSource();
        _supervisor = Task.Run(() => SupervisorLoopAsync(_lifetimeCts.Token));
    }

    public async Task StopAsync()
    {
        if (!_started) return;
        _started = false;
        try { _lifetimeCts?.Cancel(); } catch { }
        lock (_stateGate) { try { _observationCts?.Cancel(); } catch { } }
        if (_supervisor != null)
        {
            try { await Task.WhenAny(_supervisor, Task.Delay(2000)).ConfigureAwait(false); } catch { }
        }
        _supervisor = null;
        _lifetimeCts?.Dispose();
        _lifetimeCts = null;
        StopAudio();
        DisposeModels();
    }

    public void SetConsent(bool screen, bool audio)
    {
        if (audio && !screen)
            throw new ArgumentException("screen consent is required before audio observation can be enabled");
        _consentScreen = screen;
        _consentAudio = screen && audio;
        if (!screen) _consentAudio = false;
        if (!screen) { _remotePaused = false; _userPaused = false; }
        EmitLog(screen ? $"consent granted: screen=yes audio={(audio ? "yes" : "no")}" : "consent revoked / observation stopped");
        SignalChange();
    }

    public void SetTarget(TargetSelector? selector)
    {
        lock (_stateGate) { _selector = selector; }
        SignalChange();
    }

    public void SetPeerConnected(bool connected)
    {
        _peerConnected = connected;
        SignalChange();
    }

    public void SetUserPaused(bool paused)
    {
        _userPaused = paused;
        EmitLog(paused ? "observation paused by user" : "observation resumed by user");
        SignalChange();
    }

    public void SetRemotePaused(bool paused)
    {
        _remotePaused = paused;
        EmitLog(paused ? "observation paused by phone request" : "phone pause cleared");
        SignalChange();
    }

    public void RequestFrame() => Interlocked.Exchange(ref _frameRequested, 1);

    public void UpdateConfig(AppConfig cfg)
    {
        cfg = cfg.Clone();
        cfg.Normalize();
        lock (_cfgGate)
        {
            bool languageChanged = _cfg.PreferredOcrLanguage != cfg.PreferredOcrLanguage;
            _cfg = cfg;
            _policy = CreatePolicy(cfg);
            if (languageChanged) { lock (_ocrGate) { _ocrService = null; _ocrLanguageRequested = null; } }
        }
        SignalChange();
    }

    private void SignalChange()
    {
        lock (_stateGate) { try { _observationCts?.Cancel(); } catch { } }
        if (Interlocked.Exchange(ref _signalPending, 1) == 0)
        {
            try { _stateSignal.Release(); } catch { }
        }
    }

    private async Task WaitForSignalAsync(int timeoutMs, CancellationToken ct)
    {
        try { await _stateSignal.WaitAsync(timeoutMs, ct).ConfigureAwait(false); }
        catch (OperationCanceledException) { }
        finally { Interlocked.Exchange(ref _signalPending, 0); }
    }

    // ---------------- supervisor ----------------

    private sealed class Decision
    {
        public string State { get; init; } = StateAwaitingConsent;
        public string Reason { get; init; } = "";
        public WindowInfo? Window { get; init; }
    }

    private Decision EvaluateState()
    {
        if (!_consentScreen) return new Decision { State = StateAwaitingConsent, Reason = "explicit user consent required" };
        if (!_peerConnected) return new Decision { State = StateWaitingForPeer, Reason = "authenticated peer required" };
        if (_userPaused) return new Decision { State = StatePaused, Reason = "paused by user" };
        if (_remotePaused) return new Decision { State = StatePausedRemote, Reason = "paused by phone" };
        TargetSelector? selector;
        lock (_stateGate) selector = _selector;
        if (selector == null) return new Decision { State = StateWaitingForTarget, Reason = "no target window selected" };
        var window = WindowEnumerator.Resolve(selector, PolicySnapshot(), Environment.ProcessId);
        if (window == null) return new Decision { State = StateWaitingForTarget, Reason = "target window not found" };
        if (window.IsBlocked) return new Decision { State = StateBlocked, Reason = window.BlockReason ?? "blocked_content", Window = window };
        return new Decision { State = StateObserving, Reason = "", Window = window };
    }

    private void Transition(string state, string reason)
    {
        bool changed;
        lock (_stateGate)
        {
            changed = _currentState != state || _currentStateReason != reason;
            _currentState = state;
            _currentStateReason = reason;
        }
        if (changed)
        {
            EmitLog($"state: {state}{(string.IsNullOrEmpty(reason) ? "" : " (" + reason + ")")}");
            try { StateChanged?.Invoke(state, reason); } catch { }
        }
    }

    private async Task SupervisorLoopAsync(CancellationToken ct)
    {
        while (!ct.IsCancellationRequested)
        {
            Decision decision;
            try { decision = EvaluateState(); }
            catch (Exception ex)
            {
                EmitLog("state evaluation error: " + ex.GetType().Name);
                decision = new Decision { State = StateError, Reason = "state_evaluation_error" };
            }
            Transition(decision.State, decision.Reason);
            if (decision.State == StateObserving && decision.Window != null)
            {
                var obsCts = CancellationTokenSource.CreateLinkedTokenSource(ct);
                lock (_stateGate) _observationCts = obsCts;
                var swObs = Stopwatch.StartNew();
                lock (_metricsGate) { _activeObservationClock = swObs; }
                try { await ObserveLoopAsync(decision.Window, obsCts.Token).ConfigureAwait(false); }
                catch (OperationCanceledException) { }
                catch (Exception ex)
                {
                    EmitLog("observation error: " + ex.GetType().Name + ": " + ex.Message);
                    Transition(StateError, "observation_error");
                    try { await Task.Delay(700, ct).ConfigureAwait(false); } catch { }
                }
                finally
                {
                    swObs.Stop();
                    StopAudio();
                    lock (_sessionGate) { _sessionActive = false; }
                    lock (_metricsGate) { _observingMsTotal += swObs.Elapsed.TotalMilliseconds; if (ReferenceEquals(_activeObservationClock, swObs)) _activeObservationClock = null; }
                    lock (_stateGate) { if (ReferenceEquals(_observationCts, obsCts)) _observationCts = null; }
                    obsCts.Dispose();
                }
            }
            else
            {
                await WaitForSignalAsync(250, ct).ConfigureAwait(false);
            }
        }
    }

    // ---------------- observation loop ----------------

    private async Task ObserveLoopAsync(WindowInfo initialWindow, CancellationToken ct)
    {
        var cfg = ConfigSnapshot();
        TargetSelector? selector;
        lock (_stateGate) selector = _selector;
        if (selector == null) return;

        string sessionId = "sess_" + DateTimeOffset.UtcNow.ToUnixTimeMilliseconds().ToString(CultureInfo.InvariantCulture) + "_" + Convert.ToHexString(HandshakeCrypto.RandomBytes(3)).ToLowerInvariant();
        var sessionClock = Stopwatch.StartNew();
        string proc = initialWindow.ProcessName;
        string appEntity = "app:" + initialWindow.StableProcessKey;
        lock (_sessionGate)
        {
            _sessionActive = true;
            _sessionId = sessionId;
            _sessionClock = sessionClock;
            _sessionProcessName = proc;
            _sessionAppEntity = appEntity;
            _sessionSelector = selector;
            _sessionWindow = initialWindow;
        }
        _prevGray = null;
        _firstFrame = true;
        _lastOcrNormalized = null;
        _lastOcrAtLoopMs = double.NegativeInfinity;
        _lastMediaAtLoopMs = double.NegativeInfinity;
        _dedup = new DedupCache(512);
        _firstFrame = true;
        _frameSeq = 0;
        _blackStreak = 0;
        _burstUntilLoopMs = 0;
        _activeUntilLoopMs = 0;
        _lastFailureLogAtLoopMs = double.MinValue;
        _lastBlackLogAtLoopMs = double.MinValue;
        lock (_audioGate) { _audioIsActive = false; _audioError = null; }
        Interlocked.Exchange(ref _frameRequested, 0);

        if (cfg.Mode == "C") EnsureOnnx(cfg);
        if (cfg.Mode != "B" && cfg.EnableOcr) EnsureOcr(cfg);

        EmitLog($"observation session {sessionId} started: app={proc} mode={cfg.Mode} fps={cfg.FpsMode}");
        StartAudioIfConsented();

        var loopClock = Stopwatch.StartNew();
        double lastCaptureStart = -1;
        bool forceFrame = false;

        while (!ct.IsCancellationRequested)
        {
            cfg = ConfigSnapshot();
            var policy = PolicySnapshot();
            WindowInfo? window = ValidateWindow(selector, _sessionWindow, policy);
            if (window == null)
            {
                EmitLog("target window lost; waiting for target");
                SignalChange();
                break;
            }
            if (window.IsBlocked)
            {
                EmitLog("target became excluded (" + window.BlockReason + "); observation stopped");
                SignalChange();
                break;
            }
            _sessionWindow = window;
            lock (_sessionGate) { _sessionWindow = window; _sessionProcessName = window.ProcessName; _sessionAppEntity = "app:" + window.StableProcessKey; }

            if (Interlocked.Exchange(ref _frameRequested, 0) != 0) forceFrame = true;

            double nowLoop = loopClock.Elapsed.TotalMilliseconds;
            double targetFps = ComputeTargetFps(cfg, nowLoop);
            if (_blackStreak >= 3) targetFps = Math.Min(targetFps, 1.0);
            lock (_metricsGate) _lastTargetFps = targetFps;

            if (lastCaptureStart >= 0 && !forceFrame)
            {
                double due = lastCaptureStart + 1000.0 / targetFps;
                while (true)
                {
                    double remaining = due - loopClock.Elapsed.TotalMilliseconds;
                    if (Interlocked.Read(ref _frameRequested) != 0) { forceFrame = true; break; }
                    if (remaining <= 0) break;
                    await Task.Delay((int)Math.Min(remaining, 40), ct).ConfigureAwait(false);
                }
            }

            double captureStartLoop = loopClock.Elapsed.TotalMilliseconds;
            long captureStartEpoch = NowMs();
            if (lastCaptureStart >= 0)
            {
                double interval = captureStartLoop - lastCaptureStart;
                if (interval > 20 && interval < 10_000)
                {
                    lock (_metricsGate) { AddBounded(_captureIntervals, interval); _lastIntervalMs = interval; }
                }
            }
            lastCaptureStart = captureStartLoop;

            bool wasForced = forceFrame;
            forceFrame = false;
            await CaptureAndProcessFrameAsync(cfg, window, sessionId, sessionClock, loopClock, captureStartLoop, captureStartEpoch, wasForced, ct).ConfigureAwait(false);
        }
    }

    private double ComputeTargetFps(AppConfig cfg, double nowLoopMs)
    {
        switch (cfg.FpsMode)
        {
            case "0.5": return 0.5;
            case "1": return 1.0;
            case "2": return 2.0;
            case "5": return 5.0;
            default:
                if (nowLoopMs < _burstUntilLoopMs) return 5.0;
                if (nowLoopMs < _activeUntilLoopMs) return 2.0;
                return 0.5;
        }
    }

    private WindowInfo? ValidateWindow(TargetSelector selector, WindowInfo? current, SensitiveContentPolicy policy)
    {
        if (current != null && NativeMethods.IsWindow(current.Handle))
        {
            string title = GetWindowTitle(current.Handle);
            NativeMethods.GetWindowThreadProcessId(current.Handle, out uint pid);
            bool titleOk = title.Length > 0 && (string.IsNullOrEmpty(selector.TitleContains) || title.Contains(selector.TitleContains, StringComparison.OrdinalIgnoreCase));
            bool processOk = (int)pid == current.ProcessId;
            if (titleOk && processOk)
            {
                string? reason = policy.GetBlockReason(current.ProcessName, title, current.Handle);
                return new WindowInfo { Handle = current.Handle, Title = title, ProcessId = current.ProcessId, ProcessName = current.ProcessName, BlockReason = reason };
            }
        }
        return WindowEnumerator.Resolve(selector, policy, Environment.ProcessId);
    }

    private static string GetWindowTitle(IntPtr hwnd)
    {
        int len = NativeMethods.GetWindowTextLength(hwnd);
        if (len <= 0 || len > 4096) return "";
        var sb = new StringBuilder(len + 2);
        NativeMethods.GetWindowText(hwnd, sb, sb.Capacity);
        return sb.ToString().Trim();
    }

    private async Task CaptureAndProcessFrameAsync(AppConfig cfg, WindowInfo window, string sessionId, Stopwatch sessionClock, Stopwatch loopClock,
        double captureStartLoopMs, long captureStartEpochMs, bool forceFrame, CancellationToken ct)
    {
        long nowEpoch = captureStartEpochMs;
        double mediaMs = Math.Max(0, sessionClock.Elapsed.TotalMilliseconds);
        long frameSeq = ++_frameSeq;
        lock (_metricsGate) _framesAttempted++;

        var swCapture = Stopwatch.StartNew();
        using Bitmap? raw = WindowCapture.Capture(window, out string? captureError);
        if (raw == null)
        {
            swCapture.Stop();
            lock (_metricsGate) _framesFailed++;
            if (loopClock.Elapsed.TotalMilliseconds - _lastFailureLogAtLoopMs > 5000)
            {
                _lastFailureLogAtLoopMs = loopClock.Elapsed.TotalMilliseconds;
                EmitLog("capture failed: " + (captureError ?? "unknown"));
            }
            if (captureError == "window_gone") SignalChange();
            return;
        }
        using Bitmap bitmap = FrameAnalyzer.LimitWidth(raw, cfg.MaxCaptureWidth);
        swCapture.Stop();
        double captureMs = swCapture.Elapsed.TotalMilliseconds;

        var swDiff = Stopwatch.StartNew();
        ScaledFrame gray = FrameAnalyzer.ExtractGray160x90(bitmap);
        FrameDiffResult diff = FrameAnalyzer.ComputeDiff(gray, _prevGray);
        swDiff.Stop();
        double diffMs = swDiff.Elapsed.TotalMilliseconds;

        if (diff.IsMostlyBlack)
        {
            _blackStreak++;
            lock (_metricsGate) { _framesBlack++; AddBounded(_captureMsSamples, captureMs); AddBounded(_diffMsSamples, diffMs); }
            if (_blackStreak == 3 || (loopClock.Elapsed.TotalMilliseconds - _lastBlackLogAtLoopMs > 8000 && _blackStreak >= 3))
            {
                _lastBlackLogAtLoopMs = loopClock.Elapsed.TotalMilliseconds;
                EmitLog("captured surface is black / unavailable (protected or GPU surface not capturable); no events emitted");
            }
            return;
        }
        _blackStreak = 0;
        bool firstFrame = _firstFrame;
        _firstFrame = false;
        _prevGray = gray;
        double nowLoop = captureStartLoopMs;
        lock (_metricsGate)
        {
            _framesCaptured++; AddBounded(_captureMsSamples, captureMs); AddBounded(_diffMsSamples, diffMs);
            _changeScoreSum += diff.Score; if (diff.Score > _changeScoreMax) _changeScoreMax = diff.Score;
        }

        // Adaptive observation controller: significant change -> burst (5 fps), then active tail (2 fps), else idle (0.5 fps).
        if (cfg.FpsMode == "adaptive")
        {
            if (diff.Score >= cfg.SignificantScore)
            {
                if (nowLoop >= _burstUntilLoopMs) lock (_metricsGate) _burstEntries++;
                _burstUntilLoopMs = Math.Max(_burstUntilLoopMs, nowLoop + cfg.AdaptiveBurstMs);
                _activeUntilLoopMs = Math.Max(_activeUntilLoopMs, _burstUntilLoopMs + cfg.AdaptiveActiveMs);
            }
            else if (diff.Score >= cfg.PixelEventScore && nowLoop >= _burstUntilLoopMs)
            {
                if (nowLoop >= _activeUntilLoopMs) lock (_metricsGate) _activeEntries++;
                _activeUntilLoopMs = Math.Max(_activeUntilLoopMs, nowLoop + cfg.AdaptiveActiveMs);
            }
        }

        string mode = cfg.Mode;
        bool wantOcr = mode != "B" && cfg.EnableOcr;
        bool wantOnnx = mode == "C" && _onnx?.IsAvailable == true;
        double swProcessStart = Stopwatch.GetTimestamp();

        // ---------- OCR ----------
        OcrResultData? ocr = null;
        bool ocrDue = wantOcr && (firstFrame || diff.Score >= cfg.PixelEventScore * 0.4) &&
                      (nowLoop - _lastOcrAtLoopMs >= cfg.OcrMinIntervalMs);
        if (ocrDue)
        {
            var ocrService = EnsureOcr(cfg);
            if (ocrService != null && ocrService.IsAvailable)
            {
                _lastOcrAtLoopMs = nowLoop;
                ocr = await ocrService.RecognizeAsync(bitmap).ConfigureAwait(false);
                lock (_metricsGate)
                {
                    _ocrRuns++;
                    if (!ocr.Ok) _ocrErrors++;
                    AddBounded(_ocrMsSamples, ocr.ElapsedMs);
                    _lastOcrMs = ocr.ElapsedMs;
                }
            }
        }

        // ---------- ONNX HUD (Mode C) ----------
        HudPrediction? hud = null;
        if (wantOnnx && (firstFrame || diff.Score >= cfg.PixelEventScore * 0.4 || forceFrame))
        {
            try
            {
                hud = _onnx!.Run(FrameAnalyzer.ToHudTensor96(bitmap));
                if (hud != null)
                {
                    lock (_metricsGate) { _onnxRuns++; AddBounded(_onnxMsSamples, hud.LatencyMs); }
                }
                else lock (_metricsGate) _onnxErrors++;
            }
            catch { lock (_metricsGate) _onnxErrors++; }
        }

        // ---------- Decide whether a compressed frame should be attached ----------
        bool imageIntervalOk = nowLoop - _lastMediaAtLoopMs >= cfg.MediaMinIntervalMs;
        bool wantImage = forceFrame || (mode == "B" && (firstFrame || diff.Score >= cfg.PixelEventScore * 0.5) && imageIntervalOk);
        EncodedImage? encoded = null;
        if (wantImage)
        {
            try
            {
                var candidate = FrameAnalyzer.EncodeJpegWithinBudget(bitmap, cfg.MaxMediaFrameBytes);
                if (candidate.JpegBytes.Length > 0 && candidate.JpegBytes.Length <= cfg.MaxMediaFrameBytes)
                    encoded = candidate;
                else
                {
                    lock (_metricsGate) _mediaEncodeSkipped++;
                }
            }
            catch
            {
                lock (_metricsGate) _mediaEncodeSkipped++;
            }
            _lastMediaAtLoopMs = nowLoop;
        }

        // ---------- Build event candidates in priority order ----------
        var drafts = new List<(EngawaEvent Evt, BinaryAttachment? Media)>();
        bool imageAttached = false;
        string procKey = window.StableProcessKey;
        string appEntity = "app:" + procKey;
        var captureInfo = new Dictionary<string, object?>
        {
            ["width"] = bitmap.Width, ["height"] = bitmap.Height, ["mode"] = mode, ["fps_mode"] = cfg.FpsMode,
            ["target_fps"] = Math.Round(ComputeTargetFps(cfg, nowLoop), 2), ["interval_ms"] = Math.Round(_lastIntervalMs, 2),
            ["frame_seq"] = frameSeq, ["capture_ms"] = Math.Round(captureMs, 2), ["diff_ms"] = Math.Round(diffMs, 2),
        };
        var changeInfo = new Dictionary<string, object?>
        {
            ["mean_abs_diff"] = Math.Round(diff.MeanAbsDiff, 5), ["changed_fraction"] = Math.Round(diff.ChangedFraction, 5),
            ["score"] = Math.Round(diff.Score, 5), ["first_frame"] = firstFrame, ["frames_since_session_start"] = frameSeq,
        };
        double pixelConfidence = Math.Round(Math.Clamp(0.4 + 2.0 * diff.ChangedFraction + 8.0 * diff.MeanAbsDiff, 0.3, 0.99), 2);

        // 1) OCR text events
        bool ocrEventDrafted = false;
        if (ocr != null && ocr.Ok)
        {
            string normalized = DedupCache.NormalizeOcrText(ocr.Text);
            if (normalized.Length > 0 && !string.Equals(normalized, _lastOcrNormalized, StringComparison.Ordinal))
            {
                _lastOcrNormalized = normalized;
                string ocrSemanticKey = $"ocr|{procKey}|{B64Url.Sha256Hex(Encoding.UTF8.GetBytes(normalized))}";
                if (_dedup.TryRegister(ocrSemanticKey, nowEpoch, 4000))
                {
                    if (TryRateLimit(nowLoop, cfg))
                    {
                        var evt = BuildOcrEvent(sessionId, procKey, appEntity, window, ocr, diff, changeInfo, captureInfo, mediaMs, nowEpoch, firstFrame, cfg, ocrSemanticKey, pixelConfidence, diff.Score >= cfg.SignificantScore);
                        BinaryAttachment? media = null;
                        if (encoded != null && !imageAttached)
                        {
                            media = MakeMediaAttachment(evt, encoded, forceFrame ? "requested_frame" : "media_frame");
                            imageAttached = true;
                            if (forceFrame) evt.Attributes["requested_frame"] = true;
                        }
                        drafts.Add((evt, media));
                        ocrEventDrafted = true;
                    }
                }
                else lock (_metricsGate) _dedupSuppressed++;
            }
            else if (normalized.Length == 0)
            {
                _lastOcrNormalized = normalized;
            }
        }

        // 2) ONNX HUD structured events (Mode C)
        if (hud != null)
        {
            string hudSig = $"hp{Math.Round(hud.Hp / 10.0)}|mp{Math.Round(hud.Mp / 10.0)}|res{Math.Round(hud.Resource / 10.0)}|score{Math.Round(hud.Score / 250.0)}|prog{Math.Round(hud.Progress / 10.0)}|item{Math.Round(hud.ItemCount)}|danger{Math.Round(hud.DangerProb * 4.0)}|{hud.EventLabel}";
            string hudKey = $"hud|{procKey}|{hudSig}";
            if (_dedup.TryRegister(hudKey, nowEpoch, 2500))
            {
                if (TryRateLimit(nowLoop, cfg))
                {
                    var evt = BuildHudStateEvent(sessionId, procKey, appEntity, window, hud, captureInfo, mediaMs, nowEpoch, cfg, hudKey);
                    drafts.Add((evt, null));
                }
            }
            else lock (_metricsGate) _dedupSuppressed++;

            if (hud.EventLabel != "none" && hud.EventConfidence >= 0.55)
            {
                string evKey = $"hud_event|{procKey}|{hud.EventLabel}|{Math.Round(hud.Score / 100.0)}";
                if (_dedup.TryRegister(evKey, nowEpoch, 3500))
                {
                    if (TryRateLimit(nowLoop, cfg))
                    {
                        var evt = BuildHudGameEvent(sessionId, procKey, appEntity, window, hud, captureInfo, mediaMs, nowEpoch, cfg, evKey);
                        drafts.Add((evt, null));
                    }
                }
                else lock (_metricsGate) _dedupSuppressed++;
            }
        }

        // 3) Frame-difference pixel events (Modes A/C; Mode B communicates via compressed frames)
        if (mode != "B" && diff.Score >= cfg.PixelEventScore && !ocrEventDrafted && !(firstFrame && diff.Score == 0))
        {
            string level = diff.Score >= cfg.HighScore ? "high" : diff.Score >= cfg.SignificantScore ? "medium" : "low";
            string bucket = ((int)Math.Floor(diff.Score / 0.05)).ToString(CultureInfo.InvariantCulture);
            string pixelKey = $"pixel|{procKey}|{level}|{bucket}";
            if (_dedup.TryRegister(pixelKey, nowEpoch, 1500))
            {
                if (TryRateLimit(nowLoop, cfg))
                {
                    var evt = BuildPixelEvent(sessionId, procKey, appEntity, window, level, diff, changeInfo, captureInfo, mediaMs, nowEpoch, pixelConfidence, cfg, pixelKey);
                    BinaryAttachment? media = null;
                    if (encoded != null && !imageAttached)
                    {
                        media = MakeMediaAttachment(evt, encoded, forceFrame ? "requested_frame" : "media_frame");
                        imageAttached = true;
                        if (forceFrame) evt.Attributes["requested_frame"] = true;
                    }
                    drafts.Add((evt, media));
                }
            }
            else lock (_metricsGate) _dedupSuppressed++;
        }

        // 4) High-change importance signal
        if (diff.Score >= cfg.HighScore && !(forceFrame && drafts.Count == 0))
        {
            string impBucket = ((int)Math.Floor(diff.Score / 0.1)).ToString(CultureInfo.InvariantCulture);
            string impKey = $"importance|{procKey}|{impBucket}";
            if (_dedup.TryRegister(impKey, nowEpoch, 2500))
            {
                if (TryRateLimit(nowLoop, cfg))
                {
                    var evt = BuildImportanceEvent(sessionId, procKey, appEntity, window, diff, changeInfo, captureInfo, mediaMs, nowEpoch, pixelConfidence, cfg, impKey);
                    drafts.Add((evt, null));
                }
            }
            else lock (_metricsGate) _dedupSuppressed++;
        }

        // 5) Standalone compressed frame event (Mode B, or requested frame with no higher-priority event)
        if (encoded != null && !imageAttached)
        {
            if (TryRateLimit(nowLoop, cfg))
            {
                string key = $"media|{procKey}|{frameSeq}|{captureStartEpochMs}";
                _dedup.TryRegister(key, nowEpoch, 1000);
                string kind = forceFrame ? "requested_frame" : "media_frame";
                var evt = BuildMediaEvent(sessionId, procKey, appEntity, window, kind, diff, changeInfo, captureInfo, mediaMs, nowEpoch, pixelConfidence, cfg, key);
                drafts.Add((evt, MakeMediaAttachment(evt, encoded, kind)));
                imageAttached = true;
            }
        }

        // Recognition latency = capture start through structured/text decision, before network sends.
        double recognitionMs = (Stopwatch.GetTimestamp() - swProcessStart) * 1000.0 / Stopwatch.Frequency + captureMs + diffMs;
        lock (_metricsGate)
        {
            AddBounded(_recognitionMsSamples, recognitionMs);
            _lastRecognitionMs = recognitionMs;
        }

        foreach (var (evt, media) in drafts)
        {
            if (ct.IsCancellationRequested) break;
            await PublishAndTrackAsync(evt, media, ct).ConfigureAwait(false);
        }
    }

    private bool TryRateLimit(double nowLoopMs, AppConfig cfg)
    {
        lock (_metricsGate)
        {
            // A tiny token bucket over loop time: capacity = MaxEventsPerSecond, refill = same per second.
            if (_rateBucketTime == 0) { _rateBucketTime = nowLoopMs; _rateTokens = cfg.MaxEventsPerSecond; }
            double elapsed = Math.Max(0, nowLoopMs - _rateBucketTime);
            _rateTokens = Math.Min(cfg.MaxEventsPerSecond, _rateTokens + elapsed * cfg.MaxEventsPerSecond / 1000.0);
            _rateBucketTime = nowLoopMs;
            if (_rateTokens >= 1.0) { _rateTokens -= 1.0; return true; }
            _rateLimited++;
            return false;
        }
    }
    private double _rateBucketTime;
    private double _rateTokens;

    private async Task<PublishResult> PublishAndTrackAsync(EngawaEvent evt, BinaryAttachment? media, CancellationToken ct)
    {
        lock (_metricsGate) _eventsGenerated++;
        PublishResult result;
        try { result = await _publish(evt, media, ct).ConfigureAwait(false); }
        catch (OperationCanceledException) { return new PublishResult(); }
        catch (Exception ex)
        {
            EmitLog("publish error: " + ex.GetType().Name);
            return new PublishResult();
        }
        lock (_metricsGate)
        {
            if (result.EventAccepted) _eventsAccepted++;
            if (result.EventDroppedBudget) _eventsBudgetDropped++;
            if (result.MediaDroppedBudget) _mediaBudgetDropped++;
            if (result.MediaIncluded) _mediaFramesIncluded++;
        }
        return result;
    }

    // ---------------- event builders ----------------

    private void AddCommonAttributes(Dictionary<string, object?> attrs, AppConfig cfg, WindowInfo window, string semanticKey, long ttlMs)
    {
        attrs["target_app"] = window.ProcessName;
        attrs["target_process"] = window.ProcessName;
        if (cfg.SendWindowTitle) attrs["target_title"] = window.Title;
        attrs["dedup_key"] = DedupCache.Digest(semanticKey);
        attrs["dedup_ttl_ms"] = ttlMs;
        attrs["entities"] = new List<Dictionary<string, object?>>
        {
            new() { ["id"] = "app:" + window.StableProcessKey, ["kind"] = "application", ["label"] = window.ProcessName },
            new() { ["id"] = "screen:main", ["kind"] = "ui_region", ["label"] = "captured window" },
        };
    }

    private EngawaEvent BuildOcrEvent(string sessionId, string procKey, string appEntity, WindowInfo window, OcrResultData ocr, FrameDiffResult diff,
        Dictionary<string, object?> changeInfo, Dictionary<string, object?> captureInfo, double mediaMs, long nowEpoch, bool firstFrame, AppConfig cfg,
        string semanticKey, double pixelConfidence, bool significantChange)
    {
        double conf = Math.Round(Math.Clamp(0.55 + 0.05 * Math.Min(ocr.Lines.Count, 8), 0.55, 0.95), 2);
        var attrs = new Dictionary<string, object?>
        {
            ["kind"] = firstFrame ? "ocr_snapshot" : "ocr_text_changed",
            ["ocr"] = BuildOcrPayload(ocr),
            ["change"] = changeInfo,
            ["capture"] = captureInfo,
            ["importance"] = diff.Score >= cfg.HighScore ? "high" : significantChange ? "medium" : "low",
        };
        AddCommonAttributes(attrs, cfg, window, semanticKey, 4000);
        attrs["pipeline_confidence"] = "legibility heuristic, not calibrated OCR accuracy";
        return new EngawaEvent
        {
            EventId = "evt_" + Guid.NewGuid().ToString("N"),
            SessionId = sessionId,
            EventType = EventTypes.ScreenChange,
            MediaMs = (long)Math.Round(mediaMs),
            AvailableMs = nowEpoch,
            Source = "ocr",
            Confidence = conf,
            EntityIds = new List<string> { appEntity, "screen:main" },
            Attributes = attrs,
            EvidenceIds = new List<string>(),
            ExpiresAt = nowEpoch + 8000,
            ModelVersion = (ocr.Engine + "+diff160x90-v1").Replace(' ', '-'),
            State = "observed",
        };
    }

    private static Dictionary<string, object?> BuildOcrPayload(OcrResultData ocr)
    {
        const int maxChars = 2000, maxLines = 30;
        string text = ocr.Text ?? "";
        bool truncated = text.Length > maxChars;
        if (truncated) text = text[..maxChars];
        var lines = new List<Dictionary<string, object?>>();
        foreach (var l in ocr.Lines.Take(maxLines))
        {
            lines.Add(new Dictionary<string, object?>
            {
                ["text"] = l.Text, ["x"] = l.X, ["y"] = l.Y, ["w"] = l.W, ["h"] = l.H,
            });
        }
        if (ocr.Lines.Count > maxLines) truncated = true;
        return new Dictionary<string, object?>
        {
            ["text"] = text, ["line_count"] = ocr.Lines.Count, ["lines"] = lines, ["engine"] = ocr.Engine,
            ["language"] = ocr.Language, ["truncated"] = truncated, ["elapsed_ms"] = Math.Round(ocr.ElapsedMs, 2),
        };
    }

    private EngawaEvent BuildPixelEvent(string sessionId, string procKey, string appEntity, WindowInfo window, string level, FrameDiffResult diff,
        Dictionary<string, object?> changeInfo, Dictionary<string, object?> captureInfo, double mediaMs, long nowEpoch, double confidence, AppConfig cfg, string semanticKey)
    {
        var attrs = new Dictionary<string, object?>
        {
            ["kind"] = "pixel_change", ["change"] = changeInfo, ["capture"] = captureInfo, ["importance"] = level,
        };
        AddCommonAttributes(attrs, cfg, window, semanticKey, 1500);
        attrs["pipeline_confidence"] = "frame-difference strength heuristic, not calibrated";
        return new EngawaEvent
        {
            EventId = "evt_" + Guid.NewGuid().ToString("N"),
            SessionId = sessionId,
            EventType = EventTypes.ScreenChange,
            MediaMs = (long)Math.Round(mediaMs),
            AvailableMs = nowEpoch,
            Source = "heuristic",
            Confidence = confidence,
            EntityIds = new List<string> { appEntity, "screen:main" },
            Attributes = attrs,
            EvidenceIds = new List<string>(),
            ExpiresAt = nowEpoch + 3000,
            ModelVersion = "diff160x90-v1",
            State = "observed",
        };
    }

    private EngawaEvent BuildImportanceEvent(string sessionId, string procKey, string appEntity, WindowInfo window, FrameDiffResult diff,
        Dictionary<string, object?> changeInfo, Dictionary<string, object?> captureInfo, double mediaMs, long nowEpoch, double confidence, AppConfig cfg, string semanticKey)
    {
        var attrs = new Dictionary<string, object?>
        {
            ["kind"] = "high_screen_change", ["change"] = changeInfo, ["capture"] = captureInfo, ["importance"] = "high",
        };
        AddCommonAttributes(attrs, cfg, window, semanticKey, 2500);
        return new EngawaEvent
        {
            EventId = "evt_" + Guid.NewGuid().ToString("N"),
            SessionId = sessionId,
            EventType = EventTypes.ImportanceEvent,
            MediaMs = (long)Math.Round(mediaMs),
            AvailableMs = nowEpoch,
            Source = "heuristic",
            Confidence = Math.Round(Math.Clamp(confidence + 0.05, 0.3, 0.99), 2),
            EntityIds = new List<string> { appEntity, "screen:main" },
            Attributes = attrs,
            EvidenceIds = new List<string>(),
            ExpiresAt = nowEpoch + 2500,
            ModelVersion = "diff160x90-v1",
            State = "observed",
        };
    }

    private EngawaEvent BuildMediaEvent(string sessionId, string procKey, string appEntity, WindowInfo window, string kind, FrameDiffResult diff,
        Dictionary<string, object?> changeInfo, Dictionary<string, object?> captureInfo, double mediaMs, long nowEpoch, double confidence, AppConfig cfg, string semanticKey)
    {
        var attrs = new Dictionary<string, object?>
        {
            ["kind"] = kind, ["change"] = changeInfo, ["capture"] = captureInfo, ["importance"] = diff.Score >= cfg.HighScore ? "high" : "medium",
            ["media_encoding"] = "jpeg within traffic budget; receiver must tolerate missing binary frame if budget drops it",
        };
        AddCommonAttributes(attrs, cfg, window, semanticKey, 1000);
        return new EngawaEvent
        {
            EventId = "evt_" + Guid.NewGuid().ToString("N"),
            SessionId = sessionId,
            EventType = EventTypes.ScreenChange,
            MediaMs = (long)Math.Round(mediaMs),
            AvailableMs = nowEpoch,
            Source = "heuristic",
            Confidence = confidence,
            EntityIds = new List<string> { appEntity, "screen:main" },
            Attributes = attrs,
            EvidenceIds = new List<string>(),
            ExpiresAt = nowEpoch + 5000,
            ModelVersion = "diff160x90-v1+jpeg",
            State = "observed",
        };
    }

    private static BinaryAttachment MakeMediaAttachment(EngawaEvent evt, EncodedImage encoded, string kind) => new()
    {
        Header = new Dictionary<string, object?>
        {
            ["kind"] = "media_frame",
            ["frame_id"] = "frame_" + Guid.NewGuid().ToString("N"),
            ["event_id"] = evt.EventId,
            ["source_kind"] = kind,
            ["mime"] = "image/jpeg",
            ["width"] = encoded.Width,
            ["height"] = encoded.Height,
            ["quality"] = encoded.Quality,
            ["bytes"] = encoded.JpegBytes.Length,
            ["sha256"] = FrameAnalyzer.Sha256Hex(encoded.JpegBytes),
            ["captured_ms"] = evt.AvailableMs,
            ["expires_at"] = evt.ExpiresAt,
        },
        Bytes = encoded.JpegBytes,
    };

    private EngawaEvent BuildHudStateEvent(string sessionId, string procKey, string appEntity, WindowInfo window, HudPrediction hud,
        Dictionary<string, object?> captureInfo, double mediaMs, long nowEpoch, AppConfig cfg, string semanticKey)
    {
        double conf = Math.Round(Math.Clamp(0.35 + 0.35 * hud.EventConfidence, 0.35, 0.70), 2);
        var attrs = new Dictionary<string, object?>
        {
            ["kind"] = "hud_state_prediction",
            ["structured"] = new Dictionary<string, object?>
            {
                ["hp"] = hud.Hp, ["mp"] = hud.Mp, ["resource"] = hud.Resource, ["score"] = hud.Score, ["progress"] = hud.Progress,
                ["item_count"] = hud.ItemCount, ["danger_prob"] = hud.DangerProb,
                ["top_event"] = new Dictionary<string, object?> { ["label"] = hud.EventLabel, ["probability"] = hud.EventConfidence },
            },
            ["capture"] = captureInfo,
            ["onnx"] = new Dictionary<string, object?>
            {
                ["model_version"] = _onnx?.ModelVersion, ["latency_ms"] = Math.Round(hud.LatencyMs, 2), ["model_bytes"] = _onnx?.ModelBytes,
                ["training_domain"] = "Stage-6 self-authored synthetic mini-games only",
            },
            ["pipeline_confidence"] = "heuristic derived from event-head softmax; not calibrated on this title",
        };
        AddCommonAttributes(attrs, cfg, window, semanticKey, 2500);
        attrs["entities"] = new List<Dictionary<string, object?>>
        {
            new() { ["id"] = "app:" + procKey, ["kind"] = "application", ["label"] = window.ProcessName },
            new() { ["id"] = "hud:stage6_game_hud", ["kind"] = "object", ["label"] = "predicted HUD state" },
        };
        return new EngawaEvent
        {
            EventId = "evt_" + Guid.NewGuid().ToString("N"),
            SessionId = sessionId,
            EventType = EventTypes.GameState,
            MediaMs = (long)Math.Round(mediaMs),
            AvailableMs = nowEpoch,
            Source = "vision_model",
            Confidence = conf,
            EntityIds = new List<string> { appEntity, "hud:stage6_game_hud" },
            Attributes = attrs,
            EvidenceIds = new List<string>(),
            ExpiresAt = nowEpoch + 2500,
            ModelVersion = _onnx?.ModelVersion ?? "stage6-game-hud-cnn(unavailable)",
            State = "uncertain",
            StateReason = "Stage-6 HUD CNN is validated only on self-authored synthetic mini-games; target-title calibration is absent",
        };
    }

    private EngawaEvent BuildHudGameEvent(string sessionId, string procKey, string appEntity, WindowInfo window, HudPrediction hud,
        Dictionary<string, object?> captureInfo, double mediaMs, long nowEpoch, AppConfig cfg, string semanticKey)
    {
        double conf = Math.Round(Math.Clamp(hud.EventConfidence, 0.5, 0.70), 2);
        var attrs = new Dictionary<string, object?>
        {
            ["kind"] = "hud_event_prediction",
            ["structured"] = new Dictionary<string, object?>
            {
                ["label"] = hud.EventLabel, ["probability"] = hud.EventConfidence, ["danger_prob"] = hud.DangerProb,
            },
            ["capture"] = captureInfo,
            ["onnx"] = new Dictionary<string, object?> { ["model_version"] = _onnx?.ModelVersion, ["latency_ms"] = Math.Round(hud.LatencyMs, 2) },
            ["pipeline_confidence"] = "Stage-6 event-head softmax capped at 0.70 until target-domain calibration",
        };
        AddCommonAttributes(attrs, cfg, window, semanticKey, 3500);
        return new EngawaEvent
        {
            EventId = "evt_" + Guid.NewGuid().ToString("N"),
            SessionId = sessionId,
            EventType = EventTypes.GameEvent,
            MediaMs = (long)Math.Round(mediaMs),
            AvailableMs = nowEpoch,
            Source = "vision_model",
            Confidence = conf,
            EntityIds = new List<string> { appEntity, "hud:stage6_game_hud" },
            Attributes = attrs,
            EvidenceIds = new List<string>(),
            ExpiresAt = nowEpoch + 3500,
            ModelVersion = _onnx?.ModelVersion ?? "stage6-game-hud-cnn(unavailable)",
            State = "uncertain",
            StateReason = "Stage-6 HUD CNN event head is uncalibrated for arbitrary target games; treat as a hypothesis",
        };
    }

    // ---------------- audio observation ----------------

    private void StartAudioIfConsented()
    {
        if (!_consentAudio) return;
        StopAudio();
        var monitor = new LoopbackAudioMonitor();
        monitor.LevelReported += OnAudioLevel;
        if (!monitor.Start())
        {
            _audioError = monitor.LastError ?? "audio capture failed to start";
            EmitLog("audio observation could not start: " + _audioError);
            monitor.LevelReported -= OnAudioLevel;
            monitor.Dispose();
            return;
        }
        lock (_audioGate) { _audioMonitor = monitor; _audioIsActive = false; _audioError = null; }
        EmitLog("audio observation started (WASAPI loopback; level only, raw audio is not retained)");
    }

    private void StopAudio()
    {
        LoopbackAudioMonitor? monitor;
        lock (_audioGate) { monitor = _audioMonitor; _audioMonitor = null; _audioIsActive = false; }
        if (monitor != null)
        {
            monitor.LevelReported -= OnAudioLevel;
            try { monitor.Stop(); monitor.Dispose(); } catch { }
        }
    }

    private void OnAudioLevel(AudioLevelFrame frame)
    {
        EngawaEvent? evt = null;
        var cfg = ConfigSnapshot();
        lock (_audioGate)
        {
            if (_audioMonitor == null) return;
            double epoch = frame.TimestampMs;
            double threshold = cfg.AudioActivityThresholdDb;
            double silence = cfg.AudioSilenceThresholdDb;
            string sessionId; string proc; string appEntity; double mediaMs;
            lock (_sessionGate)
            {
                if (!_sessionActive) return;
                sessionId = _sessionId; proc = _sessionProcessName; appEntity = _sessionAppEntity; mediaMs = _sessionClock.Elapsed.TotalMilliseconds;
            }
            if (!_audioIsActive && frame.RmsDbfs >= threshold)
            {
                _audioIsActive = true;
                _audioActiveStartEpochMs = epoch;
                _lastAudioSummaryEpochMs = epoch;
                evt = BuildAudioEvent(sessionId, proc, appEntity, "audio_activity_started", frame, mediaMs, (long)epoch, threshold, silence, 0, cfg);
            }
            else if (_audioIsActive && frame.RmsDbfs <= silence)
            {
                _audioIsActive = false;
                double dur = Math.Max(0, epoch - _audioActiveStartEpochMs);
                evt = BuildAudioEvent(sessionId, proc, appEntity, "audio_activity_ended", frame, mediaMs, (long)epoch, threshold, silence, dur, cfg);
            }
            else if (_audioIsActive && epoch - _lastAudioSummaryEpochMs >= 2000)
            {
                _lastAudioSummaryEpochMs = epoch;
                double dur = Math.Max(0, epoch - _audioActiveStartEpochMs);
                evt = BuildAudioEvent(sessionId, proc, appEntity, "audio_activity_summary", frame, mediaMs, (long)epoch, threshold, silence, dur, cfg);
            }
        }
        if (evt != null)
        {
            _ = Task.Run(async () =>
            {
                try { await PublishAndTrackAsync(evt, null, CancellationToken.None).ConfigureAwait(false); }
                catch { }
            });
        }
    }

    private EngawaEvent? BuildAudioEvent(string sessionId, string proc, string appEntity, string kind, AudioLevelFrame frame, double mediaMs, long nowEpoch,
        double threshold, double silence, double activeDurationMs, AppConfig cfg)
    {
        string procKey = proc.ToLowerInvariant();
        string semanticKey = $"audio|{procKey}|{kind}|{(long)(_audioActiveStartEpochMs / 1000)}";
        double conf = kind == "audio_activity_started" ? Math.Round(Math.Clamp(0.5 + (frame.RmsDbfs - threshold) / 40.0, 0.5, 0.9), 2) : 0.8;
        var attrs = new Dictionary<string, object?>
        {
            ["kind"] = kind,
            ["target_app"] = proc,
            ["target_process"] = proc,
            ["audio"] = new Dictionary<string, object?>
            {
                ["rms_dbfs"] = frame.RmsDbfs, ["peak_dbfs"] = frame.PeakDbfs, ["threshold_db"] = threshold,
                ["silence_threshold_db"] = silence, ["sample_rate"] = frame.SampleRate, ["channels"] = frame.Channels,
                ["active_duration_ms"] = Math.Round(activeDurationMs, 0),
                ["note"] = "WASAPI loopback level only. Raw audio is never stored, saved, or transmitted; no speech recognition is performed.",
            },
            ["dedup_key"] = DedupCache.Digest(semanticKey + "|" + nowEpoch),
            ["dedup_ttl_ms"] = 1500,
            ["entities"] = new List<Dictionary<string, object?>>
            {
                new() { ["id"] = appEntity, ["kind"] = "application", ["label"] = proc },
                new() { ["id"] = "audio:loopback", ["kind"] = "audio_source", ["label"] = "default playback device (loopback level)" },
            },
            ["pipeline_confidence"] = "energy-threshold heuristic, not calibrated speech/audio event detection",
        };
        if (cfg.SendWindowTitle && _sessionWindow != null) attrs["target_title"] = _sessionWindow.Title;
        lock (_metricsGate) _audioEvents++;
        return new EngawaEvent
        {
            EventId = "evt_" + Guid.NewGuid().ToString("N"),
            SessionId = sessionId,
            EventType = EventTypes.AudioEvent,
            MediaMs = (long)Math.Round(mediaMs),
            AvailableMs = nowEpoch,
            Source = "heuristic",
            Confidence = conf,
            EntityIds = new List<string> { appEntity, "audio:loopback" },
            Attributes = attrs,
            EvidenceIds = new List<string>(),
            ExpiresAt = nowEpoch + 8000,
            ModelVersion = "wasapi-loopback-energy-v1",
            State = "observed",
        };
    }

    // ---------------- OCR / ONNX lifecycle ----------------

    private WindowsOcrService? EnsureOcr(AppConfig cfg)
    {
        lock (_ocrGate)
        {
            if (_ocrService != null && _ocrLanguageRequested == cfg.PreferredOcrLanguage) return _ocrService;
            _ocrLanguageRequested = cfg.PreferredOcrLanguage;
            _ocrService = new WindowsOcrService(cfg.PreferredOcrLanguage);
            if (_ocrService.IsAvailable) EmitLog($"OCR ready: {_ocrService.EngineLabel} (available: {WindowsOcrService.DescribeAvailableLanguages()})");
            else EmitLog("OCR unavailable: " + (_ocrService.InitializationError ?? "unknown"));
            return _ocrService;
        }
    }

    private void EnsureOnnx(AppConfig cfg)
    {
        string? dir = cfg.OnnxModelDirectory;
        string desiredPath = "";
        if (!string.IsNullOrWhiteSpace(dir) && Directory.Exists(dir))
        {
            string explicitFile = Path.Combine(dir, string.IsNullOrWhiteSpace(cfg.OnnxModelFile) ? "s6_game_hud_cnn.onnx" : cfg.OnnxModelFile);
            desiredPath = File.Exists(explicitFile) ? explicitFile : (HudOnnxModel.FindModelInDirectory(dir) ?? explicitFile);
        }
        string signature = desiredPath + "|" + cfg.OnnxModelFile;
        if (_onnx != null && _onnxLoadPath == signature) return;
        if (signature == _lastOnnxLogSignature && _onnx == null) return;
        _onnx?.Dispose();
        _onnx = null;
        _onnxLoadPath = signature;
        _lastOnnxLogSignature = signature;
        if (desiredPath.Length == 0 || !File.Exists(desiredPath))
        {
            EmitLog("Mode C: ONNX model not configured/found (set onnx_model_directory); falling back to OCR-only structured events");
            return;
        }
        var model = new HudOnnxModel(desiredPath);
        if (model.IsAvailable)
        {
            _onnx = model;
            EmitLog($"Mode C ONNX ready: {Path.GetFileName(desiredPath)} ({model.ModelBytes} bytes, load {model.LoadMs:F1} ms, version {model.ModelVersion})");
        }
        else
        {
            EmitLog("Mode C ONNX load failed: " + (model.LoadError ?? "unknown"));
            model.Dispose();
        }
    }

    private void DisposeModels()
    {
        lock (_ocrGate) { _ocrService = null; _ocrLanguageRequested = null; }
        _onnx?.Dispose();
        _onnx = null;
        _onnxLoadPath = null;
    }

    // ---------------- snapshots / helpers ----------------

    public CaptureMetricsSnapshot Snapshot()
    {
        var cfg = ConfigSnapshot();
        lock (_metricsGate)
        {
            double observingMs = _observingMsTotal + (_activeObservationClock?.Elapsed.TotalMilliseconds ?? 0);
            double observingS = observingMs / 1000.0;
            return new CaptureMetricsSnapshot
            {
                State = CurrentState, StateReason = CurrentStateReason, SessionId = CurrentSessionId ?? "",
                Mode = cfg.Mode, FpsMode = cfg.FpsMode,
                TargetApp = _sessionWindow?.ProcessName, ObservingSecondsTotal = Math.Round(observingS, 3),
                FramesAttempted = _framesAttempted, FramesCaptured = _framesCaptured, FramesBlack = _framesBlack, FramesFailed = _framesFailed,
                CaptureFpsActual = observingS > 0.05 ? Math.Round(_framesCaptured / observingS, 3) : 0,
                LastTargetFps = Math.Round(_lastTargetFps, 2),
                CaptureIntervalAvgMs = Math.Round(Average(_captureIntervals), 2),
                OcrRuns = _ocrRuns, OcrErrors = _ocrErrors, OnnxRuns = _onnxRuns, OnnxErrors = _onnxErrors,
                OnnxAvailable = _onnx?.IsAvailable == true ? 1 : 0, OnnxModelVersion = _onnx?.ModelVersion,
                OcrEngine = _ocrService?.EngineLabel, AudioEvents = _audioEvents, AudioRunning = _audioMonitor != null, AudioError = _audioError,
                EventsGenerated = _eventsGenerated, EventsAccepted = _eventsAccepted, EventsBudgetDropped = _eventsBudgetDropped,
                MediaBudgetDropped = _mediaBudgetDropped, MediaFramesIncluded = _mediaFramesIncluded, MediaEncodeSkipped = _mediaEncodeSkipped,
                DedupSuppressed = _dedupSuppressed, RateLimited = _rateLimited,
                ChangeScoreAvg = _framesCaptured > 0 ? Math.Round(_changeScoreSum / _framesCaptured, 4) : 0,
                ChangeScoreMax = Math.Round(_changeScoreMax, 4), AdaptiveBurstEntries = _burstEntries, AdaptiveActiveEntries = _activeEntries,
                CaptureMsAvg = Math.Round(Average(_captureMsSamples), 2), DiffMsAvg = Math.Round(Average(_diffMsSamples), 2),
                OcrMsAvg = Math.Round(Average(_ocrMsSamples), 2), OcrMsP95 = Math.Round(Percentile(_ocrMsSamples, 0.95), 2),
                OnnxMsAvg = Math.Round(Average(_onnxMsSamples), 2), OnnxMsP95 = Math.Round(Percentile(_onnxMsSamples, 0.95), 2),
                RecognitionMsAvg = Math.Round(Average(_recognitionMsSamples), 2), RecognitionMsP95 = Math.Round(Percentile(_recognitionMsSamples, 0.95), 2),
                RecognitionMsLast = Math.Round(_lastRecognitionMs, 2), LastOcrMs = Math.Round(_lastOcrMs, 2),
            };
        }
    }

    private static void AddBounded(List<double> list, double value)
    {
        list.Add(value);
        if (list.Count > MaxLatencySamples) list.RemoveAt(0);
    }

    private static double Average(List<double> values)
    {
        if (values.Count == 0) return 0;
        double sum = 0; foreach (double v in values) sum += v; return sum / values.Count;
    }

    private static double Percentile(List<double> values, double p)
    {
        if (values.Count == 0) return 0;
        var sorted = values.OrderBy(v => v).ToArray();
        int idx = (int)Math.Ceiling(p * sorted.Length) - 1;
        return sorted[Math.Clamp(idx, 0, sorted.Length - 1)];
    }

    public async ValueTask DisposeAsync()
    {
        if (_disposed) return;
        _disposed = true;
        await StopAsync().ConfigureAwait(false);
        _stateSignal.Dispose();
    }
}
