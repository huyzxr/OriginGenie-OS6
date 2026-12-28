package io.github.genie.originos;

import android.graphics.Bitmap;
import android.hardware.DataSpace;
import android.hardware.HardwareBuffer;
import android.hardware.SyncFence;
import android.view.Choreographer;
import android.view.SurfaceControl;

import java.lang.ref.WeakReference;
import java.time.Duration;
import java.util.function.Consumer;

/**
 * Zero-visual-loss performance and anti-lag helpers for OriginGenie (v1.8.7).
 *
 * Key optimizations (tuned for both China & Global OriginOS 5/6/7 across Adreno & Mali GPUs):
 *  1. Lean 2-tier scanline-adaptive AGSL warp shader (only 5 texture ops compiled into the GPU
 *     binary vs 13 previously, preventing Mali/Immortalis register spilling and slow PSO compiles).
 *     Thresholds are calibrated for CAPTURE_SCALE = 0.75f so ~80% of rendered pixels execute 1 tap
 *     while the compressed Genie body/neck uses 2x2 bilinear (16-texel footprint).
 *  2. Safe SyncFence completion on the dedicated presenter thread before SurfaceControl presentation,
 *     passing a null acquireFence to setBuffer() so SurfaceFlinger never stalls the launcher's
 *     default applyToken transaction queue and FramePool's drawing count accurately tracks real GPU
 *     backpressure (max 2 frames in flight).
 *  3. Leak-free LayerCapture content probing with early exit on both opaque and transparent frames.
 *  4. Monotonic slew-limited refresh-rate lookahead (60/90/120/144 Hz & LTPO) so mid-animation
 *     FrameTimeline or refresh-rate switches never step animation time backwards.
 *  5. Cold-start-aware SurfaceFlinger recapture cadence: avoids hammering ScreenCapture.captureLayers()
 *     + 8 MB GPU->CPU readbacks on every VSync while an app is cold-starting (!seen).
 *  6. Deterministic SurfaceControl.Transaction.close() after apply() across GenieSession.
 */
public final class GeniePerf {

    public static final double DEFAULT_AHEAD_SEC = 0.018d;
    private static final double MIN_AHEAD_SEC = 0.012d;
    private static final double MAX_AHEAD_SEC = 0.032d;
    private static final double MAX_SLEW_SEC = 0.0005d;

    public static final String SHADER =
            "\n            uniform shader page;\n"
            + "            uniform float2 size;\n"
            + "            uniform float2 span;\n"
            + "            uniform float4 left;\n"
            + "            uniform float4 right;\n"
            + "            uniform float squeeze;\n"
            + "            uniform float hanging;\n"
            + "            float edge(float4 e, float q) { return e.x + q * (e.y + q * (e.z + q * e.w)); }\n"
            + "            half4 row2(float px, float py, float invSpan, float b, float bb, float s4) {\n"
            + "                float q = clamp((py - span.x) * invSpan, 0.0, 1.0);\n"
            + "                float l = edge(left, q);\n"
            + "                float invW = 1.0 / max(edge(right, q) - l, 1.0);\n"
            + "                float t = mix(q, 1.0 - q, hanging);\n"
            + "                float v = 2.0 * t / max(b + sqrt(max(bb - s4 * t, 0.0)), 0.0001);\n"
            + "                float vy = mix(v, 1.0 - v, hanging) * size.y;\n"
            + "                float u1 = clamp((px - 0.25 - l) * invW, 0.0, 1.0) * size.x;\n"
            + "                float u2 = clamp((px + 0.25 - l) * invW, 0.0, 1.0) * size.x;\n"
            + "                return page.eval(float2(u1, vy)) + page.eval(float2(u2, vy));\n"
            + "            }\n"
            + "            half4 main(float2 p) {\n"
            + "                float invSpan = 1.0 / max(span.y - span.x, 1.0);\n"
            + "                float b = 1.0 + squeeze;\n"
            + "                float bb = b * b;\n"
            + "                float s4 = 4.0 * squeeze;\n"
            + "                float q0 = clamp((p.y - span.x) * invSpan, 0.0, 1.0);\n"
            + "                float l0 = edge(left, q0);\n"
            + "                float w0 = max(edge(right, q0) - l0, 1.0);\n"
            + "                float t0 = mix(q0, 1.0 - q0, hanging);\n"
            + "                float d0 = sqrt(max(bb - s4 * t0, 0.0));\n"
            + "                float rate = max(size.x / w0, (size.y * invSpan) / max(d0, 0.25));\n"
            + "                if (rate < 1.85) {\n"
            + "                    float u0 = clamp((p.x - l0) / w0, 0.0, 1.0) * size.x;\n"
            + "                    float v0 = 2.0 * t0 / max(b + d0, 0.0001);\n"
            + "                    return page.eval(float2(u0, mix(v0, 1.0 - v0, hanging) * size.y));\n"
            + "                }\n"
            + "                return (row2(p.x, p.y - 0.25, invSpan, b, bb, s4) + row2(p.x, p.y + 0.25, invSpan, b, bb, s4)) * 0.25;\n"
            + "            }\n"
            + "        ";

    private static final class LookaheadState {
        WeakReference<Object> session;
        double ahead = DEFAULT_AHEAD_SEC;
    }

    private static final ThreadLocal<LookaheadState> LOOKAHEAD = new ThreadLocal<LookaheadState>() {
        @Override
        protected LookaheadState initialValue() {
            return new LookaheadState();
        }
    };

    private GeniePerf() {}

    /**
     * Waits on the dedicated presenter thread for the GPU render SyncFence to signal so that:
     *  - SurfaceFlinger receives an already-ready buffer (no default applyToken queue stall).
     *  - Cold-start shader compilation stalls fall back cleanly instead of hiding the real window.
     *  - FramePool's drawing flag reflects real GPU completion for 2-frame in-flight backpressure.
     */
    public static boolean awaitFence(SyncFence fence, Duration patience) {
        if (fence == null) return true;
        try {
            if (!fence.isValid()) return true;
            return patience != null ? fence.await(patience) : fence.awaitForever();
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * Presents a completed HardwareBuffer to SurfaceFlinger with a null acquire fence so the
     * compositor latches immediately without stalling the launcher's default transaction queue.
     */
    public static boolean presentBuffer(
            SurfaceControl.Transaction tx,
            SurfaceControl target,
            HardwareBuffer buffer,
            Consumer<SyncFence> releaseCallback) {
        tx.setDataSpace(target, DataSpace.DATASPACE_SRGB)
                .setBuffer(target, buffer, null, releaseCallback)
                .apply();
        return true;
    }

    /** Closes a SyncFence safely without throwing. */
    public static void closeQuietly(SyncFence fence) {
        if (fence == null) return;
        try {
            fence.close();
        } catch (Throwable ignored) {
        }
    }

    /** Applies a one-shot SurfaceControl.Transaction and deterministically releases its native handle. */
    public static void applyAndClose(SurfaceControl.Transaction tx) {
        if (tx == null) return;
        try {
            tx.apply();
        } finally {
            try {
                tx.close();
            } catch (Throwable ignored) {
            }
        }
    }

    /**
     * Checks whether a captured HardwareBuffer-backed Bitmap has opaque app content without
     * leaking temporary software copies. Samples the same 9x16 grid (>72 opaque pixels) as
     * upstream, exits early as soon as either outcome is certain, and recycles any temporary copy.
     */
    public static boolean hasContent(Bitmap bitmap) {
        if (bitmap == null || bitmap.isRecycled()) return false;
        Bitmap readable = null;
        try {
            readable = (bitmap.getConfig() == Bitmap.Config.ARGB_8888)
                    ? bitmap
                    : bitmap.copy(Bitmap.Config.ARGB_8888, false);
            if (readable == null) return false;
            int w = readable.getWidth();
            int h = readable.getHeight();
            if (w <= 0 || h <= 0) return false;
            int opaque = 0;
            int transparent = 0;
            for (int row = 0; row < 16; row++) {
                int y = Math.min(h - 1, (row * h + (h >> 1)) / 16);
                for (int col = 0; col < 9; col++) {
                    int x = Math.min(w - 1, (col * w + (w >> 1)) / 9);
                    if ((readable.getPixel(x, y) >>> 24) > 200) {
                        opaque++;
                        if (opaque > 72) {
                            return true;
                        }
                    } else {
                        transparent++;
                        if (transparent >= 72) {
                            return false;
                        }
                    }
                }
            }
            return false;
        } catch (Throwable ignored) {
            return false;
        } finally {
            if (readable != bitmap) {
                recycleQuietly(readable);
            }
        }
    }

    public static void recycleQuietly(Bitmap bitmap) {
        if (bitmap != null && !bitmap.isRecycled()) {
            try {
                bitmap.recycle();
            } catch (Throwable ignored) {
            }
        }
    }

    /**
     * Decides whether GenieSession should issue an async SurfaceFlinger layer recapture on this tick.
     * - When content is already visible (seen == true):
     *   - Always recaptures immediately if recapture == true (leash adopted mid-animation).
     *   - Never recaptures while closing an app.
     *   - Stops near handoff (openness > 0.80) and refreshes every 12 ticks (~100ms at 120Hz)
     *     otherwise to catch splash -> UI transitions without saturating SurfaceFlinger.
     * - Before the first opaque frame (!seen):
     *   - Captures immediately on tick <= 1 for warm apps, then throttles retries to every 4 ticks
     *     even when captured(null) set recapture=true, cutting cold-start captureLayers + 8 MB
     *     GPU->CPU readback stalls by 75%.
     */
    public static boolean shouldRecapture(
            boolean recapture, boolean opening, boolean seen, int ticks, float openness) {
        if (seen) {
            if (recapture) return true;
            if (!opening) return false;
            if (openness > 0.80f) return false;
            return ticks > 0 && (ticks % 12) == 0;
        }
        if (!opening) {
            return recapture && (ticks <= 1 || (ticks % 4) == 0);
        }
        if (ticks <= 1) {
            return true;
        }
        return (ticks % 4) == 0;
    }

    /**
     * Monotonic, slew-limited presentation lookahead per animation session.
     * Initializes immediately to the display's true 60/90/120/144 Hz FrameTimeline lead time on
     * tick 1, then limits per-tick drift to +/-0.5 ms so LTPO refresh switches never jerk the
     * animation backwards in time.
     */
    public static double lookaheadSeconds(Object session, Choreographer.FrameData data) {
        double raw = lookaheadSeconds(data);
        return smoothLookahead(session, raw);
    }

    static double smoothLookahead(Object session, double raw) {
        if (session == null) return raw;
        LookaheadState st = LOOKAHEAD.get();
        Object prev = (st.session != null) ? st.session.get() : null;
        if (prev != session) {
            st.session = new WeakReference<>(session);
            st.ahead = raw;
            return raw;
        }
        double diff = raw - st.ahead;
        if (diff > MAX_SLEW_SEC) {
            st.ahead += MAX_SLEW_SEC;
        } else if (diff < -MAX_SLEW_SEC) {
            st.ahead -= MAX_SLEW_SEC;
        } else {
            st.ahead = raw;
        }
        return st.ahead;
    }

    /**
     * Computes the raw presentation lookahead (in seconds) for the active display refresh rate
     * (60/90/120/144 Hz or LTPO) from Choreographer's FrameTimeline timestamps.
     */
    public static double lookaheadSeconds(Choreographer.FrameData data) {
        if (data == null) return DEFAULT_AHEAD_SEC;
        try {
            long frameTime = data.getFrameTimeNanos();
            Choreographer.FrameTimeline preferred = data.getPreferredFrameTimeline();
            if (preferred == null) return DEFAULT_AHEAD_SEC;
            long preferredPresent = preferred.getExpectedPresentationTimeNanos();
            long targetPresent = preferredPresent;
            Choreographer.FrameTimeline[] timelines = data.getFrameTimelines();
            if (timelines != null) {
                for (Choreographer.FrameTimeline tl : timelines) {
                    if (tl != null && tl.getExpectedPresentationTimeNanos() > preferredPresent) {
                        targetPresent = tl.getExpectedPresentationTimeNanos();
                        break;
                    }
                }
            }
            return computeLookaheadSeconds(frameTime, targetPresent);
        } catch (Throwable ignored) {
            return DEFAULT_AHEAD_SEC;
        }
    }

    static double computeLookaheadSeconds(long frameTimeNanos, long expectedPresentNanos) {
        long delta = expectedPresentNanos - frameTimeNanos;
        if (delta <= 0L) return DEFAULT_AHEAD_SEC;
        double sec = delta * 1.0e-9d;
        if (Double.isNaN(sec) || Double.isInfinite(sec)) return DEFAULT_AHEAD_SEC;
        if (sec < MIN_AHEAD_SEC) return MIN_AHEAD_SEC;
        if (sec > MAX_AHEAD_SEC) return MAX_AHEAD_SEC;
        return sec;
    }
}
