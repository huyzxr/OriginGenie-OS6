package io.github.genie.originos;

import android.graphics.RectF;
import java.lang.reflect.Field;
import java.util.Arrays;
import kotlin.Unit;
import kotlin.jvm.functions.Function0;

/**
 * Verifies Os5Contract (both fast path and dynamic structural discovery) and its runtime
 * adapters directly against a real OriginOS 5 BBKLauncher2 JAR (e.g. 15.0.1.690).
 */
public class VerifyOs5ContractTest {

    public static void main(String[] args) throws Exception {
        ClassLoader cl = VerifyOs5ContractTest.class.getClassLoader();

        // 1. Test full entry point Os6Contract.resolve() -> falls through to Os5Contract fast path
        LauncherContract fast = new LauncherContract();
        fast.loader = cl;
        boolean matched = Os6Contract.resolve(fast, cl);
        if (!matched) throw new AssertionError("Os6Contract.resolve() returned false on OriginOS 5");
        if (!Os5Contract.isActive(fast)) throw new AssertionError("Os5Contract not active after resolve()");
        verifyContract("OS5-FAST", fast);

        // 2. Test dynamic discovery directly (simulates R8 renaming obfuscated classes on other OS 5 builds)
        LauncherContract dyn = new LauncherContract();
        dyn.loader = cl;
        Os5Contract.resolveDynamicOnly(dyn, cl);
        if (!Os5Contract.isActive(dyn)) throw new AssertionError("Os5Contract not active after resolveDynamicOnly()");
        verifyContract("OS5-DYNAMIC", dyn);

        // 3. Fast path and Dynamic discovery must resolve the exact same bridge, methods, and fields!
        assertEq("bridge", fast.bridge, dyn.bridge);
        assertEq("starts", fast.starts, dyn.starts);
        assertEq("cancel", fast.cancel, dyn.cancel);
        assertEq("progress", fast.progress, dyn.progress);
        assertEq("interrupt", fast.interrupt, dyn.interrupt);
        assertEq("leashUpdates", fast.leashUpdates, dyn.leashUpdates);
        assertEq("reversals", fast.reversals, dyn.reversals);
        assertEq("retarget", fast.retarget, dyn.retarget);
        assertEq("shift", fast.shift, dyn.shift);
        assertEq("opacity", fast.opacity, dyn.opacity);
        assertEq("callback", fast.callback, dyn.callback);
        assertEq("open", fast.open, dyn.open);
        assertEq("binder", fast.binder, dyn.binder);
        assertEq("targets", fast.targets, dyn.targets);

        // 4. Exercise runtime adapters on a real LauncherAppTransition instance allocated via Unsafe
        Class<?> unsafeCls = Class.forName("sun.misc.Unsafe");
        Field theUnsafe = unsafeCls.getDeclaredField("theUnsafe");
        theUnsafe.setAccessible(true);
        Object unsafe = theUnsafe.get(null);
        Object lat = unsafeCls.getMethod("allocateInstance", Class.class)
                .invoke(unsafe, Class.forName("com.bbk.launcher2.quickstepAppTransition.remote.LauncherAppTransition", false, cl));

        fast.open.setBoolean(lat, true);
        setField(lat, "j", true);  // mIsShowIcon
        setField(lat, "r", true);  // mIsCanShowNotification
        setField(lat, "A", 42.0f); // mStartCornerRadius
        setField(lat, "B", 96.0f); // mTargetCornerRadius
        setField(lat, "C", 0.9f);  // mStartAlpha
        setField(lat, "G", 0.35f); // closeappAlphaStartRatio
        float[] sp = new float[24];
        Arrays.fill(sp, 0, 6, 0.85f);    // damping
        Arrays.fill(sp, 6, 12, 400.0f);  // stiffness (omega = 20)
        Arrays.fill(sp, 12, 18, 0.01f);  // minVisibleChange
        Arrays.fill(sp, 18, 24, 120.0f); // startVelocity
        long[] delays = new long[]{40L, 20L};
        setField(lat, "E", sp);
        setField(lat, "F", delays);

        // 4a. isIconScene
        if (!Os5Contract.isIconScene(fast, lat)) throw new AssertionError("isIconScene should be true");
        setField(lat, "j", false);
        if (Os5Contract.isIconScene(fast, lat)) throw new AssertionError("isIconScene should be false when mIsShowIcon=false");
        setField(lat, "j", true);

        // AtomicIslandTransition must be excluded
        Object island = unsafeCls.getMethod("allocateInstance", Class.class)
                .invoke(unsafe, Class.forName("com.bbk.launcher2.quickstepAppTransition.remote.AtomicIslandTransition", false, cl));
        setField(island, "j", true);
        if (Os5Contract.isIconScene(fast, island)) throw new AssertionError("AtomicIslandTransition must be excluded");

        // 4b. pace() on LauncherAppTransition and restoration
        Function0<Unit> restorePace = Os5Contract.pace(fast, lat, 2.0f);
        if (Math.abs(sp[6] - 1600.0f) > 0.01f) throw new AssertionError("stiffness not scaled by speed^2: " + sp[6]);
        if (Math.abs(sp[18] - 240.0f) > 0.01f) throw new AssertionError("velocity not scaled by speed: " + sp[18]);
        if (delays[0] != 20L || delays[1] != 10L) throw new AssertionError("delays not divided by speed: " + Arrays.toString(delays));
        restorePace.invoke();
        if (Math.abs(sp[6] - 400.0f) > 0.01f || Math.abs(sp[18] - 120.0f) > 0.01f || delays[0] != 40L) {
            throw new AssertionError("pace restore failed");
        }

        // 4c. pace() & reversalLeg() on raw float[24] (reversal hook arg)
        Function0<Unit> restoreRev = Os5Contract.pace(fast, sp, 0.5f);
        if (Math.abs(sp[8] - 100.0f) > 0.01f) throw new AssertionError("reversal stiffness scaling failed: " + sp[8]);
        restoreRev.invoke();
        if (Math.abs(sp[8] - 400.0f) > 0.01f) throw new AssertionError("reversal restore failed");

        LegSpec leg = Os5Contract.reversalLeg(fast, sp);
        if (leg == null || Math.abs(leg.getX().getOmega() - 20.0) > 0.01 || Math.abs(leg.getX().getDamping() - 0.85) > 0.01) {
            throw new AssertionError("reversalLeg conversion failed");
        }

        // 4d. holdIcon() toggles mIsShowIcon & mIsCanShowNotification and restores
        Function0<Unit> restoreHold = Os5Contract.holdIcon(fast, lat);
        if ((Boolean) getField(lat, "j")) throw new AssertionError("holdIcon did not clear mIsShowIcon");
        if ((Boolean) getField(lat, "r")) throw new AssertionError("holdIcon did not clear mIsCanShowNotification");
        restoreHold.invoke();
        if (!(Boolean) getField(lat, "j") || !(Boolean) getField(lat, "r")) {
            throw new AssertionError("holdIcon restore failed");
        }

        // 4e. delayIcon() raises closeappAlphaStartRatio on close and restores
        fast.open.setBoolean(lat, false);
        Function0<Unit> restoreDelay = Os5Contract.delayIcon(fast, lat);
        if (Math.abs((Float) getField(lat, "G") - 0.8f) > 0.001f) {
            throw new AssertionError("delayIcon did not raise G to 0.8f");
        }
        restoreDelay.invoke();
        if (Math.abs((Float) getField(lat, "G") - 0.35f) > 0.001f) {
            throw new AssertionError("delayIcon did not restore G");
        }

        // 4f. Verify Global/OS 5 target metadata fields (mode, isSplitFakeTask, sourceContainerBounds) resolved
        Class<?> targetCls = Class.forName("com.android.systemui.shared.system.RemoteAnimationTargetCompat", false, cl);
        if (targetCls.getDeclaredField("mode").getType() != int.class
                || targetCls.getDeclaredField("isSplitFakeTask").getType() != boolean.class
                || targetCls.getDeclaredField("sourceContainerBounds").getType() != android.graphics.Rect.class) {
            throw new AssertionError("RemoteAnimationTargetCompat Global metadata mismatch");
        }

        System.out.println("ALL CHECKS PASSED: Global FuntouchOS 15 / OriginOS 5 Fast Path, Dynamic Discovery, and Runtime Adapters verified 100% on real BBKLauncher2 15.0.1.690!");
    }

    private static void verifyContract(String label, LauncherContract c) {
        if (c.bridge == null || c.starts == null || c.starts.isEmpty()
                || c.cancel == null || c.progress == null || c.interrupt == null
                || c.leashUpdates == null || c.leashUpdates.isEmpty()
                || c.reversals == null || c.reversals.isEmpty()
                || c.retarget == null || c.shift == null || c.opacity == null
                || c.callback == null || c.transition == null
                || c.open == null || c.binder == null || c.targets == null
                || c.target == null || c.wrapper == null
                || c.targetLeash == null || c.targetActivity == null
                || c.targetApp == null || c.targetBounds == null
                || c.wrapped == null || c.wrap == null
                || c.placeholder != Void.class) {
            throw new AssertionError("[" + label + "] Missing required LauncherContract field!");
        }
        System.out.println("[" + label + "] Verified all fields: bridge=" + c.bridge.getName()
                + ", start=" + c.starts.get(0).getName()
                + ", cancel=" + c.cancel.getName()
                + ", progress=" + c.progress.getName()
                + ", interrupt=" + c.interrupt.getName()
                + ", leashUpdate=" + c.leashUpdates.get(0).getName()
                + ", reversal=" + c.reversals.get(0).getName()
                + ", retarget=" + c.retarget.getName()
                + ", shift=" + c.shift.getName()
                + ", opacity=" + c.opacity.getName()
                + ", callback=" + c.callback.getDeclaringClass().getName() + "." + c.callback.getName());
    }

    private static void assertEq(String name, Object a, Object b) {
        if (a == null ? b != null : !a.equals(b)) {
            throw new AssertionError("Mismatch on " + name + ": fast=" + a + ", dyn=" + b);
        }
    }

    private static void setField(Object target, String name, Object val) throws Exception {
        Field f = target.getClass().getField(name);
        f.setAccessible(true);
        f.set(target, val);
    }

    private static Object getField(Object target, String name) throws Exception {
        Field f = target.getClass().getField(name);
        f.setAccessible(true);
        return f.get(target);
    }
}
