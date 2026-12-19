package lab;
import java.util.*;
import static lab.Envelope.*;
import static lab.Context.*;
class EnvelopeTest {
 public static void main(String[] args){
  var a=Checks.e(1,0,"valid","扉が開く");
  var b=new E("r2",3,4,"prediction","self","valid","r1",.7,.8,"hypothesis",0,"鍵を使ったのかも",.4);
  Request r=Checks.q(5,true,true,false,3);
  var x=prepare("落ち着いた話し方","profile1",1,List.of(a),r,1024);
  var y=prepare("落ち着いた話し方","profile1",1,List.of(a,b),r,1024);
  var d=send(y,x,true,1,true,5,5,"profile1");
  var f=send(y,x,false,1,true,5,5,"profile1");
  assert !d.replace()&&d.user().contains("r2")&&!d.user().contains("r1");
  assert f.replace()&&(f.system()+f.user()).equals(y.packet().full());
  assert send(x,y,true,1,true,5,5,"profile1").replace();
  assert validate(y,new Claim("開いた",List.of("r1"),false),List.of(a,b));
  assert !validate(y,new Claim("断定",List.of("r2"),false),List.of(a,b));
  assert !validate(y,new Claim("削除",List.of("r1"),false),List.of(b));
  assert validate(y,new Claim("不明",List.of(),true),List.of());
  for(int j=0;j<4;j++){
   try{send(y,x,true,j==0?2:1,j!=1,5,j==2?3:5,j==3?"profile2":"profile1");throw new AssertionError();}
   catch(IllegalStateException ok){}
  }
  System.out.println("fullUnits,deltaUnits,restoredUnits");
  System.out.println(units(y.packet().full())+","+units(d.user())+","+units(f.system()+f.user()));
 }
}
