package dev.muse.plus;

/** No screen, OS or network. Same clock and signals for all settings. */
public class MotionReplay {
    public static void main(String[] args){
        for(int minutes:new int[]{10,60,180}){
            for(int rate:new int[]{0,25,75,100}){
                var motion=new BodyMotion();
                int count=0, oldCaptures=0, captures=0;
                var c=new Cognition();
                long next=0;
                for(long t=0;t<minutes*60000L;t+=500){
                    if(t%10000==0)oldCaptures++;
                    if(t>=next){
                        c.screen(t,"unchanged","",0);
                        next=t+c.interval(10000,t);
                        captures++;
                    }
                    if(t%1500==0){
                        var cue=motion.choose("music",t,true,rate,75,60,.6,.8f);
                        if(cue!=null){
                            count++;
                            for(long k=t;k<t+cue.duration();k+=16){
                                var pose=cue.at(k);
                                if(!Float.isFinite(pose.tilt())||Math.abs(pose.lean())>5)throw new AssertionError(pose);
                            }
                        }
                    }
                }
                System.out.printf("minutes=%d rate=%d gestures=%d staticSamples=%d->%d%n",minutes,rate,count,oldCaptures,captures);
            }
        }
    }
}
