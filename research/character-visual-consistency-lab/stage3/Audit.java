package lab;
import static lab.TextureProof.*;
import java.nio.file.*;
import java.util.*;
class Audit {
 static Path path(String id){return Path.of(".build",id);}
 public static void main(String[] args)throws Exception{
  byte[] neutral=Files.readAllBytes(path("idle.original")),out=new byte[BYTES];
  proof(neutral,neutral,null,out);
  assert Arrays.equals(neutral,out);
  List<String> cases=Files.readAllLines(Path.of("regions.csv"));
  List<Long> timings=new ArrayList<>();
  List<byte[]> samples=new ArrayList<>();
  List<Registration> records=new ArrayList<>();
  for(String s:cases.subList(1,cases.size())){
   String[] a=s.split(",");
   int[] v=Arrays.stream(a).skip(1).limit(6).mapToInt(Integer::parseInt).toArray();
   var reg=new Registration(new Box(v[0],v[1],v[2],v[3]),v[4],v[5],Boolean.parseBoolean(a[7]));
   byte[] original=Files.readAllBytes(path(a[0]+".original"));
   samples.add(original);records.add(reg);
   proof(neutral,original,reg,out);
   Files.write(path(a[0]+".proof"),out);
  }
  assert records.size()==27;
  for(int i=0;i<30;i++)for(int j=0;j<27;j++){
   long t=System.nanoTime();
   proof(neutral,samples.get(j),records.get(j),out);
   if(i>=5)timings.add(System.nanoTime()-t);
  }
  Collections.sort(timings);
  System.out.println("samples,p50ns,p95ns,p99ns");
  System.out.println(timings.size()+","+timings.get(337)+","+timings.get(641)+","+timings.get(668));
 }
}
