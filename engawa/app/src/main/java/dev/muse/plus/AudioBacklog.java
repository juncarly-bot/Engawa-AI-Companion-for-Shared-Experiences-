package dev.muse.plus;

import java.util.ArrayDeque;
import java.util.Arrays;

/** Single producer and consumer. Only queued buffers can be evicted. */
final class AudioBacklog<T> {
    record Clip<T>(short[] pcm,long end,boolean priority,T delivery){
        long start(){return end-pcm.length/16;}
        void erase(){Arrays.fill(pcm,(short)0);}
    }
    private final ArrayDeque<Clip<T>> ring=new ArrayDeque<>(4);
    private int dropped;
    synchronized void offer(Clip<T> clip){
        expire(clip.end);
        if(ring.size()==4){
            Clip<T> victim=ring.peek();
            for(var item:ring)if(!item.priority){victim=item;break;}
            if(victim.priority && !clip.priority && clip.end-victim.end<4000){
                clip.erase();dropped++;return;
            }
            ring.remove(victim);
            victim.erase();dropped++;
        }
        ring.add(clip);
    }
    private void expire(long now){
        while(!ring.isEmpty() && now-ring.peek().end>8500){
            ring.remove().erase();dropped++;
        }
    }
    synchronized Clip<T> poll(long now){expire(now);return ring.poll();}
    synchronized int depth(){return ring.size();}
    synchronized int dropped(){return dropped;}
    synchronized void clear(){while(!ring.isEmpty())ring.remove().erase();}
    static String join(String previous,String next,long overlap){
        if(overlap<100 || overlap>900)return next;
        for(int i=Math.min(10,Math.min(previous.length(),next.length()));i>=3;i--)
            if(previous.regionMatches(previous.length()-i,next,0,i))return next.substring(i);
        return next;
    }
}
