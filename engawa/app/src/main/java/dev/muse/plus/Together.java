package dev.muse.plus;

/** Only a whole, direct invitation in a user turn may change the companion's routine. */
final class Together {
    private Together() {}

    static LifeEngine.Action invitation(String text) {
        if (text == null || text.length() > 60) return null;
        String turn = text.strip().replaceFirst("[！!?？。〜～]+$", "")
                .replaceFirst("^(?:イタコ(?:さん|ちゃん)?[、, 　]*)?(?:ちょっと[、 ]*)?(?:一緒に|いっしょに)?", "");
        if (turn.equals("お茶にしない") && !text.strip().matches(".*[？?]$")) return null;
        return switch (turn) {
            case "お茶しよう", "お茶にしよう", "お茶しよ", "お茶でも飲もう", "お茶を飲もう", "お茶飲もう", "お茶にしない" -> LifeEngine.Action.TEA;
            case "本を読もう", "本読もう", "読書しよう", "勉強しよう", "勉強しよ", "自習しよう" -> LifeEngine.Action.READ;
            case "ひと休みしよう", "休憩しよう", "一息つこう", "ひと息つこう", "少し休もう" -> LifeEngine.Action.REST;
            default -> null;
        };
    }

    // Ground small talk in the actor's actual pose. No screen text, inferred habits or invented book titles.
    static String moment(LifeEngine life) {
        return switch (life.action()) {
            case TEA -> "湯のみを手に、お茶の時間";
            case READ -> "本を開いている";
            case REST -> "ひと休み中";
            case SLEEP -> "うたた寝から目を覚ましたところ";
            case WATCH, IDLE -> life.interrupted() == LifeEngine.Action.READ ? "読みかけの本にしおりを挟んだところ" : "";
        };
    }

    static String expression(String text) {
        String line = text.strip();
        if (line.matches("(?s).*(つらい|辛かった|心配|無理しない|大丈夫ですか|疲れた).*")) return "worry";
        if (line.matches("(?s).*(悲しい|寂しい|残念|悔しい).*")) return "sad";
        if (line.matches("(?s).*(安心し|ほっとし|よかった|ひと息|ゆっくり休|おやすみ).*")) return "relief";
        if (line.matches("(?s).*(おめでとう|やりました|やった|解けました|報われ).*")) return "win";
        if (line.matches("(?s).*(ありがとう|照れます|嬉し|うれし|おかえり).*")) return "shy";
        if (line.matches("(?s).*(驚|びっくり|まさか).*")) return "surprise";
        if (line.matches("(?s).*(ふふ|面白い|笑っ).*")) return "funny";
        if (line.matches("(?s).*(気にな|どうして|不思議|かしら|[？?]).*")) return "interesting";
        return "nod";
    }

    /** Keep the most recent exchange in the small model's first 700 characters. */
    static String context(String moment,String turns,String diary,String related) {
        int start = Math.max(0, turns.length()-310);
        if (start > 0) {
            int boundary = turns.indexOf('\n',start);
            if (boundary >= 0 && boundary+1 < turns.length()) start = boundary+1;
            else if (Character.isLowSurrogate(turns.charAt(start))) start++;
        }
        return moment + turns.substring(start) + "\n" + diary + related;
    }

    /** No second prompt for a reply while the first question still hangs in the air. */
    static boolean holdQuestion(long elapsed, String act, String text) {
        return elapsed >= 0 && elapsed < 180_000 &&
                ("question".equals(act) || text.strip().endsWith("？") || text.strip().endsWith("?"));
    }

    /** Session-only. No return streaks, clock alarms, notifications or time-away messages. */
    static final class Welcome {
        private long left = -1;
        private boolean first = true;
        void leave(long now) { left = now; }
        String arrive(long now, int hour, boolean quiet, boolean idle) {
            boolean fresh = first || left >= 0 && now-left >= 30*60_000L;
            first = false;
            left = -1;
            if (!fresh || quiet || !idle) return "";
            return hour >= 7 && hour < 18 ? "wave" : "greeting";
        }
    }
}
