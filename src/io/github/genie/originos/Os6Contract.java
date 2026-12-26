package io.github.genie.originos;

import android.graphics.Bitmap;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.os.Binder;
import android.os.IBinder;
import android.os.Parcel;
import android.view.SurfaceControl;
import android.view.View;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;

import kotlin.Pair;
import kotlin.Triple;

/**
 * OriginOS 6 launcher contract resolver for OriginGenie.
 *
 * Resolution strategy:
 *   1. If the OriginOS 7 launcher contract (u.m.m(Object):int) is present, return false so
 *      upstream OriginOS 7 initialization runs unchanged.
 *   2. Fast-path binding for verified OriginOS 6 launcher builds (e.g. com.bbk.launcher2 16.0.0.811,
 *      where sfanim helpers live in package "n" and icon helpers in "f"/"e").
 *   3. Dynamic structural discovery starting from unobfuscated apptransition.sfanim.* and
 *      apptransition.floatingicon.VivoFloatingIconView classes so other OriginOS 6 builds keep
 *      working even if R8 renames obfuscated packages/methods.
 */
final class Os6Contract {

    private static final String TRANSITION = "apptransition.sfanim.Transition";
    private static final String WINDOW_TRANSITION = "apptransition.sfanim.WindowTransition";
    private static final String WINDOW_V_TRANSITION = "apptransition.sfanim.WindowVTransition";
    private static final String LAUNCHER_APP_TRANSITION = "apptransition.sfanim.LauncherAppTransition";
    private static final String LAUNCHER_APP_V_TRANSITION = "apptransition.sfanim.LauncherAppVTransition";
    private static final String FLOATING_ICON_VIEW = "apptransition.floatingicon.VivoFloatingIconView";
    private static final String SHARED_PREFIX = "com.android.systemui.shared.system.";

    private final ClassLoader loader;

    private Os6Contract(ClassLoader loader) {
        this.loader = loader;
    }

    /**
     * Entry point called from LauncherContract.<init>.
     * Returns true when this resolver populated the contract; false to fall through to upstream OS 7 code.
     */
    static boolean resolve(LauncherContract contract, ClassLoader loader) throws ReflectiveOperationException {
        if (isOriginOs7Default(loader)) {
            return false;
        }
        // Check if this is OriginOS 6 (apptransition.sfanim.Transition) vs OriginOS 5 (quickstepAppTransition.remote.Transition)
        if (tryType(loader, TRANSITION) != null) {
            Os6Contract resolver = new Os6Contract(loader);
            try {
                resolver.fillKnownOs6(contract);
                Log.INSTANCE.i("OriginOS 6 launcher contract matched (fast path, icons=" + (contract.icons != null) + ")");
                return true;
            } catch (ReflectiveOperationException | IllegalStateException | LinkageError fastPathMiss) {
                Log.INSTANCE.i("OriginOS 6 fast path skipped (" + fastPathMiss.getMessage() + "), trying dynamic discovery");
                resolver.fillDynamic(contract);
                Log.INSTANCE.i("OriginOS 6 launcher contract matched (dynamic: bridge="
                        + contract.bridge.getName() + ", icons=" + (contract.icons != null) + ")");
                return true;
            }
        }
        return Os5Contract.resolve(contract, loader);
    }

    private static Class<?> tryType(ClassLoader loader, String name) {
        try {
            return Class.forName(name, false, loader);
        } catch (ClassNotFoundException | LinkageError ignored) {
            return null;
        }
    }

    /** Exposed for unit/verification testing of the dynamic discovery path. */
    static void resolveDynamicOnly(LauncherContract contract, ClassLoader loader) throws ReflectiveOperationException {
        new Os6Contract(loader).fillDynamic(contract);
    }

    private static boolean isOriginOs7Default(ClassLoader loader) {
        try {
            Method m = Class.forName("u.m", false, loader).getDeclaredMethod("m", Object.class);
            return Modifier.isStatic(m.getModifiers()) && m.getReturnType() == int.class;
        } catch (ReflectiveOperationException | LinkageError ignored) {
            return false;
        }
    }

    /** Verified fast path for OriginOS 6 com.bbk.launcher2 (16.0.0.811). */
    private void fillKnownOs6(LauncherContract c) throws ReflectiveOperationException {
        Class<?> bridge = type("n.n");
        Class<?> rects = type("n.j");
        Class<?> value = type("n.p");
        Class<?> reversal = type("n.l");
        Class<?> callbackClass = type("n.k");
        Class<?> placeholderClass = type("n.a");
        Class<?> iconDataClass = type("n.d");

        c.bridge = bridge;
        c.starts = Collections.singletonList(staticMethod(bridge, "l", int.class, Object.class));
        c.cancel = staticMethod(bridge, "a", void.class, int.class, int.class);
        c.progress = staticMethod(bridge, "c", float.class, int.class);
        c.interrupt = staticMethod(bridge, "m", ArrayList.class, int.class);
        c.leashUpdates = Arrays.asList(
                staticMethod(bridge, "d", void.class, int.class, ArrayList.class, SurfaceControl.Transaction.class),
                staticMethod(bridge, "p", void.class, int.class, ArrayList.class, SurfaceControl.Transaction.class));
        c.reversals = Arrays.asList(
                staticMethod(bridge, "e", boolean.class, int.class, boolean.class,
                        float[].class, long[].class, RectF.class, RectF.class,
                        float.class, float.class, float.class, float.class),
                staticMethod(bridge, "f", boolean.class, int.class, boolean.class, reversal));
        c.retarget = staticMethod(bridge, "o", void.class, int.class, RectF.class);
        c.shift = staticMethod(bridge, "g", void.class, int.class, float.class, float.class);
        c.opacity = staticMethod(bridge, "n", void.class, int.class, float.class);
        c.callback = callbackClass.getDeclaredMethod("onTransact", int.class, Parcel.class, Parcel.class, int.class);

        fillTransitionCore(c, value);

        c.springs = c.new Springs(WINDOW_TRANSITION, rects.getName(), value.getName());
        c.vSprings = c.springs;
        c.reversalRects = Collections.singletonList(
                new Triple<>(reversal, field(reversal, "p", rects), c.springs));
        c.reversalIconStart = Collections.singletonList(field(reversal, "m", float.class));

        c.launcherWindow = staticMethod(type(WINDOW_TRANSITION), "c", SurfaceControl.class, View.class);
        fillSharedTargets(c, placeholderClass);
        c.placements = resolvePlacements();
        c.icons = resolveKnownIcons();
        if (c.icons == null) {
            c.icons = resolveDynamicIcons(type(LAUNCHER_APP_TRANSITION), "n");
        }
        c.iconFlags = Collections.singletonList(new Pair<>(
                field(type(LAUNCHER_APP_TRANSITION), "C", iconDataClass),
                field(iconDataClass, "a", boolean.class)));
        c.pacedFields = new ConcurrentHashMap<>();
    }

    /** Structural auto-discovery for any OriginOS 6 (or renamed) launcher build. */
    private void fillDynamic(LauncherContract c) throws ReflectiveOperationException {
        Class<?> transitionClass = type(TRANSITION);
        Class<?> windowClass = type(WINDOW_TRANSITION);
        Class<?> launcherAppClass = type(LAUNCHER_APP_TRANSITION);

        // 1. Discover Rects & Value classes directly from WindowTransition fields
        Class<?> rectsClass = null;
        Class<?> valueClass = null;
        for (Field f : windowClass.getDeclaredFields()) {
            if (Modifier.isStatic(f.getModifiers())) continue;
            Class<?> candidate = f.getType();
            Class<?> val = matchRectsClass(candidate);
            if (val != null) {
                rectsClass = candidate;
                valueClass = val;
                break;
            }
        }
        if (rectsClass == null || valueClass == null) {
            throw new IllegalStateException("Could not find Rects/Value types on " + WINDOW_TRANSITION);
        }

        String sfPkg = packageName(rectsClass);
        if (sfPkg.isEmpty()) {
            throw new IllegalStateException("Unexpected default package for " + rectsClass.getName());
        }

        // 2. Core Transition & Value fields
        fillTransitionCore(c, valueClass);

        // 3. WindowTransition springs & optional WindowVTransition
        c.springs = c.new Springs(windowClass.getName(), rectsClass.getName(), valueClass.getName());
        LauncherContract.Springs vSprings = tryResolveVSprings(c, valueClass);
        c.vSprings = (vSprings != null) ? vSprings : c.springs;

        // 4. Static launcherWindow(View): SurfaceControl on WindowTransition
        c.launcherWindow = findLauncherWindowMethod(windowClass);

        // 5. Scan sfPkg for bridge and callback
        List<Class<?>> pkgClasses = scanPackage(sfPkg);
        BridgeMatch bridgeMatch = findBridge(pkgClasses, rectsClass, vSprings != null);
        if (bridgeMatch == null) {
            throw new IllegalStateException("Could not find animation bridge in package " + sfPkg);
        }

        c.bridge = bridgeMatch.bridge;
        c.starts = bridgeMatch.starts;
        c.cancel = bridgeMatch.cancel;
        c.progress = bridgeMatch.progress;
        c.interrupt = bridgeMatch.interrupt;
        c.leashUpdates = bridgeMatch.leashUpdates;
        c.reversals = bridgeMatch.reversals;
        c.retarget = bridgeMatch.retarget;
        c.shift = bridgeMatch.shift;
        c.opacity = bridgeMatch.opacity;
        c.callback = findCallback(pkgClasses);

        // 6. Reversal data fields
        List<Triple<Class<?>, Field, LauncherContract.Springs>> revRects = new ArrayList<>();
        List<Field> revIconStarts = new ArrayList<>();
        for (ReversalMatch rm : bridgeMatch.reversalMatches) {
            LauncherContract.Springs ownerSprings = rm.isV ? c.vSprings : c.springs;
            revRects.add(new Triple<>(rm.dataClass, rm.rectsField, ownerSprings));
            if (rm.iconStartField != null) {
                revIconStarts.add(rm.iconStartField);
            }
        }
        c.reversalRects = revRects;
        c.reversalIconStart = revIconStarts;

        // 7. Placeholder class (from Transition constructor param or sfPkg scan)
        Class<?> placeholderClass = findPlaceholderClass(transitionClass, sfPkg, pkgClasses);
        fillSharedTargets(c, placeholderClass);

        // 8. Optional placements, flying icon access, and icon hide flag
        c.placements = resolvePlacements();
        c.icons = resolveDynamicIcons(launcherAppClass, sfPkg);
        c.iconFlags = resolveDynamicIconFlags(launcherAppClass, sfPkg);
        c.pacedFields = new ConcurrentHashMap<>();
    }

    private void fillTransitionCore(LauncherContract c, Class<?> valueClass) throws ReflectiveOperationException {
        Class<?> transitionClass = type(TRANSITION);
        c.transition = transitionClass;
        c.scene = field(transitionClass, "a", int.class);
        c.open = fieldOrUnique(transitionClass, "d", boolean.class);
        c.binder = fieldOrUnique(transitionClass, "e", IBinder.class);
        c.targets = field(transitionClass, "g", ArrayList.class);
        c.placeholders = field(transitionClass, "h", ArrayList.class);

        c.valueStart = field(valueClass, "b", float.class);
        c.valueEnd = field(valueClass, "c", float.class);
        c.valueDamping = field(valueClass, "e", float.class);
        c.valueStiffness = field(valueClass, "f", float.class);
        c.valueVelocity = field(valueClass, "h", float.class);

        // Optional OS 7 / hybrid spring parameters (null on OriginOS 6 physical-only springs)
        c.valueModel = optionalField(valueClass, "i", int.class);
        c.valueDuration = optionalField(valueClass, "j", float.class);
        c.valueBounce = optionalField(valueClass, "k", float.class);
        c.valueLateDuration = optionalField(valueClass, "l", float.class);
        c.valueEasing = optionalField(valueClass, "n", float[].class);
    }

    private void fillSharedTargets(LauncherContract c, Class<?> placeholderClass) throws ReflectiveOperationException {
        c.remoteTarget = Class.forName("android.view.RemoteAnimationTarget");
        c.target = type(SHARED_PREFIX + "RemoteAnimationTargetCompat");
        c.wrapper = type(SHARED_PREFIX + "SurfaceControlCompat");
        c.targetLeash = field(c.target, "leash", c.wrapper);
        c.targetActivity = field(c.target, "activityType", int.class);
        c.targetApp = field(c.target, "app", c.remoteTarget);
        c.targetBounds = c.remoteTarget.getField("screenSpaceBounds");
        c.wrapped = field(c.wrapper, "mSurfaceControl", SurfaceControl.class);
        c.wrap = c.wrapper.getConstructor(SurfaceControl.class);
        c.placeholder = placeholderClass;
        c.placeholderLeash = field(placeholderClass, "a", SurfaceControl.class);
        c.placeholderBounds = field(placeholderClass, "f", Rect.class);
    }

    private LauncherContract.Springs tryResolveVSprings(LauncherContract c, Class<?> baseValueClass) {
        try {
            Class<?> vWindow = type(WINDOW_V_TRANSITION);
            for (Field f : vWindow.getDeclaredFields()) {
                if (Modifier.isStatic(f.getModifiers())) continue;
                Class<?> vVal = matchRectsClass(f.getType());
                if (vVal != null) {
                    if (c.valueEasing == null) {
                        c.valueEasing = optionalField(vVal, "n", float[].class);
                    }
                    return c.new Springs(vWindow.getName(), f.getType().getName(), vVal.getName());
                }
            }
        } catch (ReflectiveOperationException | IllegalStateException | LinkageError ignored) {
            // OriginOS 6 does not have WindowVTransition
        }
        return null;
    }

    private Class<?> matchRectsClass(Class<?> candidate) {
        if (candidate.isPrimitive() || candidate.isArray() || candidate.isInterface()) return null;
        String name = candidate.getName();
        if (name.startsWith("java.") || name.startsWith("android.")) return null;

        Field a = optionalField(candidate, "a", RectF.class);
        Field b = optionalField(candidate, "b", RectF.class);
        if (a == null || b == null) return null;

        Class<?> valueType = null;
        for (String springField : new String[]{"c", "d", "e", "f"}) {
            Field sf = optionalDeclaredField(candidate, springField);
            if (sf == null || Modifier.isStatic(sf.getModifiers()) || sf.getType().isPrimitive()) return null;
            if (valueType == null) {
                valueType = sf.getType();
            } else if (valueType != sf.getType()) {
                return null;
            }
        }
        if (valueType == null) return null;
        // Confirm valueType has the 5 physical spring float fields (start, end, damping, stiffness, velocity)
        for (String vf : new String[]{"b", "c", "e", "f", "h"}) {
            if (optionalField(valueType, vf, float.class) == null) return null;
        }
        return valueType;
    }

    private Method findLauncherWindowMethod(Class<?> windowClass) throws NoSuchMethodException {
        try {
            return staticMethod(windowClass, "c", SurfaceControl.class, View.class);
        } catch (NoSuchMethodException | IllegalStateException ignored) {
            for (Method m : windowClass.getDeclaredMethods()) {
                if (Modifier.isStatic(m.getModifiers())
                        && m.getReturnType() == SurfaceControl.class
                        && Arrays.equals(m.getParameterTypes(), new Class<?>[]{View.class})) {
                    m.setAccessible(true);
                    return m;
                }
            }
            throw new NoSuchMethodException("No static (View)->SurfaceControl method on " + windowClass.getName());
        }
    }

    private static final class ReversalMatch {
        final Class<?> dataClass;
        final Field rectsField;
        final Field iconStartField;
        final boolean isV;

        ReversalMatch(Class<?> dataClass, Field rectsField, Field iconStartField, boolean isV) {
            this.dataClass = dataClass;
            this.rectsField = rectsField;
            this.iconStartField = iconStartField;
            this.isV = isV;
        }
    }

    private static final class BridgeMatch {
        Class<?> bridge;
        List<Method> starts;
        Method cancel;
        Method progress;
        Method interrupt;
        List<Method> leashUpdates;
        List<Method> reversals;
        List<ReversalMatch> reversalMatches;
        Method retarget;
        Method shift;
        Method opacity;
    }

    private BridgeMatch findBridge(List<Class<?>> pkgClasses, Class<?> rectsClass, boolean hasVVariant) {
        Class<?> vRectsClass = null;
        if (hasVVariant) {
            try {
                Class<?> vWin = type(WINDOW_V_TRANSITION);
                for (Field f : vWin.getDeclaredFields()) {
                    if (!Modifier.isStatic(f.getModifiers()) && matchRectsClass(f.getType()) != null) {
                        vRectsClass = f.getType();
                        break;
                    }
                }
            } catch (ReflectiveOperationException ignored) {
            }
        }

        for (Class<?> cls : pkgClasses) {
            Method cancel = null;
            Method progress = null;
            Method interrupt = null;
            Method retarget = null;
            Method shift = null;
            Method opacity = null;
            Method legacyReversal = null;
            List<Method> leashUpdates = new ArrayList<>();
            List<Method> dataReversals = new ArrayList<>();
            List<ReversalMatch> revMatches = new ArrayList<>();
            List<Method> objectStarts = new ArrayList<>();

            Method[] methods = cls.getDeclaredMethods();
            Arrays.sort(methods, Comparator.comparing(Method::getName));

            for (Method m : methods) {
                if (!Modifier.isStatic(m.getModifiers())) continue;
                Class<?> ret = m.getReturnType();
                Class<?>[] p = m.getParameterTypes();

                if (ret == void.class && p.length == 2 && p[0] == int.class && p[1] == int.class) {
                    cancel = accessible(m);
                } else if (ret == float.class && p.length == 1 && p[0] == int.class) {
                    progress = accessible(m);
                } else if (ret == ArrayList.class && p.length == 1 && p[0] == int.class) {
                    interrupt = accessible(m);
                } else if (ret == void.class && p.length == 2 && p[0] == int.class && p[1] == RectF.class) {
                    retarget = accessible(m);
                } else if (ret == void.class && p.length == 3
                        && p[0] == int.class && p[1] == float.class && p[2] == float.class) {
                    shift = accessible(m);
                } else if (ret == void.class && p.length == 2 && p[0] == int.class && p[1] == float.class) {
                    opacity = accessible(m);
                } else if (ret == void.class && p.length == 3
                        && p[0] == int.class && p[1] == ArrayList.class
                        && p[2] == SurfaceControl.Transaction.class) {
                    leashUpdates.add(accessible(m));
                } else if (ret == boolean.class && p.length == 10
                        && p[0] == int.class && p[1] == boolean.class
                        && p[2] == float[].class && p[3] == long[].class
                        && p[4] == RectF.class && p[5] == RectF.class
                        && p[6] == float.class && p[7] == float.class
                        && p[8] == float.class && p[9] == float.class) {
                    legacyReversal = accessible(m);
                } else if (ret == boolean.class && p.length == 3
                        && p[0] == int.class && p[1] == boolean.class
                        && !p[2].isPrimitive()) {
                    Field rf = findFieldOfType(p[2], rectsClass);
                    boolean isV = false;
                    if (rf == null && vRectsClass != null) {
                        rf = findFieldOfType(p[2], vRectsClass);
                        isV = (rf != null);
                    }
                    if (rf != null) {
                        dataReversals.add(accessible(m));
                        Field iconStart = optionalField(p[2], isV ? "p" : "m", float.class);
                        revMatches.add(new ReversalMatch(p[2], rf, iconStart, isV));
                    }
                } else if (ret == int.class && p.length == 1 && p[0] == Object.class) {
                    objectStarts.add(accessible(m));
                }
            }

            if (cancel != null && progress != null && interrupt != null
                    && retarget != null && shift != null && opacity != null
                    && !leashUpdates.isEmpty() && !dataReversals.isEmpty() && !objectStarts.isEmpty()) {
                BridgeMatch bm = new BridgeMatch();
                bm.bridge = cls;
                bm.cancel = cancel;
                bm.progress = progress;
                bm.interrupt = interrupt;
                bm.leashUpdates = leashUpdates;
                bm.retarget = retarget;
                bm.shift = shift;
                bm.opacity = opacity;

                List<Method> allReversals = new ArrayList<>();
                if (legacyReversal != null) allReversals.add(legacyReversal);
                allReversals.addAll(dataReversals);
                bm.reversals = allReversals;
                bm.reversalMatches = revMatches;

                // Select launcher app start method(s):
                // R8 orders static int(Object) methods alphabetically by original name:
                // startFloatingWindowApp < startIslandApp < startLauncherApp (< startLauncherAppV)
                int wantedStarts = hasVVariant ? 2 : 1;
                if (objectStarts.size() > wantedStarts) {
                    bm.starts = new ArrayList<>(
                            objectStarts.subList(objectStarts.size() - wantedStarts, objectStarts.size()));
                } else {
                    bm.starts = objectStarts;
                }
                return bm;
            }
        }
        return null;
    }

    private Method findCallback(List<Class<?>> pkgClasses) throws NoSuchMethodException {
        for (Class<?> cls : pkgClasses) {
            if (Binder.class.isAssignableFrom(cls)) {
                try {
                    return cls.getDeclaredMethod("onTransact", int.class, Parcel.class, Parcel.class, int.class);
                } catch (NoSuchMethodException ignored) {
                }
            }
        }
        throw new NoSuchMethodException("Could not find Binder callback class with onTransact");
    }

    private Class<?> findPlaceholderClass(Class<?> transitionClass, String sfPkg, List<Class<?>> pkgClasses) {
        // Primary: inspect Transition's 4-arg constructor parameter (apptransition.c) for field of placeholder type
        for (Constructor<?> ctor : transitionClass.getDeclaredConstructors()) {
            Class<?>[] params = ctor.getParameterTypes();
            if (params.length == 4 && params[0] == boolean.class && params[1] == int.class && params[2] == IBinder.class) {
                for (Field f : params[3].getDeclaredFields()) {
                    if (Modifier.isStatic(f.getModifiers())) continue;
                    Class<?> candidate = f.getType();
                    if (sfPkg.equals(packageName(candidate)) && isPlaceholderClass(candidate)) {
                        return candidate;
                    }
                }
            }
        }
        // Fallback: scan sfPkg for class holding SurfaceControl 'a', Rect 'f', and Paint
        for (Class<?> cls : pkgClasses) {
            if (isPlaceholderClass(cls)) {
                return cls;
            }
        }
        throw new IllegalStateException("Could not find placeholder AppWindow class in " + sfPkg);
    }

    private boolean isPlaceholderClass(Class<?> cls) {
        if (optionalField(cls, "a", SurfaceControl.class) == null) return false;
        if (optionalField(cls, "f", Rect.class) == null) return false;
        for (Field f : cls.getDeclaredFields()) {
            if (!Modifier.isStatic(f.getModifiers()) && f.getType() == Paint.class) {
                return true;
            }
        }
        return false;
    }

    private static Pair<Method, Method> resolvePlacements() {
        try {
            Class<?> tx = SurfaceControl.Transaction.class;
            return new Pair<>(
                    tx.getMethod("setMatrix", SurfaceControl.class, Matrix.class, float[].class),
                    tx.getMethod("setWindowCrop", SurfaceControl.class, Rect.class));
        } catch (NoSuchMethodException e) {
            Log.INSTANCE.e("Dragged windows can't be followed on this build", e);
            return null;
        }
    }

    private LauncherContract.IconAccess resolveKnownIcons() {
        try {
            Class<?> controller = type("f.j");
            Class<?> item = type("f.a");
            Class<?> info = type("f.k");
            Class<?> floating = type("e.c");
            return new LauncherContract.IconAccess(
                    staticMethod(controller, "x", controller),
                    instanceGetter(controller, "w", item),
                    instanceGetter(item, "j", info),
                    field(info, "b", Bitmap.class),
                    field(info, "l", Rect.class),
                    instanceGetter(controller, "v", floating),
                    instanceGetter(floating, "getSelfView", View.class));
        } catch (ReflectiveOperationException | IllegalStateException e) {
            return null;
        }
    }

    private LauncherContract.IconAccess resolveDynamicIcons(Class<?> launcherAppClass, String sfPkg) {
        try {
            // 1. Find floating icon interface from unobfuscated VivoFloatingIconView
            Class<?> floatingView = type(FLOATING_ICON_VIEW);
            Class<?> floatingIface = null;
            Method getSelfView = null;
            for (Class<?> iface : floatingView.getInterfaces()) {
                try {
                    Method m = iface.getMethod("getSelfView");
                    if (!Modifier.isStatic(m.getModifiers()) && m.getReturnType() == View.class) {
                        floatingIface = iface;
                        getSelfView = m;
                        break;
                    }
                } catch (NoSuchMethodException ignored) {
                }
            }
            if (floatingIface == null) return null;

            // 2. Find IconItem and IconInfo from LauncherAppTransition's 4th constructor param (n.h)
            Class<?> itemClass = null;
            Class<?> infoClass = null;
            Method itemToInfo = null;
            Field bitmapField = null;
            Field contentField = null;

            for (Constructor<?> ctor : launcherAppClass.getDeclaredConstructors()) {
                Class<?>[] params = ctor.getParameterTypes();
                if (params.length != 4) continue;
                Class<?> holder = params[3];
                for (Method m : holder.getDeclaredMethods()) {
                    if (Modifier.isStatic(m.getModifiers()) || m.getParameterCount() != 0) continue;
                    Class<?> candidateItem = m.getReturnType();
                    if (candidateItem.isPrimitive() || sfPkg.equals(packageName(candidateItem))) continue;
                    if (candidateItem.getName().startsWith("java.") || candidateItem.getName().startsWith("android.")) continue;

                    for (Method im : candidateItem.getMethods()) {
                        if (Modifier.isStatic(im.getModifiers()) || im.getParameterCount() != 0) continue;
                        Class<?> candidateInfo = im.getReturnType();
                        Field bf = optionalField(candidateInfo, "b", Bitmap.class);
                        Field cf = optionalField(candidateInfo, "l", Rect.class);
                        if (bf != null && cf != null) {
                            itemClass = candidateItem;
                            infoClass = candidateInfo;
                            itemToInfo = im;
                            bitmapField = bf;
                            contentField = cf;
                            break;
                        }
                    }
                    if (itemClass != null) break;
                }
                if (itemClass != null) break;
            }
            if (itemClass == null || infoClass == null) return null;

            // 3. Scan item's package for the singleton controller returning both Item and Floating
            String itemPkg = packageName(itemClass);
            for (Class<?> cls : scanPackage(itemPkg)) {
                Method singleton = null;
                Method getItem = null;
                Method getFloating = null;
                for (Method m : cls.getMethods()) {
                    if (m.getParameterCount() != 0) continue;
                    if (Modifier.isStatic(m.getModifiers()) && m.getReturnType() == cls) {
                        singleton = m;
                    } else if (!Modifier.isStatic(m.getModifiers())) {
                        if (m.getReturnType() == itemClass) {
                            getItem = m;
                        } else if (m.getReturnType() == floatingIface) {
                            getFloating = m;
                        }
                    }
                }
                if (singleton != null && getItem != null && getFloating != null) {
                    return new LauncherContract.IconAccess(
                            singleton, getItem, itemToInfo, bitmapField, contentField, getFloating, getSelfView);
                }
            }
        } catch (Throwable e) {
            Log.INSTANCE.e("The launcher's icon can't be bent on this build", e);
        }
        return null;
    }

    private List<Pair<Field, Field>> resolveDynamicIconFlags(Class<?> launcherAppClass, String sfPkg) {
        List<Pair<Field, Field>> result = new ArrayList<>();
        tryAddIconFlag(result, launcherAppClass, sfPkg);
        try {
            tryAddIconFlag(result, type(LAUNCHER_APP_V_TRANSITION), sfPkg);
        } catch (ClassNotFoundException ignored) {
        }
        if (result.isEmpty()) {
            Log.INSTANCE.e("The launcher's icon can't be held back on this build",
                    new IllegalStateException("Icon flag field not found"));
        }
        return result;
    }

    private void tryAddIconFlag(List<Pair<Field, Field>> out, Class<?> owner, String sfPkg) {
        Field preferred = optionalDeclaredField(owner, "C");
        if (preferred != null && !Modifier.isStatic(preferred.getModifiers())
                && sfPkg.equals(packageName(preferred.getType()))) {
            Field flag = optionalField(preferred.getType(), "a", boolean.class);
            if (flag != null) {
                preferred.setAccessible(true);
                out.add(new Pair<>(preferred, flag));
                return;
            }
        }
        for (Field f : owner.getDeclaredFields()) {
            if (Modifier.isStatic(f.getModifiers())) continue;
            if (!sfPkg.equals(packageName(f.getType()))) continue;
            Field flag = optionalField(f.getType(), "a", boolean.class);
            if (flag != null && optionalField(f.getType(), "f", RectF.class) != null) {
                f.setAccessible(true);
                out.add(new Pair<>(f, flag));
                return;
            }
        }
    }

    private List<Class<?>> scanPackage(String pkg) {
        List<Class<?>> found = new ArrayList<>();
        for (char c = 'a'; c <= 'z'; c++) {
            tryLoad(found, pkg + "." + c);
        }
        // Also cover R8 two-character names if package has > 26 classes
        for (char c = 'a'; c <= 'z'; c++) {
            for (char d = '0'; d <= '9'; d++) {
                tryLoad(found, pkg + "." + c + d);
            }
        }
        return found;
    }

    private void tryLoad(List<Class<?>> out, String name) {
        try {
            out.add(Class.forName(name, false, loader));
        } catch (ClassNotFoundException | LinkageError ignored) {
        }
    }

    private Class<?> type(String name) throws ClassNotFoundException {
        return Class.forName(name, false, loader);
    }

    private static String packageName(Class<?> cls) {
        String name = cls.getName();
        int dot = name.lastIndexOf('.');
        return (dot > 0) ? name.substring(0, dot) : "";
    }

    private static Method accessible(Method m) {
        m.setAccessible(true);
        return m;
    }

    private static Method staticMethod(Class<?> owner, String name, Class<?> returns, Class<?>... args)
            throws NoSuchMethodException {
        Method m = owner.getDeclaredMethod(name, args);
        if (!Modifier.isStatic(m.getModifiers()) || m.getReturnType() != returns) {
            throw new IllegalStateException(owner.getName() + "." + name + " signature mismatch");
        }
        m.setAccessible(true);
        return m;
    }

    private static Method instanceGetter(Class<?> owner, String name, Class<?> returns)
            throws NoSuchMethodException {
        Method m = owner.getMethod(name);
        if (Modifier.isStatic(m.getModifiers()) || m.getReturnType() != returns) {
            throw new IllegalStateException(owner.getName() + "." + name + " signature mismatch");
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

    private static Field fieldOrUnique(Class<?> owner, String preferred, Class<?> type) throws NoSuchFieldException {
        Field f = optionalField(owner, preferred, type);
        if (f != null) return f;
        Field unique = findFieldOfType(owner, type);
        if (unique != null) return unique;
        throw new NoSuchFieldException(owner.getName() + "." + preferred + ":" + type.getName());
    }

    private static Field findFieldOfType(Class<?> owner, Class<?> type) {
        Field match = null;
        for (Field f : owner.getDeclaredFields()) {
            if (!Modifier.isStatic(f.getModifiers()) && f.getType() == type) {
                if (match != null) return null; // ambiguous
                match = f;
            }
        }
        if (match != null) match.setAccessible(true);
        return match;
    }

    private static Field optionalField(Class<?> owner, String name, Class<?> type) {
        Field f = optionalDeclaredField(owner, name);
        if (f != null && !Modifier.isStatic(f.getModifiers()) && f.getType() == type) {
            f.setAccessible(true);
            return f;
        }
        return null;
    }

    private static Field optionalDeclaredField(Class<?> owner, String name) {
        try {
            return owner.getDeclaredField(name);
        } catch (NoSuchFieldException ignored) {
            return null;
        }
    }
}
