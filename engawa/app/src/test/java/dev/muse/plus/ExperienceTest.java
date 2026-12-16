package dev.muse.plus;

import org.junit.Test;
import static org.junit.Assert.*;

public class ExperienceTest {
    @Test public void onlySubmittedRequests(){
        assertEquals(new PhoneRequest("select","次へ"),PhoneRequest.parse("ねえ、イタコさん、「次へ」のボタンを押してもらえる？"));
        assertEquals(new PhoneRequest("timer","180"),PhoneRequest.parse("3分のタイマーをかけて"));
        assertEquals(new PhoneRequest("search","星座"),PhoneRequest.parse("ブラウザで星座を調べて"));
        assertEquals(new PhoneRequest("volume","down"),PhoneRequest.parse("音をちょっと下げて"));
        assertEquals("help",PhoneRequest.parse("どんな操作ができるの？").tool());
        assertNull(PhoneRequest.parse("次へを押してと言われた"));
        assertNull(PhoneRequest.parse("「次へを押して」と書いてある"));
        assertNull(PhoneRequest.parse("0分タイマーをセットして"));
    }
    @Test public void guardUnsupportedExperiences(){
        var recent=java.util.List.of("あの光が心に残った。");
        assertFalse(Commentary.reject("窓割れる音が心に残る。","窓が割れた",java.util.List.of(),false).isEmpty());
        assertFalse(Commentary.reject("わたくしは隣で泣きながら待っていた。","嵐",recent).isEmpty());
        assertFalse(Commentary.reject("あの人の言葉が胸に響いた。","船",recent).isEmpty());
        assertEquals("",Commentary.reject("鏡で小さな光を集める工夫、好きですわ。","鏡",recent));
    }
    @Test public void noDoubleEvidence(){
        assertEquals("灯台の明かりが海を照らした",Evidence.page("灯台の明かりが海を照らした\n灯台の 明かりが\n海を照らした",null));
        assertEquals("約束\n再会",Evidence.page("約束\n再会\n約束\n再会",null));
        assertTrue(Evidence.page("あ".repeat(500),"字幕").startsWith("字幕"));
    }
}
