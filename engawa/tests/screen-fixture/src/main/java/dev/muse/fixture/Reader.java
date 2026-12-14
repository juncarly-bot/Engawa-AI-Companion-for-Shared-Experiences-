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
        if(getIntent().getBooleanExtra("film",false)){
            String[] scenes={
                "灯台の約束　第一幕\nミナ「嵐の夜でも、灯台の火は絶やさないとお母さんに約束したの」",
                "灯台の約束　第二幕\nユウ「燃料が残り一晩分しかない。沖にはまだ漁船がいるよ」",
                "灯台の約束　第三幕\nミナ「倉庫の鍵がない！」\n猫が鍵のついた赤いリボンをくわえて走り出した。",
                "灯台の約束　第四幕\n猫を追いかけたユウは、古い鏡を発見した。\n「光を海へ反射できるかも」",
                "灯台の約束　第五幕\n暴風で窓が割れ、ランプの火が消えた。\nミナ「もう間に合わないの？」",
                "灯台の約束　第六幕\n浜辺に小さな光が増えていく。村人たちが家から提灯を持って来たのだ。",
                "灯台の約束　第七幕\nミナ「鏡の角度を変えて！」\n小さな灯りがひとつの明るい光になって海を照らした。",
                "灯台の約束　第八幕\n最後の漁船から光の合図が返った。\nユウ「見えてる！こっちに向かってるよ」",
                "灯台の約束　第九幕\n船から降りてきたのはミナの母だった。\n「ただいま。灯りが見えたわ」",
                "灯台の約束　終幕\nミナ「みんなのおかげで約束を守れたよ」\n猫は鏡の前で眠っていた。"
            };
            android.widget.LinearLayout col=new android.widget.LinearLayout(this);
            col.setOrientation(1);
            TextView caption=new TextView(this);
            caption.setPadding(20, (int)(125*getResources().getDisplayMetrics().density),20,20);
            caption.setTextSize(22);
            col.addView(caption);
            android.widget.Button next=new android.widget.Button(this);
            next.setText("次のページ");
            next.setOnClickListener(v->{next.setText("前のページ");caption.setText("あとがき");});
            col.addView(next);
            setContentView(col);
            for(int i=0;i<scenes.length;i++){
                final int scene=i;
                caption.postDelayed(()->{
                    caption.setText(scenes[scene]);
                    col.setBackgroundColor(0xffe0e8ff+scene*0x010100);
                },i*60000L);
            }
            return;
        }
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
