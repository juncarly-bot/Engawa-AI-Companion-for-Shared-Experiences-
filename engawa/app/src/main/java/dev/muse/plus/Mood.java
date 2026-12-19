package dev.muse.plus;

import android.content.Context;
import java.util.Locale;

final class Mood {
    private static final String[] NAMES = {"joy", "curiosity", "calmness", "energy", "concern", "concentration", "affection", "boredom", "sleepiness", "relaxation"};
    private static final float[] BASE = {0.48f, 0.62f, 0.68f, 0.52f, 0.24f, 0.48f, 0.48f, 0.15f, .25f, .55f};
    private static final float[] DURATION = {1.1f, .9f, 1.4f, 1.5f, .7f, .6f, 2, 1, 1.8f, 1.2f};
    private final Store store;
    /** PS-03/PS-07: deletion generation at construction; a wiped generation can never write prefs back. */
    private final long openedEpoch;
    private final float[] values = new float[BASE.length];
    private long updated;
    private MiruEmotionDynamics.State miru;
    /** Phase 9 item 5: persistent multi-emotion state read after a single-event hold expires. */
    private final EmotionContinuity continuity = new EmotionContinuity();
    private String emotion = "";
    private long emotionUntil;

    Mood(Context context) {
        store = Store.get(context);
        openedEpoch = store.clearEpoch();
        long now = System.currentTimeMillis();
        miru = new MiruEmotionDynamics.State(store.prefs.getFloat("miru_valence", 0),
                store.prefs.getFloat("miru_arousal", .2f), store.prefs.getLong("miru_updated", now));
        updated = store.prefs.getLong("moodUpdated", System.currentTimeMillis());
        for (int i = 0; i < values.length; i++) {
            values[i] = Math.max(0, Math.min(1, store.prefs.getFloat("mood_" + NAMES[i], BASE[i])));
        }
        relax(System.currentTimeMillis());
    }

    synchronized void relax(long now) {
        long elapsed = now - updated;
        int minutes = store.number("moodMinutes", 30);
        for (int i = 0; i < values.length; i++) values[i] = MoodMath.relax(values[i], BASE[i], elapsed, Math.max(1, Math.round(minutes * DURATION[i])));
        updated = now;
        var previous = miru;
        miru = MiruEmotionDynamics.decay(miru, now);
        if (miru.updatedAt() != previous.updatedAt()) saveMiru();
    }

    synchronized void event(String event) {
        event(event, null, null);
    }

    synchronized void event(String event, Double valence, Double arousal) {
        event(event, valence, arousal, 0);
    }

    synchronized void event(String event, Double valence, Double arousal, double intensity) {
        relax(System.currentTimeMillis());
        continuity.observe(android.os.SystemClock.elapsedRealtime(), event, continuityIntensity(event, valence, arousal, intensity));
        float[] delta = switch (event) {
            case "win", "pet", "funny","moved","shy" -> new float[]{.14f, .03f, 0, .08f, -.04f, 0, .03f, -.08f};
            case "loss", "sad","scared","frustrated" -> new float[]{-.08f, 0, 0, -.04f, .12f, .03f, 0, 0};
            case "surprise" -> new float[]{.02f, .12f, -.04f, .08f, .03f, .03f, 0, -.04f};
            case "interesting" -> new float[]{.03f, .14f, 0, .02f, 0, .08f, 0, -.08f};
            case "night", "sleep" -> new float[]{0, 0, .04f, -.15f, 0, -.06f, 0, 0};
            case "talk" -> new float[]{.03f, .03f, 0, .02f, 0, 0, .02f, -.06f};
            // Shared concentration during games or study; it relaxes back like the other dimensions.
            case "focus" -> new float[]{0, .02f, .02f, 0, 0, .08f, 0, -.04f};
            // Story feelings (Appraisal). They decay like the other dimensions and through Miru valence.
            case "angry" -> new float[]{-.06f, .02f, -.1f, .06f, .06f, .02f, 0, -.06f};
            case "disappointed" -> new float[]{-.08f, 0, -.02f, -.05f, .05f, 0, 0, 0};
            case "worry" -> new float[]{-.02f, .03f, -.05f, 0, .12f, .03f, .02f, -.04f};
            case "relief" -> new float[]{.06f, 0, .08f, 0, -.1f, 0, .02f, -.03f};
            default -> new float[0];
        };
        for (int i = 0; i < delta.length; i++) values[i] = Math.max(0, Math.min(1, values[i] + delta[i]));
        if (event.equals("night") || event.equals("sleep")) values[8] = Math.min(1, values[8] + .12f);
        if (event.equals("rest") || event.equals("tea")) values[9] = Math.min(1, values[9] + .1f);
        double[] target = switch (event) {
            case "win", "pet", "funny" -> new double[]{.7, .65};
            case "scared","frustrated" -> new double[]{-.55,.8};
            case "moved","shy" -> new double[]{.5,.42};
            case "loss", "sad" -> new double[]{-.6, .35};
            case "surprise" -> new double[]{.15, .8};
            case "interesting" -> new double[]{.25, .55};
            case "night", "sleep" -> new double[]{-.05, .1};
            case "talk" -> new double[]{.2, .4};
            case "angry" -> new double[]{-.5, .75};
            case "disappointed" -> new double[]{-.45, .3};
            case "worry" -> new double[]{-.2, .5};
            case "relief" -> new double[]{.35, .25};
            default -> null;
        };
        if (target != null) {
            boolean supplied = valence != null && arousal != null;
            miru = MiruEmotionDynamics.update(miru, supplied ? valence : target[0], supplied ? arousal : target[1], System.currentTimeMillis());
        }
        emotion = event;
        long hold=switch(event){
            case "surprise" -> 1800;
            case "angry", "disappointed" -> 6000;
            case "interesting","funny","pet" -> 3200;
            case "loss","sad" -> 5500;
            default -> 4500;
        };
        emotionUntil = android.os.SystemClock.elapsedRealtime() + Math.round(hold*(.85+.3*miru.arousal()));
        save();
    }

    synchronized double activation(){relax(System.currentTimeMillis());return miru.arousal();}

    synchronized String expression() {
        relax(System.currentTimeMillis());
        if (android.os.SystemClock.elapsedRealtime() < emotionUntil) {
            return switch (emotion) {
                case "win", "pet" -> "happy";
                case "funny" -> "laugh";
                case "angry","shy" -> emotion;
                case "moved" -> "tear";
                case "scared" -> "worry";
                case "frustrated" -> "pout";
                case "tea", "rest" -> "relaxed";
                case "surprise" -> "surprise";
                case "loss", "sad" -> "sad";
                case "interesting" -> "think";
                case "focus" -> "serious";
                case "disappointed" -> "sad";
                case "worry" -> "worry";
                case "relief" -> "relaxed";
                case "sleep", "night" -> "sleep";
                default -> "idle";
            };
        }
        var carried = continuity.snapshot(android.os.SystemClock.elapsedRealtime());
        if (carried.intensity() >= .12 || carried.afterglow() >= .15) {
            String carriedExpression = carried.expression();
            if (!"idle".equals(carriedExpression)) return carriedExpression;
        }
        if (values[3] < .3f) return "sleep";
        if (values[4] > .6f) return "worry";
        if (values[0] > .62f) return "happy";
        if (miru.arousal() < .12) return "sleep";
        if (miru.valence() < -.45) return "sad";
        if (miru.valence() > .5) return "happy";
        return "idle";
    }

    private static double continuityIntensity(String event, Double valence, Double arousal, double intensity) {
        if (Double.isFinite(intensity) && intensity > 0) return Math.min(1, intensity);
        if (valence != null && arousal != null)
            return Math.max(.25, Math.min(1, .55 + Math.abs(valence) * .3 + arousal * .15));
        return switch (event == null ? "" : event) {
            case "win", "funny", "moved", "pet" -> .8;
            case "loss", "sad", "angry", "frustrated" -> .75;
            case "surprise" -> .7;
            case "scared", "worry", "tense", "disappointed" -> .65;
            case "relief" -> .6;
            default -> .5;
        };
    }

    synchronized EmotionContinuity continuity() { return continuity; }
    synchronized String continuitySummary() { return continuity.summary(android.os.SystemClock.elapsedRealtime()); }

    /** One of MoodMath.LABELS. It shapes tone and expression only; it never changes observed facts. */
    synchronized String label() {
        relax(System.currentTimeMillis());
        boolean recent = android.os.SystemClock.elapsedRealtime() < emotionUntil;
        return MoodMath.label(values.clone(), recent ? emotion : null, miru.valence());
    }

    synchronized float energy() { return values[3]; }
    synchronized float curiosity() { return values[1]; }
    synchronized float calmness() { return (values[2] + values[9]) / 2; }
    synchronized float sleepiness() { return values[8]; }
    synchronized String summary() {
        relax(System.currentTimeMillis());
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < values.length; i++) out.append(NAMES[i]).append(" ")
                .append(String.format(Locale.ROOT, "%.2f", values[i])).append(i == values.length - 1 ? "" : "  ");
        return out.append(String.format(Locale.ROOT, "  valence %.2f  arousal %.2f", miru.valence(), miru.arousal())).toString();
    }

    synchronized void save() {
        if (store.clearEpoch() != openedEpoch) return; // stale generation: fail closed at the commit boundary
        var edit = store.prefs.edit().putLong("moodUpdated", updated);
        for (int i = 0; i < values.length; i++) edit.putFloat("mood_" + NAMES[i], values[i]);
        edit.apply();
        saveMiru();
    }

    private void saveMiru() {
        if (store.clearEpoch() != openedEpoch) return;
        store.prefs.edit().putFloat("miru_valence", (float) miru.valence())
                .putFloat("miru_arousal", (float) miru.arousal()).putLong("miru_updated", miru.updatedAt()).apply();
    }
}
