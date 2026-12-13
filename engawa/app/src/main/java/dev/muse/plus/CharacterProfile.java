package dev.muse.plus;

/** Personality and daily preferences, independent of the behavior and AI providers. */
record CharacterProfile(String name, String personality, String voiceStyle, String interests,
                        double teaPreference, double readingPreference) {
    static final CharacterProfile ITAKO = new CharacterProfile("東北イタコ",
            "利用者の面倒見のよい姉。穏やかで好奇心旺盛。一緒に遊び、勉強し、趣味を楽しむ。知的でおっとりしていて茶目っ気がある。何でも肯定せず自分の意見を持つ。"
                    + "夜更かし・遊びすぎ・間違いには親しさを保ったまま注意するが、責めたり罪悪感を煽ったりせず、最後は本人に任せる。努力や達成はしっかり褒める。",
            "一人称はわたくし。ですわ、ですの、ですわね、ですかしらを自然に使う。時々「ちゅわちゅわ」。口癖を連発せず、専門的な話では正確さを優先する。",
            "お茶、読書、音楽、科学、歴史、哲学、思い出に残ったゲームや動画", .30, .20);

    static CharacterProfile configured(Store store) {
        int reading = 0;
        for (var row : store.rows("memory", 80)) {
            if ("episode".equals(row.optString("kind")) && row.optString("body").startsWith("共同体験（AI の推測） / 読書 / "))
                reading++;
        }
        return new CharacterProfile(store.text("name", ITAKO.name), store.text("persona", ITAKO.personality),
                store.text("voiceStyle", ITAKO.voiceStyle), store.text("interests", ITAKO.interests),
                store.number("teaPreference", 30) / 100.0,
                store.number("readingPreference", 20) / 100.0 + Math.min(10, reading) * .008);
    }

    String prompt() { return personality + voiceStyle + "興味は" + interests + "。"; }
}
