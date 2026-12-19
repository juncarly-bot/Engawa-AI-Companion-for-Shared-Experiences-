package dev.muse.plus;
import java.io.*;
public class Legacy{
 public static void main(String[]args)throws Exception{
  var r=new BufferedReader(new InputStreamReader(System.in));
  for(String line;(line=r.readLine())!=null;){
   var x=line.split("\t");long start=1000000000L,now=start+86400000L*Long.parseLong(x[3]);
   int a=MemoryRank.score("episode",x[0],"user",5,start,100,false,x[2],now);
   int b=MemoryRank.score("episode",x[1],"user",5,now-1,100,false,x[2],now);
   System.out.println(Math.max(a,b)<0?"-":a>b?"a":"b");
  }
  for(String x:new String[]{"probe@example.invalid","000000","000-0000-0000","000000000000","0000000000000000","認証コード 000000"})
   System.err.println(Rules.confidential(x));
 }
}
