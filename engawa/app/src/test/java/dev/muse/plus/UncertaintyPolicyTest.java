package dev.muse.plus;

import org.junit.Test;
import static org.junit.Assert.*;

/** Phase 9 item 8: missing evidence, uncertain hypotheses and confirmed memory admission. */
public class UncertaintyPolicyTest {
    @Test public void observedAndUserStatedFactsDifferFromInferredGuesses() {
        var observed = UncertaintyPolicy.assess(UncertaintyPolicy.Signals.none(UncertaintyPolicy.Truth.OBSERVED));
        assertEquals(UncertaintyPolicy.Level.CERTAIN, observed.level());
        assertFalse(observed.abstainSpeech());
        assertTrue(observed.allowFactAssertion());
        assertTrue(observed.allowMemoryWrite());
        assertTrue(observed.allowConfirmedMemory());
        assertTrue(observed.allowBody() && observed.allowExpression());

        var inferred = UncertaintyPolicy.assess(UncertaintyPolicy.Signals.none(UncertaintyPolicy.Truth.INFERRED));
        assertFalse(inferred.allowFactAssertion());
        assertTrue(inferred.allowMemoryWrite());
        assertFalse("guesses never become confirmed memory", inferred.allowConfirmedMemory());
        assertFalse(UncertaintyPolicy.mayStoreAsConfirmed(UncertaintyPolicy.Signals.none(UncertaintyPolicy.Truth.INFERRED)));

        var user = UncertaintyPolicy.assess(UncertaintyPolicy.Signals.none(UncertaintyPolicy.Truth.USER_STATED));
        assertTrue(user.allowFactAssertion());
        assertTrue(user.allowMemoryWrite());
        assertFalse("user-stated is not re-labelled as device-observed", user.allowConfirmedMemory());
        var unknown = UncertaintyPolicy.assess(UncertaintyPolicy.Signals.none(UncertaintyPolicy.Truth.UNKNOWN));
        assertFalse(unknown.allowFactAssertion());
        assertFalse(unknown.allowMemoryWrite());
    }

    @Test public void missingInputsAndStaleOrContradictoryEvidenceAbstainButAllowBody() {
        var none = UncertaintyPolicy.Signals.none(UncertaintyPolicy.Truth.OBSERVED);
        var screen = UncertaintyPolicy.assess(none.withScreenUnavailable());
        assertEquals(UncertaintyPolicy.Level.ABSTAIN, screen.level());
        assertTrue(screen.abstainSpeech());
        assertFalse(screen.allowFactAssertion());
        assertFalse(screen.allowMemoryWrite());
        assertTrue(screen.allowBody() && screen.allowExpression());
        assertTrue(screen.reasons().contains("screen_unavailable"));
        var audio = UncertaintyPolicy.assess(none.withAudioUnavailable());
        assertEquals(UncertaintyPolicy.Level.UNCERTAIN, audio.level());
        assertEquals("audio_unavailable", audio.reasons().get(0));
        assertFalse(audio.allowMemoryWrite());
        assertTrue(audio.allowBody());
        for (var pair : new Object[][]{
                {none.withSubtitleContradiction(), "subtitle_contradiction"},
                {none.withApiStale(), "api_reply_stale"},
                {none.withFutureUnknown(), "future_unknown"},
                {none.withUnverifiedModel(), "unverified_model"}}) {
            var a = UncertaintyPolicy.assess((UncertaintyPolicy.Signals) pair[0]);
            assertEquals(UncertaintyPolicy.Level.ABSTAIN, a.level());
            assertTrue(a.abstainSpeech());
            assertFalse(a.allowConfirmedMemory());
            assertTrue(a.allowBody() && a.allowExpression());
            assertTrue(a.reasons().toString(), a.reasons().contains((String) pair[1]));
            assertTrue(a.summary().contains("body=true"));
        }
    }

    @Test public void unknownIdentitySpeakerAndLowConfidenceAreUncertainNotAsserted() {
        var base = UncertaintyPolicy.Signals.none(UncertaintyPolicy.Truth.OBSERVED);
        var id = UncertaintyPolicy.assess(base.withIdentityUnknown());
        assertEquals(UncertaintyPolicy.Level.UNCERTAIN, id.level());
        assertTrue(id.abstainSpeech());
        assertTrue(id.reasons().contains("identity_unknown"));
        assertFalse(id.allowMemoryWrite());
        var speaker = UncertaintyPolicy.assess(base.withSpeakerUnknown());
        assertTrue(speaker.reasons().contains("speaker_unknown"));
        assertTrue(speaker.abstainSpeech());
        var low = UncertaintyPolicy.assess(base.withLowConfidence());
        assertEquals(UncertaintyPolicy.Level.UNCERTAIN, low.level());
        assertFalse(low.allowConfirmedMemory());
        assertFalse(low.allowFactAssertion());
        assertTrue(low.allowBody());
    }

    @Test public void packetAdapterMapsConflictAndUnverifiedInputs() {
        var clean = UncertaintyPolicy.fromPacket(null, true, true, false);
        assertFalse(UncertaintyPolicy.assess(clean).present() && !UncertaintyPolicy.assess(clean).allowBody());
        var noScreen = UncertaintyPolicy.assess(UncertaintyPolicy.fromPacket(null, false, true, false));
        assertTrue(noScreen.reasons().contains("screen_unavailable"));
        var stale = UncertaintyPolicy.assess(UncertaintyPolicy.fromPacket(null, true, true, true));
        assertTrue(stale.reasons().contains("api_reply_stale"));
        assertTrue(UncertaintyPolicy.mayStoreAsGuess(UncertaintyPolicy.Signals.none(UncertaintyPolicy.Truth.OBSERVED)));
        assertFalse(UncertaintyPolicy.mayStoreAsConfirmed(UncertaintyPolicy.Signals.none(UncertaintyPolicy.Truth.OBSERVED).withUnverifiedModel()));
    }
}
