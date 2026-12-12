package dev.muse.plus;

import java.nio.file.*;
import org.json.JSONObject;
import org.junit.*;
import static org.junit.Assert.*;

public class ExpansionTest {
    private static BodyMotion.Cue cue(String event,float strength){
        return new BodyMotion.Cue(event,"",1000,1200,strength,.7f,false);
    }
    @Test public void historyAndActivityChangeThePose(){
        assertEquals("extra/victory_comeback", Expansion.select(cue("win",1),"ゲーム",true));
        assertEquals("extra/victory", Expansion.select(cue("win",.5f),"ゲーム",false));
        assertEquals("extra/book_sad", Expansion.select(cue("sad",.8f),"読書",false));
        assertEquals("extra/cry", Expansion.select(cue("sad",.8f),"動画",false));
        assertEquals("extra/explain", Expansion.select(cue("interesting",.8f),"勉強",false));
        assertEquals("extra/dance_excited", Expansion.select(cue("music",.9f),"音楽",false));
        assertEquals("extra/realization", Expansion.select(cue("relief",.8f),"動画",false));
    }
    @Test public void privatePackPhaseBoundaries() throws Exception {
        String root=System.getProperty("mascot.root");
        Assume.assumeNotNull(root);
        var assets=Path.of(root,"engawa");
        var spec=assets.resolve("expansion/manifest-expansion.json");
        Assume.assumeTrue(Files.exists(spec));
        var track=new MascotTrack(new JSONObject(new String(Files.readAllBytes(assets.resolve("manifest-light.json")),java.nio.charset.StandardCharsets.UTF_8))
                .getJSONObject("sourceManifest").getJSONObject("animations"));
        track.expansion=new Expansion(new JSONObject(new String(Files.readAllBytes(spec),java.nio.charset.StandardCharsets.UTF_8)));
        assertEquals(37,track.expansion.clips.size());
        for(var entry:track.expansion.clips.entrySet()){
            var clip=entry.getValue();
            assertTrue(track.preview(entry.getKey(),100));
            int t=0;
            for(var phase:clip.phases()){
                String path=phase.path();
                assertTrue(path,Files.exists(assets.resolve((path.startsWith("expansion/")?"":"webp512/")+path+".webp")));
                for(var layer:phase.layers())assertTrue(Files.exists(assets.resolve(layer+".webp")));
                assertEquals(path,track.choose(100+t,"idle","idle",0,false,false,"").path());
                t+=phase.ms();
                assertEquals(phase,clip.at(t-1).phase());
            }
            assertEquals(t,clip.duration());
            assertEquals("",track.choose(100+t,"idle","idle",0,false,false,"").action());
        }
        track.clear();
        track.trigger(cue("win",1),"ゲーム",true);
        track.trigger(cue("sad",1),"ゲーム",false);
        assertEquals("extra/victory_comeback",track.choose(1100,"idle","read",0,false,false,"").action());
        track.clear();
        assertEquals("read",track.choose(1200,"idle","read",0,false,false,"").action());
    }
}
