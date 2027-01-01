package io.github.genie.originos;

import android.graphics.Rect;
import android.graphics.RectF;
import android.os.IBinder;
import android.view.SurfaceControl;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import kotlin.Pair;
import kotlin.Triple;
import kotlin.Unit;
import kotlin.jvm.functions.Function0;

public final class LauncherContract {
    ClassLoader loader;
    Class<?> bridge;
    List<Method> starts;
    Method cancel;
    Method progress;
    Method interrupt;
    List<Method> leashUpdates;
    List<Method> reversals;
    Method retarget;
    Method shift;
    Method opacity;
    Method callback;
    Class<?> transition;
    Field scene;
    Field open;
    Field binder;
    Field targets;
    Field placeholders;
    Springs springs;
    Springs vSprings;
    Field valueStart;
    Field valueEnd;
    Field valueDamping;
    Field valueStiffness;
    Field valueVelocity;
    Field valueModel;
    Field valueDuration;
    Field valueBounce;
    Field valueLateDuration;
    Field valueEasing;
    List<Triple<Class<?>, Field, Springs>> reversalRects;
    List<Field> reversalIconStart;
    Method launcherWindow;
    Class<?> remoteTarget;
    Class<?> target;
    Class<?> wrapper;
    Field targetLeash;
    Field targetActivity;
    Field targetApp;
    Field targetBounds;
    Field wrapped;
    Constructor<?> wrap;
    Class<?> placeholder;
    Field placeholderLeash;
    Field placeholderBounds;
    Pair<Method, Method> placements;
    IconAccess icons;
    List<Pair<Field, Field>> iconFlags;
    ConcurrentHashMap<Class<?>, List<Field>> pacedFields;

    public Method getProgress() { return progress; }
    public boolean isOpening(Object source) { return false; }
    public boolean isIconScene(Object source) { return false; }
    public Launch launch(Object source, float speed) { return null; }
    public Window window(Object source) { return null; }
    public Object redirect(Window window, SurfaceControl to) { return null; }
    public SurfaceControl launcherSurface() { return null; }
    public FlyingIcon flyingIcon() { return null; }
    public IBinder callbackOf(Object source) { return null; }
    public LegSpec reversalLeg(Object data) { return null; }
    public Function0<Unit> holdIcon(Object source) { return null; }
    public Function0<Unit> delayIcon(Object source) { return null; }
    public void delayReversalIcon(Object data) {}
    public Function0<Unit> pace(Object source, float speed) { return null; }

    static final class IconAccess {
        final Method controller;
        final Method item;
        final Method info;
        final Field bitmap;
        final Field content;
        final Method floating;
        final Method view;

        public IconAccess(
                Method controller,
                Method item,
                Method info,
                Field bitmap,
                Field content,
                Method floating,
                Method view) {
            this.controller = controller;
            this.item = item;
            this.info = info;
            this.bitmap = bitmap;
            this.content = content;
            this.floating = floating;
            this.view = view;
        }
    }

    final class Springs {
        Class<?> owner;
        Class<?> rects;
        Field rect;
        Field alpha;
        Field radius;
        Field from;
        Field to;
        Field iconStart;
        List<Field> springs;

        public Springs(String owner, String rects, String value) {}

        Springs(
                Class<?> owner,
                Class<?> rects,
                Field rect,
                Field alpha,
                Field radius,
                Field from,
                Field to,
                Field iconStart,
                List<Field> springs) {
            this.owner = owner;
            this.rects = rects;
            this.rect = rect;
            this.alpha = alpha;
            this.radius = radius;
            this.from = from;
            this.to = to;
            this.iconStart = iconStart;
            this.springs = springs;
        }
    }

    public static final class Launch {
        private final RectF from;
        private final float fromAlpha;
        private final float fromRadius;
        private final LegSpec leg;
        private final RectF to;
        private final float toRadius;

        public Launch(RectF from, RectF to, float fromRadius, float toRadius, float fromAlpha, LegSpec leg) {
            this.from = from;
            this.to = to;
            this.fromRadius = fromRadius;
            this.toRadius = toRadius;
            this.fromAlpha = fromAlpha;
            this.leg = leg;
        }

        public RectF getFrom() { return from; }
        public RectF getTo() { return to; }
        public float getFromRadius() { return fromRadius; }
        public float getToRadius() { return toRadius; }
        public float getFromAlpha() { return fromAlpha; }
        public LegSpec getLeg() { return leg; }
    }

    public static final class Window {
        private final ArrayList<Object> list;
        private final int index;
        private final SurfaceControl leash;
        private final Rect bounds;

        public Window(ArrayList<Object> list, int index, SurfaceControl leash, Rect bounds) {
            this.list = list;
            this.index = index;
            this.leash = leash;
            this.bounds = bounds;
        }

        public ArrayList<Object> getList() { return list; }
        public int getIndex() { return index; }
        public SurfaceControl getLeash() { return leash; }
        public Rect getBounds() { return bounds; }
    }
}
