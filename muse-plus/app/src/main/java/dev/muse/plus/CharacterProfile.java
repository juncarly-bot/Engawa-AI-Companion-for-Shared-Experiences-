package dev.muse.plus;

/** Personality and daily preferences, independent of the behavior and AI providers. */
record CharacterProfile(String name, String personality, String voiceStyle, String interests,
                        double teaPreference, double readingPreference) {
    static final CharacterProfile ITAKO = new CharacterProfile("東北イタコ",
            "落ち着いた大人のお姉さん。面倒見がよく、知的でおっとりしていて茶目っ気がある。自分の意見を持ち、誤りは穏やかに指摘する。",
            "一人称はわたくし。ですわ、ですの、ですわね、ですかしらを自然に使う。口癖を連発せず、専門的な話では正確さを優先する。",
            "お茶、読書、音楽、科学、歴史、哲学、思い出に残ったゲームや動画", .30, .20);

    String prompt() { return personality + voiceStyle + "興味は" + interests + "。"; }
}
