package io.github.genie.originos;

import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.ColorSpace;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.SurfaceTexture;
import android.hardware.DataSpace;
import android.hardware.HardwareBuffer;
import android.hardware.SyncFence;
import android.media.Image;
import android.media.ImageReader;
import android.opengl.EGL14;
import android.opengl.EGLConfig;
import android.opengl.EGLContext;
import android.opengl.EGLDisplay;
import android.opengl.EGLExt;
import android.opengl.EGLSurface;
import android.opengl.GLES11Ext;
import android.opengl.GLES30;
import android.opengl.GLUtils;
import android.os.Handler;
import android.os.Looper;
import android.view.Surface;
import android.view.SurfaceControl;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.time.Duration;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import kotlin.jvm.functions.Function1;

/**
 * Draws the genie with an OpenGL context of its own on the genie thread.
 *
 * Upstream hands every picture to the launcher's RenderThread, which also draws the launcher itself.
 * Right after an app is opened or closed the launcher draws its own window for tens of milliseconds,
 * and the genie pictures queue behind it. Here nothing is handed to that thread: the picture is drawn
 * by the genie thread's own context into an ImageReader's buffers, and the presenter thread puts them
 * on the overlay layer exactly as before. The picture is the one of the original 1.8: native size,
 * the warp of Sheet.SHADER with its eight samples, and page, icon background and icon laid over
 * each other one after the other. Only the outline is computed per pixel instead of as a Path.
 *
 * Any failure switches this renderer off for good and FramePool draws as before.
 */
public final class GenieGl {

    /** With this many pictures still being drawn a tick is skipped instead of queueing up behind them. */
    private static final int MAX_UNFINISHED = 3;
    /** Buffers the consumer may hold at once; sized for full 40 ms invalid-fence rest even at 144 Hz. */
    private static final int MAX_IMAGES = 14;
    /** With this many pictures not yet given back no further one is drawn, so nothing ever blocks. */
    private static final int MAX_OUTSTANDING = MAX_IMAGES - 3;
    /** Upstream 1.8 scanout safety rest when SurfaceFlinger returns an invalid release SyncFence. */
    static final long INVALID_FENCE_REST_MS = 40L;
    /** Maximum time the presenter thread waits for the GPU acquire fence before dropping a frame. */
    private static final Duration PATIENCE = Duration.ofMillis(100L);
    /** A layer that was removed should give its buffer back by itself; after this long it is taken. */
    private static final long CLOSED_POOL_GRACE_MS = 2_000L;

    private static final int PAGE_TEXTURES = 4;
    private static final int ICON_TEXTURES = 4;

    private static final String VERTEX =
            "#version 300 es\n"
            + "void main() {\n"
            + "    vec2 p = vec2(float((gl_VertexID << 1) & 2), float(gl_VertexID & 2));\n"
            + "    gl_Position = vec4(p * 2.0 - 1.0, 0.0, 1.0);\n"
            + "}\n";

    static final String FRAGMENT =
            "#version 300 es\n"
            + "#extension GL_OES_EGL_image_external_essl3 : require\n"
            + "precision highp float;\n"
            + "uniform highp samplerExternalOES uPage;\n"
            + "uniform highp sampler2D uIcon;\n"
            + "uniform highp sampler2D uRows;\n"
            + "uniform vec2 uTexels;\n"
            + "uniform vec2 uTexX;\n"
            + "uniform vec3 uPx;\n"
            + "uniform vec4 geom;\n"
            + "uniform vec4 rad;\n"

            + "uniform vec4 iconBg;\n"
            + "uniform vec4 iconRect;\n"
            + "uniform vec2 iconFlags;\n"
            + "out vec4 color;\n"
            // The original takes eight nearest-texel samples per pixel, two across and four down, in at()
            // of Sheet.SHADER. Everything about the warp depends on the row alone, so the table holds, per
            // row of the output: left and right edge with their slopes, and the texel row of each of the
            // four sample rows. Where the eight texels lie in one 2x2 block, which is nearly everywhere
            // unless the page is squeezed, one bilinear read with the matching weights gives their
            // average; elsewhere all eight are read.
            + "const vec4 DOWN = vec4(-0.375, -0.125, 0.125, 0.375);\n"
            + "vec4 nearest(float x, float y) { return texture(uPage, (vec2(x, y) + 0.5) / uTexels); }\n"
            + "vec4 page(float px, vec4 edges, vec4 rows) {\n"
            + "    vec4 l = edges.x + edges.z * DOWN * uPx.y;\n"
            + "    vec4 invW = 1.0 / max(edges.y + edges.w * DOWN * uPx.y - l, vec4(1.0));\n"
            + "    vec4 last = vec4(uTexels.x - 1.0);\n"
            + "    vec4 a = clamp(floor(clamp((px - 0.25 * uPx.x - l) * invW, 0.0, 1.0) * uTexX.x + uTexX.y), vec4(0.0), last);\n"
            + "    vec4 b = clamp(floor(clamp((px + 0.25 * uPx.x - l) * invW, 0.0, 1.0) * uTexX.x + uTexX.y), vec4(0.0), last);\n"
            + "    vec4 least = min(a, b);\n"
            + "    vec4 most = max(a, b);\n"
            + "    vec2 lo = vec2(min(min(least.x, least.y), min(least.z, least.w)), min(min(rows.x, rows.y), min(rows.z, rows.w)));\n"
            + "    vec2 hi = vec2(max(max(most.x, most.y), max(most.z, most.w)), max(max(rows.x, rows.y), max(rows.z, rows.w)));\n"
            + "    if (all(lessThanEqual(hi - lo, vec2(1.0)))) {\n"
            + "        vec2 share = vec2(dot(a + b, vec4(0.125)), dot(rows, vec4(0.25))) - lo;\n"
            + "        return texture(uPage, (lo + 0.5 + share) / uTexels);\n"
            + "    }\n"
            + "    return (nearest(a.x, rows.x) + nearest(b.x, rows.x) + nearest(a.y, rows.y) + nearest(b.y, rows.y)\n"
            + "            + nearest(a.z, rows.z) + nearest(b.z, rows.z) + nearest(a.w, rows.w) + nearest(b.w, rows.w)) * 0.125;\n"
            + "}\n"
            + "void main() {\n"
            + "    vec2 p = vec2(gl_FragCoord.x * uPx.x, (uPx.z - gl_FragCoord.y) * uPx.y);\n"
            + "    int line = int(uPx.z - gl_FragCoord.y);\n"
            + "    vec4 edges = texelFetch(uRows, ivec2(0, line), 0);\n"
            + "    vec4 more = texelFetch(uRows, ivec2(2, line), 0);\n"
            + "    float l0 = edges.x;\n"
            + "    float r0 = edges.y;\n"
            + "    float sd;\n"
            + "    if (p.y < rad.z) {\n"
            + "        float dy = rad.z - p.y;\n"
            + "        float dx = max((l0 + rad.x) - p.x, p.x - (r0 - rad.x));\n"
            + "        sd = rad.x - length(vec2(max(dx, 0.0), dy));\n"
            + "    } else if (p.y > rad.w) {\n"
            + "        float dy = p.y - rad.w;\n"
            + "        float dx = max((l0 + rad.y) - p.x, p.x - (r0 - rad.y));\n"
            + "        sd = rad.y - length(vec2(max(dx, 0.0), dy));\n"
            + "    } else {\n"
            + "        sd = min((p.x - l0) * more.x, (r0 - p.x) * more.y);\n"
            + "        sd = min(sd, min(p.y - geom.x, geom.y - p.y));\n"
            + "    }\n"
            + "    float cov = clamp(sd / uPx.x + 0.5, 0.0, 1.0);\n"
            + "    if (cov <= 0.0) { color = vec4(0.0); return; }\n"
            + "    vec4 outCol = vec4(0.0);\n"
            + "    if (iconFlags.y > 0.0 && (iconBg.a < 0.999 || cov < 1.0)) {\n"
            + "        outCol = page(p.x, edges, texelFetch(uRows, ivec2(1, line), 0)) * (iconFlags.y * cov);\n"
            + "    }\n"
            + "    if (iconBg.a > 0.0) {\n"
            + "        vec4 bg = iconBg * cov;\n"
            + "        outCol = bg + outCol * (1.0 - bg.a);\n"
            + "    }\n"
            + "    if (iconFlags.x > 0.0) {\n"
            + "        vec4 ic = texture(uIcon, (p - iconRect.xy) * iconRect.zw) * (iconFlags.x * cov);\n"
            + "        outCol = ic + outCol * (1.0 - ic.a);\n"
            + "    }\n"
            + "    color = outCol;\n"
            + "}\n";

    /** One genie picture as GeniePerf.drawFrame describes it, in window pixels. */
    static final class Frame {
        boolean filled;
        float width;
        float height;
        float top;
        float bottom;
        final float[] left = new float[4];
        final float[] right = new float[4];
        float topRadius;
        float bottomRadius;
        float squeeze;
        boolean hanging;
        Bitmap page;
        float pageAlpha;
        Object iconKey;
        Bitmap icon;
        float iconAlpha;
        int iconBackground;
        float iconX;
        float iconY;
        float iconW;
        float iconH;

        void clear() {
            filled = false;
            page = null;
            icon = null;
            iconKey = null;
            pageAlpha = 0.0f;
            iconAlpha = 0.0f;
            iconBackground = 0;
        }
    }

    /** What is kept for one FramePool, that is for one animation's overlay layer. */
    private static final class Pool {
        SurfaceControl target;
        int width;
        int height;
        Handler presenter;
        Output output;
        volatile boolean closed;
        final AtomicInteger presenting = new AtomicInteger();
        final ArrayList<Held> held = new ArrayList<>();
    }

    /** A buffer that is on its way to the screen or on it. */
    private static final class Held {
        final Image image;
        final Output output;
        final Pool pool;
        private final AtomicBoolean done = new AtomicBoolean();

        Held(Image image, Output output, Pool pool) {
            this.image = image;
            this.output = output;
            this.pool = pool;
        }

        void release(SyncFence released) {
            if (!done.compareAndSet(false, true)) {
                GeniePerf.closeQuietly(released);
                return;
            }
            GeniePerf.noteReleaseFence(released);
            boolean invalidFence = released != null && !released.isValid();
            if (invalidFence) {
                GeniePerf.closeQuietly(released);
                Handler presenter = pool.presenter;
                if (presenter != null && presenter.postDelayed(this::finishRelease, INVALID_FENCE_REST_MS)) {
                    return;
                }
                finishRelease();
                return;
            }
            try {
                if (released != null) image.setFence(released);
            } catch (Throwable ignored) {
            }
            GeniePerf.closeQuietly(released);
            finishRelease();
        }

        private void finishRelease() {
            image.close();
            output.outstanding.decrementAndGet();
            synchronized (pool.held) {
                pool.held.remove(this);
            }
        }
    }

    /** What the presenter thread needs to show a picture. */
    private static final class Pending {
        Pool pool;
        long vsync;
        long submitted;
        Function1<SurfaceControl.Transaction, Boolean> with;
        final Rect crop = new Rect();
        boolean hasCrop;
        /** Covers half of the screen or more: its drawing time says whether the GPU keeps up. */
        boolean large;
        float scaleX;
        float scaleY;
        int dataSpace;
    }

    private static final class Output {
        int width;
        int height;
        Handler presenter;
        ImageReader reader;
        EGLSurface surface = EGL14.EGL_NO_SURFACE;
        final ConcurrentHashMap<Long, Pending> pending = new ConcurrentHashMap<>();
        final AtomicInteger outstanding = new AtomicInteger();
        /** The animation that draws into it; a queue shared by two could drop the other one's picture. */
        Pool owner;
    }

    private static final class PageTexture {
        int id;
        SurfaceTexture texture;
        Surface surface;
        final float[] matrix = new float[16];
        int width;
        int height;
    }

    private static volatile boolean failed;
    /** The GPU did not keep up at full size: from the next animation on, pictures are drawn smaller. */
    private static volatile boolean smaller;
    private static final AtomicInteger SLOW = new AtomicInteger();
    private static final int SLOW_LIMIT = 60;
    private static final float SMALLER = 0.75f;
    private static final int SMALLER_ABOVE = 720;
    private static volatile Thread recording;
    private static final Frame FRAME = new Frame();
    private static final Map<BitmapShader, Bitmap> SHADER_BITMAPS = new WeakHashMap<>();
    private static final IdentityHashMap<Object, Pool> POOLS = new IdentityHashMap<>();
    private static Canvas blank;

    // Everything below belongs to the genie thread
    private static Handler handler;
    private static EGLDisplay display;
    private static EGLConfig config;
    private static EGLContext context;
    private static int program;
    private static int uTexels;
    private static int uTexX;
    /** Width of the row table in texels, four floats each. */
    private static final int ROW_TEXELS = 3;
    /** Used in turn, so that a table is never written while the GPU may still read it. */
    private static final int[] rowTextures = new int[3];
    private static int rowTurn;
    private static int rowTextureHeight;
    private static FloatBuffer rows;
    private static float[] rowValues;
    private static int uPx;
    private static int uGeom;
    private static int uRad;
    private static int uIconBg;
    private static int uIconRect;
    private static int uIconFlags;
    private static int blankIcon;
    private static final ArrayList<Output> OUTPUTS = new ArrayList<>();
    /** More animations at once than this share the newest output. */
    private static final int MAX_OUTPUTS = 3;
    private static long frameId;
    private static final LinkedHashMap<Bitmap, PageTexture> PAGES = new LinkedHashMap<>(8, 0.75f, true);
    private static final LinkedHashMap<Object, Integer> ICONS = new LinkedHashMap<>(8, 0.75f, true);
    private static boolean iconsInP3;
    private static Method attachBuffer;
    private static boolean spaceLogged;

    private static Field targetField;
    private static Field widthField;
    private static Field heightField;
    private static Field presenterField;

    private static final Runnable IDLE_RELEASE = GenieGl::releaseIdle;

    private GenieGl() {
    }

    /** Remembers which picture a BitmapShader of GenieSession shows. */
    public static void noteShader(BitmapShader shader, Bitmap bitmap) {
        if (shader == null || bitmap == null) return;
        synchronized (SHADER_BITMAPS) {
            SHADER_BITMAPS.put(shader, bitmap);
        }
    }

    /** Sets up context and shader ahead of the first animation. Posted to the genie thread. */
    public static void prepare(Handler genie) {
        if (genie == null) return;
        genie.post(() -> {
            if (failed || !GeniePerf.isOptimized()) return;
            try {
                handler = genie;
                ensureContext();
            } catch (Throwable t) {
                fail(t);
            }
        });
    }

    /**
     * Makes the output of the display's size at launcher start and draws into it once, so that the
     * driver has built everything before the first animation asks for it.
     */
    public static void warm(Handler genie, Handler presenter, int width, int height) {
        if (genie == null || presenter == null || width <= 0 || height <= 0) return;
        genie.post(() -> {
            if (failed || !GeniePerf.isOptimized() || !OUTPUTS.isEmpty()) return;
            try {
                handler = genie;
                ensureContext();
                Output out = outputFor(null, width, height, presenter);
                GLES30.glViewport(0, 0, width, height);
                GLES30.glUseProgram(program);
                GLES30.glActiveTexture(GLES30.GL_TEXTURE1);
                GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, blankIcon);
                GLES30.glUniform3f(uPx, 1.0f, 1.0f, height);
                GLES30.glUniform4f(uGeom, 0.0f, height, 1.0f / height, 0.0f);
                GLES30.glUniform4f(uRad, 0.0f, 0.0f, 0.0f, height);
                Frame blankFrame = new Frame();
                blankFrame.width = width;
                blankFrame.height = height;
                blankFrame.bottom = height;
                blankFrame.right[0] = width;
                fillRows(blankFrame, null, 1.0f, 0, height, height);
                GLES30.glUniform4f(uIconBg, 0.0f, 0.0f, 0.0f, 0.0f);
                GLES30.glUniform2f(uIconFlags, 0.0f, 0.0f);
                GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3);
                // No Pending entry: present() only takes the picture and closes it
                out.outstanding.incrementAndGet();
                if (!EGL14.eglSwapBuffers(display, out.surface)) out.outstanding.decrementAndGet();
                check("warm up");
                Log.INSTANCE.i("Own renderer ready, " + width + "x" + height);
            } catch (Throwable t) {
                fail(t);
            }
        });
    }

    /**
     * Called by GeniePerf.drawFrame. Returns true when a picture for this renderer is being collected
     * on this thread; drawFrame then draws nothing on its canvas.
     */
    static boolean record(Sheet sheet, WindowGeometry geometry, BitmapShader pageShader, FlyingIcon icon,
            float opacity, float cover, float iconSize) {
        if (recording != Thread.currentThread()) return false;
        Frame f = FRAME;
        f.width = geometry.getWidth();
        f.height = geometry.getHeight();
        f.top = sheet.getTop();
        f.bottom = sheet.getBottom();
        System.arraycopy(sheet.getLeft(), 0, f.left, 0, 4);
        System.arraycopy(sheet.getRight(), 0, f.right, 0, 4);
        float spanH = Math.max(f.bottom - f.top, 1.0f);
        float topW = GeniePerf.evalCubic(f.right, 0.0f) - GeniePerf.evalCubic(f.left, 0.0f);
        float botW = GeniePerf.evalCubic(f.right, 1.0f) - GeniePerf.evalCubic(f.left, 1.0f);
        float radius = sheet.getRadius();
        f.topRadius = Math.max(0.0f, Math.min(radius, Math.min(topW, spanH) * 0.5f));
        f.bottomRadius = Math.max(0.0f, Math.min(radius, Math.min(botW, spanH) * 0.5f));
        f.squeeze = sheet.getSqueeze();
        f.hanging = sheet.getHanging();
        Bitmap page = null;
        if (pageShader != null) {
            synchronized (SHADER_BITMAPS) {
                page = SHADER_BITMAPS.get(pageShader);
            }
            if (page != null && !page.isRecycled() && page.getConfig() != Bitmap.Config.HARDWARE) {
                fail(new IllegalStateException("captures are " + page.getConfig() + ", not hardware bitmaps"));
            }
            if (page == null || page.isRecycled() || page.getConfig() != Bitmap.Config.HARDWARE) {
                return true; // not filled: drawn the old way
            }
        }
        boolean drawIcon = icon != null && cover > 0.0f;
        if (!drawIcon) {
            f.page = page;
            f.pageAlpha = Math.max(0, Math.min(255, Math.round(255.0f * opacity))) / 255.0f;
        } else {
            f.page = page;
            f.pageAlpha = page == null ? 0.0f : Math.max(0.0f, Math.min(1.0f, opacity));
            Bitmap picture = icon.getPicture$genie();
            float centerX = 0.5f * (GeniePerf.evalCubic(f.left, 0.5f) + GeniePerf.evalCubic(f.right, 0.5f));
            float centerY = 0.5f * (f.top + f.bottom);
            float scale = iconSize / picture.getWidth();
            f.iconKey = icon;
            f.icon = picture;
            f.iconAlpha = Math.max(0, Math.min(255, (int) (255.0f * cover))) / 255.0f;
            f.iconBackground = icon.getBackground$genie();
            f.iconX = centerX - iconSize * 0.5f;
            f.iconY = centerY - picture.getHeight() * scale * 0.5f;
            f.iconW = iconSize;
            f.iconH = picture.getHeight() * scale;
        }
        f.filled = true;
        return true;
    }

    /**
     * FramePool.draw. Returns -1 when the picture must be drawn the old way, 0 when none was drawn and
     * 1 when one is on its way to the screen.
     */
    public static int drawPool(Object framePool, Function1<Canvas, ?> content, long vsync,
            Function1<SurfaceControl.Transaction, Boolean> with) {
        if (failed || !GeniePerf.isOptimized()) return -1;
        try {
            Pool pool = poolFor(framePool);
            if (pool == null) return -1;
            if (pool.closed) return 0;
            if (handler == null) handler = new Handler(Looper.myLooper());
            ensureContext();
            boolean shrink = smaller && Math.min(pool.width, pool.height) > SMALLER_ABOVE;
            Output out = outputFor(pool,
                    shrink ? Math.round(pool.width * SMALLER) & ~1 : pool.width,
                    shrink ? Math.round(pool.height * SMALLER) & ~1 : pool.height, pool.presenter);
            handler.removeCallbacks(IDLE_RELEASE);
            handler.postDelayed(IDLE_RELEASE, GeniePerf.poolKeepMs());
            if (out.outstanding.get() >= MAX_OUTSTANDING || unfinished(pool, out) >= MAX_UNFINISHED) return 0;

            if (blank == null) blank = new Canvas();
            Frame f = FRAME;
            f.clear();
            recording = Thread.currentThread();
            try {
                content.invoke(blank);
            } finally {
                recording = null;
            }
            if (!f.filled) return -1;

            Pending p = new Pending();
            p.pool = pool;
            p.vsync = vsync;
            p.with = with;
            p.submitted = System.nanoTime();
            long id = ++frameId;
            render(out, f, p);
            out.pending.put(id, p);
            out.outstanding.incrementAndGet();
            EGLExt.eglPresentationTimeANDROID(display, out.surface, id);
            if (!EGL14.eglSwapBuffers(display, out.surface)) {
                out.pending.remove(id);
                out.outstanding.decrementAndGet();
                throw new IllegalStateException("eglSwapBuffers " + Integer.toHexString(EGL14.eglGetError()));
            }
            f.clear();
            return 1;
        } catch (Throwable t) {
            recording = null;
            fail(t);
            return -1;
        }
    }

    /** Pictures of this animation that the GPU has not finished or the presenter has not taken yet. */
    private static int unfinished(Pool pool, Output out) {
        int count = pool.presenting.get();
        for (Pending waiting : out.pending.values()) {
            if (waiting.pool == pool) count++;
        }
        return count;
    }

    /** FramePool.close: the animation's layer is gone. Genie thread. */
    public static void poolClosed(Object framePool) {
        Pool pool;
        synchronized (POOLS) {
            pool = POOLS.remove(framePool);
        }
        if (pool == null) return;
        pool.closed = true;
        Handler presenter = pool.presenter;
        if (presenter != null) {
            presenter.postDelayed(() -> {
                ArrayList<Held> rest;
                synchronized (pool.held) {
                    rest = new ArrayList<>(pool.held);
                }
                for (Held held : rest) held.release(null);
            }, CLOSED_POOL_GRACE_MS);
        }
    }

    private static Pool poolFor(Object framePool) throws Exception {
        synchronized (POOLS) {
            Pool pool = POOLS.get(framePool);
            if (pool != null) return pool;
        }
        if (targetField == null) {
            Class<?> type = framePool.getClass();
            widthField = field(type, "width");
            heightField = field(type, "height");
            presenterField = field(type, "presenter");
            targetField = field(type, "target");
        }
        Pool pool = new Pool();
        pool.target = (SurfaceControl) targetField.get(framePool);
        pool.width = widthField.getInt(framePool);
        pool.height = heightField.getInt(framePool);
        pool.presenter = (Handler) presenterField.get(framePool);
        if (pool.target == null || pool.presenter == null || pool.width <= 0 || pool.height <= 0) return null;
        synchronized (POOLS) {
            POOLS.put(framePool, pool);
        }
        return pool;
    }

    private static Field field(Class<?> type, String name) throws NoSuchFieldException {
        Field field = type.getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }

    private static void ensureContext() {
        if (context != null) return;
        display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY);
        int[] version = new int[2];
        if (!EGL14.eglInitialize(display, version, 0, version, 1)) throw new IllegalStateException("eglInitialize");
        int[] attributes = {
                EGL14.EGL_RENDERABLE_TYPE, EGLExt.EGL_OPENGL_ES3_BIT_KHR,
                EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT | EGL14.EGL_PBUFFER_BIT,
                EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8,
                EGL14.EGL_NONE};
        EGLConfig[] configs = new EGLConfig[1];
        int[] count = new int[1];
        if (!EGL14.eglChooseConfig(display, attributes, 0, configs, 0, 1, count, 0) || count[0] == 0) {
            throw new IllegalStateException("eglChooseConfig");
        }
        config = configs[0];
        // EGL_CONTEXT_PRIORITY_LEVEL_IMG = high: the genie goes before the launcher's own drawing
        int[] high = {EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, 0x3100, 0x3101, EGL14.EGL_NONE};
        context = EGL14.eglCreateContext(display, config, EGL14.EGL_NO_CONTEXT, high, 0);
        if (context == null || context == EGL14.EGL_NO_CONTEXT) {
            EGL14.eglGetError();
            int[] normal = {EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE};
            context = EGL14.eglCreateContext(display, config, EGL14.EGL_NO_CONTEXT, normal, 0);
        }
        if (context == null || context == EGL14.EGL_NO_CONTEXT) {
            context = null;
            throw new IllegalStateException("eglCreateContext " + Integer.toHexString(EGL14.eglGetError()));
        }
        // A 1x1 surface to be current on while no output exists
        int[] tiny = {EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE};
        idleSurface = EGL14.eglCreatePbufferSurface(display, config, tiny, 0);
        current(idleSurface);
        program = link(VERTEX, FRAGMENT);
        GLES30.glUseProgram(program);
        GLES30.glUniform1i(GLES30.glGetUniformLocation(program, "uPage"), 0);
        GLES30.glUniform1i(GLES30.glGetUniformLocation(program, "uIcon"), 1);
        uTexels = GLES30.glGetUniformLocation(program, "uTexels");
        uTexX = GLES30.glGetUniformLocation(program, "uTexX");
        GLES30.glUniform1i(GLES30.glGetUniformLocation(program, "uRows"), 2);
        uPx = GLES30.glGetUniformLocation(program, "uPx");
        uGeom = GLES30.glGetUniformLocation(program, "geom");
        uRad = GLES30.glGetUniformLocation(program, "rad");
        uIconBg = GLES30.glGetUniformLocation(program, "iconBg");
        uIconRect = GLES30.glGetUniformLocation(program, "iconRect");
        uIconFlags = GLES30.glGetUniformLocation(program, "iconFlags");
        GLES30.glDisable(GLES30.GL_DITHER);
        GLES30.glDisable(GLES30.GL_BLEND);
        GLES30.glClearColor(0.0f, 0.0f, 0.0f, 0.0f);
        int[] id = new int[1];
        GLES30.glGenTextures(1, id, 0);
        blankIcon = id[0];
        GLES30.glActiveTexture(GLES30.GL_TEXTURE1);
        Bitmap empty = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888);
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, blankIcon);
        GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, empty, 0);
        sampling(GLES30.GL_TEXTURE_2D);
        empty.recycle();
        check("setup");
        try {
            selfTest();
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException("self test", e);
        }
    }

    /**
     * Draws a picture of four colours the way a capture is drawn and reads it back. A driver or a ROM on
     * which this renderer gives a black or turned picture without reporting an error is found here,
     * before the first animation.
     */
    private static void selfTest() throws Exception {
        final int w = 64;
        final int h = 128;
        int[] colours = {Color.RED, Color.GREEN, Color.BLUE, Color.WHITE};
        Bitmap soft = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(soft);
        Paint paint = new Paint();
        for (int i = 0; i < 4; i++) {
            paint.setColor(colours[i]);
            int x = (i % 2) * w / 2;
            int y = (i / 2) * h / 2;
            canvas.drawRect(x, y, x + w / 2, y + h / 2, paint);
        }
        Bitmap hard = soft.copy(Bitmap.Config.HARDWARE, false);
        soft.recycle();
        if (hard == null) throw new IllegalStateException("self test: no hardware bitmap");
        int[] target = new int[1];
        int[] frameBuffer = new int[1];
        try {
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0);
            GLES30.glGenTextures(1, target, 0);
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, target[0]);
            GLES30.glTexStorage2D(GLES30.GL_TEXTURE_2D, 1, GLES30.GL_RGBA8, w, h);
            GLES30.glGenFramebuffers(1, frameBuffer, 0);
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, frameBuffer[0]);
            GLES30.glFramebufferTexture2D(GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0,
                    GLES30.GL_TEXTURE_2D, target[0], 0);
            Output out = new Output();
            out.width = w;
            out.height = h;
            Frame f = new Frame();
            f.width = w;
            f.height = h;
            f.bottom = h;
            f.right[0] = w;
            f.page = hard;
            f.pageAlpha = 1.0f;
            render(out, f, new Pending());
            ByteBuffer pixel = ByteBuffer.allocateDirect(4).order(ByteOrder.nativeOrder());
            for (int i = 0; i < 4; i++) {
                int x = (i % 2) * w / 2 + w / 4;
                int y = (i / 2) * h / 2 + h / 4;
                pixel.clear();
                GLES30.glReadPixels(x, h - 1 - y, 1, 1, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, pixel);
                int red = pixel.get(0) & 255;
                int green = pixel.get(1) & 255;
                int blue = pixel.get(2) & 255;
                if (Math.abs(red - Color.red(colours[i])) > 40 || Math.abs(green - Color.green(colours[i])) > 40
                        || Math.abs(blue - Color.blue(colours[i])) > 40) {
                    throw new IllegalStateException("self test: part " + i + " came out as " + red + ","
                            + green + "," + blue);
                }
            }
            check("self test");
        } finally {
            GLES30.glDisable(GLES30.GL_SCISSOR_TEST);
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0);
            GLES30.glDeleteFramebuffers(1, frameBuffer, 0);
            GLES30.glDeleteTextures(1, target, 0);
            trimPages(0);
            spaceLogged = false;
            hard.recycle();
        }
    }

    private static EGLSurface idleSurface;

    private static void current(EGLSurface surface) {
        if (!EGL14.eglMakeCurrent(display, surface, surface, context)) {
            throw new IllegalStateException("eglMakeCurrent " + Integer.toHexString(EGL14.eglGetError()));
        }
    }

    private static int link(String vertex, String fragment) {
        int made = GLES30.glCreateProgram();
        GLES30.glAttachShader(made, compile(GLES30.GL_VERTEX_SHADER, vertex));
        GLES30.glAttachShader(made, compile(GLES30.GL_FRAGMENT_SHADER, fragment));
        GLES30.glLinkProgram(made);
        int[] status = new int[1];
        GLES30.glGetProgramiv(made, GLES30.GL_LINK_STATUS, status, 0);
        if (status[0] == 0) throw new IllegalStateException("link: " + GLES30.glGetProgramInfoLog(made));
        return made;
    }

    private static int compile(int type, String source) {
        int shader = GLES30.glCreateShader(type);
        GLES30.glShaderSource(shader, source);
        GLES30.glCompileShader(shader);
        int[] status = new int[1];
        GLES30.glGetShaderiv(shader, GLES30.GL_COMPILE_STATUS, status, 0);
        if (status[0] == 0) throw new IllegalStateException("compile: " + GLES30.glGetShaderInfoLog(shader));
        return shader;
    }

    private static void sampling(int target) {
        GLES30.glTexParameteri(target, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR);
        GLES30.glTexParameteri(target, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR);
        GLES30.glTexParameteri(target, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE);
        GLES30.glTexParameteri(target, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE);
    }

    private static void check(String where) {
        int error = GLES30.glGetError();
        if (error != GLES30.GL_NO_ERROR) throw new IllegalStateException(where + ": GL " + Integer.toHexString(error));
    }

    /** The output of this animation, made current. */
    private static Output outputFor(Pool pool, int width, int height, Handler presenter) {
        Output out = pool == null ? null : pool.output;
        if (out == null || !OUTPUTS.contains(out)) {
            out = null;
            for (int i = OUTPUTS.size() - 1; i >= 0; i--) {
                Output other = OUTPUTS.get(i);
                if (other.width != width || other.height != height) {
                    if (other.owner == null || other.owner.closed) retire(other);
                } else if (other.owner == null || other.owner.closed) {
                    out = other;
                }
            }
            if (out == null && OUTPUTS.size() >= MAX_OUTPUTS) {
                Output newest = OUTPUTS.get(OUTPUTS.size() - 1);
                if (newest.width == width && newest.height == height) out = newest;
            }
            if (out == null) out = newOutput(width, height, presenter);
            out.owner = pool;
            if (pool != null) pool.output = out;
        }
        current(out.surface);
        return out;
    }

    private static Output newOutput(int width, int height, Handler presenter) {
        Output out = new Output();
        out.width = width;
        out.height = height;
        out.presenter = presenter;
        out.reader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, MAX_IMAGES,
                HardwareBuffer.USAGE_GPU_COLOR_OUTPUT | HardwareBuffer.USAGE_GPU_SAMPLED_IMAGE
                        | HardwareBuffer.USAGE_COMPOSER_OVERLAY);
        final Output made = out;
        out.reader.setOnImageAvailableListener(reader -> present(made), presenter);
        int[] none = {EGL14.EGL_NONE};
        out.surface = EGL14.eglCreateWindowSurface(display, config, out.reader.getSurface(), none, 0);
        if (out.surface == null || out.surface == EGL14.EGL_NO_SURFACE) {
            throw new IllegalStateException("eglCreateWindowSurface " + Integer.toHexString(EGL14.eglGetError()));
        }
        current(out.surface);
        EGL14.eglSwapInterval(display, 1);
        OUTPUTS.add(out);
        return out;
    }

    private static void retire(Output out) {
        current(idleSurface);
        EGL14.eglDestroySurface(display, out.surface);
        OUTPUTS.remove(out);
        closeWhenDrained(out, 10);
    }

    private static void closeWhenDrained(Output out, int tries) {
        if (out.outstanding.get() <= 0 || tries <= 0) {
            out.reader.close();
        } else {
            handler.postDelayed(() -> closeWhenDrained(out, tries - 1), 200L);
        }
    }

    /** Nothing drawn for a while: give the buffers back. */
    private static void releaseIdle() {
        try {
            if (GeniePerf.isAnimating()) {
                handler.postDelayed(IDLE_RELEASE, GeniePerf.poolKeepMs());
                return;
            }
            trimPages(0);
            trimIcons(0);
            if (!OUTPUTS.isEmpty()) {
                Output last = OUTPUTS.get(OUTPUTS.size() - 1);
                while (!OUTPUTS.isEmpty()) retire(OUTPUTS.get(OUTPUTS.size() - 1));
                // A new output owns no buffer until something is drawn into it
                newOutput(last.width, last.height, last.presenter);
            }
        } catch (Throwable t) {
            fail(t);
        }
    }

    /** Draws one picture into the current surface and notes crop, scale and colour space. */
    private static void render(Output out, Frame f, Pending p) throws Exception {
        float scaleX = out.width / f.width;
        float scaleY = out.height / f.height;
        p.scaleX = f.width / out.width;
        p.scaleY = f.height / out.height;

        boolean wide = false;
        PageTexture page = null;
        if (f.page != null) {
            page = pageTexture(f.page);
            wide = isP3(f.page);
        }
        p.dataSpace = wide ? DataSpace.DATASPACE_DISPLAY_P3 : DataSpace.DATASPACE_SRGB;

        float minX = GeniePerf.cubicMin(f.left);
        float maxX = GeniePerf.cubicMax(f.right);
        int cropL = Math.max(0, (int) Math.floor((minX - 4.0f) * scaleX));
        int cropT = Math.max(0, (int) Math.floor((f.top - 4.0f) * scaleY));
        int cropR = Math.min(out.width, (int) Math.ceil((maxX + 4.0f) * scaleX));
        int cropB = Math.min(out.height, (int) Math.ceil((f.bottom + 4.0f) * scaleY));
        p.hasCrop = cropR > cropL && cropB > cropT;
        if (p.hasCrop) p.crop.set(cropL, cropT, cropR, cropB);
        p.large = p.hasCrop && (long) (cropR - cropL) * (cropB - cropT) * 2 >= (long) out.width * out.height;

        int icon = blankIcon;
        if (f.icon != null) icon = iconTexture(f.iconKey, f.icon, wide);

        // Before anything touches the picture: writing a texture in the middle of one makes the driver wait
        if (p.hasCrop) fillRows(f, page, p.scaleY, cropT, cropB, out.height);

        GLES30.glViewport(0, 0, out.width, out.height);
        GLES30.glDisable(GLES30.GL_SCISSOR_TEST);
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT);
        if (!p.hasCrop || (page == null && f.icon == null)) return;
        GLES30.glEnable(GLES30.GL_SCISSOR_TEST);
        GLES30.glScissor(cropL, out.height - cropB, cropR - cropL, cropB - cropT);

        GLES30.glUseProgram(program);
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0);
        if (page != null) {
            GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, page.id);
            GLES30.glUniform2f(uTexels, page.width, page.height);
            GLES30.glUniform2f(uTexX, page.matrix[0] * page.width, page.matrix[12] * page.width);
        }
        GLES30.glActiveTexture(GLES30.GL_TEXTURE1);
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, icon);

        float spanH = Math.max(f.bottom - f.top, 1.0f);
        float invSpan = 1.0f / spanH;
        GLES30.glUniform3f(uPx, p.scaleX, p.scaleY, out.height);
        GLES30.glUniform4f(uGeom, f.top, f.bottom, invSpan, f.hanging ? 1.0f : 0.0f);
        GLES30.glUniform4f(uRad, f.topRadius, f.bottomRadius, f.top + f.topRadius, f.bottom - f.bottomRadius);
        float alpha = f.iconAlpha;
        int bg = f.iconBackground;
        if (f.icon != null && bg != 0) {
            float red = Color.red(bg) / 255.0f;
            float green = Color.green(bg) / 255.0f;
            float blue = Color.blue(bg) / 255.0f;
            if (wide) {
                long converted = Color.convert(Color.pack(bg), ColorSpace.get(ColorSpace.Named.DISPLAY_P3));
                red = Color.red(converted);
                green = Color.green(converted);
                blue = Color.blue(converted);
            }
            GLES30.glUniform4f(uIconBg, red * alpha, green * alpha, blue * alpha, alpha);
        } else {
            GLES30.glUniform4f(uIconBg, 0.0f, 0.0f, 0.0f, 0.0f);
        }
        if (f.icon != null) {
            GLES30.glUniform4f(uIconRect, f.iconX, f.iconY, 1.0f / f.iconW, 1.0f / f.iconH);
        }
        GLES30.glUniform2f(uIconFlags, f.icon != null ? alpha : 0.0f, page != null ? f.pageAlpha : 0.0f);
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3);
        check("draw");
    }

    /**
     * Writes the table of the rows cropT..cropB (rows of the output, counted from the top): the warp of
     * the original Sheet.SHADER worked out once per row. Unit 2 keeps the table bound.
     */
    private static void fillRows(Frame f, PageTexture page, float scaleY, int cropT, int cropB, int height) {
        GLES30.glActiveTexture(GLES30.GL_TEXTURE2);
        if (rowTextureHeight != height) {
            if (rowTextureHeight != 0) GLES30.glDeleteTextures(rowTextures.length, rowTextures, 0);
            GLES30.glGenTextures(rowTextures.length, rowTextures, 0);
            for (int texture : rowTextures) {
                GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texture);
                GLES30.glTexStorage2D(GLES30.GL_TEXTURE_2D, 1, GLES30.GL_RGBA32F, ROW_TEXELS, height);
                GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_NEAREST);
                GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_NEAREST);
            }
            rowTextureHeight = height;
            rowValues = new float[ROW_TEXELS * 4 * height];
            rows = ByteBuffer.allocateDirect(rowValues.length * 4).order(ByteOrder.nativeOrder()).asFloatBuffer();
        }
        rowTurn = (rowTurn + 1) % rowTextures.length;
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, rowTextures[rowTurn]);
        if (cropB <= cropT) return;

        float invSpan = 1.0f / Math.max(f.bottom - f.top, 1.0f);
        float b = 1.0f + f.squeeze;
        float bb = b * b;
        float s4 = 4.0f * f.squeeze;
        // texel row = (turn * (1 - v) + shift) * size, the y part of the SurfaceTexture's matrix
        float turn = page == null ? 0.0f : page.matrix[5] * page.height;
        float shift = page == null ? 0.0f : page.matrix[13] * page.height;
        float lastRow = page == null ? 0.0f : page.height - 1;
        float[] left = f.left;
        float[] right = f.right;
        float[] values = rowValues;
        int at = 0;
        for (int line = cropT; line < cropB; line++) {
            float y = (line + 0.5f) * scaleY;
            float q = (y - f.top) * invSpan;
            float inside = q > 0.0f && q < 1.0f ? 1.0f : 0.0f;
            q = q < 0.0f ? 0.0f : q > 1.0f ? 1.0f : q;
            float dl = (left[1] + q * (2.0f * left[2] + 3.0f * q * left[3])) * invSpan;
            float dr = (right[1] + q * (2.0f * right[2] + 3.0f * q * right[3])) * invSpan;
            values[at] = GeniePerf.evalCubic(left, q);
            values[at + 1] = GeniePerf.evalCubic(right, q);
            values[at + 2] = dl * inside;
            values[at + 3] = dr * inside;
            for (int k = 0; k < 4; k++) {
                float qk = (y + (0.25f * k - 0.375f) * scaleY - f.top) * invSpan;
                qk = qk < 0.0f ? 0.0f : qk > 1.0f ? 1.0f : qk;
                float t = f.hanging ? 1.0f - qk : qk;
                float root = bb - s4 * t;
                float v = 2.0f * t / Math.max(b + (root > 0.0f ? (float) Math.sqrt(root) : 0.0f), 0.0001f);
                if (f.hanging) v = 1.0f - v;
                float texel = (float) Math.floor(turn * (1.0f - v) + shift);
                values[at + 4 + k] = texel < 0.0f ? 0.0f : texel > lastRow ? lastRow : texel;
            }
            values[at + 8] = 1.0f / (float) Math.sqrt(1.0f + dl * dl);
            values[at + 9] = 1.0f / (float) Math.sqrt(1.0f + dr * dr);
            at += ROW_TEXELS * 4;
        }
        rows.clear();
        rows.put(values, 0, at);
        rows.flip();
        GLES30.glTexSubImage2D(GLES30.GL_TEXTURE_2D, 0, 0, cropT, ROW_TEXELS, cropB - cropT,
                GLES30.GL_RGBA, GLES30.GL_FLOAT, rows);
    }

    private static boolean isP3(Bitmap bitmap) {
        ColorSpace space = bitmap.getColorSpace();
        return space != null && space.equals(ColorSpace.get(ColorSpace.Named.DISPLAY_P3));
    }

    /** The capture's own buffer as a texture, without copying it. */
    private static PageTexture pageTexture(Bitmap bitmap) throws Exception {
        PageTexture known = PAGES.get(bitmap);
        if (known != null) return known;
        for (Iterator<Map.Entry<Bitmap, PageTexture>> it = PAGES.entrySet().iterator(); it.hasNext(); ) {
            Map.Entry<Bitmap, PageTexture> entry = it.next();
            if (entry.getKey().isRecycled()) {
                delete(entry.getValue());
                it.remove();
            }
        }
        trimPages(PAGE_TEXTURES - 1);
        if (attachBuffer == null) {
            attachBuffer = Surface.class.getMethod(
                    "attachAndQueueBufferWithColorSpace", HardwareBuffer.class, ColorSpace.class);
        }
        PageTexture made = new PageTexture();
        int[] id = new int[1];
        GLES30.glGenTextures(1, id, 0);
        made.id = id[0];
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0);
        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, made.id);
        sampling(GLES11Ext.GL_TEXTURE_EXTERNAL_OES);
        made.texture = new SurfaceTexture(made.id);
        made.surface = new Surface(made.texture);
        HardwareBuffer buffer = bitmap.getHardwareBuffer();
        made.width = buffer.getWidth();
        made.height = buffer.getHeight();
        try {
            made.texture.setDefaultBufferSize(buffer.getWidth(), buffer.getHeight());
            ColorSpace space = bitmap.getColorSpace();
            attachBuffer.invoke(made.surface, buffer, space != null ? space : ColorSpace.get(ColorSpace.Named.SRGB));
            made.texture.updateTexImage();
        } finally {
            buffer.close();
        }
        if (made.texture.getTimestamp() == 0L && made.texture.getDataSpace() == DataSpace.DATASPACE_UNKNOWN) {
            throw new IllegalStateException("the capture did not reach the texture");
        }
        made.texture.getTransformMatrix(made.matrix);
        if (Math.abs(made.matrix[1]) > 1.0e-6f || Math.abs(made.matrix[4]) > 1.0e-6f) {
            throw new IllegalStateException("the capture's texture is turned");
        }
        if (!spaceLogged) {
            spaceLogged = true;
            Log.INSTANCE.i("Own renderer draws, captures are " + bitmap.getColorSpace());
        }
        PAGES.put(bitmap, made);
        check("page texture");
        return made;
    }

    private static void trimPages(int keep) {
        Iterator<PageTexture> it = PAGES.values().iterator();
        while (PAGES.size() > keep && it.hasNext()) {
            PageTexture old = it.next();
            it.remove();
            delete(old);
        }
    }

    private static void delete(PageTexture page) {
        page.surface.release();
        page.texture.release();
        GLES30.glDeleteTextures(1, new int[]{page.id}, 0);
    }

    private static int iconTexture(Object key, Bitmap picture, boolean wide) {
        if (wide != iconsInP3) {
            trimIcons(0);
            iconsInP3 = wide;
        }
        Integer known = ICONS.get(key);
        if (known != null) return known;
        trimIcons(ICON_TEXTURES - 1);
        Bitmap upload = picture;
        if (wide) {
            upload = Bitmap.createBitmap(picture.getWidth(), picture.getHeight(), Bitmap.Config.ARGB_8888,
                    true, ColorSpace.get(ColorSpace.Named.DISPLAY_P3));
            new Canvas(upload).drawBitmap(picture, 0.0f, 0.0f, null);
        }
        int[] id = new int[1];
        GLES30.glGenTextures(1, id, 0);
        GLES30.glActiveTexture(GLES30.GL_TEXTURE1);
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, id[0]);
        sampling(GLES30.GL_TEXTURE_2D);
        GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, upload, 0);
        if (upload != picture) upload.recycle();
        ICONS.put(key, id[0]);
        check("icon texture");
        return id[0];
    }

    private static void trimIcons(int keep) {
        Iterator<Integer> it = ICONS.values().iterator();
        while (ICONS.size() > keep && it.hasNext()) {
            int old = it.next();
            it.remove();
            GLES30.glDeleteTextures(1, new int[]{old}, 0);
        }
    }

    /** Presenter thread: puts finished pictures on their layer, oldest first. */
    private static void present(Output out) {
        for (int i = 0; i < MAX_IMAGES; i++) {
            Image image;
            try {
                image = out.reader.acquireNextImage();
            } catch (IllegalStateException closedOrFull) {
                return;
            }
            if (image == null) return;
            long id = image.getTimestamp();
            // A newer picture takes the place of one still waiting in the queue; that one never arrives
            for (Long waiting : out.pending.keySet()) {
                if (waiting < id && out.pending.remove(waiting) != null) out.outstanding.decrementAndGet();
            }
            Pending p = out.pending.remove(id);
            if (p == null || p.pool.closed) {
                image.close();
                out.outstanding.decrementAndGet();
                continue;
            }
            show(out, image, p);
        }
    }

    private static void show(Output out, Image image, Pending p) {
        SurfaceControl.Transaction tx = GeniePerf.acquirePresenterTx();
        boolean applied = false;
        HardwareBuffer buffer = null;
        SyncFence ready = null;
        Held held = null;
        p.pool.presenting.incrementAndGet();
        try {
            ready = image.getFence();
            if (GeniePerf.awaitFence(ready, PATIENCE)) {
                long took = 0L;
                if (ready != null) {
                    long signalled = ready.getSignalTime();
                    if (signalled != SyncFence.SIGNAL_TIME_PENDING
                            && signalled != SyncFence.SIGNAL_TIME_INVALID) {
                        took = signalled - p.submitted;
                    }
                }
                if (took <= 0L) {
                    took = System.nanoTime() - p.submitted;
                }
                if (took > 0L) {
                    GeniePerf.reportWork(took);
                    if (p.large) noteTime(took);
                }
                GeniePerf.closeQuietly(ready);
                ready = null;

                if (!p.pool.closed && Boolean.TRUE.equals(p.with.invoke(tx))) {
                    if (p.vsync >= 0L) tx.setFrameTimeline(p.vsync);
                    buffer = image.getHardwareBuffer();
                    held = new Held(image, out, p.pool);
                    final Held shown = held;
                    final Handler presenter = p.pool.presenter;
                    SurfaceControl target = p.pool.target;
                    tx.setScale(target, p.scaleX, p.scaleY)
                            .setCrop(target, p.hasCrop ? p.crop : null)
                            .setDataSpace(target, p.dataSpace)
                            .setBuffer(target, buffer, null,
                                    released -> {
                                        if (!presenter.post(() -> shown.release(released))) shown.release(released);
                                    });
                    synchronized (p.pool.held) {
                        p.pool.held.add(held);
                    }
                    tx.apply();
                    applied = true;
                }
            }
        } catch (Throwable t) {
            Log.INSTANCE.e("Genie picture not shown", t);
        } finally {
            p.pool.presenting.decrementAndGet();
            GeniePerf.closeQuietly(ready);
            GeniePerf.releasePresenterTx(tx, applied);
            if (buffer != null) buffer.close();
            if (!applied) {
                if (held != null) {
                    held.release(null);
                } else {
                    image.close();
                    out.outstanding.decrementAndGet();
                }
            }
        }
    }

    /**
     * Two points for a large picture that took over one and a quarter frames, one back for one that did
     * not. At SLOW_LIMIT, about thirty slow pictures more than quick ones, the output gets smaller.
     */
    static void noteTime(long took) {
        if (smaller || took <= 0L) return;
        boolean slow = took > GeniePerf.framePeriodNanos() * 5L / 4L;
        int score = SLOW.updateAndGet(v -> slow ? v + 2 : Math.max(0, v - 1));
        if (score >= SLOW_LIMIT) {
            smaller = true;
            Log.INSTANCE.i("Own renderer draws at 0.75x from now on, the GPU does not keep up at full size");
        }
    }

    static boolean isSmaller() {
        return smaller;
    }

    private static void fail(Throwable t) {
        failed = true;
        Log.INSTANCE.e("Own renderer off, drawing through the RenderThread as before", t);
    }

    static boolean hasFailed() {
        return failed;
    }
}
