package dev.muse.plus;

import java.util.LinkedHashSet;

/** Fit screen evidence before optional history, without duplicating OCR and accessibility lines. */
final class Evidence {
    static String page(String text,String lower){
        var lines=new LinkedHashSet<String>();
        for(String line:text.split("\n")){
            String clean=NarrativeMemory.withoutClock(line).strip();
            if(clean.isEmpty())continue;
            // OCR often splits a line that the view hierarchy already supplies in full.
            String key=clean.replaceAll("[\\s　]+","");
            if(key.length()>=6 && lines.stream().anyMatch(old->old.replaceAll("[\\s　]+","").contains(key)))continue;
            lines.add(clean);
        }
        String page=String.join("\n",lines);
        if(page.length()>450 && lower!=null && !lower.isBlank() && !page.startsWith(lower))
            return lower.substring(0,Math.min(180,lower.length()))+"\n"+page;
        return page;
    }
}
