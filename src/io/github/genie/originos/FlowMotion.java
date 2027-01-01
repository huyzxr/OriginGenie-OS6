package io.github.genie.originos;

import android.graphics.RectF;

/**
 * Where the window is at any moment: the springs of 1.8 as a plain function of time.
 *
 * <p>1.8 moves its springs on by the length of every frame. Here a moment goes in and a place comes out, so a
 * frame can be made for exactly the time it will be on the screen, and a skipped frame leaves no trace.
 * Times are in seconds since the movement (or its last change of direction) began.
 */
final class FlowMotion {

    // Values of WindowMotion in 1.8
    private static final float THROW = 0.00375f;
    private static final double THROW_OMEGA = 10.0;
    private static final double THROW_DAMPING = 0.85;
    private static final float NARROWING = 0.89f;

    /** A place on the way. */
    static final class Pose {
        boolean opening;
        float centerX;
        float centerY;
        float width;
        float crop;
        float openness;
        float travel;
    }

    /** One spring from 0 to 1, between two values. */
    private static final class Channel {
        final float from;
        float to;
        private final double omega;
        private final double damping;
        private final double position;
        private final double velocity;
        private final float[] easing;

        private Channel(float from, float to, SpringSpec spec, double position, double velocity) {
            this.from = from;
            this.to = to;
            this.omega = spec.getOmega();
            this.damping = spec.getDamping();
            this.easing = spec.getEasing();
            this.position = position;
            this.velocity = velocity;
        }

        static Channel leaving(float from, float to, SpringSpec spec) {
            return new Channel(from, to, spec, 0.0, to == from ? 0.0 : spec.getVelocity() / (to - from));
        }

        static Channel resuming(float from, float to, float value, SpringSpec spec) {
            return new Channel(from, to, spec, to == from ? 1.0 : (value - from) / (to - from), 0.0);
        }

        double part(double seconds) {
            double away = position - 1.0;
            double decay = omega * damping;
            if (damping > 1.0) {
                double root = omega * Math.sqrt(damping * damping - 1.0);
                double slow = root - decay;
                double fast = -root - decay;
                double share = (velocity - fast * away) / (slow - fast);
                return 1.0 + share * Math.exp(slow * seconds) + (away - share) * Math.exp(fast * seconds);
            }
            double swing = omega * Math.sqrt(1.0 - damping * damping);
            double sine = swing < 1e-6 ? seconds : Math.sin(swing * seconds) / swing;
            return 1.0 + Math.exp(-decay * seconds)
                    * (away * Math.cos(swing * seconds) + (velocity + decay * away) * sine);
        }

        float at(double seconds) {
            float part = (float) part(seconds);
            if (easing != null) part = bezier(easing, part);
            return from + (to - from) * part;
        }
    }

    private final int windowWidth;
    private final int windowHeight;
    private final RectF full;
    private final RectF icon;
    private RectF far;
    private RectF near;
    private boolean opening;
    private float tall = 1f;
    private Channel x;
    private Channel y;
    /** The width the system animates with; its progress is read from this one. */
    private Channel paced;
    private Channel width;
    private Channel crop;
    // What the system itself shows until the first own picture is there
    private final Channel plainY;

    FlowMotion(int windowWidth, int windowHeight, RectF icon, RectF start, boolean opening, LegSpec leg,
            float speed, float lift) {
        this.windowWidth = windowWidth;
        this.windowHeight = windowHeight;
        // The same object as in the WindowGeometry, so a new place of the icon reaches both
        this.icon = icon;
        this.opening = opening;
        full = new RectF(0f, 0f, windowWidth, windowHeight);
        far = new RectF(opening ? full : start);
        near = opening ? new RectF(start) : this.icon;
        RectF end = opening ? full : this.icon;
        x = Channel.leaving(start.centerX(), end.centerX(), leg.getX());
        y = Channel.leaving(start.centerY(), end.centerY(), leg.getY());
        plainY = y;
        paced = Channel.leaving(start.width(), end.width(), leg.getWidth());
        width = paced;
        crop = Channel.leaving(cropOf(start), cropOf(end), leg.getCrop());
        if (opening) return;
        float thrown = leg.getY().getVelocity();
        if (thrown != 0f) {
            y = Channel.leaving(start.centerY(), end.centerY(), new SpringSpec(speed * THROW_OMEGA, THROW_DAMPING,
                    thrown * THROW * lift * Math.abs(end.centerY() - start.centerY()), null));
        }
        SpringSpec w = leg.getWidth();
        if (w.getVelocity() != 0f) {
            width = Channel.leaving(start.width(), end.width(),
                    new SpringSpec(w.getOmega(), w.getDamping(), NARROWING * w.getVelocity(), null));
        }
    }

    boolean isOpening() {
        return opening;
    }

    RectF far() {
        return far;
    }

    RectF near() {
        return near;
    }

    Pose at(double seconds, Pose out) {
        double t = Math.max(0.0, seconds);
        out.opening = opening;
        out.centerX = x.at(t);
        out.centerY = y.at(t);
        out.width = Math.max(width.at(t), 1f);
        measure(out);
        float high = opening ? crop.at(t) : cropOf(near) + (cropOf(far) - cropOf(near)) * tall
                * Curves.INSTANCE.at(Curves.INSTANCE.getCLOSE_HEIGHT(), out.travel);
        out.crop = within(high, 1f, windowHeight);
        return out;
    }

    private void measure(Pose pose) {
        pose.openness = within((pose.width - icon.width()) / (windowWidth - icon.width()), 0f, 1f);
        float way = far.width() - near.width();
        pose.travel = way < 1f ? (opening ? 1f : 0f) : within((pose.width - near.width()) / way, 0f, 1f);
    }

    /** The plain window the system moves as long as nothing covers it. */
    void plain(double seconds, RectF out) {
        double t = Math.max(0.0, seconds);
        float w = Math.max(paced.at(t), 1f);
        float h = within(crop.at(t), 1f, windowHeight) * w / windowWidth;
        float cx = x.at(t);
        float cy = plainY.at(t);
        out.set(cx - w / 2f, cy - h / 2f, cx + w / 2f, cy + h / 2f);
    }

    /** Turns around where the window is seen (shown) while the system turns where it is itself (now). */
    void reverse(boolean opening, LegSpec leg, double shown, double now) {
        if (opening == this.opening) return;
        Pose pose = at(shown, new Pose());
        float systemWidth = paced.at(Math.max(0.0, now));
        this.opening = opening;
        RectF end = opening ? full : icon;
        RectF begin = opening ? icon : full;
        far = new RectF(full);
        near = icon;
        x = Channel.resuming(begin.centerX(), end.centerX(), pose.centerX, leg.getX());
        y = Channel.resuming(begin.centerY(), end.centerY(), pose.centerY, leg.getY());
        paced = Channel.resuming(begin.width(), end.width(), systemWidth, leg.getWidth());
        width = Channel.resuming(begin.width(), end.width(), pose.width, leg.getWidth());
        SpringSpec c = leg.getCrop();
        crop = Channel.leaving(pose.crop, cropOf(end), new SpringSpec(c.getOmega(), c.getDamping(), 0f, c.getEasing()));
        measure(pose);
        float low = cropOf(icon);
        float usual = low + (cropOf(full) - low)
                * Curves.INSTANCE.at(Curves.INSTANCE.getCLOSE_HEIGHT(), pose.travel);
        tall = opening || usual <= low ? 1f : (pose.crop - low) / (usual - low);
    }

    void retarget(RectF rect) {
        icon.set(rect);
        if (opening) return;
        x.to = rect.centerX();
        y.to = rect.centerY();
        width.to = rect.width();
        paced.to = rect.width();
        crop.to = cropOf(rect);
    }

    /** When the system's animation had this progress, looked for around the given time. */
    double timeOf(float progress, double around) {
        double low = Math.max(0.0, around - 0.05);
        double high = around + 0.15;
        if (paced.part(low) >= progress) return low;
        if (paced.part(high) < progress) return high;
        for (int i = 0; i < 16; i++) {
            double middle = (low + high) * 0.5;
            if (paced.part(middle) < progress) low = middle;
            else high = middle;
        }
        return high;
    }

    private float cropOf(RectF rect) {
        return Math.min(windowHeight, windowWidth * rect.height() / rect.width());
    }

    private static float bezier(float[] p, float x) {
        if (x <= 0f || x >= 1f) return within(x, 0f, 1f);
        float low = 0f;
        float high = 1f;
        for (int i = 0; i < 20; i++) {
            float middle = (low + high) / 2f;
            if (bezier(p[0], p[2], middle) < x) low = middle;
            else high = middle;
        }
        return bezier(p[1], p[3], high);
    }

    private static float bezier(float a, float b, float s) {
        float rest = 1f - s;
        return 3f * rest * rest * s * a + 3f * rest * s * s * b + s * s * s;
    }

    static float within(float value, float low, float high) {
        return Math.max(low, Math.min(high, value));
    }
}
