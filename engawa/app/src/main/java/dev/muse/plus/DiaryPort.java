package dev.muse.plus;

import java.util.List;

/** Adapter seam for feature/daily-life's Diary.Book. No diary generation or second store. */
interface DiaryPort {
    record Day(String date,String body,String by){}
    List<Day> days(int limit);
    boolean edit(String date,String text);
    void delete(String date);
    DiaryPort EMPTY=new DiaryPort(){
        public List<Day> days(int limit){return List.of();}
        public boolean edit(String date,String text){return false;}
        public void delete(String date){}
    };
}
