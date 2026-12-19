package dev.engawa.cognitive.emotion;

/** A model that turns appraisal input into an emotion reading. */
public interface EmotionModel {
    String name();
    EmotionReading appraise(AppraisalInput input, long now);
    default void reset() {}
}
