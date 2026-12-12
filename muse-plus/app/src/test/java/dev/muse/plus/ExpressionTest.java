package dev.muse.plus;

import java.util.List;
import org.junit.Test;
import static org.junit.Assert.*;

/** Lively talk style, history-weighted feelings, resume and reappearance (JVM, simulated input). */
public class ExpressionTest {
    static final long MIN = 60000L, DAY = 86400000L, T0 = 1_800_000_000_000L;

    private static NarrativeMemory film() {
        var m = new NarrativeMemory(new NarrativeScenarioTest.MapStore());
        m.bind(NarrativeMemory.ref("灯台 第1話"), "p", "動画", "", T0);
        return m;
    }

    @Test public void sameBetrayalFeelsStrongerWhenEngawaTrustedTheTraitor() {
        var stranger = film();
        stranger.apply(NarrativeScenarioTest.note("ミナがアキラを裏切った", List.of("ミナ", "アキラ"), 80), "", 85, "", "", T0 + MIN);
        var cold = stranger.apply(NarrativeScenarioTest.note("ミナがアキラを裏切った", List.of("ミナ", "アキラ"), 80), "", 85, "", "", T0 + 2 * MIN).detail();

        var friend = film();
        for (int i = 0; i < 6; i++) friend.apply(NarrativeScenarioTest.note("ミナがアキラを助けた " + i, List.of("ミナ", "アキラ"), 70), "", 90, "", "", T0 + i * 1000);
        var hot = friend.apply(NarrativeScenarioTest.note("ミナがアキラを裏切った", List.of("ミナ", "アキラ"), 90), "", 90, "", "", T0 + 10 * MIN).detail();
        assertEquals("disappointed", hot.event());
        assertTrue(hot.reason(), hot.reason().contains("信じていた"));
        assertTrue("history raises intensity: " + hot.intensity() + " vs " + cold.intensity(), hot.intensity() > cold.intensity() + .2);
        // The disappointment persists on the person and is stated in the prompt context.
        var mina = friend.current().lookup("ミナ");
        assertTrue(friend.current().impression(mina.id).values[Appraisal.DISAPPOINT] > 0);
        assertTrue(friend.context("ミナ", T0 + 11 * MIN, 700).core().contains("失望"));
    }

    @Test public void angerAtAVillainTurnsIntoSatisfactionWhenTheyFall() {
        var m = film();
        m.apply(NarrativeScenarioTest.note("カイがソラを攻撃した", List.of("カイ", "ソラ"), 80), "", 90, "", "", T0 + MIN);
        m.apply(NarrativeScenarioTest.note("カイがリコを襲った", List.of("カイ", "リコ"), 80), "", 90, "", "", T0 + 2 * MIN);
        var fall = m.apply(NarrativeScenarioTest.note("カイが倒れた", List.of("カイ"), 85), "", 90, "", "", T0 + 3 * MIN).detail();
        assertEquals("win", fall.event());
        assertEquals("痛快", fall.label());
        var win = m.apply(NarrativeScenarioTest.note("カイが勝利した", List.of("カイ"), 85), "", 90, "", "", T0 + 4 * MIN).detail();
        assertEquals("angry", win.event());
    }

    @Test public void overturnedLongHeldBeliefIsASurpriseScaledByHowLongItHeld() {
        var m = new NarrativeMemory(new NarrativeScenarioTest.MapStore());
        m.bind(NarrativeMemory.ref("影 第1話"), "p", "動画", "02:00 / 24:00", T0);
        m.apply(NarrativeScenarioTest.note("レンは医者だと名乗った", List.of("レン"), 60, "レン|正体||医者|inferred"), "", 80, "", "", T0);
        m.bind(NarrativeMemory.ref("影 第4話"), "p", "動画", "10:00 / 24:00", T0 + 3 * DAY);
        var late = m.apply(NarrativeScenarioTest.note("レンの正体はスパイだった", List.of("レン"), 95, "レン|正体||スパイ|observed"), "レン スパイ", 95, "", "", T0 + 3 * DAY).detail();
        assertEquals("surprise", late.event());
        assertTrue(late.intensity() > .7);
        assertTrue(late.reason(), late.reason().contains("医者") && late.reason().contains("スパイ"));
    }

    @Test public void resumingAfterABreakRecallsFeelingsAndAppearanceOfAGrudge() {
        var store = new NarrativeScenarioTest.MapStore();
        var m = new NarrativeMemory(store);
        m.bind(NarrativeMemory.ref("灯台 第1話"), "p", "動画", "", T0);
        for (int i = 0; i < 6; i++) m.apply(NarrativeScenarioTest.note("ミナがアキラを助けた " + i, List.of("ミナ", "アキラ"), 70), "", 90, "", "", T0 + i);
        m.apply(NarrativeScenarioTest.note("ミナがアキラを裏切った", List.of("ミナ", "アキラ"), 90), "", 90, "", "", T0 + 5 * MIN);
        m.save();
        assertNull("no resume within a session", m.takeResume());
        var next = new NarrativeMemory(store);
        next.bind(NarrativeMemory.ref("灯台 第1話"), "p", "動画", "", T0 + DAY);
        var resume = next.takeResume();
        assertNotNull(resume);
        assertTrue(resume.feeling(), resume.feeling().contains("失望"));
        String line = Commentary.resumeLine(resume);
        assertTrue(line, line.startsWith("おかえりなさい") && line.contains("失望"));
        assertTrue(resume.prompt().contains("自然に思い出して"));
        assertNull(next.takeResume());
        var again = next.reappearance("ミナ「待って、話を聞いて」", T0 + DAY + MIN);
        assertTrue(again.present());
        assertTrue(List.of("disappointed", "angry").contains(again.event()));
        assertFalse("cooldown", next.reappearance("ミナがこちらを見た", T0 + DAY + 2 * MIN).present());
    }

    @Test public void reconciliationCoolsAnger() {
        var m = film();
        m.apply(NarrativeScenarioTest.note("カイがソラを攻撃した", List.of("カイ", "ソラ"), 80), "", 90, "", "", T0 + MIN);
        var kai = m.current().lookup("カイ");
        double before = m.current().impression(kai.id).values[Appraisal.ANGER];
        m.apply(NarrativeScenarioTest.note("カイがソラに謝り和解した", List.of("カイ", "ソラ"), 80), "", 90, "", "", T0 + 2 * MIN);
        assertTrue(m.current().impression(kai.id).values[Appraisal.ANGER] < before);
    }

    @Test public void livelyStyleSpeaksInBubblesDuringDialogueButNotAloud() {
        var engine = new ContextEngine();
        engine.activity("動画", 100, true, 0);
        engine.frame(0, "player", "字幕 ミナ「行かないで」", 1L);
        engine.words(0, 0, "行かないで", "会話");
        var s = engine.snapshot(500);
        var lively = new CompanionPolicy.Settings(45, 0, .5f, false, false, 75, true);
        var calm = new CompanionPolicy.Settings(45, 0, .5f, false, false, 75, false);
        var p = new CompanionPolicy.Proposal("speak", 70, "ミナ、そこで引き止めるのは反則ですわ", "sad", "", 300, true, -1, "", List.of(), true);
        var live = CompanionPolicy.decide(s, p, lively);
        assertTrue(live.describe(), live.speaks());
        assertFalse("voice waits for the line to end", live.voice());
        assertEquals("sad", live.emotion());
        assertFalse(CompanionPolicy.decide(s, p, calm).speaks());
        engine.userSpeech(600);
        var talking = CompanionPolicy.decide(engine.snapshot(700), p, lively);
        assertTrue(talking.speaks());
        assertFalse(talking.voice());
    }

    @Test public void livelyCapsAreHigherAndVoiceHasItsOwnPace() {
        assertEquals(6, CompanionPolicy.utteranceCap("動画", true));
        assertEquals(2, CompanionPolicy.utteranceCap("動画", false));
        var engine = new ContextEngine();
        engine.frame(0, "blog", "朝型生活のすすめ", 1L);
        var settings = new CompanionPolicy.Settings(45, 0, .5f, false, false, 75, true);
        var noVoice = CompanionPolicy.decide(engine.snapshot(0), new CompanionPolicy.Proposal("speak", 60,
                "毎朝5時起きを全員に勧めるのは乱暴だと思いますわ", "curious", "", 0, true, -1, "", List.of(), false), settings);
        assertTrue(noVoice.speaks());
        assertFalse(noVoice.voice());
        assertTrue(CompanionPolicy.speechThreshold(settings) < CompanionPolicy.speechThreshold(new CompanionPolicy.Settings(45, 0, .5f, false, false)));
    }

    @Test public void silentReactionsAreBolderInTheLivelyStyle() {
        var engine = new ContextEngine();
        engine.frame(0, "game", "ボス戦", 1L);
        var p = new CompanionPolicy.Proposal("react", 65, "", "happy", "", 0, true, -1, "", List.of());
        assertEquals("win", CompanionPolicy.decide(engine.snapshot(0), p, new CompanionPolicy.Settings(45, 0, .5f, false, false, 75, true)).emotion());
        assertEquals("", CompanionPolicy.decide(engine.snapshot(0), p, new CompanionPolicy.Settings(45, 0, .5f, false, false, 75, false)).emotion());
        engine.userSpeech(10);
        assertEquals("body reactions continue while the user talks", "win",
                CompanionPolicy.decide(engine.snapshot(20), p, new CompanionPolicy.Settings(45, 0, .5f, false, false, 75, true)).emotion());
    }

    @Test public void genericAndRepetitiveRemarksAreRejected() {
        assertEquals("中身のない定型の感想", Commentary.reject("すごいですね！", "ボス戦", List.of()));
        assertEquals("中身のない定型の感想", Commentary.reject("わあ、面白いですわね", "", List.of()));
        assertEquals("直前と同じ書き出し", Commentary.reject("ミナさん、また嘘をつきましたわね", "ミナ", List.of("ミナさん、また嘘をついたのですね")));
        assertEquals("a shared subject is fine", "", Commentary.reject("アキラ君が権利書を取り戻したのは痛快ですわ", "アキラ", List.of("アキラ君の妹が人質だったなんて")));
        assertEquals("", Commentary.reject("ミナが鍵を隠した理由、第2話の約束と関係ありそうですわ", "ミナ 鍵", List.of()));
        assertEquals("", Commentary.reject("許せませんわ", "", List.of()));
        assertTrue(Commentary.stance("この主張には反対ですわ"));
    }

    @Test public void moodAndMotionUnderstandTheNewFeelings() {
        for (String e : List.of("angry", "disappointed", "worry", "relief")) {
            var cue = new BodyMotion().choose(e, 1000, false, 75, 75, 60, .6, .8f);
            assertNotNull(cue);
            var pose = cue.at(1000 + cue.duration() / 2);
            assertTrue(e, Math.abs(pose.ear()) > 0);
        }
        assertEquals("angry", Rules.emotionEvent("angry"));
        assertEquals("怒り", MoodMath.label(new float[10], "angry", 0));
        var f = new Appraisal.Feeling("angry", "怒り", .9, 1, "カイ", "");
        assertTrue(f.valence() < -.8 && f.arousal() > .8);
    }

    @Test public void workTitleIsOnlyProposed() {
        assertEquals("星の航路", ObservationDecision.workTitle("{\"act\":\"wait\",\"score\":0,\"story\":{\"work\":\"星の航路\"}}"));
        assertEquals("", ObservationDecision.workTitle("{\"act\":\"wait\",\"score\":0}"));
        assertEquals("", ObservationDecision.workTitle("not json"));
    }

    @Test public void ruleStoryFindsSpeakersAndActorsWithoutInventingFacts() {
        var note = RuleStory.extract("アキラ「僕が修理を手伝うよ」 ミナ「本当に？」 05:20 / 24:00");
        assertEquals(List.of("アキラ", "ミナ"), note.people());
        assertTrue(note.claims().isEmpty());
        assertFalse(note.scene().contains("05:20"));
        assertTrue(RuleStory.extract("STAGE 1 SCORE 1200 コンボ x8").people().isEmpty());
        assertEquals(List.of("ハル", "トキ"), RuleStory.extract("ハルは司書のトキさんに声をかけられた。").people());
    }

    @Test public void smallModelScoresAreNormalizedAndReactWithTextBecomesABubble() throws Exception {
        assertEquals(80, ObservationDecision.parse("{\"act\":\"react\",\"score\":0.8,\"text\":\"\"}").score());
        assertEquals(85, ObservationDecision.parse("{\"act\":\"react\",\"score\":85.0}").score());
        assertThrows(Exception.class, () -> ObservationDecision.parse("{\"act\":\"react\",\"score\":85.5}"));
        assertThrows(Exception.class, () -> ObservationDecision.parse("{\"act\":\"react\",\"score\":\"90\"}"));
        var engine = new ContextEngine();
        engine.frame(0, "game", "BOSS 雷の竜", 1L);
        var p = new CompanionPolicy.Proposal("react", 85, "雷の竜、さっきより動きが速いですわ。焦らずに", "worry", "", 0, true, -1, "", List.of());
        assertTrue(CompanionPolicy.decide(engine.snapshot(0), p, new CompanionPolicy.Settings(45, 0, .5f, false, false, 75, true)).speaks());
        assertFalse(CompanionPolicy.decide(engine.snapshot(0), p, new CompanionPolicy.Settings(45, 0, .5f, false, false, 75, false)).speaks());
    }

    @Test public void catchphrasesFillersAndPlayerClocksAreTamed() {
        String style = CharacterProfile.ITAKO.voiceStyle();
        assertEquals("雷の竜を倒して新記録ですわね。", Commentary.tame("ちゅわちゅわ、雷の竜を倒して新記録ですわね。", List.of("ちゅわちゅわ、惜しいですわ"), style));
        assertEquals("朝型が万人に効くとは思えませんわ", Commentary.tame("わたくし、朝型が万人に効くとは思えませんわ", List.of(), style));
        assertEquals("わたくしは朝の静けさが好きですけれど", Commentary.tame("わたくしは朝の静けさが好きですけれど", List.of(), style));
        assertEquals("ちゅわちゅわ、いいですわね", Commentary.tame("ちゅわちゅわ、いいですわね", List.of(), style));
        assertEquals("カイがアキラに封筒を渡した。（再生位置 18:50/24:00）", NarrativeMemory.withoutClock("カイがアキラに封筒を渡した。 18:50 / 24:00"));
        assertTrue(Commentary.avoid(List.of("ミナさん、ずるいですわ")).contains("「ミナさん」"));
        assertFalse(Commentary.avoid(List.of("ミナさん、ずるいですわ")).contains("ずるいですわ"));
    }

    @Test public void inventedPastAndBrokenFillersAreFixed() {
        assertEquals("ステージ2で2600点ですわね。", Commentary.dropInventedPast(
                "ステージ2で2600点ですわね。このゲームの音は昔読んだ『星の歌』の節と似ていますわ。", "STAGE 2 SCORE 2600"));
        assertEquals("前に見た灯台の場面、ミナが泣いていましたわ。", Commentary.dropInventedPast(
                "前に見た灯台の場面、ミナが泣いていましたわ。", "ミナが泣いている 灯台"));
        assertEquals("あキラさん、修理を手伝うなんて優しいですわね", Commentary.tame("あキラさん、修理を手伝うなんて優しいですわね", List.of(), ""));
        assertEquals("アキラさん、ありがとう", Commentary.tame("あ、アキラさん、ありがとう", List.of(), ""));
    }

    @Test public void reconciliationIsReliefNotResentment() {
        var m = film();
        for (int i = 0; i < 6; i++) m.apply(NarrativeScenarioTest.note("ミナがアキラを助けた " + i, List.of("ミナ", "アキラ"), 70), "", 90, "", "", T0 + i);
        m.apply(NarrativeScenarioTest.note("アキラがミナを裏切った", List.of("ミナ", "アキラ"), 90), "", 90, "", "", T0 + 5 * MIN);
        var made = m.apply(NarrativeScenarioTest.note("ミナとアキラが和解した", List.of("ミナ", "アキラ"), 85), "", 90, "", "", T0 + 20 * MIN).detail();
        assertEquals("relief", made.event());
    }

    @Test public void aQuestionResolvedRightAfterBeingAskedIsNotRelief() {
        var m = film();
        m.apply(new StoryNote("", List.of(), List.of(), "", "鍵は誰のものか", "", "", 50), "", 80, "", "", T0);
        var quick = m.apply(new StoryNote("", List.of(), List.of(), "", "", "", "鍵は誰のものか分かった", 50), "", 80, "", "", T0 + 1000).detail();
        assertFalse(quick.present());
    }

    @Test public void smallOnDeviceModelsKeepCalmSpeech() {
        assertTrue(Prompts.livelySpeech("lively", "embedded", "4B"));
        assertFalse(Prompts.livelySpeech("lively", "embedded", "2B"));
        assertFalse(Prompts.livelySpeech("lively", "embedded", "0.8B"));
        assertTrue(Prompts.livelySpeech("lively", "local", "0.8B"));
        assertFalse(Prompts.livelySpeech("calm", "cloud", "4B"));
    }

    @Test public void deviceActionPhraseIsAppraisedWhenTheModelSceneOmitsIt() {
        var m = film();
        for (int i = 0; i < 6; i++) m.apply(NarrativeScenarioTest.note("ミナがアキラを助けた " + i, List.of("ミナ", "アキラ"), 70), "", 90, "", "", T0 + i);
        var felt = m.apply(NarrativeScenarioTest.note("アキラが権利書を渡した", List.of("アキラ"), 80),
                "アキラがミナを裏切った。灯台の権利書をカイに渡す", 85, "", "", T0 + 10 * MIN).detail();
        assertEquals("disappointed", felt.event());
    }
}
