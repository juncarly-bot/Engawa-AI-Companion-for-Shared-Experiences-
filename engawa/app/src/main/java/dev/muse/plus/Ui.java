package dev.muse.plus;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * Warm Sakura-Cream-Wood design system for Engawa.
 * Soft parchment cream canvas, translucent ivory cards, rose-sakura accents,
 * fresh sage and lavender chips, and legible deep warm plum-brown ink.
 */
final class Ui {
    static final int BG = 0xFFFDF7F2;
    static final int SURFACE = 0xFFFFFDF9;
    static final int SURFACE_TINT = 0xFFF9F1EA;
    static final int BORDER = 0xFFEADCD5;
    static final int TEXT = 0xFF3A2B33;
    static final int MUTED = 0xFF7B6671;
    static final int ACCENT = 0xFFC96883;
    static final int ACCENT_SOFT = 0xFFFCEAF0;
    static final int LAVENDER_SOFT = 0xFFF2EBF9;
    static final int LAVENDER_TEXT = 0xFF6B5387;
    static final int SAGE_SOFT = 0xFFECF4EC;
    static final int SAGE_TEXT = 0xFF476F4E;
    static final int WOOD = 0xFF7A5140;
    static final int WOOD_SOFT = 0xFFF5EAE2;
    static final int DANGER = 0xFFB85466;
    static final int DANGER_SOFT = 0xFFFCEBED;
    static final int BUBBLE_BG = 0xF7FFFBF6;
    static final int BUBBLE_LAVENDER = 0xF7F5EEFC;
    static final int TAB_BAR = 0xF5FFFDF9;

    static int dp(Context context, float value) {
        return Math.round(context.getResources().getDisplayMetrics().density * value);
    }

    static GradientDrawable background(Context c, int color, int radius) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(color);
        shape.setCornerRadius(dp(c, radius));
        return shape;
    }

    static GradientDrawable outlined(Context c, int fill, int stroke, int radius) {
        GradientDrawable shape = background(c, fill, radius);
        shape.setStroke(Math.max(1, dp(c, 1)), stroke);
        return shape;
    }

    static LinearLayout column(Context c) {
        LinearLayout box = new LinearLayout(c);
        box.setOrientation(LinearLayout.VERTICAL);
        return box;
    }

    static LinearLayout row(Context c) {
        LinearLayout box = new LinearLayout(c);
        box.setBaselineAligned(false);
        return box;
    }

    static void padding(View view, int horizontal, int vertical) {
        int x = dp(view.getContext(), horizontal);
        int y = dp(view.getContext(), vertical);
        view.setPadding(x, y, x, y);
    }

    static TextView text(Context c, String value, int size, int color) {
        TextView view = new TextView(c);
        view.setText(value);
        view.setTextSize(size);
        view.setTextColor(color);
        view.setLineSpacing(dp(c, 2), 1.12f);
        return view;
    }

    static TextView title(Context c, String value, int size) {
        TextView view = text(c, value, size, TEXT);
        view.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        return view;
    }

    static Button button(Context c, String label, Runnable action) {
        Button button = new Button(c);
        button.setText(label);
        button.setAllCaps(false);
        button.setTextColor(WOOD);
        button.setTextSize(14);
        button.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        button.setBackground(outlined(c, SURFACE, BORDER, 16));
        button.setStateListAnimator(null);
        button.setElevation(0);
        button.setMinHeight(dp(c, 46));
        button.setMinimumHeight(dp(c, 46));
        button.setMinWidth(0);
        button.setMinimumWidth(0);
        padding(button, 16, 10);
        button.setOnClickListener(v -> action.run());
        return button;
    }

    static Button pillButton(Context c, String label, int fill, int textColor, int stroke, Runnable action) {
        Button b = button(c, label, action);
        b.setBackground(stroke == 0 ? background(c, fill, 24) : outlined(c, fill, stroke, 24));
        b.setTextColor(textColor);
        padding(b, 18, 9);
        return b;
    }

    static Button subtleRowButton(Context c, String label, Runnable action) {
        Button b = button(c, label, action);
        b.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        b.setTextColor(TEXT);
        b.setTypeface(Typeface.DEFAULT, Typeface.NORMAL);
        b.setBackground(outlined(c, SURFACE_TINT, BORDER, 14));
        padding(b, 14, 11);
        return b;
    }

    static TextView chip(Context c, String label, int fill, int textColor) {
        TextView v = text(c, label, 12, textColor);
        v.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        v.setBackground(background(c, fill, 16));
        padding(v, 11, 5);
        return v;
    }

    static EditText input(Context c, String hint, String value) {
        EditText edit = new EditText(c);
        edit.setText(value);
        edit.setHint(hint);
        edit.setTextSize(15);
        edit.setTextColor(TEXT);
        edit.setHintTextColor(MUTED);
        edit.setBackground(outlined(c, SURFACE, BORDER, 16));
        padding(edit, 14, 11);
        return edit;
    }

    static LinearLayout card(Context c) {
        LinearLayout box = column(c);
        box.setBackground(outlined(c, SURFACE, BORDER, 20));
        padding(box, 16, 14);
        return box;
    }

    static LinearLayout stationeryCard(Context c) {
        LinearLayout box = column(c);
        box.setBackground(new StationeryDrawable(c));
        padding(box, 18, 16);
        return box;
    }

    static View divider(Context c) {
        View line = new View(c);
        line.setBackgroundColor(0xFFF0E4DD);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, Math.max(1, dp(c, 1)));
        lp.topMargin = dp(c, 8);
        lp.bottomMargin = dp(c, 8);
        line.setLayoutParams(lp);
        return line;
    }

    static void spaced(LinearLayout layout, View view, int top) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
        params.topMargin = dp(layout.getContext(), top);
        layout.addView(view, params);
    }

    /** Soft Japanese cream letter-paper card background with gentle horizontal rules and sakura fold accent. */
    private static final class StationeryDrawable extends Drawable {
        private final Paint bg = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint border = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint rule = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint accent = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final float radius, inset, step;
        private final RectF rect = new RectF();

        StationeryDrawable(Context c) {
            radius = dp(c, 18);
            inset = dp(c, 16);
            step = dp(c, 26);
            bg.setColor(0xFFFFFCF6);
            border.setColor(0xFFE7D6CC);
            border.setStyle(Paint.Style.STROKE);
            border.setStrokeWidth(Math.max(1, dp(c, 1)));
            rule.setColor(0xFFF3E6DC);
            rule.setStrokeWidth(Math.max(1, dp(c, 1)));
            accent.setColor(0xFFF4BCCB);
        }

        @Override public void draw(Canvas canvas) {
            var b = getBounds();
            rect.set(b.left + 1, b.top + 1, b.right - 1, b.bottom - 1);
            canvas.drawRoundRect(rect, radius, radius, bg);
            // Delicate ruled writing lines inside the stationery card
            for (float y = b.top + dpLineStart(); y < b.bottom - inset; y += step) {
                canvas.drawLine(b.left + inset, y, b.right - inset, y, rule);
            }
            // Subtle sakura bookmark ribbon bar at the top edge
            canvas.drawRoundRect(b.left + inset, b.top + 1, b.left + inset + step * 1.8f, b.top + Math.max(4, step * 0.16f), 4, 4, accent);
            canvas.drawRoundRect(rect, radius, radius, border);
        }

        private float dpLineStart() { return step * 2.1f; }
        @Override public void setAlpha(int alpha) { bg.setAlpha(alpha); }
        @Override public void setColorFilter(ColorFilter colorFilter) { bg.setColorFilter(colorFilter); }
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }
}
