package io.github.genie.originos;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.List;

/**
 * Verifies Os6Contract against the real Global OriginOS 6 com.android.launcher3 (16.0.0.830)
 * classes on BOTH the verified Global fast path (gdt.gdm / gdh.gdj) AND pure structural
 * auto-discovery (with custom gd* ProGuard/R8 dictionary).
 */
public final class VerifyGlobalOs6ContractTest {

    public static void main(String[] args) throws Exception {
        ClassLoader cl = VerifyGlobalOs6ContractTest.class.getClassLoader();

        // 1. Test full Os6Contract.resolve() -> falls past CN fast path into Global fast path
        LauncherContract fast = new LauncherContract();
        fast.loader = cl;
        boolean resolved = Os6Contract.resolve(fast, cl);
        check(resolved, "resolve() must return true on Global OriginOS 6 launcher");
        check(!Os5Contract.isActive(fast), "Os5Contract must NOT be active on Global OriginOS 6");
        verifyFields("GLOBAL-FAST", fast);

        // 2. Test pure dynamic structural discovery (simulating unknown/future Global OS 6 build)
        LauncherContract dyn = new LauncherContract();
        dyn.loader = cl;
        Os6Contract.resolveDynamicOnly(dyn, cl);
        verifyFields("GLOBAL-DYNAMIC", dyn);

        // 3. Assert dynamic discovery produced 100% identical bindings to Global fast path!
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

        // Verify Springs fields identically bound
        check(fast.springs.owner == dyn.springs.owner, "springs.owner mismatch");
        check(fast.springs.rects == dyn.springs.rects, "springs.rects mismatch");
        check(fast.springs.rect.equals(dyn.springs.rect), "springs.rect mismatch");
        check(fast.springs.alpha.equals(dyn.springs.alpha), "springs.alpha mismatch");
        check(fast.springs.radius.equals(dyn.springs.radius), "springs.radius mismatch");
        check(fast.springs.from.equals(dyn.springs.from), "springs.from mismatch");
        check(fast.springs.to.equals(dyn.springs.to), "springs.to mismatch");
        check(fast.springs.iconStart.equals(dyn.springs.iconStart), "springs.iconStart mismatch");
        check(fast.springs.springs.equals(dyn.springs.springs), "springs.springs mismatch");

        check(fast.valueStart.equals(dyn.valueStart), "valueStart mismatch");
        check(fast.valueEnd.equals(dyn.valueEnd), "valueEnd mismatch");
        check(fast.valueDamping.equals(dyn.valueDamping), "valueDamping mismatch");
        check(fast.valueStiffness.equals(dyn.valueStiffness), "valueStiffness mismatch");
        check(fast.valueVelocity.equals(dyn.valueVelocity), "valueVelocity mismatch");
        check(fast.launcherWindow.equals(dyn.launcherWindow), "launcherWindow mismatch");
        check(fast.placeholder == dyn.placeholder, "placeholder mismatch");
        check(fast.placeholderLeash.equals(dyn.placeholderLeash), "placeholderLeash mismatch");
        check(fast.placeholderBounds.equals(dyn.placeholderBounds), "placeholderBounds mismatch");

        // Verify IconAccess fields identically bound
        check(fast.icons != null && dyn.icons != null, "icons must be non-null in both paths");
        check(fast.icons.controller.equals(dyn.icons.controller), "icons.controller mismatch");
        check(fast.icons.item.equals(dyn.icons.item), "icons.item mismatch: " + fast.icons.item + " vs " + dyn.icons.item);
        check(fast.icons.info.equals(dyn.icons.info), "icons.info mismatch");
        check(fast.icons.bitmap.equals(dyn.icons.bitmap), "icons.bitmap mismatch");
        check(fast.icons.content.equals(dyn.icons.content), "icons.content mismatch");
        check(fast.icons.floating.equals(dyn.icons.floating), "icons.floating mismatch");
        check(fast.icons.view.equals(dyn.icons.view), "icons.view mismatch");

        check(fast.iconFlags.equals(dyn.iconFlags), "iconFlags mismatch: " + fast.iconFlags + " vs " + dyn.iconFlags);
        check(fast.reversalRects.size() == 1 && dyn.reversalRects.size() == 1, "reversalRects size must be 1");
        check(fast.reversalRects.get(0).getFirst() == dyn.reversalRects.get(0).getFirst(), "reversalRects class mismatch");
        check(fast.reversalRects.get(0).getSecond().equals(dyn.reversalRects.get(0).getSecond()), "reversalRects field mismatch");
        check(fast.reversalIconStart.equals(dyn.reversalIconStart), "reversalIconStart mismatch");

        System.out.println("ALL CHECKS PASSED: Global OriginOS 6 Fast Path and Dynamic Discovery matched 100% on real com.android.launcher3 16.0.0.830!");
    }

    private static void verifyFields(String label, LauncherContract c) {
        check(c.bridge != null && c.bridge.getName().equals("gdt.gdm"), label + ": expected bridge gdt.gdm, got " + c.bridge);
        check(c.starts != null && c.starts.size() == 1 && c.starts.get(0).getName().equals("gdl"),
                label + ": expected starts=[gdl], got " + c.starts);
        check(c.cancel != null && c.cancel.getName().equals("gda"), label + ": cancel");
        check(c.progress != null && c.progress.getName().equals("gdc"), label + ": progress");
        check(c.interrupt != null && c.interrupt.getName().equals("gdm"), label + ": interrupt");
        check(c.leashUpdates != null && c.leashUpdates.size() == 2
                && c.leashUpdates.get(0).getName().equals("gdd")
                && c.leashUpdates.get(1).getName().equals("gdp"), label + ": leashUpdates=" + c.leashUpdates);
        check(c.reversals != null && c.reversals.size() == 2
                && c.reversals.get(0).getName().equals("gde")
                && c.reversals.get(1).getName().equals("gdf"), label + ": reversals=" + c.reversals);
        check(c.retarget != null && c.retarget.getName().equals("gdo"), label + ": retarget");
        check(c.shift != null && c.shift.getName().equals("gdg"), label + ": shift");
        check(c.opacity != null && c.opacity.getName().equals("gdn"), label + ": opacity");
        check(c.callback != null && c.callback.getDeclaringClass().getName().equals("gdt.gdj"), label + ": callback");
        check(c.transition != null && c.transition.getName().equals("apptransition.sfanim.Transition"), label + ": transition");
        check(c.scene != null && c.scene.getName().equals("gda"), label + ": scene=" + c.scene);
        check(c.open != null && c.open.getName().equals("gdd"), label + ": open=" + c.open);
        check(c.binder != null && c.binder.getName().equals("gde"), label + ": binder=" + c.binder);
        check(c.targets != null && c.targets.getName().equals("gdg"), label + ": targets=" + c.targets);
        check(c.placeholders != null && c.placeholders.getName().equals("gdh"), label + ": placeholders=" + c.placeholders);

        check(c.springs != null && c.vSprings == c.springs, label + ": springs");
        check(c.springs.rect.getName().equals("b"), label + ": springs.rect=" + c.springs.rect);
        check(c.springs.alpha.getName().equals("c"), label + ": springs.alpha=" + c.springs.alpha);
        check(c.springs.radius.getName().equals("d"), label + ": springs.radius=" + c.springs.radius);
        check(c.springs.from.getName().equals("gda"), label + ": springs.from=" + c.springs.from);
        check(c.springs.to.getName().equals("gdb"), label + ": springs.to=" + c.springs.to);
        check(c.springs.iconStart.getName().equals("gdl"), label + ": springs.iconStart=" + c.springs.iconStart);
        check(c.springs.springs.size() == 4
                && c.springs.springs.get(0).getName().equals("gdc")
                && c.springs.springs.get(3).getName().equals("gdf"), label + ": springs.springs");

        check(c.valueStart != null && c.valueStart.getName().equals("gdb"), label + ": valueStart");
        check(c.valueEnd != null && c.valueEnd.getName().equals("gdc"), label + ": valueEnd");
        check(c.valueDamping != null && c.valueDamping.getName().equals("gde"), label + ": valueDamping");
        check(c.valueStiffness != null && c.valueStiffness.getName().equals("gdf"), label + ": valueStiffness");
        check(c.valueVelocity != null && c.valueVelocity.getName().equals("gdh"), label + ": valueVelocity");
        check(c.valueModel == null && c.valueDuration == null && c.valueBounce == null
                && c.valueLateDuration == null && c.valueEasing == null, label + ": OS6 optional fields should be null");
        check(c.launcherWindow != null && c.launcherWindow.getName().equals("f"), label + ": launcherWindow");
        check(c.placeholder != null && c.placeholder.getName().equals("gdt.gda"), label + ": placeholder");
        check(c.placeholderLeash != null && c.placeholderLeash.getName().equals("gda"), label + ": placeholderLeash");
        check(c.placeholderBounds != null && c.placeholderBounds.getName().equals("gdf"), label + ": placeholderBounds");
        check(c.icons != null
                && c.icons.controller.getDeclaringClass().getName().equals("gdh.gdj")
                && c.icons.controller.getName().equals("gdx")
                && c.icons.item.getName().equals("gdw")
                && c.icons.info.getName().equals("gdg")
                && c.icons.bitmap.getName().equals("gdb")
                && c.icons.content.getName().equals("gdl")
                && c.icons.floating.getName().equals("gdv"), label + ": icons");
        check(c.iconFlags != null && c.iconFlags.size() == 1
                && c.iconFlags.get(0).getFirst().getName().equals("n")
                && c.iconFlags.get(0).getSecond().getName().equals("gda"), label + ": iconFlags");
        check(c.reversalRects != null && c.reversalRects.size() == 1
                && c.reversalRects.get(0).getSecond().getName().equals("gdp"), label + ": reversalRects");
        check(c.reversalIconStart != null && c.reversalIconStart.size() == 1
                && c.reversalIconStart.get(0).getName().equals("gdm"), label + ": reversalIconStart");
        check(c.pacedFields != null, label + ": pacedFields");

        System.out.println("[" + label + "] Verified all 51/51 symbols: bridge=" + c.bridge.getName()
                + ", starts=" + names(c.starts)
                + ", leashUpdates=" + names(c.leashUpdates)
                + ", reversals=" + names(c.reversals)
                + ", callback=" + c.callback.getDeclaringClass().getName() + "." + c.callback.getName()
                + ", placeholder=" + c.placeholder.getName()
                + ", icons=" + c.icons.controller.getDeclaringClass().getName() + "." + c.icons.item.getName()
                + ", iconFlag=" + c.iconFlags.get(0).getFirst().getName() + "." + c.iconFlags.get(0).getSecond().getName());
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
