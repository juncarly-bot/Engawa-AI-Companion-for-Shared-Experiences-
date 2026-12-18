package dev.muse.plus;

import org.junit.Test;
import static org.junit.Assert.*;

/** Phase 9 item 4: playback/mic/Engawa/ambient separation, speaker echo tail, AEC, hysteresis and fallback. */
public class AudioEchoGuardTest {
    private static AudioEchoGuard.Inputs speakerEcho(boolean mic, boolean aec, double micProb, double corr) {
        return new AudioEchoGuard.Inputs(mic, aec, AudioEchoGuard.Route.SPEAKER, true, .85, -12, micProb, -10,
                false, corr, true);
    }

    @Test public void speakerEchoTailDoesNotBecomeUserSpeechButBodyReactionStays() {
        var guard = new AudioEchoGuard();
        var d = guard.observe(1_000, speakerEcho(true, false, .9, .8));
        assertEquals(AudioEchoGuard.Source.PLAYBACK, d.source());
        assertFalse(d.userSpeaking());
        assertTrue(d.suppressForEcho());
        assertTrue(d.keepBodyReaction());
        assertTrue(d.echoProbability() >= .55);
        // The 3 s tail keeps echoing after playback speech stops; mic voice must not cut in.
        var tail = guard.observe(2_500, new AudioEchoGuard.Inputs(true, false, AudioEchoGuard.Route.SPEAKER, false, 0, -70,
                .85, -8, false, .2, false));
        assertFalse(tail.userSpeaking());
        assertTrue(tail.suppressForEcho());
        assertTrue(tail.keepBodyReaction());
        assertTrue(tail.reason(), tail.reason().contains("残響"));
        // Once the tail is over, a real microphone utterance with AEC/headset can be user speech.
        var user = guard.observe(5_000, new AudioEchoGuard.Inputs(true, true, AudioEchoGuard.Route.HEADSET, false, 0, -70,
                .9, -8, false, .1, true));
        assertTrue(user.userSpeaking());
        assertEquals(AudioEchoGuard.Source.USER_MIC, user.source());
        assertFalse(user.allowSpeechOutput());
    }

    @Test public void unavailableMicrophoneNeverClaimsUserSpeechAndKeepsPlaybackClassification() {
        var guard = new AudioEchoGuard();
        var d = guard.observe(100, new AudioEchoGuard.Inputs(false, false, AudioEchoGuard.Route.SPEAKER, true, .7, -15,
                .9, -5, false, .9, true));
        assertEquals(AudioEchoGuard.Source.PLAYBACK, d.source());
        assertFalse(d.userSpeaking());
        assertTrue(d.allowSpeechOutput());
        assertTrue(d.keepBodyReaction());
        var none = guard.observe(200, new AudioEchoGuard.Inputs(false, false, AudioEchoGuard.Route.UNKNOWN, false, 0, -90,
                0, -90, false, 0, false));
        assertEquals(AudioEchoGuard.Source.AMBIENT, none.source());
        assertFalse(none.userSpeaking());
        assertTrue(none.reason().contains("マイク未取得"));
    }

    @Test public void engawaOwnVoiceIsSeparatedAndSuppressesSelfInterruption() {
        var guard = new AudioEchoGuard();
        var d = guard.observe(0, new AudioEchoGuard.Inputs(true, false, AudioEchoGuard.Route.SPEAKER, true, .6, -8,
                .9, -4, true, .9, true));
        assertEquals(AudioEchoGuard.Source.ENGAWA_VOICE, d.source());
        assertFalse(d.userSpeaking());
        assertFalse(d.allowSpeechOutput());
        assertTrue(d.keepBodyReaction());
    }

    @Test public void headsetHasShortEchoAndHysteresisAvoidsFlicker() {
        var guard = new AudioEchoGuard();
        var enter = guard.observe(1_000, new AudioEchoGuard.Inputs(true, false, AudioEchoGuard.Route.HEADSET, false, 0, -90,
                .8, -9, false, .05, true));
        assertTrue(enter.userSpeaking());
        // Mid value between exit (.32) and enter (.55) keeps the user speaking state.
        var middle = guard.observe(1_300, new AudioEchoGuard.Inputs(true, false, AudioEchoGuard.Route.HEADSET, false, 0, -90,
                .42, -9, false, .05, false));
        assertTrue(middle.userSpeaking());
        var exit = guard.observe(1_700, new AudioEchoGuard.Inputs(true, false, AudioEchoGuard.Route.HEADSET, false, 0, -90,
                .2, -50, false, .05, false));
        assertFalse(exit.userSpeaking());
        var headset = guard.observe(2_000, new AudioEchoGuard.Inputs(true, true, AudioEchoGuard.Route.HEADSET, true, .8, -14,
                .9, -7, false, .8, false));
        // Headset echo with low correlation is short/ignored when playback has stopped; routeOf is deterministic.
        assertTrue(guard.observe(2_500, new AudioEchoGuard.Inputs(true, true, AudioEchoGuard.Route.HEADSET, false, 0, -90,
                .8, -8, false, .1, false)).userSpeaking());
        assertEquals(AudioEchoGuard.Route.SPEAKER, AudioEchoGuard.routeOf(true, false, false));
        assertEquals(AudioEchoGuard.Route.HEADSET, AudioEchoGuard.routeOf(true, true, true));
        assertEquals(AudioEchoGuard.Route.BLUETOOTH, AudioEchoGuard.routeOf(false, false, true));
        assertEquals(AudioEchoGuard.Route.UNKNOWN, AudioEchoGuard.routeOf(false, false, false));
        assertNotNull(headset);
        guard.reset();
        assertFalse(guard.userActive());
    }

    @Test public void volumeRatioHelpsDetectSpeakerBleedWhileLowMicLevelStaysAmbient() {
        var guard = new AudioEchoGuard();
        // Playback is much louder than the mic and correlation is moderate: echo probability rises.
        var loud = guard.observe(0, new AudioEchoGuard.Inputs(true, false, AudioEchoGuard.Route.SPEAKER, true, .8, -5,
                .6, -12, false, .2, false));
        assertFalse(loud.userSpeaking());
        assertTrue(loud.suppressForEcho());
        // No playback and a very low mic level is ambient, never asserted as speech.
        var ambient = guard.observe(5_000, new AudioEchoGuard.Inputs(true, true, AudioEchoGuard.Route.HEADSET, false, 0, -90,
                .1, -60, false, 0, false));
        assertEquals(AudioEchoGuard.Source.AMBIENT, ambient.source());
        assertFalse(ambient.userSpeaking());
    }
}
