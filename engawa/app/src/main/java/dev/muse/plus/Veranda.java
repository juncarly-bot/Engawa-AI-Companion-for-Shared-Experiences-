package dev.muse.plus;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffColorFilter;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * Full-bleed immersive Veranda (縁側) with independent painted scene, grounded character layer,
 * soft contact shadow, warm speech bubble, first-time hint, dock controls, and compact chat composer.
 * Child indices 0..4 stay [sky, actor, bubble, dock, editor] for layout & snapshot compatibility.
 */
final class Veranda extends FrameLayout {
    private final Store store;
    final VerandaScene sky;
    private final TextView actor, bubble, hint;
    private final LinearLayout dock;
    private final Composer editor;
    private final ChatPanel chat;
    private final Paint shadowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    private final PowerManager power;
    private WebpMascot art;
    private boolean resumed, thinking, detached;
    private String shown = "";
    private int safeTop;
    private long blinkAt;
    private int appliedTint = Color.TRANSPARENT;
    private final BodyMotion motion = new BodyMotion();
    private final Runnable hide = this::hideBubble;

    Veranda(Context c, ChatPanel panel, LinearLayout controls) {
        super(c);
        chat = panel;
        dock = controls;
        store = Store.get(c);
        power = c.getSystemService(PowerManager.class);

        // Child 0: Painted time-of-day Veranda scene
        sky = new VerandaScene(c, store.flag("verandaRain"));
        addView(sky, new LayoutParams(-1, -1));

        // Child 1: Character actor layer (grounded on veranda floor/zabuton)
        actor = Ui.text(c, "• ᴗ •", 38, Ui.WOOD);
        actor.setGravity(Gravity.CENTER);
        actor.setBackground(Ui.outlined(c, 0xE8FFF8F2, Ui.BORDER, 999));
        actor.setContentDescription("キャラクターに話しかける");
        actor.setOnClickListener(v -> compose());
        actor.setOnLongClickListener(v -> { react("pet"); return true; });
        addView(actor);

        // Child 2: Warm cream translucent speech bubble
        bubble = Ui.text(c, "", 15, Ui.TEXT);
        bubble.setGravity(Gravity.CENTER);
        bubble.setBackground(Ui.outlined(c, Ui.BUBBLE_BG, Ui.BORDER, 22));
        bubble.setElevation(Ui.dp(c, 5));
        Ui.padding(bubble, 18, 12);
        bubble.setMaxLines(4);
        bubble.setEllipsize(android.text.TextUtils.TruncateAt.END);
        bubble.setOnClickListener(v -> history());
        addView(bubble);
        bubble.setVisibility(GONE);

        // Child 3: Bottom floating dock (together pill + frosted 4-tab bar)
        addView(dock, new LayoutParams(-1, -2, Gravity.BOTTOM));

        // Child 4: Compact tap-to-chat Composer bar
        editor = new Composer(c, this::send, this::close);
        addView(editor, new LayoutParams(-1, -2, Gravity.BOTTOM));
        editor.setVisibility(GONE);

        // Child 5: Gentle first-time-only tap hint (hides permanently after first interaction)
        hint = Ui.chip(c, "タップしてお話しできます", 0xE8FFFBF6, Ui.WOOD);
        hint.setBackground(Ui.outlined(c, 0xECFFFBF6, Ui.BORDER, 18));
        hint.setVisibility(store.flag("seenVerandaHint") ? GONE : VISIBLE);
        addView(hint, new LayoutParams(-2, -2));

        setOnApplyWindowInsetsListener((v, insets) -> {
            var bars = insets.getInsets(WindowInsets.Type.systemBars()
                    | WindowInsets.Type.displayCutout() | WindowInsets.Type.ime());
            safeTop = bars.top;
            setPadding(bars.left, 0, bars.right, bars.bottom);
            requestLayout();
            return insets;
        });

        if (store.text("characterPack", "").isEmpty() || store.flag("useWebp")) {
            var assets = c.getAssets();
            new Thread(() -> {
                try {
                    var drawable = new WebpMascot(assets, () -> resumed && isShown() && (power == null || power.isInteractive()), 1024);
                    new Handler(Looper.getMainLooper()).post(() -> {
                        if (detached) return;
                        art = drawable;
                        actor.setBackground(art);
                        actor.setText("");
                        syncAmbientTint();
                        art.invalidateSelf();
                    });
                } catch (Exception | OutOfMemoryError absent) { /* Keep imported PNG or warm neutral fallback. */ }
            }, "VerandaArt").start();
        }
    }

    /** Draw a soft grounded contact shadow ellipse right beneath the character's feet before drawing actor. */
    @Override protected boolean drawChild(Canvas canvas, View child, long drawingTime) {
        if (child == actor && actor.getWidth() > 0 && actor.getHeight() > 0 && art != null) {
            float cx = actor.getLeft() + actor.getWidth() * 0.5f;
            float footY = actor.getTop() + actor.getHeight() * (972f / 1024f);
            float rx = actor.getWidth() * 0.23f;
            float ry = rx * 0.24f;
            int saved = canvas.save();
            canvas.translate(cx, footY);
            canvas.scale(1f, ry / Math.max(1f, rx));
            shadowPaint.setShader(new RadialGradient(0, 0, rx, 0x523A242E, 0x003A242E, Shader.TileMode.CLAMP));
            canvas.drawCircle(0, 0, rx, shadowPaint);
            shadowPaint.setShader(null);
            canvas.restoreToCount(saved);
        }
        return super.drawChild(canvas, child, drawingTime);
    }

    private void syncAmbientTint() {
        if (art == null) return;
        int tint = sky.ambientTintColor();
        if (tint != appliedTint) {
            appliedTint = tint;
            art.setColorFilter(tint == Color.TRANSPARENT ? null : new PorterDuffColorFilter(tint, PorterDuff.Mode.SRC_ATOP));
        }
    }

    private void history() {
        if (chat.view.getParent() != null) return;
        var dialog = new android.app.AlertDialog.Builder(getContext())
                .setTitle("会話のきろく")
                .setView(chat.view)
                .setPositiveButton("閉じる", null).create();
        dialog.setOnDismissListener(d -> {
            if (chat.view.getParent() instanceof ViewGroup parent) parent.removeView(chat.view);
        });
        dialog.getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE);
        dialog.show();
    }

    void showHistory() { history(); }
    private void hideBubble() { bubble.setVisibility(GONE); }

    void showPreviewBubble(String line) {
        bubble.setText(line);
        bubble.setVisibility(VISIBLE);
        bubble.setAlpha(1f);
        hint.setVisibility(GONE);
        requestLayout();
    }

    private void say(String line) {
        removeCallbacks(hide);
        hint.setVisibility(GONE);
        bubble.setText(line);
        bubble.setVisibility(VISIBLE);
        bubble.setAlpha(0f);
        bubble.setTranslationY(Ui.dp(getContext(), 6));
        bubble.animate().alpha(1f).translationY(0f).setDuration(180).start();
        if (!thinking) postDelayed(hide, Math.min(24000, 6000 + line.length() * 130L));
    }

    void compose() {
        if (editing()) return;
        if (!store.flag("seenVerandaHint")) {
            store.prefs.edit().putBoolean("seenVerandaHint", true).apply();
        }
        hint.setVisibility(GONE);
        hideBubble();
        dock.setVisibility(GONE);
        editor.setVisibility(VISIBLE);
        editor.focus();
        if (MuseOverlay.active != null) MuseOverlay.active.userSpeaking();
    }

    boolean editing() { return editor.getVisibility() == VISIBLE; }

    private void close() {
        editor.dismiss();
        editor.setVisibility(GONE);
        dock.setVisibility(VISIBLE);
    }

    boolean back() {
        if (!editing()) return false;
        close();
        return true;
    }

    private void send(String text) {
        thinking = true;
        say("考え中…");
        chat.quick(text, (answer, ok) -> {
            thinking = false;
            if (!ok && editor.field.length() == 0) editor.field.setText(text);
            if (!editing()) say(answer);
            if (ok) react(ChatPanel.reaction(answer));
        });
    }

    private void react(String event) {
        var current = LifeHost.mood(getContext());
        current.event(event.equals("nod") ? "talk" : event);
        if (store.number("gestureRate", 75) == 0) return;
        var cue = motion.choose(event, SystemClock.elapsedRealtime(), false, store.number("gestureRate", 75),
                store.number("gestureAmplitude", 75), store.number("expressionStrength", 60), current.activation(), .8f);
        if (art != null && cue != null) {
            art.track.trigger(cue);
            art.invalidateSelf();
        }
    }

    private boolean guideShown;
    void refreshControls() {
        if (dock.getChildAt(0) instanceof TextView label) {
            boolean active = MuseOverlay.active != null;
            if(guideShown!=active && dock.getChildAt(1) instanceof TextView guide && getContext() instanceof MainActivity host){
                guideShown=active;
                String message=active?host.setupHint():"";
                guide.setText(message.isEmpty()?"":message+" ›");
                guide.setVisibility(message.isEmpty()?GONE:VISIBLE);
            }
            String target = active ? "常駐を停止" : "一緒に過ごす";
            if (!label.getText().toString().equals(target)) {
                label.setText(target);
                label.setBackground(Ui.outlined(getContext(),
                        active ? Ui.DANGER_SOFT : 0xF2FFFDF9,
                        active ? 0xFFE6B5BF : Ui.BORDER, 26));
                label.setTextColor(active ? Ui.DANGER : Ui.WOOD);
            }
        }
    }

    private boolean arriving;
    void running(boolean value) {
        if (resumed == value) return;
        MuseOverlay.homeVisible(value);
        resumed = value;
        sky.running(value);
        actor.removeCallbacks(tick);
        if (value) {
            arriving = true;
            sky.setRain(store.flag("verandaRain"));
            refreshControls();
            actor.post(tick);
        } else {
            LifeHost.welcome.leave(SystemClock.elapsedRealtime());
            CompanionData.pauseHome(getContext());
        }
    }

    @Override protected void onDetachedFromWindow() {
        detached = true;
        running(false);
        removeCallbacks(hide);
        super.onDetachedFromWindow();
    }

    @Override public void onVisibilityAggregated(boolean visible) {
        super.onVisibilityAggregated(visible);
        if (visible && resumed) {
            actor.removeCallbacks(tick);
            actor.post(tick);
        }
    }

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            if (!resumed || !isShown() || (power != null && !power.isInteractive())) return;
            long now = SystemClock.elapsedRealtime();
            refreshControls();
            var state = CompanionData.tickHome(getContext());
            String face = thinking ? "think" : state.expression();
            // Never distort the veranda character with flat-card setRotationY; she naturally faces the user on the veranda.
            actor.setRotationY(0f);
            if (blinkAt == 0 || now > blinkAt + 140) blinkAt = now + 2800 + (long) (Math.random() * 3200);
            boolean blink = now >= blinkAt && !store.flag("disableBlink");
            if (art != null) {
                if (arriving) {
                    arriving = false;
                    boolean quiet = editing() || thinking || bubble.isShown() || store.number("gestureRate",75) <= 0
                            || store.number("expressionStrength",60) <= 0 || store.number("gestureAmplitude",75) <= 0
                            || store.number("lifeFrequency",45) <= 0 || power != null && power.isPowerSaveMode();
                    String greeting = LifeHost.welcome.arrive(now,java.time.LocalTime.now().getHour(),quiet,
                            state.action().equals("idle") && state.interrupted().isEmpty() && face.equals("idle"));
                    if (!greeting.isEmpty()) art.track.welcome(greeting,now);
                }
                syncAmbientTint();
                art.setFacing("front", 0f);
                art.update(face, state.stage(), state.elapsed(), false, false, "",
                        blink, !store.flag("disableBreathing"), power != null && power.isPowerSaveMode(),
                        store.number("gestureAmplitude", 75) / 75f);
            } else if (!shown.equals(face)) {
                shown = face;
                var image = CharacterPack.expression(getContext(), face);
                if (image != null) {
                    actor.setBackground(image);
                    actor.setText("");
                }
            }
            actor.postDelayed(this, power != null && power.isPowerSaveMode() ? 500 : 150);
        }
    };

    @Override protected void onMeasure(int width, int height) {
        super.onMeasure(width, height);
        int w = getMeasuredWidth(), h = getMeasuredHeight();
        int bottomUi = (editing() ? editor : dock).getMeasuredHeight();
        int room = Math.max(0, h - getPaddingBottom() - safeTop - bottomUi);
        int maxByWidth = (int) (w * (w > h ? 0.42f : 0.68f));
        int maxByRoom = (int) (room * (w > h ? 0.84f : editing() ? 0.78f : 0.64f));
        int size = Math.max(Ui.dp(getContext(), 96), Math.min(maxByWidth, maxByRoom));
        if (art == null && CharacterPack.expression(getContext(), "idle") == null) {
            size = Math.min(size, Ui.dp(getContext(), 132));
        }
        actor.measure(MeasureSpec.makeMeasureSpec(size, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(size, MeasureSpec.EXACTLY));
        bubble.measure(MeasureSpec.makeMeasureSpec((int) (w * 0.78f), MeasureSpec.AT_MOST),
                MeasureSpec.makeMeasureSpec(Math.max(Ui.dp(getContext(), 48), (int) (room * 0.30f)), MeasureSpec.AT_MOST));
        hint.measure(MeasureSpec.makeMeasureSpec((int) (w * 0.75f), MeasureSpec.AT_MOST),
                MeasureSpec.makeMeasureSpec(Ui.dp(getContext(), 42), MeasureSpec.AT_MOST));
    }

    @Override protected void onLayout(boolean changed, int l, int t, int r, int b) {
        super.onLayout(changed, l, t, r, b);
        int w = r - l, h = b - t;
        sky.layout(0, 0, w, h);

        int bottomUi = (editing() ? editor : dock).getMeasuredHeight();
        int maxBottom = h - getPaddingBottom() - bottomUi - Ui.dp(getContext(), editing() ? 6 : 2);
        // Align character's feet (972/1024 of sprite height — matching [256, 486] on 512px canvas) onto the zabuton floor!
        int size = actor.getMeasuredWidth();
        int footInset = Math.round(size * (1f - 972f / 1024f));
        int desiredFootY = Math.round(sky.anchorFloorY());
        int actorBottom = Math.min(desiredFootY + footInset, maxBottom);
        if (actorBottom - size < safeTop) {
            actorBottom = Math.min(maxBottom, safeTop + size);
        }
        int cx = Math.round(sky.anchorX());
        int left = Math.max(0, Math.min(w - size, cx - size / 2));
        actor.layout(left, Math.max(0, actorBottom - size), left + size, actorBottom);

        // Speech bubble floats gently above her head/ears in portrait, or softly beside her in tight landscape
        int headTop = actor.getTop() + Math.round(size * 0.08f);
        int bw = bubble.getMeasuredWidth(), bh = bubble.getMeasuredHeight();
        int bx, by;
        if (w > h && headTop - bh - Ui.dp(getContext(), 8) < safeTop + Ui.dp(getContext(), 8)) {
            bx = Math.min(w - bw - Ui.dp(getContext(), 16), actor.getRight() + Ui.dp(getContext(), 8));
            if (bx + bw > w - Ui.dp(getContext(), 12)) bx = Math.max(Ui.dp(getContext(), 16), actor.getLeft() - bw - Ui.dp(getContext(), 8));
            by = Math.max(safeTop + Ui.dp(getContext(), 16), actor.getTop() + Math.round(size * 0.14f));
        } else {
            by = Math.max(safeTop + Ui.dp(getContext(), 10), headTop - bh - Ui.dp(getContext(), 8));
            bx = Math.max(Ui.dp(getContext(), 16), Math.min(w - bw - Ui.dp(getContext(), 16), cx - bw / 2));
        }
        bubble.layout(bx, by, bx + bw, by + bh);

        // First-time hint pill floats softly above her head when bubble is hidden
        int hw = hint.getMeasuredWidth(), hh = hint.getMeasuredHeight();
        int hy = Math.max(safeTop + Ui.dp(getContext(), 10), headTop - hh - Ui.dp(getContext(), 10));
        int hx = (w - hw) / 2;
        hint.layout(hx, hy, hx + hw, hy + hh);
    }
}
