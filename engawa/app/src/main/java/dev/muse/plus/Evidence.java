package dev.muse.plus;

import java.util.LinkedHashSet;

/** Fit screen evidence before optional history, without duplicating OCR and accessibility lines. */
final class Evidence {
    static String page(String text,String lower){
        var lines=new LinkedHashSet<String>();
        for(String line:text.split("\n")){
            String clean=NarrativeMemory.withoutClock(line).strip();
            if(!clean.isEmpty())lines.add(clean);
        }
        String page=String.join("\n",lines);
        if(page.length()>450 && lower!=null && !lower.isBlank() && !page.startsWith(lower))
            return lower.substring(0,Math.min(180,lower.length()))+"\n"+page;
        return page;
    }
}
