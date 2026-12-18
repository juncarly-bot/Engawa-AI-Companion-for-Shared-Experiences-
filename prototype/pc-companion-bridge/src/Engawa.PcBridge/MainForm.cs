using System.Drawing.Imaging;
using System.Globalization;
using System.Net;
using System.Text;
using System.Text.Json;
using Engawa.PcBridge.Capture;
using Engawa.PcBridge.Networking;
using Engawa.PcBridge.Protocol;
using Engawa.PcBridge.Security;
using Engawa.PcBridge.Util;

namespace Engawa.PcBridge;

/// <summary>
/// Windows control panel. Acquisition never starts from startup flags or persisted settings:
/// the user must select a window, tick explicit consent, and press the start button.
/// </summary>
public sealed class MainForm : Form
{
    private static readonly Color DeepTeal = Color.FromArgb(38, 70, 83);
    private static readonly Color Paper = Color.FromArgb(247, 245, 240);
    private static readonly Color MutedText = Color.FromArgb(95, 100, 105);
    private static readonly Color Accent = Color.FromArgb(42, 111, 107);
    private static readonly Color Warn = Color.FromArgb(176, 84, 44);

    private readonly AppConfig _cfg;
    private readonly string _stateDir;
    private readonly string _configPath;
    private readonly string? _screenshotPath;
    private readonly BridgeRuntime _runtime;
    private readonly System.Windows.Forms.Timer _uiTimer = new() { Interval = 500 };
    private readonly List<string> _logLines = new();
    private readonly List<WindowInfo> _windows = new();
    private SplitContainer _split = null!;
    private bool _consentArmed;
    private bool _closing;
    private DateTimeOffset _inviteExpiresAt = DateTimeOffset.MinValue;
    private bool _inviteActive;

    // Controls
    private ComboBox _windowCombo = null!;
    private Button _refreshWindowsButton = null!;
    private Label _windowStatusLabel = null!;
    private CheckBox _screenConsentCheck = null!;
    private CheckBox _audioConsentCheck = null!;
    private Button _startButton = null!;
    private Button _pauseButton = null!;
    private Button _stopButton = null!;
    private ComboBox _modeCombo = null!;
    private ComboBox _fpsCombo = null!;
    private CheckBox _ocrCheck = null!;
    private TextBox _onnxDirBox = null!;
    private Button _browseOnnxButton = null!;
    private Button _applySettingsButton = null!;
    private Label _settingsStatusLabel = null!;
    private ComboBox _addressCombo = null!;
    private NumericUpDown _portNumeric = null!;
    private Button _listenButton = null!;
    private Label _listenStatusLabel = null!;
    private Button _inviteButton = null!;
    private Label _inviteExpiryLabel = null!;
    private TextBox _inviteTextBox = null!;
    private Button _copyInviteButton = null!;
    private Label _peerStatusLabel = null!;
    private Button _disconnectButton = null!;
    private Button _revokeAllButton = null!;
    private Label _stateValueLabel = null!;
    private Label _connValueLabel = null!;
    private Label _latencyValueLabel = null!;
    private Label _trafficValueLabel = null!;
    private Label _resourceValueLabel = null!;
    private Label _sessionValueLabel = null!;
    private Label _recognitionValueLabel = null!;
    private Label _dedupValueLabel = null!;
    private Label _targetValueLabel = null!;
    private TextBox _logBox = null!;

    public MainForm(AppConfig cfg, string stateDir, string configPath, string? screenshotPath)
    {
        _cfg = cfg.Clone();
        _cfg.Normalize();
        _stateDir = stateDir;
        _configPath = configPath;
        _screenshotPath = screenshotPath;

        Text = "Engawa PC Companion Bridge — 独立試作";
        Font = new Font("Yu Gothic UI", 9.5f, FontStyle.Regular, GraphicsUnit.Point);
        BackColor = Paper;
        StartPosition = FormStartPosition.CenterScreen;
        ClientSize = new Size(1240, 850);
        MinimumSize = new Size(1120, 720);
        AutoScaleMode = AutoScaleMode.Dpi;
        KeyPreview = false;

        _runtime = new BridgeRuntime(_cfg, _stateDir);
        _runtime.Log += OnRuntimeLog;
        _runtime.EngineStateChanged += (_, _) => SafeUi(UpdateInviteUiState);
        _runtime.PeerConnectionChanged += () => SafeUi(UpdateInviteUiState);

        BuildUi();
        Load += (_, _) =>
        {
            _runtime.StartCore();
            RefreshWindowList();
            UpdateControlStatesFromConfig();
            UpdateStatus();
            AppendBootstrapLog();
        };
        FormClosing += OnFormClosingHandler;
        FormClosed += (_, _) =>
        {
            try { _uiTimer.Stop(); _uiTimer.Dispose(); } catch { }
        };
        _uiTimer.Tick += (_, _) => UpdateStatus();
        _uiTimer.Start();
        Shown += (_, _) =>
        {
            try
            {
                _split.Panel1MinSize = 520;
                _split.Panel2MinSize = 480;
                _split.SplitterDistance = 610;
                _split.FixedPanel = FixedPanel.Panel1;
            }
            catch { }
            if (!string.IsNullOrEmpty(_screenshotPath))
            {
                var shotTimer = new System.Windows.Forms.Timer { Interval = 900 };
                shotTimer.Tick += (_, _) =>
                {
                    shotTimer.Stop();
                    try
                    {
                        using var bmp = new Bitmap(Width, Height);
                        DrawToBitmap(bmp, new Rectangle(0, 0, Width, Height));
                        string? dir = Path.GetDirectoryName(Path.GetFullPath(_screenshotPath!));
                        if (!string.IsNullOrEmpty(dir)) Directory.CreateDirectory(dir);
                        bmp.Save(_screenshotPath!, ImageFormat.Png);
                    }
                    catch { }
                    shotTimer.Dispose();
                    Close();
                };
                shotTimer.Start();
            }
        };
    }

    // ---------------- UI construction ----------------

    private void BuildUi()
    {
        var header = new Panel { Dock = DockStyle.Top, Height = 84, BackColor = DeepTeal, Padding = new Padding(18, 8, 18, 6) };
        var title = new Label { Text = "Engawa PC Companion Bridge", ForeColor = Color.White, Font = new Font("Yu Gothic UI", 16f, FontStyle.Bold), AutoSize = true, Location = new Point(18, 8) };
        var subtitle = new Label { Text = "PC の画面・再生音声のレベルをローカルネットワークで Android へ。明示的な許可なしに画面・音声は取得しません。", ForeColor = Color.FromArgb(220, 232, 230), Font = new Font("Yu Gothic UI", 9f), AutoSize = true, Location = new Point(21, 52) };
        header.Controls.Add(title);
        header.Controls.Add(subtitle);

        _split = new SplitContainer { Dock = DockStyle.Fill, BackColor = Paper, SplitterWidth = 6 };
        var split = _split;
        Controls.Add(split);
        Controls.Add(header);
        split.BringToFront();

        var leftFlow = new FlowLayoutPanel
        {
            Dock = DockStyle.Fill, FlowDirection = FlowDirection.TopDown, WrapContents = false, AutoScroll = true,
            BackColor = Paper, Padding = new Padding(8, 8, 8, 16),
        };
        split.Panel1.Controls.Add(leftFlow);

        leftFlow.Controls.Add(BuildTargetGroup());
        leftFlow.Controls.Add(BuildConsentGroup());
        leftFlow.Controls.Add(BuildRecognitionGroup());
        leftFlow.Controls.Add(BuildConnectionGroup());

        var rightPanel = new Panel { Dock = DockStyle.Fill, BackColor = Paper, Padding = new Padding(6, 8, 10, 10) };
        split.Panel2.Controls.Add(rightPanel);
        var statusGroup = BuildStatusGroup();
        statusGroup.Dock = DockStyle.Top;
        var logGroup = BuildLogGroup();
        logGroup.Dock = DockStyle.Fill;
        rightPanel.Controls.Add(logGroup);
        rightPanel.Controls.Add(statusGroup);
    }

    private static GroupBox MakeGroup(string title, int width = 548)
    {
        return new GroupBox
        {
            Text = title, Font = new Font("Yu Gothic UI", 9.5f, FontStyle.Bold), ForeColor = DeepTeal,
            Width = width, MinimumSize = new Size(width, 0), AutoSize = true, AutoSizeMode = AutoSizeMode.GrowOnly,
            Padding = new Padding(10, 6, 10, 10), Margin = new Padding(4, 4, 4, 8), BackColor = Paper,
        };
    }

    private static TableLayoutPanel MakeTable(int columns, params float[] percents)
    {
        var table = new TableLayoutPanel
        {
            Dock = DockStyle.Top, AutoSize = true, AutoSizeMode = AutoSizeMode.GrowAndShrink,
            ColumnCount = columns, RowCount = 0, Margin = new Padding(0), Padding = new Padding(0),
            Font = new Font("Yu Gothic UI", 9.5f, FontStyle.Regular), ForeColor = Color.FromArgb(35, 35, 35),
        };
        for (int i = 0; i < columns; i++)
            table.ColumnStyles.Add(new ColumnStyle(SizeType.Percent, i < percents.Length ? percents[i] : 100f / columns));
        return table;
    }

    private static void AddRow(TableLayoutPanel table, params Control[] controls)
    {
        int row = table.RowCount++;
        table.RowStyles.Add(new RowStyle(SizeType.AutoSize));
        for (int i = 0; i < controls.Length; i++)
        {
            var c = controls[i];
            c.Margin = new Padding(2, 3, 2, 3);
            table.Controls.Add(c, i, row);
        }
    }

    private static void AddFull(TableLayoutPanel table, Control control)
    {
        int row = table.RowCount++;
        table.RowStyles.Add(new RowStyle(SizeType.AutoSize));
        control.Margin = new Padding(2, 3, 2, 3);
        table.Controls.Add(control, 0, row);
        table.SetColumnSpan(control, table.ColumnCount);
    }

    private static Label Hint(string text) => new()
    {
        Text = text, AutoSize = true, MaximumSize = new Size(500, 0), ForeColor = MutedText,
        Font = new Font("Yu Gothic UI", 8.5f), Margin = new Padding(2, 2, 2, 2),
    };

    private static Button Btn(string text, EventHandler click, int minWidth = 0)
    {
        var b = new Button
        {
            Text = text, AutoSize = true, AutoSizeMode = AutoSizeMode.GrowAndShrink, FlatStyle = FlatStyle.System,
            Padding = new Padding(8, 3, 8, 3), Margin = new Padding(2, 3, 2, 3), UseVisualStyleBackColor = true,
        };
        if (minWidth > 0) b.MinimumSize = new Size(minWidth, 0);
        b.Click += click;
        return b;
    }

    private GroupBox BuildTargetGroup()
    {
        var g = MakeGroup("1. 対象ウィンドウ");
        var t = MakeTable(2, 82, 18);
        _windowCombo = new ComboBox { Dock = DockStyle.Fill, DropDownStyle = ComboBoxStyle.DropDownList, IntegralHeight = false, MaxDropDownItems = 16 };
        _windowCombo.SelectedIndexChanged += (_, _) => UpdateSelectedWindowLabel();
        _refreshWindowsButton = Btn("更新", (_, _) => { StopConsentIfNeededForRefresh(); RefreshWindowList(); }, 72);
        AddRow(t, _windowCombo, _refreshWindowsButton);
        _windowStatusLabel = new Label { Text = "ウィンドウを選択してください。", AutoSize = true, MaximumSize = new Size(500, 0), ForeColor = MutedText, Font = new Font("Yu Gothic UI", 8.5f) };
        AddFull(t, _windowStatusLabel);
        AddFull(t, Hint("ゲーム・動画・読書・作業のウィンドウを選びます。パスワード管理、認証情報、金融、DRM 保護ストリーミング等は自動で除外表示されます。"));
        g.Controls.Add(t);
        return g;
    }

    private GroupBox BuildConsentGroup()
    {
        var g = MakeGroup("2. 観察の許可（明示的同意）");
        var t = MakeTable(1, 100);
        _screenConsentCheck = new CheckBox { Text = "画面の観察を許可する（この操作で初めて画面取得を開始）", AutoSize = true, Font = new Font("Yu Gothic UI", 9.5f), ForeColor = Color.FromArgb(35, 35, 35) };
        _screenConsentCheck.CheckedChanged += (_, _) =>
        {
            _audioConsentCheck.Enabled = _screenConsentCheck.Checked && !_consentArmed;
            if (!_screenConsentCheck.Checked) _audioConsentCheck.Checked = false;
            UpdateConsentButtons();
        };
        AddFull(t, _screenConsentCheck);
        _audioConsentCheck = new CheckBox { Text = "再生音声のレベル観測も許可する（WASAPI loopback・音声は保存/送信しません）", AutoSize = true, Enabled = false, Font = new Font("Yu Gothic UI", 9.5f), ForeColor = Color.FromArgb(35, 35, 35) };
        AddFull(t, _audioConsentCheck);
        AddFull(t, Hint("同意は設定に保存されません。停止またはアプリ終了で無効になります。生の映像・音声は標準で保存しません。保護コンテンツ等は対象外です。"));
        var buttons = new FlowLayoutPanel { AutoSize = true, FlowDirection = FlowDirection.LeftToRight, WrapContents = true, Margin = new Padding(0) };
        _startButton = Btn("同意して観察を開始", (_, _) => OnStartClicked(), 160);
        _startButton.BackColor = Color.FromArgb(222, 238, 232);
        _pauseButton = Btn("一時停止", (_, _) => OnPauseClicked(), 96);
        _stopButton = Btn("停止（同意を取り消す）", (_, _) => StopConsent(), 150);
        buttons.Controls.Add(_startButton);
        buttons.Controls.Add(_pauseButton);
        buttons.Controls.Add(_stopButton);
        AddFull(t, buttons);
        g.Controls.Add(t);
        return g;
    }

    private GroupBox BuildRecognitionGroup()
    {
        var g = MakeGroup("3. 認識設定（3方式の比較）");
        var t = MakeTable(2, 24, 76);
        _modeCombo = new ComboBox { Dock = DockStyle.Fill, DropDownStyle = ComboBoxStyle.DropDownList };
        _modeCombo.Items.AddRange(new object[]
        {
            "A — 軽量認識（フレーム差分 + OCR、イベントのみ送信）",
            "B — 必要時に圧縮画像を送信（認識はスマホ側）",
            "C — ONNX 構造化（OCR + Stage6 HUD CNN、構造化結果）",
        });
        AddRow(t, new Label { Text = "方式", AutoSize = true, Anchor = AnchorStyles.Left }, _modeCombo);

        _fpsCombo = new ComboBox { Dock = DockStyle.Fill, DropDownStyle = ComboBoxStyle.DropDownList };
        _fpsCombo.Items.AddRange(new object[] { "adaptive（適応：0.5 / 2 / 5 fps）", "0.5 fps", "1 fps", "2 fps", "5 fps" });
        AddRow(t, new Label { Text = "観察頻度", AutoSize = true, Anchor = AnchorStyles.Left }, _fpsCombo);

        _ocrCheck = new CheckBox { Text = "OCR を有効にする（A/C。B は画像を送るため PC 側 OCR なし）", AutoSize = true };
        AddFull(t, _ocrCheck);

        var onnxRow = MakeTable(2, 78, 22);
        _onnxDirBox = new TextBox { Dock = DockStyle.Fill };
        _browseOnnxButton = Btn("参照…", (_, _) => BrowseOnnxFolder(), 70);
        AddRow(onnxRow, _onnxDirBox, _browseOnnxButton);
        AddFull(t, new Label { Text = "ONNX モデルフォルダ（モード C: s6_game_hud_cnn.onnx）", AutoSize = true });
        AddFull(t, onnxRow);
        AddFull(t, Hint("Stage6 の既存 ONNX モデルを任意で利用します。未設定でもモード C は OCR のみで動作します。モデルは合成ミニゲーム学習のため、出力は「不確実」として送信します。"));
        _applySettingsButton = Btn("設定を反映（待機中でも変更可）", (_, _) => ApplySettings(), 210);
        AddFull(t, _applySettingsButton);
        _settingsStatusLabel = new Label { AutoSize = true, MaximumSize = new Size(500, 0), ForeColor = MutedText, Font = new Font("Yu Gothic UI", 8.5f) };
        AddFull(t, _settingsStatusLabel);
        g.Controls.Add(t);
        return g;
    }

    private GroupBox BuildConnectionGroup()
    {
        var g = MakeGroup("4. 接続とペアリング（ローカルネットワークのみ）");
        var t = MakeTable(2, 72, 28);
        _addressCombo = new ComboBox { Dock = DockStyle.Fill, DropDownStyle = ComboBoxStyle.DropDownList };
        AddRow(t, new Label { Text = "待受アドレス", AutoSize = true, Anchor = AnchorStyles.Left }, _addressCombo);
        var portRow = new FlowLayoutPanel { AutoSize = true, FlowDirection = FlowDirection.LeftToRight, WrapContents = false, Margin = new Padding(0) };
        _portNumeric = new NumericUpDown { Minimum = 1024, Maximum = 65535, Width = 86, Value = 47653 };
        _listenButton = Btn("接続待機を開始", (_, _) => _ = ToggleListenAsync(), 128);
        portRow.Controls.Add(new Label { Text = "ポート", AutoSize = true, Margin = new Padding(2, 7, 4, 0) });
        portRow.Controls.Add(_portNumeric);
        portRow.Controls.Add(_listenButton);
        AddFull(t, portRow);
        _listenStatusLabel = new Label { Text = "未待機 — 接続待機を開始してください。", AutoSize = true, MaximumSize = new Size(500, 0), ForeColor = MutedText, Font = new Font("Yu Gothic UI", 8.5f) };
        AddFull(t, _listenStatusLabel);
        AddFull(t, Hint("待受は選択した IP にだけバインドします（0.0.0.0 や公開アドレスは拒否）。ポート公開・UPnP・NAT 越えは行いません。LAN 接続には Windows ファイアウォールのプライベートネットワーク許可が必要な場合があります。"));
        var inviteRow = new FlowLayoutPanel { AutoSize = true, FlowDirection = FlowDirection.LeftToRight, WrapContents = true, Margin = new Padding(0) };
        _inviteButton = Btn("ペアリング招待を発行（3分有効）", (_, _) => IssueInvite(), 220);
        _inviteExpiryLabel = new Label { Text = "", AutoSize = true, ForeColor = Warn, Margin = new Padding(6, 8, 2, 3) };
        inviteRow.Controls.Add(_inviteButton);
        inviteRow.Controls.Add(_inviteExpiryLabel);
        AddFull(t, inviteRow);
        _inviteTextBox = new TextBox { Multiline = true, ReadOnly = true, ScrollBars = ScrollBars.Vertical, Height = 88, Dock = DockStyle.Fill, Font = new Font("Consolas", 8.5f), BackColor = Color.White };
        AddFull(t, _inviteTextBox);
        _copyInviteButton = Btn("招待 JSON をコピー", (_, _) => CopyInvite(), 150);
        AddFull(t, _copyInviteButton);
        AddFull(t, Hint("招待 JSON には一度限りの 256-bit 秘密が含まれます。Android 側テストクライアントへ安全に渡し、ログや共有先に残さないでください。ペアリング成功で即無効になります。"));
        _peerStatusLabel = new Label { Text = "未接続", AutoSize = true, Font = new Font("Yu Gothic UI", 10f, FontStyle.Bold), ForeColor = Warn };
        AddFull(t, _peerStatusLabel);
        var peerButtons = new FlowLayoutPanel { AutoSize = true, FlowDirection = FlowDirection.LeftToRight, WrapContents = true, Margin = new Padding(0) };
        _disconnectButton = Btn("接続を切断", (_, _) => DisconnectPeer(), 110);
        _revokeAllButton = Btn("全ペアリングを削除", (_, _) => RevokeAllClients(), 150);
        peerButtons.Controls.Add(_disconnectButton);
        peerButtons.Controls.Add(_revokeAllButton);
        AddFull(t, peerButtons);
        g.Controls.Add(t);
        return g;
    }

    private GroupBox BuildStatusGroup()
    {
        var g = new GroupBox
        {
            Text = "5. 状態・負荷・通信", Font = new Font("Yu Gothic UI", 10f, FontStyle.Bold), ForeColor = DeepTeal,
            Height = 474, Padding = new Padding(10, 6, 10, 8), BackColor = Paper, Margin = new Padding(0, 0, 0, 8),
        };
        var t = MakeTable(2, 23, 77);
        t.Dock = DockStyle.Fill;
        AddStatusRow(t, "観察状態", out _stateValueLabel);
        AddStatusRow(t, "接続", out _connValueLabel);
        AddStatusRow(t, "遅延・時刻同期", out _latencyValueLabel);
        AddStatusRow(t, "送信量・予算", out _trafficValueLabel);
        AddStatusRow(t, "CPU / RAM", out _resourceValueLabel);
        AddStatusRow(t, "観察実績", out _sessionValueLabel);
        AddStatusRow(t, "認識遅延", out _recognitionValueLabel);
        AddStatusRow(t, "重複排除・制限", out _dedupValueLabel);
        AddStatusRow(t, "対象", out _targetValueLabel);
        g.Controls.Add(t);
        return g;
    }

    private static void AddStatusRow(TableLayoutPanel t, string caption, out Label valueLabel)
    {
        int row = t.RowCount++;
        t.RowStyles.Add(new RowStyle(SizeType.AutoSize));
        var cap = new Label { Text = caption, AutoSize = true, ForeColor = MutedText, Font = new Font("Yu Gothic UI", 8.5f) };
        var val = new Label { Text = "—", AutoSize = true, MaximumSize = new Size(520, 0), Font = new Font("Yu Gothic UI", 9.5f, FontStyle.Bold), ForeColor = Color.FromArgb(30, 40, 45) };
        cap.Margin = new Padding(2, 3, 2, 3); val.Margin = new Padding(2, 2, 2, 2);
        t.Controls.Add(cap, 0, row);
        t.Controls.Add(val, 1, row);
        valueLabel = val;
    }

    private GroupBox BuildLogGroup()
    {
        var g = new GroupBox
        {
            Text = "イベントログ（ローカル表示のみ・既定で保存しません）", Font = new Font("Yu Gothic UI", 10f, FontStyle.Bold), ForeColor = DeepTeal,
            Padding = new Padding(10, 6, 10, 10), BackColor = Paper,
        };
        var layout = new TableLayoutPanel
        {
            Dock = DockStyle.Fill, ColumnCount = 1, RowCount = 2, Margin = new Padding(0), Padding = new Padding(0),
        };
        layout.ColumnStyles.Add(new ColumnStyle(SizeType.Percent, 100f));
        layout.RowStyles.Add(new RowStyle(SizeType.AutoSize));
        layout.RowStyles.Add(new RowStyle(SizeType.Percent, 100f));
        var top = new FlowLayoutPanel { Dock = DockStyle.Fill, AutoSize = true, FlowDirection = FlowDirection.LeftToRight, WrapContents = false, Margin = new Padding(0, 0, 0, 4) };
        var clearBtn = Btn("ログを消去", (_, _) => { _logLines.Clear(); _logBox.Clear(); }, 96);
        var saveBtn = Btn("ログを保存…", (_, _) => SaveLog(), 100);
        top.Controls.Add(clearBtn);
        top.Controls.Add(saveBtn);
        _logBox = new TextBox
        {
            Multiline = true, ReadOnly = true, ScrollBars = ScrollBars.Both, WordWrap = false, Dock = DockStyle.Fill,
            BackColor = Color.FromArgb(28, 33, 38), ForeColor = Color.FromArgb(220, 228, 224),
            Font = new Font("Consolas", 9f), BorderStyle = BorderStyle.FixedSingle, Margin = new Padding(0),
        };
        layout.Controls.Add(top, 0, 0);
        layout.Controls.Add(_logBox, 0, 1);
        g.Controls.Add(layout);
        return g;
    }

    // ---------------- startup / config ----------------

    private void AppendBootstrapLog()
    {
        AddLog("Engawa PC Companion Bridge 0.1.0 (independent prototype)");
        AddLog("明示的な同意なしに画面・音声は取得しません。生の映像・音声は保存しません。");
        AddLog($"待機中はまだ接続待機していません。アドレスを選び「接続待機を開始」を押してください。");
        AddLog($"OCR 利用可能言語: {Ocr.WindowsOcrService.DescribeAvailableLanguages()}");
        if (_runtime.Engine.Snapshot().OcrEngine == null)
        {
            // OCR service is created lazily when observation starts.
        }
    }

    private void UpdateControlStatesFromConfig()
    {
        _modeCombo.SelectedIndex = _cfg.Mode switch { "B" => 1, "C" => 2, _ => 0 };
        _fpsCombo.SelectedIndex = _cfg.FpsMode switch { "0.5" => 1, "1" => 2, "2" => 3, "5" => 4, _ => 0 };
        _ocrCheck.Checked = _cfg.EnableOcr;
        _onnxDirBox.Text = _cfg.OnnxModelDirectory;
        _portNumeric.Value = Math.Clamp(_cfg.Port, 1024, 65535);
        _addressCombo.Items.Clear();
        int selectedIndex = 0;
        var candidates = AddressPolicy.GetListenCandidates();
        for (int i = 0; i < candidates.Count; i++)
        {
            var (iface, addr) = candidates[i];
            _addressCombo.Items.Add(new AddressItem(iface, addr));
            if (addr.ToString() == _cfg.ListenAddress) selectedIndex = i;
        }
        if (_addressCombo.Items.Count > 0) _addressCombo.SelectedIndex = selectedIndex;
        _audioConsentCheck.Enabled = false;
        _pauseButton.Enabled = false;
        _stopButton.Enabled = false;
        _inviteButton.Enabled = false;
        _disconnectButton.Enabled = false;
        _settingsStatusLabel.Text = $"現在: モード {_cfg.Mode} / {_cfg.FpsMode} / OCR {(_cfg.EnableOcr ? "ON" : "OFF")}" + (_cfg.Mode == "C" ? $" / モデル {(_cfg.OnnxModelDirectory.Length > 0 ? _cfg.OnnxModelDirectory : "未設定")}" : "");
        UpdateConsentButtons();
    }

    private sealed class AddressItem
    {
        public string Label { get; }
        public IPAddress Address { get; }
        public AddressItem(string iface, IPAddress address) { Label = $"{iface}"; Address = address; }
        public override string ToString() => Label;
    }

    // ---------------- window list / consent ----------------

    private SensitiveContentPolicy CurrentPolicy() => new(_cfg.ExtraBlockedProcesses, _cfg.ExtraBlockedTitleKeywords);

    private void RefreshWindowList()
    {
        long? previousHandle = SelectedWindow()?.Handle.ToInt64();
        _windows.Clear();
        _windows.AddRange(WindowEnumerator.ListObservableWindows(CurrentPolicy(), Environment.ProcessId));
        _windowCombo.BeginUpdate();
        _windowCombo.Items.Clear();
        int restore = -1;
        for (int i = 0; i < _windows.Count; i++)
        {
            _windowCombo.Items.Add(_windows[i].DisplayName);
            if (previousHandle.HasValue && _windows[i].Handle.ToInt64() == previousHandle.Value) restore = i;
        }
        _windowCombo.EndUpdate();
        if (_windows.Count == 0) _windowCombo.SelectedIndex = -1;
        else
        {
            int firstAllowed = _windows.FindIndex(w => !w.IsBlocked);
            _windowCombo.SelectedIndex = restore >= 0 ? restore : (firstAllowed >= 0 ? firstAllowed : 0);
        }
        UpdateSelectedWindowLabel();
        AddLog($"ウィンドウ一覧を更新: {_windows.Count} 件（うち除外 {_windows.Count(w => w.IsBlocked)} 件）");
    }

    private WindowInfo? SelectedWindow()
    {
        int i = _windowCombo.SelectedIndex;
        return i >= 0 && i < _windows.Count ? _windows[i] : null;
    }

    private void UpdateSelectedWindowLabel()
    {
        var w = SelectedWindow();
        if (w == null) { _windowStatusLabel.Text = "対象ウィンドウがありません。"; _windowStatusLabel.ForeColor = Warn; return; }
        if (w.IsBlocked)
        {
            _windowStatusLabel.Text = $"選択不可: {SensitiveContentPolicy.DescribeReason(w.BlockReason)}（{w.ProcessName}, PID {w.ProcessId}）";
            _windowStatusLabel.ForeColor = Warn;
        }
        else
        {
            _windowStatusLabel.Text = $"選択中: {w.ProcessName} / PID {w.ProcessId} / {w.Title}";
            _windowStatusLabel.ForeColor = MutedText;
        }
        UpdateConsentButtons();
    }

    private void StopConsentIfNeededForRefresh()
    {
        if (_consentArmed) StopConsent();
    }

    private void UpdateConsentButtons()
    {
        var w = SelectedWindow();
        bool canArm = !_consentArmed && w != null && !w.IsBlocked;
        _startButton.Enabled = canArm;
        _screenConsentCheck.Enabled = !_consentArmed;
        _audioConsentCheck.Enabled = !_consentArmed && _screenConsentCheck.Checked;
        _windowCombo.Enabled = !_consentArmed;
        _refreshWindowsButton.Enabled = !_consentArmed;
        _pauseButton.Enabled = _consentArmed;
        _stopButton.Enabled = _consentArmed;
        _pauseButton.Text = _runtime.Engine.UserPaused ? "再開" : "一時停止";
    }

    private void OnStartClicked()
    {
        var w = SelectedWindow();
        if (w == null) { MessageBox.Show(this, "対象ウィンドウを選択してください。", "Engawa", MessageBoxButtons.OK, MessageBoxIcon.Information); return; }
        if (w.IsBlocked)
        {
            MessageBox.Show(this, "このウィンドウは機密アプリ・保護コンテンツ等の除外対象のため観察できません。\n" + SensitiveContentPolicy.DescribeReason(w.BlockReason), "Engawa — 除外対象", MessageBoxButtons.OK, MessageBoxIcon.Warning);
            return;
        }
        if (!_screenConsentCheck.Checked)
        {
            MessageBox.Show(this, "画面の観察を許可するチェックを入れてから開始してください。", "Engawa — 明示的同意", MessageBoxButtons.OK, MessageBoxIcon.Information);
            return;
        }
        try
        {
            _consentArmed = true;
            _runtime.Engine.SetTarget(TargetSelector.ForWindow(w));
            _runtime.Engine.SetConsent(true, _audioConsentCheck.Checked);
            AddLog($"観察の同意を記録しました: 対象={w.ProcessName} 音声レベル={(_audioConsentCheck.Checked ? "許可" : "なし")} モード={_cfg.Mode} 頻度={_cfg.FpsMode}");
        }
        catch (Exception ex)
        {
            _consentArmed = false;
            AddLog("開始に失敗: " + ex.Message);
            MessageBox.Show(this, "観察を開始できませんでした: " + ex.Message, "Engawa", MessageBoxButtons.OK, MessageBoxIcon.Error);
        }
        UpdateConsentButtons();
        UpdateStatus();
    }

    private void OnPauseClicked()
    {
        if (!_consentArmed) return;
        _runtime.Engine.SetUserPaused(!_runtime.Engine.UserPaused);
        UpdateConsentButtons();
        UpdateStatus();
    }

    private void StopConsent()
    {
        _consentArmed = false;
        try
        {
            _runtime.Engine.SetConsent(false, false);
            _runtime.Engine.SetUserPaused(false);
            _runtime.Engine.SetTarget(null);
        }
        catch { }
        _screenConsentCheck.Checked = false;
        _audioConsentCheck.Checked = false;
        AddLog("観察を停止し、同意を取り消しました。");
        UpdateConsentButtons();
        UpdateStatus();
    }

    // ---------------- settings ----------------

    private void BrowseOnnxFolder()
    {
        using var dlg = new FolderBrowserDialog
        {
            Description = "s6_game_hud_cnn.onnx（または _int8.onnx）があるフォルダを選択してください",
            UseDescriptionForTitle = true,
        };
        if (!string.IsNullOrWhiteSpace(_onnxDirBox.Text) && Directory.Exists(_onnxDirBox.Text)) dlg.SelectedPath = _onnxDirBox.Text;
        if (dlg.ShowDialog(this) == DialogResult.OK) _onnxDirBox.Text = dlg.SelectedPath;
    }

    private void ApplySettings()
    {
        _cfg.Mode = _modeCombo.SelectedIndex switch { 1 => "B", 2 => "C", _ => "A" };
        _cfg.FpsMode = _fpsCombo.SelectedIndex switch { 1 => "0.5", 2 => "1", 3 => "2", 4 => "5", _ => "adaptive" };
        _cfg.EnableOcr = _ocrCheck.Checked;
        _cfg.OnnxModelDirectory = _onnxDirBox.Text.Trim();
        _cfg.Normalize();
        _cfg.Save(_configPath);
        _runtime.Engine.UpdateConfig(_cfg);
        _settingsStatusLabel.Text = $"現在: モード {_cfg.Mode} / {_cfg.FpsMode} / OCR {(_cfg.EnableOcr ? "ON" : "OFF")}" + (_cfg.Mode == "C" ? $" / モデル {(_cfg.OnnxModelDirectory.Length > 0 ? _cfg.OnnxModelDirectory : "未設定")}" : "");
        AddLog($"設定を反映: モード={_cfg.Mode} 頻度={_cfg.FpsMode} OCR={(_cfg.EnableOcr ? "ON" : "OFF")} モデルフォルダ={(_cfg.OnnxModelDirectory.Length > 0 ? Path.GetFileName(_cfg.OnnxModelDirectory) : "未設定")}");
        if (_cfg.Mode == "C" && (_cfg.OnnxModelDirectory.Length == 0 || !Directory.Exists(_cfg.OnnxModelDirectory)))
            AddLog("注意: モード C の ONNX モデルフォルダが未設定/存在しません。OCR のみで動作します。");
    }

    // ---------------- connection / pairing ----------------

    private async Task ToggleListenAsync()
    {
        if (!_runtime.Server.IsListening)
        {
            if (_addressCombo.SelectedItem is not AddressItem item)
            {
                MessageBox.Show(this, "待受アドレスを選択してください。", "Engawa", MessageBoxButtons.OK, MessageBoxIcon.Information);
                return;
            }
            int port = (int)_portNumeric.Value;
            try
            {
                _runtime.StartListening(item.Address, port);
                _cfg.ListenAddress = item.Address.ToString();
                _cfg.Port = _runtime.Server.ActualPort;
                _cfg.Save(_configPath);
                _listenButton.Text = "待機を停止";
                _addressCombo.Enabled = false;
                _portNumeric.Enabled = false;
                _inviteButton.Enabled = true;
                AddLog($"接続待機を開始: {item.Address}:{_runtime.Server.ActualPort}（{(IPAddress.IsLoopback(item.Address) ? "この PC のみ" : "プライベート LAN")}）");
            }
            catch (Exception ex)
            {
                AddLog("待機開始に失敗: " + ex.Message);
                MessageBox.Show(this, "接続待機を開始できませんでした:\n" + ex.Message, "Engawa", MessageBoxButtons.OK, MessageBoxIcon.Warning);
            }
        }
        else
        {
            _listenButton.Enabled = false;
            try
            {
                await _runtime.StopListeningAsync();
                AddLog("接続待機を停止しました。");
            }
            catch (Exception ex) { AddLog("待機停止でエラー: " + ex.Message); }
            _listenButton.Enabled = true;
            _listenButton.Text = "接続待機を開始";
            _addressCombo.Enabled = true;
            _portNumeric.Enabled = true;
            _inviteButton.Enabled = false;
            _inviteActive = false;
            ClearInviteUi();
        }
        UpdateInviteUiState();
        UpdateStatus();
    }

    private void IssueInvite()
    {
        try
        {
            var invite = _runtime.CreateInvite(180);
            string json = JsonSerializer.Serialize(invite, JsonDefaults.Pretty);
            _inviteTextBox.Text = json.Replace("\r\n", "\n").Replace("\n", Environment.NewLine);
            _inviteExpiresAt = DateTimeOffset.FromUnixTimeMilliseconds(invite.ExpiresAt);
            _inviteActive = true;
            AddLog("ペアリング招待を発行しました（3分有効・一度限り）。秘密はログに記録していません。");
            UpdateInviteUiState();
        }
        catch (Exception ex)
        {
            MessageBox.Show(this, "招待を発行できません: " + ex.Message, "Engawa", MessageBoxButtons.OK, MessageBoxIcon.Warning);
        }
    }

    private void CopyInvite()
    {
        if (_inviteTextBox.TextLength == 0) return;
        try { Clipboard.SetText(_inviteTextBox.Text); AddLog("招待 JSON をクリップボードへコピーしました。"); }
        catch (Exception ex) { AddLog("クリップボードへコピーできません: " + ex.Message); }
    }

    private void ClearInviteUi()
    {
        _inviteTextBox.Clear();
        _inviteExpiryLabel.Text = "";
        _inviteExpiresAt = DateTimeOffset.MinValue;
    }

    private void UpdateInviteUiState()
    {
        if (!_runtime.Server.IsListening)
        {
            _inviteActive = false;
            _inviteButton.Enabled = false;
            _copyInviteButton.Enabled = false;
        }
        else
        {
            _inviteButton.Enabled = true;
            _copyInviteButton.Enabled = _inviteTextBox.TextLength > 0;
        }
        if (_inviteActive)
        {
            double remain = (_inviteExpiresAt - DateTimeOffset.UtcNow).TotalSeconds;
            if (remain <= 0)
            {
                _inviteActive = false;
                _inviteExpiryLabel.Text = "期限切れ — 新しく発行してください";
            }
            else _inviteExpiryLabel.Text = $"残り {Math.Ceiling(remain):0} 秒（一度限り）";
        }
        else if (_runtime.Server.IsListening) _inviteExpiryLabel.Text = _inviteExpiryLabel.Text.StartsWith("期限切れ") ? _inviteExpiryLabel.Text : "";
        _disconnectButton.Enabled = _runtime.Server.IsPeerConnected;
    }

    private void DisconnectPeer()
    {
        _runtime.Server.ActivePeer?.Close();
        AddLog("接続を切断しました（同意は保持。再接続で観察を再開します）。");
    }

    private void RevokeAllClients()
    {
        var result = MessageBox.Show(this, "すべてのペアリング済み端末を無効にします。接続中の端末も切断されます。よろしいですか？", "Engawa — ペアリング削除", MessageBoxButtons.YesNo, MessageBoxIcon.Warning);
        if (result != DialogResult.Yes) return;
        _runtime.Server.ActivePeer?.Close();
        int n = _runtime.Server.Pairing.RevokeAll();
        AddLog($"ペアリング済み端末を削除しました: {n} 件");
        MessageBox.Show(this, $"{n} 件のペアリングを無効にしました。", "Engawa", MessageBoxButtons.OK, MessageBoxIcon.Information);
    }

    // ---------------- live status / logs ----------------

    private void UpdateStatus()
    {
        if (_closing || IsDisposed) return;
        try
        {
            var cap = _runtime.Engine.Snapshot();
            var srv = _runtime.Server.GetStats();
            var res = _runtime.Resources.Snapshot();
            var budget = _runtime.Server.Budget.Snapshot();
            _stateValueLabel.Text = StateLabel(cap.State) + (string.IsNullOrEmpty(cap.StateReason) ? "" : $" — {cap.StateReason}");
            _stateValueLabel.ForeColor = cap.State == CaptureEngine.StateObserving ? Accent : cap.State == CaptureEngine.StateBlocked ? Warn : Color.FromArgb(30, 40, 45);

            if (_runtime.Server.IsPeerConnected)
            {
                _peerStatusLabel.Text = $"接続中: {srv.ActiveClientName}（{_runtime.Server.ActivePeer?.RemoteAddress}）";
                _peerStatusLabel.ForeColor = Accent;
                _connValueLabel.Text = $"接続中: {srv.ActiveClientName} / 再接続待ち {srv.PendingEvents} 件";
            }
            else
            {
                _peerStatusLabel.Text = _runtime.Server.IsListening ? "待機中 — 認証済みクライアントの接続待ち" : "未接続（接続待機を開始してください）";
                _peerStatusLabel.ForeColor = _runtime.Server.IsListening ? MutedText : Warn;
                _connValueLabel.Text = _runtime.Server.IsListening ? "待機中（クライアント未接続）" : "未待機";
            }
            _listenStatusLabel.Text = _runtime.Server.IsListening
                ? $"待機中: {_runtime.Server.BoundAddress}:{_runtime.Server.ActualPort}（{(_runtime.Server.BoundAddress != null && IPAddress.IsLoopback(_runtime.Server.BoundAddress) ? "この PC のみ" : "プライベート LAN")}）"
                : "未待機 — 接続待機を開始してください。";
            _latencyValueLabel.Text = srv.LastRttMs.HasValue
                ? $"RTT {srv.LastRttMs:0.0} ms / 時刻差 {srv.LastClockOffsetMs:+0.0;-0.0;0.0} ms / 接続 {srv.ConnectedSeconds:0.0} 秒"
                : "RTT 計測待ち（接続後に 3 秒ごとに測定）";
            _trafficValueLabel.Text = $"送信 {srv.OutboundRawBytes / 1024.0:0.0} KB（ペイロード {srv.OutboundPayloadBytes / 1024.0:0.0} KB）/ 予算残 {budget.TokensRemainingBytes / 1024.0:0.0} KB / 上限 {budget.CapacityBytes / 1024.0:0} KB/分";
            _resourceValueLabel.Text = $"Bridge CPU {res.BridgeCpuLastPctOneCore:0.0}%（1コア基準・平均 {res.BridgeCpuAvgPctOneCore:0.0}%）/ RAM {res.BridgeRamLastMb:0.0} MB / システム RAM {res.SystemRamUsedPct:0}%";
            _sessionValueLabel.Text = $"{(string.IsNullOrEmpty(cap.SessionId) ? "セッションなし" : cap.SessionId)} / 実測 {cap.CaptureFpsActual:0.00} fps（目標 {cap.LastTargetFps:0.0}）/ フレーム {cap.FramesCaptured}（黒 {cap.FramesBlack}・失敗 {cap.FramesFailed}）/ イベント {cap.EventsAccepted}";
            _recognitionValueLabel.Text = $"平均 {cap.RecognitionMsAvg:0.0} ms / p95 {cap.RecognitionMsP95:0.0} ms / OCR {cap.OcrMsAvg:0.0} ms（{cap.OcrRuns} 回）/ ONNX {(cap.OnnxAvailable == 1 ? $"{cap.OnnxMsAvg:0.0} ms（{cap.OnnxRuns} 回）" : "未使用")}";
            _dedupValueLabel.Text = $"重複抑制 {cap.DedupSuppressed} / 速度制限 {cap.RateLimited} / 予算落ち イベント {cap.EventsBudgetDropped}・画像 {cap.MediaBudgetDropped} / 画像同梱 {cap.MediaFramesIncluded}";
            var w = SelectedWindow();
            _targetValueLabel.Text = w == null ? "未選択" : $"{w.ProcessName} / PID {w.ProcessId} / {w.Title}" + (_runtime.Engine.ConsentAudio ? "（音声レベル観測あり）" : "");
            UpdateInviteUiState();
            UpdateConsentButtons();
        }
        catch { }
    }

    private static string StateLabel(string state) => state switch
    {
        CaptureEngine.StateAwaitingConsent => "同意待ち（取得停止中）",
        CaptureEngine.StateWaitingForPeer => "接続待ち（取得停止中）",
        CaptureEngine.StatePaused => "一時停止中（ユーザー操作）",
        CaptureEngine.StatePausedRemote => "一時停止中（スマホ操作）",
        CaptureEngine.StateWaitingForTarget => "対象ウィンドウ待ち（取得停止中）",
        CaptureEngine.StateBlocked => "観察不可（除外対象）",
        CaptureEngine.StateObserving => "観察中",
        CaptureEngine.StateError => "エラー",
        _ => state,
    };

    private void OnRuntimeLog(string message) => AddLog(message);

    private void AddLog(string message)
    {
        if (_closing) return;
        if (InvokeRequired)
        {
            try { BeginInvoke(new Action<string>(AddLog), message); } catch { }
            return;
        }
        if (IsDisposed) return;
        string line = $"[{DateTime.Now:HH:mm:ss.fff}] {message}";
        _logLines.Add(line);
        if (_logLines.Count > 500) _logLines.RemoveRange(0, _logLines.Count - 400);
        try
        {
            if (_logBox.TextLength > 0) _logBox.AppendText(Environment.NewLine);
            _logBox.AppendText(line);
            if (_logBox.Lines.Length > 600)
            {
                _logBox.Text = string.Join(Environment.NewLine, _logBox.Lines.Skip(_logBox.Lines.Length - 400));
                _logBox.SelectionStart = _logBox.TextLength;
                _logBox.ScrollToCaret();
            }
        }
        catch { }
    }

    private void SaveLog()
    {
        using var dlg = new SaveFileDialog { Filter = "テキストログ (*.txt)|*.txt", FileName = $"engawa-pc-bridge-log-{DateTime.Now:yyyyMMdd-HHmmss}.txt" };
        if (dlg.ShowDialog(this) != DialogResult.OK) return;
        try
        {
            File.WriteAllText(dlg.FileName, string.Join(Environment.NewLine, _logLines) + Environment.NewLine, new UTF8Encoding(false));
            AddLog("ログを保存しました: " + Path.GetFileName(dlg.FileName));
        }
        catch (Exception ex) { MessageBox.Show(this, "ログを保存できません: " + ex.Message, "Engawa", MessageBoxButtons.OK, MessageBoxIcon.Warning); }
    }

    private void SafeUi(Action action)
    {
        if (_closing || IsDisposed) return;
        if (InvokeRequired) { try { BeginInvoke(action); } catch { } }
        else { try { action(); } catch { } }
    }

    private void OnFormClosingHandler(object? sender, FormClosingEventArgs e)
    {
        _closing = true;
        try { _uiTimer.Stop(); } catch { }
        try { _runtime.Engine.SetConsent(false, false); } catch { }
        try { _cfg.Save(_configPath); } catch { }
        try { _runtime.DisposeAsync().AsTask().Wait(3000); } catch { }
    }
}
