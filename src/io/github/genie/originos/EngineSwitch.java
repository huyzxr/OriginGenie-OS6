package io.github.genie.originos;

import android.content.SharedPreferences;
import android.graphics.Matrix;
import android.graphics.Rect;
import android.graphics.RectF;
import android.os.IBinder;
import android.view.SurfaceControl;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;

import kotlin.Unit;
import kotlin.jvm.functions.Function0;
import kotlin.jvm.functions.Function1;
import kotlin.jvm.internal.DefaultConstructorMarker;

/**
 * Stands between the launcher hooks and the two animation engines.
 *
 * <p>"Unoptimized" is GenieController with everything behind it, exactly as in OriginGenie 1.8.
 * "Optimized" is SmoothController, a changed copy of it (the engine of 3.2.0). HookEntry talks to this class as if it were the
 * GenieController it was written for; patch_smali.py only exchanges the name there.
 *
 * <p>Which of the two animates is decided when an animation starts, and only changes while the other one
 * has nothing on the screen. Everything the launcher reports afterwards goes to both: a report about an
 * animation that an engine did not start itself means nothing to it.
 */
public final class EngineSwitch {

    /** Key in the module's settings file, the one 3.2.0 used, so a choice made there is kept. */
    public static final String PREF_SMOOTH = "engine_optimized";
    public static final boolean SMOOTH_BY_DEFAULT = true;

    /** An animation never lasts this long; one still listed after it was lost and may not block the switch. */
    private static final long STUCK_MS = 10_000L;

    private static volatile boolean wanted = SMOOTH_BY_DEFAULT;

    private final Function0<Config> settings;
    private final GenieController original;
    /** Null when it could not be set up; the original then does everything. */
    private final SmoothController smooth;
    private final HomePicture home;
    private Function0<Boolean> originalIdle;
    private Function0<Boolean> smoothIdle;
    private Config current;
    private boolean smoothActive;
    private long lastStart;

    /** What the launcher hook keeps between the start of an animation and its return. */
    public static final class Pending {
        private final Object engines;

        private Pending(Object engines) {
            this.engines = engines;
        }
    }

    /** Called with the signature of GenieController's constructor as HookEntry uses it. */
    public EngineSwitch(LauncherContract contract, Function0<Config> settings, Function1<?, ?> progress,
            Function0<?> launcherSurface, int defaults, DefaultConstructorMarker marker) {
        this.settings = settings;
        // Both get the settings that were read to pick the engine, so they are not read a second time
        Function0<Config> read = () -> current;
        original = new GenieController(contract, read, progress, launcherSurface, defaults, marker);
        SmoothController made = null;
        try {
            made = new SmoothController(contract, read, progress, launcherSurface, defaults, marker);
        } catch (Throwable t) {
            Log.INSTANCE.e("The optimized animation is not available, the original one is used", t);
        }
        smooth = made;
        home = shareHome();
        GeniePerf.setOptimized(false);
    }

    /** HookEntry passes the settings file on every time it reads it. */
    public static void read(SharedPreferences prefs) {
        try {
            wanted = prefs.getBoolean(PREF_SMOOTH, SMOOTH_BY_DEFAULT);
        } catch (Throwable t) {
            wanted = SMOOTH_BY_DEFAULT;
        }
    }

    /**
     * Both engines tell the picture of the home screen, which the settings screen shows, when a close has
     * landed. They share one, and it is only taken while neither of them draws.
     */
    @SuppressWarnings("unchecked")
    private HomePicture shareHome() {
        HomePicture first = original.getHome();
        if (smooth == null) return first;
        try {
            Field idle = HomePicture.class.getDeclaredField("idle");
            idle.setAccessible(true);
            originalIdle = (Function0<Boolean>) idle.get(first);
            smoothIdle = (Function0<Boolean>) idle.get(smooth.getHome());
            HomePicture shared = new HomePicture(() -> originalIdle.invoke() && smoothIdle.invoke());
            put(GenieController.class, original, shared);
            put(SmoothController.class, smooth, shared);
            return shared;
        } catch (Throwable t) {
            Log.INSTANCE.e("The engines do not share the picture of the home screen", t);
            return first;
        }
    }

    private static void put(Class<?> type, Object engine, HomePicture shared) throws Exception {
        Field field = type.getDeclaredField("home");
        field.setAccessible(true);
        field.set(engine, shared);
    }

    /** Reads the settings and picks the engine for the animation about to start. */
    private void choose() {
        current = settings.invoke();
        boolean next = wanted && smooth != null;
        long now = System.nanoTime() / 1_000_000L;
        if (next != smoothActive && (idle() || now - lastStart > STUCK_MS)) {
            smoothActive = next;
            GeniePerf.setOptimized(next);
            Log.INSTANCE.i(next ? "Optimized animation is on" : "Original 1.8 animation is on");
        }
        lastStart = now;
    }

    private boolean idle() {
        Function0<Boolean> active = smoothActive ? smoothIdle : originalIdle;
        return active == null || active.invoke();
    }

    /** Asked once, when the launcher starts: the time to get the chosen engine ready. */
    public HomePicture getHome() {
        try {
            choose();
        } catch (Throwable t) {
            Log.INSTANCE.e("The settings can't be read yet", t);
        }
        return home;
    }

    public Pending beforeStart(Object transition) {
        if (transition == null) return null;
        choose();
        Object pending = smoothActive ? smooth.beforeStart(transition) : original.beforeStart(transition);
        return pending == null ? null : new Pending(pending);
    }

    public void afterStart(Pending pending, int handle) {
        if (pending.engines instanceof SmoothController.Pending) {
            smooth.afterStart((SmoothController.Pending) pending.engines, handle);
        } else {
            original.afterStart((GenieController.Pending) pending.engines, handle);
        }
    }

    public Function0<Unit> beforeReversal(int handle, boolean opening, Object data) {
        Function0<Unit> first = original.beforeReversal(handle, opening, data);
        if (smooth == null) return first;
        Function0<Unit> second = smooth.beforeReversal(handle, opening, data);
        return () -> {
            first.invoke();
            return second.invoke();
        };
    }

    public void reversed(int handle, boolean opening, Object data) {
        original.reversed(handle, opening, data);
        if (smooth != null) smooth.reversed(handle, opening, data);
    }

    public void retargeted(int handle, RectF icon) {
        original.retargeted(handle, icon);
        if (smooth != null) smooth.retargeted(handle, icon);
    }

    public void shifted(int handle, float x, float y) {
        original.shifted(handle, x, y);
        if (smooth != null) smooth.shifted(handle, x, y);
    }

    public void faded(int handle, float opacity) {
        original.faded(handle, opacity);
        if (smooth != null) smooth.faded(handle, opacity);
    }

    public ArrayList<Object> leashesReplaced(int handle, List<?> leashes) {
        ArrayList<Object> replaced = original.leashesReplaced(handle, leashes);
        return replaced != null || smooth == null ? replaced : smooth.leashesReplaced(handle, leashes);
    }

    public void interrupted(int handle, List<Float> state) {
        original.interrupted(handle, state);
        if (smooth != null) smooth.interrupted(handle, state);
    }

    public boolean getWaits() {
        return original.getWaits() || (smooth != null && smooth.getWaits());
    }

    public void placed(SurfaceControl surface, Matrix matrix) {
        original.placed(surface, matrix);
        if (smooth != null) smooth.placed(surface, matrix);
    }

    public void cropped(SurfaceControl surface, Rect area) {
        original.cropped(surface, area);
        if (smooth != null) smooth.cropped(surface, area);
    }

    public void ended(int handle) {
        original.ended(handle);
        if (smooth != null) smooth.ended(handle);
    }

    public void ended(IBinder callback) {
        original.ended(callback);
        if (smooth != null) smooth.ended(callback);
    }
}
