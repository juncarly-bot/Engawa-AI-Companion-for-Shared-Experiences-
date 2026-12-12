package dev.muse.plus;
import java.util.Arrays;
class Measure{
 public static void main(String[] args){
  var s=new SoundWindow();
  short[][] data=new short[3][16000];
  for(int i=0;i<16000;i++){
    data[1][i]=(short)(500*Math.sin(.1*i));data[2][i]=(short)(12000*Math.sin(.1*i));
  }
  long[] times=new long[3600];int fp=0,tp=0;
  for(int i=0;i<3600;i++){
   long start=System.nanoTime();
   boolean spike=s.analyze(data[i%30==29?2:1]).salient();
   times[i]=System.nanoTime()-start;
   if(spike){if(i%30==29)tp++;else fp++;}
  }
  Arrays.sort(times);
  System.out.println("tp="+tp+" fp="+fp+" p50="+times[1800]+"ns p95="+times[3420]+"ns");
 }
}
