package io.github.genie.originos;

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

import java.lang.ref.WeakReference;
import java.time.Duration;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * Dual-mode performance engine for OriginGenie (v1.9.0):
 * supports live A/B switching between the authentic original OriginGenie 1.8 engine
 * ("Unoptimized") and Smooth Engine v1.9.0 ("Optimized", default) with zero launcher restart.
 *
 * Optimized mode includes:
 *  1. Android ADPF (PerformanceHintManager) CPU/GPU boost active ONLY during the ~300 ms
 *     animation window, synced to live 60/90/120/144 Hz refresh periods.
 *  2. One-shot background AGSL shader & GPU PSO pre-warm 2 s after launcher startup.
 *  3. CPU thread priority separation (-8 render/presenter vs 0 capture; -4/-4/-4 when unoptimized).
 *  4. Zero-GC precomputed-LUT Sheet outline builder (vs live Math.cos/sin in unoptimized mode).
 *  5. Lean 2-tier 5-fetch AGSL warp shader (vs original 1.8 4-iter 13-fetch loop shader).
 *  6. 2-frame GPU in-flight backpressure & 15s / 3-slot warm VRAM pool (vs 5 / 5s / 5-slot).
 *  7. Cold-start-throttled ScreenCapture recapture + monotonic LTPO lookahead + 250 ms prefs
 *     stat() debounce + seamless reversible native StatusBar handoff once opening settles.
 */
public final class GeniePerf {

    public static final String PREF_KEY_OPTIMIZED = "engine_optimized";

    public static final double DEFAULT_AHEAD_SEC = 0.018d;
    private static final double MIN_AHEAD_SEC = 0.012d;
    private static final double MAX_AHEAD_SEC = 0.032d;
    private static final double MAX_SLEW_SEC = 0.0005d;

    private static final long PREFS_DEBOUNCE_MS = 250L;
    private static final long ADPF_IDLE_CLOSE_MS = 250L;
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

    /** Lean 2-tier scanline-adaptive AGSL shader (5 texture ops, zero Mali register spilling). */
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

    // Live A/B engine mode flag (true = Optimized Smooth Engine, false = Original 1.8 engine)
    private static volatile boolean optimized = true;

    // ADPF + Worker Thread + Prewarm state
    private static final Object ADPF_LOCK = new Object();
    private static final Set<Object> ACTIVE_SESSIONS = Collections.newSetFromMap(new IdentityHashMap<>());
    private static final AtomicBoolean PREWARM_SCHEDULED = new AtomicBoolean(false);
    private static volatile PerformanceHintManager hintManager;
    private static volatile PerformanceHintManager.Session adpfSession;
    private static volatile long adpfTargetNanos = DEFAULT_FRAME_PERIOD_NS;
    private static volatile int renderTid;
    private static volatile int presenterTid;
    private static volatile int captureTid;
    private static volatile Handler renderHandler;
    private static volatile long lastSubmitNanos;
    private static volatile long lastPrefsCheckMs;

    private static final Runnable ADPF_IDLE_CLOSE = GeniePerf::closeAdpfIfIdle;

    private GeniePerf() {}

    /** Returns true when Smooth Engine optimizations are active; false for authentic original 1.8 mode. */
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
            synchronized (ADPF_LOCK) {
                Handler rh = renderHandler;
                if (rh != null) {
                    rh.removeCallbacks(ADPF_IDLE_CLOSE);
                }
                closeAdpfLocked();
            }
        }
    }

    private static void applyWorkerPriorities(boolean enabled) {
        int drawPrio = enabled ? Process.THREAD_PRIORITY_URGENT_DISPLAY : Process.THREAD_PRIORITY_DISPLAY;
        int capPrio = enabled ? Process.THREAD_PRIORITY_DEFAULT : Process.THREAD_PRIORITY_DISPLAY;
        setTidPriorityQuietly(renderTid, drawPrio);
        setTidPriorityQuietly(presenterTid, drawPrio);
        setTidPriorityQuietly(captureTid, capPrio);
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
        return optimized ? SHADER : ORIGINAL_SHADER;
    }

    /** Creates the Genie warp RuntimeShader matching the active engine mode (Optimized vs Original 1.8). */
    public static RuntimeShader createPageShader() {
        return new RuntimeShader(activeShaderSource());
    }

    /** GPU in-flight frame cap: 2 in Optimized mode, 5 (unlimited) in Original 1.8 mode. */
    public static int maxInFlightFrames() {
        return optimized ? 2 : 5;
    }

    /** Warm VRAM pool spare slot cap: 3 in Optimized mode, 5 in Original 1.8 mode. */
    public static int poolMaxSpare() {
        return optimized ? 3 : 5;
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
     * pre-warm so the very first app launch after launcher startup has zero PSO compile stutter.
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
     * Compiles and caches the optimized AGSL RuntimeShader and its GPU PSO pipeline offscreen
     * on a tiny 16x16 HardwareBuffer, then frees all native resources immediately.
     */
    private static void prewarmShaderPipeline() {
        Bitmap bmp = null;
        HardwareBuffer hb = null;
        HardwareBufferRenderer renderer = null;
        RenderNode node = null;
        try {
            RuntimeShader rs = new RuntimeShader(SHADER);
            bmp = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888);
            bmp.eraseColor(0xFF4080FF);
            BitmapShader bs = new BitmapShader(bmp, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
            rs.setInputShader("page", bs);
            rs.setFloatUniform("size", 16.0f, 16.0f);
            rs.setFloatUniform("span", 0.0f, 16.0f);
            rs.setFloatUniform("left", new float[]{0.0f, 0.0f, 0.0f, 0.0f});
            rs.setFloatUniform("right", new float[]{16.0f, 0.0f, 0.0f, 0.0f});
            rs.setFloatUniform("squeeze", 0.0f);
            rs.setFloatUniform("hanging", 0.0f);

            hb = HardwareBuffer.create(16, 16, HardwareBuffer.RGBA_8888, 1, 2816L);
            node = new RenderNode("Genie warmup");
            node.setPosition(0, 0, 16, 16);
            Paint paint = new Paint(3);
            paint.setShader(rs);

            RecordingCanvas canvas = node.beginRecording();
            try {
                canvas.drawColor(0, PorterDuff.Mode.CLEAR);
                // Warm Tier 1 (rate < 1.85)
                canvas.drawRect(0.0f, 0.0f, 16.0f, 16.0f, paint);
                // Warm Tier 2 (rate >= 1.85)
                rs.setFloatUniform("right", new float[]{4.0f, 0.0f, 0.0f, 0.0f});
                canvas.drawRect(0.0f, 0.0f, 4.0f, 16.0f, paint);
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
     * Starts a HandlerThread for Genie rendering or presentation (-8 in Optimized mode, -4 in
     * Original 1.8 mode) and records its native kernel TID for live mode/ADPF control.
     */
    public static Handler startWorker(String name, boolean isRender) {
        int prio = optimized ? Process.THREAD_PRIORITY_URGENT_DISPLAY : Process.THREAD_PRIORITY_DISPLAY;
        HandlerThread ht = new HandlerThread(name, prio);
        ht.start();
        Handler h = new Handler(ht.getLooper());
        int tid = ht.getThreadId();
        if (isRender) {
            renderTid = tid;
            renderHandler = h;
        } else {
            presenterTid = tid;
        }
        return h;
    }

    /**
     * Starts the background SurfaceFlinger layer-capture HandlerThread (0 in Optimized mode so it
     * never preempts rendering/presenting; -4 in Original 1.8 mode).
     */
    public static Handler startCaptureWorker() {
        int prio = optimized ? Process.THREAD_PRIORITY_DEFAULT : Process.THREAD_PRIORITY_DISPLAY;
        HandlerThread ht = new HandlerThread("genie-capture", prio);
        ht.start();
        captureTid = ht.getThreadId();
        return new Handler(ht.getLooper());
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
    }

    /** Marks the end of a Genie animation and schedules idle ADPF teardown (zero idle battery). */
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
                }
            }
        }
    }

    /** Records the submission timestamp before HardwareBufferRenderer.draw() in Optimized mode. */
    public static void markFrameSubmit() {
        if (!optimized) return;
        lastSubmitNanos = System.nanoTime();
    }

    /** Reports actual end-to-end CPU+GPU frame duration to ADPF right after fence completion. */
    public static void reportGpuFrameDone() {
        if (!optimized) return;
        long start = lastSubmitNanos;
        if (start <= 0L) return;
        PerformanceHintManager.Session sess = adpfSession;
        if (sess == null) return;
        long elapsed = System.nanoTime() - start;
        long clamped = clampWorkDuration(elapsed);
        try {
            sess.reportActualWorkDuration(clamped);
        } catch (Throwable ignored) {
        }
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
        int[] tids;
        if (rTid > 0 && pTid > 0 && rTid != pTid) {
            tids = new int[]{rTid, pTid};
        } else if (rTid > 0) {
            tids = new int[]{rTid};
        } else if (pTid > 0) {
            tids = new int[]{pTid};
        } else {
            return;
        }
        try {
            long target = clampFramePeriod(adpfTargetNanos);
            PerformanceHintManager.Session sess = mgr.createHintSession(tids, target);
            if (sess != null) {
                adpfSession = sess;
                sess.reportActualWorkDuration(target);
            }
        } catch (Throwable ignored) {
        }
    }

    private static void closeAdpfIfIdle() {
        synchronized (ADPF_LOCK) {
            if (ACTIVE_SESSIONS.isEmpty()) {
                closeAdpfLocked();
            }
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

    /** Presents a completed HardwareBuffer to SurfaceFlinger with a null acquire fence. */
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
     * leaking temporary software copies.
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
     * - Optimized mode (optimized): cold-start throttled every 4 ticks when !seen; smooth every-6-tick
     *   refresh while opening & seen; zero extra captures while closing & seen.
     */
    public static boolean shouldRecapture(
            boolean recapture, boolean opening, boolean seen, int ticks, float openness) {
        if (!optimized) {
            return recapture || (opening && (ticks % 4) == 0);
        }
        if (seen) {
            if (recapture) return true;
            if (!opening) return false;
            return ticks > 0 && (ticks % 6) == 0;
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
