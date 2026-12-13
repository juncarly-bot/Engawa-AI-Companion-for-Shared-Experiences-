package dev.muse.plus;

import android.content.Context;
import android.graphics.*;
import android.os.*;
import android.view.View;
import java.time.ZonedDateTime;

/** A fixed camera. Motion phases follow elapsed time, illumination follows local civil time. */
final class VerandaScene extends View {
    private final Paint p=new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path=new Path();
    private final PowerManager power;
    private boolean active;
    private final boolean rain;
    private static final int[] HOURS={0,5,7,11,15,18,20,24};
    private static final int[] SKY={0x182343,0x394568,0xffad93,0x7ac5df,0x76b9dc,0xb67998,0x28294b,0x182343};
    private static final int[] HAZE={0x667394,0xc0959c,0xffedb5,0xe4f4e4,0xffedce,0xffbd78,0x976e88,0x667394};
    private static final int[] LEAF={0x152c37,0x364751,0x6e8055,0x528466,0x497b58,0x81554c,0x293342,0x152c37};
    VerandaScene(Context c,boolean rain){
        super(c);this.rain=rain;power=c.getSystemService(PowerManager.class);
    }
    void running(boolean on){active=on;if(on)invalidate();}
    @Override public void onVisibilityAggregated(boolean visible){
        super.onVisibilityAggregated(visible);if(visible)invalidate();
    }
    static int tone(int[] colors,double h){
        int i=0;
        while(i<HOURS.length-2 && h>HOURS[i+1])i++;
        float f=(float)((h-HOURS[i])/(HOURS[i+1]-HOURS[i]));
        return Color.rgb(((colors[i]>>16&255)*(1-f)+(colors[i+1]>>16&255)*f)/255f,
                ((colors[i]>>8&255)*(1-f)+(colors[i+1]>>8&255)*f)/255f,
                ((colors[i]&255)*(1-f)+(colors[i+1]&255)*f)/255f);
    }
    private void rect(Canvas c,int color,float x,float y,float w,float h){
        p.setColor(color);c.drawRect(x,y,x+w,y+h,p);
    }
    private void oval(Canvas c,int color,float x,float y,float w,float h){
        p.setColor(color);c.drawOval(x-w,y-h,x+w,y+h,p);
    }
    private void line(Canvas c,int color,float x,float y,float a,float b,float width){
        p.setStrokeWidth(width);p.setColor(color);c.drawLine(x,y,a,b,p);
    }
    private static float sin(double x){return (float)Math.sin(x);}
    private int cachedMinute=-1;
    private LinearGradient sky;
    private int green,haze;
    @Override protected void onSizeChanged(int w,int h,int oldW,int oldH){cachedMinute=-1;}
    @Override protected void onDraw(Canvas c){
        if(!active || !isShown() || !power.isInteractive())return;
        ZonedDateTime local=ZonedDateTime.now();
        int min=local.getHour()*60+local.getMinute(),month=local.getMonthValue();
        float unit=Math.min(getWidth()/420f,getHeight()/570f);
        if(unit<=0)return;
        c.scale(unit,unit);
        float w=getWidth()/unit,h=getHeight()/unit,deck=.72f*h;
        float t=SystemClock.elapsedRealtime()%86400000L/1000f;
        if(cachedMinute!=min){
            cachedMinute=min;
            double hour=min/60.;
            haze=tone(HAZE,hour);green=tone(LEAF,hour);
            sky=new LinearGradient(0,0,0,h*.56f,tone(SKY,hour),haze,Shader.TileMode.CLAMP);
        }
        p.setShader(sky);rect(c,Color.WHITE,0,0,w,h);p.setShader(null);
        float light=Math.max(0,Math.min(1,(sin((min-360)*Math.PI/720)+.22f)*2.3f));
        float sunX=w*(.16f+.68f*(min%720)/720f);
        float sunY=h*(.39f-.22f*Math.abs(sin((min-360)*Math.PI/720)));
        for(int i=0;i<38;i++)oval(c,Color.argb((int)(170*(1-light)),255,248,224),w*((i*47)%101)/101,h*(i*31%42)/100,1,1);
        for(int i=4;i>0;i--)oval(c,0x14ffeabe,sunX,sunY,25+i*10,25+i*10);
        oval(c,0xfffff5d6,sunX,sunY,22,22);
        for(int i=0;i<6;i++){
            float x=(i*157+t*(2+i%3))%(w+220)-100,y=h*(.18f+.043f*i);
            oval(c,0x44fff3df,x,y,86,5);oval(c,0x33fff5ef,x+18,y-5,43,7);
        }
        for(int j=0;j<3;j++){
            path.reset();path.moveTo(0,h);
            for(int x=0;x<=w+8;x+=8)path.lineTo(x,h*(.445f+.064f*j)+34*sin(x*.012+j*4)+13*sin(x*.035+j));
            path.lineTo(w,h);path.close();p.setColor(green);p.setAlpha(75+j*66);c.drawPath(path,p);
        }
        rect(c,0x5566b7c3,0,.585f*h,w,.15f*h);
        for(int i=0;i<54;i++)rect(c,0x48fff5ca,(i*137)%w+5*sin(t+i),h*(.59f+(i%14)*.009f),5+i%29,1);
        // Pine boughs frame the view, with a wind phase per cluster.
        for(int side=0;side<2;side++){
            int saved=c.save();if(side>0){c.translate(w,0);c.scale(-1,1);}
            line(c,0xff46363a,0,h*.36f,95,h*.155f,11);
            for(int i=0;i<58;i++){
                float x=(i*67%157)+4*sin(t*.7+i*.4),y=h*.11f+(i*73%102)+45- .55f*x;
                oval(c,green,x,y,28,21);
                oval(c,0x39faef9e,x-3,y-9,19,9);
            }
            for(int i=0;i<48;i++){
                float x=i*43%99,y=deck-12-i*13%70;
                line(c,green,x,deck,x+8*sin(t+i),y,3);
                oval(c,green,x+7*sin(t+i),y,11,4);
            }
            c.restoreToCount(saved);
        }
        rect(c,0xff764939,0,deck,w,h-deck);
        for(int i=0;i<10;i++){
            float y=deck+i*(h-deck)/10;
            line(c,0xff462e30,0,y,w,y,2);
            line(c,0x66ffc493,0,y+2,w,y+2,1);
            for(int j=0;j<4;j++)rect(c,0x30502c23,(i*137+j*211)%w,y+6+j*3,55+j*13,1);
        }
        rect(c,Color.argb((int)(135*(1-light)),26,25,53),0,deck,w,h-deck);
        for(int i=0;i<24;i++)oval(c,Color.argb((int)(30*light),255,229,150),(i*77)%w+4*sin(t+i),deck+9+i%7*9,19,4);
        rect(c,0xff432b2b,0,0,w,h*.065f);
        rect(c,0xff996043,0,h*.065f,w,6);
        for(int side=0;side<2;side++){
            float x=side*(w-21);
            rect(c,0xff553332,x,0,21,deck+10);rect(c,0xff9f6849,x+3,0,3,deck+10);
        }
        // Suspended paper lantern and a cup on the veranda.
        float lx=w-62,ly=h*.175f;
        line(c,0xff382733,lx,0,lx,ly,2);
        oval(c,Color.argb((int)(75*(1-light)),255,188,78),lx,ly,46,47);
        oval(c,0xffffb772,lx,ly,17,24);
        for(int i=-3;i<=3;i++)line(c,0x60b14428,lx-14,ly+i*5,lx+14,ly+i*5,1);
        rect(c,0xff55333a,lx-9,ly-25,18,4);rect(c,0xff55333a,lx-9,ly+21,18,4);
        float tx=w*.79f,ty=deck+20;
        oval(c,0x99352427,tx,ty+8,25,6);rect(c,0xffcad5c2,tx-12,ty-13,24,20);
        oval(c,0xfff6e6ca,tx,ty-13,12,4);oval(c,0xff829349,tx,ty-13,10,3);
        for(int j=0;j<3;j++)for(int i=0;i<24;i++)oval(c,0x30ffffff,tx+j*4-4+3*sin(t*2+i*.2+j),ty-18-i*1.55f,1,1);
        if(rain){
            rect(c,0x30445b77,0,0,w,h);
            for(int i=0;i<90;i++){
                float x=(i*97)%w,y=(i*71+t*420)%deck;
                line(c,0x77d3e7fb,x,y,x-3,y+13,1);
                if(i<14)oval(c,0x4adbeefe,x,h*.61f+i*3,(t*10+i)%13,1);
            }
        }else if(month==3||month==4||month==10||month==11){
            for(int i=0;i<19;i++)oval(c,month<6?0xffffcfde:0xffdf8945,
                    (i*73+t*11)%w+13*sin(t+i),(i*93+t*28)%deck,3,1.5f+sin(t*2+i));
        }
        postInvalidateDelayed(power.isPowerSaveMode()?300:80);
    }
}
