package io.github.genie.originos;

import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.ColorSpace;
import android.graphics.PixelFormat;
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
import android.opengl.EGLSurface;
import android.opengl.GLES11Ext;
import android.opengl.GLES30;
import android.opengl.GLUtils;
import android.view.Surface;

import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.Executor;

/**
 * Draws the bent window with OpenGL on the thread of the animation.
 *
 * <p>1.8 draws with the launcher's RenderThread, where its pictures wait behind everything the launcher draws
 * itself, and reads the window eight times per pixel. Here the thread has its own context. The captured window
 * is kept with smaller copies of itself (mipmaps), so one read per pixel gives a calm picture at any size.
 *
 * <p>Everything here runs on the one thread of {@link FlowSession}, except {@link Frame#released}.
 */
final class FlowCanvas {

    /** One on the screen, up to three on their way there, one in reserve. */
    private static final int BUFFERS = 5;
    private static final int ROWS = 96;
    private static final int SIGNATURE = 32;

    private static final String VERTEX = "#version 300 es\n"
            + "uniform vec2 screen;\n"
            + "uniform vec2 span;\n"
            + "uniform vec4 left;\n"
            + "uniform vec4 right;\n"
            + "out highp vec2 place;\n"
            + "out highp vec4 sides;\n"
            + "float cubic(vec4 e, float q) { return e.x + q * (e.y + q * (e.z + q * e.w)); }\n"
            + "float slope(vec4 e, float q) { return e.y + q * (2.0 * e.z + 3.0 * q * e.w); }\n"
            + "void main() {\n"
            // One extra row above and below for the soft edge
            + "    int row = gl_VertexID >> 1;\n"
            + "    float q = clamp(float(row - 1) / " + ROWS + ".0, 0.0, 1.0);\n"
            + "    float height = span.y - span.x;\n"
            + "    float y = span.x + q * height + (row == 0 ? -1.0 : row == " + (ROWS + 2) + " ? 1.0 : 0.0);\n"
            + "    float l = cubic(left, q);\n"
            + "    float r = cubic(right, q);\n"
            + "    place = vec2((gl_VertexID & 1) == 0 ? l - 2.0 : r + 2.0, y);\n"
            + "    vec2 lean = vec2(slope(left, q), slope(right, q)) / height;\n"
            + "    sides = vec4(l, r, inversesqrt(1.0 + lean * lean));\n"
            + "    gl_Position = vec4(place.x / screen.x * 2.0 - 1.0, 1.0 - place.y / screen.y * 2.0, 0.0, 1.0);\n"
            + "}\n";

    private static final String FRAGMENT = "#version 300 es\n"
            + "precision highp float;\n"
            + "uniform mediump sampler2D page;\n"
            + "uniform mediump sampler2D icon;\n"
            + "uniform vec2 span;\n"
            + "uniform vec2 corners;\n"
            + "uniform vec2 bend;\n"
            + "uniform float opacity;\n"
            + "uniform float cover;\n"
            + "uniform vec4 fill;\n"
            + "uniform vec4 spot;\n"
            + "in highp vec2 place;\n"
            + "in highp vec4 sides;\n"
            + "out vec4 colour;\n"
            + "void main() {\n"
            + "    float fromLeft = place.x - sides.x;\n"
            + "    float fromRight = sides.y - place.x;\n"
            + "    vec2 ends = vec2(place.y - span.x, span.y - place.y);\n"
            + "    float end = min(ends.x, ends.y);\n"
            + "    float corner = ends.x < ends.y ? corners.x : corners.y;\n"
            + "    vec2 inner = corner - vec2(min(fromLeft, fromRight), end);\n"
            + "    float inside = inner.x > 0.0 && inner.y > 0.0 ? corner - length(inner)\n"
            + "            : min(min(fromLeft * sides.z, fromRight * sides.w), end);\n"
            + "    float soft = clamp(inside + 0.5, 0.0, 1.0);\n"
            // The same squeeze of the picture as in 1.8, solved for the row of the window
            + "    float q = clamp(ends.x / (span.y - span.x), 0.0, 1.0);\n"
            + "    float t = mix(q, 1.0 - q, bend.y);\n"
            + "    float b = 1.0 + bend.x;\n"
            + "    float v = 2.0 * t / (b + sqrt(max(b * b - 4.0 * bend.x * t, 0.0)));\n"
            + "    float u = clamp(fromLeft / max(sides.y - sides.x, 1.0), 0.0, 1.0);\n"
            + "    vec4 c = texture(page, vec2(u, mix(v, 1.0 - v, bend.y))) * opacity;\n"
            + "    c = fill * cover + c * (1.0 - fill.a * cover);\n"
            + "    vec4 i = texture(icon, (place - spot.xy) * spot.zw + 0.5) * cover;\n"
            + "    c = i + c * (1.0 - i.a);\n"
            + "    colour = c * soft;\n"
            + "}\n";

    private static final String COPY_VERTEX = "#version 300 es\n"
            + "out highp vec2 at;\n"
            + "void main() {\n"
            + "    at = vec2(float(gl_VertexID & 1) * 2.0, float(gl_VertexID >> 1) * 2.0);\n"
            + "    gl_Position = vec4(at * 2.0 - 1.0, 0.0, 1.0);\n"
            + "}\n";

    private static final String COPY_FRAGMENT = "#version 300 es\n"
            + "#extension GL_OES_EGL_image_external_essl3 : require\n"
            + "precision mediump float;\n"
            + "uniform samplerExternalOES source;\n"
            + "in highp vec2 at;\n"
            + "out vec4 colour;\n"
            + "void main() { colour = texture(source, at); }\n";

    /** A captured window or an icon on the graphics card. */
    static final class Page {
        final int texture;
        final int width;
        final int height;
        private int users = 1;

        private Page(int texture, int width, int height) {
            this.texture = texture;
            this.width = width;
            this.height = height;
        }

        Page share() {
            users++;
            return this;
        }
    }

    /** A finished picture (its fence tells when the graphics card is done). */
    final class Frame {
        private final Image image;
        final HardwareBuffer buffer;
        final SyncFence ready;
        private final ConcurrentLinkedQueue<Frame> home;
        private final long begun;
        private SyncFence free;

        private Frame(Image image, long begun) throws Exception {
            this.begun = begun;
            this.image = image;
            home = returned;
            buffer = image.getHardwareBuffer();
            ready = image.getFence();
        }

        /** The screen no longer needs it. Called from any thread. */
        void released(SyncFence fence) {
            free = fence;
            home.add(this);
        }

        private boolean reusable() {
            return free == null || !free.isValid() || free.getSignalTime() != Long.MAX_VALUE;
        }

        private void close() {
            if (free != null) free.close();
            ready.close();
            buffer.close();
            image.close();
        }
    }

    private final EGLDisplay display;
    private final EGLConfig config;
    private final EGLContext context;
    /** Something to draw on when there is no picture to make, e.g. while a capture is copied. */
    private final EGLSurface nowhere;
    private EGLSurface current;
    private final int warp;
    private final int screenAt;
    private final int spanAt;
    private final int leftAt;
    private final int rightAt;
    private final int cornersAt;
    private final int bendAt;
    private final int opacityAt;
    private final int coverAt;
    private final int fillAt;
    private final int spotAt;
    private final int copy;
    private final int frameBuffer;
    private final float sharpness;
    private final Page blank;

    private final int externalTexture;
    private final SurfaceTexture external;
    private final Surface entrance;
    private final Method enter;
    private final ArrayList<Page> spare = new ArrayList<>();

    private ImageReader reader;
    private EGLSurface output;
    private int width;
    private int height;
    private final ArrayList<Frame> waiting = new ArrayList<>();
    private ConcurrentLinkedQueue<Frame> returned = new ConcurrentLinkedQueue<>();
    private int out;
    private long slowest;

    FlowCanvas() throws Exception {
        display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY);
        int[] version = new int[2];
        need(EGL14.eglInitialize(display, version, 0, version, 1), "eglInitialize");
        int[] wanted = {
                EGL14.EGL_RENDERABLE_TYPE, 0x40, EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT | EGL14.EGL_PBUFFER_BIT,
                EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8,
                EGL14.EGL_NONE};
        EGLConfig[] found = new EGLConfig[1];
        int[] count = new int[1];
        need(EGL14.eglChooseConfig(display, wanted, 0, found, 0, 1, count, 0) && count[0] > 0, "eglChooseConfig");
        config = found[0];
        EGLContext made = EGL14.EGL_NO_CONTEXT;
        if (EGL14.eglQueryString(display, EGL14.EGL_EXTENSIONS).contains("EGL_IMG_context_priority")) {
            made = EGL14.eglCreateContext(display, config, EGL14.EGL_NO_CONTEXT, new int[]{
                    EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, 0x3100, 0x3101, EGL14.EGL_NONE}, 0);
        }
        if (made == null || EGL14.EGL_NO_CONTEXT.equals(made)) {
            EGL14.eglGetError();
            made = EGL14.eglCreateContext(display, config, EGL14.EGL_NO_CONTEXT, new int[]{
                    EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE}, 0);
        }
        context = made;
        need(context != null && !EGL14.EGL_NO_CONTEXT.equals(context), "eglCreateContext");
        nowhere = EGL14.eglCreatePbufferSurface(display, config,
                new int[]{EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE}, 0);
        use(nowhere);

        warp = program(VERTEX, FRAGMENT);
        screenAt = GLES30.glGetUniformLocation(warp, "screen");
        spanAt = GLES30.glGetUniformLocation(warp, "span");
        leftAt = GLES30.glGetUniformLocation(warp, "left");
        rightAt = GLES30.glGetUniformLocation(warp, "right");
        cornersAt = GLES30.glGetUniformLocation(warp, "corners");
        bendAt = GLES30.glGetUniformLocation(warp, "bend");
        opacityAt = GLES30.glGetUniformLocation(warp, "opacity");
        coverAt = GLES30.glGetUniformLocation(warp, "cover");
        fillAt = GLES30.glGetUniformLocation(warp, "fill");
        spotAt = GLES30.glGetUniformLocation(warp, "spot");
        GLES30.glUseProgram(warp);
        GLES30.glUniform1i(GLES30.glGetUniformLocation(warp, "page"), 0);
        GLES30.glUniform1i(GLES30.glGetUniformLocation(warp, "icon"), 1);
        copy = program(COPY_VERTEX, COPY_FRAGMENT);

        int[] name = new int[1];
        GLES30.glGenFramebuffers(1, name, 0);
        frameBuffer = name[0];
        String extensions = GLES30.glGetString(GLES30.GL_EXTENSIONS);
        sharpness = extensions != null && extensions.contains("texture_filter_anisotropic") ? 4f : 1f;
        Bitmap clear = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888);
        blank = icon(clear);

        GLES30.glGenTextures(1, name, 0);
        externalTexture = name[0];
        external = new SurfaceTexture(externalTexture);
        entrance = new Surface(external);
        enter = Surface.class.getMethod("attachAndQueueBufferWithColorSpace", HardwareBuffer.class, ColorSpace.class);
        check("setup");
    }

    /** Sends a known picture all the way through, so a phone where this does not work keeps the 1.8 engine. */
    void test() throws Exception {
        int size = 64;
        Bitmap soft = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        for (int y = 0; y < size; y++) {
            for (int x = 0; x < size; x++) soft.setPixel(x, y, y < size / 2 ? 0xFFFF0000 : 0xFF0000FF);
        }
        HardwareBuffer buffer = soft.copy(Bitmap.Config.HARDWARE, false).getHardwareBuffer();
        Page page = page(buffer, null);
        need(filled(signature(page)), "the picture arrives");
        ByteBuffer seen = signature(page);
        int top = seen.get(0) & 255;
        int bottom = seen.get(rows(page) * columns(page) * 4 - 2) & 255;
        need(top > 200 && bottom > 200, "the picture is upright (" + top + ", " + bottom + ")");
        recycle(page);
        buffer.close();
    }

    /** Gets the buffers for pictures of this size. */
    boolean size(int width, int height, Executor background) throws Exception {
        if (reader != null && this.width == width && this.height == height) return true;
        if (reader != null) {
            reclaim();
            // Pictures of the old size are still on the screen: not now
            if (out > 0) return false;
            forgetPictures();
        }
        this.width = width;
        this.height = height;
        reader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, BUFFERS,
                HardwareBuffer.USAGE_GPU_COLOR_OUTPUT | HardwareBuffer.USAGE_GPU_SAMPLED_IMAGE
                        | HardwareBuffer.USAGE_COMPOSER_OVERLAY);
        output = EGL14.eglCreateWindowSurface(display, config, reader.getSurface(), new int[]{EGL14.EGL_NONE}, 0);
        need(output != null && !EGL14.EGL_NO_SURFACE.equals(output), "eglCreateWindowSurface");
        use(output);
        EGL14.eglSwapInterval(display, 0);
        // Each of these big buffers takes some milliseconds to get. A closing app leaves the time to get them all
        // while its window is captured; for an opening one this would hold up the first pictures
        if (background == null) return true;
        Surface entry = reader.getSurface();
        background.execute(() -> {
            try {
                Surface.class.getMethod("allocateBuffers").invoke(entry);
            } catch (Throwable t) {
                Log.INSTANCE.i("Buffers come one by one: " + t);
            }
        });
        return true;
    }

    /** False as long as the screen still holds all buffers; drawing would only wait then. */
    boolean free() {
        reclaim();
        return out < BUFFERS;
    }

    /** Longest time from the start of a frame to its finished picture since this was last asked. */
    long slowest() {
        long time = slowest;
        slowest = 0L;
        return time;
    }

    boolean idle() {
        reclaim();
        return out == 0;
    }

    private void reclaim() {
        for (Frame frame; (frame = returned.poll()) != null; ) waiting.add(frame);
        for (int i = waiting.size() - 1; i >= 0; i--) {
            if (waiting.get(i).reusable()) drop(waiting.remove(i));
        }
    }

    /** Gives back a picture that was never shown or is no longer on the screen. */
    void drop(Frame frame) {
        long finished = frame.ready.isValid() ? frame.ready.getSignalTime() : 0L;
        if (frame.begun > 0L && finished > frame.begun && finished != Long.MAX_VALUE) {
            slowest = Math.max(slowest, finished - frame.begun);
        }
        frame.close();
        out--;
    }

    /** Draws one picture for the frame that began at the given time. The page or the icon may be missing. */
    Frame draw(FlowShape shape, Page page, float opacity, Page icon, int fill, float cover, float iconSize,
            long begun) throws Exception {
        use(output);
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0);
        GLES30.glViewport(0, 0, width, height);
        GLES30.glClearColor(0f, 0f, 0f, 0f);
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT);
        GLES30.glUseProgram(warp);
        bind(0, page == null ? blank : page);
        bind(1, icon == null ? blank : icon);
        float top = shape.top();
        float bottom = shape.bottom();
        float tall = bottom - top;
        GLES30.glUniform2f(screenAt, width, height);
        GLES30.glUniform2f(spanAt, top, bottom);
        GLES30.glUniform4fv(leftAt, 1, shape.values, FlowShape.LEFT);
        GLES30.glUniform4fv(rightAt, 1, shape.values, FlowShape.RIGHT);
        GLES30.glUniform2f(cornersAt, corner(shape, shape.width(0f), tall), corner(shape, shape.width(1f), tall));
        GLES30.glUniform2f(bendAt, shape.squeeze(), shape.hanging ? 1f : 0f);
        GLES30.glUniform1f(opacityAt, page == null ? 0f : opacity);
        GLES30.glUniform1f(coverAt, icon == null ? 0f : cover);
        GLES30.glUniform4f(fillAt, Color.red(fill) / 255f, Color.green(fill) / 255f, Color.blue(fill) / 255f,
                fill == 0 ? 0f : 1f);
        if (icon != null) {
            GLES30.glUniform4f(spotAt, (shape.x(FlowShape.LEFT, 0.5f) + shape.x(FlowShape.RIGHT, 0.5f)) / 2f,
                    (top + bottom) / 2f, 1f / iconSize, icon.width / (iconSize * icon.height));
        }
        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, (ROWS + 3) * 2);
        need(EGL14.eglSwapBuffers(display, output), "eglSwapBuffers");
        Image image = reader.acquireNextImage();
        need(image != null, "the picture is there");
        out++;
        return new Frame(image, begun);
    }

    private static float corner(FlowShape shape, float wide, float tall) {
        return Math.max(Math.min(shape.radius(), Math.min(wide, tall) * 0.5f), 0f);
    }

    private static void bind(int unit, Page page) {
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0 + unit);
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, page.texture);
    }

    /** Copies a captured window onto the page it had before, or onto a new one. */
    Page page(HardwareBuffer captured, Page before) throws Exception {
        int w = captured.getWidth();
        int h = captured.getHeight();
        enter.invoke(entrance, captured, ColorSpace.get(ColorSpace.Named.SRGB));
        if (current == null) use(nowhere);
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0);
        external.updateTexImage();
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_NEAREST);
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_NEAREST);
        Page page = before;
        if (page == null || page.users > 1 || page.width != w || page.height != h) {
            page = take(w, h);
            recycle(before);
        }
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, frameBuffer);
        GLES30.glFramebufferTexture2D(GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0, GLES30.GL_TEXTURE_2D,
                page.texture, 0);
        GLES30.glViewport(0, 0, w, h);
        GLES30.glInvalidateFramebuffer(GLES30.GL_FRAMEBUFFER, 1, new int[]{GLES30.GL_COLOR_ATTACHMENT0}, 0);
        GLES30.glUseProgram(copy);
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3);
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, page.texture);
        GLES30.glGenerateMipmap(GLES30.GL_TEXTURE_2D);
        check("copying the window");
        return page;
    }

    Page icon(Bitmap picture) {
        int[] name = new int[1];
        GLES30.glGenTextures(1, name, 0);
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0);
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, name[0]);
        filter(1f);
        GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, picture, 0);
        GLES30.glGenerateMipmap(GLES30.GL_TEXTURE_2D);
        return new Page(name[0], picture.getWidth(), picture.getHeight());
    }

    private Page take(int w, int h) {
        for (int i = 0; i < spare.size(); i++) {
            if (spare.get(i).width == w && spare.get(i).height == h) {
                Page page = spare.remove(i);
                page.users = 1;
                return page;
            }
        }
        int[] name = new int[1];
        GLES30.glGenTextures(1, name, 0);
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, name[0]);
        GLES30.glTexStorage2D(GLES30.GL_TEXTURE_2D, 32 - Integer.numberOfLeadingZeros(Math.max(w, h)),
                GLES30.GL_RGBA8, w, h);
        filter(sharpness);
        return new Page(name[0], w, h);
    }

    private static void filter(float sharpness) {
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR_MIPMAP_LINEAR);
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR);
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE);
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE);
        if (sharpness > 1f) GLES30.glTexParameterf(GLES30.GL_TEXTURE_2D, 0x84FE, sharpness);
    }

    /** One user less; the last one leaves it for the next window. */
    void recycle(Page page) {
        if (page == null || --page.users > 0) return;
        if (spare.size() < 2) spare.add(page);
        else delete(page);
    }

    void delete(Page page) {
        if (page == null) return;
        GLES30.glDeleteTextures(1, new int[]{page.texture}, 0);
    }

    private static int level(Page page) {
        int level = 0;
        while (Math.max(page.width, page.height) >> level > SIGNATURE) level++;
        return level;
    }

    private static int columns(Page page) {
        return Math.max(1, page.width >> level(page));
    }

    private static int rows(Page page) {
        return Math.max(1, page.height >> level(page));
    }

    /** A tiny copy of the page: enough to see whether there is something on it, and whether it changed. */
    ByteBuffer signature(Page page) {
        if (current == null) use(nowhere);
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, frameBuffer);
        GLES30.glFramebufferTexture2D(GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0, GLES30.GL_TEXTURE_2D,
                page.texture, level(page));
        ByteBuffer seen = ByteBuffer.allocateDirect(columns(page) * rows(page) * 4).order(ByteOrder.nativeOrder());
        GLES30.glReadPixels(0, 0, columns(page), rows(page), GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, seen);
        return seen;
    }

    /** As in 1.8: more than half of the window has to be opaque. */
    static boolean filled(ByteBuffer signature) {
        int opaque = 0;
        for (int i = 3; i < signature.capacity(); i += 4) if ((signature.get(i) & 255) > 200) opaque++;
        return opaque * 8 > signature.capacity();
    }

    static boolean same(ByteBuffer a, ByteBuffer b) {
        if (a == null || b == null || a.capacity() != b.capacity()) return false;
        for (int i = 0; i < a.capacity(); i++) if (Math.abs((a.get(i) & 255) - (b.get(i) & 255)) > 2) return false;
        return true;
    }

    static int dataSpace(Bitmap captured) {
        ColorSpace space = captured.getColorSpace();
        int value = space == null ? DataSpace.DATASPACE_UNKNOWN : space.getDataSpace();
        return value == DataSpace.DATASPACE_UNKNOWN ? DataSpace.DATASPACE_SRGB : value;
    }

    /** Frees the big memory; what takes long to make (the context and the programs) stays. */
    void rest() {
        reclaim();
        forgetPictures();
        for (Page page : spare) delete(page);
        spare.clear();
        external.releaseTexImage();
    }

    private void forgetPictures() {
        if (reader == null) return;
        use(nowhere);
        EGL14.eglDestroySurface(display, output);
        for (Frame frame : waiting) frame.close();
        waiting.clear();
        // Pictures the screen gives back later find their old list here and no longer count
        returned = new ConcurrentLinkedQueue<>();
        out = 0;
        reader.close();
        reader = null;
        output = null;
    }

    private void use(EGLSurface surface) {
        if (surface.equals(current)) return;
        need(EGL14.eglMakeCurrent(display, surface, surface, context), "eglMakeCurrent");
        current = surface;
    }

    private static int program(String vertex, String fragment) {
        int program = GLES30.glCreateProgram();
        for (int i = 0; i < 2; i++) {
            int shader = GLES30.glCreateShader(i == 0 ? GLES30.GL_VERTEX_SHADER : GLES30.GL_FRAGMENT_SHADER);
            GLES30.glShaderSource(shader, i == 0 ? vertex : fragment);
            GLES30.glCompileShader(shader);
            int[] ok = new int[1];
            GLES30.glGetShaderiv(shader, GLES30.GL_COMPILE_STATUS, ok, 0);
            need(ok[0] != 0, "shader: " + GLES30.glGetShaderInfoLog(shader));
            GLES30.glAttachShader(program, shader);
            GLES30.glDeleteShader(shader);
        }
        GLES30.glLinkProgram(program);
        int[] ok = new int[1];
        GLES30.glGetProgramiv(program, GLES30.GL_LINK_STATUS, ok, 0);
        need(ok[0] != 0, "program: " + GLES30.glGetProgramInfoLog(program));
        return program;
    }

    private static void check(String where) {
        int error = GLES30.glGetError();
        need(error == GLES30.GL_NO_ERROR, where + ": GL error 0x" + Integer.toHexString(error));
    }

    private static void need(boolean fine, String what) {
        if (!fine) throw new IllegalStateException(what + " failed (EGL 0x" + Integer.toHexString(EGL14.eglGetError()) + ")");
    }
}
