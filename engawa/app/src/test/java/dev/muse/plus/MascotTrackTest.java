package dev.muse.plus;

import java.nio.file.*;
import org.json.JSONObject;
import org.junit.Test;
import static org.junit.Assert.*;

public class MascotTrackTest {
    @Test public void boundariesAndLoops(){
        var sequence=new MascotTrack.Sequence(new String[]{"a","b"},new int[]{100,350},true,350);
        assertEquals("a",sequence.at(99));
        assertEquals("b",sequence.at(100));
        assertEquals("a",sequence.at(350));
        assertNull(sequence.at(-1));
    }
    @Test public void privateManifest() throws Exception {
        String root=System.getProperty("mascot.root");
        org.junit.Assume.assumeNotNull(root);
        Path assets=Path.of(root,"engawa");
        var defs=new JSONObject(new String(Files.readAllBytes(assets.resolve("manifest-light.json")),java.nio.charset.StandardCharsets.UTF_8))
                .getJSONObject("sourceManifest").getJSONObject("animations");
        var track=new MascotTrack(defs);
        assertEquals(16,track.sequences.size());
        for(var clip:track.sequences.values()){
            int at=0;
            for(int i=0;i<clip.paths().length;i++){
                String path=clip.paths()[i];
                assertTrue(path,Files.exists(assets.resolve("webp512/"+path+".webp")));
                assertEquals(path,clip.at(at));
                at=clip.ends()[i];
                assertEquals(path,clip.at(at-1));
            }
            assertEquals(clip.loop()?clip.paths()[0]:null,clip.at(at));
        }
        for(String action:track.sequences.keySet()){
            assertTrue(track.preview(action,100));
            assertEquals(action,track.choose(100,"idle","idle",0,false,false,"").action());
            assertEquals("",track.choose(100+track.sequences.get(action).total(),"idle","idle",0,false,false,"").action());
        }
        track.clear();
        for(String event:new String[]{"angry","shy","moved","frustrated","scared"}){
            assertEquals(event,Rules.silentEmotion("react",90,event));
            track.trigger(new BodyMotion().choose(event,100,false,90,75,65,.9,1));
            var face=track.choose(150,"idle","read",500,false,false,"");
            assertTrue(face.path(),Files.exists(assets.resolve("webp512/"+face.path()+".webp")));
            assertFalse(face.action().isEmpty());
            track.clear();
        }
        var motion=new BodyMotion();
        track.trigger(motion.choose("win",100,false,100,100,100,.95,1));
        assertEquals("poses/win_jump",track.choose(500,"idle","read",500,false,false,"").path());
        assertEquals("poses/read",track.choose(3000,"idle","read",900,false,false,"").path());
        assertEquals("poses/tea_sip",track.choose(4500,"idle","sip",4000,false,false,"").path());
        assertEquals("expressions/talk_large",track.choose(4500,"idle","sip",4000,false,true,"talk_large").path());
    }
}
