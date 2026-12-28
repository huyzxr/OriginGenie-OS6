package io.github.genie.originos;

import android.app.Activity;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Matrix;
import android.graphics.Rect;
import android.graphics.RectF;
import android.os.Binder;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Parcel;
import android.view.SurfaceControl;
import android.view.View;
import android.view.Window;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;

import kotlin.Pair;
import kotlin.Unit;
import kotlin.jvm.functions.Function0;

/**
 * OriginOS 5 / Android 15 launcher contract resolver & runtime adapter.
 *
 * Targets com.bbk.launcher2 (and com.android.launcher3 if present) on Android 15
 * (verified on OriginOS 5 15.0.1.690, SDK 35), where the SurfaceFlinger remote
 * transition bridge lives under com.bbk.launcher2.quickstepAppTransition.remote.*
 * and uses flat LauncherAppTransition fields + a 24-float mSpringParams array
 * instead of OriginOS 6/7's apptransition.sfanim.* object graph.
 *
 * Resolution strategy:
 *   1. Fast path for verified builds (15.0.1.690: bridge=remote.b, callback=remote.j$c).
 *   2. Universal structural auto-discovery anchored on unobfuscated Transition,
 *      LauncherAppTransition, IconController, and Launcher classes so other 15.x
 *      builds work even when R8 renames obfuscated classes, methods, or fields.
 */
public final class Os5Contract {

    private static final String REMOTE_PKG = "com.bbk.launcher2.quickstepAppTransition.remote";
    private static final String TRANSITION = REMOTE_PKG + ".Transition";
    private static final String LAUNCHER_APP_TRANSITION = REMOTE_PKG + ".LauncherAppTransition";
    private static final String ATOMIC_ISLAND_TRANSITION = REMOTE_PKG + ".AtomicIslandTransition";
    private static final String SHARED_PREFIX = "com.android.systemui.shared.system.";
    private static final String ICON_CONTROLLER = "com.android.quickstep.transition.iconcontroller.IconController";
    private static final String ICON_INFO = "com.android.quickstep.transition.iconcontroller.IconInfo";
    private static final String LAUNCHER_CLASS = "com.bbk.launcher2.Launcher";
    private static final String DRAG_LAYER_CLASS = "com.bbk.launcher2.ui.DragLayer";

    private static final Function0<Unit> NOOP = () -> Unit.INSTANCE;

    private static volatile LauncherContract fastContract;
    private static volatile State fastState;
    private static final Map<LauncherContract, State> STATES =
            Collections.synchronizedMap(new WeakHashMap<>());

    static final class State {
        Class<?> transitionClass;
        Class<?> launcherAppClass;
        Class<?> atomicIslandClass; // optional

        // LauncherAppTransition fields
        Field iconSurface;     // SurfaceControl mIcon
        Field isShowIcon;      // boolean mIsShowIcon
        Field badgeSurface;    // SurfaceControl mIconNB (optional)
        Field isCanShowNotif;  // boolean mIsCanShowNotification (optional)
        Field startRect;       // RectF mStartRect
        Field targetRect;      // RectF mTargetRect
        Field startRadius;     // float mStartCornerRadius
        Field targetRadius;    // float mTargetCornerRadius
        Field startAlpha;      // float mStartAlpha
        Field springParams;    // float[24] mSpringParams
        Field animDelayTime;   // long[2] mAnimDelayTime (optional)
        Field closeAlphaRatio; // float closeappAlphaStartRatio (optional)

        // Optional RemoteAnimationTargetCompat fields for robust Global/unfilteredApps filtering
        Field targetMode;         // int mode (0=OPENING, 1=CLOSING, 2=WALLPAPER, 3..6=bars)
        Field targetSplitFake;    // boolean isSplitFakeTask
        Field targetSourceBounds; // Rect sourceContainerBounds

        // Launcher root surface access
        Method getLauncher;         // static Launcher.U0()
        Field launcherStaticField;  // fallback static Launcher field (e.g. Launcher.A1)
        Method getDragLayer;        // Launcher.G0() (optional; falls back to DecorView)
        Method getViewRootImpl;     // View.getViewRootImpl()
        volatile Method viewRootGetSurfaceControl;

        // IconController access (optional)
        Field iconControllerInstance; // IconController.sInstance
        Field currentIconInfo;        // IconController.mCurrentIconInfo
        Field currentIconType;        // IconController.mCurrentIconType (optional)
        Field floatingIconField;      // IconController.mFloatingIcon
        Field iconControllerContext;  // IconController.mContext
        Field iconContent;            // IconInfo.content (Bitmap)
        Field iconIsViewFound;        // IconInfo.isViewFound (optional)
        volatile View fallbackIconView;
        volatile boolean fallbackViewScheduled;
    }

    private Os5Contract() {}

    /**
     * Resolves a Global FuntouchOS 15 / OriginOS 5 launcher contract. Called by
     * Os6Contract.resolve() when neither OriginOS 7 nor OriginOS 6 apptransition.sfanim.*
     * classes are present.
     */
    static boolean resolve(LauncherContract c, ClassLoader loader) throws ReflectiveOperationException {
        String rom = Os6Contract.describeRom();
        Class<?> transition = type(loader, TRANSITION);
        Class<?> launcherApp = type(loader, LAUNCHER_APP_TRANSITION);

        State state = new State();
        state.transitionClass = transition;
        state.launcherAppClass = launcherApp;
        state.atomicIslandClass = tryType(loader, ATOMIC_ISLAND_TRANSITION);

        boolean usedFast;
        try {
            fillFast(c, loader, state);
            usedFast = true;
        } catch (ReflectiveOperationException | IllegalStateException | LinkageError miss) {
            Log.INSTANCE.i("Global/OS 5 fast path skipped [" + rom + "] ("
                    + miss.getMessage() + "), trying dynamic discovery");
            fillDynamic(c, loader, state);
            usedFast = false;
        }

        fillCommon(c, loader, state);
        register(c, state);

        Log.INSTANCE.i("OriginOS 5 launcher contract matched [" + rom + "] ("
                + (usedFast ? "fast path" : "dynamic: bridge=" + c.bridge.getName())
                + ", icons=" + (state.iconContent != null) + ")");
        return true;
    }

    /** Exposed for unit/verification tests of the dynamic discovery path. */
    static void resolveDynamicOnly(LauncherContract c, ClassLoader loader) throws ReflectiveOperationException {
        State state = new State();
        state.transitionClass = type(loader, TRANSITION);
        state.launcherAppClass = type(loader, LAUNCHER_APP_TRANSITION);
        state.atomicIslandClass = tryType(loader, ATOMIC_ISLAND_TRANSITION);
        fillDynamic(c, loader, state);
        fillCommon(c, loader, state);
        register(c, state);
    }

    private static void register(LauncherContract c, State state) {
        STATES.put(c, state);
        fastContract = c;
        fastState = state;
    }

    public static boolean isActive(LauncherContract c) {
        if (c == null || fastContract == null) return false;
        return c == fastContract || STATES.containsKey(c);
    }

    private static State stateOf(LauncherContract c) {
        if (c == fastContract) return fastState;
        return STATES.get(c);
    }

    // ---- Fast path for verified Global FuntouchOS 15 / OriginOS 5 com.bbk.launcher2 (15.0.1.690) ----

    private static void fillFast(LauncherContract c, ClassLoader loader, State s)
            throws ReflectiveOperationException {
        Class<?> bridge = type(loader, REMOTE_PKG + ".b");
        Class<?> callbackClass = type(loader, REMOTE_PKG + ".j$c");

        c.bridge = bridge;
        c.starts = Collections.singletonList(staticMethod(bridge, "h", int.class, s.launcherAppClass));
        c.cancel = staticMethod(bridge, "a", void.class, int.class);
        c.progress = staticMethod(bridge, "b", float.class, int.class);
        c.interrupt = staticMethod(bridge, "i", ArrayList.class, int.class);
        c.leashUpdates = Collections.singletonList(
                staticMethod(bridge, "l", void.class, int.class, ArrayList.class));
        c.reversals = Collections.singletonList(
                staticMethod(bridge, "c", boolean.class, int.class, boolean.class,
                        float[].class, long[].class, RectF.class, RectF.class,
                        float.class, float.class, float.class, float.class));
        c.retarget = staticMethod(bridge, "k", void.class, int.class, RectF.class);
        c.shift = staticMethod(bridge, "e", void.class, int.class, float.class, float.class);
        c.opacity = staticMethod(bridge, "j", void.class, int.class, float.class);
        c.callback = callbackClass.getDeclaredMethod("onTransact",
                int.class, Parcel.class, Parcel.class, int.class);
        c.callback.setAccessible(true);

        c.transition = s.transitionClass;
        c.open = field(s.transitionClass, "c", boolean.class);
        c.binder = field(s.transitionClass, "d", IBinder.class);
        c.targets = field(s.transitionClass, "e", ArrayList.class);

        s.iconSurface = field(s.launcherAppClass, "i", SurfaceControl.class);
        s.isShowIcon = field(s.launcherAppClass, "j", boolean.class);
        s.badgeSurface = field(s.launcherAppClass, "k", SurfaceControl.class);
        s.isCanShowNotif = field(s.launcherAppClass, "r", boolean.class);
        s.startRect = field(s.launcherAppClass, "x", RectF.class);
        s.targetRect = field(s.launcherAppClass, "y", RectF.class);
        s.startRadius = field(s.launcherAppClass, "A", float.class);
        s.targetRadius = field(s.launcherAppClass, "B", float.class);
        s.startAlpha = field(s.launcherAppClass, "C", float.class);
        s.springParams = field(s.launcherAppClass, "E", float[].class);
        s.animDelayTime = field(s.launcherAppClass, "F", long[].class);
        s.closeAlphaRatio = field(s.launcherAppClass, "G", float.class);
    }

    // ---- Dynamic structural auto-discovery for other Global FuntouchOS 15 / OriginOS 5 builds ----

    private static void fillDynamic(LauncherContract c, ClassLoader loader, State s)
            throws ReflectiveOperationException {
        // 1. Find AnimationServer bridge class in com.bbk.launcher2.quickstepAppTransition.remote.*
        Class<?> bridge = null;
        Method startMethod = null;
        for (Class<?> cand : scanRemotePackage(loader)) {
            Method m = findStaticBySig(cand, int.class, s.launcherAppClass);
            if (m != null && findStaticBySig(cand, float.class, int.class) != null
                    && findStaticBySig(cand, ArrayList.class, int.class) != null) {
                bridge = cand;
                startMethod = m;
                break;
            }
        }
        if (bridge == null || startMethod == null) {
            throw new IllegalStateException("Global/OriginOS 5 animation bridge not found");
        }
        c.bridge = bridge;
        c.starts = Collections.singletonList(startMethod);

        // cancel(int):void — R8 orders cancel() before setVersion() alphabetically
        List<Method> intVoidMethods = findAllStaticBySig(bridge, void.class, int.class);
        if (intVoidMethods.isEmpty()) {
            throw new IllegalStateException("Global/OriginOS 5 cancel(int) not found");
        }
        Collections.sort(intVoidMethods, Comparator.comparing(Method::getName));
        c.cancel = intVoidMethods.get(0);

        c.progress = requireStaticBySig(bridge, "progress", float.class, int.class);
        c.interrupt = requireStaticBySig(bridge, "interrupt", ArrayList.class, int.class);
        c.leashUpdates = Collections.singletonList(
                requireStaticBySig(bridge, "leashUpdate", void.class, int.class, ArrayList.class));
        c.reversals = Collections.singletonList(
                requireStaticBySig(bridge, "reversal", boolean.class, int.class, boolean.class,
                        float[].class, long[].class, RectF.class, RectF.class,
                        float.class, float.class, float.class, float.class));
        c.retarget = requireStaticBySig(bridge, "retarget", void.class, int.class, RectF.class);
        c.shift = requireStaticBySig(bridge, "shift", void.class, int.class, float.class, float.class);
        c.opacity = requireStaticBySig(bridge, "opacity", void.class, int.class, float.class);

        // 2. Find Binder callback class (2+ Runnable fields + onTransact)
        Method cb = findRemoteCallback(loader);
        if (cb == null) {
            throw new IllegalStateException("Global/OriginOS 5 Binder callback not found");
        }
        c.callback = cb;

        // 3. Transition fields (unique types: boolean, IBinder, ArrayList)
        c.transition = s.transitionClass;
        c.open = requireUniqueField(s.transitionClass, boolean.class);
        c.binder = requireUniqueField(s.transitionClass, IBinder.class);
        c.targets = requireUniqueField(s.transitionClass, ArrayList.class);

        // 4. LauncherAppTransition fields
        s.springParams = requireUniqueField(s.launcherAppClass, float[].class);
        s.animDelayTime = findUniqueField(s.launcherAppClass, long[].class);

        List<Field> scFields = instanceFieldsOfType(s.launcherAppClass, SurfaceControl.class);
        if (!scFields.isEmpty()) s.iconSurface = scFields.get(0);
        if (scFields.size() >= 2) s.badgeSurface = scFields.get(1);

        List<Field> boolFields = instanceFieldsOfType(s.launcherAppClass, boolean.class);
        if (boolFields.isEmpty()) {
            throw new IllegalStateException("Global/OriginOS 5 isShowIcon field not found");
        }
        // R8 names fields i..z then A..Z in declaration order; lowercase comes before uppercase
        s.isShowIcon = boolFields.get(0);
        if (boolFields.size() >= 3) {
            s.isCanShowNotif = boolFields.get(2); // j=isShowIcon, q=isNeedRefreshBadgeAlpha, r=isCanShowNotif
        }

        List<Field> rectFields = instanceFieldsOfType(s.launcherAppClass, RectF.class);
        if (rectFields.size() < 2) {
            throw new IllegalStateException("Global/OriginOS 5 startRect/targetRect fields not found");
        }
        s.startRect = rectFields.get(0);
        s.targetRect = rectFields.get(1);

        // Float fields in R8 order end with the 6 animation geometry/alpha parameters:
        //   [n-6] startRadius (A), [n-5] targetRadius (B), [n-4] startAlpha (C),
        //   [n-3] targetAlpha (D), [n-2] closeAlphaRatio (G), [n-1] openAlphaRatio (H)
        // Anchoring from the end matches 15.0.1.690 (n=14 -> [8,9,10,12]) and survives badge-field changes.
        List<Field> floatFields = instanceFieldsOfType(s.launcherAppClass, float.class);
        int fn = floatFields.size();
        if (fn < 6) {
            throw new IllegalStateException("Global/OriginOS 5 radius/alpha float fields not found: " + fn);
        }
        s.startRadius = floatFields.get(fn - 6);
        s.targetRadius = floatFields.get(fn - 5);
        s.startAlpha = floatFields.get(fn - 4);
        s.closeAlphaRatio = floatFields.get(fn - 2);
    }

    private static List<Class<?>> scanRemotePackage(ClassLoader loader) {
        List<Class<?>> out = new ArrayList<>();
        Class<?> plain = tryType(loader, REMOTE_PKG + ".AnimationServer");
        if (plain != null) out.add(plain);
        for (char c = 'a'; c <= 'z'; c++) {
            Class<?> cls = tryType(loader, REMOTE_PKG + "." + c);
            if (cls != null) out.add(cls);
        }
        for (char c = 'a'; c <= 'z'; c++) {
            for (char d = '0'; d <= '9'; d++) {
                Class<?> cls = tryType(loader, REMOTE_PKG + "." + c + d);
                if (cls != null) out.add(cls);
            }
        }
        for (char c = 'a'; c <= 'z'; c++) {
            for (char d = 'a'; d <= 'z'; d++) {
                Class<?> cls = tryType(loader, REMOTE_PKG + "." + c + d);
                if (cls != null) out.add(cls);
            }
        }
        return out;
    }

    private static Method findRemoteCallback(ClassLoader loader) {
        // Check unobfuscated RemoteTransitionManager inner classes first
        for (String outer : new String[]{"RemoteTransitionManager", "AnimationCallback"}) {
            Class<?> outerCls = tryType(loader, REMOTE_PKG + "." + outer);
            if (outerCls != null) {
                Method m = checkBinderCallback(outerCls);
                if (m != null) return m;
                for (Class<?> inner : outerCls.getDeclaredClasses()) {
                    Method im = checkBinderCallback(inner);
                    if (im != null) return im;
                }
            }
        }
        for (char a = 'a'; a <= 'z'; a++) {
            for (char b = 'a'; b <= 'z'; b++) {
                Method m = checkBinderCallback(tryType(loader, REMOTE_PKG + "." + a + "$" + b));
                if (m != null) return m;
            }
            for (char d = '1'; d <= '9'; d++) {
                Method m = checkBinderCallback(tryType(loader, REMOTE_PKG + "." + a + "$" + d));
                if (m != null) return m;
            }
        }
        return null;
    }

    private static Method checkBinderCallback(Class<?> cand) {
        if (cand == null || !Binder.class.isAssignableFrom(cand)) return null;
        int runnables = 0;
        for (Field f : cand.getDeclaredFields()) {
            if (!Modifier.isStatic(f.getModifiers()) && f.getType() == Runnable.class) {
                runnables++;
            }
        }
        if (runnables < 2) return null;
        try {
            Method onTransact = cand.getDeclaredMethod("onTransact",
                    int.class, Parcel.class, Parcel.class, int.class);
            onTransact.setAccessible(true);
            return onTransact;
        } catch (NoSuchMethodException ignored) {
            return null;
        }
    }

    private static void fillCommon(LauncherContract c, ClassLoader loader, State s)
            throws ReflectiveOperationException {
        c.remoteTarget = Class.forName("android.view.RemoteAnimationTarget");
        c.target = type(loader, SHARED_PREFIX + "RemoteAnimationTargetCompat");
        c.wrapper = type(loader, SHARED_PREFIX + "SurfaceControlCompat");
        c.targetLeash = field(c.target, "leash", c.wrapper);
        c.targetActivity = field(c.target, "activityType", int.class);
        c.targetApp = field(c.target, "app", c.remoteTarget);
        c.targetBounds = c.remoteTarget.getField("screenSpaceBounds");
        c.wrapped = field(c.wrapper, "mSurfaceControl", SurfaceControl.class);
        c.wrap = c.wrapper.getConstructor(SurfaceControl.class);
        c.wrap.setAccessible(true);

        // Optional Global/OS 5 target metadata for accurate filtering of unfilteredApps arrays
        s.targetMode = optionalField(c.target, "mode", int.class);
        s.targetSplitFake = optionalField(c.target, "isSplitFakeTask", boolean.class);
        s.targetSourceBounds = optionalField(c.target, "sourceContainerBounds", Rect.class);

        // Never matched by RemoteAnimationTargetCompat in LauncherContract.redirect()
        c.placeholder = Void.class;
        c.placements = resolvePlacements();
        c.iconFlags = Collections.emptyList();
        c.reversalRects = Collections.emptyList();
        c.reversalIconStart = Collections.emptyList();
        c.pacedFields = new ConcurrentHashMap<>();

        // Launcher root SurfaceControl access
        Class<?> launcherClass = type(loader, LAUNCHER_CLASS);
        s.getLauncher = findLauncherGetter(launcherClass);
        s.launcherStaticField = findStaticFieldOfType(launcherClass, launcherClass);
        Class<?> dragLayerClass = tryType(loader, DRAG_LAYER_CLASS);
        if (dragLayerClass != null) {
            s.getDragLayer = findDragLayerGetter(launcherClass, dragLayerClass);
        }
        try {
            s.getViewRootImpl = View.class.getMethod("getViewRootImpl");
            s.getViewRootImpl.setAccessible(true);
        } catch (ReflectiveOperationException e) {
            Log.INSTANCE.e("View.getViewRootImpl unavailable on this build", e);
        }

        // IconController access (optional — degrades gracefully to non-warped icon if absent)
        try {
            Class<?> ic = type(loader, ICON_CONTROLLER);
            Class<?> info = type(loader, ICON_INFO);
            s.iconControllerInstance = staticField(ic, "sInstance", ic);
            s.currentIconInfo = field(ic, "mCurrentIconInfo", info);
            s.currentIconType = optionalFieldAny(ic, "mCurrentIconType");
            s.floatingIconField = fieldAny(ic, "mFloatingIcon");
            s.iconControllerContext = field(ic, "mContext", Context.class);
            s.iconContent = field(info, "content", Bitmap.class);
            s.iconIsViewFound = optionalField(info, "isViewFound", boolean.class);
        } catch (Throwable t) {
            Log.INSTANCE.e("Global/OriginOS 5 IconController unavailable, icons won't warp", t);
            s.iconContent = null;
        }
    }

    private static Method findLauncherGetter(Class<?> launcherClass) {
        try {
            Method m = launcherClass.getDeclaredMethod("U0");
            if (Modifier.isStatic(m.getModifiers()) && m.getReturnType() == launcherClass) {
                m.setAccessible(true);
                return m;
            }
        } catch (NoSuchMethodException ignored) {
        }
        for (Method m : launcherClass.getDeclaredMethods()) {
            if (Modifier.isStatic(m.getModifiers())
                    && m.getParameterCount() == 0
                    && m.getReturnType() == launcherClass) {
                m.setAccessible(true);
                return m;
            }
        }
        return null;
    }

    private static Field findStaticFieldOfType(Class<?> owner, Class<?> type) {
        for (Field f : owner.getDeclaredFields()) {
            if (Modifier.isStatic(f.getModifiers()) && f.getType() == type) {
                f.setAccessible(true);
                return f;
            }
        }
        return null;
    }

    private static Method findDragLayerGetter(Class<?> launcherClass, Class<?> dragLayerClass) {
        try {
            Method m = launcherClass.getDeclaredMethod("G0");
            if (!Modifier.isStatic(m.getModifiers()) && m.getReturnType() == dragLayerClass) {
                m.setAccessible(true);
                return m;
            }
        } catch (NoSuchMethodException ignored) {
        }
        for (Method m : launcherClass.getDeclaredMethods()) {
            if (!Modifier.isStatic(m.getModifiers())
                    && m.getParameterCount() == 0
                    && m.getReturnType() == dragLayerClass) {
                m.setAccessible(true);
                return m;
            }
        }
        return null;
    }

    // ---- Runtime adapters dispatched from LauncherContract.smali ----

    public static boolean isIconScene(LauncherContract c, Object source) {
        State s = stateOf(c);
        if (s == null || source == null || !s.launcherAppClass.isInstance(source)) {
            return false;
        }
        if (s.atomicIslandClass != null && s.atomicIslandClass.isInstance(source)) {
            return false;
        }
        try {
            return s.isShowIcon.getBoolean(source);
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static LauncherContract.Launch launch(LauncherContract c, Object source, float speed) {
        State s = stateOf(c);
        if (s == null || source == null || !s.launcherAppClass.isInstance(source)) {
            return null;
        }
        try {
            RectF rawFrom = (RectF) s.startRect.get(source);
            RectF rawTo = (RectF) s.targetRect.get(source);
            if (!isValidRect(rawFrom) || !isValidRect(rawTo)) return null;

            RectF from = new RectF(rawFrom);
            RectF to = new RectF(rawTo);
            float fromRadius = sanitizeNonNegative(s.startRadius.getFloat(source), 0.0f);
            float toRadius = sanitizeNonNegative(s.targetRadius.getFloat(source), 0.0f);
            float fromAlpha = sanitizeUnit(s.startAlpha.getFloat(source), 1.0f);
            boolean opening = c.open.getBoolean(source);
            float[] sp = (float[]) s.springParams.get(source);

            LegSpec leg = legFromSpringParams(sp, opening);
            if (leg == null) {
                leg = defaultLeg(opening);
            }
            return new LauncherContract.Launch(from, to, fromRadius, toRadius, fromAlpha, leg.paced(speed));
        } catch (Throwable t) {
            Log.INSTANCE.e("Global/OriginOS 5 launch read failed", t);
            return null;
        }
    }

    public static Function0<Unit> pace(LauncherContract c, Object source, float speed) {
        State s = stateOf(c);
        if (s == null || source == null || speed == 1.0f || speed <= 0.0f) {
            return NOOP;
        }
        try {
            if (source instanceof float[]) {
                return paceSpringArray((float[]) source, null, speed);
            }
            if (s.launcherAppClass.isInstance(source)) {
                float[] sp = (float[]) s.springParams.get(source);
                long[] delays = s.animDelayTime != null ? (long[]) s.animDelayTime.get(source) : null;
                return paceSpringArray(sp, delays, speed);
            }
        } catch (Throwable t) {
            Log.INSTANCE.e("Global/OriginOS 5 pace failed", t);
        }
        return NOOP;
    }

    private static Function0<Unit> paceSpringArray(float[] sp, long[] delays, float speed) {
        final float[] savedStiff;
        final float[] savedVel;
        if (sp != null && sp.length >= 24) {
            savedStiff = new float[6];
            savedVel = new float[6];
            float speedSq = speed * speed;
            for (int i = 0; i < 6; i++) {
                savedStiff[i] = sp[6 + i];
                savedVel[i] = sp[18 + i];
                sp[6 + i] = savedStiff[i] * speedSq;
                sp[18 + i] = savedVel[i] * speed;
            }
        } else {
            savedStiff = null;
            savedVel = null;
        }

        final long[] savedDelays;
        if (delays != null && delays.length > 0) {
            savedDelays = Arrays.copyOf(delays, delays.length);
            for (int i = 0; i < delays.length; i++) {
                delays[i] = Math.round(savedDelays[i] / speed);
            }
        } else {
            savedDelays = null;
        }

        if (savedStiff == null && savedDelays == null) {
            return NOOP;
        }
        return () -> {
            if (savedStiff != null && sp != null && sp.length >= 24) {
                System.arraycopy(savedStiff, 0, sp, 6, 6);
                System.arraycopy(savedVel, 0, sp, 18, 6);
            }
            if (savedDelays != null && delays != null) {
                System.arraycopy(savedDelays, 0, delays, 0, Math.min(savedDelays.length, delays.length));
            }
            return Unit.INSTANCE;
        };
    }

    public static LegSpec reversalLeg(LauncherContract c, Object data) {
        if (data instanceof float[]) {
            return legFromSpringParams((float[]) data, false);
        }
        return null;
    }

    public static Function0<Unit> delayIcon(LauncherContract c, Object source) {
        State s = stateOf(c);
        if (s == null || source == null || !s.launcherAppClass.isInstance(source) || s.closeAlphaRatio == null) {
            return NOOP;
        }
        try {
            if (!c.open.getBoolean(source)) {
                final float orig = s.closeAlphaRatio.getFloat(source);
                if (orig < 0.8f) {
                    s.closeAlphaRatio.setFloat(source, 0.8f);
                    return () -> {
                        try {
                            s.closeAlphaRatio.setFloat(source, orig);
                        } catch (Throwable ignored) {
                        }
                        return Unit.INSTANCE;
                    };
                }
            }
        } catch (Throwable ignored) {
        }
        return NOOP;
    }

    public static void delayReversalIcon(LauncherContract c, Object data) {
        // Global/OriginOS 5 reversal carries flat springParams[] without a separate iconStart ratio.
    }

    public static Function0<Unit> holdIcon(LauncherContract c, Object source) {
        State s = stateOf(c);
        if (s == null || source == null || !s.launcherAppClass.isInstance(source)) {
            return NOOP;
        }
        try {
            final boolean origShow = s.isShowIcon.getBoolean(source);
            final boolean origNotif = s.isCanShowNotif != null && s.isCanShowNotif.getBoolean(source);
            s.isShowIcon.setBoolean(source, false);
            if (s.isCanShowNotif != null) {
                s.isCanShowNotif.setBoolean(source, false);
            }
            // Ensure pooled IconWindow/Badge SurfaceControls stay invisible while Genie draws the warped icon
            hideSurfaceQuietly(s.iconSurface != null ? (SurfaceControl) s.iconSurface.get(source) : null,
                    s.badgeSurface != null ? (SurfaceControl) s.badgeSurface.get(source) : null);

            return () -> {
                try {
                    s.isShowIcon.setBoolean(source, origShow);
                    if (s.isCanShowNotif != null) {
                        s.isCanShowNotif.setBoolean(source, origNotif);
                    }
                } catch (Throwable ignored) {
                }
                return Unit.INSTANCE;
            };
        } catch (Throwable t) {
            Log.INSTANCE.e("Global/OriginOS 5 holdIcon failed", t);
            return NOOP;
        }
    }

    private static void hideSurfaceQuietly(SurfaceControl iconSc, SurfaceControl badgeSc) {
        boolean hasIcon = iconSc != null && iconSc.isValid();
        boolean hasBadge = badgeSc != null && badgeSc.isValid();
        if (!hasIcon && !hasBadge) return;
        try {
            SurfaceControl.Transaction tx = new SurfaceControl.Transaction();
            if (hasIcon) tx.setAlpha(iconSc, 0.0f);
            if (hasBadge) tx.setAlpha(badgeSc, 0.0f);
            tx.apply();
            tx.close();
        } catch (Throwable ignored) {
        }
    }

    public static SurfaceControl launcherSurface(LauncherContract c) {
        State s = stateOf(c);
        if (s == null || s.getViewRootImpl == null) {
            return null;
        }
        try {
            Object launcher = null;
            if (s.getLauncher != null) {
                launcher = s.getLauncher.invoke(null);
            }
            if (launcher == null && s.launcherStaticField != null) {
                launcher = s.launcherStaticField.get(null);
            }
            if (launcher == null) return null;

            View rootView = null;
            if (s.getDragLayer != null) {
                Object dl = s.getDragLayer.invoke(launcher);
                if (dl instanceof View) rootView = (View) dl;
            }
            if (rootView == null && launcher instanceof Activity) {
                Activity act = (Activity) launcher;
                if (act.isDestroyed() || act.isFinishing()) return null;
                Window w = act.getWindow();
                if (w != null) rootView = w.getDecorView();
            }
            if (rootView == null) return null;

            Object viewRoot = s.getViewRootImpl.invoke(rootView);
            if (viewRoot == null) return null;

            Method getSc = s.viewRootGetSurfaceControl;
            if (getSc == null) {
                getSc = viewRoot.getClass().getMethod("getSurfaceControl");
                getSc.setAccessible(true);
                s.viewRootGetSurfaceControl = getSc;
            }
            SurfaceControl sc = (SurfaceControl) getSc.invoke(viewRoot);
            return (sc != null && sc.isValid()) ? sc : null;
        } catch (Throwable t) {
            Log.INSTANCE.e("Global/OriginOS 5 launcherSurface failed", t);
            return null;
        }
    }

    public static FlyingIcon flyingIcon(LauncherContract c) {
        State s = stateOf(c);
        if (s == null || s.iconContent == null) return null;
        try {
            Object ctrl = s.iconControllerInstance.get(null);
            if (ctrl == null) return null;
            Object info = s.currentIconInfo.get(ctrl);
            if (info == null) return null;
            if (s.iconIsViewFound != null && !s.iconIsViewFound.getBoolean(info)) {
                return null;
            }
            if (s.currentIconType != null) {
                Object iconType = s.currentIconType.get(ctrl);
                if (isNonSquareIconType(iconType)) return null;
            }
            Bitmap bmp = (Bitmap) s.iconContent.get(info);
            if (bmp == null || bmp.isRecycled()) return null;
            int bw = bmp.getWidth();
            int bh = bmp.getHeight();
            if (!isAcceptableIconAspect(bw, bh)) return null;

            View view = null;
            Object floating = s.floatingIconField.get(ctrl);
            if (floating instanceof View) {
                view = (View) floating;
            } else {
                view = s.fallbackIconView;
                if (view == null) {
                    final Context ctx = (Context) s.iconControllerContext.get(ctrl);
                    if (ctx != null) {
                        view = createFallbackViewSafely(s, ctx);
                    }
                }
            }
            if (view == null) return null;
            return new FlyingIcon(bmp, null, view);
        } catch (Throwable t) {
            Log.INSTANCE.e("Global/OriginOS 5 flyingIcon unavailable", t);
            return null;
        }
    }

    private static View createFallbackViewSafely(State s, Context ctx) {
        try {
            View v = new View(ctx);
            s.fallbackIconView = v;
            return v;
        } catch (Throwable offThreadError) {
            // On some ROMs, View(ctx) requires a prepared Looper when invoked on ANIM_ASYNC_EXECUTOR.
            if (!s.fallbackViewScheduled) {
                s.fallbackViewScheduled = true;
                try {
                    new Handler(Looper.getMainLooper()).post(() -> {
                        if (s.fallbackIconView == null) {
                            try {
                                s.fallbackIconView = new View(ctx);
                            } catch (Throwable ignored) {
                            }
                        }
                    });
                } catch (Throwable ignored) {
                }
            }
            return null;
        }
    }

    public static LauncherContract.Window window(LauncherContract c, Object source) {
        State s = stateOf(c);
        if (s == null || source == null) return null;
        try {
            @SuppressWarnings("unchecked")
            ArrayList<Object> targets = (ArrayList<Object>) c.targets.get(source);
            if (targets == null || targets.isEmpty()) {
                return null;
            }
            boolean opening = c.open.getBoolean(source);
            int n = targets.size();
            int[] actTypes = new int[n];
            int[] modes = new int[n];
            boolean[] valid = new boolean[n];

            for (int i = 0; i < n; i++) {
                Object item = targets.get(i);
                if (item == null) continue;
                actTypes[i] = c.targetActivity.getInt(item);
                modes[i] = (s.targetMode != null) ? s.targetMode.getInt(item) : -1;
                boolean splitFake = (s.targetSplitFake != null) && s.targetSplitFake.getBoolean(item);
                valid[i] = !splitFake;
            }

            int foundIdx = selectTargetIndex(actTypes, modes, valid, opening);
            if (foundIdx < 0) return null;
            Object foundTarget = targets.get(foundIdx);

            Object leashWrapper = c.targetLeash.get(foundTarget);
            if (leashWrapper == null) return null;
            SurfaceControl sc = (SurfaceControl) c.wrapped.get(leashWrapper);
            if (sc == null || !sc.isValid()) return null;

            Object app = c.targetApp.get(foundTarget);
            if (app == null) return null;
            Rect bounds = (Rect) c.targetBounds.get(app);
            if ((bounds == null || bounds.isEmpty()) && s.targetSourceBounds != null) {
                Rect srcBounds = (Rect) s.targetSourceBounds.get(foundTarget);
                if (srcBounds != null && !srcBounds.isEmpty() && srcBounds.left == 0 && srcBounds.top == 0) {
                    bounds = srcBounds;
                }
            }
            if (bounds == null || bounds.isEmpty()) return null;

            return new LauncherContract.Window(targets, foundIdx, sc, bounds);
        } catch (Throwable t) {
            Log.INSTANCE.e("Global/OriginOS 5 window lookup failed", t);
            return null;
        }
    }

    /**
     * Selects the unique animated app target from Transition.mTargetApps (which on Android 15
     * FuntouchOS/OriginOS 5 may come from unfilteredApps containing wallpaper, status/nav bars,
     * split fake tasks, or both opening and closing tasks).
     *
     * mode values from RemoteAnimationTargetCompat:
     *   0 = MODE_OPENING, 1 = MODE_CLOSING, 2 = MODE_WALLPAPER/CHANGING, 3..6 = status/nav bars, -1 = unknown
     * activityType values:
     *   0 = UNDEFINED, 1 = STANDARD, 2 = HOME, 3 = RECENTS
     */
    static int selectTargetIndex(int[] actTypes, int[] modes, boolean[] valid, boolean opening) {
        int n = actTypes.length;
        int expectedMode = opening ? 0 : 1;

        int stdCount = 0;
        int stdIdx = -1;
        int stdModeCount = 0;
        int stdModeIdx = -1;
        int otherCount = 0;
        int otherIdx = -1;
        int otherModeCount = 0;
        int otherModeIdx = -1;

        for (int i = 0; i < n; i++) {
            if (!valid[i]) continue;
            int act = actTypes[i];
            if (act == 2 || act == 3) continue; // Home / Recents
            int mode = modes[i];
            if (mode >= 2) continue; // Wallpaper (2), real/fake status & nav bars (3..6)

            if (act == 1) {
                stdCount++;
                stdIdx = i;
                if (mode == expectedMode) {
                    stdModeCount++;
                    stdModeIdx = i;
                }
            } else {
                otherCount++;
                otherIdx = i;
                if (mode == expectedMode) {
                    otherModeCount++;
                    otherModeIdx = i;
                }
            }
        }

        // Prefer real STANDARD app targets (ignores extra UNDEFINED/overlay targets in unfilteredApps)
        if (stdCount == 1) return stdIdx;
        if (stdCount > 1) {
            // Multiple apps: pick unique target matching active direction; reject true split-screen (>1 same mode)
            return stdModeCount == 1 ? stdModeIdx : -1;
        }
        // Fallback when no target carries ACTIVITY_TYPE_STANDARD
        if (otherCount == 1) return otherIdx;
        if (otherCount > 1) {
            return otherModeCount == 1 ? otherModeIdx : -1;
        }
        return -1;
    }

    // ---- Spring parameter conversion ----

    /**
     * Converts Global FuntouchOS 15 / OriginOS 5's 24-float mSpringParams array into a Genie LegSpec.
     * Layout verified from SFAnimStrategy.java (y2.k):
     *   [0..5]   dampingRatio:     centerX, centerY, width, heightClip, alpha, cornerRadius
     *   [6..11]  stiffness:        centerX, centerY, width, heightClip, alpha, cornerRadius
     *   [12..17] minVisibleChange: centerX, centerY, width, heightClip, alpha, cornerRadius
     *   [18..23] startVelocity:    centerX, centerY, width, heightClip, alpha, cornerRadius
     */
    static LegSpec legFromSpringParams(float[] sp, boolean opening) {
        if (sp == null || sp.length < 24) return null;
        for (int i = 0; i < 4; i++) {
            float damp = sp[i];
            float stiff = sp[6 + i];
            if (!(damp > 0.0f && stiff > 0.0f) || Float.isNaN(damp) || Float.isNaN(stiff)) {
                return null;
            }
        }
        SpringSpec sx = new SpringSpec(Math.sqrt(sp[6]), sp[0], sp[18], null);
        SpringSpec sy = new SpringSpec(Math.sqrt(sp[7]), sp[1], sp[19], null);
        SpringSpec sw = new SpringSpec(Math.sqrt(sp[8]), sp[2], sp[20], null);
        // heightClipProgress on OS 5 is normalized [0..1] rather than pixel height; keep crop start velocity 0.
        SpringSpec sc = new SpringSpec(Math.sqrt(sp[9]), sp[3], 0.0f, null);
        return new LegSpec(sx, sy, sw, sc);
    }

    private static LegSpec defaultLeg(boolean opening) {
        if (opening) {
            SpringSpec s = springOf(0.4273f, -0.0909f, null);
            return new LegSpec(s, s, s, springOf(0.3865f, 0.0f, null));
        }
        SpringSpec s = springOf(0.7499f, 0.1364f, null);
        return new LegSpec(s, s, springOf(0.855f, 0.1364f, null),
                springOf(0.9065f, -0.0476f, new float[]{0.4f, 0.0f, 0.6f, 1.0f}));
    }

    private static SpringSpec springOf(float duration, float bounce, float[] easing) {
        double damping = 1.0d / (bounce + 1.0d);
        double omega = (6.283185307179586d / duration) * (damping < 0.95d ? 1.235d : 1.32d);
        return new SpringSpec(omega, damping, 0.0f, easing);
    }

    // ---- Reflection helpers ----

    private static Pair<Method, Method> resolvePlacements() {
        try {
            return new Pair<>(
                    SurfaceControl.Transaction.class.getMethod(
                            "setMatrix", SurfaceControl.class, Matrix.class, float[].class),
                    SurfaceControl.Transaction.class.getMethod(
                            "setWindowCrop", SurfaceControl.class, Rect.class));
        } catch (Throwable t) {
            Log.INSTANCE.e("Dragged windows can't be followed on this build", t);
            return null;
        }
    }

    private static Class<?> type(ClassLoader loader, String name) throws ClassNotFoundException {
        return Class.forName(name, false, loader);
    }

    private static Class<?> tryType(ClassLoader loader, String name) {
        try {
            return Class.forName(name, false, loader);
        } catch (ClassNotFoundException | LinkageError ignored) {
            return null;
        }
    }

    private static Method staticMethod(Class<?> owner, String name, Class<?> ret, Class<?>... args)
            throws NoSuchMethodException {
        Method m = owner.getDeclaredMethod(name, args);
        if (!Modifier.isStatic(m.getModifiers()) || m.getReturnType() != ret) {
            throw new IllegalStateException(owner.getName() + "." + name + " signature mismatch");
        }
        m.setAccessible(true);
        return m;
    }

    private static Method findStaticBySig(Class<?> owner, Class<?> ret, Class<?>... args) {
        for (Method m : owner.getDeclaredMethods()) {
            if (Modifier.isStatic(m.getModifiers())
                    && m.getReturnType() == ret
                    && Arrays.equals(m.getParameterTypes(), args)) {
                m.setAccessible(true);
                return m;
            }
        }
        return null;
    }

    private static List<Method> findAllStaticBySig(Class<?> owner, Class<?> ret, Class<?>... args) {
        List<Method> out = new ArrayList<>();
        for (Method m : owner.getDeclaredMethods()) {
            if (Modifier.isStatic(m.getModifiers())
                    && m.getReturnType() == ret
                    && Arrays.equals(m.getParameterTypes(), args)) {
                m.setAccessible(true);
                out.add(m);
            }
        }
        return out;
    }

    private static Method requireStaticBySig(Class<?> owner, String label, Class<?> ret, Class<?>... args) {
        Method m = findStaticBySig(owner, ret, args);
        if (m == null) {
            throw new IllegalStateException("Global/OriginOS 5 bridge method not found: " + label);
        }
        return m;
    }

    private static Field field(Class<?> owner, String name, Class<?> type) throws NoSuchFieldException {
        Field f = owner.getDeclaredField(name);
        if (Modifier.isStatic(f.getModifiers()) || f.getType() != type) {
            throw new IllegalStateException(owner.getName() + "." + name + " type mismatch");
        }
        f.setAccessible(true);
        return f;
    }

    private static Field fieldAny(Class<?> owner, String name) throws NoSuchFieldException {
        Field f = owner.getDeclaredField(name);
        if (Modifier.isStatic(f.getModifiers())) {
            throw new IllegalStateException(owner.getName() + "." + name + " is static");
        }
        f.setAccessible(true);
        return f;
    }

    private static Field optionalField(Class<?> owner, String name, Class<?> type) {
        try {
            return field(owner, name, type);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Field optionalFieldAny(Class<?> owner, String name) {
        try {
            return fieldAny(owner, name);
        } catch (Throwable ignored) {
            return null;
        }
    }

    static boolean isValidRect(RectF r) {
        if (r == null) return false;
        float w = r.width();
        float h = r.height();
        return Float.isFinite(r.left) && Float.isFinite(r.top)
                && Float.isFinite(r.right) && Float.isFinite(r.bottom)
                && w > 0.0f && h > 0.0f;
    }

    static float sanitizeNonNegative(float v, float fallback) {
        if (!Float.isFinite(v)) return fallback;
        return v < 0.0f ? 0.0f : v;
    }

    static float sanitizeUnit(float v, float fallback) {
        if (!Float.isFinite(v)) return fallback;
        if (v < 0.0f) return 0.0f;
        if (v > 1.0f) return 1.0f;
        return v;
    }

    static boolean isNonSquareIconType(Object iconType) {
        if (iconType == null) return false;
        String name = iconType.toString();
        return name.contains("WIDGET")
                || name.contains("IRREGULAR")
                || name.contains("1_2")
                || name.contains("2_1");
    }

    static boolean isAcceptableIconAspect(int w, int h) {
        if (w <= 0 || h <= 0) return false;
        float ratio = (float) w / (float) h;
        return ratio >= 0.80f && ratio <= 1.25f;
    }

    private static Field staticField(Class<?> owner, String name, Class<?> type) throws NoSuchFieldException {
        Field f = owner.getDeclaredField(name);
        if (!Modifier.isStatic(f.getModifiers()) || f.getType() != type) {
            throw new IllegalStateException(owner.getName() + "." + name + " static type mismatch");
        }
        f.setAccessible(true);
        return f;
    }

    private static Field findUniqueField(Class<?> owner, Class<?> type) {
        Field found = null;
        for (Field f : owner.getDeclaredFields()) {
            if (!Modifier.isStatic(f.getModifiers()) && f.getType() == type) {
                if (found != null) return null;
                f.setAccessible(true);
                found = f;
            }
        }
        return found;
    }

    private static Field requireUniqueField(Class<?> owner, Class<?> type) {
        Field f = findUniqueField(owner, type);
        if (f == null) {
            throw new IllegalStateException("Unique field of type " + type.getName() + " not found on " + owner.getName());
        }
        return f;
    }

    /**
     * Returns instance fields of given type sorted in R8 single-letter order:
     * lowercase (a..z) first, then uppercase (A..Z), then multi-char names.
     */
    private static List<Field> instanceFieldsOfType(Class<?> owner, Class<?> type) {
        List<Field> out = new ArrayList<>();
        for (Field f : owner.getDeclaredFields()) {
            if (!Modifier.isStatic(f.getModifiers()) && f.getType() == type) {
                f.setAccessible(true);
                out.add(f);
            }
        }
        Collections.sort(out, (a, b) -> {
            String na = a.getName(), nb = b.getName();
            int ra = r8Rank(na), rb = r8Rank(nb);
            return ra != rb ? Integer.compare(ra, rb) : na.compareTo(nb);
        });
        return out;
    }

    private static int r8Rank(String name) {
        if (name.length() == 1) {
            char c = name.charAt(0);
            if (c >= 'a' && c <= 'z') return 0;
            if (c >= 'A' && c <= 'Z') return 1;
        }
        return 2;
    }
}
