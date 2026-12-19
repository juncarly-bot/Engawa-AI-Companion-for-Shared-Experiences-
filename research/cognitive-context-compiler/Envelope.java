package lab;
import java.util.*;
import static lab.Context.*;
/** Trusted persona is supplied by PersonalityPromptAssembler, never by evidence.
 * A session is scoped to one work/profile. No transport, no serialization of images. */
public final class Envelope {
 public record Prepared(Packet packet,long generation,long at,long cap,String profile){}
 public record Claim(String text,List<String> evidenceIds,boolean uncertain){}
 public record Delivery(String system,String user,boolean replace,boolean requestImage){}
 public static Prepared prepare(String persona,String profile,long generation,List<E> input,Request r,int budget){
  if(!r.consent()||persona.isBlank()||profile.isBlank())throw new IllegalArgumentException();
  Packet p=dynamic(input,r,budget-units(persona+"\n"));
  if(p.tokens()==0)throw new IllegalStateException("local action");
  Packet merged=new Packet(persona+"\n"+p.prefix(),p.header(),p.rows(),p.tokens()+units(persona+"\n"),p.action(),p.level(),p.image());
  return new Prepared(merged,generation,r.now(),r.cap(),profile);
 }
 public static Delivery send(Prepared next,Prepared old,boolean hasPrevious,long generation,
                             boolean consent,long now,long cap,String profile){
  if(!consent||generation!=next.generation||!profile.equals(next.profile)||cap!=next.cap||now!=next.at)
   throw new IllegalStateException("refresh snapshot");
  Packet p=next.packet;
  boolean canDiff=old!=null&&hasPrevious&&profile.equals(old.profile)&&old.at<=now&&old.cap<=cap;
  Delta d=transmit(p,old==null?null:old.packet,canDiff,generation,old==null?-1:old.generation);
  return new Delivery(d.replace()?p.prefix():"",d.replace()?p.full().substring(p.prefix().length()):d.payload(),d.replace(),p.image());
 }
 public static boolean validate(Prepared packet,Claim claim,List<E> visible){
  if(claim.text==null||claim.text.isBlank())return false;
  if(claim.evidenceIds.isEmpty())return claim.uncertain;
  if(!grounded(packet.packet,claim.evidenceIds))return false;
  for(String id:claim.evidenceIds){
   E e=visible.stream().filter(x->x.id().equals(id)).findFirst().orElse(null);
   if(e==null||!e.visible(packet.at,packet.cap)||!line(e).equals(packet.packet.rows().get(id)))return false;
   if(!claim.uncertain&&(!e.type().equals("fact")||e.conf()<.6))return false;
  }
  return true;
 }
}
