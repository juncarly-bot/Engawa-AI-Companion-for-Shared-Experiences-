package dev.muse.plus;

import java.util.ArrayDeque;
import java.util.Iterator;

/**
 * Adapted from Miru attention_engine.py, commit cbea20b436a255e3cd26d952aaf952c003990b65:
 * _normalize_salience, record_signal and _merge_duplicate_locked.
 * Copyright Miru contributors; Apache-2.0, see assets/notices/Miru-Apache-2.0-LICENSE.txt.
 * This mobile adaptation stores only fingerprints in memory; it does not implement Miru's LLM loop.
 */
final class MiruAttentionSignals {
    enum Salience { DROP, WEAK, NORMAL, STRONG }
    private static final long AGE_MS = 3600000, DEDUP_MS = 600000;
    private static final int MAX_SIGNALS = 160;
    private final ArrayDeque<Signal> signals = new ArrayDeque<>();
    private static final class Signal {
        final String app, fingerprint;
        long time;
        int count;
        Salience salience;
        Signal(String app, String fingerprint, long time, Salience salience) {
            this.app = app; this.fingerprint = fingerprint; this.time = time; this.salience = salience; count = 1;
        }
    }
    static Salience screenshotSalience(int significance) {
        int value = Math.max(0, Math.min(5, significance));
        if (value < 2) return Salience.DROP;
        if (value == 2) return Salience.WEAK;
        if (value == 3) return Salience.NORMAL;
        return Salience.STRONG;
    }
    synchronized boolean record(long now, String app, String fingerprint, int significance) {
        Salience salience = screenshotSalience(significance);
        if (salience == Salience.DROP || app == null || app.isBlank() || fingerprint == null || fingerprint.isBlank()) return false;
        signals.removeIf(signal -> now >= signal.time && now - signal.time > AGE_MS);
        Iterator<Signal> iterator = signals.descendingIterator();
        while (iterator.hasNext()) {
            Signal previous = iterator.next();
            if (!previous.app.equals(app)) continue;
            long age = now - previous.time;
            if (age < 0 || age > DEDUP_MS) break;
            if (previous.fingerprint.equals(fingerprint)) {
                previous.time = now;
                previous.count++;
                if (salience.ordinal() > previous.salience.ordinal()) previous.salience = salience;
                return true;
            }
        }
        signals.addLast(new Signal(app, fingerprint, now, salience));
        while (signals.size() > MAX_SIGNALS) signals.removeFirst();
        return true;
    }
    synchronized String summary() {
        int repeats = 0;
        for (Signal signal : signals) repeats += Math.max(0, signal.count - 1);
        return "観察シグナル " + signals.size() + "件、繰り返し " + repeats + "件（画面内容は含まない）";
    }
    synchronized int size() { return signals.size(); }
    synchronized void clear() { signals.clear(); }
}
