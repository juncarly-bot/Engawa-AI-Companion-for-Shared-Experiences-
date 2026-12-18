package dev.muse.plus;

/**
 * Where the character faces, decided on the device from the shared activity and the conversation. During
 * co-viewing the default is a three-quarter turn toward the screen (face still visible). Speaking, the
 * user talking or typing, and being touched turn it to the user; afterwards it holds briefly and returns
 * to the screen ("鑑賞再開"). An app switch does not snap the pose: a short grace keeps it while the next
 * app settles. The result is an angle for View.setRotationY on the existing artwork, so no new animation
 * assets are needed. No Android dependency; time is SystemClock.elapsedRealtime().
 */
final class ViewingPosture {
    enum Facing { FRONT, SCREEN, USER }

    /** screenSide: −1 the watched content is to the character's left, +1 to its right. */
    record Input(boolean coViewing, boolean talking, int screenSide) {}

    /** Largest turn that still shows both eyes on the flat artwork. */
    static final float SCREEN_ANGLE = 20f, ATTEND_EXTRA = 6f, PEEK_EXTRA = 7f, MAX_TURN = 26f;
    static final long SETTLE = 800, HOLD_AFTER_TALK = 1500, LEAVE_GRACE = 3000, ATTEND = 1500, PEEK = 900, EASE = 260;

    private Facing facing = Facing.FRONT;
    private long coViewingSince = -1, notViewingSince = -1, talkEndedAt = -1, attendUntil = -1, peekUntil = -1, lastTick = -1;
    private boolean wasTalking;
    private int side = -1;
    private float angle, peekAmount;
    private String reason = "正面";

    /** A short lean toward the screen when something changes there (scene change, new caption). */
    void attend(long now) { if (facing == Facing.SCREEN) attendUntil = now + ATTEND; }

    /**
     * Phase 8 item 3: a quicker, slightly deeper peek toward the screen on a salient scene change. It is separate
     * from {@link #attend(long)} (which is tied to screen events elsewhere) and respects the same safe turn limit.
     */
    void peek(long now) { if (facing == Facing.SCREEN) peekUntil = now + PEEK; }

    Facing tick(long now, Input in) {
        if (in.screenSide() != 0) side = in.screenSide() < 0 ? -1 : 1;
        if (in.coViewing()) { if (coViewingSince < 0) coViewingSince = now; notViewingSince = -1; }
        else { if (notViewingSince < 0) notViewingSince = now; }
        boolean viewing = coViewingSince >= 0 && now - coViewingSince >= SETTLE
                && (notViewingSince < 0 || now - notViewingSince < LEAVE_GRACE);
        if (!in.coViewing() && notViewingSince >= 0 && now - notViewingSince >= LEAVE_GRACE) coViewingSince = -1;
        if (wasTalking && !in.talking()) talkEndedAt = now;
        wasTalking = in.talking();
        Facing next;
        if (in.talking()) { next = Facing.USER; reason = "利用者へ振り向く"; }
        else if (talkEndedAt >= 0 && now - talkEndedAt < HOLD_AFTER_TALK) { next = Facing.USER; reason = "話し終えて少し待つ"; }
        else if (viewing) {
            next = Facing.SCREEN;
            reason = facing == Facing.USER ? "鑑賞再開" : now < peekUntil ? "画面に覗き込む" : "画面を一緒に見る";
        }
        else { next = Facing.FRONT; reason = "正面"; }
        facing = next;
        float extra = (now < attendUntil ? ATTEND_EXTRA : 0f) + (now < peekUntil ? PEEK_EXTRA : 0f);
        float target = facing == Facing.SCREEN ? side * Math.min(MAX_TURN, SCREEN_ANGLE + extra) : 0f;
        long dt = lastTick < 0 ? EASE : Math.max(0, now - lastTick);
        lastTick = now;
        float fade = Math.min(1f, dt / (float) EASE);
        angle += (target - angle) * fade;
        if (Math.abs(target - angle) < .05f) angle = target;
        float targetPeek = facing == Facing.SCREEN && now < peekUntil ? 1f : 0f;
        peekAmount += (targetPeek - peekAmount) * fade;
        if (Math.abs(targetPeek - peekAmount) < .02f) peekAmount = targetPeek;
        return facing;
    }

    Facing facing() { return facing; }
    /** Degrees for View.setRotationY: the sign follows the side the screen content is on. */
    float angle() { return angle; }
    /** 0..1 smoothed peek amount for a nearer lean-in while observing a change. */
    float peekAmount() { return peekAmount; }
    String reason() { return reason; }
}
