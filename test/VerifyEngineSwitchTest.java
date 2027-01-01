package io.github.genie.originos;

import java.util.ArrayList;
import java.util.Arrays;

/** Which engine animates, when that changes, and that each one only hears about its own animations. */
public final class VerifyEngineSwitchTest {
    private static Object config = new Object();
    private static EngineSwitch engines;

    @SuppressWarnings({"unchecked", "rawtypes"})
    public static void main(String[] args) throws Exception {
        engines = new EngineSwitch(null, (kotlin.jvm.functions.Function0) () -> config(), null, null, 12, null);
        GenieController original = GenieController.last;
        FlowController smooth = FlowController.last;

        check(FlowSession.warmed == 0, "nothing gets ready before the launcher runs");
        check(engines.getHome() == original.getHome(), "one picture of the home screen for both");
        check(FlowSession.warmed == 1, "optimized is the default and gets ready");

        start(1);
        check(calls(smooth, "beforeStart true", "afterStart"), "the optimized engine animates");
        check(calls(original), "the original one is not asked");
        check(!engines.getHome().free(), "no picture of the home screen while it animates");

        want(false);
        start(2);
        check(calls(smooth, "beforeStart true", "afterStart"), "no change while an animation runs");
        engines.shifted(2, 30f, 0f);
        engines.ended(1);
        engines.ended(2);
        check(calls(smooth, "shifted 30.0", "ended", "ended"), "reports reach it");
        check(calls(original), "and mean nothing to the other one");
        check(engines.getHome().free(), "picture allowed again");
        check(engines.getHome().landings == 2, "and taken after a close");

        start(3);
        check(calls(original, "beforeStart true", "afterStart"), "the original engine animates");
        engines.beforeReversal(3, true, null).invoke();
        engines.reversed(3, true, null);
        engines.faded(3, 0.2f);
        engines.interrupted(3, null);
        check(engines.leashesReplaced(3, null) != null, "leash answer of the original");
        check(engines.leashesReplaced(99, null) == null, "nobody knows this one");
        engines.ended(3);
        check(calls(original, "beforeReversal", "restored", "reversed", "faded", "interrupted", "leashes", "ended"),
                "original hears everything once");
        check(calls(smooth), "the optimized engine hears nothing");

        want(true);
        start(4);
        check(engines.leashesReplaced(4, null) != null, "leash answer of the optimized one");
        check(calls(smooth, "beforeStart true", "afterStart", "leashes"), "and back");

        engines.ended(4);
        calls(smooth);
        FlowSession.works = false;
        start(5);
        check(calls(original, "beforeStart true", "afterStart") && calls(smooth), "1.8 steps in where drawing fails");
        engines.ended(5);
        calls(original);
        FlowSession.works = true;

        config = null;
        check(engines.beforeStart(new Object()) == null, "switched off: nothing animates");
        check(engines.beforeStart(null) == null, "nothing to animate");
        System.out.println("ENGINE_SWITCH_TESTS_PASSED");
    }

    private static Config config() {
        return config == null ? null : FakeConfig.make();
    }

    private static void want(boolean smooth) throws Exception {
        java.lang.reflect.Field field = EngineSwitch.class.getDeclaredField("wanted");
        field.setAccessible(true);
        field.setBoolean(null, smooth);
    }

    private static void start(int handle) {
        engines.afterStart(engines.beforeStart(new Object()), handle);
    }

    private static boolean calls(GenieController c, String... expected) {
        return took(c.calls, expected);
    }

    private static boolean calls(FlowController c, String... expected) {
        return took(c.calls, expected);
    }

    private static boolean took(ArrayList<String> calls, String... expected) {
        boolean same = calls.equals(Arrays.asList(expected));
        if (!same) System.out.println("calls: " + calls);
        calls.clear();
        return same;
    }

    private static final class FakeConfig {
        static Config make() {
            try {
                java.lang.reflect.Constructor<Config> c = Config.class.getDeclaredConstructor();
                c.setAccessible(true);
                return c.newInstance();
            } catch (Exception e) {
                throw new AssertionError(e);
            }
        }
    }

    private static void check(boolean condition, String what) {
        if (!condition) throw new AssertionError(what);
    }
}
