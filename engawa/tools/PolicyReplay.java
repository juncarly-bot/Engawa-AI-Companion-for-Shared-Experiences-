package dev.muse.plus;

import java.util.List;

/** Isolates the effect of the dispatch boundary. Counts consultations, not remote requests. */
public class PolicyReplay {
    public static void main(String[] args) {
        for (int minutes : new int[]{10,60,180}) {
            var engine = new ContextEngine();
            int baseline=0, dispatch=0, outcomes=0, selected=0, interrupted=0, spoken=0;
            engine.frame(0,"game","start",0);
            engine.activity("ゲーム",100,true,0);
            engine.consumed(1000);
            for(long t=35000; t<=minutes*60000L; t+=35000){
                int i=(int)(t/35000);
                boolean win=i%10==0;
                boolean dialogue=i%20==0;
                if(win) {
                    outcomes++;
                    engine.acoustic(t-250,List.of(new AcousticEvents.Hit("歓声",t-250,975,.8f)));
                } else if(i%3==0) engine.sound(t-200,"",true,true);
                if(dialogue)engine.words(t-200,t-150,"待って","会話");
                engine.frame(t,"game",win?"勝利":"start",i%2==0?0:-1);
                var scene=engine.snapshot(t);
                if(CompanionPolicy.gate(scene,true,false,false,45).consult())baseline++;
                if(CompanionPolicy.dispatchGate(scene,true,false,false,45).consult()){
                    dispatch++;
                    if(win){
                        selected++;
                        var result=CompanionPolicy.decide(scene,new CompanionPolicy.Proposal(
                            "speak",96,"やったね！","happy","",200,true,-1,"",List.of()),
                            new CompanionPolicy.Settings(45,0,.6f,false,false,100));
                        if(result.speaks()){
                            spoken++;
                            if(dialogue)interrupted++;
                        }
                    }
                }
                engine.consumed(t);
            }
            System.out.printf("%dm gate=%d dispatch=%d outcomes=%d/%d spoken=%d interrupted=%d%n",
                    minutes,baseline,dispatch,selected,outcomes,spoken,interrupted);
            if(interrupted!=0 || selected!=outcomes || dispatch>=baseline)throw new AssertionError();
        }
    }
}
