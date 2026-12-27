package io.github.genie.originos;

import android.content.Context;
import android.content.Intent;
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
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import kotlin.Pair;
import kotlin.Triple;

/**
 * Unified China & Global OriginOS launcher contract resolver for OriginGenie.
 *
 * Supports both launcher package names automatically with zero user toggle:
 *   - China ROM  (OriginOS 5, 6, 7): package `com.bbk.launcher2`
 *   - Global ROM (OriginOS 6 Global): package `com.android.launcher3`
 *
 * Resolution tiers:
 *   1. China OriginOS 7 (`u.m` + `apptransition.sfanim.WindowVTransition`) -> upstream OS 7 path.
 *   2. China OriginOS 6 (`apptransition.sfanim.Transition`, verified `16.0.0.811`: `n.n` / `f.j`).
 *   3. Global OriginOS 6 (`apptransition.sfanim.Transition`, verified `16.0.0.830`: `gdt.gdm` / `gdh.gdj`).
 *   4. Universal structural auto-discovery for any other China or Global OriginOS 6 (`16.x`) build,
 *      including custom ProGuard/R8 dictionaries (e.g. `gda..gdz` prefix).
 *   5. OriginOS 5 (`quickstepAppTransition.remote.Transition`, verified `15.0.1.690`) via `Os5Contract`.
 */
public final class Os6Contract {

    public static final String LAUNCHER_CN = "com.bbk.launcher2";
    public static final String LAUNCHER_GLOBAL = "com.android.launcher3";

    private static final String HOME_ASK_ACTION = "io.github.genie.originos.HOME";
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

    /** Returns true if pkg is either China (`com.bbk.launcher2`) or Global (`com.android.launcher3`) vivo launcher. */
    public static boolean isLauncherPackage(String pkg) {
        return LAUNCHER_CN.equals(pkg) || LAUNCHER_GLOBAL.equals(pkg);
    }

    /** Used by HookEntry.handleLoadPackage() to hook only the main process of China or Global launcher. */
    public static boolean isSupportedLauncher(String packageName, String processName) {
        return isLauncherPackage(packageName) && packageName.equals(processName);
    }

    /** Used by HomeStore$Companion.ask() to request a home preview from whichever launcher is active. */
    public static void askHome(Context context) {
        if (context == null) return;
        for (String pkg : new String[]{LAUNCHER_CN, LAUNCHER_GLOBAL}) {
            try {
                context.sendBroadcast(new Intent(HOME_ASK_ACTION).setPackage(pkg));
            } catch (Throwable ignored) {
            }
        }
    }

    /**
     * Entry point called from LauncherContract.<init>.
     * Returns true when this resolver populated the contract; false to fall through to upstream OS 7 code.
     */
    static boolean resolve(LauncherContract contract, ClassLoader loader) throws ReflectiveOperationException {
        String rom = describeRom();
        if (isOriginOs7Default(loader)) {
            Log.INSTANCE.i("OriginOS 7 launcher contract matched [" + rom + "] (upstream)");
            return false;
        }
        if (tryType(loader, TRANSITION) != null) {
            Os6Contract resolver = new Os6Contract(loader);
            try {
                resolver.fillKnownCnOs6(contract);
                Log.INSTANCE.i("OriginOS 6 CN launcher contract matched [" + rom
                        + "] (fast path n.n, icons=" + (contract.icons != null) + ")");
                return true;
            } catch (ReflectiveOperationException | IllegalStateException | LinkageError cnMiss) {
                try {
                    resolver.fillKnownGlobalOs6(contract);
                    Log.INSTANCE.i("OriginOS 6 Global launcher contract matched [" + rom
                            + "] (fast path gdt.gdm, icons=" + (contract.icons != null) + ")");
                    return true;
                } catch (ReflectiveOperationException | IllegalStateException | LinkageError glMiss) {
                    Log.INSTANCE.i("OriginOS 6 fast paths skipped [" + rom + "] (cn="
                            + cnMiss.getMessage() + ", global=" + glMiss.getMessage()
                            + "), trying dynamic discovery");
                    resolver.fillDynamic(contract);
                    Log.INSTANCE.i("OriginOS 6 launcher contract matched [" + rom
                            + "] (dynamic: bridge=" + contract.bridge.getName()
                            + ", icons=" + (contract.icons != null) + ")");
                    return true;
                }
            }
        }
        return Os5Contract.resolve(contract, loader);
    }

    /** Returns true when running on a Global/Overseas vivo/iQOO ROM. */
    static boolean isGlobalRom() {
        return parseGlobalProp(sysProp("ro.vivo.product.overseas", "no"));
    }

    static boolean parseGlobalProp(String overseasProp) {
        if (overseasProp == null) return false;
        String trimmed = overseasProp.trim();
        return !trimmed.isEmpty() && !"no".equalsIgnoreCase(trimmed)
                && !"false".equalsIgnoreCase(trimmed) && !"0".equals(trimmed);
    }

    static String describeRom() {
        String region = isGlobalRom() ? "Global" : "CN";
        String osName = sysProp("ro.vivo.os.name", "");
        String osVer = sysProp("ro.vivo.os.version", "");
        if (osName.isEmpty() && osVer.isEmpty()) {
            String sdk = sysProp("ro.build.version.sdk", "");
            return sdk.isEmpty() ? region : (region + " · SDK " + sdk);
        }
        String label = osName.isEmpty() ? osVer : (osVer.isEmpty() ? osName : osName + " " + osVer);
        return region + " · " + label;
    }

    private static String sysProp(String key, String fallback) {
        try {
            Method get = Class.forName("android.os.SystemProperties")
                    .getMethod("get", String.class, String.class);
            Object val = get.invoke(null, key, fallback);
            return val instanceof String ? (String) val : fallback;
        } catch (Throwable ignored) {
            return fallback;
        }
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
            if (tryType(loader, WINDOW_V_TRANSITION) == null || tryType(loader, "u.j") == null) {
                return false;
            }
            Method m = Class.forName("u.m", false, loader).getDeclaredMethod("m", Object.class);
            return Modifier.isStatic(m.getModifiers()) && m.getReturnType() == int.class;
        } catch (ReflectiveOperationException | LinkageError ignored) {
            return false;
        }
    }

    /** Verified fast path for China OriginOS 6 com.bbk.launcher2 (16.0.0.811). */
    private void fillKnownCnOs6(LauncherContract c) throws ReflectiveOperationException {
        Class<?> bridge = type("n.n");
        Class<?> rects = type("n.j");
        Class<?> value = type("n.p");
        Class<?> reversal = type("n.l");
        Class<?> callbackClass = type("n.k");
        Class<?> placeholderClass = type("n.a");
        Class<?> iconDataClass = type("n.d");
        Class<?> windowClass = type(WINDOW_TRANSITION);
        Class<?> launcherAppClass = type(LAUNCHER_APP_TRANSITION);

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
        c.callback = accessible(callbackClass.getDeclaredMethod("onTransact",
                int.class, Parcel.class, Parcel.class, int.class));

        fillTransitionCore(c, value);

        c.springs = c.new Springs(
                windowClass, rects,
                field(windowClass, "q", rects),
                field(windowClass, "r", value),
                field(windowClass, "s", value),
                field(rects, "a", RectF.class),
                field(rects, "b", RectF.class),
                field(windowClass, "l", float.class),
                Arrays.asList(
                        field(rects, "c", value),
                        field(rects, "d", value),
                        field(rects, "e", value),
                        field(rects, "f", value)));
        c.vSprings = c.springs;
        c.reversalRects = Collections.singletonList(
                new Triple<>(reversal, field(reversal, "p", rects), c.springs));
        c.reversalIconStart = Collections.singletonList(field(reversal, "m", float.class));

        c.launcherWindow = staticMethod(windowClass, "c", SurfaceControl.class, View.class);
        fillSharedTargets(c, placeholderClass);
        c.placements = resolvePlacements();
        c.icons = resolveKnownCnIcons();
        if (c.icons == null) {
            c.icons = resolveDynamicIcons(launcherAppClass, "n");
        }
        c.iconFlags = Collections.singletonList(new Pair<>(
                field(launcherAppClass, "C", iconDataClass),
                field(iconDataClass, "a", boolean.class)));
        c.pacedFields = new ConcurrentHashMap<>();
    }

    /** Verified fast path for Global OriginOS 6 com.android.launcher3 (16.0.0.830). */
    private void fillKnownGlobalOs6(LauncherContract c) throws ReflectiveOperationException {
        Class<?> bridge = type("gdt.gdm");
        Class<?> rects = type("gdt.gdi");
        Class<?> value = type("gdt.gdo");
        Class<?> reversal = type("gdt.gdk");
        Class<?> callbackClass = type("gdt.gdj");
        Class<?> placeholderClass = type("gdt.gda");
        Class<?> iconDataClass = type("gdt.gdd");
        Class<?> transitionClass = type(TRANSITION);
        Class<?> windowClass = type(WINDOW_TRANSITION);
        Class<?> launcherAppClass = type(LAUNCHER_APP_TRANSITION);

        c.bridge = bridge;
        c.starts = Collections.singletonList(staticMethod(bridge, "gdl", int.class, Object.class));
        c.cancel = staticMethod(bridge, "gda", void.class, int.class, int.class);
        c.progress = staticMethod(bridge, "gdc", float.class, int.class);
        c.interrupt = staticMethod(bridge, "gdm", ArrayList.class, int.class);
        c.leashUpdates = Arrays.asList(
                staticMethod(bridge, "gdd", void.class, int.class, ArrayList.class, SurfaceControl.Transaction.class),
                staticMethod(bridge, "gdp", void.class, int.class, ArrayList.class, SurfaceControl.Transaction.class));
        c.reversals = Arrays.asList(
                staticMethod(bridge, "gde", boolean.class, int.class, boolean.class,
                        float[].class, long[].class, RectF.class, RectF.class,
                        float.class, float.class, float.class, float.class),
                staticMethod(bridge, "gdf", boolean.class, int.class, boolean.class, reversal));
        c.retarget = staticMethod(bridge, "gdo", void.class, int.class, RectF.class);
        c.shift = staticMethod(bridge, "gdg", void.class, int.class, float.class, float.class);
        c.opacity = staticMethod(bridge, "gdn", void.class, int.class, float.class);
        c.callback = accessible(callbackClass.getDeclaredMethod("onTransact",
                int.class, Parcel.class, Parcel.class, int.class));

        c.transition = transitionClass;
        c.scene = field(transitionClass, "gda", int.class);
        c.open = field(transitionClass, "gdd", boolean.class);
        c.binder = field(transitionClass, "gde", IBinder.class);
        c.targets = field(transitionClass, "gdg", ArrayList.class);
        c.placeholders = field(transitionClass, "gdh", ArrayList.class);

        c.valueStart = field(value, "gdb", float.class);
        c.valueEnd = field(value, "gdc", float.class);
        c.valueDamping = field(value, "gde", float.class);
        c.valueStiffness = field(value, "gdf", float.class);
        c.valueVelocity = field(value, "gdh", float.class);
        c.valueModel = null;
        c.valueDuration = null;
        c.valueBounce = null;
        c.valueLateDuration = null;
        c.valueEasing = null;

        c.springs = c.new Springs(
                windowClass, rects,
                field(windowClass, "b", rects),
                field(windowClass, "c", value),
                field(windowClass, "d", value),
                field(rects, "gda", RectF.class),
                field(rects, "gdb", RectF.class),
                field(windowClass, "gdl", float.class),
                Arrays.asList(
                        field(rects, "gdc", value),
                        field(rects, "gdd", value),
                        field(rects, "gde", value),
                        field(rects, "gdf", value)));
        c.vSprings = c.springs;
        c.reversalRects = Collections.singletonList(
                new Triple<>(reversal, field(reversal, "gdp", rects), c.springs));
        c.reversalIconStart = Collections.singletonList(field(reversal, "gdm", float.class));

        c.launcherWindow = staticMethod(windowClass, "f", SurfaceControl.class, View.class);
        fillSharedTargets(c, placeholderClass);
        c.placements = resolvePlacements();
        c.icons = resolveKnownGlobalIcons();
        if (c.icons == null) {
            c.icons = resolveDynamicIcons(launcherAppClass, "gdt");
        }
        c.iconFlags = Collections.singletonList(new Pair<>(
                field(launcherAppClass, "n", iconDataClass),
                field(iconDataClass, "gda", boolean.class)));
        c.pacedFields = new ConcurrentHashMap<>();
    }

    /** Structural auto-discovery for any China or Global OriginOS 6 (`16.x`) launcher build. */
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
        c.springs = createSprings(c, windowClass, rectsClass, valueClass);
        LauncherContract.Springs vSprings = tryResolveVSprings(c, valueClass);
        c.vSprings = (vSprings != null) ? vSprings : c.springs;

        // 4. Static launcherWindow(View): SurfaceControl on WindowTransition
        c.launcherWindow = findLauncherWindowMethod(windowClass);

        // 5. Scan sfPkg (auto-adapting to custom R8 prefix like gd* from rectsClass) for bridge & callback
        List<Class<?>> pkgClasses = scanPackage(sfPkg, rectsClass.getSimpleName());
        BridgeMatch bridgeMatch = findBridge(pkgClasses, rectsClass, windowClass, launcherAppClass, vSprings != null);
        if (bridgeMatch == null && !"apptransition.sfanim".equals(sfPkg)) {
            List<Class<?>> sfAnimClasses = scanPackage("apptransition.sfanim", null);
            bridgeMatch = findBridge(sfAnimClasses, rectsClass, windowClass, launcherAppClass, vSprings != null);
            if (bridgeMatch != null) {
                pkgClasses.addAll(sfAnimClasses);
            }
        }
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

    private LauncherContract.Springs createSprings(
            LauncherContract c, Class<?> windowClass, Class<?> rectsClass, Class<?> valueClass)
            throws ReflectiveOperationException {
        Field rectField = fieldOrUnique(windowClass, "q", rectsClass);

        Field alphaField = optionalField(windowClass, "r", valueClass);
        Field radiusField = optionalField(windowClass, "s", valueClass);
        if (alphaField == null || radiusField == null) {
            List<Field> winValues = instanceFieldsOfType(windowClass, valueClass);
            if (winValues.size() < 2) {
                throw new IllegalStateException("Expected >=2 Value fields on " + windowClass.getName());
            }
            if (alphaField == null) alphaField = winValues.get(0);
            if (radiusField == null) radiusField = winValues.get(1);
        }

        Field fromField = optionalField(rectsClass, "a", RectF.class);
        Field toField = optionalField(rectsClass, "b", RectF.class);
        if (fromField == null || toField == null) {
            List<Field> rectFs = instanceFieldsOfType(rectsClass, RectF.class);
            if (rectFs.size() < 2) {
                throw new IllegalStateException("Expected >=2 RectF fields on " + rectsClass.getName());
            }
            if (fromField == null) fromField = rectFs.get(0);
            if (toField == null) toField = rectFs.get(1);
        }

        List<Field> rectSprings = new ArrayList<>(4);
        for (String n : new String[]{"c", "d", "e", "f"}) {
            Field sf = optionalField(rectsClass, n, valueClass);
            if (sf != null) rectSprings.add(sf);
        }
        if (rectSprings.size() != 4) {
            List<Field> allVals = instanceFieldsOfType(rectsClass, valueClass);
            if (allVals.size() < 4) {
                throw new IllegalStateException("Expected >=4 spring Value fields on " + rectsClass.getName());
            }
            rectSprings = new ArrayList<>(allVals.subList(0, 4));
        }

        Field iconStartField = optionalField(windowClass, "l", float.class);
        if (iconStartField == null) {
            List<Field> floats = instanceFieldsOfType(windowClass, float.class);
            if (floats.isEmpty()) {
                throw new IllegalStateException("Expected iconStart float field on " + windowClass.getName());
            }
            iconStartField = floats.get(0);
        }

        return c.new Springs(
                windowClass, rectsClass,
                rectField, alphaField, radiusField,
                fromField, toField, iconStartField, rectSprings);
    }

    private void fillTransitionCore(LauncherContract c, Class<?> valueClass) throws ReflectiveOperationException {
        Class<?> transitionClass = type(TRANSITION);
        c.transition = transitionClass;

        Field sceneField = optionalField(transitionClass, "a", int.class);
        if (sceneField == null) {
            List<Field> ints = instanceFieldsOfType(transitionClass, int.class);
            if (ints.isEmpty()) throw new NoSuchFieldException(transitionClass.getName() + ".scene:int");
            sceneField = ints.get(0);
        }
        c.scene = sceneField;
        c.open = fieldOrUnique(transitionClass, "d", boolean.class);
        c.binder = fieldOrUnique(transitionClass, "e", IBinder.class);

        Field targetsField = optionalField(transitionClass, "g", ArrayList.class);
        Field placeholdersField = optionalField(transitionClass, "h", ArrayList.class);
        if (targetsField == null || placeholdersField == null) {
            List<Field> lists = instanceFieldsOfType(transitionClass, ArrayList.class);
            if (lists.size() < 2) {
                throw new NoSuchFieldException(transitionClass.getName() + " ArrayList fields < 2");
            }
            if (targetsField == null) targetsField = lists.get(0);
            if (placeholdersField == null) placeholdersField = lists.get(1);
        }
        c.targets = targetsField;
        c.placeholders = placeholdersField;

        Field vStart = optionalField(valueClass, "b", float.class);
        Field vEnd = optionalField(valueClass, "c", float.class);
        Field vDamp = optionalField(valueClass, "e", float.class);
        Field vStiff = optionalField(valueClass, "f", float.class);
        Field vVel = optionalField(valueClass, "h", float.class);
        if (vStart != null && vEnd != null && vDamp != null && vStiff != null && vVel != null) {
            c.valueStart = vStart;
            c.valueEnd = vEnd;
            c.valueDamping = vDamp;
            c.valueStiffness = vStiff;
            c.valueVelocity = vVel;
        } else {
            List<Field> vFloats = instanceFieldsOfType(valueClass, float.class);
            if (vFloats.size() < 6) {
                throw new IllegalStateException("Value class " + valueClass.getName() + " has < 6 float fields");
            }
            // SpringModelData float layout: [0]start, [1]end, [2]dampingRatio, [3]stiffness, [4]minVisiChange, [5]startVelocity
            c.valueStart = vFloats.get(0);
            c.valueEnd = vFloats.get(1);
            c.valueDamping = vFloats.get(2);
            c.valueStiffness = vFloats.get(3);
            c.valueVelocity = vFloats.get(5);
        }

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

        Field phLeash = optionalField(placeholderClass, "a", SurfaceControl.class);
        if (phLeash == null) {
            List<Field> scFields = instanceFieldsOfType(placeholderClass, SurfaceControl.class);
            if (scFields.isEmpty()) {
                throw new NoSuchFieldException(placeholderClass.getName() + " SurfaceControl field not found");
            }
            phLeash = scFields.get(0);
        }
        c.placeholderLeash = phLeash;
        c.placeholderBounds = fieldOrUnique(placeholderClass, "f", Rect.class);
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
                    return createSprings(c, vWindow, f.getType(), vVal);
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

        // Fast exact match (CN OS 6/7 layout)
        Field a = optionalField(candidate, "a", RectF.class);
        Field b = optionalField(candidate, "b", RectF.class);
        if (a != null && b != null) {
            Class<?> valueType = null;
            boolean ok = true;
            for (String springField : new String[]{"c", "d", "e", "f"}) {
                Field sf = optionalDeclaredField(candidate, springField);
                if (sf == null || Modifier.isStatic(sf.getModifiers()) || sf.getType().isPrimitive()) {
                    ok = false;
                    break;
                }
                if (valueType == null) {
                    valueType = sf.getType();
                } else if (valueType != sf.getType()) {
                    ok = false;
                    break;
                }
            }
            if (ok && valueType != null) {
                boolean hasFloats = true;
                for (String vf : new String[]{"b", "c", "e", "f", "h"}) {
                    if (optionalField(valueType, vf, float.class) == null) {
                        hasFloats = false;
                        break;
                    }
                }
                if (hasFloats) return valueType;
            }
        }

        // Structural fallback for Global / custom-dictionary OS 6 builds (e.g. gdt.gdi + gdt.gdo):
        // exactly 2 RectF fields + >=4 fields of the same same-package Value class with >=6 float fields
        List<Field> rectFs = instanceFieldsOfType(candidate, RectF.class);
        if (rectFs.size() != 2) return null;
        String candPkg = packageName(candidate);
        for (Field f : candidate.getDeclaredFields()) {
            if (Modifier.isStatic(f.getModifiers())) continue;
            Class<?> vt = f.getType();
            if (vt.isPrimitive() || vt.isArray() || vt.isInterface() || vt == RectF.class) continue;
            if (!candPkg.equals(packageName(vt))) continue;
            if (instanceFieldsOfType(candidate, vt).size() >= 4
                    && instanceFieldsOfType(vt, float.class).size() >= 6) {
                return vt;
            }
        }
        return null;
    }

    private Method findLauncherWindowMethod(Class<?> windowClass) throws NoSuchMethodException {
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

    private BridgeMatch findBridge(
            List<Class<?>> pkgClasses,
            Class<?> rectsClass,
            Class<?> windowClass,
            Class<?> launcherAppClass,
            boolean hasVVariant) {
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
            Method cancel2 = null;
            List<Method> cancel1Candidates = new ArrayList<>();
            Method progress = null;
            Method interrupt = null;
            Method retarget = null;
            Method shift = null;
            Method opacity = null;
            Method legacyReversal = null;
            List<Method> leashUpdates3 = new ArrayList<>();
            List<Method> leashUpdates2 = new ArrayList<>();
            List<Method> dataReversals = new ArrayList<>();
            List<ReversalMatch> revMatches = new ArrayList<>();
            List<Method> objectStarts = new ArrayList<>();
            List<Method> typedStarts = new ArrayList<>();

            Method[] methods = cls.getDeclaredMethods();
            Arrays.sort(methods, (a, b) -> r8Compare(a.getName(), b.getName()));

            for (Method m : methods) {
                if (!Modifier.isStatic(m.getModifiers())) continue;
                Class<?> ret = m.getReturnType();
                Class<?>[] p = m.getParameterTypes();

                if (ret == void.class && p.length == 2 && p[0] == int.class && p[1] == int.class) {
                    cancel2 = accessible(m);
                } else if (ret == void.class && p.length == 1 && p[0] == int.class) {
                    cancel1Candidates.add(accessible(m));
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
                    leashUpdates3.add(accessible(m));
                } else if (ret == void.class && p.length == 2
                        && p[0] == int.class && p[1] == ArrayList.class) {
                    leashUpdates2.add(accessible(m));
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
                        Field iconStart = findReversalIconStart(p[2], isV);
                        revMatches.add(new ReversalMatch(p[2], rf, iconStart, isV));
                    }
                } else if (ret == int.class && p.length == 1) {
                    if (p[0] == Object.class) {
                        objectStarts.add(accessible(m));
                    } else if (p[0] == launcherAppClass || p[0] == windowClass) {
                        typedStarts.add(accessible(m));
                    }
                }
            }

            Method cancel = (cancel2 != null) ? cancel2
                    : (!cancel1Candidates.isEmpty() ? cancel1Candidates.get(0) : null);
            List<Method> leashUpdates = !leashUpdates3.isEmpty() ? leashUpdates3 : leashUpdates2;
            boolean hasReversal = !dataReversals.isEmpty() || legacyReversal != null;
            boolean hasStarts = !objectStarts.isEmpty() || !typedStarts.isEmpty();

            if (cancel != null && progress != null && interrupt != null
                    && retarget != null && shift != null && opacity != null
                    && !leashUpdates.isEmpty() && hasReversal && hasStarts) {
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

                if (!typedStarts.isEmpty() && objectStarts.isEmpty()) {
                    bm.starts = typedStarts;
                } else {
                    // R8 orders static int(Object) methods alphabetically by original name:
                    // startFloatingWindowApp < startIslandApp < startLauncherApp (< startLauncherAppV)
                    int wantedStarts = hasVVariant ? 2 : 1;
                    if (objectStarts.size() > wantedStarts) {
                        bm.starts = new ArrayList<>(
                                objectStarts.subList(objectStarts.size() - wantedStarts, objectStarts.size()));
                    } else {
                        bm.starts = objectStarts;
                    }
                }
                return bm;
            }
        }
        return null;
    }

    private static Field findReversalIconStart(Class<?> reversalClass, boolean isV) {
        Field direct = optionalField(reversalClass, isV ? "p" : "m", float.class);
        if (direct != null) return direct;
        // Reversal float layout: [..., closeAppAlphaStart, openAppAlphaStart]
        // On CN (n.l): [g, m, n] -> n-2 = m. On Global (gdt.gdk): [gdg, gdm, gdn] -> n-2 = gdm.
        List<Field> floats = instanceFieldsOfType(reversalClass, float.class);
        if (floats.size() >= 2) {
            return floats.get(floats.size() - 2);
        }
        return floats.isEmpty() ? null : floats.get(0);
    }

    private Method findCallback(List<Class<?>> pkgClasses) throws NoSuchMethodException {
        for (Class<?> cls : pkgClasses) {
            if (Binder.class.isAssignableFrom(cls)) {
                try {
                    Method m = cls.getDeclaredMethod("onTransact", int.class, Parcel.class, Parcel.class, int.class);
                    m.setAccessible(true);
                    return m;
                } catch (NoSuchMethodException ignored) {
                }
            }
        }
        throw new NoSuchMethodException("Could not find Binder callback class with onTransact");
    }

    private Class<?> findPlaceholderClass(Class<?> transitionClass, String sfPkg, List<Class<?>> pkgClasses) {
        // Primary: inspect Transition's 4-arg constructor parameter (apptransition.c / gdc)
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
        // Fallback: scan sfPkg for class holding SurfaceControl, Rect, and Paint
        for (Class<?> cls : pkgClasses) {
            if (isPlaceholderClass(cls)) {
                return cls;
            }
        }
        throw new IllegalStateException("Could not find placeholder AppWindow class in " + sfPkg);
    }

    private boolean isPlaceholderClass(Class<?> cls) {
        if (instanceFieldsOfType(cls, SurfaceControl.class).isEmpty()) {
            return false;
        }
        if (optionalField(cls, "f", Rect.class) == null
                && findFieldOfType(cls, Rect.class) == null) {
            return false;
        }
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

    private LauncherContract.IconAccess resolveKnownCnIcons() {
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

    private LauncherContract.IconAccess resolveKnownGlobalIcons() {
        try {
            Class<?> controller = type("gdh.gdj");
            Class<?> item = type("gdh.gda");
            Class<?> info = type("gdh.gdk");
            Class<?> floating = type("gdg.gdc");
            return new LauncherContract.IconAccess(
                    staticMethod(controller, "gdx", controller),
                    instanceGetter(controller, "gdw", item),
                    instanceGetter(item, "gdg", info),
                    field(info, "gdb", Bitmap.class),
                    field(info, "gdl", Rect.class),
                    instanceGetter(controller, "gdv", floating),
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

            // 2. Find IconItem and IconInfo from LauncherAppTransition's 4th constructor param (n.h / gdt.gdg)
            Class<?> itemClass = null;
            Class<?> infoClass = null;
            Method itemToInfo = null;
            Field bitmapField = null;
            Field contentField = null;

            for (Constructor<?> ctor : launcherAppClass.getDeclaredConstructors()) {
                Class<?>[] params = ctor.getParameterTypes();
                if (params.length != 4) continue;
                Class<?> holder = params[3];
                Method[] holderMethods = holder.getDeclaredMethods();
                Arrays.sort(holderMethods, (a, b) -> r8Compare(a.getName(), b.getName()));
                for (Method m : holderMethods) {
                    if (Modifier.isStatic(m.getModifiers()) || m.getParameterCount() != 0) continue;
                    Class<?> candidateItem = m.getReturnType();
                    if (candidateItem.isPrimitive() || sfPkg.equals(packageName(candidateItem))) continue;
                    if (candidateItem.getName().startsWith("java.") || candidateItem.getName().startsWith("android.")) continue;

                    Method[] itemMethods = candidateItem.getMethods();
                    Arrays.sort(itemMethods, (a, b) -> r8Compare(a.getName(), b.getName()));
                    for (Method im : itemMethods) {
                        if (Modifier.isStatic(im.getModifiers()) || im.getParameterCount() != 0) continue;
                        Class<?> candidateInfo = im.getReturnType();
                        Field bf = optionalField(candidateInfo, "b", Bitmap.class);
                        if (bf == null) bf = findFieldOfType(candidateInfo, Bitmap.class);
                        Field cf = optionalField(candidateInfo, "l", Rect.class);
                        if (cf == null) cf = findFieldOfType(candidateInfo, Rect.class);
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
            for (Class<?> cls : scanPackage(itemPkg, itemClass.getSimpleName())) {
                Method singleton = null;
                List<Method> itemGetters = new ArrayList<>();
                Method getFloating = null;
                Method[] clsMethods = cls.getMethods();
                Arrays.sort(clsMethods, (a, b) -> r8Compare(a.getName(), b.getName()));
                for (Method m : clsMethods) {
                    if (m.getParameterCount() != 0) continue;
                    if (Modifier.isStatic(m.getModifiers()) && m.getReturnType() == cls) {
                        singleton = m;
                    } else if (!Modifier.isStatic(m.getModifiers())) {
                        if (m.getReturnType() == itemClass) {
                            itemGetters.add(m);
                        } else if (m.getReturnType() == floatingIface) {
                            getFloating = m;
                        }
                    }
                }
                if (singleton != null && !itemGetters.isEmpty() && getFloating != null) {
                    // getCurrentIcon (w / gdw) sorts after createIconHelperForFastAnim (n / gdn)
                    Method getItem = itemGetters.get(itemGetters.size() - 1);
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
            Class<?> dataCls = f.getType();
            if (optionalField(dataCls, "f", RectF.class) == null
                    && findFieldOfType(dataCls, RectF.class) == null) {
                continue;
            }
            Field flag = optionalField(dataCls, "a", boolean.class);
            if (flag == null) {
                List<Field> bools = instanceFieldsOfType(dataCls, boolean.class);
                if (!bools.isEmpty()) flag = bools.get(0); // isShow (a on CN, gda on Global)
            }
            if (flag != null) {
                f.setAccessible(true);
                out.add(new Pair<>(f, flag));
                return;
            }
        }
    }

    private List<Class<?>> scanPackage(String pkg, String anchorSimpleName) {
        Set<Class<?>> found = new LinkedHashSet<>();
        for (String plain : new String[]{"AnimationServer", "TransitionCallback", "AppWindow", "Rects", "Value", "Reversal"}) {
            tryLoad(found, pkg + "." + plain);
        }
        // If this build uses a custom ProGuard/R8 prefix (e.g. "gd" from "gdi"/"gda"), scan it first
        String prefix = extractObfuscationPrefix(anchorSimpleName);
        if (prefix != null) {
            scanPrefixed(found, pkg, prefix);
        } else if (pkg.length() == 3 && pkg.startsWith("gd")) {
            scanPrefixed(found, pkg, "gd");
        }
        // Standard single-letter & two-char R8 names (CN builds)
        for (char c = 'a'; c <= 'z'; c++) {
            tryLoad(found, pkg + "." + c);
        }
        for (char c = 'a'; c <= 'z'; c++) {
            for (char d = '0'; d <= '9'; d++) {
                tryLoad(found, pkg + "." + c + d);
            }
        }
        for (char c = 'a'; c <= 'z'; c++) {
            for (char d = 'a'; d <= 'z'; d++) {
                tryLoad(found, pkg + "." + c + d);
            }
        }
        // Also probe vivo's Global "gd" prefix even if anchor had a single-letter name
        if (!"gd".equals(prefix)) {
            scanPrefixed(found, pkg, "gd");
        }
        return new ArrayList<>(found);
    }

    private void scanPrefixed(Set<Class<?>> found, String pkg, String prefix) {
        for (char c = 'a'; c <= 'z'; c++) {
            tryLoad(found, pkg + "." + prefix + c);
        }
        for (char c = 'a'; c <= 'z'; c++) {
            for (char d = '0'; d <= '9'; d++) {
                tryLoad(found, pkg + "." + prefix + c + d);
            }
        }
    }

    private static String extractObfuscationPrefix(String simpleName) {
        if (simpleName == null || simpleName.length() < 3) return null;
        // Matches e.g. "gdi", "gda", "gdm" (all lowercase, 3 chars -> 2-char prefix "gd")
        for (int i = 0; i < simpleName.length(); i++) {
            char c = simpleName.charAt(i);
            if (c < 'a' || c > 'z') return null;
        }
        return simpleName.substring(0, simpleName.length() - 1);
    }

    private void tryLoad(Set<Class<?>> out, String name) {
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

    private static List<Field> instanceFieldsOfType(Class<?> owner, Class<?> type) {
        List<Field> out = new ArrayList<>();
        for (Field f : owner.getDeclaredFields()) {
            if (!Modifier.isStatic(f.getModifiers()) && f.getType() == type) {
                f.setAccessible(true);
                out.add(f);
            }
        }
        Collections.sort(out, (a, b) -> r8Compare(a.getName(), b.getName()));
        return out;
    }

    /**
     * Sorts obfuscated R8/ProGuard names in vivo's exact declaration order for both
     * Global (`gda..gdz` -> `a..z` -> `A..Z`) and China (`a..z` -> `A..Z`) builds.
     */
    static int r8Compare(String a, String b) {
        int ra = r8Rank(a);
        int rb = r8Rank(b);
        return ra != rb ? Integer.compare(ra, rb) : a.compareTo(b);
    }

    private static int r8Rank(String name) {
        if (name.length() == 3 && name.startsWith("gd")) {
            char c = name.charAt(2);
            if (c >= 'a' && c <= 'z') return 0;
        }
        if (name.length() == 1) {
            char c = name.charAt(0);
            if (c >= 'a' && c <= 'z') return 1;
            if (c >= 'A' && c <= 'Z') return 2;
        }
        return 3;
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
