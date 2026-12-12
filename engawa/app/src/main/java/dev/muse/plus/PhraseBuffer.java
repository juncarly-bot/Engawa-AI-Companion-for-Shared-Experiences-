package dev.muse.plus;

import java.util.Arrays;

/** Mono 16 kHz. A half-second quiet tail closes a phrase. Only hard cuts overlap. */
final class PhraseBuffer {
    private static final int RATE=16000, OVERLAP=6400;
    private final short[] samples=new short[8*RATE];
    private int used, quiet, fresh;
    short[] push(short[] block,boolean active){return push(block,active,false);}
    short[] push(short[] block,boolean active,boolean loaded){
        if(block.length!=RATE && block.length!=RATE/4)throw new IllegalArgumentException();
        if(!active && fresh==0){used=0;quiet=0;return null;}
        System.arraycopy(block,0,samples,used,block.length);
        used+=block.length;
        if(active){quiet=0;fresh+=block.length;}else quiet+=block.length;
        if(quiet<RATE/2 && used+block.length<=(loaded?6:8)*RATE)return null;
        var result=Arrays.copyOf(samples,used);
        int keep=active?OVERLAP:0;
        System.arraycopy(samples,used-keep,samples,0,keep);
        Arrays.fill(samples,keep,used,(short)0);
        used=keep;fresh=quiet=0;
        return result;
    }
}
