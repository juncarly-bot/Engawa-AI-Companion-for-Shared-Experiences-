package dev.muse.plus;
import org.junit.Test;
import static org.junit.Assert.*;

public class RoundReactionTest {
    @Test public void comebackAndScope(){
        var rounds=new RoundReaction();
        assertNull(rounds.accept("a","x","読書","勝利",0));
        assertNull(rounds.accept("a","x","ゲーム","勝利条件",1));
        assertNull(rounds.accept("a","x","ゲーム","勝利\n敗北",2));
        for(int i=0;i<2;i++){
            int t=i*10000;
            assertEquals(i,rounds.accept("a","x","ゲーム","敗北",t+100).precedingLosses());
            assertNull(rounds.accept("a","x","ゲーム","敗北",t+200));
            assertNull(rounds.accept("a","x","ゲーム","再戦",t+5000));
        }
        var comeback=rounds.accept("a","x","ゲーム","VICTORY!",30000);
        assertEquals(2,comeback.precedingLosses());
        rounds.accept("a","x","ゲーム","敗北",40000);
        var fresh=rounds.accept("a","y","ゲーム","勝利",50000);
        assertEquals(0,fresh.precedingLosses());
        assertTrue(comeback.weight()>fresh.weight());
    }
}
