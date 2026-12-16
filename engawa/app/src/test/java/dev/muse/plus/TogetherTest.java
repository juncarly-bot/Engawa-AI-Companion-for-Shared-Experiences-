package dev.muse.plus;

import java.time.LocalDateTime;
import java.util.List;
import org.json.JSONObject;
import org.junit.Test;
import static org.junit.Assert.*;
import static dev.muse.plus.LifeEngine.Action.*;

public class TogetherTest {
    private static final LifeEngine.Context DAY = new LifeEngine.Context(13,.6f,.5f,.5f,.1f,"自動",true,true,true,50);

    @Test public void invitationIsNotAKeywordTrigger(){
        assertEquals(TEA,Together.invitation("イタコさん、一緒にお茶にしよう！"));
        assertEquals(TEA,Together.invitation("お茶にしない？"));
        assertNull(Together.invitation("お茶にしない。"));
        assertEquals(READ,Together.invitation("いっしょに勉強しよう"));
        assertEquals(REST,Together.invitation("ちょっとひと息つこう"));
        for (var line:List.of("「お茶しよう」と言われた","お茶は要らない","勉強しようと思ったけどやめた","本読もうってどういう意味？",""))
            assertNull(Together.invitation(line));
    }

    @Test public void theBookIsStillOpenAfterOurTea(){
        var e = new LifeEngine(CharacterProfile.ITAKO);
        assertTrue(e.join(READ,1000,DAY));
        e.tick(7300,DAY);
        assertEquals("page",e.stage());
        assertTrue(e.join(TEA,7300,DAY));
        e.tick(11000,DAY);
        assertEquals("sip",e.stage());
        assertTrue(e.join(TEA,11001,DAY));
        assertEquals("sip",e.stage());
        e.tick(14600,DAY);
        assertEquals(READ,e.action());
        assertEquals(6300,e.elapsedInAction());
        assertNull(e.interrupted());
    }

    @Test public void bookmarkSurvivesInterruptionAndRestart(){
        var e = new LifeEngine(CharacterProfile.ITAKO);
        e.join(READ,0,DAY);
        e.join(TEA,4200,DAY);
        e.interrupt(5000);
        var restored = new LifeEngine(CharacterProfile.ITAKO);
        restored.restore(e.snapshot(100000),101000,9000);
        restored.tick(14000,DAY);
        assertEquals(READ,restored.action());
        assertEquals(4200,restored.elapsedInAction());
    }

    @Test public void noIntrusionOnFocusOrOptOut(){
        for(String mode:List.of("ゲーム","動画","自動")){
            var e = new LifeEngine(CharacterProfile.ITAKO);
            var ctx = new LifeEngine.Context(13,.6f,.5f,.5f,.1f,mode,true,true,true,mode.equals("自動")?0:50);
            assertFalse(e.join(TEA,10,ctx));
            assertEquals(IDLE,e.action());
        }
    }

    @Test public void visiblePropsMatchTheClock() throws Exception {
        var track = new MascotTrack(new JSONObject());
        var life = new LifeEngine(CharacterProfile.ITAKO);
        life.join(TEA,0,DAY);
        long t = 0;
        for(String part:List.of("hold","aroma","lift","sip","satisfied","lower")){
            life.tick(t,DAY);
            assertEquals(part,life.stage());
            String pose = switch(part){
                case "hold","aroma" -> "tea";
                case "lift" -> "tea_raise";
                case "sip" -> "tea_sip";
                default -> "tea_relax";
            };
            assertEquals("poses/"+pose,track.choose(t,"idle",life.stage(),t,false,false,"").path());
            t += switch(part){case "hold"->900;case "aroma"->1400;case "lift"->1000;case "sip"->2000;default->1100;};
        }
        assertEquals("poses/read",track.choose(9000,"idle","bookmark",0,false,false,"").path());
    }

    @Test public void wordsHaveDifferentWeights(){
        assertEquals("worry",Together.expression("ふふ、でも少し心配ですわ"));
        assertEquals("shy",Together.expression("ありがとう、嬉しいですわ"));
        assertEquals("win",Together.expression("ついに解けましたわね！"));
        assertEquals("nod",Together.expression("ええ、そうですわね"));
        assertTrue(Together.holdQuestion(20000,"speak","どう思います？"));
        assertFalse(Together.holdQuestion(20000,"speak","あの色、好きですわ"));
        assertFalse(Together.holdQuestion(180000,"question","どう思います？"));
    }

    @Test public void recallUsesDiaryDayNotLatestAndFollowsEdits(){
        var book=new Diary.Book(new NarrativeScenarioTest.MapStore());
        String date="2026-12-10";
        book.save(new Diary.Entry(date,"灯台を見た", List.of(new Diary.Item("life",date,"life",1,"灯台を見た")),false,1,"device"));
        var now=LocalDateTime.of(2026,12,12,3,55);
        assertTrue(ContextData.recall(book,"昨日何した？",now).contains("灯台"));
        assertFalse(ContextData.recall(book,"昨日何した？",now.plusMinutes(5)).contains("灯台"));
        assertEquals("",ContextData.recall(book,"こんにちは",now));
        book.edit(date,"海を見た");
        assertTrue(ContextData.recall(book,"一昨日何した？",now.plusMinutes(5)).contains("海"));
        book.delete(date);
        assertFalse(ContextData.recall(book,"昨日何した？",now).contains("海"));
    }

    @Test public void compactContextKeepsNewestTurnAndDiary(){
        String context=Together.context("読書中\n","昔の話".repeat(240)+"\nあなた: あの続きは？","日記 灯台","参考".repeat(500));
        assertTrue(context.indexOf("あの続き")>=0 && context.indexOf("灯台")<700);
    }

    @Test public void returningIsNotAnObligation() throws Exception {
        var w = new Together.Welcome();
        assertEquals("wave", w.arrive(0,9,false,true));
        w.leave(5000);
        assertEquals("",w.arrive(6000,9,false,true));
        w.leave(7000);
        assertEquals("",w.arrive(2000000,15,false,false));
        w.leave(2100000);
        assertEquals("",w.arrive(4100000,16,true,true));
        w.leave(4300000);
        assertEquals("greeting",w.arrive(6400000,21,false,true));
        var track = new MascotTrack(new JSONObject());
        track.welcome("wave",0);
        assertEquals("poses/wave",track.choose(300,"idle","idle",0,false,false,"").path());
        assertEquals("expressions/talk_small",track.choose(400,"idle","idle",0,false,true,"talk_small").path());
        assertEquals("expressions/idle",track.choose(1500,"idle","idle",0,false,false,"").path());
    }
}
