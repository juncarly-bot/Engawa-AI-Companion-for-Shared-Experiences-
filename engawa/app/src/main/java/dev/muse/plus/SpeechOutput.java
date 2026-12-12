package dev.muse.plus;

interface SpeechOutput {
    boolean speak(String text, boolean offline, Runnable finished);
    void stop();
}
