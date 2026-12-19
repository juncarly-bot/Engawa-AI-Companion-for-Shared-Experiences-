package dev.muse.plus;

/** Short, additive motor commands. No authority to speak, write memory or move the window. */
final class BodyMotion {
    record Pose(float tilt,float lean,float rise,float stretch,float gaze,float ear,float hair) {}
    record Cue(String event,String previous,long start,long duration,float intensity,float arousal,boolean reflex) {
        Pose at(long now){
            if(now<=start || now>=start+duration)return new Pose(0,0,0,0,0,0,0);
            double t=Math.max(0,Math.min(1,(now-start)/(double)duration));
            float envelope=(float)(Math.sin(Math.PI*t)*(1.35-.8*t))*intensity;
            float swing=(float)Math.sin(Math.PI*4*t);
            float beat=(float)Math.sin(Math.PI*6*t);
            float lean=0,tilt=0,rise=0,stretch=0,gaze=0,ear=0;
            switch(event){
                case "funny" -> {tilt=4*beat;rise=4*Math.abs(beat);ear=4*beat;}
                case "pet","win" -> {
                    tilt=3*swing;ear=4;
                    if(intensity>.5)rise=(float)(10*Math.abs(Math.sin(2*Math.PI*t)));
                    else stretch=.02f;
                }
                case "surprise" -> {rise=8;stretch=.05f;ear=6;gaze=-.01f;}
                case "loss","sad" -> {tilt=-5+(event.equals("loss")?2*beat:0);stretch=-.045f;ear=-7;gaze=.012f;}
                case "music" -> {tilt=6*swing;lean=3*swing;ear=3*beat;rise=1.5f*Math.abs(beat);}
                case "night","sleep" -> {tilt=-3;stretch=-.035f;ear=-3;}
                case "nod" -> {stretch=-.05f*Math.abs(swing);ear=-2;}
                // Story feelings: a stiff, shaking lean for anger, a slow droop for disappointment.
                case "angry" -> {lean=-2;tilt=2.5f*beat;stretch=.03f;ear=-6;rise=1.5f*Math.abs(beat);}
                case "disappointed" -> {tilt=-4;stretch=-.06f;ear=-8;gaze=.016f;}
                case "worry" -> {tilt=-3+1.5f*swing;stretch=-.02f;ear=-4;gaze=.01f;}
                case "relief" -> {stretch=-.03f;rise=-1;ear=2;}
                case "glance" -> {gaze=.021f;tilt=2;ear=3;}
                default -> {tilt=5;lean=3;stretch=.025f;gaze=.013f;ear=4;}
            }
            return new Pose(tilt*envelope,lean*envelope,rise*envelope,stretch*envelope,
                    gaze*envelope,ear*envelope,(swing*3-tilt*.4f)*envelope);
        }
    }
    private Cue last;
    Cue choose(String event,long now,boolean reflex,int frequency,int amplitude,int expression,double arousal,float weight){
        if(!Double.isFinite(arousal)||!Float.isFinite(weight)||weight<=0||amplitude<=0 || expression<=0 || (reflex && frequency<=0))return null;
        long age=last==null?Long.MAX_VALUE:now-last.start;
        boolean repeat=last!=null&&last.event.equals(event)&&age<15000;
        // E2E-002 regression (REG-E2E01): a non-reflex win fallback must not overwrite a same-frame loss cue.
        if (last != null && !reflex && age <= 350 && "win".equals(event)
                && (last.event.equals("loss") || last.event.equals("sad") || last.event.equals("disappointed"))) return null;
        if(last!=null && (reflex && (age<last.duration || age<(11000-96*frequency)*(repeat?2:1))
                || !reflex && repeat && age<550))return null;
        float activation=(float)Math.max(0,Math.min(1,arousal));
        float continuity=age<10000 && (last.event.equals("loss")||last.event.equals("sad")) && event.equals("win")?1.18f:1;
        float strength=Math.min(1,continuity*weight*(.55f+.7f*activation)*amplitude/75f*expression/65f);
        long duration=(long)((event.equals("music")?2400:1100)*(1.2-.45*activation));
        last=new Cue(event,age<15000?last.event:"",now,duration,strength,activation,reflex);
        return last;
    }
    void clear(){last=null;}
}
