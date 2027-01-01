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
 * "Optimized" is FlowController, written anew with the curves and springs of 1.8. HookEntry talks to this class
 * as if it were the GenieController it was written for; patch_smali.py only exchanges the name there.
 *
 * <p>Which of the two animates is decided when an animation starts, and only changes while the other one
 * has nothing on the screen. Everything the launcher reports afterwards goes to both: a report about an
 * animation that an engine did not start itself means nothing to it.
 */
public final class EngineSwitch {

    /** Key in the module's settings file. Not the key of 2.x, whose "original" mode was not the real 1.8. */
    public static final String PREF_SMOOTH = "smooth_engine";
    public static final boolean SMOOTH_BY_DEFAULT = true;

    /** An animation never lasts this long; one still listed after it was lost and may not block the switch. */
    private static final long STUCK_MS = 10_000L;

    private static volatile boolean wanted = SMOOTH_BY_DEFAULT;

    private final Function0<Config> settings;
    private final GenieController original;
    private final FlowController smooth;
    private final HomePicture home;
    private Function0<Boolean> originalIdle;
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
        smooth = new FlowController(contract, read, this::closed);
        home = shareHome();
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
     * The settings screen shows a picture of the home screen. The original engine has it taken after a close;
     * here it has to wait until neither of them draws.
     */
    @SuppressWarnings("unchecked")
    private HomePicture shareHome() {
        HomePicture first = original.getHome();
        try {
            Field idle = HomePicture.class.getDeclaredField("idle");
            idle.setAccessible(true);
            originalIdle = (Function0<Boolean>) idle.get(first);
            HomePicture shared = new HomePicture(() -> originalIdle.invoke() && smooth.idle());
            Field field = GenieController.class.getDeclaredField("home");
            field.setAccessible(true);
            field.set(original, shared);
            return shared;
        } catch (Throwable t) {
            Log.INSTANCE.e("The engines do not share the picture of the home screen", t);
            return first;
        }
    }

    private void closed() {
        home.landed();
    }

    /** Reads the settings and picks the engine for the animation about to start. */
    private void choose() {
        current = settings.invoke();
        boolean next = wanted && FlowSession.works();
        long now = System.nanoTime() / 1_000_000L;
        if (next != smoothActive && (idle() || now - lastStart > STUCK_MS)) {
            smoothActive = next;
            if (next) FlowSession.warm();
            Log.INSTANCE.i(next ? "Optimized animation is on" : "Original 1.8 animation is on");
        }
        lastStart = now;
    }

    private boolean idle() {
        return smoothActive ? smooth.idle() : originalIdle == null || originalIdle.invoke();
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
        if (pending.engines instanceof FlowController.Pending) {
            smooth.afterStart((FlowController.Pending) pending.engines, handle);
        } else {
            original.afterStart((GenieController.Pending) pending.engines, handle);
        }
    }

    public Function0<Unit> beforeReversal(int handle, boolean opening, Object data) {
        Function0<Unit> first = original.beforeReversal(handle, opening, data);
        Function0<Unit> second = smooth.beforeReversal(handle, opening, data);
        return () -> {
            first.invoke();
            return second.invoke();
        };
    }

    public void reversed(int handle, boolean opening, Object data) {
        original.reversed(handle, opening, data);
        smooth.reversed(handle, opening, data);
    }

    public void retargeted(int handle, RectF icon) {
        original.retargeted(handle, icon);
        smooth.retargeted(handle, icon);
    }

    public void shifted(int handle, float x, float y) {
        original.shifted(handle, x, y);
        smooth.shifted(handle, x, y);
    }

    public void faded(int handle, float opacity) {
        original.faded(handle, opacity);
        smooth.faded(handle, opacity);
    }

    public ArrayList<Object> leashesReplaced(int handle, List<?> leashes) {
        ArrayList<Object> replaced = original.leashesReplaced(handle, leashes);
        return replaced != null ? replaced : smooth.leashesReplaced(handle, leashes);
    }

    public void interrupted(int handle, List<Float> state) {
        original.interrupted(handle, state);
        smooth.interrupted(handle, state);
    }

    public boolean getWaits() {
        return original.getWaits() || smooth.getWaits();
    }

    public void placed(SurfaceControl surface, Matrix matrix) {
        original.placed(surface, matrix);
        smooth.placed(surface, matrix);
    }

    public void cropped(SurfaceControl surface, Rect area) {
        original.cropped(surface, area);
        smooth.cropped(surface, area);
    }

    public void ended(int handle) {
        original.ended(handle);
        smooth.ended(handle);
    }

    public void ended(IBinder callback) {
        original.ended(callback);
        smooth.ended(callback);
    }
}
