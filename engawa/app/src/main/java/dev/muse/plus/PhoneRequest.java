package dev.muse.plus;

import java.util.regex.Pattern;

/** Parse only the full, submitted user turn. Model output, clipboard and screen text never enter here. */
record PhoneRequest(String tool,String arg) {
    private static final Pattern DIRECT=Pattern.compile("^(.{1,80}?)(?:を|で)(開いて|起動して|検索して|調べて|押して|タップして|選んで|コピーして)$");
    private static final Pattern TIMER=Pattern.compile("([0-9]{1,4})(秒|分)(?:の)?タイマー(?:を)?(?:セットして|かけて|お願い)");
    static final String CAPABILITIES="利用者が直接頼める操作は、アプリ起動、検索、スクロール、戻る、ホーム、履歴、再生・一時停止、音量、コピー、タイマー、画面の名前付きボタンの選択。画面のボタンは本人の確認が必要。操作は端末が担当。実行を装わない。";
    static PhoneRequest parse(String raw){
        if(raw==null || raw.length()>120)return null;
        String s=raw.strip().replaceFirst("^(?:ねえ[、, ]*)?(?:イタコ(?:ちゃん|さん)?[、, ]*)?(?:お願い[、, ]*)?", "")
                .replaceFirst("[。！!？?]+$","").replaceFirst("(?:ください|下さい|くれる|くれるかな|くれますか|もらえる|もらえますか|ほしい|ちょうだい|お願いね|ね)$","").strip();
        if(s.matches("(?:何ができる|操作は何ができる|どんな操作ができる|何を頼める)(?:の|んですか|のかな)?"))return new PhoneRequest("help","");
        if(s.matches("(?:一つ|ひとつ|前に|前の画面に|一つ前に|ひとつ前に)?戻って"))return new PhoneRequest("back","");
        if(s.matches("ホーム(?:画面)?に戻って"))return new PhoneRequest("home","");
        if(s.matches("(?:最近のアプリ|アプリ履歴)を(?:見せて|開いて)"))return new PhoneRequest("recents","");
        if(s.matches("(?:もう)?(?:少し|ちょっと)?(?:上|下)?(?:に|へ)?スクロール(?:して)?"))return new PhoneRequest("scroll",s.contains("上")?"down":"up");
        if(s.matches("(?:(?:この)?(?:動画|音楽|曲)を)?(?:再生|一時停止|停止|再開)(?:して)?|(?:この)?(?:動画|音楽|曲)を止めて"))
            return new PhoneRequest("media",s.contains("再生")||s.contains("再開")?"再生":"一時停止");
        if(s.matches("(?:音量|音)を(?:少し|ちょっと)?[上下]げて"))return new PhoneRequest("volume",s.contains("上")?"up":"down");
        var timer=TIMER.matcher(s);
        if(timer.matches()){
            int seconds=Integer.parseInt(timer.group(1))*(timer.group(2).equals("分")?60:1);
            return seconds>0 && seconds<=86400?new PhoneRequest("timer",String.valueOf(seconds)):null;
        }
        s=s.replaceFirst("^(?:Google|グーグル|ブラウザ)で(?=.+を(?:検索して|調べて)$)","");
        var m=DIRECT.matcher(s);
        if(!m.matches())return null;
        String arg=m.group(1).strip();
        if(arg.isBlank() || arg.matches(".*(?:、|。|押して|開いて|してから|検索して|しないで|と言われ|と書いて).*"))return null;
        String tool=switch(m.group(2)){
            case "起動して","開いて" -> "launch";
            case "検索して","調べて" -> "search";
            case "コピーして" -> "copy";
            default -> "select";
        };
        if(tool.equals("select"))arg=arg.replaceFirst("^「(.+)」(?:の?ボタン)?$","$1");
        else arg=arg.replaceFirst("^「(.+)」$","$1");
        return new PhoneRequest(tool,arg);
    }
}
