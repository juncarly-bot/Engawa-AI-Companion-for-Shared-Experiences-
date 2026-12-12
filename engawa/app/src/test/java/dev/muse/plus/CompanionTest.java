package dev.muse.plus;

import org.json.JSONArray;
import org.junit.Test;
import static org.junit.Assert.*;

public class CompanionTest {
    @Test public void featureLengthMovieAndTitleChange(){
        var s=new ViewingSession();
        for(int minute=0;minute<150;minute++){
            long at=minute*60000L;
            s.bind("player","作品A 第1話",at);
            s.add(at,90,minute==0?"青い鍵":"場面"+minute);
        }
        assertTrue(s.recall(9000000,"鍵").contains("青い鍵"));
        s.bind("player","作品B",9000000);
        assertFalse(s.recall(9000000,"鍵").contains("青い鍵"));
        String episode="共同体験\n作品指定「作品A 第1話」\n青い鍵";
        assertFalse(ViewingSession.matches("作品B",episode));
        assertFalse(ViewingSession.matches("",episode));
        assertTrue(ViewingSession.matches("作品A 第1話",episode));
    }
    @Test public void noGuessesOnMissingTitleOrWeakEvidence(){
        var s=new ViewingSession();
        s.bind("a","",1);s.add(1,99,"伏線");assertEquals("",s.recall(2,"伏線"));
        s.bind("a","作品",2);s.add(2,30,"伏線");assertFalse(s.recall(3,"伏線").contains("伏線"));
    }
    @Test public void respectDialogueFocusAndFreshness(){
        assertEquals(SpeechTiming.Choice.WAIT,SpeechTiming.choose(1200,0,false,false,90,.8f,.8f));
        assertEquals(SpeechTiming.Choice.VOICE,SpeechTiming.choose(3800,2600,false,false,90,.8f,.8f));
        assertEquals(SpeechTiming.Choice.BUBBLE,SpeechTiming.choose(7700,0,false,false,95,.8f,.8f));
        assertEquals(SpeechTiming.Choice.BUBBLE,SpeechTiming.choose(3000,3000,true,false,99,.8f,.8f));
        assertEquals(SpeechTiming.Choice.BUBBLE,SpeechTiming.choose(3000,3000,false,true,99,.8f,.8f));
    }
    @Test public void audioAndVoice(){
        assertEquals("",SoundWindow.event("<|unknown|>"));
        assertEquals("笑い声",SoundWindow.event("<|Laughter|>"));
        assertEquals("音楽",SoundWindow.event("<|BGM|>"));
        assertTrue(Prosody.of("ふふ","happy").volume()<Prosody.of("あは","laugh").volume());
        assertTrue(Prosody.of("大丈夫？","worry").speed()<Prosody.of("えっ","surprise").speed());
    }
    @Test public void chooseOnlyItako() throws Exception {
        assertEquals(9,ItakoVoice.style(new JSONArray("[{speaker_uuid:'other'},{speaker_uuid:'ab4c31a3-8769-422a-b412-708f5ae637e8',styles:[{id:9}]}]")));
    }
    @Test public void preferPausesOverSplittingNumbers(){
        short[] block=new short[16000];
        var phrases=new PhraseBuffer();
        assertNull(phrases.push(block,false));
        for(int i=0;i<7;i++)assertNull(phrases.push(block,true));
        assertEquals(128000,phrases.push(block,false).length);
        assertNull(phrases.push(block,false));
        assertEquals("",SoundWindow.classification("<|Speech|>",""));
        assertEquals("会話",SoundWindow.classification("<|Speech|>","五十円"));
    }
}
