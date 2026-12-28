package io.github.genie.originos;

import android.content.Context;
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
 * Zero-visual-loss performance and anti-lag engine for OriginGenie (v1.8.8).
 *
 * Optimizations (both China & Global OriginOS 5/6/7 across Adreno & Mali GPUs):
 *  1. Android ADPF (PerformanceHintManager) hardware CPU/GPU boost active ONLY during the ~300 ms
 *     animation window, with automatic target refresh-period tracking (60/90/120/144 Hz).
 *  2. One-shot background AGSL shader & GPU PSO pipeline pre-warm 2 s after launcher startup so
 *     even the very first app launch has zero shader-compilation stutter.
 *  3. Dedicated CPU priority separation: render & presenter threads run at URGENT_DISPLAY (-8)
 *     while background layer capture runs at DEFAULT (0) so screenshots never preempt drawing.
 *  4. Zero-allocation, precomputed-LUT Sheet outline builder (bit-exact identical Path to upstream
 *     Sheet.outline(), eliminating ~200 boxed Float/lambda allocations & 52 trig calls per frame).
 *  5. Lean 2-tier scanline-adaptive AGSL warp shader (5 texture ops compiled, zero Mali register
 *     spilling) + safe presenter-thread SyncFence await + 2-frame GPU in-flight backpressure.
 *  6. Cold-start-throttled ScreenCapture recapture, monotonic LTPO lookahead, 400 ms prefs stat()
 *     debounce on the launcher main thread, and leak-free temporary Bitmap/Transaction cleanup.
 */
public final class GeniePerf {

    public static final double DEFAULT_AHEAD_SEC = 0.018d;
    private static final double MIN_AHEAD_SEC = 0.012d;
    private static final double MAX_AHEAD_SEC = 0.032d;
    private static final double MAX_SLEW_SEC = 0.0005d;

    private static final long PREFS_DEBOUNCE_MS = 400L;
    private static final long ADPF_IDLE_CLOSE_MS = 250L;
    private static final long DEFAULT_FRAME_PERIOD_NS = 8_333_333L; // 120 Hz
    private static final long MIN_FRAME_PERIOD_NS = 6_000_000L;     // ~166 Hz
    private static final long MAX_FRAME_PERIOD_NS = 17_000_000L;    // ~59 Hz
    private static final long MIN_WORK_REPORT_NS = 500_000L;
    private static final long MAX_WORK_REPORT_NS = 100_000_000L;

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

    // ADPF + Worker Thread + Prewarm state
    private static final Object ADPF_LOCK = new Object();
    private static final Set<Object> ACTIVE_SESSIONS = Collections.newSetFromMap(new IdentityHashMap<>());
    private static final AtomicBoolean PREWARM_SCHEDULED = new AtomicBoolean(false);
    private static volatile PerformanceHintManager hintManager;
    private static volatile PerformanceHintManager.Session adpfSession;
    private static volatile long adpfTargetNanos = DEFAULT_FRAME_PERIOD_NS;
    private static volatile int renderTid;
    private static volatile int presenterTid;
    private static volatile Handler renderHandler;
    private static volatile long lastSubmitNanos;
    private static volatile long lastPrefsCheckMs;

    private static final Runnable ADPF_IDLE_CLOSE = GeniePerf::closeAdpfIfIdle;

    private GeniePerf() {}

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
                    prewarmShaderPipeline();
                } catch (Throwable ignored) {
                }
            }, "genie-warmup");
            t.setDaemon(true);
            t.start();
        } catch (Throwable ignored) {
        }
    }

    /**
     * Compiles and caches the AGSL RuntimeShader and its GPU PSO pipeline offscreen on a tiny
     * 16x16 HardwareBuffer, then frees all native resources immediately.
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
     * Starts an URGENT_DISPLAY (-8) HandlerThread for Genie rendering or presentation and records
     * its native kernel TID for Android ADPF PerformanceHintManager boosting.
     */
    public static Handler startWorker(String name, boolean isRender) {
        HandlerThread ht = new HandlerThread(name, Process.THREAD_PRIORITY_URGENT_DISPLAY);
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
     * Starts the background SurfaceFlinger layer-capture HandlerThread at DEFAULT (0) priority so
     * screenshot probing never preempts URGENT_DISPLAY (-8) rendering/presentation on big cores.
     */
    public static Handler startCaptureWorker() {
        HandlerThread ht = new HandlerThread("genie-capture", Process.THREAD_PRIORITY_DEFAULT);
        ht.start();
        return new Handler(ht.getLooper());
    }

    /** Marks the start of an active Genie animation and activates ADPF CPU/GPU boosting. */
    public static void onAnimationBegin(Object session) {
        if (session == null) return;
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

    /** Records the submission timestamp before HardwareBufferRenderer.draw() for real GPU timing. */
    public static void markFrameSubmit() {
        lastSubmitNanos = System.nanoTime();
    }

    /** Reports actual end-to-end CPU+GPU frame duration to ADPF right after fence completion. */
    public static void reportGpuFrameDone() {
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
        if (adpfSession != null) return;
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
                // Prime initial frame so EAS boosts clocks immediately on frame 1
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
     * Debounces XSharedPreferences.hasFileChanged() stat() syscalls on the launcher main thread.
     * Rapid back-to-back icon taps within 400 ms skip redundant disk stat(), while switching back
     * from Settings always refreshes immediately.
     */
    public static boolean shouldCheckPrefs() {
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
     * Builds the Genie outline Path directly with zero boxed Float/lambda allocations and
     * precomputed cos/sin tables. Bit-exact identical vertex coordinates to upstream Sheet.outline().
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

        // Right edge: top -> bottom (sign = -1.0f, first point uses moveTo)
        for (int i = 0; i <= 48; i++) {
            float y;
            float inset;
            if (i <= 12) {
                y = top + ONE_MINUS_COS[i] * topR;
                inset = topR * ONE_MINUS_SIN[i];
            } else if (i >= 36) {
                int k = 48 - i;
                y = bottom - ONE_MINUS_COS[k] * botR;
                inset = botR * ONE_MINUS_SIN[k];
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
                y = top + ONE_MINUS_COS[i] * topR;
                inset = topR * ONE_MINUS_SIN[i];
            } else if (i >= 36) {
                int k = 48 - i;
                y = bottom - ONE_MINUS_COS[k] * botR;
                inset = botR * ONE_MINUS_SIN[k];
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
     * Checks whether an opening Genie animation has completely flattened to the full-screen target
     * rectangle and SurfaceFlinger's underlying proxy is settled, so GenieSession can seamlessly
     * hand off to the 100% native-resolution live app window & real StatusBar (still 100%
     * reversible if the user swipes home during the animation tail).
     */
    public static boolean isOpeningFlat(
            float progress, float openness, float cover, int drawn,
            WindowGeometry geometry, Sheet sheet) {
        if (geometry == null || sheet == null) return false;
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
     * - When content is already visible (seen == true):
     *   - Always recaptures immediately if recapture == true (leash adopted mid-animation).
     *   - Never recaptures while closing an app.
     *   - While opening, keeps refreshing smoothly every 6 ticks (~50 ms @ 120 Hz) without freezing
     *     at openness > 0.80 so OriginOS 6's app StatusBar fade-in (0->1 over ~350 ms) and
     *     splash->UI transitions stay live until seamless native handoff.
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
     * Monotonic, slew-limited presentation lookahead per animation session.
     * Also keeps the active ADPF PerformanceHintManager session synced with the live display
     * refresh period (60/90/120/144 Hz).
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
        if (Double.isNaN(sec) || Double.isInfinite(sec)) return DEFAULT_AHEAD_SEC;
        if (sec < MIN_AHEAD_SEC) return MIN_AHEAD_SEC;
        if (sec > MAX_AHEAD_SEC) return MAX_AHEAD_SEC;
        return sec;
    }
}
