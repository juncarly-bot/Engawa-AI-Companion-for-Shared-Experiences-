package dev.muse.plus;

import org.junit.Test;
import static org.junit.Assert.*;

public class SharedAudioTest {
    private short[] tone(int level){
        short[] pcm=new short[16000];
        for(int i=0;i<pcm.length;i++)pcm[i]=(short)(level*Math.sin(i*.1));
        return pcm;
    }
    @Test public void unavailableOrSilentIsNotSpeech(){
        var s=new SoundWindow();
        for(int i=0;i<10;i++)assertEquals("",s.analyze(tone(0)).label());
    }
    @Test public void transientAndPause(){
        var s=new SoundWindow();
        assertFalse(s.analyze(tone(500)).salient());
        assertTrue(s.analyze(tone(12000)).salient());
        assertFalse(s.analyze(tone(12000)).salient());
        assertFalse(s.analyze(tone(0)).busy());
    }
    @Test public void waitForPauseAndDropStaleComments(){
        assertFalse(SoundWindow.mayVoice(300,200,false));
        assertFalse(SoundWindow.mayVoice(4000,3000,true));
        assertFalse(SoundWindow.mayVoice(9000,3000,false));
        assertTrue(SoundWindow.mayVoice(4000,2200,false));
    }
    @Test public void alignCuesAndRejectLateOrForeignResults(){
        var t=new MediaTimeline();
        long id=t.bind("player");
        t.add(id,1000,"敗北",1,1000);
        t.cue("player",3000,"効果音候補");
        t.cue("player",2000,"認識候補");
        t.cue("other",2500,"別アプリ");
        t.add(id,3100,"勝利",2,3100);
        assertEquals("1秒前 / 認識候補\n0秒前 / 効果音候補\n",t.sounds(3200,3100));
        assertTrue(t.context(3200,3200).contains("勝利"));
        assertFalse(t.sounds(3200,2200).contains("効果音候補"));
        t.clearAudio();
        assertTrue(t.sounds(3200,3200).isEmpty());
        assertTrue(t.context(3200,3200).contains("敗北"));
    }
    @Test public void expireAndReset(){
        var t=new MediaTimeline();
        t.bind("player");
        t.cue("player",1000,"古い");
        assertEquals("",t.sounds(95000,95000));
        t.cue("player",96000,"新しい");
        t.bind("other");
        assertEquals("",t.sounds(97000,97000));
    }
    @Test public void lossesThenWinWithReactions(){
        var t=new MediaTimeline();
        long id=t.bind("game");
        t.add(id,1000,"敗北 スコア 3",1,1000);
        t.add(id,11000,"再挑戦",2,11000);
        t.add(id,40000,"敗北 スコア 4",3,40000);
        t.point(41000,"無言反応 sad");
        t.add(id,70000,"勝利 スコア 9",4,70000);
        String trail=t.journey(71000);
        assertTrue(trail,trail.indexOf("敗北")<trail.lastIndexOf("敗北"));
        assertTrue(trail,trail.indexOf("sad")<trail.indexOf("勝利"));
        assertTrue(trail.contains("スコア 9"));
        assertFalse(t.journey(50000).contains("勝利"));
        t.reset();
        assertEquals("",t.journey(71000));
    }
}
