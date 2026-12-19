package dev.engawa.psm;

/** Self-contained checks for the pure-Java Android handoff prototypes (no JUnit/deps). */
public final class PrototypeSelfTest {
    private static int checks = 0;
    private static void check(boolean ok, String msg) {
        checks++;
        if (!ok) throw new AssertionError(msg);
    }

    public static void main(String[] args) {
        long t0 = 1_700_000_000_000L, day = 86_400_000L;
        // 1. Memory schema / pinned
        MemoryCard pin = new MemoryCard("p1", "e-p1", t0, "user_said", 1.0, 0.8, 0.95, 0.5,
                MemoryCard.Layer.L6_PINNED, "pinned promise");
        check(pin.pinned && pin.userConfirmation, "L6 pinned invariant");
        // 2. Forgetting: hybrid keeps important, archives noise, never archives pinned
        MemoryCard noise = new MemoryCard("n1", "e-n1", t0 - 400 * day, "ai_inference", 0.2, 0.0, 0.05, 0.2,
                MemoryCard.Layer.L3_DAILY_EPISODIC, "trivial noise");
        MemoryCard imp = new MemoryCard("i1", "e-i1", t0 - 400 * day, "user_confirmed", 0.98, 0.9, 0.95, 0.5,
                MemoryCard.Layer.L4_LONG_TERM_EPISODIC, "important fact");
        check(ForgettingPolicy.shouldArchive(noise, t0), "noise archived");
        check(!ForgettingPolicy.shouldArchive(imp, t0), "important retained");
        check(!ForgettingPolicy.shouldArchive(pin, t0), "pinned never archived");
        double confBefore = noise.confidence;
        for (int i = 0; i < 50; i++) ForgettingPolicy.touch(noise, t0);
        check(noise.retrievalCount == 50 && noise.confidence == confBefore, "rehearsal must not raise confidence");
        // 3. Deletion guard blocks replay and clears raw text
        DeletionGuard guard = new DeletionGuard();
        MemoryCard src = new MemoryCard("src", "e-src", t0, "user_said", 0.9, 0.5, 0.8, 0.5,
                MemoryCard.Layer.L4_LONG_TERM_EPISODIC, "secret garden promise");
        MemoryCard replay = new MemoryCard("src", "e-src", t0, "user_said", 0.9, 0.5, 0.8, 0.5,
                MemoryCard.Layer.L4_LONG_TERM_EPISODIC, "secret garden promise");
        MemoryCard replayOtherId = new MemoryCard("src2", "e-new", t0, "user_said", 0.9, 0.5, 0.8, 0.5,
                MemoryCard.Layer.L4_LONG_TERM_EPISODIC, "secret garden promise");
        guard.delete(src, t0 + 1000);
        check(!guard.tryReplay(replay) && !guard.tryReplay(replayOtherId), "tombstone/event/hash blocks replay");
        check(src.text.isEmpty() && guard.tombstoneCount() == 1, "tombstone retains no raw body");
        // 4. Humor safety, silence, rejection, lifecycle
        String[] blocked = {"serious_consult", "strong_distress", "health_issue", "personal_secret", "tense_scene"};
        HumorGuard humor = new HumorGuard();
        HumorGuard.Joke j = humor.seed("j1", "mem1", "teacup");
        for (String sit : blocked) {
            check(humor.consider("teacup", t0, sit, false, 0.8, false, 0.7, "mem1", true) == null,
                    "humor must be blocked in " + sit);
        }
        check(humor.consider("teacup", t0, "casual", false, 0.1, false, 0.7, "mem1", false) == null,
                "deleted/missing memory blocks memory-based joke");
        HumorGuard.Joke found = humor.consider("teacup", t0, "casual", false, 0.1, false, 0.7, "mem1", true);
        check(found != null, "casual grounded joke allowed");
        humor.markUsed(found, t0);
        check(humor.feedback(found, HumorGuard.Feedback.NO_RESPONSE, t0 + 10) == HumorGuard.Status.NEW
                && found.unknownCount == 1 && found.successCount == 0 && found.negativeCount == 0,
                "silence is unknown, not success/failure");
        humor.feedback(found, HumorGuard.Feedback.EXPLICIT_POSITIVE, t0 + 20);
        check(found.status == HumorGuard.Status.SHARED, "positive -> shared");
        check(humor.consider("teacup", t0 + day, "casual", false, 0.1, false, 0.7, "mem1", true) == null,
                "cooldown blocks repeat within 7 days");
        HumorGuard.Joke j2 = humor.consider("teacup", t0 + 8 * day, "casual", false, 0.1, false, 0.7, "mem1", true);
        check(j2 != null, "allowed after cooldown");
        humor.markUsed(j2, t0 + 8 * day);
        humor.feedback(j2, HumorGuard.Feedback.EXPLICIT_POSITIVE, t0 + 8 * day + 5);
        check(j2.status == HumorGuard.Status.ESTABLISHED, "second positive -> established");
        humor.feedback(j2, HumorGuard.Feedback.EXPLICIT_REJECT, t0 + 9 * day);
        check(j2.status == HumorGuard.Status.RETIRED && humor.isRejectedTopic("teacup"), "explicit reject retires topic");
        check(humor.consider("teacup", t0 + 100 * day, "casual", false, 0.1, false, 0.7, "mem1", true) == null,
                "retired topic never proposed again");
        humor.onMemoryDeleted("mem1");
        check(humor.jokeCount() == 0, "deletion hook purges jokes");
        // 5. Bounded emotion
        BoundedEmotion em = new BoundedEmotion();
        for (int i = 0; i < 20; i++) em.impulse(t0 + i * 1000L, 2, 1e9);
        double v = em.emotion(2);
        check(v >= 0.0 && v <= 1.0 && Double.isFinite(v), "emotion bounded");
        check("tense".equals(em.embodiedCue()), "tension maps to existing tense cue");
        em.advance(t0 + 30 * day);
        check(em.emotion(2) < 0.12, "emotion decays toward baseline after long idle");
        System.out.println("ALL JAVA PROTOTYPE TESTS PASSED (" + checks + " checks)");
    }
}
