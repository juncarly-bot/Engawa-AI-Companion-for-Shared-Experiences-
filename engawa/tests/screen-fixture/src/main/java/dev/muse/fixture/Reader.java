package dev.muse.fixture;
import android.app.Activity;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.os.Bundle;
import android.view.View;
import android.view.WindowManager;
import android.widget.TextView;
public class Reader extends Activity {
    @Override public void onCreate(Bundle b) {
        super.onCreate(b);
        if (getIntent().getBooleanExtra("secure", false)) getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        if (getIntent().getBooleanExtra("silentCaptions", false)) {
            View captions = new View(this) {
                private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
                private boolean second;
                {
                    setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
                    postDelayed(() -> { second = true; invalidate(); }, 8500);
                }

                @Override protected void onDraw(Canvas canvas) {
                    canvas.drawColor(Color.WHITE);
                    paint.setColor(Color.BLACK);
                    paint.setTextSize(Math.min(getWidth() / 17f, 84));
                    canvas.drawText(second ? "CAPTION BETA" : "CAPTION ALPHA", getWidth() / 8f, getHeight() / 2f, paint);
                }
            };
            setContentView(captions);
            return;
        }
        if(getIntent().getBooleanExtra("controls",false)){
            android.widget.LinearLayout column=new android.widget.LinearLayout(this);
            column.setOrientation(android.widget.LinearLayout.VERTICAL);
            TextView lesson=new TextView(this);
            lesson.setText("ガウスの法則と電場の関係を勉強しよう。電気力線と閉曲面の問題です。");
            column.addView(lesson);
            android.widget.Button next=new android.widget.Button(this);
            next.setText("次のページ");
            next.setOnClickListener(v->next.setText("前のページ"));
            column.addView(next);
            setContentView(column);
            return;
        }
        TextView text = new TextView(this);
        text.setText(getIntent().getStringExtra("text"));
        text.setPadding(36, 140, 36, 30);
        text.setTextSize(25);
        setContentView(text);
    }
}
