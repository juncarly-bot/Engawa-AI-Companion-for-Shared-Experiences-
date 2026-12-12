package dev.muse.plus;

import org.junit.Test;
import java.util.List;
import static org.junit.Assert.*;

public class CognitionTest {
    private final Cognition c=new Cognition();
    private List<AcousticEvents.Hit> hit(String category,long at){
        return List.of(new AcousticEvents.Hit(category,at,975,.85f));
    }
    @Test public void corroboration(){
        c.bind("game","a");
        c.sounds(5000,hit("爆発音",5000));
        assertFalse(c.highlighted(5001));
        c.sounds(6000,hit("歓声",6000));
        c.screen(6100,"勝利","",0);
        assertTrue(c.debug().contains("近接"));
        assertTrue(c.highlighted(6200));
        c.bind("game","b");
        assertFalse(c.highlighted(6200));
        c.screen(6300,"勝利","",0);
        assertFalse(c.debug().contains("近接"));
    }
    @Test public void captionsAndNumbers(){
        c.screen(0,"score: 1","hello",1);
        assertTrue(c.debug().contains("出現"));
        c.screen(100,"score: 1","你好",1);
        assertTrue(c.debug().contains("変更"));
        c.screen(200,"score: 1",null,1);
        assertTrue(c.debug().contains("未取得"));
        c.screen(300,"score: 1","",1);
        assertTrue(c.debug().contains("消失"));
        c.screen(400,"score: 2","",1);
        assertTrue(c.debug().contains("得点変化"));
    }
    @Test public void burstAndDecay(){
        assertFalse(c.sounds(4000,hit("拍手",4000)));
        assertTrue(c.sounds(5500,hit("拍手",5500)));
        assertEquals(3000,c.interval(10000,6000));
        assertEquals(0,c.interval(0,6000));
        assertEquals(10000,c.interval(10000,18000));
        c.sounds(20000,hit("会話",20000));
        assertTrue(c.talking(21000));
        assertFalse(c.talking(22500));
        c.clear();
        assertFalse(c.talking(21000));
    }
    @Test public void threeHours(){
        for(long t=0;t<10800000;t+=1000)c.screen(t,"same","",8);
        assertEquals(20000,c.interval(10000,10800000));
        assertFalse(c.highlighted(10800000));
        assertTrue(c.debug().contains("31 件"));
    }
    @Test public void smoothing(){
        var m=new AcousticEvents();
        float[] raw=new float[521];
        raw[61]=.4f;
        assertTrue(m.accept(raw,1000).isEmpty());
        assertEquals("歓声",m.accept(raw,2000).get(0).category());
        assertTrue(m.accept(raw,6000).isEmpty());
    }
    @Test public void backlog(){
        var q=new AudioBacklog<String>();
        for(int i=0;i<6;i++)q.offer(new AudioBacklog.Clip<>(new short[16000],i*1000,i==0,""));
        assertEquals(4,q.depth());
        assertEquals(2,q.dropped());
        assertTrue(q.poll(5000).priority());
        assertNull(q.poll(15000));
        assertEquals("明日",AudioBacklog.join("それではまた","ではまた明日",400));
    }
}
