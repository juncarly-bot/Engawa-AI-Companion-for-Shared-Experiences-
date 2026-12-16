package dev.muse.plus;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.View;
import java.util.List;

/** Small canvas charts of the API tab: daily cost bars and the share of each purpose. Display only. */
final class UsageChart {
    static final int[] PURPOSE_COLORS = {Ui.ACCENT, Ui.LAVENDER_TEXT, Ui.SAGE_TEXT, Ui.WOOD};

    /** One bar per day of the month; the highlighted day (today) uses the accent colour. Built in code only. */
    @android.annotation.SuppressLint("ViewConstructor")
    static final class Days extends View {
        private final List<ApiUsage.Day> days;
        private final int highlight;
        private final Paint bar = new Paint(Paint.ANTI_ALIAS_FLAG), label = new Paint(Paint.ANTI_ALIAS_FLAG),
                axis = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rect = new RectF();

        Days(Context c, List<ApiUsage.Day> days, int highlightIndex) {
            super(c);
            this.days = days;
            this.highlight = highlightIndex;
            label.setColor(Ui.MUTED);
            label.setTextSize(Ui.dp(c, 10));
            label.setTextAlign(Paint.Align.CENTER);
            axis.setColor(Ui.BORDER);
            axis.setStrokeWidth(Math.max(1, Ui.dp(c, 1)));
            double max = 0, total = 0;
            for (var d : days) { max = Math.max(max, d.yen()); total += d.yen(); }
            this.max = max;
            setContentDescription("日別の推定費用の棒グラフ。最大 " + ApiUsage.yen(max) + "、合計 " + ApiUsage.yen(total));
        }
        private final double max;

        @Override protected void onDraw(Canvas canvas) {
            int n = days.size();
            if (n == 0) return;
            float w = getWidth(), h = getHeight(), labelH = label.getTextSize() + Ui.dp(getContext(), 4);
            float base = h - labelH, slot = w / n, gap = Math.max(1, slot * .22f);
            canvas.drawLine(0, base, w, base, axis);
            for (int i = 0; i < n; i++) {
                double v = days.get(i).yen();
                if (v > 0 && max > 0) {
                    float top = base - (float) Math.max(Ui.dp(getContext(), 2), (base - Ui.dp(getContext(), 4)) * v / max);
                    rect.set(i * slot + gap / 2, top, (i + 1) * slot - gap / 2, base);
                    bar.setColor(i == highlight ? Ui.ACCENT : 0xFFE3B3C1);
                    canvas.drawRoundRect(rect, Ui.dp(getContext(), 2), Ui.dp(getContext(), 2), bar);
                }
                int day = i + 1;
                if (day == 1 || day % 5 == 0 && day != 30 || day == n)
                    canvas.drawText(Integer.toString(day), i * slot + slot / 2, h - Ui.dp(getContext(), 2), label);
            }
        }
    }

    /** A single rounded bar split into the four purposes. Built in code only. */
    @android.annotation.SuppressLint("ViewConstructor")
    static final class Share extends View {
        private final double[] parts;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rect = new RectF();
        private final android.graphics.Path clip = new android.graphics.Path();

        Share(Context c, double[] parts) {
            super(c);
            this.parts = parts;
        }

        @Override protected void onDraw(Canvas canvas) {
            double total = 0;
            for (double p : parts) total += p;
            float w = getWidth(), h = getHeight(), r = h / 2;
            paint.setColor(Ui.SURFACE_TINT);
            rect.set(0, 0, w, h);
            canvas.drawRoundRect(rect, r, r, paint);
            if (total <= 0) return;
            canvas.save();
            clip.reset();
            clip.addRoundRect(rect, r, r, android.graphics.Path.Direction.CW);
            canvas.clipPath(clip);
            float x = 0;
            for (int i = 0; i < parts.length; i++) {
                float width = (float) (w * parts[i] / total);
                if (width <= 0) continue;
                paint.setColor(PURPOSE_COLORS[i % PURPOSE_COLORS.length]);
                canvas.drawRect(x, 0, x + width, h, paint);
                x += width;
            }
            canvas.restore();
        }
    }

    private UsageChart() {}
}
