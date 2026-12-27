package io.github.genie.originos;

import android.graphics.Bitmap;
import android.hardware.DataSpace;
import android.hardware.HardwareBuffer;
import android.hardware.SyncFence;
import android.view.Choreographer;
import android.view.SurfaceControl;

import java.time.Duration;
import java.util.function.Consumer;

/**
 * Zero-visual-loss performance and stability helpers for OriginGenie (v1.8.2).
 *
 * Optimizations:
 *  1. Factorized, scanline-adaptive AGSL warp shader: hoists frame constants, shares cubic/sqrt
 *     work across horizontal sample pairs, and adapts supersampling density (1x -> 2x2 -> 2x4)
 *     purely from scanline-uniform compression ratio so full-screen frames run up to 8x faster
 *     on the GPU while the compressed Genie neck keeps full 8-tap anti-aliasing.
 *  2. Non-blocking GPU->SurfaceFlinger SyncFence handoff: passes the valid acquire fence directly
 *     to SurfaceControl.Transaction.setBuffer() instead of blocking the presenter CPU thread on
 *     SyncFence.await(), while still awaiting on cancelled/unpresented frames before slot reuse.
 *  3. Leak-free LayerCapture content probing: samples a 9x16 grid directly on a single temporary
 *     ARGB_8888 copy and recycles it in finally (eliminating ~8 MB/probe GC spikes).
 *  4. Refresh-rate-adaptive lookahead (60/90/120/144 Hz & LTPO) derived from real FrameTimeline
 *     presentation timestamps instead of a hardcoded 18 ms constant.
 *  5. Smarter SurfaceFlinger recapture cadence (faster initial pickup before first frame, fewer
 *     IPC stalls after content is visible, stops before handoff).
 *  6. Deterministic SurfaceControl.Transaction.close() after apply() across GenieSession.
 */
public final class GeniePerf {

    public static final double DEFAULT_AHEAD_SEC = 0.018d;
    private static final double MIN_AHEAD_SEC = 0.010d;
    private static final double MAX_AHEAD_SEC = 0.032d;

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
            + "                if (rate < 1.35) {\n"
            + "                    float u0 = clamp((p.x - l0) / w0, 0.0, 1.0) * size.x;\n"
            + "                    float v0 = 2.0 * t0 / max(b + d0, 0.0001);\n"
            + "                    return page.eval(float2(u0, mix(v0, 1.0 - v0, hanging) * size.y));\n"
            + "                }\n"
            + "                if (rate < 2.6) {\n"
            + "                    return (row2(p.x, p.y - 0.25, invSpan, b, bb, s4) + row2(p.x, p.y + 0.25, invSpan, b, bb, s4)) * 0.25;\n"
            + "                }\n"
            + "                half4 sum = half4(0.0);\n"
            + "                for (int i = 0; i < 4; i++) {\n"
            + "                    sum += row2(p.x, p.y - 0.375 + 0.25 * float(i), invSpan, b, bb, s4);\n"
            + "                }\n"
            + "                return sum * 0.125;\n"
            + "            }\n"
            + "        ";

    private GeniePerf() {}

    /**
     * Presents a rendered HardwareBuffer to SurfaceFlinger using its acquire SyncFence directly
     * so the presenter CPU thread never stalls waiting for GPU rasterization to complete.
     */
    public static boolean presentBuffer(
            SurfaceControl.Transaction tx,
            SurfaceControl target,
            HardwareBuffer buffer,
            SyncFence acquireFence,
            Consumer<SyncFence> releaseCallback) {
        SyncFence fence = (acquireFence != null && acquireFence.isValid()) ? acquireFence : null;
        tx.setDataSpace(target, DataSpace.DATASPACE_SRGB)
                .setBuffer(target, buffer, fence, releaseCallback)
                .apply();
        return true;
    }

    /**
     * Closes the render acquire fence. If the frame was NOT handed to SurfaceFlinger (e.g. session
     * closed or cancelled before present), awaits GPU completion first so the HardwareBuffer slot
     * cannot be overwritten or destroyed while still in flight on the GPU.
     */
    public static void finishFence(SyncFence fence, boolean presented, Duration patience) {
        if (fence == null) return;
        try {
            if (!presented && fence.isValid() && patience != null) {
                fence.await(patience);
            }
        } catch (Throwable ignored) {
        } finally {
            try {
                fence.close();
            } catch (Throwable ignored) {
            }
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
     * upstream and immediately recycles the temporary ARGB_8888 copy.
     */
    public static boolean hasContent(Bitmap bitmap) {
        if (bitmap == null || bitmap.isRecycled()) return false;
        Bitmap copy = null;
        try {
            copy = bitmap.copy(Bitmap.Config.ARGB_8888, false);
            if (copy == null) return false;
            int w = copy.getWidth();
            int h = copy.getHeight();
            if (w <= 0 || h <= 0) return false;
            int opaque = 0;
            for (int row = 0; row < 16; row++) {
                int y = Math.min(h - 1, (row * h + (h >> 1)) / 16);
                for (int col = 0; col < 9; col++) {
                    int x = Math.min(w - 1, (col * w + (w >> 1)) / 9);
                    if ((copy.getPixel(x, y) >>> 24) > 200) {
                        opaque++;
                        if (opaque > 72) {
                            return true;
                        }
                    }
                }
            }
            return false;
        } catch (Throwable ignored) {
            return false;
        } finally {
            recycleQuietly(copy);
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
     * - Always recaptures when explicitly flagged (recapture == true).
     * - Never recaptures while closing an app (content is already stable).
     * - Before the first opaque app frame (!seen): probes every 3 ticks for fast first-frame pickup.
     * - After content is visible (seen): stops near handoff (openness > 0.85) and refreshes every
     *   10 ticks otherwise to pick up splash->UI transitions without constant IPC stalls.
     */
    public static boolean shouldRecapture(
            boolean recapture, boolean opening, boolean seen, int ticks, float openness) {
        if (recapture) return true;
        if (!opening) return false;
        if (!seen) {
            return (ticks % 3) == 0;
        }
        if (openness > 0.85f) {
            return false;
        }
        return (ticks % 10) == 0;
    }

    /**
     * Computes the steady-state presentation lookahead (in seconds) for the active display refresh
     * rate (60/90/120/144 Hz or LTPO) from Choreographer's actual FrameTimeline timestamps.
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
