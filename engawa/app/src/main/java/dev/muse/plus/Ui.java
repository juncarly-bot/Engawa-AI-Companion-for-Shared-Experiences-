package dev.muse.plus;

import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

final class Ui {
    static final int BG = 0xff131219, SURFACE = 0xff211e2a, TEXT = 0xfff3edf9, MUTED = 0xffbeb4ca, ACCENT = 0xffd6baff;
    static int dp(Context context, float value) { return Math.round(context.getResources().getDisplayMetrics().density * value); }
    static GradientDrawable background(Context c, int color, int radius) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(color);
        shape.setCornerRadius(dp(c, radius));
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
        button.setTextColor(ACCENT);
        button.setMinHeight(dp(c, 48));
        button.setMinimumHeight(dp(c, 48));
        button.setMinWidth(0);
        button.setMinimumWidth(0);
        button.setOnClickListener(v -> action.run());
        return button;
    }
    static EditText input(Context c, String hint, String value) {
        EditText edit = new EditText(c);
        edit.setText(value);
        edit.setHint(hint);
        edit.setTextSize(15);
        edit.setTextColor(TEXT);
        edit.setHintTextColor(MUTED);
        edit.setBackground(background(c, SURFACE, 12));
        padding(edit, 12, 10);
        return edit;
    }
    static void spaced(LinearLayout layout, View view, int top) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
        params.topMargin = dp(layout.getContext(), top);
        layout.addView(view, params);
    }
}
