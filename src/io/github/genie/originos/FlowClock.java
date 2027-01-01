package io.github.genie.originos;

/**
 * The time within the system's animation. It runs on its own, evenly, and is only nudged towards the progress
 * the system reports now and then. 1.8 follows that progress frame by frame, and its unevenness with it.
 */
final class FlowClock {

    /** The system rounds its progress to its own frames, so an error this small means nothing. */
    private static final double IGNORED = 0.002;
    private static final double CATCH_UP = 0.4;

    private double elapsed;
    private double rate;
    private long tick;
    private boolean fresh = true;
    private boolean moved;
    private float last = Float.NaN;
    // How far the pictures are behind, and since when they catch up
    private double behind;
    private long behindSince;

    void start(long now) {
        tick = now;
    }

    void tick(long now) {
        elapsed += Math.max(0L, now - tick) * 1e-9 * (1.0 + rate);
        tick = Math.max(tick, now);
    }

    /** Time within the animation at a moment close to the last tick. */
    double at(long moment) {
        return elapsed + (moment - tick) * 1e-9;
    }

    /** True once the system's animation runs. */
    boolean moved() {
        return moved;
    }

    /** What the system reported, and when it was asked. Shows the jump this caused, usually 0. */
    double report(FlowMotion motion, float progress, long asked) {
        if (!(progress >= 0f && progress <= 1f)) return 0.0;
        if (!Float.isNaN(last) && progress != last) moved = true;
        last = progress;
        if (progress <= 0.002f || progress >= 0.985f) {
            rate *= 0.8;
            return 0.0;
        }
        double here = Math.max(0.0, at(asked));
        double error = motion.timeOf(progress, here) - here;
        if (fresh) {
            fresh = false;
            elapsed += error;
            return error;
        }
        double size = Math.abs(error);
        double wanted = size < IGNORED ? 0.0 : Math.copySign(Math.min((size - IGNORED) * 6.0, 0.3), error);
        rate += (wanted - rate) * 0.25;
        return 0.0;
    }

    /** The direction changed: the system starts to count anew. */
    void restart() {
        elapsed = 0.0;
        rate = 0.0;
        fresh = true;
        last = Float.NaN;
    }

    /** Lets the pictures go on from here instead of jumping to where the system is, and catch up smoothly. */
    void holdBack(double seconds, long moment) {
        behind = seconds;
        behindSince = moment;
    }

    double heldBack(long moment) {
        if (behind == 0.0) return 0.0;
        float part = (float) ((moment - behindSince) * 1e-9 / CATCH_UP);
        if (part >= 1f) behind = 0.0;
        return behind * (1f - Curves.INSTANCE.ease(part));
    }

    /** The time to draw for a picture that is on the screen at the given moment. */
    double shown(long moment) {
        return at(moment) - heldBack(moment);
    }
}
