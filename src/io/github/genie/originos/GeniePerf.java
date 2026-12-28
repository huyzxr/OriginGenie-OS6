package io.github.genie.originos;

import android.animation.ValueAnimator;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.HardwareBufferRenderer;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PorterDuff;
import android.graphics.RecordingCanvas;
import android.graphics.Rect;
import android.graphics.RenderNode;
import android.graphics.RuntimeShader;
import android.graphics.Shader;
import android.hardware.DataSpace;
import android.hardware.HardwareBuffer;
import android.hardware.SyncFence;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.PerformanceHintManager;
import android.os.Process;
import android.os.SystemClock;
import android.view.Choreographer;
import android.view.SurfaceControl;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * Dual-mode Ultra Smooth performance engine for OriginGenie (v2.2.0):
 * supports live A/B switching between the authentic original OriginGenie 1.8 engine
 * ("Unoptimized") and Ultra Smooth Engine v2.2.0 ("Optimized", default) with zero launcher restart.
 *
 * Optimized mode includes ALL v1.9 + v2.0 + v2.1 + v2.2 multi-app rapid-switching fixes (zero visual change):
 *  1. Non-blocking Async SurfaceFlinger getProgress() Poller (genie-sync thread): eliminates
 *     33-91 ms synchronous ISurfaceComposer Binder stalls on genie's 120 Hz onVsync() while
 *     cold-starting multiple apps back-to-back; WindowMotion advances smoothly on local springs
 *     during SF stalls and softly resyncs with <4 ms phase jitter when IPC completes.
 *  2. Priority Parity with Vivo Launcher & Zero Dead-Session Capture Backlog: runs genie &
 *     genie-present at nice=-10 (matching Vivo Launcher/RenderThread) and genie-capture/sync at
 *     nice=-4 (beating cold-starting apps at nice=0), skips LayerCapture.take() on dead sessions,
 *     skips redundant closing-handover captures when previous session is verified opaque, and
 *     throttles cold-start retries to cut RenderThread 16x16 readback contention.
 *  3. Zero Native Heap Bloat & GC Storms: closes every HardwareBuffer field on
 *     ScreenshotHardwareBuffer, immediately recycles discarded captures arriving after session
 *     end, and uses lean 4-item VRAM deferral caps + 200 ms age-based recycling during continuous
 *     multi-app switching bursts.
 *  4. Single-Pass Analytic AA AGSL Shader (2-triangle drawRect instead of concave 98-vertex
 *     drawPath + offscreen Alpha8 mask FBO switch; composites FlyingIcon in the same pass and
 *     skips page sampling when fully occluded by opaque icon).
 *  5. Zero HWUI CanvasContext churn: 6-slot warm spare pool, deferred Slot.close() while
 *     animating, immediate free-slot reclamation, tidy() suppression while animating, 3-frame
 *     triple-buffer GPU cap, 5 s Config cache, 16-entry FlyingIcon cache, invisible Choreographer
 *     pause, true HWUI RenderThread ADPF, and crisp StatusBar handoff.
 */
public final class GeniePerf {

    public static final String PREF_KEY_OPTIMIZED = "engine_optimized";

    public static final double DEFAULT_AHEAD_SEC = 0.018d;
    private static final double MIN_AHEAD_SEC = 0.012d;
    private static final double MAX_AHEAD_SEC = 0.032d;
    private static final double MAX_SLEW_SEC = 0.0005d;

    private static final long PREFS_DEBOUNCE_MS = 250L;
    private static final long CONFIG_CACHE_TTL_MS = 5_000L;
    private static final long ADPF_IDLE_CLOSE_MS = 250L;
    private static final int MAX_DEFERRED_SLOT_CLOSES = 4;
    private static final int MAX_DEFERRED_BITMAP_RECYCLES = 4;
    private static final long BITMAP_RECYCLE_GRACE_MS = 200L;
    private static final int MAX_PROGRESS_SLOTS = 8;
    private static final long PROGRESS_FAST_IPC_NS = 2_000_000L;
    private static final int MAX_ICON_CACHE = 16;
    private static final long DEFAULT_FRAME_PERIOD_NS = 8_333_333L; // 120 Hz
    private static final long MIN_FRAME_PERIOD_NS = 6_000_000L;     // ~166 Hz
    private static final long MAX_FRAME_PERIOD_NS = 17_000_000L;    // ~59 Hz
    private static final long MIN_WORK_REPORT_NS = 500_000L;
    private static final long MAX_WORK_REPORT_NS = 100_000_000L;

    /** Verbatim upstream OriginGenie 1.8 AGSL shader (4-iteration 8-tap loop = 13 fetches). */
    public static final String ORIGINAL_SHADER =
            "\n            uniform shader page;\n"
            + "            uniform float2 size;\n"
            + "            uniform float2 span;\n"
            + "            uniform float4 left;\n"
            + "            uniform float4 right;\n"
            + "            uniform float squeeze;\n"
            + "            uniform float hanging;\n"
            + "            float edge(float4 e, float q) { return e.x + q * (e.y + q * (e.z + q * e.w)); }\n"
            + "            half4 at(float2 p) {\n"
            + "                float q = clamp((p.y - span.x) / (span.y - span.x), 0.0, 1.0);\n"
            + "                float l = edge(left, q);\n"
            + "                float u = clamp((p.x - l) / max(edge(right, q) - l, 1.0), 0.0, 1.0);\n"
            + "                float t = mix(q, 1.0 - q, hanging);\n"
            + "                float b = 1.0 + squeeze;\n"
            + "                float v = 2.0 * t / (b + sqrt(max(b * b - 4.0 * squeeze * t, 0.0)));\n"
            + "                return page.eval(float2(u, mix(v, 1.0 - v, hanging)) * size);\n"
            + "            }\n"
            + "            half4 main(float2 p) {\n"
            + "                half4 sum = half4(0.0);\n"
            + "                for (int i = 0; i < 4; i++) {\n"
            + "                    float y = p.y - 0.375 + 0.25 * float(i);\n"
            + "                    sum += at(float2(p.x - 0.25, y)) + at(float2(p.x + 0.25, y));\n"
            + "                }\n"
            + "                return sum * 0.125;\n"
            + "            }\n"
            + "        ";

    /** Lean 2-tier scanline-adaptive AGSL shader (used by Preview/Sheet with original uniforms). */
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

    /**
     * Single-Pass Analytic AA Genie shader (v2.0.0):
     * Drawn as a 2-triangle drawRect bounding quad with exact analytic rounded-cubic SDF coverage
     * and early pixel discard — completely eliminates concave 98-vertex Path tessellation and
     * offscreen Alpha8 mask FBO render-target switches on Adreno/Mali GPUs.
     *
     * Uniform packing:
     *  - geom: (top, bottom, invSpan, hanging)
     *  - rad:  (topR, botR, top + topR, bottom - botR)
     *  - sq:   (b, b*b, 4*squeeze, size.y * invSpan)
     */
    public static final String SHADER_ANALYTIC =
            "\n            uniform shader page;\n"
            + "            uniform float2 size;\n"
            + "            uniform float4 geom;\n"
            + "            uniform float4 rad;\n"
            + "            uniform float4 sq;\n"
            + "            uniform float4 left;\n"
            + "            uniform float4 right;\n"
            + "            float edge(float4 e, float q) { return e.x + q * (e.y + q * (e.z + q * e.w)); }\n"
            + "            half4 row2(float px, float py) {\n"
            + "                float q = clamp((py - geom.x) * geom.z, 0.0, 1.0);\n"
            + "                float l = edge(left, q);\n"
            + "                float invW = 1.0 / max(edge(right, q) - l, 1.0);\n"
            + "                float t = mix(q, 1.0 - q, geom.w);\n"
            + "                float v = 2.0 * t / max(sq.x + sqrt(max(sq.y - sq.z * t, 0.0)), 0.0001);\n"
            + "                float vy = mix(v, 1.0 - v, geom.w) * size.y;\n"
            + "                float u1 = clamp((px - 0.25 - l) * invW, 0.0, 1.0) * size.x;\n"
            + "                float u2 = clamp((px + 0.25 - l) * invW, 0.0, 1.0) * size.x;\n"
            + "                return page.eval(float2(u1, vy)) + page.eval(float2(u2, vy));\n"
            + "            }\n"
            + "            half4 main(float2 p) {\n"
            + "                float q0 = clamp((p.y - geom.x) * geom.z, 0.0, 1.0);\n"
            + "                float l0 = edge(left, q0);\n"
            + "                float r0 = edge(right, q0);\n"
            + "                float sd;\n"
            + "                if (p.y < rad.z) {\n"
            + "                    float dy = rad.z - p.y;\n"
            + "                    float dx = max((l0 + rad.x) - p.x, p.x - (r0 - rad.x));\n"
            + "                    sd = rad.x - length(float2(max(dx, 0.0), dy));\n"
            + "                } else if (p.y > rad.w) {\n"
            + "                    float dy = p.y - rad.w;\n"
            + "                    float dx = max((l0 + rad.y) - p.x, p.x - (r0 - rad.y));\n"
            + "                    sd = rad.y - length(float2(max(dx, 0.0), dy));\n"
            + "                } else {\n"
            + "                    float dlDy = (left.y + q0 * (2.0 * left.z + 3.0 * q0 * left.w)) * geom.z;\n"
            + "                    float drDy = (right.y + q0 * (2.0 * right.z + 3.0 * q0 * right.w)) * geom.z;\n"
            + "                    sd = min((p.x - l0) * inversesqrt(1.0 + dlDy * dlDy),\n"
            + "                             (r0 - p.x) * inversesqrt(1.0 + drDy * drDy));\n"
            + "                    sd = min(sd, min(p.y - geom.x, geom.y - p.y));\n"
            + "                }\n"
            + "                float cov = clamp(sd + 0.5, 0.0, 1.0);\n"
            + "                if (cov <= 0.0) return half4(0.0);\n"
            + "                float w0 = max(r0 - l0, 1.0);\n"
            + "                float t0 = mix(q0, 1.0 - q0, geom.w);\n"
            + "                float d0 = sqrt(max(sq.y - sq.z * t0, 0.0));\n"
            + "                float rate = max(size.x / w0, sq.w / max(d0, 0.25));\n"
            + "                half4 col;\n"
            + "                if (rate < 1.85) {\n"
            + "                    float u0 = clamp((p.x - l0) / w0, 0.0, 1.0) * size.x;\n"
            + "                    float v0 = 2.0 * t0 / max(sq.x + d0, 0.0001);\n"
            + "                    col = page.eval(float2(u0, mix(v0, 1.0 - v0, geom.w) * size.y));\n"
            + "                } else {\n"
            + "                    col = (row2(p.x, p.y - 0.25) + row2(p.x, p.y + 0.25)) * 0.25;\n"
            + "                }\n"
            + "                return col * half(cov);\n"
            + "            }\n"
            + "        ";

    /**
     * Single-Pass Analytic AA Genie + FlyingIcon composite shader (v2.0.0):
     * Replaces 3 separate concave drawPath passes (page + icon fill + icon bitmap) with ONE
     * single 2-triangle drawRect pass, skips page.eval() entirely when occluded by an opaque icon
     * background, and eliminates multi-pass edge halo fringing.
     */
    public static final String SHADER_ANALYTIC_ICON =
            "\n            uniform shader page;\n"
            + "            uniform shader icon;\n"
            + "            uniform float2 size;\n"
            + "            uniform float4 geom;\n"
            + "            uniform float4 rad;\n"
            + "            uniform float4 sq;\n"
            + "            uniform float4 left;\n"
            + "            uniform float4 right;\n"
            + "            uniform float4 iconBg;\n"
            + "            uniform float2 iconFlags;\n"
            + "            float edge(float4 e, float q) { return e.x + q * (e.y + q * (e.z + q * e.w)); }\n"
            + "            half4 row2(float px, float py) {\n"
            + "                float q = clamp((py - geom.x) * geom.z, 0.0, 1.0);\n"
            + "                float l = edge(left, q);\n"
            + "                float invW = 1.0 / max(edge(right, q) - l, 1.0);\n"
            + "                float t = mix(q, 1.0 - q, geom.w);\n"
            + "                float v = 2.0 * t / max(sq.x + sqrt(max(sq.y - sq.z * t, 0.0)), 0.0001);\n"
            + "                float vy = mix(v, 1.0 - v, geom.w) * size.y;\n"
            + "                float u1 = clamp((px - 0.25 - l) * invW, 0.0, 1.0) * size.x;\n"
            + "                float u2 = clamp((px + 0.25 - l) * invW, 0.0, 1.0) * size.x;\n"
            + "                return page.eval(float2(u1, vy)) + page.eval(float2(u2, vy));\n"
            + "            }\n"
            + "            half4 main(float2 p) {\n"
            + "                float q0 = clamp((p.y - geom.x) * geom.z, 0.0, 1.0);\n"
            + "                float l0 = edge(left, q0);\n"
            + "                float r0 = edge(right, q0);\n"
            + "                float sd;\n"
            + "                if (p.y < rad.z) {\n"
            + "                    float dy = rad.z - p.y;\n"
            + "                    float dx = max((l0 + rad.x) - p.x, p.x - (r0 - rad.x));\n"
            + "                    sd = rad.x - length(float2(max(dx, 0.0), dy));\n"
            + "                } else if (p.y > rad.w) {\n"
            + "                    float dy = p.y - rad.w;\n"
            + "                    float dx = max((l0 + rad.y) - p.x, p.x - (r0 - rad.y));\n"
            + "                    sd = rad.y - length(float2(max(dx, 0.0), dy));\n"
            + "                } else {\n"
            + "                    float dlDy = (left.y + q0 * (2.0 * left.z + 3.0 * q0 * left.w)) * geom.z;\n"
            + "                    float drDy = (right.y + q0 * (2.0 * right.z + 3.0 * q0 * right.w)) * geom.z;\n"
            + "                    sd = min((p.x - l0) * inversesqrt(1.0 + dlDy * dlDy),\n"
            + "                             (r0 - p.x) * inversesqrt(1.0 + drDy * drDy));\n"
            + "                    sd = min(sd, min(p.y - geom.x, geom.y - p.y));\n"
            + "                }\n"
            + "                float cov = clamp(sd + 0.5, 0.0, 1.0);\n"
            + "                if (cov <= 0.0) return half4(0.0);\n"
            + "                half4 outCol = half4(0.0);\n"
            + "                if (iconFlags.y > 0.0 && iconBg.a < 0.999) {\n"
            + "                    float w0 = max(r0 - l0, 1.0);\n"
            + "                    float t0 = mix(q0, 1.0 - q0, geom.w);\n"
            + "                    float d0 = sqrt(max(sq.y - sq.z * t0, 0.0));\n"
            + "                    float rate = max(size.x / w0, sq.w / max(d0, 0.25));\n"
            + "                    if (rate < 1.85) {\n"
            + "                        float u0 = clamp((p.x - l0) / w0, 0.0, 1.0) * size.x;\n"
            + "                        float v0 = 2.0 * t0 / max(sq.x + d0, 0.0001);\n"
            + "                        outCol = page.eval(float2(u0, mix(v0, 1.0 - v0, geom.w) * size.y));\n"
            + "                    } else {\n"
            + "                        outCol = (row2(p.x, p.y - 0.25) + row2(p.x, p.y + 0.25)) * 0.25;\n"
            + "                    }\n"
            + "                    outCol *= half(iconFlags.y);\n"
            + "                }\n"
            + "                if (iconBg.a > 0.0) {\n"
            + "                    half4 bg = half4(iconBg);\n"
            + "                    outCol = bg + outCol * (half(1.0) - bg.a);\n"
            + "                }\n"
            + "                half4 ic = icon.eval(p) * half(iconFlags.x);\n"
            + "                outCol = ic + outCol * (half(1.0) - ic.a);\n"
            + "                return outCol * half(cov);\n"
            + "            }\n"
            + "        ";

    // Precomputed quarter-circle LUTs (13 angles: 0..pi/2) — bit-exact match with Sheet.outline()
    private static final float[] ONE_MINUS_COS = new float[13];
    private static final float[] ONE_MINUS_SIN = new float[13];

    static {
        for (int i = 0; i <= 12; i++) {
            double angle = (i * 1.5707963267948966d) / 12.0d;
            ONE_MINUS_COS[i] = (float) (1.0d - Math.cos(angle));
            ONE_MINUS_SIN[i] = (float) (1.0d - Math.sin(angle));
        }
    }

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

    /** Per-Slot state carrying accurate ADPF submit timestamp & tight SurfaceFlinger crop bounds. */
    private static final class SlotState {
        long submitNanos;
        boolean hasCrop;
        int cropL;
        int cropT;
        int cropR;
        int cropB;
        Rect crop;
    }

    private static final ThreadLocal<Object> RECORDING_SLOT = new ThreadLocal<>();
    private static final Object SLOT_LOCK = new Object();
    private static final IdentityHashMap<Object, SlotState> SLOT_STATES = new IdentityHashMap<>(8);

    // Live A/B engine mode flag (true = Ultra Smooth Engine v2.0, false = Original 1.8 engine)
    private static volatile boolean optimized = true;
    private static volatile boolean invalidReleaseFenceSeen = false;

    // RuntimeShader pooling (eliminates Main Thread SkSL parsing & avoids leaking captured Bitmaps)
    private static final Object SHADER_POOL_LOCK = new Object();
    private static final ArrayDeque<RuntimeShader> PAGE_SHADER_POOL = new ArrayDeque<>(4);
    private static final Set<RuntimeShader> ANALYTIC_SHADERS =
            Collections.newSetFromMap(new IdentityHashMap<>());
    private static volatile RuntimeShader cachedIconShader;
    private static volatile BitmapShader dummy1x1Shader;

    private static final class DeferredBitmap {
        final Bitmap bitmap;
        final long queuedAtMs;

        DeferredBitmap(Bitmap bitmap, long queuedAtMs) {
            this.bitmap = bitmap;
            this.queuedAtMs = queuedAtMs;
        }
    }

    // Safe deferred refcounted VRAM recycling of intermediate captured Bitmaps (age-pruned & idle-flushed)
    private static final Object BITMAP_LOCK = new Object();
    private static final IdentityHashMap<Object, Bitmap> SESSION_BITMAPS = new IdentityHashMap<>(4);
    private static final IdentityHashMap<Bitmap, Integer> BITMAP_REFS = new IdentityHashMap<>(8);
    private static final ArrayDeque<DeferredBitmap> DEFERRED_BITMAP_RECYCLES = new ArrayDeque<>(8);

    // Non-blocking async SurfaceFlinger getProgress(int) poller (genie-sync thread)
    interface ProgressScheduler {
        boolean schedule(long delayMs, Runnable task);
    }

    private static final class ProgressState {
        final int handle;
        Method method;
        boolean inFlight;
        boolean cancelled;
        int seq;
        int readSeq;
        float value;
        Throwable error;
        long lastIpcNs;
        long lastTouchMs;
        final Runnable pollTask;

        ProgressState(int handle, Method method) {
            this.handle = handle;
            this.method = method;
            this.pollTask = () -> runProgressPoll(this);
        }
    }

    private static final Object PROGRESS_LOCK = new Object();
    private static final ProgressState[] PROGRESS_SLOTS = new ProgressState[MAX_PROGRESS_SLOTS];
    private static volatile Handler syncHandler;
    private static volatile ProgressScheduler syncScheduler;
    private static volatile boolean syncStartFailed;
    private static volatile int syncTid;

    // ADPF + Worker Thread + Deferred Slot Close + Prewarm state
    private static final Object ADPF_LOCK = new Object();
    private static final Set<Object> ACTIVE_SESSIONS = Collections.newSetFromMap(new IdentityHashMap<>());
    private static final ArrayDeque<FramePool.Slot> DEFERRED_SLOT_CLOSES = new ArrayDeque<>(8);
    private static final AtomicBoolean PREWARM_SCHEDULED = new AtomicBoolean(false);
    private static volatile PerformanceHintManager hintManager;
    private static volatile PerformanceHintManager.Session adpfSession;
    private static volatile long adpfTargetNanos = DEFAULT_FRAME_PERIOD_NS;
    private static volatile int renderTid;
    private static volatile int presenterTid;
    private static volatile int captureTid;
    private static volatile int hwuiRenderTid;
    private static volatile Handler renderHandler;
    private static volatile long lastPrefsCheckMs;

    // Parsed Config cache (eliminates 11x SystemProperties.get() reflection on Launcher Main Thread)
    private static final Object CONFIG_LOCK = new Object();
    private static volatile boolean configCached;
    private static volatile Object cachedConfigObj;
    private static volatile long lastConfigRefreshMs;

    // ScreenshotHardwareBuffer close reflection cache (zero CloseGuard HardwareBuffer leak)
    private static volatile Class<?> cachedShotBufClass;
    private static volatile Method cachedGetHbMethod;
    private static volatile Field[] cachedShotBufFields;

    // Weak-key 16-entry LRU cache of converted ARGB_8888 FlyingIcon Bitmaps (Main Thread)
    private static final class IconCacheEntry {
        final WeakReference<Bitmap> srcRef;
        final int genId;
        final int left;
        final int top;
        final int right;
        final int bottom;
        final Bitmap picture;

        IconCacheEntry(Bitmap src, int genId, Rect r, Bitmap picture) {
            this.srcRef = new WeakReference<>(src);
            this.genId = genId;
            this.left = r.left;
            this.top = r.top;
            this.right = r.right;
            this.bottom = r.bottom;
            this.picture = picture;
        }
    }

    private static final Object ICON_CACHE_LOCK = new Object();
    private static final ArrayDeque<IconCacheEntry> ICON_CACHE = new ArrayDeque<>(MAX_ICON_CACHE);

    // Zero-alloc Presenter Transaction reuse & cached Handler Executor
    private static final ThreadLocal<SurfaceControl.Transaction> PRESENTER_TX = new ThreadLocal<>();
    private static volatile Handler cachedExecHandler;
    private static volatile Executor cachedExec;

    // Zero-reflection MethodHandle cache for LauncherContract.getProgress(int)
    private static volatile Method cachedProgressMethod;
    private static volatile MethodHandle cachedProgressHandle;
    private static volatile boolean progressHandleDirect;

    // 16x16 GPU-downscaled LayerCapture.hasContent() probe state (capture thread)
    private static final Object PROBE_LOCK = new Object();
    private static boolean probeFailed;
    private static HardwareBuffer probeBuffer;
    private static RenderNode probeNode;
    private static HardwareBufferRenderer probeRenderer;
    private static Bitmap probeWrap;
    private static Paint probePaint;
    private static Rect probeRect;
    private static int[] probePixels;

    private static final Runnable ADPF_IDLE_CLOSE = GeniePerf::closeAdpfIfIdle;

    private GeniePerf() {}

    /** Returns true when Ultra Smooth Engine optimizations are active; false for original 1.8 mode. */
    public static boolean isOptimized() {
        return optimized;
    }

    /** Syncs the live A/B engine mode from XSharedPreferences on every app open/close. */
    public static void syncFromPrefs(SharedPreferences prefs) {
        if (prefs == null) return;
        try {
            setOptimized(prefs.getBoolean(PREF_KEY_OPTIMIZED, true));
        } catch (Throwable ignored) {
        }
    }

    /** Switches engine mode live and updates worker thread priorities & ADPF state immediately. */
    public static void setOptimized(boolean enabled) {
        if (enabled == optimized) return;
        optimized = enabled;
        applyWorkerPriorities(enabled);
        if (!enabled) {
            clearAllProgressStates();
            synchronized (ADPF_LOCK) {
                Handler rh = renderHandler;
                if (rh != null) {
                    rh.removeCallbacks(ADPF_IDLE_CLOSE);
                    if (!DEFERRED_SLOT_CLOSES.isEmpty()) {
                        rh.post(GeniePerf::drainDeferredSlotCloses);
                    }
                    rh.post(GeniePerf::drainDeferredBitmapRecycles);
                }
                closeAdpfLocked();
            }
        }
    }

    private static void applyWorkerPriorities(boolean enabled) {
        if (enabled) {
            setTidPriorityWithFallback(renderTid, Process.THREAD_PRIORITY_VIDEO, Process.THREAD_PRIORITY_URGENT_DISPLAY);
            setTidPriorityWithFallback(presenterTid, Process.THREAD_PRIORITY_VIDEO, Process.THREAD_PRIORITY_URGENT_DISPLAY);
            setTidPriorityQuietly(captureTid, Process.THREAD_PRIORITY_DISPLAY);
            setTidPriorityQuietly(syncTid, Process.THREAD_PRIORITY_DISPLAY);
        } else {
            setTidPriorityQuietly(renderTid, Process.THREAD_PRIORITY_DISPLAY);
            setTidPriorityQuietly(presenterTid, Process.THREAD_PRIORITY_DISPLAY);
            setTidPriorityQuietly(captureTid, Process.THREAD_PRIORITY_DISPLAY);
            setTidPriorityQuietly(syncTid, Process.THREAD_PRIORITY_DISPLAY);
        }
    }

    private static void setTidPriorityWithFallback(int tid, int preferred, int fallback) {
        if (tid <= 0) return;
        try {
            Process.setThreadPriority(tid, preferred);
        } catch (Throwable ignored) {
            setTidPriorityQuietly(tid, fallback);
        }
    }

    private static void setTidPriorityQuietly(int tid, int prio) {
        if (tid <= 0) return;
        try {
            Process.setThreadPriority(tid, prio);
        } catch (Throwable ignored) {
        }
    }

    /** Returns the active AGSL shader source for the selected engine mode. */
    public static String activeShaderSource() {
        return optimized ? SHADER_ANALYTIC : ORIGINAL_SHADER;
    }

    /** Creates a fresh Genie warp RuntimeShader matching the active engine mode. */
    public static RuntimeShader createPageShader() {
        if (optimized) {
            RuntimeShader rs = new RuntimeShader(SHADER_ANALYTIC);
            synchronized (SHADER_POOL_LOCK) {
                ANALYTIC_SHADERS.add(rs);
            }
            return rs;
        }
        return new RuntimeShader(ORIGINAL_SHADER);
    }

    /**
     * Borrows a pre-parsed Analytic RuntimeShader from the pool on Optimized mode (eliminates
     * synchronous SkSL parsing on the Launcher Main Thread during app tap), or creates a fresh
     * Original 1.8 RuntimeShader when Unoptimized mode is selected.
     */
    public static RuntimeShader borrowPageShader() {
        if (!optimized) {
            return new RuntimeShader(ORIGINAL_SHADER);
        }
        synchronized (SHADER_POOL_LOCK) {
            RuntimeShader rs = PAGE_SHADER_POOL.pollFirst();
            if (rs != null) {
                return rs;
            }
        }
        RuntimeShader rs = new RuntimeShader(SHADER_ANALYTIC);
        synchronized (SHADER_POOL_LOCK) {
            ANALYTIC_SHADERS.add(rs);
        }
        return rs;
    }

    /**
     * Returns an Analytic RuntimeShader to the pool when a GenieSession finishes, immediately
     * rebinding a 1x1 dummy shader so the 8 MB captured Bitmap can be freed without delay.
     */
    public static void returnPageShader(RuntimeShader shader) {
        if (shader == null) return;
        boolean analytic;
        synchronized (SHADER_POOL_LOCK) {
            analytic = ANALYTIC_SHADERS.contains(shader);
        }
        if (!analytic) return;
        try {
            BitmapShader dummy = getDummy1x1Shader();
            if (dummy != null) {
                shader.setInputShader("page", dummy);
            }
        } catch (Throwable ignored) {
            return;
        }
        synchronized (SHADER_POOL_LOCK) {
            if (PAGE_SHADER_POOL.size() < 2) {
                PAGE_SHADER_POOL.addFirst(shader);
            } else {
                ANALYTIC_SHADERS.remove(shader);
            }
        }
    }

    private static boolean isAnalyticShader(RuntimeShader shader) {
        if (shader == null) return false;
        synchronized (SHADER_POOL_LOCK) {
            return ANALYTIC_SHADERS.contains(shader);
        }
    }

    private static RuntimeShader getOrCreateIconShader() {
        RuntimeShader rs = cachedIconShader;
        if (rs == null) {
            rs = new RuntimeShader(SHADER_ANALYTIC_ICON);
            cachedIconShader = rs;
        }
        return rs;
    }

    private static void detachIconShaderInputs() {
        RuntimeShader rs = cachedIconShader;
        if (rs == null) return;
        try {
            BitmapShader dummy = getDummy1x1Shader();
            if (dummy != null) {
                rs.setInputShader("page", dummy);
                rs.setInputShader("icon", dummy);
            }
        } catch (Throwable ignored) {
        }
    }

    private static BitmapShader getDummy1x1Shader() {
        BitmapShader s = dummy1x1Shader;
        if (s != null) return s;
        synchronized (SHADER_POOL_LOCK) {
            s = dummy1x1Shader;
            if (s != null) return s;
            try {
                Bitmap bmp = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888);
                s = new BitmapShader(bmp, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
                setLinearFilter(s);
                dummy1x1Shader = s;
            } catch (Throwable ignored) {
            }
            return s;
        }
    }

    /** Ensures hardware bilinear filtering on BitmapShader inputs used inside RuntimeShader. */
    public static void setLinearFilter(BitmapShader shader) {
        if (shader == null) return;
        try {
            shader.setFilterMode(BitmapShader.FILTER_MODE_LINEAR);
        } catch (Throwable ignored) {
        }
    }

    /** GPU in-flight frame cap: 3 (triple-buffered for 120/144 Hz) in Optimized mode, 5 in Original 1.8. */
    public static int maxInFlightFrames() {
        return optimized ? 3 : 5;
    }

    /**
     * Warm VRAM pool spare slot cap:
     * - Original 1.8 mode: 5 slots.
     * - Optimized mode: 6 slots (keeps 2 overlapping rapid-switch sessions warm without
     *   HardwareBuffer + HWUI CanvasContext churn; fully freed back to 0 MB after 15 s idle).
     */
    public static int poolMaxSpare() {
        if (!optimized) return 5;
        return 6;
    }

    /** Notes whether SurfaceFlinger returned an invalid release SyncFence for adaptive pool sizing. */
    public static void noteReleaseFence(SyncFence fence) {
        if (fence != null && !fence.isValid()) {
            markInvalidReleaseFence();
        }
    }

    static void markInvalidReleaseFence() {
        invalidReleaseFenceSeen = true;
    }

    static void resetAdaptivePoolForTest() {
        invalidReleaseFenceSeen = false;
    }

    /** Warm VRAM pool retention duration: 15 s in Optimized mode, 5 s in Original 1.8 mode. */
    public static long poolKeepMs() {
        return optimized ? 15_000L : 5_000L;
    }

    /** Warm VRAM pool tidy delay: 15.1 s in Optimized mode, 5.1 s in Original 1.8 mode. */
    public static long poolTidyDelayMs() {
        return optimized ? 15_100L : 5_100L;
    }

    /**
     * Initializes launcher-process helpers once from HomePicture.register(Context):
     * caches PerformanceHintManager for ADPF boost and schedules a 1-shot background GPU shader
     * pre-warm + RenderThread TID discovery.
     */
    public static void init(Context context) {
        if (context != null) {
            try {
                Context app = context.getApplicationContext();
                if (app == null) app = context;
                PerformanceHintManager mgr = app.getSystemService(PerformanceHintManager.class);
                if (mgr != null) {
                    hintManager = mgr;
                }
            } catch (Throwable ignored) {
            }
        }
        schedulePrewarm();
    }

    private static void schedulePrewarm() {
        if (!PREWARM_SCHEDULED.compareAndSet(false, true)) return;
        try {
            Thread t = new Thread(() -> {
                try {
                    Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND);
                    SystemClock.sleep(2000L);
                    if (optimized) {
                        prewarmShaderPipeline();
                        findRenderThreadTid();
                    }
                } catch (Throwable ignored) {
                }
            }, "genie-warmup");
            t.setDaemon(true);
            t.start();
        } catch (Throwable ignored) {
        }
    }

    /**
     * Compiles and caches BOTH Single-Pass Analytic AGSL shaders (page-only and page+icon) and
     * their GPU PSO pipelines offscreen on a tiny 16x16 HardwareBuffer, then pools the compiled
     * RuntimeShaders so the very first app tap has zero SkSL parse and zero PSO compile stutter.
     */
    private static void prewarmShaderPipeline() {
        Bitmap bmp = null;
        HardwareBuffer hb = null;
        HardwareBufferRenderer renderer = null;
        RenderNode node = null;
        try {
            RuntimeShader rsAnalytic = borrowPageShader();
            RuntimeShader rsIcon = getOrCreateIconShader();

            bmp = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888);
            bmp.eraseColor(0xFF4080FF);
            BitmapShader bs = new BitmapShader(bmp, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
            setLinearFilter(bs);

            float[] left = new float[]{0.0f, 0.0f, 0.0f, 0.0f};
            float[] rightFull = new float[]{16.0f, 0.0f, 0.0f, 0.0f};
            float[] rightNarrow = new float[]{4.0f, 0.0f, 0.0f, 0.0f};

            rsAnalytic.setInputShader("page", bs);
            rsAnalytic.setFloatUniform("size", 16.0f, 16.0f);
            rsAnalytic.setFloatUniform("geom", 0.0f, 16.0f, 1.0f / 16.0f, 0.0f);
            rsAnalytic.setFloatUniform("rad", 2.0f, 2.0f, 2.0f, 14.0f);
            rsAnalytic.setFloatUniform("sq", 1.0f, 1.0f, 0.0f, 1.0f);
            rsAnalytic.setFloatUniform("left", left);
            rsAnalytic.setFloatUniform("right", rightFull);

            rsIcon.setInputShader("page", bs);
            rsIcon.setInputShader("icon", bs);
            rsIcon.setFloatUniform("size", 16.0f, 16.0f);
            rsIcon.setFloatUniform("geom", 0.0f, 16.0f, 1.0f / 16.0f, 0.0f);
            rsIcon.setFloatUniform("rad", 2.0f, 2.0f, 2.0f, 14.0f);
            rsIcon.setFloatUniform("sq", 1.0f, 1.0f, 0.0f, 1.0f);
            rsIcon.setFloatUniform("left", left);
            rsIcon.setFloatUniform("right", rightFull);
            rsIcon.setFloatUniform("iconBg", 0.2f, 0.4f, 0.8f, 0.5f);
            rsIcon.setFloatUniform("iconFlags", 0.5f, 1.0f);

            hb = HardwareBuffer.create(16, 16, HardwareBuffer.RGBA_8888, 1, 2816L);
            node = new RenderNode("Genie warmup");
            node.setPosition(0, 0, 16, 16);
            Paint paint = new Paint(3);

            RecordingCanvas canvas = node.beginRecording();
            try {
                canvas.drawColor(0, PorterDuff.Mode.CLEAR);
                paint.setShader(rsAnalytic);
                canvas.drawRect(0.0f, 0.0f, 16.0f, 16.0f, paint);
                rsAnalytic.setFloatUniform("right", rightNarrow);
                canvas.drawRect(0.0f, 0.0f, 4.0f, 16.0f, paint);
                paint.setShader(rsIcon);
                canvas.drawRect(0.0f, 0.0f, 16.0f, 16.0f, paint);
            } finally {
                node.endRecording();
            }

            renderer = new HardwareBufferRenderer(hb);
            renderer.setContentRoot(node);
            CountDownLatch latch = new CountDownLatch(1);
            renderer.obtainRenderRequest().draw(Runnable::run, result -> {
                try {
                    if (result != null) {
                        SyncFence fence = result.getFence();
                        awaitFence(fence, Duration.ofMillis(500L));
                        closeQuietly(fence);
                    }
                } finally {
                    latch.countDown();
                }
            });
            latch.await(600L, TimeUnit.MILLISECONDS);

            detachIconShaderInputs();
            returnPageShader(rsAnalytic);
        } catch (Throwable ignored) {
        } finally {
            try {
                if (renderer != null) renderer.close();
            } catch (Throwable ignored) {
            }
            try {
                if (node != null) node.discardDisplayList();
            } catch (Throwable ignored) {
            }
            try {
                if (hb != null) hb.close();
            } catch (Throwable ignored) {
            }
            recycleQuietly(bmp);
        }
    }

    /**
     * Discovers this process's true HWUI RenderThread kernel TID via standard /proc/self/task.
     * On Vivo/OriginOS launchers, multiple helper threads may also be named "RenderThread" at
     * nice=0 while the real HWUI RenderThread runs at nice=-4 (with a lower TID). Selecting the
     * lowest nice value (tie-broken by lowest TID) guarantees ADPF boosts the real HWUI thread.
     */
    private static int findRenderThreadTid() {
        int cached = hwuiRenderTid;
        if (cached > 0) return cached;
        try {
            File taskDir = new File("/proc/self/task");
            File[] entries = taskDir.listFiles();
            if (entries == null) return 0;
            int bestTid = 0;
            int bestNice = Integer.MAX_VALUE;
            for (File entry : entries) {
                File commFile = new File(entry, "comm");
                try (BufferedReader br = new BufferedReader(new FileReader(commFile))) {
                    String comm = br.readLine();
                    if (comm != null && "RenderThread".equals(comm.trim())) {
                        int tid = Integer.parseInt(entry.getName());
                        if (tid <= 0) continue;
                        int nice = readThreadNice(entry);
                        if (bestTid == 0 || nice < bestNice || (nice == bestNice && tid < bestTid)) {
                            bestTid = tid;
                            bestNice = nice;
                        }
                    }
                } catch (Throwable ignored) {
                }
            }
            if (bestTid > 0) {
                hwuiRenderTid = bestTid;
                return bestTid;
            }
        } catch (Throwable ignored) {
        }
        return 0;
    }

    private static int readThreadNice(File tidDir) {
        File statFile = new File(tidDir, "stat");
        try (BufferedReader br = new BufferedReader(new FileReader(statFile))) {
            return parseNiceFromProcStat(br.readLine());
        } catch (Throwable ignored) {
            return 0;
        }
    }

    /** Parses field 19 (nice value) from a Linux /proc/.../stat line, safely skipping comm. */
    static int parseNiceFromProcStat(String statLine) {
        if (statLine == null) return 0;
        int rp = statLine.lastIndexOf(')');
        if (rp < 0 || rp + 2 >= statLine.length()) return 0;
        int fieldIdx = 0; // 0 = field 3 (state), 16 = field 19 (nice)
        int i = rp + 2;
        int n = statLine.length();
        while (i < n) {
            while (i < n && statLine.charAt(i) == ' ') i++;
            if (i >= n) break;
            int start = i;
            while (i < n && statLine.charAt(i) != ' ') i++;
            if (fieldIdx == 16) {
                try {
                    return Integer.parseInt(statLine.substring(start, i));
                } catch (Throwable ignored) {
                    return 0;
                }
            }
            fieldIdx++;
        }
        return 0;
    }

    /**
     * Starts a HandlerThread for Genie rendering or presentation (-10 matching Vivo Launcher in
     * Optimized mode with -8 fallback, -4 in Original 1.8 mode) and records its native kernel TID.
     */
    public static Handler startWorker(String name, boolean isRender) {
        int prio = optimized ? Process.THREAD_PRIORITY_VIDEO : Process.THREAD_PRIORITY_DISPLAY;
        HandlerThread ht = new HandlerThread(name, prio);
        ht.start();
        Handler h = new Handler(ht.getLooper());
        int tid = ht.getThreadId();
        if (optimized) {
            setTidPriorityWithFallback(tid, Process.THREAD_PRIORITY_VIDEO, Process.THREAD_PRIORITY_URGENT_DISPLAY);
        }
        if (isRender) {
            renderTid = tid;
            renderHandler = h;
        } else {
            presenterTid = tid;
        }
        return h;
    }

    /**
     * Starts the background SurfaceFlinger layer-capture HandlerThread (-4 in both modes so it
     * beats cold-starting apps at nice=0 without preempting genie/genie-present at nice=-10).
     */
    public static Handler startCaptureWorker() {
        HandlerThread ht = new HandlerThread("genie-capture", Process.THREAD_PRIORITY_DISPLAY);
        ht.start();
        captureTid = ht.getThreadId();
        return new Handler(ht.getLooper());
    }

    /** Returns a cached Executor wrapping presenterHandler.post() to avoid per-frame lambda allocs. */
    public static Executor executorFor(Handler handler) {
        if (!optimized || handler == null) {
            return handler != null ? handler::post : Runnable::run;
        }
        if (handler == cachedExecHandler) {
            Executor e = cachedExec;
            if (e != null) return e;
        }
        Executor e = handler::post;
        cachedExecHandler = handler;
        cachedExec = e;
        return e;
    }

    /** Marks the start of an active Genie animation and activates ADPF boost in Optimized mode. */
    public static void onAnimationBegin(Object session) {
        if (session == null || !optimized) return;
        synchronized (ADPF_LOCK) {
            ACTIVE_SESSIONS.add(session);
            Handler rh = renderHandler;
            if (rh != null) {
                rh.removeCallbacks(ADPF_IDLE_CLOSE);
            }
            ensureAdpfSessionLocked();
        }
        pruneExpiredBitmaps();
    }

    /** Marks the end of a Genie animation and schedules idle ADPF + deferred slot teardown. */
    public static void onAnimationEnd(Object session) {
        if (session == null) return;
        synchronized (ADPF_LOCK) {
            ACTIVE_SESSIONS.remove(session);
            if (ACTIVE_SESSIONS.isEmpty()) {
                Handler rh = renderHandler;
                if (rh != null) {
                    rh.removeCallbacks(ADPF_IDLE_CLOSE);
                    rh.postDelayed(ADPF_IDLE_CLOSE, ADPF_IDLE_CLOSE_MS);
                } else {
                    closeAdpfLocked();
                    drainDeferredSlotClosesLocked();
                    drainDeferredBitmapRecycles();
                }
            }
        }
    }

    /** Returns true while at least one Genie animation session is active (prevents mid-animation tidy). */
    public static boolean isAnimating() {
        if (!optimized) return false;
        synchronized (ADPF_LOCK) {
            return !ACTIVE_SESSIONS.isEmpty();
        }
    }

    /**
     * Defers FramePool.Slot.close() (which synchronously destroys a HWUI CanvasContext) while any
     * Genie animation is active so CanvasContext teardown never stalls onVsync() or RenderThread.
     * Returns true if deferred; false if the caller should close immediately.
     */
    public static boolean deferSlotCloseIfBusy(FramePool.Slot slot) {
        if (!optimized || slot == null) return false;
        synchronized (ADPF_LOCK) {
            if (ACTIVE_SESSIONS.isEmpty() || DEFERRED_SLOT_CLOSES.size() >= MAX_DEFERRED_SLOT_CLOSES) {
                return false;
            }
            if (!DEFERRED_SLOT_CLOSES.contains(slot)) {
                DEFERRED_SLOT_CLOSES.addLast(slot);
            }
            return true;
        }
    }

    /** Drains all deferred FramePool.Slot closes cleanly on the genie render thread once idle. */
    static void drainDeferredSlotCloses() {
        FramePool.Slot[] toClose;
        synchronized (ADPF_LOCK) {
            if (DEFERRED_SLOT_CLOSES.isEmpty()) return;
            toClose = DEFERRED_SLOT_CLOSES.toArray(new FramePool.Slot[0]);
            DEFERRED_SLOT_CLOSES.clear();
        }
        for (FramePool.Slot slot : toClose) {
            if (slot != null) {
                try {
                    slot.closeNow$genie();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private static void drainDeferredSlotClosesLocked() {
        if (DEFERRED_SLOT_CLOSES.isEmpty()) return;
        FramePool.Slot[] toClose = DEFERRED_SLOT_CLOSES.toArray(new FramePool.Slot[0]);
        DEFERRED_SLOT_CLOSES.clear();
        for (FramePool.Slot slot : toClose) {
            if (slot != null) {
                try {
                    slot.closeNow$genie();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    static int deferredSlotCloseCountForTest() {
        synchronized (ADPF_LOCK) {
            return DEFERRED_SLOT_CLOSES.size();
        }
    }

    /**
     * Safely resumes Choreographer VSync callbacks on the genie render thread when an invisible
     * settled/faded session is reversed mid-animation.
     */
    public static void resumeVsyncOnRender(Choreographer.VsyncCallback callback) {
        if (callback == null) return;
        Handler rh = renderHandler;
        if (rh == null) return;
        rh.post(() -> {
            try {
                Choreographer ch = Choreographer.getInstance();
                ch.removeVsyncCallback(callback);
                ch.postVsyncCallback(callback);
            } catch (Throwable ignored) {
            }
        });
    }

    /** Associates the active FramePool.Slot on the render thread during RecordingCanvas recording. */
    public static void beginSlotRecord(Object slot) {
        RECORDING_SLOT.set(slot);
    }

    /** Clears the active recording Slot reference on the render thread. */
    public static void endSlotRecord() {
        RECORDING_SLOT.remove();
    }

    /** Releases per-slot tracking metadata when a FramePool.Slot is permanently closed. */
    public static void forgetSlot(Object slot) {
        if (slot == null) return;
        synchronized (SLOT_LOCK) {
            SLOT_STATES.remove(slot);
        }
    }

    private static SlotState getOrCreateSlotState(Object slot) {
        synchronized (SLOT_LOCK) {
            SlotState st = SLOT_STATES.get(slot);
            if (st == null) {
                st = new SlotState();
                SLOT_STATES.put(slot, st);
            }
            return st;
        }
    }

    private static SlotState getSlotState(Object slot) {
        if (slot == null) return null;
        synchronized (SLOT_LOCK) {
            return SLOT_STATES.get(slot);
        }
    }

    /** Records the per-slot submission timestamp before HardwareBufferRenderer.draw(). */
    public static void markFrameSubmit(Object slot) {
        if (!optimized || slot == null) return;
        markFrameSubmitAt(slot, System.nanoTime());
    }

    static void markFrameSubmitAt(Object slot, long nowNanos) {
        SlotState st = getOrCreateSlotState(slot);
        synchronized (SLOT_LOCK) {
            st.submitNanos = nowNanos;
        }
    }

    /** Reports accurate per-slot end-to-end CPU+GPU frame duration to ADPF after fence completion. */
    public static void reportGpuFrameDone(Object slot) {
        if (!optimized || slot == null) return;
        long elapsed = consumeSlotDurationAt(slot, System.nanoTime());
        if (elapsed <= 0L) return;
        PerformanceHintManager.Session sess = adpfSession;
        if (sess == null) return;
        long clamped = clampWorkDuration(elapsed);
        try {
            sess.reportActualWorkDuration(clamped);
        } catch (Throwable ignored) {
        }
    }

    static long consumeSlotDurationAt(Object slot, long nowNanos) {
        synchronized (SLOT_LOCK) {
            SlotState st = SLOT_STATES.get(slot);
            if (st == null || st.submitNanos <= 0L) return -1L;
            long elapsed = nowNanos - st.submitNanos;
            st.submitNanos = 0L;
            return elapsed;
        }
    }

    /** Stores tight SurfaceFlinger crop bounds on the currently recording FramePool.Slot. */
    static void recordCurrentSlotCrop(boolean hasCrop, int left, int top, int right, int bottom) {
        Object slot = RECORDING_SLOT.get();
        if (slot == null) return;
        SlotState st = getOrCreateSlotState(slot);
        synchronized (SLOT_LOCK) {
            st.hasCrop = hasCrop;
            if (hasCrop) {
                st.cropL = left;
                st.cropT = top;
                st.cropR = right;
                st.cropB = bottom;
            }
        }
    }

    static int[] peekSlotCropBoundsForTest(Object slot) {
        synchronized (SLOT_LOCK) {
            SlotState st = SLOT_STATES.get(slot);
            if (st == null || !st.hasCrop) return null;
            return new int[]{st.cropL, st.cropT, st.cropR, st.cropB};
        }
    }

    /** Acquires a reusable presenter-thread Transaction in Optimized mode (zero JNI ctor/dtor churn). */
    public static SurfaceControl.Transaction acquirePresenterTx() {
        if (!optimized) {
            return new SurfaceControl.Transaction();
        }
        SurfaceControl.Transaction tx = PRESENTER_TX.get();
        if (tx == null) {
            tx = new SurfaceControl.Transaction();
            PRESENTER_TX.set(tx);
        }
        return tx;
    }

    /** Keeps the reused presenter Transaction if applied cleanly; closes & drops it otherwise. */
    public static void releasePresenterTx(SurfaceControl.Transaction tx, boolean applied) {
        if (tx == null) return;
        if (!optimized || !applied) {
            if (PRESENTER_TX.get() == tx) {
                PRESENTER_TX.remove();
            }
            try {
                tx.close();
            } catch (Throwable ignored) {
            }
        }
    }

    /**
     * Zero-reflection, zero-boxing synchronous invoker for LauncherContract.getProgress(int).
     * Uses a cached MethodHandle.invokeExact() in Optimized mode and Method.invoke() in Original 1.8.
     */
    public static float invokeProgress(Method method, int handle) throws Throwable {
        if (!optimized) {
            Object res = method.invoke(null, Integer.valueOf(handle));
            return ((Float) res).floatValue();
        }
        MethodHandle mh = cachedProgressHandle;
        if (mh == null || cachedProgressMethod != method) {
            try {
                method.setAccessible(true);
                MethodHandle unreflected = MethodHandles.lookup().unreflect(method);
                Class<?> ret = method.getReturnType();
                Class<?>[] params = method.getParameterTypes();
                boolean direct = (ret == float.class && params.length == 1 && params[0] == int.class
                        && java.lang.reflect.Modifier.isStatic(method.getModifiers()));
                cachedProgressMethod = method;
                cachedProgressHandle = unreflected;
                progressHandleDirect = direct;
                mh = unreflected;
            } catch (Throwable ignored) {
                Object res = method.invoke(null, Integer.valueOf(handle));
                return ((Float) res).floatValue();
            }
        }
        if (progressHandleDirect) {
            return (float) mh.invokeExact(handle);
        }
        Object res = mh.invoke(handle);
        return ((Float) res).floatValue();
    }

    /**
     * Non-blocking async poller for LauncherContract.getProgress(int) on every 120/144 Hz VSync.
     * In Optimized mode, ISurfaceComposer Binder IPC runs on the dedicated genie-sync worker thread:
     * when SurfaceFlinger stalls for 30-90 ms during cold multi-app launches, this immediately
     * returns -1.0f so WindowMotion advances smoothly on local springs at locked 120 FPS without
     * ever blocking genie's Choreographer loop, and softly resyncs as soon as the IPC completes.
     * In Original 1.8 mode (!optimized), invokes synchronously via reflection.
     */
    public static float pollProgress(Method method, int handle) throws Throwable {
        if (!optimized) {
            return invokeProgress(method, handle);
        }
        ProgressScheduler sched = getOrStartSyncScheduler();
        if (sched == null) {
            return invokeProgress(method, handle);
        }
        return pollProgressWithScheduler(method, handle, sched);
    }

    /** Clears any stale async progress state for a newly started animation handle. */
    public static void resetProgress(int handle) {
        if (handle < 0) return;
        synchronized (PROGRESS_LOCK) {
            for (int i = 0; i < PROGRESS_SLOTS.length; i++) {
                ProgressState st = PROGRESS_SLOTS[i];
                if (st != null && st.handle == handle) {
                    st.cancelled = true;
                    PROGRESS_SLOTS[i] = null;
                }
            }
        }
    }

    /** Cancels pending/in-flight async progress polling when an animation session ends. */
    public static void cancelProgress(int handle) {
        if (handle < 0) return;
        synchronized (PROGRESS_LOCK) {
            for (int i = 0; i < PROGRESS_SLOTS.length; i++) {
                ProgressState st = PROGRESS_SLOTS[i];
                if (st != null && st.handle == handle) {
                    st.cancelled = true;
                }
            }
        }
    }

    static void clearAllProgressStates() {
        synchronized (PROGRESS_LOCK) {
            for (int i = 0; i < PROGRESS_SLOTS.length; i++) {
                ProgressState st = PROGRESS_SLOTS[i];
                if (st != null) {
                    st.cancelled = true;
                    PROGRESS_SLOTS[i] = null;
                }
            }
        }
    }

    private static ProgressScheduler getOrStartSyncScheduler() {
        ProgressScheduler sched = syncScheduler;
        if (sched != null) return sched;
        synchronized (PROGRESS_LOCK) {
            if (syncScheduler != null) return syncScheduler;
            if (syncStartFailed) return null;
            try {
                HandlerThread ht = new HandlerThread("genie-sync", Process.THREAD_PRIORITY_DISPLAY);
                ht.start();
                final Handler h = new Handler(ht.getLooper());
                syncTid = ht.getThreadId();
                syncHandler = h;
                sched = (delayMs, task) -> (delayMs > 0L) ? h.postDelayed(task, delayMs) : h.post(task);
                syncScheduler = sched;
                return sched;
            } catch (Throwable ignored) {
                syncStartFailed = true;
                return null;
            }
        }
    }

    static float pollProgressWithScheduler(Method method, int handle, ProgressScheduler scheduler)
            throws Throwable {
        if (!optimized || scheduler == null) {
            return invokeProgress(method, handle);
        }
        float result = -1.0f;
        Throwable err = null;
        boolean needDispatch = false;
        long delayMs = 0L;
        ProgressState target;
        synchronized (PROGRESS_LOCK) {
            target = findOrAllocProgressStateLocked(handle, method);
            target.method = method;
            target.cancelled = false;
            target.lastTouchMs = safeElapsedMs();
            if (target.seq != target.readSeq) {
                target.readSeq = target.seq;
                err = target.error;
                target.error = null;
                result = target.value;
            }
            if (err == null && !target.inFlight) {
                target.inFlight = true;
                needDispatch = true;
                if (target.seq > 0 && target.lastIpcNs < PROGRESS_FAST_IPC_NS) {
                    long halfPeriodMs = adpfTargetNanos / 2_000_000L;
                    delayMs = Math.max(2L, Math.min(8L, halfPeriodMs));
                }
            }
        }
        if (err != null) {
            throw err;
        }
        if (needDispatch) {
            boolean posted = false;
            try {
                posted = scheduler.schedule(delayMs, target.pollTask);
            } catch (Throwable ignored) {
                posted = false;
            }
            if (!posted) {
                synchronized (PROGRESS_LOCK) {
                    target.inFlight = false;
                }
            }
        }
        return result;
    }

    private static ProgressState findOrAllocProgressStateLocked(int handle, Method method) {
        int emptyIdx = -1;
        int oldestIdx = 0;
        long oldestTouch = Long.MAX_VALUE;
        for (int i = 0; i < PROGRESS_SLOTS.length; i++) {
            ProgressState st = PROGRESS_SLOTS[i];
            if (st == null) {
                if (emptyIdx < 0) emptyIdx = i;
                continue;
            }
            if (st.handle == handle && !st.cancelled) {
                return st;
            }
            if (st.cancelled && emptyIdx < 0) {
                emptyIdx = i;
            }
            if (st.lastTouchMs < oldestTouch) {
                oldestTouch = st.lastTouchMs;
                oldestIdx = i;
            }
        }
        int slot = (emptyIdx >= 0) ? emptyIdx : oldestIdx;
        ProgressState prev = PROGRESS_SLOTS[slot];
        if (prev != null) {
            prev.cancelled = true;
        }
        ProgressState created = new ProgressState(handle, method);
        PROGRESS_SLOTS[slot] = created;
        return created;
    }

    private static void runProgressPoll(ProgressState target) {
        Method m;
        int h;
        synchronized (PROGRESS_LOCK) {
            if (target.cancelled) {
                target.inFlight = false;
                return;
            }
            m = target.method;
            h = target.handle;
        }
        long startNs = System.nanoTime();
        float v = -1.0f;
        Throwable caught = null;
        try {
            v = invokeProgress(m, h);
        } catch (Throwable t) {
            caught = t;
        }
        long ipcNs = System.nanoTime() - startNs;
        synchronized (PROGRESS_LOCK) {
            if (!target.cancelled) {
                target.value = v;
                target.error = caught;
                target.lastIpcNs = ipcNs;
                target.seq++;
            }
            target.inFlight = false;
        }
    }

    private static long safeElapsedMs() {
        try {
            return SystemClock.elapsedRealtime();
        } catch (Throwable ignored) {
            return System.nanoTime() / 1_000_000L;
        }
    }

    /**
     * Immediately recycles a captured Bitmap discarded because its session already ended or fell
     * back to stock (prevents 5.8 MB native HardwareBuffer leaks during rapid multi-app switching).
     */
    public static void recycleIfBitmap(Object result) {
        if (!optimized || !(result instanceof Bitmap)) return;
        Bitmap bmp = (Bitmap) result;
        synchronized (BITMAP_LOCK) {
            if (BITMAP_REFS.containsKey(bmp)) return;
        }
        recycleQuietly(bmp);
    }

    /**
     * Safe refcounted tracking of captured Hardware Bitmaps per GenieSession.
     * Delays recycling of replaced intermediate captures by 200 ms (> 2x PATIENCE) so in-flight
     * GPU frames never see a recycled texture while VRAM is reclaimed continuously even during
     * sustained rapid multi-app switching bursts.
     */
    public static void onCaptureReplaced(Object session, Bitmap newBitmap) {
        if (!optimized || session == null) return;
        Bitmap[] toRecycle = null;
        synchronized (BITMAP_LOCK) {
            Bitmap oldBitmap = SESSION_BITMAPS.put(session, newBitmap);
            if (oldBitmap == newBitmap) return;
            if (newBitmap != null) {
                Integer c = BITMAP_REFS.get(newBitmap);
                BITMAP_REFS.put(newBitmap, c == null ? 1 : c + 1);
            }
            if (oldBitmap != null) {
                toRecycle = decrementBitmapRefLocked(oldBitmap);
            }
        }
        recycleArrayQuietly(toRecycle);
    }

    /** Preserves refcount when a takeover GenieSession inherits previous.shader. */
    public static void onSessionInherit(Object newSession, Object prevSession) {
        if (!optimized || newSession == null || prevSession == null) return;
        Bitmap[] toRecycle = null;
        synchronized (BITMAP_LOCK) {
            Bitmap prevBmp = SESSION_BITMAPS.get(prevSession);
            if (prevBmp == null) return;
            Bitmap replaced = SESSION_BITMAPS.put(newSession, prevBmp);
            if (replaced == prevBmp) return;
            Integer c = BITMAP_REFS.get(prevBmp);
            BITMAP_REFS.put(prevBmp, c == null ? 1 : c + 1);
            if (replaced != null) {
                toRecycle = decrementBitmapRefLocked(replaced);
            }
        }
        recycleArrayQuietly(toRecycle);
    }

    /** Releases a session's captured Bitmap refcount; actual VRAM recycle waits >=200 ms or idle. */
    public static void onSessionRelease(Object session) {
        if (session == null) return;
        Bitmap[] toRecycle = null;
        synchronized (BITMAP_LOCK) {
            Bitmap oldBitmap = SESSION_BITMAPS.remove(session);
            if (oldBitmap != null) {
                toRecycle = decrementBitmapRefLocked(oldBitmap);
            }
        }
        recycleArrayQuietly(toRecycle);
    }

    private static Bitmap[] decrementBitmapRefLocked(Bitmap bmp) {
        Integer c = BITMAP_REFS.get(bmp);
        int next = (c == null) ? 0 : (c - 1);
        if (next > 0) {
            BITMAP_REFS.put(bmp, next);
            return null;
        }
        BITMAP_REFS.remove(bmp);
        long now = safeElapsedMs();
        boolean already = false;
        for (DeferredBitmap db : DEFERRED_BITMAP_RECYCLES) {
            if (db.bitmap == bmp) {
                already = true;
                break;
            }
        }
        if (!already) {
            DEFERRED_BITMAP_RECYCLES.addLast(new DeferredBitmap(bmp, now));
        }
        return collectReclaimableBitmapsLocked(now);
    }

    private static void pruneExpiredBitmaps() {
        Bitmap[] toRecycle;
        synchronized (BITMAP_LOCK) {
            if (DEFERRED_BITMAP_RECYCLES.isEmpty()) return;
            toRecycle = collectReclaimableBitmapsLocked(safeElapsedMs());
        }
        recycleArrayQuietly(toRecycle);
    }

    private static Bitmap[] collectReclaimableBitmapsLocked(long nowMs) {
        ArrayList<Bitmap> ready = null;
        while (!DEFERRED_BITMAP_RECYCLES.isEmpty()) {
            DeferredBitmap head = DEFERRED_BITMAP_RECYCLES.peekFirst();
            boolean overCap = DEFERRED_BITMAP_RECYCLES.size() > MAX_DEFERRED_BITMAP_RECYCLES;
            boolean expired = (nowMs >= head.queuedAtMs) && (nowMs - head.queuedAtMs >= BITMAP_RECYCLE_GRACE_MS);
            if (!overCap && !expired) {
                break;
            }
            DEFERRED_BITMAP_RECYCLES.pollFirst();
            if (!BITMAP_REFS.containsKey(head.bitmap)) {
                if (ready == null) ready = new ArrayList<>(4);
                ready.add(head.bitmap);
            }
        }
        return ready == null ? null : ready.toArray(new Bitmap[0]);
    }

    private static void recycleArrayQuietly(Bitmap[] bitmaps) {
        if (bitmaps == null) return;
        for (Bitmap bmp : bitmaps) {
            recycleQuietly(bmp);
        }
    }

    private static void drainDeferredBitmapRecycles() {
        detachIconShaderInputs();
        Bitmap[] toRecycle;
        synchronized (BITMAP_LOCK) {
            if (DEFERRED_BITMAP_RECYCLES.isEmpty()) return;
            toRecycle = new Bitmap[DEFERRED_BITMAP_RECYCLES.size()];
            int i = 0;
            while (!DEFERRED_BITMAP_RECYCLES.isEmpty()) {
                DeferredBitmap db = DEFERRED_BITMAP_RECYCLES.pollFirst();
                if (db != null && !BITMAP_REFS.containsKey(db.bitmap)) {
                    toRecycle[i++] = db.bitmap;
                }
            }
        }
        recycleArrayQuietly(toRecycle);
    }

    private static void updateAdpfTarget(long periodNanos) {
        long clamped = clampFramePeriod(periodNanos);
        if (Math.abs(clamped - adpfTargetNanos) < 500_000L) return;
        synchronized (ADPF_LOCK) {
            adpfTargetNanos = clamped;
            PerformanceHintManager.Session sess = adpfSession;
            if (sess != null) {
                try {
                    sess.updateTargetWorkDuration(clamped);
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private static void ensureAdpfSessionLocked() {
        if (adpfSession != null || !optimized) return;
        PerformanceHintManager mgr = hintManager;
        if (mgr == null) return;
        int rTid = renderTid;
        int pTid = presenterTid;
        int hTid = findRenderThreadTid();

        int[] baseTids;
        if (rTid > 0 && pTid > 0 && rTid != pTid) {
            baseTids = new int[]{rTid, pTid};
        } else if (rTid > 0) {
            baseTids = new int[]{rTid};
        } else if (pTid > 0) {
            baseTids = new int[]{pTid};
        } else {
            return;
        }

        long target = clampFramePeriod(adpfTargetNanos);
        PerformanceHintManager.Session sess = null;

        // Prefer including HWUI RenderThread so ADPF boosts Vulkan/Skia command submission too
        if (hTid > 0 && hTid != rTid && hTid != pTid) {
            int[] fullTids = new int[baseTids.length + 1];
            System.arraycopy(baseTids, 0, fullTids, 0, baseTids.length);
            fullTids[baseTids.length] = hTid;
            try {
                sess = mgr.createHintSession(fullTids, target);
            } catch (Throwable ignored) {
                sess = null;
            }
        }
        if (sess == null) {
            try {
                sess = mgr.createHintSession(baseTids, target);
            } catch (Throwable ignored) {
                sess = null;
            }
        }
        if (sess != null) {
            adpfSession = sess;
            try {
                sess.reportActualWorkDuration(target);
            } catch (Throwable ignored) {
            }
        }
    }

    private static void closeAdpfIfIdle() {
        boolean idle;
        synchronized (ADPF_LOCK) {
            idle = ACTIVE_SESSIONS.isEmpty();
            if (idle) {
                closeAdpfLocked();
            }
        }
        if (idle) {
            clearAllProgressStates();
            drainDeferredSlotCloses();
            drainDeferredBitmapRecycles();
        }
    }

    private static void closeAdpfLocked() {
        PerformanceHintManager.Session sess = adpfSession;
        adpfSession = null;
        if (sess != null) {
            try {
                sess.close();
            } catch (Throwable ignored) {
            }
        }
    }

    static long clampFramePeriod(long periodNanos) {
        if (periodNanos <= 0L) return DEFAULT_FRAME_PERIOD_NS;
        if (periodNanos < MIN_FRAME_PERIOD_NS) return MIN_FRAME_PERIOD_NS;
        if (periodNanos > MAX_FRAME_PERIOD_NS) return MAX_FRAME_PERIOD_NS;
        return periodNanos;
    }

    static long clampWorkDuration(long workNanos) {
        if (workNanos < MIN_WORK_REPORT_NS) return MIN_WORK_REPORT_NS;
        if (workNanos > MAX_WORK_REPORT_NS) return MAX_WORK_REPORT_NS;
        return workNanos;
    }

    /**
     * Debounces XSharedPreferences.hasFileChanged() stat() syscalls in Optimized mode (250 ms).
     * In Original 1.8 mode, always checks on every app launch.
     */
    public static boolean shouldCheckPrefs() {
        if (!optimized) return true;
        return shouldCheckPrefsAt(SystemClock.elapsedRealtime());
    }

    static boolean shouldCheckPrefsAt(long nowMs) {
        long prev = lastPrefsCheckMs;
        if (prev == 0L || nowMs < prev || (nowMs - prev) >= PREFS_DEBOUNCE_MS) {
            lastPrefsCheckMs = nowMs;
            return true;
        }
        return false;
    }

    static void resetPrefsDebounceForTest() {
        lastPrefsCheckMs = 0L;
        synchronized (CONFIG_LOCK) {
            configCached = false;
            cachedConfigObj = null;
            lastConfigRefreshMs = 0L;
        }
    }

    /**
     * Returns true when HookEntry can reuse the cached Config without re-running 11x reflective
     * SystemProperties.get() calls on the Launcher Main Thread.
     */
    public static boolean shouldUseCachedConfig(boolean fileChanged) {
        if (!optimized || fileChanged) return false;
        return shouldUseCachedConfigAt(fileChanged, SystemClock.elapsedRealtime());
    }

    static boolean shouldUseCachedConfigAt(boolean fileChanged, long nowMs) {
        if (!optimized || fileChanged || !configCached) return false;
        long prev = lastConfigRefreshMs;
        return prev > 0L && nowMs >= prev && (nowMs - prev) < CONFIG_CACHE_TTL_MS;
    }

    /** Returns the cached Config (honoring system-wide Animator duration scale toggle). */
    public static Object getCachedConfig() {
        try {
            if (!ValueAnimator.areAnimatorsEnabled()) {
                return null;
            }
        } catch (Throwable ignored) {
        }
        return cachedConfigObj;
    }

    /** Stores the freshly parsed Config into the 5 s Launcher Main Thread cache. */
    public static void putCachedConfig(Object config) {
        long now;
        try {
            now = SystemClock.elapsedRealtime();
        } catch (Throwable ignored) {
            now = 1L;
        }
        putCachedConfigAt(config, now);
    }

    static void putCachedConfigAt(Object config, long nowMs) {
        synchronized (CONFIG_LOCK) {
            cachedConfigObj = config;
            lastConfigRefreshMs = nowMs;
            configCached = true;
        }
    }

    /**
     * Extracts the Hardware Bitmap from ScreenCapture$ScreenshotHardwareBuffer and IMMEDIATELY
     * closes its Java HardwareBuffer wrappers (mHardwareBuffer & optional mGainmap) in Optimized
     * mode. Bitmap.wrapHardwareBuffer() holds its own native AHardwareBuffer refcount, so closing
     * the wrapper disarms CloseGuard and stops the 1.3 s NativeAlloc GC storm during rapid switching.
     */
    public static Bitmap extractBitmapAndClose(Object screenshotBuf, Method asBitmapMethod) throws Throwable {
        if (screenshotBuf == null || asBitmapMethod == null) return null;
        try {
            Object res = asBitmapMethod.invoke(screenshotBuf);
            return (res instanceof Bitmap) ? (Bitmap) res : null;
        } finally {
            closeScreenshotBuffer(screenshotBuf);
        }
    }

    /** Deterministically closes every HardwareBuffer field on ScreenshotHardwareBuffer (ScreenCapture & ScreenCaptureInternal). */
    public static void closeScreenshotBuffer(Object screenshotBuf) {
        if (!optimized || screenshotBuf == null) return;
        try {
            Class<?> cls = screenshotBuf.getClass();
            Method getHb = cachedGetHbMethod;
            Field[] fields = cachedShotBufFields;
            if (cachedShotBufClass != cls) {
                try {
                    getHb = cls.getMethod("getHardwareBuffer");
                } catch (Throwable ignored) {
                    getHb = null;
                }
                ArrayList<Field> found = new ArrayList<>(3);
                for (Class<?> c = cls; c != null && c != Object.class; c = c.getSuperclass()) {
                    for (Field f : c.getDeclaredFields()) {
                        if (java.lang.reflect.Modifier.isStatic(f.getModifiers())) continue;
                        Class<?> ft = f.getType();
                        String fn = f.getName();
                        if (ft == HardwareBuffer.class
                                || AutoCloseable.class.isAssignableFrom(ft)
                                || fn.contains("Gainmap")
                                || fn.contains("HardwareBuffer")) {
                            try {
                                f.setAccessible(true);
                                found.add(f);
                            } catch (Throwable ignored) {
                            }
                        }
                    }
                }
                fields = found.toArray(new Field[0]);
                cachedGetHbMethod = getHb;
                cachedShotBufFields = fields;
                cachedShotBufClass = cls;
            }
            if (getHb != null) {
                closeBufferObj(getHb.invoke(screenshotBuf));
            }
            if (fields != null) {
                for (Field f : fields) {
                    try {
                        closeBufferObj(f.get(screenshotBuf));
                    } catch (Throwable ignored) {
                    }
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static void closeBufferObj(Object obj) {
        if (obj == null) return;
        try {
            if (obj instanceof HardwareBuffer) {
                HardwareBuffer hb = (HardwareBuffer) obj;
                if (!hb.isClosed()) {
                    hb.close();
                }
            } else if (obj instanceof AutoCloseable) {
                ((AutoCloseable) obj).close();
            }
        } catch (Throwable ignored) {
        }
    }

    /**
     * Decides whether LayerCapture.take() can skip the 16x16 RenderThread hasContent() probe.
     * On normal app closes (!opening && !hasPrevious), the app is already live on screen so
     * skipping the double RenderThread round-trip eliminates the 20-60 ms Frame-0 stall.
     */
    public static boolean skipContentProbe(boolean seen, boolean opening, boolean hasPrevious) {
        if (seen) return true;
        return optimized && !opening && !hasPrevious;
    }

    /**
     * Prepares the ARGB_8888 icon picture for FlyingIcon.<init>.
     * In Optimized mode, caches up to 16 converted icons keyed by weak reference + generationId +
     * crop bounds, eliminating synchronous HARDWARE -> ARGB_8888 GPU readbacks on Launcher Main Thread
     * when switching rapidly back and forth between apps.
     */
    public static Bitmap prepareIconBitmap(Bitmap src, Rect srcRect) {
        int w = srcRect.width();
        int h = srcRect.height();
        boolean cacheable = optimized;
        if (cacheable) {
            try {
                if (src.isMutable() && src.getConfig() != Bitmap.Config.HARDWARE) {
                    cacheable = false;
                }
            } catch (Throwable ignored) {
                cacheable = false;
            }
        }
        if (!cacheable) {
            Bitmap dst = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            drawBitmapClean(dst, src, srcRect);
            return dst;
        }
        int genId = 0;
        try {
            genId = src.getGenerationId();
        } catch (Throwable ignored) {
        }
        synchronized (ICON_CACHE_LOCK) {
            Iterator<IconCacheEntry> it = ICON_CACHE.iterator();
            while (it.hasNext()) {
                IconCacheEntry e = it.next();
                Bitmap cachedSrc = e.srcRef.get();
                if (cachedSrc == null || e.picture.isRecycled()) {
                    it.remove();
                    continue;
                }
                if (cachedSrc == src
                        && e.genId == genId
                        && e.left == srcRect.left
                        && e.top == srcRect.top
                        && e.right == srcRect.right
                        && e.bottom == srcRect.bottom) {
                    it.remove();
                    ICON_CACHE.addFirst(e);
                    return e.picture;
                }
            }
        }
        Bitmap dst = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        drawBitmapClean(dst, src, srcRect);
        synchronized (ICON_CACHE_LOCK) {
            ICON_CACHE.addFirst(new IconCacheEntry(src, genId, srcRect, dst));
            while (ICON_CACHE.size() > MAX_ICON_CACHE) {
                ICON_CACHE.removeLast();
            }
        }
        return dst;
    }

    /**
     * Renders one Genie frame.
     * - Optimized mode (when page is a pooled Analytic shader): Single-Pass 2-triangle drawRect
     *   with exact analytic rounded-cubic SDF anti-aliasing, single-pass FlyingIcon compositing,
     *   opaque-icon page-fetch skipping, and tight per-slot SurfaceFlinger crop bounds.
     * - Original 1.8 mode (!optimized): Authentic upstream pipeline (live Math.cos/sin 98-vertex
     *   outline Path, 13-fetch loop shader, multi-pass concave drawPath + uncropped overlay).
     */
    public static void drawFrame(
            Canvas canvas,
            Sheet sheet,
            WindowGeometry geometry,
            RuntimeShader page,
            BitmapShader pageShader,
            Paint paint,
            Path outline,
            FlyingIcon icon,
            float opacity,
            float cover,
            float iconSize) {
        float top = sheet.getTop();
        float bottom = sheet.getBottom();
        float[] left = sheet.getLeft();
        float[] right = sheet.getRight();
        int width = geometry.getWidth();
        int height = geometry.getHeight();

        if (!optimized || !isAnalyticShader(page)) {
            recordCurrentSlotCrop(false, 0, 0, 0, 0);
            drawFrameOriginal(
                    canvas, sheet, width, height, page, pageShader, paint, outline, icon,
                    opacity, cover, iconSize);
            return;
        }

        // Exact analytical bounding box of cubic edges left(q) and right(q) on q in [0, 1]
        float minX = cubicMin(left);
        float maxX = cubicMax(right);
        float w = (float) width;
        float h = (float) height;

        float drawL = Math.max(0.0f, minX - 2.0f);
        float drawT = Math.max(0.0f, top - 2.0f);
        float drawR = Math.min(w, maxX + 2.0f);
        float drawB = Math.min(h, bottom + 2.0f);

        int cropL = Math.max(0, (int) Math.floor(minX - 4.0f));
        int cropT = Math.max(0, (int) Math.floor(top - 4.0f));
        int cropR = Math.min(width, (int) Math.ceil(maxX + 4.0f));
        int cropB = Math.min(height, (int) Math.ceil(bottom + 4.0f));
        boolean validCrop = (cropR > cropL && cropB > cropT);
        recordCurrentSlotCrop(validCrop, cropL, cropT, cropR, cropB);

        if (drawR <= drawL || drawB <= drawT) {
            return;
        }

        boolean drawIcon = (icon != null && cover > 0.0f);
        if (pageShader == null && !drawIcon) {
            return;
        }

        float spanH = Math.max(bottom - top, 1.0f);
        float invSpan = 1.0f / spanH;
        float topW = evalCubic(right, 0.0f) - evalCubic(left, 0.0f);
        float botW = evalCubic(right, 1.0f) - evalCubic(left, 1.0f);
        float radius = sheet.getRadius();
        float topR = Math.max(0.0f, Math.min(radius, Math.min(topW, spanH) * 0.5f));
        float botR = Math.max(0.0f, Math.min(radius, Math.min(botW, spanH) * 0.5f));
        float squeeze = sheet.getSqueeze();
        float b = 1.0f + squeeze;
        float hanging = sheet.getHanging() ? 1.0f : 0.0f;

        if (!drawIcon) {
            page.setInputShader("page", pageShader);
            page.setFloatUniform("size", w, h);
            page.setFloatUniform("geom", top, bottom, invSpan, hanging);
            page.setFloatUniform("rad", topR, botR, top + topR, bottom - botR);
            page.setFloatUniform("sq", b, b * b, 4.0f * squeeze, h * invSpan);
            page.setFloatUniform("left", left);
            page.setFloatUniform("right", right);
            paint.setShader(page);
            int alpha = Math.round(255.0f * opacity);
            if (alpha < 0) alpha = 0;
            else if (alpha > 255) alpha = 255;
            paint.setAlpha(alpha);
            canvas.drawRect(drawL, drawT, drawR, drawB, paint);
            return;
        }

        // Single-pass Page + FlyingIcon composite (zero Path, zero offscreen mask, zero fringe)
        float centerX = 0.5f * (evalCubic(left, 0.5f) + evalCubic(right, 0.5f));
        float centerY = 0.5f * (top + bottom);
        BitmapShader iconShader = icon.prepareShader$genie(centerX, centerY, iconSize);
        if (iconShader == null) {
            return;
        }
        int coverInt = (int) (255.0f * cover);
        if (coverInt < 0) coverInt = 0;
        else if (coverInt > 255) coverInt = 255;
        float c = coverInt / 255.0f;

        int bg = icon.getBackground$genie();
        float bgR = 0.0f;
        float bgG = 0.0f;
        float bgB = 0.0f;
        float bgA = 0.0f;
        if (bg != 0) {
            bgR = (((bg >>> 16) & 0xFF) / 255.0f) * c;
            bgG = (((bg >>> 8) & 0xFF) / 255.0f) * c;
            bgB = ((bg & 0xFF) / 255.0f) * c;
            bgA = c;
        }
        float pageOp = 0.0f;
        if (pageShader != null) {
            pageOp = opacity < 0.0f ? 0.0f : (opacity > 1.0f ? 1.0f : opacity);
        }

        RuntimeShader comp = getOrCreateIconShader();
        comp.setInputShader("page", pageShader != null ? pageShader : iconShader);
        comp.setInputShader("icon", iconShader);
        comp.setFloatUniform("size", w, h);
        comp.setFloatUniform("geom", top, bottom, invSpan, hanging);
        comp.setFloatUniform("rad", topR, botR, top + topR, bottom - botR);
        comp.setFloatUniform("sq", b, b * b, 4.0f * squeeze, h * invSpan);
        comp.setFloatUniform("left", left);
        comp.setFloatUniform("right", right);
        comp.setFloatUniform("iconBg", bgR, bgG, bgB, bgA);
        comp.setFloatUniform("iconFlags", c, pageOp);
        paint.setShader(comp);
        paint.setAlpha(255);
        canvas.drawRect(drawL, drawT, drawR, drawB, paint);
    }

    private static void drawFrameOriginal(
            Canvas canvas,
            Sheet sheet,
            int width,
            int height,
            RuntimeShader page,
            BitmapShader pageShader,
            Paint paint,
            Path outline,
            FlyingIcon icon,
            float opacity,
            float cover,
            float iconSize) {
        float top = sheet.getTop();
        float bottom = sheet.getBottom();
        float[] left = sheet.getLeft();
        float[] right = sheet.getRight();
        buildOutline(outline, top, bottom, sheet.getRadius(), left, right);
        if (pageShader != null) {
            page.setInputShader("page", pageShader);
            page.setFloatUniform("size", (float) width, (float) height);
            page.setFloatUniform("span", top, bottom);
            page.setFloatUniform("left", left);
            page.setFloatUniform("right", right);
            page.setFloatUniform("squeeze", sheet.getSqueeze());
            page.setFloatUniform("hanging", sheet.getHanging() ? 1.0f : 0.0f);
            paint.setShader(page);
            paint.setAlpha(Math.round(255.0f * opacity));
            canvas.drawPath(outline, paint);
        }
        if (icon != null) {
            float cx = 0.5f * (evalCubic(left, 0.5f) + evalCubic(right, 0.5f));
            float cy = 0.5f * (top + bottom);
            icon.draw(canvas, outline, cx, cy, iconSize, cover);
        }
    }

    /** Exact analytical minimum of cubic e(q) on q in [0, 1]. */
    static float cubicMin(float[] e) {
        float v0 = e[0];
        float v1 = e[0] + e[1] + e[2] + e[3];
        float mn = Math.min(v0, v1);
        float a = 3.0f * e[3];
        float b = 2.0f * e[2];
        float c = e[1];
        if (Math.abs(a) < 1.0e-6f) {
            if (Math.abs(b) > 1.0e-6f) {
                float q = -c / b;
                if (q > 0.0f && q < 1.0f) {
                    mn = Math.min(mn, evalCubic(e, q));
                }
            }
            return mn;
        }
        float disc = b * b - 4.0f * a * c;
        if (disc >= 0.0f) {
            float root = (float) Math.sqrt(disc);
            float inv2a = 0.5f / a;
            float q1 = (-b - root) * inv2a;
            if (q1 > 0.0f && q1 < 1.0f) {
                mn = Math.min(mn, evalCubic(e, q1));
            }
            float q2 = (-b + root) * inv2a;
            if (q2 > 0.0f && q2 < 1.0f) {
                mn = Math.min(mn, evalCubic(e, q2));
            }
        }
        return mn;
    }

    /** Exact analytical maximum of cubic e(q) on q in [0, 1]. */
    static float cubicMax(float[] e) {
        float v0 = e[0];
        float v1 = e[0] + e[1] + e[2] + e[3];
        float mx = Math.max(v0, v1);
        float a = 3.0f * e[3];
        float b = 2.0f * e[2];
        float c = e[1];
        if (Math.abs(a) < 1.0e-6f) {
            if (Math.abs(b) > 1.0e-6f) {
                float q = -c / b;
                if (q > 0.0f && q < 1.0f) {
                    mx = Math.max(mx, evalCubic(e, q));
                }
            }
            return mx;
        }
        float disc = b * b - 4.0f * a * c;
        if (disc >= 0.0f) {
            float root = (float) Math.sqrt(disc);
            float inv2a = 0.5f / a;
            float q1 = (-b - root) * inv2a;
            if (q1 > 0.0f && q1 < 1.0f) {
                mx = Math.max(mx, evalCubic(e, q1));
            }
            float q2 = (-b + root) * inv2a;
            if (q2 > 0.0f && q2 < 1.0f) {
                mx = Math.max(mx, evalCubic(e, q2));
            }
        }
        return mx;
    }

    /**
     * Exact CPU mirror of the analytic SDF in SHADER_ANALYTIC / SHADER_ANALYTIC_ICON (for unit tests
     * verifying geometric parity with buildOutline).
     */
    static float evalAnalyticSd(
            float px, float py, float top, float bottom, float radius, float[] left, float[] right) {
        float spanH = Math.max(bottom - top, 1.0f);
        float invSpan = 1.0f / spanH;
        float topW = evalCubic(right, 0.0f) - evalCubic(left, 0.0f);
        float botW = evalCubic(right, 1.0f) - evalCubic(left, 1.0f);
        float topR = Math.max(0.0f, Math.min(radius, Math.min(topW, spanH) * 0.5f));
        float botR = Math.max(0.0f, Math.min(radius, Math.min(botW, spanH) * 0.5f));
        float yTop = top + topR;
        float yBot = bottom - botR;

        float q0 = (py - top) * invSpan;
        if (q0 < 0.0f) q0 = 0.0f;
        else if (q0 > 1.0f) q0 = 1.0f;
        float l0 = evalCubic(left, q0);
        float r0 = evalCubic(right, q0);

        if (py < yTop) {
            float dy = yTop - py;
            float dx = Math.max((l0 + topR) - px, px - (r0 - topR));
            float cx = Math.max(dx, 0.0f);
            return topR - (float) Math.hypot(cx, dy);
        } else if (py > yBot) {
            float dy = py - yBot;
            float dx = Math.max((l0 + botR) - px, px - (r0 - botR));
            float cx = Math.max(dx, 0.0f);
            return botR - (float) Math.hypot(cx, dy);
        } else {
            float dlDy = (left[1] + q0 * (2.0f * left[2] + 3.0f * q0 * left[3])) * invSpan;
            float drDy = (right[1] + q0 * (2.0f * right[2] + 3.0f * q0 * right[3])) * invSpan;
            float sdL = (px - l0) / (float) Math.sqrt(1.0f + dlDy * dlDy);
            float sdR = (r0 - px) / (float) Math.sqrt(1.0f + drDy * drDy);
            return Math.min(Math.min(sdL, sdR), Math.min(py - top, bottom - py));
        }
    }

    /**
     * Builds the Genie outline Path. Uses precomputed cos/sin LUTs in Optimized mode (zero-GC)
     * and live Math.cos/sin evaluation in Original 1.8 mode — bit-exact identical vertices in both.
     */
    public static void buildOutline(
            Path path, float top, float bottom, float radius, float[] left, float[] right) {
        path.rewind();
        float h = bottom - top;
        float topW = evalCubic(right, 0.0f) - evalCubic(left, 0.0f);
        float botW = evalCubic(right, 1.0f) - evalCubic(left, 1.0f);
        float topR = Math.max(0.0f, Math.min(radius, Math.min(topW, h) * 0.5f));
        float botR = Math.max(0.0f, Math.min(radius, Math.min(botW, h) * 0.5f));
        float midSpan = h - topR - botR;
        float midStart = top + topR;
        boolean useLut = optimized;

        // Right edge: top -> bottom (sign = -1.0f, first point uses moveTo)
        for (int i = 0; i <= 48; i++) {
            float y;
            float inset;
            if (i <= 12) {
                float omc;
                float oms;
                if (useLut) {
                    omc = ONE_MINUS_COS[i];
                    oms = ONE_MINUS_SIN[i];
                } else {
                    double a = (i * 1.5707963267948966d) / 12.0d;
                    omc = (float) (1.0d - Math.cos(a));
                    oms = (float) (1.0d - Math.sin(a));
                }
                y = top + omc * topR;
                inset = topR * oms;
            } else if (i >= 36) {
                int k = 48 - i;
                float omc;
                float oms;
                if (useLut) {
                    omc = ONE_MINUS_COS[k];
                    oms = ONE_MINUS_SIN[k];
                } else {
                    double a = (k * 1.5707963267948966d) / 12.0d;
                    omc = (float) (1.0d - Math.cos(a));
                    oms = (float) (1.0d - Math.sin(a));
                }
                y = bottom - omc * botR;
                inset = botR * oms;
            } else {
                y = midStart + (midSpan * (i - 12)) / 24.0f;
                inset = 0.0f;
            }
            float q = (y - top) / h;
            if (q < 0.0f) q = 0.0f;
            else if (q > 1.0f) q = 1.0f;
            float x = evalCubic(right, q) - inset;
            if (i == 0) {
                path.moveTo(x, y);
            } else {
                path.lineTo(x, y);
            }
        }

        // Left edge: bottom -> top (sign = +1.0f)
        for (int j = 0; j <= 48; j++) {
            int i = 48 - j;
            float y;
            float inset;
            if (i <= 12) {
                float omc;
                float oms;
                if (useLut) {
                    omc = ONE_MINUS_COS[i];
                    oms = ONE_MINUS_SIN[i];
                } else {
                    double a = (i * 1.5707963267948966d) / 12.0d;
                    omc = (float) (1.0d - Math.cos(a));
                    oms = (float) (1.0d - Math.sin(a));
                }
                y = top + omc * topR;
                inset = topR * oms;
            } else if (i >= 36) {
                int k = 48 - i;
                float omc;
                float oms;
                if (useLut) {
                    omc = ONE_MINUS_COS[k];
                    oms = ONE_MINUS_SIN[k];
                } else {
                    double a = (k * 1.5707963267948966d) / 12.0d;
                    omc = (float) (1.0d - Math.cos(a));
                    oms = (float) (1.0d - Math.sin(a));
                }
                y = bottom - omc * botR;
                inset = botR * oms;
            } else {
                y = midStart + (midSpan * (i - 12)) / 24.0f;
                inset = 0.0f;
            }
            float q = (y - top) / h;
            if (q < 0.0f) q = 0.0f;
            else if (q > 1.0f) q = 1.0f;
            float x = evalCubic(left, q) + inset;
            path.lineTo(x, y);
        }

        path.close();
    }

    /** Evaluates cubic polynomial e[0] + q * (e[1] + q * (e[2] + q * e[3])) — exact match to Sheet.x(). */
    static float evalCubic(float[] e, float q) {
        return e[0] + q * (e[1] + q * (e[2] + q * e[3]));
    }

    /**
     * Draws a launcher icon Bitmap (which may be HARDWARE-backed) onto a software destination
     * Bitmap and deterministically recycles any temporary ARGB_8888 copy in finally.
     */
    public static void drawBitmapClean(Bitmap dst, Bitmap src, Rect srcRect) {
        Bitmap readable = src;
        try {
            if (src.getConfig() == Bitmap.Config.HARDWARE) {
                readable = src.copy(Bitmap.Config.ARGB_8888, false);
            }
            if (readable != null) {
                new Canvas(dst).drawBitmap(
                        readable, srcRect, new Rect(0, 0, dst.getWidth(), dst.getHeight()), null);
            }
        } finally {
            if (readable != src) {
                recycleQuietly(readable);
            }
        }
    }

    /** Waits on the dedicated presenter thread for the GPU render SyncFence to signal. */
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
     * Presents a completed HardwareBuffer to SurfaceFlinger with a null acquire fence and
     * atomically applies that exact Slot's tight crop Rect in Optimized mode (cutting HWC
     * memory bandwidth by 50-95%), or null full crop in Original 1.8 mode.
     */
    public static boolean presentBuffer(
            SurfaceControl.Transaction tx,
            SurfaceControl target,
            HardwareBuffer buffer,
            Consumer<SyncFence> releaseCallback,
            Object slot) {
        Rect crop = null;
        if (optimized && slot != null) {
            SlotState st = getSlotState(slot);
            if (st != null) {
                synchronized (SLOT_LOCK) {
                    if (st.hasCrop) {
                        if (st.crop == null) {
                            st.crop = new Rect(st.cropL, st.cropT, st.cropR, st.cropB);
                        } else {
                            st.crop.set(st.cropL, st.cropT, st.cropR, st.cropB);
                        }
                        crop = st.crop;
                    }
                }
            }
        }
        tx.setCrop(target, crop)
                .setDataSpace(target, DataSpace.DATASPACE_SRGB)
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
     * Checks whether a captured HardwareBuffer-backed Bitmap has opaque app content.
     * - Optimized mode: downscales the HARDWARE Bitmap on GPU into a reusable 16x16 HardwareBuffer
     *   (1 KB readback instead of ~8 MB — ~8,000x less memory bus traffic!) + single getPixels().
     * - Original 1.8 mode (or fallback): software ARGB_8888 copy with deterministic recycle.
     */
    public static boolean hasContent(Bitmap bitmap) {
        if (bitmap == null || bitmap.isRecycled()) return false;
        if (optimized && !probeFailed && bitmap.getConfig() == Bitmap.Config.HARDWARE) {
            Boolean gpuRes = probeHardwareBitmap16x16(bitmap);
            if (gpuRes != null) {
                return gpuRes.booleanValue();
            }
        }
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

    private static Boolean probeHardwareBitmap16x16(Bitmap hwBitmap) {
        synchronized (PROBE_LOCK) {
            if (probeFailed) return null;
            Bitmap small = null;
            try {
                if (probeRenderer == null) {
                    probeBuffer = HardwareBuffer.create(16, 16, HardwareBuffer.RGBA_8888, 1, 2816L);
                    probeNode = new RenderNode("Genie probe");
                    probeNode.setPosition(0, 0, 16, 16);
                    probeRenderer = new HardwareBufferRenderer(probeBuffer);
                    probeRenderer.setContentRoot(probeNode);
                    probeWrap = Bitmap.wrapHardwareBuffer(probeBuffer, null);
                    if (probeWrap == null) {
                        probeFailed = true;
                        return null;
                    }
                    probePaint = new Paint(Paint.FILTER_BITMAP_FLAG);
                    probeRect = new Rect(0, 0, 16, 16);
                    probePixels = new int[256];
                }

                RecordingCanvas rc = probeNode.beginRecording();
                try {
                    rc.drawColor(0, PorterDuff.Mode.CLEAR);
                    rc.drawBitmap(hwBitmap, null, probeRect, probePaint);
                } finally {
                    probeNode.endRecording();
                }

                CountDownLatch latch = new CountDownLatch(1);
                AtomicBoolean ok = new AtomicBoolean(false);
                probeRenderer.obtainRenderRequest().draw(Runnable::run, result -> {
                    try {
                        if (result != null && result.getStatus() == 0) {
                            SyncFence fence = result.getFence();
                            try {
                                ok.set(awaitFence(fence, Duration.ofMillis(120L)));
                            } finally {
                                closeQuietly(fence);
                            }
                        }
                    } finally {
                        latch.countDown();
                    }
                });

                if (!latch.await(150L, TimeUnit.MILLISECONDS) || !ok.get()) {
                    return null;
                }

                small = probeWrap.copy(Bitmap.Config.ARGB_8888, false);
                if (small == null) {
                    return null;
                }
                small.getPixels(probePixels, 0, 16, 0, 0, 16, 16);
                int opaque = 0;
                for (int i = 0; i < 256; i++) {
                    if ((probePixels[i] >>> 24) > 200) {
                        opaque++;
                        if (opaque > 128) {
                            return Boolean.TRUE;
                        }
                    }
                }
                return Boolean.FALSE;
            } catch (Throwable ignored) {
                probeFailed = true;
                return null;
            } finally {
                recycleQuietly(small);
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
     * Checks whether an opening Genie animation has completely flattened to the full-screen target
     * rectangle and SurfaceFlinger's underlying proxy is settled (Optimized mode only).
     */
    public static boolean isOpeningFlat(
            float progress, float openness, float cover, int drawn,
            WindowGeometry geometry, Sheet sheet) {
        if (!optimized || geometry == null || sheet == null) return false;
        return isOpeningFlat(
                progress, openness, cover, drawn,
                geometry.getWidth(), geometry.getHeight(),
                sheet.getTop(), sheet.getBottom(), sheet.getSqueeze(),
                sheet.getLeft(), sheet.getRight());
    }

    static boolean isOpeningFlat(
            float progress, float openness, float cover, int drawn,
            int width, int height, float top, float bottom, float squeeze,
            float[] left, float[] right) {
        if (!optimized) return false;
        if (drawn < 4 || progress < 0.994f || openness < 0.992f || cover > 0.01f) {
            return false;
        }
        if (width <= 0 || height <= 0 || left == null || right == null
                || left.length < 4 || right.length < 4) {
            return false;
        }
        if (Math.abs(squeeze) > 0.008f) return false;
        if (Math.abs(top) > 2.0f || Math.abs(bottom - (float) height) > 2.0f) return false;
        if (Math.abs(evalCubic(left, 0.0f)) > 2.0f
                || Math.abs(evalCubic(left, 0.5f)) > 2.0f
                || Math.abs(evalCubic(left, 1.0f)) > 2.0f) {
            return false;
        }
        float w = (float) width;
        if (Math.abs(evalCubic(right, 0.0f) - w) > 2.0f
                || Math.abs(evalCubic(right, 0.5f) - w) > 2.0f
                || Math.abs(evalCubic(right, 1.0f) - w) > 2.0f) {
            return false;
        }
        return true;
    }

    /**
     * Atomically swaps from Genie's warped overlay back to the real native-resolution holder
     * surface (live app + real crisp StatusBar) once opening has flattened.
     */
    public static void revealHolder(SurfaceControl holder, SurfaceControl overlay) {
        if (holder == null || overlay == null) return;
        try {
            SurfaceControl.Transaction tx = new SurfaceControl.Transaction();
            if (holder.isValid()) tx.setAlpha(holder, 1.0f);
            if (overlay.isValid()) tx.setAlpha(overlay, 0.0f);
            applyAndClose(tx);
        } catch (Throwable ignored) {
        }
    }

    /**
     * Decides whether GenieSession should issue an async SurfaceFlinger layer recapture on this tick.
     * - Original 1.8 mode (!optimized): exact upstream rule `recapture || (opening && ticks % 4 == 0)`.
     * - Optimized mode (optimized): cold-start retries at ticks 1 & 4 then every 6 ticks (cutting
     *   wasted transparent captures & RenderThread GPU readbacks by 33% during cold app starts);
     *   2 smart opening checkpoints after seen (ticks 14 & 28 while openness < 0.92f); zero extra
     *   captures while closing & seen.
     */
    public static boolean shouldRecapture(
            boolean recapture, boolean opening, boolean seen, int ticks, float openness) {
        if (!optimized) {
            return recapture || (opening && (ticks % 4) == 0);
        }
        if (seen) {
            if (recapture) return true;
            if (!opening) return false;
            return openness < 0.92f && (ticks == 14 || ticks == 28);
        }
        if (!opening) {
            return recapture && (ticks <= 1 || (ticks % 4) == 0);
        }
        if (ticks <= 1 || ticks == 4) {
            return true;
        }
        return ticks > 4 && ((ticks - 4) % 6) == 0;
    }

    /**
     * Presentation lookahead per animation session.
     * - Original 1.8 mode (!optimized): fixed 18 ms (0.018 s).
     * - Optimized mode (optimized): monotonic slew-limited lookahead synced to 60/90/120/144 Hz
     *   and ADPF target refresh period.
     */
    public static double lookaheadSeconds(Object session, Choreographer.FrameData data) {
        if (!optimized) return DEFAULT_AHEAD_SEC;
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
        if (!optimized || data == null) return DEFAULT_AHEAD_SEC;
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
                        updateAdpfTarget(targetPresent - preferredPresent);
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
        if (Double.isNaN(dOrZero(sec)) || Double.isInfinite(sec)) return DEFAULT_AHEAD_SEC;
        if (sec < MIN_AHEAD_SEC) return MIN_AHEAD_SEC;
        if (sec > MAX_AHEAD_SEC) return MAX_AHEAD_SEC;
        return sec;
    }

    private static double dOrZero(double v) {
        return v;
    }
}
