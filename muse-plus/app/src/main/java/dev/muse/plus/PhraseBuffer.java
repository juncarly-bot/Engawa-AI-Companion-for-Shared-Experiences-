package dev.muse.plus;

/** Consume consecutive one-second blocks. Prefer quiet boundaries and retain no leading silence. */
final class PhraseBuffer {
    private final short[] samples=new short[8*16000];
    private int used;
    short[] push(short[] block,boolean active){
        if(block.length!=16000)throw new IllegalArgumentException();
        if(used==0&&!active)return null;
        System.arraycopy(block,0,samples,used,block.length);
        used+=block.length;
        if(active && used<samples.length)return null;
        var result=java.util.Arrays.copyOf(samples,used);
        java.util.Arrays.fill(samples,0,used,(short)0);
        used=0;
        return result;
    }
}
