package dev.muse.plus;

final class SpeechTiming {
    enum Choice { WAIT, VOICE, BUBBLE }
    static Choice choose(long age,long quiet,boolean tense,boolean focused,int confidence,float curiosity,float energy){
        if(age<0 || age>8000 || tense || focused || confidence<75 || confidence>100)return Choice.BUBBLE;
        int pause=1800+(int)(600*(1-energy)+400*(1-curiosity));
        if(quiet>=pause)return Choice.VOICE;
        return age+pause-quiet>8000?Choice.BUBBLE:Choice.WAIT;
    }
}
