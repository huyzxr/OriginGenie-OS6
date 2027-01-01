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
import kotlin.jvm.functions.Function1;
import kotlin.jvm.internal.DefaultConstructorMarker;

public final class SmoothController {
    public static final class Pending {
        private Pending() {}
    }

    public SmoothController(LauncherContract contract, Function0<?> config, Function1<?, ?> progress,
            Function0<?> launcherSurface, int defaults, DefaultConstructorMarker marker) {}

    public HomePicture getHome() { return null; }
    public boolean getWaits() { return false; }
    public Pending beforeStart(Object transition) { return null; }
    public void afterStart(Pending pending, int handle) {}
    public Function0<Unit> beforeReversal(int handle, boolean opening, Object data) { return null; }
    public void reversed(int handle, boolean opening, Object data) {}
    public void retargeted(int handle, RectF icon) {}
    public void shifted(int handle, float x, float y) {}
    public void faded(int handle, float opacity) {}
    public ArrayList<Object> leashesReplaced(int handle, List<?> leashes) { return null; }
    public void interrupted(int handle, List<Float> state) {}
    public void placed(SurfaceControl surface, Matrix matrix) {}
    public void cropped(SurfaceControl surface, Rect area) {}
    public void ended(int handle) {}
    public void ended(IBinder callback) {}
}
