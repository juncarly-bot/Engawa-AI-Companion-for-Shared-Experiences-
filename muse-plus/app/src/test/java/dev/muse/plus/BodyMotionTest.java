package dev.muse.plus;

import org.junit.Test;
import java.util.List;
import static org.junit.Assert.*;

public class BodyMotionTest {
    @Test public void activityAndPacing(){
        int[] counts=new int[2];
        for(int n=0;n<2;n++){
            var body=new BodyMotion();
            for(long t=0;t<600000;t+=1500)
                if(body.choose("music",t,true,n==0?25:100,75,60,.6,.8f)!=null)counts[n]++;
        }
        assertTrue(counts[1]>counts[0]*3);
        assertTrue(CompanionPolicy.expressionReady(6000,"sad","win",100));
        assertFalse(CompanionPolicy.expressionReady(6000,"win","win",100));
        assertFalse(CompanionPolicy.reactionReady(6000,"sad","win"));
    }
    @Test public void gradedJoyAndRecovery(){
        var b=new BodyMotion();
        var mild=b.choose("win",0,false,100,60,50,.1,.7f);
        assertEquals(0,mild.at(300).rise(),0);
        b.choose("loss",3000,false,100,70,70,.4,1);
        var joy=b.choose("win",5000,false,100,95,95,.9,1);
        assertEquals("loss",joy.previous());
        assertTrue(joy.at(5200).rise()>2);
        assertEquals(joy.at(5000),joy.at(7000));
        assertNull(b.choose("glance",5100,true,100,80,80,.3,1));
        assertNull(b.choose("music",9000,true,0,80,80,.3,1));
    }
    @Test public void audioInPolicy(){
        var context=new ContextEngine();
        context.bind("game");
        context.acoustic(1000,List.of(new AcousticEvents.Hit("歓声",1000,975,.7f)));
        context.frame(1300,"game","勝利",0);
        var situation=context.snapshot(1400);
        assertTrue(situation.audioVisual());
        assertFalse(situation.prompt(false).contains("歓声"));
        context.acoustic(2000,List.of(new AcousticEvents.Hit("会話",2000,975,.8f)));
        assertTrue(context.mediaDialogue(3000));
        context.bind("other");
        assertFalse(context.mediaDialogue(3000));
    }
}
