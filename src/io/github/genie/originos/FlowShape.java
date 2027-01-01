package io.github.genie.originos;

import android.graphics.RectF;

import java.util.Arrays;

/**
 * The bent sheet the window is drawn on, with the curves of 1.8: two sides that are cubic curves from the top
 * to the bottom row, a squeeze of the picture towards the icon, and a corner radius.
 */
final class FlowShape {

    /** Number of values that describe a shape. */
    static final int SIZE = 12;

    private static final int TOP = 0;
    private static final int BOTTOM = 1;
    private static final int SQUEEZE = 2;
    private static final int RADIUS = 3;
    static final int LEFT = 4;
    static final int RIGHT = 8;

    final float[] values = new float[SIZE];
    boolean hanging;

    private final float[] rows = new float[4];
    private float[] remains;
    private boolean measured;
    private double age;
    private double fading;

    float top() {
        return values[TOP];
    }

    float bottom() {
        return values[BOTTOM];
    }

    float squeeze() {
        return values[SQUEEZE];
    }

    float radius() {
        return values[RADIUS];
    }

    float x(int side, float row) {
        return values[side] + row * (values[side + 1] + row * (values[side + 2] + row * values[side + 3]));
    }

    float width(float row) {
        return x(RIGHT, row) - x(LEFT, row);
    }

    /** The next shapes start out from this one and lose the difference within the given time. */
    void continueFrom(float[] shape, double seconds) {
        remains = Arrays.copyOf(shape, SIZE);
        measured = false;
        age = 0.0;
        fading = seconds;
    }

    void bend(FlowMotion motion, FlowMotion.Pose pose, WindowGeometry geometry, Style style, float corners,
            float iconRadius, float fullRadius, double seconds) {
        Curves curves = Curves.INSTANCE;
        boolean opening = pose.opening;
        float weight = style.getBend();
        float travel = pose.travel;
        RectF far = motion.far();
        RectF near = motion.near();
        float scale = pose.width / geometry.getWidth();
        hanging = geometry.getIcon().centerY() < geometry.getHeight() * 0.5f;

        float above = near.top - far.top;
        float below = far.bottom - near.bottom;
        float lead = curves.at(opening ? curves.getOPEN_LEAD() : curves.getCLOSE_LEAD(), travel)
                * weight * style.getStretch();
        float lag = Math.min(curves.at(opening ? curves.getOPEN_LAG() : curves.getCLOSE_LAG(), travel)
                * weight * style.getStretch(), travel);
        float half = pose.crop * scale / 2f;
        values[TOP] = pose.centerY - half + (hanging ? above * lag : -above * lead);
        values[BOTTOM] = pose.centerY + half + (hanging ? below * lead : -below * lag);

        float[][] set = opening ? curves.getOPEN_ROWS() : curves.getCLOSE_ROWS();
        for (int i = 0; i < 4; i++) {
            rows[hanging ? 3 - i : i] = Math.max(curves.at(set[i], travel) * weight, -travel - 0.05f);
        }
        float left = pose.centerX - pose.width / 2f;
        side(LEFT, left, far.left - near.left);
        side(RIGHT, left + pose.width, far.right - near.right);
        values[SQUEEZE] = curves.at(opening ? curves.getOPEN_SQUEEZE() : curves.getCLOSE_SQUEEZE(), travel) * weight;

        float corner = curves.at(opening ? curves.getOPEN_CORNER() : curves.getCLOSE_CORNER(), travel)
                * geometry.getWidth() * corners;
        corner += (fullRadius * scale - corner) * curves.ease((travel - 0.88f) / 0.12f);
        values[RADIUS] = corner + (iconRadius * scale - corner) * (1f - curves.ease(pose.openness / 0.12f));

        if (remains != null) {
            if (!measured) {
                for (int i = 0; i < SIZE; i++) remains[i] -= values[i];
                measured = true;
            } else {
                age += seconds;
            }
            float part = 1f - curves.ease((float) (age / fading));
            if (part <= 0f) remains = null;
            else add(remains, part);
        }
        values[BOTTOM] = Math.max(values[BOTTOM], values[TOP] + geometry.getIcon().height() * 0.5f);
    }

    /** A plain window, and what is left of the shape it had before. */
    void flat(RectF rect, float radius, float[] before, float part) {
        Arrays.fill(values, 0f);
        values[TOP] = rect.top;
        values[BOTTOM] = rect.bottom;
        values[RADIUS] = radius;
        values[LEFT] = rect.left;
        values[RIGHT] = rect.right;
        if (before == null || part <= 0f) return;
        for (int i = 0; i < SIZE; i++) values[i] += (before[i] - values[i]) * part;
    }

    private void add(float[] difference, float part) {
        for (int i = 0; i < SIZE; i++) values[i] += difference[i] * part;
    }

    /** The cubic through four values at a row of 0, 1/3, 2/3 and 1. */
    private void side(int at, float base, float reach) {
        float a = rows[0];
        float b = rows[1];
        float c = rows[2];
        float d = rows[3];
        values[at] = base + reach * a;
        values[at + 1] = reach * (-5.5f * a + 9f * b - 4.5f * c + d);
        values[at + 2] = reach * (9f * a - 22.5f * b + 18f * c - 4.5f * d);
        values[at + 3] = reach * (-4.5f * a + 13.5f * b - 13.5f * c + 4.5f * d);
    }
}
