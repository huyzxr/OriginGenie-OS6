package io.github.genie.originos;

import android.graphics.Matrix;
import android.graphics.Rect;
import android.graphics.RectF;
import android.os.IBinder;
import android.view.SurfaceControl;
import java.util.ArrayList;
import java.util.List;
import kotlin.Unit;
import kotlin.jvm.functions.Function0;

/** Writes down what EngineSwitch asks of it; knows an animation from afterStart to ended. */
public final class FlowController {
    public static final class Pending {}

    static FlowController last;
    final ArrayList<String> calls = new ArrayList<>();
    final ArrayList<Integer> running = new ArrayList<>();
    private final Function0<?> config;

    private final Runnable landed;

    FlowController(LauncherContract contract, Function0<Config> config, Runnable landed) {
        this.config = config;
        this.landed = landed;
        last = this;
    }

    boolean idle() { return running.isEmpty(); }

    private void note(String call, int handle) {
        if (running.contains(handle)) calls.add(call);
    }

    public boolean getWaits() { return false; }
    public Pending beforeStart(Object transition) {
        calls.add("beforeStart " + (config.invoke() != null));
        return config.invoke() == null ? null : new Pending();
    }
    public void afterStart(Pending pending, int handle) { calls.add("afterStart"); running.add(handle); }
    public Function0<Unit> beforeReversal(int handle, boolean opening, Object data) {
        note("beforeReversal", handle);
        return () -> { note("restored", handle); return Unit.INSTANCE; };
    }
    public void reversed(int handle, boolean opening, Object data) { note("reversed", handle); }
    public void retargeted(int handle, RectF icon) { note("retargeted", handle); }
    public void shifted(int handle, float x, float y) { note("shifted " + x, handle); }
    public void faded(int handle, float opacity) { note("faded", handle); }
    public ArrayList<Object> leashesReplaced(int handle, List<?> leashes) {
        note("leashes", handle);
        return running.contains(handle) ? new ArrayList<>() : null;
    }
    public void interrupted(int handle, List<Float> state) { note("interrupted", handle); }
    public void placed(SurfaceControl surface, Matrix matrix) {}
    public void cropped(SurfaceControl surface, Rect area) {}
    public void ended(int handle) { note("ended", handle); if (running.remove((Integer) handle)) landed.run(); }
    public void ended(IBinder callback) {}
}
