package io.github.genie.originos;

/**
 * Tests of the parts the port adds to OriginGenie 1.8 that need no launcher: the OriginOS 5 guards,
 * the choice of the launcher, the version comparison, the in-app updater and the SplashScreen card.
 */
public final class VerifyPortTest {

    public static void main(String[] args) {
        testOs5Guards();
        testGlobalTargetSelection();
        testGlobalRomDetection();
        testAuthorVersion();
        testInAppUpdater();
        testSplashScreenToggle();
        System.out.println("ALL PORT TESTS PASSED");
    }

    private static void testOs5Guards() {
        check(!Os5Contract.isValidRect(null), "null rect invalid");
        check(Os5Contract.isNonSquareIconType("WIDGET_ICON"), "widget rejected");
        check(Os5Contract.isNonSquareIconType("SUGGESTION_WIDGET_ICON"), "suggestion widget rejected");
        check(Os5Contract.isNonSquareIconType("IRREGULAR_ICON"), "irregular rejected");
        check(Os5Contract.isNonSquareIconType("REGULAR_2_1_ICON"), "2x1 rejected");
        check(Os5Contract.isNonSquareIconType("REGULAR_1_2_ICON"), "1x2 rejected");
        check(!Os5Contract.isNonSquareIconType("REGULAR_1_1_ICON"), "1x1 accepted");
        check(!Os5Contract.isNonSquareIconType("REGULAR_2_2_ICON"), "2x2 square accepted");
        check(Os5Contract.isAcceptableIconAspect(192, 192), "square aspect accepted");
        check(Os5Contract.isAcceptableIconAspect(200, 180), "near-square aspect accepted");
        check(!Os5Contract.isAcceptableIconAspect(400, 180), "wide widget aspect rejected");
        check(!Os5Contract.isAcceptableIconAspect(0, 180), "zero width rejected");
        approx(Os5Contract.sanitizeNonNegative(Float.NaN, 12.0f), 12.0, 1e-6, "NaN radius");
        approx(Os5Contract.sanitizeNonNegative(-5.0f, 12.0f), 0.0, 1e-6, "negative radius");
        approx(Os5Contract.sanitizeUnit(Float.POSITIVE_INFINITY, 1.0f), 1.0, 1e-6, "inf alpha");
        approx(Os5Contract.sanitizeUnit(1.5f, 1.0f), 1.0, 1e-6, "alpha clamp hi");
        approx(Os5Contract.sanitizeUnit(-0.2f, 1.0f), 0.0, 1e-6, "alpha clamp lo");
    }

    private static void testGlobalTargetSelection() {
        // Single standard app target
        check(Os5Contract.selectTargetIndex(
                new int[]{1}, new int[]{0}, new boolean[]{true}, true) == 0, "single app");
        // Home + app
        check(Os5Contract.selectTargetIndex(
                new int[]{2, 1}, new int[]{1, 0}, new boolean[]{true, true}, true) == 1, "home+app");
        // Global FuntouchOS 15 unfilteredApps: app + wallpaper(act=0,mode=2) + statusbar(mode=3) + navbar(mode=5)
        check(Os5Contract.selectTargetIndex(
                new int[]{1, 0, 0, 0}, new int[]{1, 2, 3, 5}, new boolean[]{true, true, true, true}, false) == 0,
                "unfilteredApps wallpaper/bars ignored");
        // Standard app + undefined overlay with mode=1 -> standard app wins
        check(Os5Contract.selectTargetIndex(
                new int[]{0, 1}, new int[]{1, 1}, new boolean[]{true, true}, false) == 1,
                "standard beats undefined");
        // Both closing app (mode=1) and opening app (mode=0) -> pick active direction
        check(Os5Contract.selectTargetIndex(
                new int[]{1, 1}, new int[]{1, 0}, new boolean[]{true, true}, true) == 1,
                "opening mode selected");
        check(Os5Contract.selectTargetIndex(
                new int[]{1, 1}, new int[]{1, 0}, new boolean[]{true, true}, false) == 0,
                "closing mode selected");
        // True split-screen: 2 standard apps with same active mode -> reject (-1)
        check(Os5Contract.selectTargetIndex(
                new int[]{1, 1}, new int[]{0, 0}, new boolean[]{true, true}, true) == -1,
                "split screen rejected");
        // App + split fake task -> fake task ignored
        check(Os5Contract.selectTargetIndex(
                new int[]{1, 1}, new int[]{0, 0}, new boolean[]{true, false}, true) == 0,
                "split fake task ignored");
        // Legacy single undefined app when no standard target present
        check(Os5Contract.selectTargetIndex(
                new int[]{2, 0}, new int[]{1, 0}, new boolean[]{true, true}, true) == 1,
                "fallback undefined single app");
    }

    private static void testGlobalRomDetection() {
        check(Os6Contract.parseGlobalProp("yes"), "overseas=yes -> Global");
        check(Os6Contract.parseGlobalProp("YES"), "overseas=YES -> Global");
        check(Os6Contract.parseGlobalProp("true"), "overseas=true -> Global");
        check(Os6Contract.parseGlobalProp("1"), "overseas=1 -> Global");
        check(!Os6Contract.parseGlobalProp("no"), "overseas=no -> CN");
        check(!Os6Contract.parseGlobalProp("NO"), "overseas=NO -> CN");
        check(!Os6Contract.parseGlobalProp("false"), "overseas=false -> CN");
        check(!Os6Contract.parseGlobalProp("0"), "overseas=0 -> CN");
        check(!Os6Contract.parseGlobalProp(""), "empty -> CN");
        check(!Os6Contract.parseGlobalProp(null), "null -> CN");

        // Dual launcher package support (China com.bbk.launcher2 & Global com.android.launcher3)
        check(Os6Contract.isLauncherPackage("com.bbk.launcher2"), "CN launcher accepted");
        check(Os6Contract.isLauncherPackage("com.android.launcher3"), "Global launcher accepted");
        check(!Os6Contract.isLauncherPackage("com.android.systemui"), "non-launcher rejected");
        check(!Os6Contract.isLauncherPackage(null), "null package rejected");

        check(Os6Contract.isSupportedLauncher("com.bbk.launcher2", "com.bbk.launcher2"), "CN main proc");
        check(Os6Contract.isSupportedLauncher("com.android.launcher3", "com.android.launcher3"), "Global main proc");
        check(!Os6Contract.isSupportedLauncher("com.android.launcher3", "com.android.launcher3:virtualsystem"), "Global subproc rejected");
        check(!Os6Contract.isSupportedLauncher("com.bbk.launcher2", "com.bbk.launcher2:globalDrawer"), "CN subproc rejected");

        // Global custom ProGuard dictionary ordering (gda..gdz < a..z < A..Z)
        check(Os6Contract.r8Compare("gdl", "j") < 0, "gdl before j");
        check(Os6Contract.r8Compare("gda", "gdb") < 0, "gda before gdb");
        check(Os6Contract.r8Compare("gdn", "gdw") < 0, "gdn before gdw");
        check(Os6Contract.r8Compare("a", "A") < 0, "a before A");
    }

    private static void testAuthorVersion() {
        check(AuthorGitHub.isNewerVersion("v1.8.3", "1.8.2-os56"), "1.8.3 > 1.8.2-os56");
        check(!AuthorGitHub.isNewerVersion("v1.8.3", "1.8.3-os56"), "1.8.3 == 1.8.3-os56");
        check(!AuthorGitHub.isNewerVersion("v1.8.2", "1.8.3-os56"), "1.8.2 < 1.8.3-os56");
        check(!AuthorGitHub.isNewerVersion("v2.3.4", "3.0.0-thu1"), "2.3.4 < 3.0.0-thu1");
        check(AuthorGitHub.isNewerVersion("v3.0.0", "3.0.0-thu1"), "release replaces its trial build");
        check(AuthorGitHub.isNewerVersion("v3.0.1", "3.0.0-os56"), "3.0.1 > 3.0.0-os56");
        check(!AuthorGitHub.isNewerVersion("v3.0.0", "3.0.0-os56"), "3.0.0 == 3.0.0-os56");
        check(!AuthorGitHub.isNewerVersion("", "3.0.0-thu1"), "no tag, no update");
    }

    private static void testInAppUpdater() {
        check(InAppUpdater.isAllowedDownloadUrl(
                "https://github.com/huyzxr/OriginGenie-OS6/releases/download/v1.8.3/OriginGenie-1.8.3-OS5-6-7.apk"),
                "github release url allowed");
        check(InAppUpdater.isAllowedDownloadUrl(
                "https://objects.githubusercontent.com/github-production-release-asset/123"),
                "githubusercontent CDN allowed");
        check(InAppUpdater.isAllowedDownloadUrl(
                "https://release-assets.githubusercontent.com/github-production-release-asset/456"),
                "release-assets CDN allowed");
        check(!InAppUpdater.isAllowedDownloadUrl("http://github.com/a/b.apk"), "plain http rejected");
        check(!InAppUpdater.isAllowedDownloadUrl("https://evil.example.com/github.com/a.apk"), "spoofed host rejected");
        check(!InAppUpdater.isAllowedDownloadUrl("https://github.com.evil.org/a.apk"), "suffix spoof rejected");
        check(!InAppUpdater.isAllowedDownloadUrl(null), "null url rejected");

        check("OriginGenie-1.8.3.apk".equals(InAppUpdater.sanitizeFilename("OriginGenie-1.8.3.apk")), "clean name");
        check("bad_name.apk".equals(InAppUpdater.sanitizeFilename("../../bad/name.apk").replaceAll("^_+","")), "traversal stripped");
        check(!InAppUpdater.sanitizeFilename("../evil.apk").contains(".."), "no dotdot");
        check("foo.apk".equals(InAppUpdater.sanitizeFilename("foo")), "apk suffix enforced");

        String notes = InAppUpdater.cleanReleaseNotes("## Title\n- **Fast** `AGSL` [link](https://x.y)\n---\nEnglish");
        check(notes.contains("Title") && notes.contains("• Fast AGSL link") && !notes.contains("English"),
                "notes cleaned: " + notes);
        check("2.33 MB".equals(InAppUpdater.formatBytes(2446958L)), "format MB");
        check("512 KB".equals(InAppUpdater.formatBytes(512 * 1024L)), "format KB");
    }

    private static void testSplashScreenToggle() {
        check("splash_screen_use_legacy_v2".equals(SplashScreenToggle.SETTING_KEY), "exact Vivo Dev Options key");
        check(SplashScreenToggle.DEFAULT_VALUE == 1, "default ON matches SplashScreenUseLegacyController");
        check(SplashScreenToggle.isValidSettingValue(0), "0 valid");
        check(SplashScreenToggle.isValidSettingValue(1), "1 valid");
        check(!SplashScreenToggle.isValidSettingValue(-1), "-1 rejected");
        check(!SplashScreenToggle.isValidSettingValue(2), "2 rejected");
        check(SplashScreenToggle.toSettingValue(false) == 0, "OFF -> 0 (Developer Options OFF)");
        check(SplashScreenToggle.toSettingValue(true) == 1, "ON -> 1 (Developer Options ON)");
        check(!SplashScreenToggle.fromSettingValue(0), "0 -> OFF");
        check(SplashScreenToggle.fromSettingValue(1), "1 -> ON");
        check("settings put system splash_screen_use_legacy_v2 0".equals(
                SplashScreenToggle.buildSettingsPutCommand(0)), "off shell cmd exact");
        check("settings put system splash_screen_use_legacy_v2 1".equals(
                SplashScreenToggle.buildSettingsPutCommand(1)), "on shell cmd exact");
    }

    private static void check(boolean cond, String msg) {
        if (!cond) throw new AssertionError(msg);
    }

    private static void approx(double actual, double expected, double eps, String msg) {
        if (Math.abs(actual - expected) > eps) {
            throw new AssertionError(msg + ": expected " + expected + ", got " + actual);
        }
    }
}
