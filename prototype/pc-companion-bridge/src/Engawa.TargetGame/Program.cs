using System.Diagnostics;
using System.Drawing.Drawing2D;
using System.Runtime.InteropServices;
using System.Text.Json;

namespace Engawa.TargetGame;

/// <summary>
/// Self-authored synthetic "game" window used ONLY as a controllable target for host
/// measurements and recovery tests. It is a GDI+ animation at 1024x600, not a commercial
/// GPU game; results must be reported as synthetic-target host measurements.
///
/// Frame pacing uses a dedicated scheduler thread that posts at most one paint request at a
/// time. If the UI thread is delayed by CPU contention, the scheduler misses that slot instead
/// of bursting catch-up frames, so FPS loss caused by background load is visible.
/// </summary>
internal static class Program
{
    [DllImport("winmm.dll")] private static extern uint timeBeginPeriod(uint uPeriod);
    [DllImport("winmm.dll")] private static extern uint timeEndPeriod(uint uPeriod);

    [STAThread]
    private static void Main(string[] args)
    {
        string title = "Engawa Target Game";
        double duration = 30;
        string? logPath = null;
        string? triggerFile = null;
        double measureSeconds = 0;
        double fpsCap = 60;
        bool staticScene = false;
        for (int i = 0; i < args.Length; i++)
        {
            if (args[i] == "--static") { staticScene = true; continue; }
            string a = args[i];
            string? next = i + 1 < args.Length ? args[i + 1] : null;
            if (a == "--title" && next != null) { title = next; i++; }
            else if (a == "--duration" && next != null && double.TryParse(next, System.Globalization.NumberStyles.Float, System.Globalization.CultureInfo.InvariantCulture, out double d)) { duration = d; i++; }
            else if (a == "--log" && next != null) { logPath = next; i++; }
            else if (a == "--trigger-file" && next != null) { triggerFile = next; i++; }
            else if (a == "--measure-seconds" && next != null && double.TryParse(next, System.Globalization.NumberStyles.Float, System.Globalization.CultureInfo.InvariantCulture, out double ms)) { measureSeconds = ms; i++; }
            else if (a == "--fps-cap" && next != null && double.TryParse(next, System.Globalization.NumberStyles.Float, System.Globalization.CultureInfo.InvariantCulture, out double f)) { fpsCap = Math.Clamp(f, 10, 240); i++; }
        }
        ApplicationConfiguration.Initialize();
        timeBeginPeriod(1);
        try
        {
            using var form = new GameForm(title, duration, logPath, fpsCap, triggerFile, measureSeconds, staticScene);
            Application.Run(form);
        }
        finally { timeEndPeriod(1); }
    }

    internal sealed class GameForm : Form
    {
        private readonly Stopwatch _clock = Stopwatch.StartNew();
        private readonly double _fpsCap;
        private readonly double _durationMs;
        private readonly string _titleText;
        private readonly string? _logPath;
        private readonly string? _triggerFile;
        private readonly bool _hasTriggerFile;
        private readonly double _measureSeconds;
        private readonly bool _staticScene;
        private volatile bool _running;
        private Thread? _renderThread;
        private int _paintRequested;
        private long _schedulerSkipped;
        private volatile bool _triggered;
        private volatile bool _measureAfterWarmup = true;
        private double _stopAtMs;
        private double _warmupUntilMs = 2500;
        private readonly List<double> _intervals = new();
        private double _lastPaintMs = -1;
        private long _paintedTotal;
        private long _paintedMeasured;
        private long _printPaintIgnored;
        private long _unscheduledPaintIgnored;
        private bool _inPrintMessage;
        private bool _scheduledPaint;
        private double _firstMeasuredMs, _lastMeasuredMs;
        private bool _finished;

        private readonly Font _hudFont = new("Segoe UI", 26f, FontStyle.Bold, GraphicsUnit.Pixel);
        private readonly Font _smallFont = new("Segoe UI", 18f, FontStyle.Bold, GraphicsUnit.Pixel);
        private readonly Font _subtitleFont = new("Segoe UI", 22f, FontStyle.Bold, GraphicsUnit.Pixel);
        private readonly Font _telemetryFont = new("Consolas", 13f, FontStyle.Regular, GraphicsUnit.Pixel);
        private readonly SolidBrush _white = new(Color.FromArgb(245, 245, 240));
        private readonly SolidBrush _hudBg = new(Color.FromArgb(235, 16, 22, 30));
        private readonly SolidBrush _accent = new(Color.FromArgb(255, 196, 66));
        private readonly SolidBrush _green = new(Color.FromArgb(82, 214, 128));
        private readonly SolidBrush _red = new(Color.FromArgb(236, 82, 92));
        private readonly SolidBrush _cyan = new(Color.FromArgb(74, 196, 232));
        private readonly SolidBrush _hpBg = new(Color.FromArgb(230, 52, 58, 70));
        private readonly SolidBrush _bodyBrush = new(Color.FromArgb(90, 190, 250));
        private readonly SolidBrush _glowBrush = new(Color.FromArgb(80, 255, 170, 70));
        private readonly SolidBrush _orbBrush = new(Color.FromArgb(255, 190, 82));
        private readonly SolidBrush _telemetryBrush = new(Color.FromArgb(140, 190, 205, 215));
        private readonly StringFormat _centerFormat = new() { Alignment = StringAlignment.Center, LineAlignment = StringAlignment.Center };
        private readonly Pen _gridPen = new(Color.FromArgb(46, 62, 84), 1f);
        private readonly Pen _flashPen = new(Color.FromArgb(220, 255, 226, 110), 5f);
        private readonly LinearGradientBrush _bgBrush = new(new Rectangle(0, 0, 1024, 600), Color.FromArgb(14, 24, 42), Color.FromArgb(52, 30, 62), 90f);

        public GameForm(string title, double durationSeconds, string? logPath, double fpsCap, string? triggerFile = null, double measureSeconds = 0, bool staticScene = false)
        {
            Text = title;
            _titleText = title;
            _staticScene = staticScene;
            _logPath = logPath;
            _triggerFile = triggerFile;
            _hasTriggerFile = !string.IsNullOrEmpty(triggerFile);
            _measureSeconds = measureSeconds;
            _fpsCap = fpsCap;
            _durationMs = durationSeconds * 1000.0;
            if (!string.IsNullOrEmpty(_triggerFile))
            {
                _triggered = false;
                _measureAfterWarmup = false;
                _stopAtMs = _durationMs + 5000; // safety auto-exit if trigger never arrives
            }
            ClientSize = new Size(1024, 600);
            FormBorderStyle = FormBorderStyle.FixedSingle;
            MaximizeBox = false;
            StartPosition = FormStartPosition.CenterScreen;
            BackColor = Color.FromArgb(12, 18, 28);
            DoubleBuffered = true;
            SetStyle(ControlStyles.AllPaintingInWmPaint | ControlStyles.OptimizedDoubleBuffer | ControlStyles.UserPaint, true);
            Shown += (_, _) =>
            {
                _clock.Restart();
                _warmupUntilMs = 2500;
                _running = true;
                _renderThread = new Thread(RenderLoop) { IsBackground = true, Name = "TargetGamePacer" };
                _renderThread.Start();
            };
            FormClosing += (_, _) =>
            {
                _running = false;
                try { _renderThread?.Join(800); } catch { }
                Finish(writeLog: true);
            };
        }

        private void RenderLoop()
        {
            double interval = 1000.0 / _fpsCap;
            double next = _clock.Elapsed.TotalMilliseconds + 40;
            int stableCount = 0;
            while (_running && !IsDisposed)
            {
                double now = _clock.Elapsed.TotalMilliseconds;

                // Trigger / stop handling
                if (!string.IsNullOrEmpty(_triggerFile))
                {
                    if (!_triggered && File.Exists(_triggerFile))
                    {
                        _triggered = true;
                        _warmupUntilMs = now;
                        _measureAfterWarmup = true;
                        _stopAtMs = now + (_measureSeconds > 0 ? _measureSeconds * 1000.0 : _durationMs);
                    }
                    if (_triggered && now >= _stopAtMs) { RequestClose(); break; }
                    if (!_triggered && now >= _durationMs + 5000) { RequestClose(); break; }
                }
                else if (now >= _durationMs) { RequestClose(); break; }

                if (now < next - 1.6) { Thread.Sleep(1); stableCount = 0; continue; }
                if (now < next) { Thread.SpinWait(120); continue; }

                if (Interlocked.CompareExchange(ref _paintRequested, 1, 0) == 0)
                {
                    try { BeginInvoke(new Action(PaintRequested)); }
                    catch (InvalidOperationException) { break; }
                }
                else
                {
                    Interlocked.Increment(ref _schedulerSkipped);
                }
                next += interval;
                if (next < now - interval) next = now + interval; // drop missed slots, never burst catch-up
                if (++stableCount > 100000) stableCount = 0;
            }
        }

        private void PaintRequested()
        {
            try
            {
                if (!IsDisposed && IsHandleCreated)
                {
                    _scheduledPaint = true;
                    try { Invalidate(); Update(); }
                    finally { _scheduledPaint = false; }
                }
            }
            finally { Interlocked.Exchange(ref _paintRequested, 0); }
        }

        private void RequestClose()
        {
            try { BeginInvoke(new Action(() => { Finish(writeLog: true); Close(); })); } catch { }
        }

        protected override void WndProc(ref Message m)
        {
            // PrintWindow (used by the bridge) sends WM_PRINT / WM_PRINTCLIENT to the target.
            // WinForms raises OnPaint for those messages too; they must not be counted as
            // displayed game frames, otherwise capture would inflate the measured game FPS.
            if (m.Msg == 0x0317 || m.Msg == 0x0318)
            {
                bool prev = _inPrintMessage;
                _inPrintMessage = true;
                try { base.WndProc(ref m); }
                finally { _inPrintMessage = prev; }
                return;
            }
            base.WndProc(ref m);
        }

        protected override void OnPaint(PaintEventArgs e)
        {
            base.OnPaint(e);
            double nowMs = _clock.Elapsed.TotalMilliseconds;
            RenderScene(e.Graphics, nowMs / 1000.0);
            if (_inPrintMessage) { Interlocked.Increment(ref _printPaintIgnored); return; }
            // Extra WM_PAINTs caused by DWM/PrintWindow invalidation are not paced game frames.
            if (!_scheduledPaint) { Interlocked.Increment(ref _unscheduledPaintIgnored); return; }
            RecordPaint(nowMs);
        }

        private void RecordPaint(double nowMs)
        {
            _paintedTotal++;
            bool measuring = _hasTriggerFile ? (_triggered && _measureAfterWarmup) : nowMs >= 2500;
            if (!measuring) return;
            if (_lastPaintMs >= 0)
            {
                double dt = nowMs - _lastPaintMs;
                if (dt > 0 && dt < 2000) _intervals.Add(dt);
            }
            if (_firstMeasuredMs == 0) _firstMeasuredMs = nowMs;
            _lastMeasuredMs = nowMs;
            _paintedMeasured++;
            _lastPaintMs = nowMs;
        }

        private void RenderScene(Graphics g, double t)
        {
            if (_staticScene) t = 1.0; // frozen frame for adaptive-idle tests
            g.SmoothingMode = SmoothingMode.None;
            g.TextRenderingHint = System.Drawing.Text.TextRenderingHint.AntiAliasGridFit;
            // Lightweight synthetic target: cached brushes/pens, solid fills, a few shapes.
            g.FillRectangle(_bgBrush, 0, 0, 1024, 600);
            g.FillRectangle(_glowBrush, 0, 400, 1024, 128);

            // Horizon / grid motion
            int scroll = (int)((t * 80) % 48);
            for (int x = -48 + scroll; x < 1024; x += 48) g.DrawLine(_gridPen, x, 120, 512 + (x - 512) / 2, 420);
            for (int i = 0; i < 8; i++)
            {
                int y = 160 + i * 36 + (int)((t * 30 + i * 7) % 36);
                if (y < 430) g.DrawLine(_gridPen, 0, y, 1024, y);
            }
            // Animated orb
            int ox = 512 + (int)(130 * Math.Sin(t * 0.7));
            int oy = 255 + (int)(28 * Math.Cos(t * 1.1));
            g.FillEllipse(_orbBrush, ox - 42, oy - 42, 84, 84);

            // Moving enemies / particles
            for (int i = 0; i < 8; i++)
            {
                double phase = t * (0.6 + (i % 5) * 0.17) + i * 1.31;
                int px = 80 + (i * 53) % 880 + (int)(34 * Math.Sin(phase));
                int py = 165 + (i % 5) * 42 + (int)(18 * Math.Cos(phase * 1.3));
                var brush = i % 3 == 0 ? _red : (i % 3 == 1 ? _cyan : _accent);
                g.FillRectangle(brush, px, py, 14 + (i % 3) * 4, 14 + (i % 3) * 4);
            }

            // Player character
            int playerX = 512 + (int)(185 * Math.Sin(t * 1.25));
            int playerY = 390 + (int)(18 * Math.Abs(Math.Sin(t * 3.0)));
            g.FillRectangle(_white, playerX - 18, playerY - 52, 36, 36);
            g.FillRectangle(_bodyBrush, playerX - 16, playerY - 18, 32, 34);
            g.FillRectangle(_accent, playerX - 24, playerY + 14, 48, 8);
            // Attack flashes
            int flash = (int)(t * 2.0) % 5;
            if (flash == 0) g.DrawArc(_flashPen, playerX - 60, playerY - 70, 120, 120, -50, 100);

            // -------- HUD (large high-contrast text for OCR) --------
            g.FillRectangle(_hudBg, 0, 0, 1024, 96);
            int score = 1000 + (int)(Math.Floor(t * 2.0) * 37) % 8000;
            int hp = Math.Max(5, 92 - (int)(t * 1.3) + (t % 4 < 1.2 ? 12 : 0));
            int combo = 2 + (int)(Math.Floor(t) % 5);
            string timeText = $"TIME {t:00.0}";
            g.DrawString($"SCORE {score:0000}", _hudFont, _white, 22, 14);
            g.DrawString($"HP {hp:000}/100", _smallFont, hp < 35 ? _red : _green, 22, 54);
            g.DrawString(timeText, _hudFont, _white, 402, 14);
            g.DrawString($"COMBO x{combo}", _smallFont, _accent, 690, 14);
            g.DrawString($"STAGE 1-{(int)(t / 8) + 1}", _smallFont, _cyan, 690, 54);
            // HP bar
            g.FillRectangle(_hpBg, 225, 60, 180, 14);
            g.FillRectangle(hp < 35 ? _red : _green, 227, 62, (int)(176 * hp / 100.0), 10);

            // Subtitle box (changes every 1.6s)
            string[] lines = { "The gate opens...", "Watch the left path!", "Boss approaches!", "Take the crystal!", "Victory is near.", "Keep moving forward!" };
            string subtitle = lines[(int)(t / 1.6) % lines.Length];
            g.FillRectangle(_hudBg, 160, 528, 704, 52);
            g.DrawString(subtitle, _subtitleFont, _white, new RectangleF(160, 528, 704, 52), _centerFormat);

            // Small corner telemetry (not required for OCR)
            g.DrawString($"target 1024x600  t={t:0.00}s", _telemetryFont, _telemetryBrush, 760, 572);
        }

        private void Finish(bool writeLog)
        {
            if (_finished) return;
            _finished = true;
            _running = false;
            if (!writeLog) return;
            try
            {
                double[] arr = _intervals.ToArray();
                Array.Sort(arr);
                double avgInterval = arr.Length > 0 ? arr.Average() : 0;
                double fpsAvg = avgInterval > 0 ? 1000.0 / avgInterval : 0;
                double elapsed = _lastMeasuredMs - _firstMeasuredMs;
                double pct(double p) => arr.Length == 0 ? 0 : arr[Math.Clamp((int)Math.Ceiling(p * arr.Length) - 1, 0, arr.Length - 1)];
                var proc = Process.GetCurrentProcess();
                var summary = new Dictionary<string, object?>
                {
                    ["title"] = _titleText,
                    ["fps_cap"] = _fpsCap,
                    ["static_scene"] = _staticScene,
                    ["measurement_trigger"] = string.IsNullOrEmpty(_triggerFile) ? "warmup" : "external_file",
                    ["triggered"] = string.IsNullOrEmpty(_triggerFile) ? true : _triggered,
                    ["warmup_ms"] = Math.Round(_warmupUntilMs, 1),
                    ["measured_seconds"] = Math.Round(elapsed / 1000.0, 3),
                    ["painted_total"] = _paintedTotal,
                    ["painted_measured"] = _paintedMeasured,
                    ["measured_fps_avg"] = Math.Round(fpsAvg, 3),
                    ["frame_ms_p50"] = Math.Round(pct(0.50), 3),
                    ["frame_ms_p95"] = Math.Round(pct(0.95), 3),
                    ["frame_ms_p99"] = Math.Round(pct(0.99), 3),
                    ["frame_ms_max"] = Math.Round(arr.Length > 0 ? arr[^1] : 0, 3),
                    ["interval_samples_first_40_ms"] = _intervals.Take(40).Select(v => Math.Round(v, 2)).ToList(),
                    ["frame_budget_ms"] = Math.Round(1000.0 / _fpsCap, 3),
                    ["frame_drops_over_1_5x_budget"] = arr.Count(v => v > 1500.0 / _fpsCap),
                    ["frame_drops_over_2x_budget"] = arr.Count(v => v > 2000.0 / _fpsCap),
                    ["scheduler_skipped_paint_slots"] = Interlocked.Read(ref _schedulerSkipped),
                    ["print_client_paints_ignored"] = Interlocked.Read(ref _printPaintIgnored),
                    ["unscheduled_paints_ignored"] = Interlocked.Read(ref _unscheduledPaintIgnored),
                    ["process_cpu_seconds"] = Math.Round(proc.TotalProcessorTime.TotalSeconds, 3),
                    ["working_set_mb"] = Math.Round(proc.WorkingSet64 / 1048576.0, 2),
                    ["note"] = "Self-authored synthetic GDI+ target; pacer requests at most one paint per interval and never bursts catch-up frames.",
                };
                if (!string.IsNullOrEmpty(_logPath))
                {
                    string? dir = Path.GetDirectoryName(Path.GetFullPath(_logPath));
                    if (!string.IsNullOrEmpty(dir)) Directory.CreateDirectory(dir);
                    File.WriteAllText(_logPath, JsonSerializer.Serialize(summary, new JsonSerializerOptions { WriteIndented = true }));
                }
            }
            catch { }
        }
    }
}
