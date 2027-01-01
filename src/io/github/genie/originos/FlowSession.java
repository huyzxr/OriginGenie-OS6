package io.github.genie.originos;

import android.graphics.Bitmap;
import android.graphics.Matrix;
import android.graphics.Rect;
import android.graphics.RectF;
import android.hardware.DataSpace;
import android.hardware.HardwareBuffer;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.Looper;
import android.os.Process;
import android.view.AttachedSurfaceControl;
import android.view.Choreographer;
import android.view.SurfaceControl;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;

import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.List;

import kotlin.jvm.functions.Function1;

/**
 * One opening or closing of an app in the "Optimized" mode.
 *
 * <p>The layers are arranged as in 1.8, because the launcher and the system rely on them: the system moves the
 * proxy instead of the window, the window hangs below it in the stage, and the overlay with the bent picture
 * lies on top. How that picture is captured, timed, drawn and shown is new, see FlowClock and FlowCanvas.
 *
 * <p>Calls from the launcher may come on any thread. Pictures are made on one thread for all sessions.
 */
final class FlowSession implements Choreographer.VsyncCallback {

    // Limits and times of 1.8
    private static final long STALL_NS = 200_000_000L;
    private static final long LIMIT_NS = 4_000_000_000L;
    private static final long SETTLE_NS = 400_000_000L;
    private static final long NO_PICTURE_NS = 200_000_000L;
    private static final float REST = 0.002f;
    private static final float SAME = 60f;
    private static final double TURN = 0.15;
    private static final double REOPEN = 0.1;
    private static final double FADE = 0.035;
    private static final float CAPTURE_SCALE = 0.75f;
    private static final long LINGER_MS = 60L;
    private static final long REAP_MS = 3000L;
    private static final int FORGET = 4;
    private static final float HOLD = 0.06f;
    private static final float FLATTEN = 0.12f;

    private static final long LEAVE_NS = 40_000_000L;
    private static final double START = 0.12;
    /** An opening app is looked at this often, and half as often while nothing changes in it. */
    private static final long LOOK_NS = 33_000_000L;
    /** How long the big buffers are kept: on the home screen the next app is opened soon, in an app not. */
    private static final long KEEP_HOME_MS = 60_000L;
    private static final long KEEP_APP_MS = 5_000L;

    /** Time from the start of a frame until its picture has to be finished, as learned from the last ones. */
    private static final long SHORTEST_LEAD_NS = 7_000_000L;
    private static final long LONGEST_LEAD_NS = 16_000_000L;
    private static final long MARGIN_NS = 2_000_000L;
    private static long lead = SHORTEST_LEAD_NS;

    private static Handler worker;
    private static Handler looker;
    private static Handler asker;
    private static FlowCanvas canvas;
    private static volatile boolean broken;
    private static int failures;
    private static LayerCapture capture;
    private static int alive;
    private static Method setCornerRadius;
    private static Method isSameSurface;

    private final Object lock = new Object();
    private final WindowGeometry geometry;
    private final RectF startRect;
    private final float startAlpha;
    private final float fullRadius;
    private final float iconRadius;
    private final Config config;
    private final Function1<Integer, Float> progress;
    private final IBinder callback;
    private final FlyingIcon icon;
    private final View iconView;

    // Layers
    private final SurfaceControl anchor;
    private final SurfaceControl proxy;
    private final SurfaceControl holder;
    private final SurfaceControl stage;
    private final SurfaceControl overlay;

    // Guarded by lock
    private SurfaceControl leash;
    private final FlowMotion motion;
    private final FlowClock clock = new FlowClock();
    private volatile int handle = -1;
    private FlowSession previous;
    private boolean hosted;
    private boolean covering;
    private boolean ended;
    private boolean stock;
    private boolean turned;
    private int turns;
    private boolean leaving;
    private boolean invisible;
    private volatile boolean held;
    private volatile RectF dragged;
    private RectF dragStart;
    private volatile long restingSince;
    private float offsetX;
    private float offsetY;
    private int scrollAtOffset;

    // Only on the worker thread
    private final FlowMotion.Pose pose = new FlowMotion.Pose();
    private final FlowShape shape = new FlowShape();
    private final float[] shownShape = new float[FlowShape.SIZE + 2];
    private Choreographer choreographer;
    private FlowCanvas.Page page;
    private FlowCanvas.Page picture;
    private int fill;
    private int dataSpace = DataSpace.DATASPACE_SRGB;
    private ByteBuffer signature;
    private boolean fresh;
    private boolean usable;
    private boolean looking;
    private boolean secure;
    private long looked;
    private int calm;
    private float cover = -1f;
    private boolean started;
    private long firstTick;
    private long rhythm;
    private long lastTick;
    private long lastPresent;
    private double drawnTime;
    private double shownTime;
    private long leavingSince;
    private long heldSince;
    private float[] heldShape;
    private boolean asking;
    private boolean counted;

    // What the log shows
    private volatile int drawn;
    private int ticks;
    private int skipped;
    private long longest;
    private long firstShown;

    // ---- shared ------------------------------------------------------------------------------------------

    private static synchronized Handler worker() {
        if (worker == null) worker = thread("genie-flow", Process.THREAD_PRIORITY_URGENT_DISPLAY);
        return worker;
    }

    private static synchronized Handler looker() {
        if (looker == null) looker = thread("genie-look", Process.THREAD_PRIORITY_DISPLAY);
        return looker;
    }

    private static synchronized Handler asker() {
        if (asker == null) asker = thread("genie-ask", Process.THREAD_PRIORITY_DISPLAY);
        return asker;
    }

    private static Handler thread(String name, int priority) {
        HandlerThread thread = new HandlerThread(name, priority);
        thread.start();
        return new Handler(thread.getLooper());
    }

    /** Nothing that goes wrong here may take the launcher down. */
    private static Runnable guarded(Runnable work) {
        return () -> {
            try {
                work.run();
            } catch (Throwable t) {
                Log.INSTANCE.e("Optimized animation disturbed", t);
            }
        };
    }

    private static void post(Runnable work) {
        worker().post(guarded(work));
    }

    private static void postLater(Runnable work, long milliseconds) {
        worker().postDelayed(guarded(work), milliseconds);
    }

    /** False when this phone can't draw this way; the engine of 1.8 takes over then. */
    static boolean works() {
        return !broken;
    }

    /** Makes the connection to the graphics card before the first animation needs it. */
    static void warm() {
        post(() -> {
            try {
                canvas();
            } catch (Throwable t) {
                broken = true;
                Log.INSTANCE.e("This phone can't draw the optimized animation, the original one is used", t);
            }
        });
    }

    private static FlowCanvas canvas() throws Exception {
        if (canvas == null) {
            FlowCanvas made = new FlowCanvas();
            made.test();
            canvas = made;
            Log.INSTANCE.i("Optimized animation is ready");
        }
        return canvas;
    }

    private static final Runnable REST_CANVAS = new Runnable() {
        @Override
        public void run() {
            if (canvas == null || alive > 0) return;
            try {
                canvas.rest();
            } catch (Throwable t) {
                Log.INSTANCE.e("Buffers not freed", t);
            }
        }
    };

    private static synchronized LayerCapture capture() {
        if (capture == null) capture = new LayerCapture();
        return capture;
    }

    private static SurfaceControl layer(String name, SurfaceControl parent) {
        return new SurfaceControl.Builder().setName(name).setParent(parent).build();
    }

    private static void sharp(SurfaceControl.Transaction t, SurfaceControl layer) {
        try {
            if (setCornerRadius == null) {
                setCornerRadius = SurfaceControl.Transaction.class.getMethod("setCornerRadius",
                        SurfaceControl.class, float.class);
            }
            setCornerRadius.invoke(t, layer, 0f);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    // ---- start -------------------------------------------------------------------------------------------

    FlowSession(SurfaceControl root, SurfaceControl leash, WindowGeometry geometry, RectF startRect,
            float startAlpha, float fullRadius, float iconRadius, boolean opening, LegSpec leg, Config config,
            Function1<Integer, Float> progress, IBinder callback, FlyingIcon icon) {
        this.leash = leash;
        this.geometry = geometry;
        this.startRect = startRect;
        this.startAlpha = startAlpha;
        this.fullRadius = fullRadius;
        this.iconRadius = iconRadius;
        this.config = config;
        this.progress = progress;
        this.callback = callback;
        this.icon = icon;
        iconView = icon == null ? null : (View) part(icon, "view");
        motion = new FlowMotion(geometry.getWidth(), geometry.getHeight(), geometry.getIcon(), startRect, opening,
                leg, config.getClose().getSpeed(), config.getLift());
        anchor = layer("Genie anchor", root);
        proxy = layer("Genie proxy", anchor);
        holder = layer("Genie holder", proxy);
        stage = layer("Genie stage", holder);
        overlay = new SurfaceControl.Builder().setName("Genie overlay").setParent(anchor)
                .setBufferSize(geometry.getWidth(), geometry.getHeight()).setFormat(-3).build();
    }

    /** FlyingIcon belongs to 1.8 and keeps these to itself. */
    private static Object part(FlyingIcon icon, String name) {
        try {
            Field field = FlyingIcon.class.getDeclaredField(name);
            field.setAccessible(true);
            return field.get(icon);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    float getIconRadius() {
        return iconRadius;
    }

    IBinder getCallback() {
        return callback;
    }

    SurfaceControl getProxy() {
        return proxy;
    }

    int getHandle() {
        return handle;
    }

    boolean isOpening() {
        synchronized (lock) {
            return motion.isOpening();
        }
    }

    float speed(boolean opening) {
        return config.style(opening).getSpeed();
    }

    RectF icon() {
        synchronized (lock) {
            return new RectF(geometry.getIcon());
        }
    }

    boolean owns(SurfaceControl other) {
        try {
            if (isSameSurface == null) {
                isSameSurface = SurfaceControl.class.getMethod("isSameSurface", SurfaceControl.class);
            }
            return other != null && (Boolean) isSameSurface.invoke(leash, other);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    /** True when the next animation goes on where the finger took this one. */
    boolean precedes(SurfaceControl window, RectF target) {
        if (!held) return false;
        RectF own = geometry.getIcon();
        return owns(window) || (Math.abs(target.centerX() - own.centerX()) < SAME
                && Math.abs(target.centerY() - own.centerY()) < SAME);
    }

    boolean continuesFrom(SurfaceControl window, RectF start) {
        RectF from = dragged;
        if (!held || start.width() <= geometry.getIcon().width() * 1.2f) return false;
        return owns(window) || (from != null && Math.abs(start.centerX() - from.centerX()) < SAME
                && Math.abs(start.centerY() - from.centerY()) < SAME
                && Math.abs(start.width() - from.width()) < SAME);
    }

    void takeOver(FlowSession other) {
        previous = other;
    }

    /** Puts the layers in place. What is on the screen stays the same until the first picture is there. */
    void attach() {
        boolean opening = motion.isOpening();
        SurfaceControl.Transaction t = new SurfaceControl.Transaction();
        t.setLayer(anchor, 3).setVisibility(anchor, true);
        place(t, proxy, startRect, startAlpha);
        boolean seen = previous == null && (!opening || icon == null);
        t.setLayer(holder, 0).setVisibility(holder, true).setVisibility(stage, true)
                .setAlpha(holder, seen ? 1f : 0f);
        t.setLayer(overlay, 1).setAlpha(overlay, 0f).setVisibility(overlay, true);
        if (opening) host(t, leash);
        t.apply();
        t.close();
        post(this::prepare);
        if (!opening) look();
    }

    /** First thing on the worker: everything the first picture needs, and for an opening that picture itself. */
    private void prepare() {
        alive++;
        counted = true;
        // A busy moment in the last animation need not come again
        if (alive == 1) lead = Math.max(SHORTEST_LEAD_NS, lead - 2 * MARGIN_NS);
        worker().removeCallbacks(REST_CANVAS);
        synchronized (lock) {
            if (ended || stock) return;
        }
        try {
            FlowCanvas canvas = canvas();
            usable = canvas.size(geometry.getWidth(), geometry.getHeight(), motion.isOpening() ? null : asker()::post);
            if (icon != null) {
                picture = canvas.icon((Bitmap) part(icon, "picture"));
                fill = (Integer) part(icon, "background");
            }
            FlowSession before = previous;
            if (before != null) {
                cover = before.cover;
                dataSpace = before.dataSpace;
                if (page == null && before.page != null) page = before.page.share();
            } else if (motion.isOpening() && icon != null) {
                // The icon lies there as a sheet already, so the launcher can hide its own
                synchronized (lock) {
                    motion.at(0.0, pose);
                }
                shape(0.0);
                show(cover(0.0), null);
            }
        } catch (Throwable t) {
            fail(t);
        }
    }

    void begin(int handle) {
        this.handle = handle;
        post(() -> {
            synchronized (lock) {
                if (ended || stock) return;
            }
            choreographer = Choreographer.getInstance();
            choreographer.postVsyncCallback(this);
            if (page == null || motion.isOpening()) look();
        });
    }

    // ---- what the launcher reports -----------------------------------------------------------------------

    void adopt(SurfaceControl next) {
        synchronized (lock) {
            if (ended) return;
            leash = next;
            SurfaceControl.Transaction t = new SurfaceControl.Transaction();
            host(t, next);
            t.apply();
            t.close();
        }
        post(this::look);
    }

    void reverse(boolean opening, LegSpec leg) {
        synchronized (lock) {
            if (opening != motion.isOpening()) {
                // The place on the screen stays, only the direction changes
                motion.reverse(opening, leg == null ? usual(opening) : leg, shownTime, clock.at(System.nanoTime()));
                clock.restart();
                turned = true;
                turns++;
            }
            if (leaving) {
                leaving = false;
                leavingSince = 0L;
                invisible = false;
                covering = false;
            }
        }
    }

    /** The springs 1.8 uses when the launcher does not say. */
    private static LegSpec usual(boolean opening) {
        SpringSpec.Companion make = SpringSpec.Companion;
        if (opening) {
            SpringSpec spring = make.of(0.4273f, -0.0909f, 0f, null);
            return new LegSpec(spring, spring, spring, make.of(0.3865f, 0f, 0f, null));
        }
        SpringSpec spring = make.of(0.7499f, 0.1364f, 0f, null);
        return new LegSpec(spring, spring, make.of(0.855f, 0.1364f, 0f, null),
                make.of(0.9065f, -0.0476f, 0f, new float[]{0.4f, 0f, 0.6f, 1f}));
    }

    void retarget(RectF target) {
        synchronized (lock) {
            motion.retarget(target);
        }
    }

    /** Another animation starts, or the launcher fades its icons: this closing may go. */
    void leave(boolean landed) {
        synchronized (lock) {
            if (ended || stock || leaving || motion.isOpening()) return;
            if (!landed || restingSince != 0L) leaving = true;
        }
    }

    /**
     * The home screen moves sideways below a closing app. 1.8 drops the picture then. Here it moves along, in
     * the very frame in which the launcher draws its page at the new place.
     */
    void shift(float x, float y) {
        synchronized (lock) {
            if (ended || stock) return;
            if (x == offsetX && y == offsetY) return;
            offsetX = x;
            offsetY = y;
            ViewGroup pages = Pages.find(iconView);
            if (pages != null) {
                scrollAtOffset = pages.getScrollX();
                // Should this have come between two frames, there has to be one to go with
                pages.invalidate();
            }
            moveOverlay(x, y);
        }
    }

    private void moveOverlay(float x, float y) {
        SurfaceControl.Transaction t = new SurfaceControl.Transaction().setPosition(overlay, x, y);
        AttachedSurfaceControl window = iconView == null || !Looper.getMainLooper().isCurrentThread()
                ? null : iconView.getRootSurfaceControl();
        if (window == null || !window.applyTransactionOnDraw(t)) t.apply();
    }

    /** Finds the launcher's pages, whose scroll position says where the icons are. */
    private static final class Pages {
        private static WeakReference<ViewGroup> found = new WeakReference<>(null);
        private static WeakReference<View> searched = new WeakReference<>(null);

        static ViewGroup find(View inside) {
            if (inside == null || !Looper.getMainLooper().isCurrentThread()) return null;
            View root = inside.getRootView();
            ViewGroup known = found.get();
            if (known != null && known.isAttachedToWindow()) return known;
            if (searched.get() == root) return null;
            searched = new WeakReference<>(root);
            known = search(root, 0);
            found = new WeakReference<>(known);
            return known;
        }

        private static ViewGroup search(View view, int depth) {
            if (!(view instanceof ViewGroup) || depth > 12) return null;
            for (Class<?> type = view.getClass(); type != ViewGroup.class; type = type.getSuperclass()) {
                if (type.getSimpleName().equals("Workspace")) return (ViewGroup) view;
            }
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                ViewGroup hit = search(group.getChildAt(i), depth + 1);
                if (hit != null) return hit;
            }
            return null;
        }
    }

    // ---- pictures ----------------------------------------------------------------------------------------

    @Override
    public void onVsync(Choreographer.FrameData data) {
        try {
            tick(data);
        } catch (Throwable t) {
            fail(t);
        }
    }

    private void tick(Choreographer.FrameData data) throws Exception {
        long now = data.getFrameTimeNanos();
        boolean opening;
        boolean landed;
        boolean away;
        double seconds;
        Choreographer.FrameTimeline slot;
        synchronized (lock) {
            if (ended || stock) return;
            if (held) {
                hover(data);
                return;
            }
            if (firstTick == 0L) {
                firstTick = lastTick = now;
                clock.start(now);
                rhythm = period(data);
            }
            ticks++;
            longest = Math.max(longest, now - lastTick);
            seconds = Math.min(Math.max(now - lastTick, 0L) * 1e-9, 0.1);
            lastTick = now;
            clock.tick(now);
            ask();

            slot = slot(data);
            // The system's own picture of this moment is one frame younger than what it reports
            // (the same span throughout, even if the screen changes its rhythm on the way)
            long moment = slot.getExpectedPresentationTimeNanos() - rhythm;
            opening = motion.isOpening();
            if (turned || (!started && canDraw(opening))) anchorClock(opening, moment, seconds);
            drawnTime = Math.max(0.0, clock.shown(moment));
            motion.at(drawnTime, pose);
            landed = !opening && pose.openness < REST
                    && Math.abs(pose.centerY - geometry.getIcon().centerY()) < 1.5f;
            long since = now - firstTick;
            if (!landed && ((!clock.moved() && since > STALL_NS) || since > LIMIT_NS)) {
                Log.INSTANCE.i("Stock animation kept: moved=" + clock.moved());
                showStock();
                return;
            }
            if (leaving) fade(now);
            away = invisible;
            if (!landed || drawn == 0) restingSince = 0L;
            else if (restingSince == 0L) restingSince = now;
        }
        if (covering && icon != null) icon.keepHidden();
        boolean settled = restingSince != 0L && now - restingSince > SETTLE_NS;
        if (!away && !settled) {
            if (opening) lookAgain(now);
            else if (page == null) look();
            if (secure) {
                Log.INSTANCE.i("Stock animation kept: the window is secure");
                showStock();
                return;
            }
            if (canDraw(opening)) {
                shape(seconds);
                show(cover(seconds), slot);
            } else if (now - firstTick > NO_PICTURE_NS) {
                Log.INSTANCE.i("Stock animation kept: window can't be captured");
                showStock();
                return;
            }
        }
        choreographer.postVsyncCallback(this);
    }

    private boolean canDraw(boolean opening) {
        return page != null || (opening && icon != null);
    }

    private static long period(Choreographer.FrameData data) {
        Choreographer.FrameTimeline[] slots = data.getFrameTimelines();
        if (slots.length < 2) return 8_333_333L;
        long period = slots[1].getExpectedPresentationTimeNanos() - slots[0].getExpectedPresentationTimeNanos();
        return Math.min(Math.max(period, 4_000_000L), 20_000_000L);
    }

    /**
     * When the picture will be on the screen: the first moment for which it is surely finished in time. That is
     * sooner than the moment the system suggests, so fewer pictures are under way and the buffers last. No two
     * pictures are made for the same moment.
     */
    private Choreographer.FrameTimeline slot(Choreographer.FrameData data) {
        lead = Math.max(lead, Math.min(canvas == null ? 0L : canvas.slowest() + MARGIN_NS, LONGEST_LEAD_NS));
        long start = data.getFrameTimeNanos();
        long after = lastPresent + period(data) / 2;
        Choreographer.FrameTimeline best = data.getPreferredFrameTimeline();
        for (Choreographer.FrameTimeline slot : data.getFrameTimelines()) {
            best = slot;
            if (slot.getDeadlineNanos() - start >= lead && slot.getExpectedPresentationTimeNanos() > after) break;
        }
        return best;
    }

    /** Decides where the first picture, or the first one after a turn, starts out. Called with the lock. */
    private void anchorClock(boolean opening, long moment, double seconds) {
        double raw = clock.at(moment);
        if (turned) {
            shape.continueFrom(shape.values, opening ? REOPEN : TURN);
            clock.holdBack(raw - seconds, moment);
        } else if (previous != null) {
            shape.continueFrom(previous.shape.values, opening ? REOPEN : TURN);
            clock.holdBack(raw, moment);
        } else if (opening) {
            // The sheet on the icon has not moved yet
            clock.holdBack(raw, moment);
        } else {
            // Until now the system showed its plain window: go on right where that one is, and as flat as it
            RectF plain = new RectF();
            motion.plain(raw, plain);
            FlowShape flat = new FlowShape();
            flat.flat(plain, fullRadius * plain.width() / geometry.getWidth(), null, 0f);
            shape.continueFrom(flat.values, START);
        }
        turned = false;
        started = true;
    }

    private void shape(double seconds) {
        shape.bend(motion, pose, geometry, config.style(pose.opening), config.getCorners(), iconRadius, fullRadius,
                seconds);
    }

    private float cover(double seconds) {
        float wanted = page == null ? 1f : Curves.INSTANCE.iconCover(pose.openness, pose.opening);
        if (cover >= 0f) {
            float step = (float) (seconds / FADE);
            wanted = Math.max(cover - step, Math.min(cover + step, wanted));
        }
        return cover = wanted;
    }

    /** Draws the sheet and hands it to the screen, for the given moment or as soon as possible. */
    private void show(float cover, Choreographer.FrameTimeline slot) throws Exception {
        float opacity = icon != null ? 1f : Curves.INSTANCE.ease((pose.openness - 0.03f) / 0.14f);
        FlowCanvas canvas = canvas();
        if (!usable) usable = canvas.size(geometry.getWidth(), geometry.getHeight(), motion.isOpening() ? null : asker()::post);
        float[] look = Arrays.copyOf(shape.values, shownShape.length);
        look[FlowShape.SIZE] = cover;
        look[FlowShape.SIZE + 1] = opacity;
        boolean same = !fresh && covering && Arrays.equals(look, shownShape);
        if (same) return;
        if (!usable || !canvas.free()) {
            skipped++;
            return;
        }
        float wide = geometry.getIcon().width();
        float size = pose.opening ? wide : FlowMotion.within(shape.width(0.5f), wide, 2f * wide);
        FlowCanvas.Frame frame = canvas.draw(shape, page, opacity, picture, fill, cover, size,
                slot == null ? 0L : lastTick);
        boolean sent = false;
        SurfaceControl.Transaction t = new SurfaceControl.Transaction();
        try {
            synchronized (lock) {
                if (ended || stock) return;
                if (!hosted) host(t, leash);
                if (!covering) {
                    t.setAlpha(overlay, 1f).setAlpha(holder, 0f);
                    if (icon != null) icon.showOriginal(false);
                    covering = true;
                }
                if (previous != null) {
                    previous.vanish(t);
                    previous = null;
                }
                if (slot != null) {
                    t.setFrameTimeline(slot.getVsyncId());
                    lastPresent = slot.getExpectedPresentationTimeNanos();
                    shownTime = drawnTime;
                }
                t.setDataSpace(overlay, dataSpace);
                t.setBuffer(overlay, frame.buffer, frame.ready, frame::released);
                t.apply();
                sent = true;
                drawn++;
                if (firstShown == 0L) firstShown = System.nanoTime();
            }
            System.arraycopy(look, 0, shownShape, 0, look.length);
            fresh = false;
        } finally {
            t.close();
            if (!sent) canvas.drop(frame);
        }
    }

    /** 40 ms from visible to gone. Called with the lock. */
    private void fade(long now) {
        if (invisible) return;
        if (leavingSince == 0L) leavingSince = now;
        float left = Math.max(0f, 1f - (now - leavingSince) / (float) LEAVE_NS);
        new SurfaceControl.Transaction().setAlpha(overlay, left).apply();
        if (left == 0f) {
            invisible = true;
            leavingSince = 0L;
        }
    }

    /** Asks how far the system's animation is, without making the pictures wait for the answer. */
    private void ask() {
        if (asking) return;
        asking = true;
        int which = handle;
        int turn = turns;
        asker().post(() -> {
            long before = System.nanoTime();
            float value = Float.NaN;
            try {
                value = progress.invoke(which);
            } catch (Throwable t) {
                Log.INSTANCE.e("No progress", t);
            }
            long asked = before + (System.nanoTime() - before) / 2;
            float answer = value;
            post(() -> {
                asking = false;
                synchronized (lock) {
                    if (ended || stock || held || turn != turns || turned) return;
                    double jump = clock.report(motion, answer, asked);
                    // The system was ahead or behind: the pictures slide there instead of jumping
                    if (jump != 0.0 && started) {
                        long moment = Math.max(lastPresent, asked);
                        clock.holdBack(clock.heldBack(moment) + jump, moment);
                    }
                }
            });
        });
    }

    // ---- the window's content ----------------------------------------------------------------------------

    private void lookAgain(long now) {
        if (looking) return;
        long pause = calm >= 2 ? 2 * LOOK_NS : LOOK_NS;
        if (page != null && now - looked < pause) return;
        look();
    }

    private void look() {
        if (!Thread.currentThread().equals(worker().getLooper().getThread())) {
            // The closing window is looked at right away, before the worker has its turn
            look(0L);
            return;
        }
        if (looking) return;
        look(System.nanoTime());
    }

    private void look(long now) {
        SurfaceControl layer;
        synchronized (lock) {
            if (ended || stock) return;
            layer = hosted ? stage : leash;
        }
        looking = true;
        looked = now;
        looker().post(() -> {
            Bitmap taken = null;
            boolean refused = false;
            try {
                taken = capture().take(layer, new Rect(0, 0, geometry.getWidth(), geometry.getHeight()),
                        CAPTURE_SCALE, true);
            } catch (LayerCapture.SecureContent e) {
                refused = true;
            } catch (Throwable t) {
                Log.INSTANCE.e("Window not captured", t);
            }
            Bitmap result = taken;
            boolean hidden = refused;
            post(() -> {
                looking = false;
                secure |= hidden;
                if (result != null) keep(result);
            });
        });
    }

    private void keep(Bitmap taken) {
        synchronized (lock) {
            if (ended || stock) return;
        }
        try (HardwareBuffer buffer = taken.getHardwareBuffer()) {
            FlowCanvas canvas = canvas();
            boolean opening = motion.isOpening();
            // By now the last copy is finished, so looking at it does not hold anything up
            if (opening && page != null && !fresh) {
                ByteBuffer seen = canvas.signature(page);
                calm = FlowCanvas.same(seen, signature) ? calm + 1 : 0;
                signature = seen;
            }
            FlowCanvas.Page next = canvas.page(buffer, page);
            if (page == null && !FlowCanvas.filled(canvas.signature(next))) {
                // The app has not drawn anything yet
                canvas.recycle(next);
                return;
            }
            page = next;
            dataSpace = FlowCanvas.dataSpace(taken);
            fresh = true;
        } catch (Throwable t) {
            fail(t);
        }
    }

    // ---- the finger takes the window ---------------------------------------------------------------------

    boolean hold(List<Float> state) {
        synchronized (lock) {
            RectF rect = new RectF();
            float alpha = state == null ? -1f : interrupted(state, rect);
            if (alpha < 0f || ended || stock || held || leaving || !covering || icon == null || !leash.isValid()) {
                return false;
            }
            held = true;
            SurfaceControl.Transaction t = new SurfaceControl.Transaction();
            t.reparent(holder, anchor).setAlpha(holder, 0f).reparent(proxy, null);
            host(t, leash);
            place(t, leash, rect, alpha);
            t.apply();
            t.close();
            dragged = rect;
            return true;
        }
    }

    void placed(Matrix matrix) {
        RectF from = dragged;
        if (from == null || !held) return;
        RectF to = new RectF(0f, 0f, geometry.getWidth(), from.height() / from.width() * geometry.getWidth());
        if (matrix.mapRect(to) && !to.isEmpty()) dragged = to;
    }

    void cropped(int height) {
        RectF from = dragged;
        if (from == null || !held) return;
        dragged = new RectF(from.left, from.top, from.right,
                from.top + height * from.width() / geometry.getWidth());
    }

    /** The sheet follows the finger and becomes flat, then the real window takes its place. */
    private void hover(Choreographer.FrameData data) {
        long now = data.getFrameTimeNanos();
        lastTick = now;
        if (heldSince == 0L) {
            heldSince = now;
            heldShape = shape.values.clone();
        }
        float rest = 1f - Curves.INSTANCE.ease(((now - heldSince) * 1e-9f - HOLD) / FLATTEN);
        if (rest <= 0f) {
            post(() -> end(null));
            return;
        }
        try {
            RectF rect = dragged;
            if (rect != null) {
                if (dragStart == null) dragStart = new RectF(rect);
                float[] bent = heldShape.clone();
                bent[0] += rect.top - dragStart.top;
                bent[1] += rect.bottom - dragStart.bottom;
                bent[FlowShape.LEFT] += rect.left - dragStart.left;
                bent[FlowShape.RIGHT] += rect.right - dragStart.right;
                shape.flat(rect, fullRadius * rect.width() / geometry.getWidth(), bent, rest);
                show(Math.max(0f, cover), slot(data));
            }
            choreographer.postVsyncCallback(this);
        } catch (Throwable t) {
            Log.INSTANCE.e("Handover failed", t);
            post(() -> end(null));
        }
    }

    // ---- end ---------------------------------------------------------------------------------------------

    private void fail(Throwable t) {
        // Once may be bad luck with a window that is just going away; twice is this phone
        if (++failures >= 2) broken = true;
        Log.INSTANCE.e(broken ? "From now on the original animation is used" : "Stock animation kept", t);
        showStock();
    }

    private void showStock() {
        synchronized (lock) {
            if (ended || stock) return;
            stock = true;
            SurfaceControl.Transaction t = new SurfaceControl.Transaction().setAlpha(holder, 1f)
                    .reparent(overlay, null);
            if (previous != null) previous.vanish(t);
            previous = null;
            if (!hosted) host(t, leash);
            t.apply();
            t.close();
            if (icon != null) icon.showOriginal(true);
        }
        releaseOverlay();
    }

    /** Disappears in the same moment in which the next session shows its first picture. */
    private void vanish(SurfaceControl.Transaction t) {
        synchronized (lock) {
            if (ended) return;
            ended = true;
            if (overlay.isValid()) t.reparent(overlay, null);
        }
        finish();
        releaseOverlay();
        postLater(() -> reap(1, true), REAP_MS);
    }

    void end(List<Float> state) {
        boolean lingers;
        synchronized (lock) {
            if (ended) return;
            ended = true;
            boolean opening = motion.isOpening();
            RectF rect = new RectF();
            float alpha = state == null ? -1f : interrupted(state, rect);
            SurfaceControl.Transaction t = new SurfaceControl.Transaction();
            boolean closed = alpha < 0f && !opening && !held && leash.isValid();
            if (closed) {
                host(t, leash);
                t.setAlpha(holder, 0f);
            } else if (leash.isValid()) {
                if (hosted) t.reparent(leash, anchor);
                if (alpha >= 0f) place(t, leash, rect, alpha);
                else if (!held) place(t, leash, new RectF(0f, 0f, geometry.getWidth(), geometry.getHeight()), 1f);
            }
            lingers = icon != null && !stock && state == null && !opening && !held;
            if (previous != null) previous.vanish(t);
            previous = null;
            if (!lingers && overlay.isValid()) t.reparent(overlay, null);
            if (!closed) t.reparent(holder, null).reparent(proxy, null);
            t.apply();
            t.close();
        }
        if (icon != null) {
            if (lingers) icon.retire();
            else icon.showOriginal(true);
        }
        finish();
        if (lingers) {
            followPages();
            postLater(() -> {
                new SurfaceControl.Transaction().reparent(overlay, null).apply();
                releaseOverlay();
            }, LINGER_MS);
        } else {
            releaseOverlay();
        }
        postLater(() -> reap(1, false), REAP_MS);
    }

    /**
     * The launcher stops reporting its pages with the end of the animation, but they may still be rolling while
     * the last picture waits for the real icon to be drawn. Until then it is moved with them.
     */
    private void followPages() {
        if (iconView == null || (offsetX == 0f && offsetY == 0f)) return;
        iconView.post(guarded(() -> {
            ViewGroup pages = Pages.find(iconView);
            if (pages == null) return;
            ViewTreeObserver observer = pages.getViewTreeObserver();
            ViewTreeObserver.OnPreDrawListener follow = () -> {
                try {
                    if (overlay.isValid()) moveOverlay(offsetX - (pages.getScrollX() - scrollAtOffset), offsetY);
                } catch (Throwable t) {
                    Log.INSTANCE.e("Overlay not moved", t);
                }
                return true;
            };
            observer.addOnPreDrawListener(follow);
            iconView.postDelayed(() -> {
                ViewTreeObserver now = observer.isAlive() ? observer : pages.getViewTreeObserver();
                now.removeOnPreDrawListener(follow);
            }, LINGER_MS);
        }));
    }

    private void finish() {
        post(() -> {
            if (choreographer != null) choreographer.removeVsyncCallback(this);
            Log.INSTANCE.i("Flow finished: frames=" + drawn + " ticks=" + ticks + " skipped=" + skipped
                    + " longest=" + longest / 1_000_000L + "ms first="
                    + (firstShown == 0L || firstTick == 0L ? -1L : (firstShown - firstTick) / 1_000_000L)
                    + "ms openness=" + pose.openness + " stock=" + stock + " held=" + held);
        });
    }

    private void releaseOverlay() {
        post(() -> {
            if (!counted) return;
            counted = false;
            alive--;
            if (canvas != null) {
                canvas.recycle(page);
                canvas.delete(picture);
            }
            page = null;
            picture = null;
            postLater(overlay::release, 200L);
            worker().removeCallbacks(REST_CANVAS);
            worker().postDelayed(REST_CANVAS, motion.isOpening() ? KEEP_APP_MS : KEEP_HOME_MS);
        });
    }

    /** The launcher still needs the window's layers for a moment; they go when it has let go of them. */
    private void reap(int waited, boolean handedOver) {
        if (!handedOver && leash.isValid() && (motion.isOpening() || waited < FORGET)) {
            postLater(() -> reap(waited + 1, false), REAP_MS);
            return;
        }
        new SurfaceControl.Transaction().reparent(anchor, null).apply();
        for (SurfaceControl layer : new SurfaceControl[]{stage, holder, proxy, anchor}) layer.release();
    }

    // ---- layers ------------------------------------------------------------------------------------------

    private void host(SurfaceControl.Transaction t, SurfaceControl window) {
        t.reparent(window, stage).setPosition(window, 0f, 0f).setScale(window, 1f, 1f).setCrop(window, null)
                .setAlpha(window, 1f).setVisibility(window, true);
        sharp(t, window);
        hosted = true;
    }

    private void place(SurfaceControl.Transaction t, SurfaceControl layer, RectF rect, float alpha) {
        float scale = rect.width() / geometry.getWidth();
        int high = (int) Math.min(geometry.getHeight(), rect.height() / scale);
        t.setPosition(layer, rect.left, rect.top).setScale(layer, scale, scale)
                .setCrop(layer, new Rect(0, 0, geometry.getWidth(), high)).setAlpha(layer, alpha)
                .setVisibility(layer, true);
    }

    /** Where the system stopped the window: fills the rectangle and returns the opacity, or -1. */
    private static float interrupted(List<Float> state, RectF rect) {
        int at = state.size() > 15 ? 10 : 0;
        if (state.size() < at + 6) return -1f;
        rect.set(state.get(at), state.get(at + 1), state.get(at + 2), state.get(at + 3));
        float alpha = state.get(at + 5);
        if (!(Float.isFinite(rect.left) && Float.isFinite(rect.top) && Float.isFinite(rect.right)
                && Float.isFinite(rect.bottom) && Float.isFinite(alpha)) || rect.isEmpty()) return -1f;
        return FlowMotion.within(alpha, 0f, 1f);
    }
}
