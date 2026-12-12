package dev.muse.plus;

/** One second of mono PCM16. Energy and zero crossings are cues, never semantic labels. */
final class SoundWindow {
    record Cue(String label, boolean busy, boolean salient, double db) {}
    private double previous = -90;
    private boolean heard;
    Cue analyze(short[] pcm) {
        double sum = 0;
        int crossings = 0;
        for (int i=0; i<pcm.length; i++) {
            sum += (double)pcm[i]*pcm[i];
            if (i>0 && (pcm[i]<0)!=(pcm[i-1]<0)) crossings++;
        }
        double db = 10*Math.log10(Math.max(1,sum/pcm.length)/1073741824.0);
        boolean busy = db > -49;
        boolean spike = heard && busy && db-previous>12;
        String label = !busy ? (previous > -49 ? "音量低下（無音または取得不能）" : "")
                : spike ? "音量急増（効果音等の可能性）"
                : !heard ? "再生音あり" : Math.abs(previous-db)>7 ? "音量変化" : "";
        if (busy && !label.isEmpty()) label += crossings>2600 ? "・高域成分の可能性" : "";
        previous = db;
        heard |= busy;
        return new Cue(label,busy,spike,db);
    }
    static boolean mayVoice(long age, long sinceSound, boolean tense) {
        return age>=0 && age<=8000 && sinceSound>=1800 && !tense;
    }
}
