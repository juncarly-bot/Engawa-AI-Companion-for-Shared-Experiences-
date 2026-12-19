package lab;
import java.util.*;
import java.nio.file.*;
import java.io.*;
import static lab.Context.*;
/** Same eight items. Mutations are diagnostics, never new independent works. */
class Stress {
 public static void main(String[] args)throws Exception{
  try(var w=new PrintWriter("stress.csv")){
   w.println("condition,mode,questions,hits,outOf,both,meanUnits");
   var labels=Files.readAllLines(Path.of(".build/labels"));
   for(String variant:List.of("intact","noEdge","wrongEdge","noGoal","paraphrase","ocr","noRelevance","noImportance","noRecency","noMetadata")){
    for(char mode:"CEFGH".toCharArray()){
     int n=0,hits=0,both=0,cost=0;
     List<E> rows=new ArrayList<>();String question="",purpose="";int sample=0;
     for(String line:Files.readAllLines(Path.of(".build/input"))){
      var x=line.split("\t",-1);
      if(x[0].equals("Q")){
       sample=Integer.parseInt(x[1])-797;
       if(sample<3)continue;
       rows.clear();question=x[5];purpose=x[4];
       if(variant.equals("noGoal")||variant.equals("noMetadata"))purpose="recall";
       if(variant.equals("paraphrase"))question=List.of("あれ、どこかで見なかった？","どうして運べなかったの？","読み通りだったかな","これ前に一緒に聴かなかった？","担当はどっちだっけ","結局いつ始まるって？","あそこで折れたように見えるのはどうして？","二人の好みは同じ？").get(sample-3);
       continue;
      }
      if(sample<3)continue;
      String text=x[12],link=x[7];
      if(variant.equals("noEdge")||variant.equals("noMetadata"))link="";
      if(variant.equals("wrongEdge")&&x[1].equals("41"))link="40";
      if(variant.equals("ocr"))text=text.replace('十','＋').replace('水','氷').replace('蓮','連').replace('門','問').replace('舟','丹');
      if(variant.equals("noRecency")&&Long.parseLong(x[2])<=3600000)x[2]="0";
      rows.add(new E(x[1],Long.parseLong(x[2]),Long.parseLong(x[3]),variant.equals("noMetadata")?"event":x[4],x[5],x[6],link,Double.parseDouble(x[8]),variant.equals("noImportance")?.5:Double.parseDouble(x[9]),x[10],Long.parseLong(x[11]),text,variant.equals("noRelevance")?0:overlap(grams(question),text)));
      if(x[1].equals("46")){
       var p=compile(rows,new Request(question,purpose,3600000,3600000,true,true,false,3,false,false),mode,256,null);
       assert Collections.disjoint(p.rows().keySet(),Set.of("43","44","45","46"));
       var gold=Set.of(labels.get(796+sample).split("\t")[3].split(","));int hit=0;
       for(E e:rows)if(p.rows().containsKey(e.id())&&gold.contains(e.id()))hit++;
       n++;hits+=hit;cost+=p.tokens();if(hit==2)both++;
      }
     }
     assert n==8;
     w.println(variant+","+mode+","+n+","+hits+",16,"+both+","+cost/8.);
    }
   }
  }
 }
}
