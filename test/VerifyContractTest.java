package io.github.genie.originos;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.List;

/**
 * Verifies Os6Contract against the real OriginOS 6 com.bbk.launcher2 (16.0.0.811) classes
 * on both the fast path and the pure structural auto-discovery path.
 */
public final class VerifyContractTest {

    public static void main(String[] args) throws Exception {
        ClassLoader cl = VerifyContractTest.class.getClassLoader();

        // 1. Test fast path
        LauncherContract fast = new LauncherContract();
        fast.loader = cl;
        boolean resolved = Os6Contract.resolve(fast, cl);
        check(resolved, "resolve() must return true on OriginOS 6 launcher");
        verifyFields("FAST", fast);

        // 2. Test pure dynamic discovery path (simulating unknown/updated OriginOS 6 build)
        LauncherContract dyn = new LauncherContract();
        dyn.loader = cl;
        Os6Contract.resolveDynamicOnly(dyn, cl);
        verifyFields("DYNAMIC", dyn);

        // 3. Assert dynamic discovery produced 100% identical bindings to fast path
        check(fast.bridge == dyn.bridge, "bridge mismatch: " + fast.bridge + " vs " + dyn.bridge);
        check(fast.starts.equals(dyn.starts), "starts mismatch: " + fast.starts + " vs " + dyn.starts);
        check(fast.cancel.equals(dyn.cancel), "cancel mismatch");
        check(fast.progress.equals(dyn.progress), "progress mismatch");
        check(fast.interrupt.equals(dyn.interrupt), "interrupt mismatch");
        check(fast.leashUpdates.equals(dyn.leashUpdates), "leashUpdates mismatch");
        check(fast.reversals.equals(dyn.reversals), "reversals mismatch");
        check(fast.retarget.equals(dyn.retarget), "retarget mismatch");
        check(fast.shift.equals(dyn.shift), "shift mismatch");
        check(fast.opacity.equals(dyn.opacity), "opacity mismatch");
        check(fast.callback.equals(dyn.callback), "callback mismatch");
        check(fast.transition == dyn.transition, "transition mismatch");
        check(fast.scene.equals(dyn.scene), "scene mismatch");
        check(fast.open.equals(dyn.open), "open mismatch");
        check(fast.binder.equals(dyn.binder), "binder mismatch");
        check(fast.targets.equals(dyn.targets), "targets mismatch");
        check(fast.placeholders.equals(dyn.placeholders), "placeholders mismatch");
        check(fast.valueStart.equals(dyn.valueStart), "valueStart mismatch");
        check(fast.valueEnd.equals(dyn.valueEnd), "valueEnd mismatch");
        check(fast.valueDamping.equals(dyn.valueDamping), "valueDamping mismatch");
        check(fast.valueStiffness.equals(dyn.valueStiffness), "valueStiffness mismatch");
        check(fast.valueVelocity.equals(dyn.valueVelocity), "valueVelocity mismatch");
        check(fast.launcherWindow.equals(dyn.launcherWindow), "launcherWindow mismatch");
        check(fast.placeholder == dyn.placeholder, "placeholder mismatch");
        check(fast.placeholderLeash.equals(dyn.placeholderLeash), "placeholderLeash mismatch");
        check(fast.placeholderBounds.equals(dyn.placeholderBounds), "placeholderBounds mismatch");
        check(fast.icons != null && dyn.icons != null, "icons must be non-null in both paths");
        check(fast.iconFlags.size() == 1 && dyn.iconFlags.size() == 1, "iconFlags size must be 1");
        check(fast.reversalRects.size() == 1 && dyn.reversalRects.size() == 1, "reversalRects size must be 1");
        check(fast.reversalIconStart.equals(dyn.reversalIconStart), "reversalIconStart mismatch");

        System.out.println("ALL CHECKS PASSED: Fast path and Dynamic discovery matched 100% on real OriginOS 6 BBKLauncher2!");
    }

    private static void verifyFields(String label, LauncherContract c) {
        check(c.bridge != null && c.bridge.getName().equals("n.n"), label + ": expected bridge n.n, got " + c.bridge);
        check(c.starts != null && c.starts.size() == 1 && c.starts.get(0).getName().equals("l"),
                label + ": expected starts=[l], got " + c.starts);
        check(c.cancel != null && c.cancel.getName().equals("a"), label + ": cancel");
        check(c.progress != null && c.progress.getName().equals("c"), label + ": progress");
        check(c.interrupt != null && c.interrupt.getName().equals("m"), label + ": interrupt");
        check(c.leashUpdates != null && c.leashUpdates.size() == 2, label + ": leashUpdates=" + c.leashUpdates);
        check(c.reversals != null && c.reversals.size() == 2, label + ": reversals=" + c.reversals);
        check(c.retarget != null && c.retarget.getName().equals("o"), label + ": retarget");
        check(c.shift != null && c.shift.getName().equals("g"), label + ": shift");
        check(c.opacity != null && c.opacity.getName().equals("n"), label + ": opacity");
        check(c.callback != null && c.callback.getDeclaringClass().getName().equals("n.k"), label + ": callback");
        check(c.transition != null && c.transition.getName().equals("apptransition.sfanim.Transition"), label + ": transition");
        check(c.scene != null && c.open != null && c.binder != null && c.targets != null && c.placeholders != null, label + ": transition fields");
        check(c.springs != null && c.vSprings == c.springs, label + ": springs");
        check(c.valueStart != null && c.valueEnd != null && c.valueDamping != null
                && c.valueStiffness != null && c.valueVelocity != null, label + ": value fields");
        check(c.valueModel == null && c.valueDuration == null && c.valueBounce == null
                && c.valueLateDuration == null && c.valueEasing == null, label + ": OS6 optional fields should be null");
        check(c.launcherWindow != null && c.launcherWindow.getName().equals("c"), label + ": launcherWindow");
        check(c.remoteTarget != null && c.target != null && c.wrapper != null, label + ": shared classes");
        check(c.targetLeash != null && c.targetActivity != null && c.targetApp != null
                && c.targetBounds != null && c.wrapped != null && c.wrap != null, label + ": shared fields");
        check(c.placeholder != null && c.placeholder.getName().equals("n.a"), label + ": placeholder");
        check(c.placeholderLeash != null && c.placeholderBounds != null, label + ": placeholder fields");
        check(c.icons != null, label + ": icons");
        check(c.iconFlags != null && c.iconFlags.size() == 1, label + ": iconFlags");
        check(c.reversalRects != null && c.reversalRects.size() == 1, label + ": reversalRects");
        check(c.reversalIconStart != null && c.reversalIconStart.size() == 1
                && c.reversalIconStart.get(0).getName().equals("m"), label + ": reversalIconStart");
        check(c.pacedFields != null, label + ": pacedFields");
        System.out.println("[" + label + "] Verified all fields: bridge=" + c.bridge.getName()
                + ", starts=" + names(c.starts)
                + ", leashUpdates=" + names(c.leashUpdates)
                + ", reversals=" + names(c.reversals)
                + ", callback=" + c.callback.getDeclaringClass().getName() + "." + c.callback.getName()
                + ", placeholder=" + c.placeholder.getName()
                + ", icons=OK, placements=" + (c.placements != null));
    }

    private static String names(List<Method> methods) {
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < methods.size(); i++) {
            if (i > 0) sb.append(", ");
            sb.append(methods.get(i).getName());
        }
        return sb.append("]").toString();
    }

    private static void check(boolean cond, String msg) {
        if (!cond) throw new AssertionError(msg);
    }
}
