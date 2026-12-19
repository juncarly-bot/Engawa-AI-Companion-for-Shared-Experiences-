package dev.muse.plus;
import static dev.muse.plus.Scheduler.*;
class Checks {
    static Event e(long t,String key,String kind,String semantic){
        return new Event(t,key,kind,"ゲーム",semantic,kind,0,0,0,false,false,false);
    }
    static Scheduler sim(int scene)throws Exception{
        var s=new Scheduler('D',Lab.NORMAL,true);int i=0;
        var z=Lab.scenes.get(scene).inputs();
        for(long t=0;t<24000;t+=50){
            while(i<z.size()&&z.get(i).e().ms()<=t)s.event(z.get(i++).e());
            s.frame(t);
            assert s.queue.size()<=4 && s.seen.size()<=64;
            assert !s.talk||(!s.blink&&s.owner.isEmpty());
            assert Math.abs(s.angle)<=26 && s.overflow==0;
            assert !(s.paused||s.stopped)||s.owner.isEmpty();
        }
        return s;
    }
    static void run()throws Exception{
        assert library.size()==53;
        var s=new Scheduler('D',Lab.NORMAL,true);
        for(String id:library.keySet()){
            s.track.clear();assert s.track.perform(id,0,1);
            assert s.track.choose(0,"idle","",0,false,false,"").path()!=null;
        }
        assert sim(26).log.stream().anyMatch(x->x.id().equals("lose"));
        assert sim(27).log.stream().anyMatch(x->x.id().equals("victory"));
        var easy=sim(0);var hard=sim(1);
        assert hard.log.stream().anyMatch(x->x.id().equals("victory_comeback"));
        assert easy.log.stream().noneMatch(x->x.id().equals("victory_comeback"));
        for(int i=2;i<Lab.scenes.size();i++)sim(i);
        s.event(e(0,"abc","win","win"));
        s.event(e(500,"abc","win","win"));
        assert s.duplicate==1 && s.starts==1;
        s.event(e(600,"abc","correct","lose"));
        assert s.owner.equals("lose") && s.queue.stream().noneMatch(x->victory(x.id()));
        s.event(e(900,"off","stop",""));
        s.event(e(1100,"bad","win","win"));s.frame(1300);
        assert s.stopped&&s.active==null&&s.queue.isEmpty();
        s.event(e(1400,"on","resume",""));s.frame(2400);
        assert s.angle==0&&s.gazeY==0&&s.seen.isEmpty();
        var silent=new Scheduler('D',new Preference(true,0,0,0),false);
        silent.event(e(500,"a","win","win"));silent.frame(9000);assert silent.starts==0;
        var ignored=new Preference(false,0,0,0);assert ignored.safe(0)==1;
        var b=new RuntimeBudget();
        assert RuntimeBudget.renderCaps(b.step(0,new RuntimeBudget.Inputs(0,true,50,true,false,false)))[0]==400;
        assert b.step(100,new RuntimeBudget.Inputs(3,false,50,true,false,false)).observationPaused();
        assert b.step(110,new RuntimeBudget.Inputs(0,false,80,true,false,false)).observationPaused();
        System.out.println("checks passed: "+Lab.scenes.size()+" scenarios, "+library.size()+" animation ids");
    }
}
