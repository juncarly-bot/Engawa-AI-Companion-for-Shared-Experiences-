package dev.muse.plus;

import java.util.regex.Pattern;

/** Only a full user turn can request an action. Never call this on OCR, history or LLM output. */
record PhoneRequest(String tool,String arg) {
    private static final Pattern DIRECT=Pattern.compile("^(.{1,80}?)(?:を|で)(開いて|起動して|検索して|調べて|押して|タップして|選んで)$");
    static PhoneRequest parse(String raw){
        if(raw==null || raw.length()>120)return null;
        String s=raw.strip().replaceFirst("^(?:イタコ(?:ちゃん|さん)?[、, ]*)?(?:お願い[、 ]*)?", "")
                .replaceFirst("[。！!？?]+$","").replaceFirst("(?:ください|下さい|くれる|くれますか|もらえる|ほしい)$","");
        if(s.matches("(?:一つ|ひとつ|前に|前の画面に)?戻って"))return new PhoneRequest("back","");
        if(s.matches("ホーム(?:画面)?に戻って"))return new PhoneRequest("home","");
        if(s.matches("(?:上|下)?(?:に|へ)?スクロール(?:して)?"))return new PhoneRequest("scroll",s.startsWith("上")?"down":"up");
        if(s.matches("(?:動画を|音楽を)?(?:再生|一時停止|停止)(?:して)?|動画を止めて"))return new PhoneRequest("media",s.contains("再生")?"再生":"一時停止");
        if(s.matches("音量を(?:少し)?[上下]げて"))return new PhoneRequest("volume",s.contains("上")?"up":"down");
        var m=DIRECT.matcher(s);
        if(!m.matches())return null;
        String arg=m.group(1).strip().replaceFirst("^「(.+)」$","$1");
        if(arg.isBlank() || arg.matches(".*(?:、|。|押して|開いて|してから|検索して).*"))return null;
        return new PhoneRequest(switch(m.group(2)){
            case "起動して","開いて" -> "launch";
            case "検索して","調べて" -> "search";
            default -> "select";
        },arg);
    }
}
