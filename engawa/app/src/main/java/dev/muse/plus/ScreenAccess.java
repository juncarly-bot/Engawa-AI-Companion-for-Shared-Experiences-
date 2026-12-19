package dev.muse.plus;

import android.accessibilityservice.AccessibilityService;
import android.app.KeyguardManager;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.util.Base64;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;
import com.google.mlkit.common.MlKit;
import com.google.mlkit.vision.common.InputImage;
import com.google.mlkit.vision.text.TextRecognizer;
import com.google.mlkit.vision.text.TextRecognition;
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions;
import com.google.mlkit.vision.text.japanese.JapaneseTextRecognizerOptions;
import java.io.ByteArrayOutputStream;
import java.util.ArrayDeque;
import java.util.function.Consumer;

public final class ScreenAccess extends AccessibilityService {
    record Target(int id, String app) {}
    /**
     * One captured frame. Beyond the dHash and text, pure-Java visual statistics (research Tier 1C) are carried:
     * border red ratio, centre gold ratio, Laplacian motion variance, brightness and the composed motionScore that
     * feeds AutonomyTypes.Frame instead of the hardcoded 0.0. Older constructors keep zeroed stats.
     */
    record Frame(String app, String text, long hash, String image, long capturedAt, String lower,
                 VisualStats.Stats stats, ScreenChangeAnalyzer.Grid grid) {
        Frame(String app, String text, long hash, String image, long capturedAt, String lower, VisualStats.Stats stats) {
            this(app, text, hash, image, capturedAt, lower, stats, ScreenChangeAnalyzer.Grid.EMPTY);
        }
        Frame(String app, String text, long hash, String image, long capturedAt, String lower) {
            this(app, text, hash, image, capturedAt, lower, VisualStats.Stats.EMPTY, ScreenChangeAnalyzer.Grid.EMPTY);
        }
        Frame(String app, String text, long hash, String image, long capturedAt) {
            this(app, text, hash, image, capturedAt, null, VisualStats.Stats.EMPTY, ScreenChangeAnalyzer.Grid.EMPTY);
        }
        double motionScore() { return stats.motionScore(); }
        double borderRedRatio() { return stats.borderRedRatio(); }
        double centerGoldRatio() { return stats.centerGoldRatio(); }
        double laplacianMotionVar() { return stats.laplacianMotionVar(); }
        double brightness() { return stats.brightness(); }
    }
    static ScreenAccess active;
    private static boolean mlKitReady;

    // ML Kit is process-wide. Both service rebinds and diagnostic readers share this initializer.
    static synchronized void ensureOcr(android.content.Context context) {
        if (mlKitReady) return;
        MlKit.initialize(context.getApplicationContext());
        mlKitReady = true;
    }
    private TextRecognizer ocr;
    private boolean chinese;
    private long lastCapture;
    private boolean captureInFlight;
    private long privacyGenerationSeen = -1;
    // Phase 10 Stage 7 HGB7 shadow mode (never drives decisions; only compared against ScreenChangeAnalyzer).
    private Hgb7Shadow hgb7Shadow;
    private boolean hgb7Loaded;
    private volatile long hgb7Hash;
    private volatile double hgb7Prob = Double.NaN;
    private long hgb7Comparisons, hgb7Agreements, hgb7LegacyPositive, hgb7ModelPositive;
    // Runtime optimization A: coalesce accessibility event bursts to at most one schedule() evaluation per 250 ms.
    static final long FORWARD_WINDOW_MS = 250;
    // Distinct packages seen inside one window are forwarded in order: last-event-wins would drop a permitted app
    // event when a transient system-bar/IME event follows it within 250 ms.
    private final java.util.LinkedHashSet<String> pendingForegrounds = new java.util.LinkedHashSet<>();
    private long lastForegroundNotify;
    private boolean coalescingScheduled;
    private final Runnable foregroundNotify = new Runnable() {
        @Override public void run() {
            coalescingScheduled = false;
            if (pendingForegrounds.isEmpty()) return;
            long now = SystemClock.uptimeMillis();
            long wait = FORWARD_WINDOW_MS - (now - lastForegroundNotify);
            if (wait > 0) { coalescingScheduled = true; main.postDelayed(this, wait); return; }
            lastForegroundNotify = now;
            var batch = new java.util.ArrayList<>(pendingForegrounds);
            pendingForegrounds.clear();
            for (String pkg : batch) MuseOverlay.screenChanged(pkg);
        }
    };
    // Runtime optimization C: reuse last OCR result on visually unchanged frames with bounded staleness.
    static final int OCR_REUSE_MAX_STREAK = 4;
    static final long OCR_REUSE_MAX_AGE_MS = 60_000L;
    private boolean haveOcrCache;
    private long lastOcrHash;
    private float[] lastOcrSignature;
    private int[] signaturePixels = new int[0];
    private String lastOcrText = "";
    private String lastOcrLower = null;
    private long lastOcrAt;
    private int ocrSkipsInRow;
    // Runtime optimization D(5): 1 s playbackSafe cache, invalidated on permission/app change.
    private String safeApp = "";
    private boolean safeResult;
    private long safeUntil;
    private String lastTargetApp = "";
    // Runtime optimization D(4): reusable downsample targets and pixel buffers (flag optScreenBufferReuse, default off).
    private Bitmap statBitmap, gridBitmap, hashBitmap;
    private int[] statPixels = new int[64 * 36];
    private int[] gridPixels = new int[32 * 18];
    private int[] hashPixels = new int[9 * 8];
    private final Paint scalePaint = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final Rect srcRect = new Rect();
    private final Rect dstRect = new Rect();
    private final Handler main = new Handler(Looper.getMainLooper());

    void invalidateOcrCache() { haveOcrCache = false; lastOcrSignature = null; ocrSkipsInRow = 0; }

    /** Phase 10 privacy audit: called whenever permissions/consent change or the foreground app switches. */
    void invalidatePrivacyCaches() {
        // OCR reuse, playbackSafe cache and HGB7 frame history are cleared on every permission/app change.
        lastCapture = 0;
        invalidateOcrCache();
        safeApp = "";
        safeResult = false;
        safeUntil = 0;
        if (hgb7Shadow != null) hgb7Shadow.reset();
        hgb7Prob = Double.NaN;
        hgb7Hash = 0;
    }

    private boolean bufferReuseEnabled() {
        return Store.get(this).prefs.getBoolean(RuntimeFlags.SCREEN_BUFFER_REUSE, false);
    }

    /** Called on the main thread after ScreenChangeAnalyzer produced its decision for this frame hash. */
    String compareHgb7Shadow(long frameHash, boolean legacyTrigger) {
        double p = hgb7Prob;
        if (!Double.isFinite(p) || hgb7Hash == 0 || hgb7Hash != frameHash) return "";
        boolean modelTrigger = p >= HgbScreenChangeModel.DEFAULT_THRESHOLD;
        hgb7Comparisons++;
        if (legacyTrigger) hgb7LegacyPositive++;
        if (modelTrigger) hgb7ModelPositive++;
        if (legacyTrigger == modelTrigger) hgb7Agreements++;
        return "hgb7Shadow p=" + String.format(java.util.Locale.ROOT, "%.3f", p) + " model=" + modelTrigger
                + " legacy=" + legacyTrigger + " agree=" + hgb7Agreements + "/" + hgb7Comparisons
                + " legacyPos=" + hgb7LegacyPositive + " modelPos=" + hgb7ModelPositive;
    }

    String hgb7ShadowSummary() {
        return "hgb7 shadow comparisons=" + hgb7Comparisons + " agreements=" + hgb7Agreements
                + " legacyPositive=" + hgb7LegacyPositive + " modelPositive=" + hgb7ModelPositive;
    }

    private void evaluateHgb7Shadow(Bitmap scaled, long hash) {
        try {
            if (!Store.get(this).prefs.getBoolean("hgb7Shadow", false)) {
                hgb7Prob = Double.NaN;
                hgb7Hash = 0;
                return;
            }
            if (!hgb7Loaded) {
                hgb7Loaded = true;
                HgbScreenChangeModel model = HgbScreenChangeModel.loadAsset(this);
                if (model != null) hgb7Shadow = new Hgb7Shadow(model);
            }
            if (hgb7Shadow == null || scaled == null) return;
            Bitmap small = scaled.getWidth() == Hgb7Shadow.W && scaled.getHeight() == Hgb7Shadow.H ? scaled
                    : Bitmap.createScaledBitmap(scaled, Hgb7Shadow.W, Hgb7Shadow.H, true);
            int[] px = new int[Hgb7Shadow.W * Hgb7Shadow.H];
            small.getPixels(px, 0, Hgb7Shadow.W, 0, 0, Hgb7Shadow.W, Hgb7Shadow.H);
            if (small != scaled) small.recycle();
            double p = hgb7Shadow.feed(px, Hgb7Shadow.W, Hgb7Shadow.H);
            if (Double.isFinite(p)) {
                hgb7Hash = hash;
                hgb7Prob = p;
            }
        } catch (RuntimeException | OutOfMemoryError ignored) {
            hgb7Prob = Double.NaN;
        }
    }

    @Override protected void onServiceConnected() { active = this; }
    @Override public void onInterrupt() { MuseOverlay.screenInterrupted(); }
    @Override public void onDestroy() {
        if (active == this) active = null;
        main.removeCallbacks(foregroundNotify);
        pendingForegrounds.clear();
        coalescingScheduled = false;
        MuseOverlay.screenInterrupted();
        if (ocr != null) ocr.close();
        for (Bitmap small : new Bitmap[]{statBitmap, gridBitmap, hashBitmap}) {
            if (small != null && !small.isRecycled()) small.recycle();
        }
        statBitmap = gridBitmap = hashBitmap = null;
        super.onDestroy();
    }

    @Override public void onAccessibilityEvent(AccessibilityEvent event) {
        CharSequence pkg = event.getPackageName();
        if (pkg == null || pkg.toString().equals(getPackageName())) return;
        if(event.getEventType()==AccessibilityEvent.TYPE_VIEW_SCROLLED && scrollStarted>0 && event.getEventTime()>=scrollStarted
                && SystemClock.uptimeMillis()-scrollStarted<=2000 && (event.getScrollDeltaY()!=0 || event.getScrollY()>0))
            scrollWindow=event.getWindowId();
        if (!Store.get(this).prefs.getBoolean(RuntimeFlags.A11Y_COALESCING, true)) {
            MuseOverlay.screenChanged(pkg.toString());
            return;
        }
        if (pendingForegrounds.size() < 16) pendingForegrounds.add(pkg.toString());
        long wait = Math.max(0, FORWARD_WINDOW_MS - (SystemClock.uptimeMillis() - lastForegroundNotify));
        if (!coalescingScheduled) {
            coalescingScheduled = true;
            main.removeCallbacks(foregroundNotify);
            main.postDelayed(foregroundNotify, wait);
        }
    }

    private int scrollWindow=-1;
    private long scrollStarted;
    void beginScrollCheck(){scrollWindow=-1;scrollStarted=SystemClock.uptimeMillis();}
    boolean didScroll(Target t){return scrollWindow==t.id() && SystemClock.uptimeMillis()-scrollStarted<=2000;}
    boolean containsText(Target t,String query){
        String text=t.equals(target())?treeText(t.id()):null;
        return text!=null && text.contains(query);
    }
    boolean gestureAllowed() { return target() != null; }
    boolean playbackSafe(String app) {
        boolean cache = Store.get(this).prefs.getBoolean(RuntimeFlags.PLAYBACK_SAFE_CACHE, true);
        long now = SystemClock.uptimeMillis();
        if (cache && now < safeUntil && app != null && app.equals(safeApp)) return safeResult;
        Target current = target();
        boolean ok = current != null && current.app().equals(app) && treeText(current.id()) != null;
        if (cache) {
            safeApp = app == null ? "" : app;
            safeResult = ok;
            safeUntil = now + 1000;
        }
        return ok;
    }
    boolean stillOn(String app) {
        Target current = target();
        return current != null && current.app().equals(app);
    }

    record Snapshot(Target target,int structure) {}
    Snapshot snapshot(){
        Target t=target();
        if(t==null)return null;
        String text=treeText(t.id());
        return text==null?null:new Snapshot(t,text.hashCode());
    }

    java.util.List<String> buttonLabels(Snapshot expected){
        var result=new java.util.LinkedHashSet<String>();
        if(!expected.equals(snapshot()))return java.util.List.of();
        for(var w:getWindows()){
            if(w.getId()!=expected.target.id())continue;
            var nodes=new ArrayDeque<AccessibilityNodeInfo>();
            var root=w.getRoot();
            if(root==null)return java.util.List.of();
            nodes.add(root);
            int left=600;
            while(!nodes.isEmpty() && left-->0 && result.size()<16){
                var n=nodes.removeFirst();
                if(n.isVisibleToUser() && n.isEnabled() && n.isClickable() && !n.isEditable() && !n.isPassword()){
                    var value=n.getText()!=null?n.getText():n.getContentDescription();
                    if(value!=null && safeLabel(value.toString()))result.add(value.toString());
                }
                for(int i=0;i<Math.min(100,n.getChildCount());i++){
                    var child=n.getChild(i);
                    if(child!=null)nodes.add(child);
                }
            }
        }
        return java.util.List.copyOf(result);
    }

    static boolean safeLabel(String s){
        return s.length()<=36 && !s.isBlank() && !Rules.confidential(s)
                && !s.matches("(?is).*(購入|決済|送信|削除|消去|権限|許可|契約|注文|同意|登録|課金|支払|送金|承認|delete|buy|send|pay|allow|confirm|https?://|@|[\\r\\n]).*");
    }

    // Require an unambiguous visible accessible control. Never guess coordinates.
    AccessibilityNodeInfo control(Snapshot expected,String label){
        if(expected==null || !expected.equals(snapshot()))return null;
        AccessibilityNodeInfo found=null;
        for(var w:getWindows()){
            if(w.getId()!=expected.target.id())continue;
            var nodes=new ArrayDeque<AccessibilityNodeInfo>();
            var root=w.getRoot();
            if(root==null)return null;
            nodes.add(root);
            int count=0;
            while(!nodes.isEmpty() && ++count<=600){
                var n=nodes.removeFirst();
                if(n.isVisibleToUser() && n.isEnabled() && !n.isEditable() &&
                        (label.equals(n.getText()==null?"":n.getText().toString()) ||
                         label.equals(n.getContentDescription()==null?"":n.getContentDescription().toString()))){
                    var button=n;
                    for(int i=0;i<2 && button!=null && !button.isClickable();i++)button=button.getParent();
                    if(button!=null && button.isClickable() && button.isEnabled() && button.isVisibleToUser()){
                        if(found!=null && !found.equals(button))return null;
                        found=button;
                    }
                }
                for(int i=0;i<Math.min(100,n.getChildCount());i++){
                    var child=n.getChild(i);
                    if(child!=null)nodes.add(child);
                }
            }
            if(!nodes.isEmpty())return null;
        }
        return found;
    }
    String foregroundApp() {
        Target t=target();
        return t==null ? "" : t.app();
    }

    /** Phase 10 F-007: fail closed when the foreground package is an enabled keyboard/IME. */
    private boolean isInputMethodPackage(String pkg) {
        try {
            var imm = getSystemService(android.view.inputmethod.InputMethodManager.class);
            if (imm == null) return true;
            for (var info : imm.getEnabledInputMethodList()) if (pkg.equals(info.getPackageName())) return true;
            for (var info : imm.getInputMethodList()) if (pkg.equals(info.getPackageName())) return true;
            return false;
        } catch (RuntimeException cannotClassify) {
            return true; // safety classification impossible: do not capture
        }
    }

    private Target target() {
        PowerManager power = getSystemService(PowerManager.class);
        if (!power.isInteractive() || getSystemService(KeyguardManager.class).isKeyguardLocked()) return null;
        Store store = Store.get(this);
        long generation = store.privacyGeneration();
        if (generation != privacyGenerationSeen) {
            privacyGenerationSeen = generation;
            invalidatePrivacyCaches();
        }
        // Privacy fail-closed: without explicit observation consent no screen capture/tool target is produced at all.
        // (The instrumented screen-observation tests set observe=true before binding the fixture reader.)
        if (!store.flag("observe")) return null;
        var windows = getWindows();
        // A display capture can include the IME and its private suggestions.
        for (var window : windows) if (window.getType() == AccessibilityWindowInfo.TYPE_INPUT_METHOD) return null;
        for (AccessibilityWindowInfo window : windows) {
            if (window.getType() != AccessibilityWindowInfo.TYPE_APPLICATION) continue;
            AccessibilityNodeInfo root = window.getRoot();
            if (root == null || root.getPackageName() == null) continue;
            String pkg = root.getPackageName().toString();
            if (pkg.equals(getPackageName())) return null;
            if (isInputMethodPackage(pkg)) return null;
            // Missing/null/unknown package names fail closed (Rules.permittedPackage returns false).
            if (!store.permitted(pkg)) return null;
            if (!pkg.equals(lastTargetApp)) {
                lastTargetApp = pkg;
                invalidateOcrCache();
                safeApp = "";
                safeResult = false;
                safeUntil = 0;
            }
            return new Target(window.getId(), pkg);
        }
        return null;
    }

    void capture(boolean includeImage, Consumer<Frame> success, Consumer<String> failure) {
        Target target = target();
        if (target == null) {
            failure.accept("画面参照には Android 14 以降と観察できるアプリの画面が必要です");
            return;
        }
        if (captureInFlight || SystemClock.uptimeMillis() - lastCapture < 1100) {
            failure.accept("画面の取得間隔を空けてください");
            return;
        }
        captureInFlight = true;
        lastCapture = SystemClock.uptimeMillis();
        Runnable timeout = () -> {
            captureInFlight = false;
            failure.accept("画面取得がタイムアウトしました");
        };
        final long started = lastCapture;
        main.postDelayed(timeout, 15000);
        try { takeScreenshotOfWindow(target.id(), getMainExecutor(), new TakeScreenshotCallback() {
            @Override public void onFailure(int error) {
                if (!pending(started)) return;
                finish(timeout);
                failure.accept("このウィンドウは撮影できません (コード " + error + ")");
            }
            @Override public void onSuccess(ScreenshotResult capture) {
                boolean reuseBuffers = bufferReuseEnabled();
                Bitmap drawn = null;
                try (var buffer = capture.getHardwareBuffer()) {
                    if (!pending(started)) return;
                    Bitmap hardware = Bitmap.wrapHardwareBuffer(buffer, capture.getColorSpace());
                    if (hardware != null) {
                        if (reuseBuffers) {
                            // D(4): draw the hardware buffer directly into one scaled software Bitmap.
                            try {
                                int srcW = hardware.getWidth(), srcH = hardware.getHeight();
                                if (srcW > 0 && srcH > 0) {
                                    int edge = Math.max(srcW, srcH);
                                    int dstW = edge <= 1280 ? srcW : Math.max(1, srcW * 1280 / edge);
                                    int dstH = edge <= 1280 ? srcH : Math.max(1, srcH * 1280 / edge);
                                    drawn = Bitmap.createBitmap(dstW, dstH, Bitmap.Config.ARGB_8888);
                                    Canvas canvas = new Canvas(drawn);
                                    srcRect.set(0, 0, srcW, srcH);
                                    dstRect.set(0, 0, dstW, dstH);
                                    canvas.drawBitmap(hardware, srcRect, dstRect, scalePaint);
                                }
                            } catch (RuntimeException | OutOfMemoryError failed) {
                                if (drawn != null) drawn.recycle();
                                drawn = null;
                            } finally {
                                hardware.recycle();
                            }
                        } else {
                            drawn = hardware.copy(Bitmap.Config.ARGB_8888, false);
                            hardware.recycle();
                        }
                    }
                }
                final Bitmap scaled = drawn;
                String structure = target.equals(target()) ? treeText(target.id()) : null;
                if (scaled == null || structure == null) {
                    if (scaled != null) scaled.recycle();
                    finish(timeout);
                    failure.accept("保護された画面、入力欄、または画面切替を検出しました");
                    return;
                }
                long hash = differenceHash(scaled);
                // Stage 7 HGB7 shadow evaluation on the same captured frame (opt-in, shadow only).
                evaluateHgb7Shadow(scaled, hash);
                // ~1 ms, 0 MB extra model: border red / centre gold / Laplacian motion / brightness (research Tier 1C).
                VisualStats.Stats stats = visualStats(scaled);
                ScreenChangeAnalyzer.Grid grid = screenGrid(scaled);
                int height=scaled.getHeight();
                String image = includeImage ? jpeg(scaled) : "";
                // The screenshot was accepted. If OCR stalls we can still safely use this window's structure.
                main.removeCallbacks(timeout);
                boolean ocrReuse = Store.get(ScreenAccess.this).prefs.getBoolean(RuntimeFlags.OCR_REUSE, true)
                        && Store.get(ScreenAccess.this).prefs.getBoolean("ocrStaticReuse", true)
                        && MuseOverlay.active != null && MuseOverlay.active.ocrReuseAllowed();
                // The coarse 32x18 bilinear grid and 9x8 dHash miss small text changes (e.g. "CAPTION ALPHA" ->
                // "CAPTION BETA" both produce an identical coarse grid/dHash), so OCR reuse uses a full-resolution
                // area-averaged 32x18 luminance signature computed directly from the scaled frame.
                float[] signature = ocrReuse ? ocrSignature(scaled) : null;
                boolean visualChanged = !haveOcrCache || hash != lastOcrHash || !sameAsLastOcr(signature);
                boolean reuseOcr = ocrReuse && !visualChanged && ocrSkipsInRow < OCR_REUSE_MAX_STREAK
                        && SystemClock.uptimeMillis() - lastOcrAt < OCR_REUSE_MAX_AGE_MS;
                if (reuseOcr) {
                    ocrSkipsInRow++;
                    scaled.recycle();
                    completeFrame(started, timeout, target, structure, lastOcrText, lastOcrLower, hash, image, stats, grid,
                            success, failure);
                    return;
                }
                ocrSkipsInRow = 0;
                Runnable textFallback = () -> {
                    haveOcrCache = false;
                    completeFrame(started, timeout, target, structure, "", null, hash, image, stats, grid, success, failure);
                };
                main.postDelayed(textFallback, 5500);
                try {
                    ensureOcr(ScreenAccess.this);
                    boolean useChinese = Store.get(ScreenAccess.this).flag("ocrChinese");
                    if (ocr == null || chinese != useChinese) {
                        if (ocr != null) ocr.close();
                        ocr = null;
                        chinese = useChinese;
                        invalidateOcrCache();
                        ocr = useChinese ? TextRecognition.getClient(new ChineseTextRecognizerOptions.Builder().build())
                                : TextRecognition.getClient(new JapaneseTextRecognizerOptions.Builder().build());
                    }
                    ocr.process(InputImage.fromBitmap(scaled, 0)).addOnCompleteListener(getMainExecutor(), result -> {
                        main.removeCallbacks(textFallback);
                        scaled.recycle();
                        String recognized = result.isSuccessful() ? result.getResult().getText() : "";
                        var lines=new java.util.LinkedHashSet<String>();
                        if(result.isSuccessful())for(var block:result.getResult().getTextBlocks())
                            for(var line:block.getLines()){
                                var box=line.getBoundingBox();
                                if(box!=null && box.centerY()*5>=height*3)
                                    lines.add(line.getText().replaceAll("\\s+",""));
                            }
                        String lower = result.isSuccessful() ? String.join(" ", lines) : null;
                        if (result.isSuccessful() && signature != null) {
                            lastOcrText = recognized; lastOcrLower = lower; lastOcrHash = hash;
                            lastOcrSignature = signature;
                            lastOcrAt = SystemClock.uptimeMillis(); haveOcrCache = true;
                        } else {
                            haveOcrCache = false;
                            lastOcrSignature = null;
                        }
                        completeFrame(started, timeout, target, structure, recognized, lower, hash, image, stats, grid,
                                success, failure);
                    });
                } catch (RuntimeException error) {
                    main.removeCallbacks(textFallback);
                    haveOcrCache = false;
                    scaled.recycle();
                    completeFrame(started, timeout, target, structure, "", null, hash, image, stats, grid, success, failure);
                }
            }
        }); } catch (SecurityException | IllegalStateException error) {
            finish(timeout);
            failure.accept("画面参照の権限を確認してください");
        }
    }

    /**
     * Full-resolution area-averaged 32x18 luminance signature (0..255). Unlike the 32x18 bilinear-filtered grid used by
     * ScreenChangeAnalyzer (which samples single points and can miss thin text), every source pixel contributes.
     */
    private float[] ocrSignature(Bitmap bitmap) {
        int w = bitmap.getWidth(), h = bitmap.getHeight();
        if (w < 32 || h < 18) return null;
        if (signaturePixels.length < w * h) signaturePixels = new int[w * h];
        bitmap.getPixels(signaturePixels, 0, w, 0, 0, w, h);
        final int gw = 32, gh = 18;
        float[] out = new float[gw * gh];
        for (int gy = 0; gy < gh; gy++) {
            int y0 = gy * h / gh, y1 = Math.max(y0 + 1, (gy + 1) * h / gh);
            for (int gx = 0; gx < gw; gx++) {
                int x0 = gx * w / gw, x1 = Math.max(x0 + 1, (gx + 1) * w / gw);
                long sum = 0;
                int count = 0;
                for (int y = y0; y < y1; y++) {
                    int row = y * w;
                    for (int x = x0; x < x1; x++) {
                        int p = signaturePixels[row + x];
                        sum += ((p >> 16) & 255) * 77 + ((p >> 8) & 255) * 150 + (p & 255) * 29;
                        count++;
                    }
                }
                out[gy * gw + gx] = count == 0 ? 0 : (float) (sum / (256.0 * count));
            }
        }
        return out;
    }

    /** OCR reuse is safe only when the coarse dHash matches AND no area cell changed by more than 2/255 (mean 0.1). */
    private boolean sameAsLastOcr(float[] signature) {
        float[] prev = lastOcrSignature;
        if (prev == null || signature == null || prev.length != signature.length) return false;
        double total = 0, max = 0;
        for (int i = 0; i < prev.length; i++) {
            double d = Math.abs(prev[i] - signature[i]);
            total += d;
            if (d > max) max = d;
        }
        return max <= 2.0 && total / prev.length <= 0.1;
    }

    /** Filters source into a reused ARGB_8888 target of the requested size (buffer reuse flag only). */
    private Bitmap downscale(Bitmap source, Bitmap target, int w, int h) {
        if (target == null || target.isRecycled() || target.getWidth() != w || target.getHeight() != h) {
            if (target != null && !target.isRecycled()) target.recycle();
            target = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        }
        Canvas canvas = new Canvas(target);
        srcRect.set(0, 0, source.getWidth(), source.getHeight());
        dstRect.set(0, 0, w, h);
        canvas.drawBitmap(source, srcRect, dstRect, scalePaint);
        return target;
    }

    /** Pure-Java statistics on a small copy of the already-captured frame; any failure keeps zeroed stats. */
    private VisualStats.Stats visualStats(Bitmap bitmap) {
        try {
            int w = Math.max(4, Math.min(64, bitmap.getWidth()));
            int h = Math.max(4, Math.min(36, Math.max(4, bitmap.getHeight() * w / Math.max(1, bitmap.getWidth()))));
            if (bufferReuseEnabled()) {
                statBitmap = downscale(bitmap, statBitmap, w, h);
                if (statPixels.length != w * h) statPixels = new int[w * h];
                statBitmap.getPixels(statPixels, 0, w, 0, 0, w, h);
                return VisualStats.analyze(statPixels, w, h);
            }
            Bitmap small = bitmap.getWidth() == w && bitmap.getHeight() == h ? bitmap
                    : Bitmap.createScaledBitmap(bitmap, w, h, true);
            int[] pixels = new int[w * h];
            small.getPixels(pixels, 0, w, 0, 0, w, h);
            if (small != bitmap) small.recycle();
            return VisualStats.analyze(pixels, w, h);
        } catch (RuntimeException | OutOfMemoryError unavailable) {
            return VisualStats.Stats.EMPTY;
        }
    }

    /** Phase 9: 32x18 luminance grid for dynamic region/pan/subtitle/HUD change analysis (pure Java, tiny). */
    private ScreenChangeAnalyzer.Grid screenGrid(Bitmap bitmap) {
        try {
            int w = 32, h = 18;
            if (bufferReuseEnabled()) {
                gridBitmap = downscale(bitmap, gridBitmap, w, h);
                if (gridPixels.length != w * h) gridPixels = new int[w * h];
                gridBitmap.getPixels(gridPixels, 0, w, 0, 0, w, h);
                return ScreenChangeAnalyzer.Grid.fromArgb(gridPixels, w, h, w, h);
            }
            Bitmap small = bitmap.getWidth() == w && bitmap.getHeight() == h ? bitmap
                    : Bitmap.createScaledBitmap(bitmap, w, h, true);
            int[] pixels = new int[w * h];
            small.getPixels(pixels, 0, w, 0, 0, w, h);
            if (small != bitmap) small.recycle();
            return ScreenChangeAnalyzer.Grid.fromArgb(pixels, w, h, w, h);
        } catch (RuntimeException | OutOfMemoryError unavailable) {
            return ScreenChangeAnalyzer.Grid.EMPTY;
        }
    }

    private void completeFrame(long started, Runnable timeout, Target target, String structure,
                               String recognized, String lower, long hash, String image, VisualStats.Stats stats,
                               ScreenChangeAnalyzer.Grid grid, Consumer<Frame> success, Consumer<String> failure) {
        if (!pending(started)) return;
        finish(timeout);
        if (!target.equals(target()) || treeText(target.id()) == null) {
            failure.accept("画面が切り替わりました");
            return;
        }
        String text = structure + "\n" + recognized;
        if (Rules.confidential(text)) { haveOcrCache = false; failure.accept("機密情報を検出したため観察を休止"); return; }
        success.accept(new Frame(target.app(), text.substring(0, Math.min(text.length(), 4500)), hash, image, started, lower, stats, grid));
    }

    private boolean pending(long started) { return captureInFlight && started == lastCapture; }
    private void finish(Runnable timeout) { main.removeCallbacks(timeout); captureInFlight = false; }

    private String treeText(int id) {
        for (AccessibilityWindowInfo window : getWindows()) {
            if (window.getId() != id) continue;
            AccessibilityNodeInfo root = window.getRoot();
            if (root == null) return null;
            StringBuilder content = new StringBuilder();
            ArrayDeque<AccessibilityNodeInfo> nodes = new ArrayDeque<>();
            nodes.add(root);
            int count = 0;
            while (!nodes.isEmpty() && count++ < 600) {
                AccessibilityNodeInfo node = nodes.removeFirst();
                if (node.isPassword() || node.isEditable() && node.isFocused()) return null;
                if (node.isVisibleToUser() && !node.isEditable() && content.length() < 4000) {
                    CharSequence text = node.getText();
                    if (text == null) text = node.getContentDescription();
                    if (text != null) content.append(text, 0, Math.min(text.length(), 400)).append('\n');
                }
                for (int i = 0; i < Math.min(node.getChildCount(), 100); i++) {
                    AccessibilityNodeInfo child = node.getChild(i);
                    if (child != null) nodes.addLast(child);
                }
            }
            return nodes.isEmpty() && !Rules.confidential(content.toString()) ? content.toString() : null;
        }
        return null;
    }

    private long differenceHash(Bitmap bitmap) {
        int w = 9, h = 8;
        if (bufferReuseEnabled()) {
            hashBitmap = downscale(bitmap, hashBitmap, w, h);
            if (hashPixels.length != w * h) hashPixels = new int[w * h];
            hashBitmap.getPixels(hashPixels, 0, w, 0, 0, w, h);
            long hash = 0;
            for (int y = 0; y < 8; y++) {
                for (int x = 0; x < 8; x++) {
                    int a = grey(hashPixels[y * w + x]);
                    int b = grey(hashPixels[y * w + x + 1]);
                    hash = (hash << 1) | (a > b ? 1 : 0);
                }
            }
            return hash;
        }
        Bitmap tiny = Bitmap.createScaledBitmap(bitmap, 9, 8, true);
        long hash = 0;
        for (int y = 0; y < 8; y++) {
            for (int x = 0; x < 8; x++) {
                int a = grey(tiny.getPixel(x, y));
                int b = grey(tiny.getPixel(x + 1, y));
                hash = (hash << 1) | (a > b ? 1 : 0);
            }
        }
        if (tiny != bitmap) tiny.recycle();
        return hash;
    }
    private static int grey(int argb) { return ((argb >> 16) & 255) + ((argb >> 8) & 255) + (argb & 255); }
    private static String jpeg(Bitmap bitmap) {
        ByteArrayOutputStream stream = new ByteArrayOutputStream();
        bitmap.compress(Bitmap.CompressFormat.JPEG, 72, stream);
        return Base64.encodeToString(stream.toByteArray(), Base64.NO_WRAP);
    }
}
