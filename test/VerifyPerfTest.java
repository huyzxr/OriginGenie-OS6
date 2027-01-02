package io.github.genie.originos;

/**
 * Exhaustive unit tests for v1.8.2 zero-visual-loss performance & stability helpers
 * (GeniePerf, Os5Contract validation guards, and AuthorGitHub semver comparison).
 */
public final class VerifyPerfTest {

    public static void main(String[] args) {
        testShaderStructure();
        testAnalyticSdfParity();
        testCubicBoundsExact();
        testPerSlotAdpfAndCrop();
        testMethodHandleProgress();
        testShouldRecapture();
        testOpeningHandoffFlatCheck();
        testEngineModeAbToggle();
        testLookaheadSeconds();
        testAdpfAndPrefsDebounce();
        testZeroAllocOutlineBitExact();
        testOs5Guards();
        testGlobalTargetSelection();
        testGlobalRomDetection();
        testAuthorVersion();
        testInAppUpdater();
        testSplashScreenToggle();
        testWorkspaceShiftFix();
        testV224CleanOptimizations();
        testV225Hardware144HzFixes();
        testV322SixtyHzOptimizations();
        testV323OwnGlRenderer();
        System.out.println("ALL_PERF_TESTS_PASSED");
    }

    private static void testShaderStructure() {
        String s = GeniePerf.SHADER;
        String[] required = {
                "uniform shader page;",
                "uniform float2 size;",
                "uniform float2 span;",
                "uniform float4 left;",
                "uniform float4 right;",
                "uniform float squeeze;",
                "uniform float hanging;",
                "half4 row2(",
                "half4 main(float2 p)",
                "max(span.y - span.x, 1.0)",
                "if (rate < 1.85)",
                "row2(p.x, p.y - 0.25",
                "row2(p.x, p.y + 0.25",
                "* 0.25;"
        };
        for (String token : required) {
            check(s.contains(token), "Missing shader token: " + token);
        }
        // Must remain lean (no unrolled 4-iteration loop / 13-fetch Mali register-spill bloat)
        check(!s.contains("for (int i = 0; i < 4; i++)"), "Bloated 4-iter loop must not exist");
        verifyBalanced(s, "SHADER");

        // Verify v2.0 Single-Pass Analytic AA shader
        String sa = GeniePerf.SHADER_ANALYTIC;
        String[] reqAnalytic = {
                "uniform shader page;",
                "uniform float2 size;",
                "uniform float4 geom;",
                "uniform float4 rad;",
                "uniform float4 sq;",
                "uniform float4 left;",
                "uniform float4 right;",
                "if (cov <= 0.0) return half4(0.0);",
                "inversesqrt(1.0 + dlDy * dlDy)",
                "return col * half(cov);"
        };
        for (String token : reqAnalytic) {
            check(sa.contains(token), "Missing analytic shader token: " + token);
        }
        verifyBalanced(sa, "SHADER_ANALYTIC");

        // Verify v2.0 Single-Pass Analytic + FlyingIcon composite shader
        String si = GeniePerf.SHADER_ANALYTIC_ICON;
        String[] reqIcon = {
                "uniform shader page;",
                "uniform shader icon;",
                "uniform float4 iconBg;",
                "uniform float2 iconFlags;",
                "if (cov <= 0.0) return half4(0.0);",
                "if (iconFlags.y > 0.0 && iconBg.a < 0.999)",
                "icon.eval(p) * half(iconFlags.x)",
                "return outCol * half(cov);"
        };
        for (String token : reqIcon) {
            check(si.contains(token), "Missing analytic icon shader token: " + token);
        }
        verifyBalanced(si, "SHADER_ANALYTIC_ICON");
    }

    private static void verifyBalanced(String s, String name) {
        int braces = 0, parens = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '{') braces++;
            else if (c == '}') braces--;
            else if (c == '(') parens++;
            else if (c == ')') parens--;
            check(braces >= 0 && parens >= 0, "Unbalanced delimiter in " + name);
        }
        check(braces == 0 && parens == 0, "Unclosed delimiter in " + name);
    }

    private static void testAnalyticSdfParity() {
        // 1. Curved Genie funnel silhouette with rounded corners
        float top = 200.0f, bottom = 2200.0f, radius = 96.0f;
        float[] left = {80.0f, 180.0f, -120.0f, 40.0f};
        float[] right = {1180.0f, -160.0f, 110.0f, -35.0f};
        float h = bottom - top;
        float topW = GeniePerf.evalCubic(right, 0.0f) - GeniePerf.evalCubic(left, 0.0f);
        float botW = GeniePerf.evalCubic(right, 1.0f) - GeniePerf.evalCubic(left, 1.0f);
        float topR = Math.min(radius, Math.min(topW, h) * 0.5f);
        float botR = Math.min(radius, Math.min(botW, h) * 0.5f);

        // Every vertex of buildOutline's top & bottom quarter-circle arcs must lie on SDF zero contour!
        for (int i = 0; i <= 12; i++) {
            double a = (i * Math.PI * 0.5d) / 12.0d;
            float yTop = top + (float) (1.0d - Math.cos(a)) * topR;
            float insetTop = topR * (float) (1.0d - Math.sin(a));
            float qTop = (yTop - top) / h;
            float xTopL = GeniePerf.evalCubic(left, qTop) + insetTop;
            float xTopR = GeniePerf.evalCubic(right, qTop) - insetTop;
            approx(GeniePerf.evalAnalyticSd(xTopL, yTop, top, bottom, radius, left, right),
                    0.0, 0.01, "top-left arc parity i=" + i);
            approx(GeniePerf.evalAnalyticSd(xTopR, yTop, top, bottom, radius, left, right),
                    0.0, 0.01, "top-right arc parity i=" + i);

            float yBot = bottom - (float) (1.0d - Math.cos(a)) * botR;
            float insetBot = botR * (float) (1.0d - Math.sin(a));
            float qBot = (yBot - top) / h;
            float xBotL = GeniePerf.evalCubic(left, qBot) + insetBot;
            float xBotR = GeniePerf.evalCubic(right, qBot) - insetBot;
            approx(GeniePerf.evalAnalyticSd(xBotL, yBot, top, bottom, radius, left, right),
                    0.0, 0.01, "bot-left arc parity i=" + i);
            approx(GeniePerf.evalAnalyticSd(xBotR, yBot, top, bottom, radius, left, right),
                    0.0, 0.01, "bot-right arc parity i=" + i);
        }

        // Middle curved edges must lie on SDF zero contour; +/- 2px must be strictly inside/outside
        for (int i = 13; i < 36; i++) {
            float y = top + topR + ((h - topR - botR) * (i - 12)) / 24.0f;
            float q = (y - top) / h;
            float xl = GeniePerf.evalCubic(left, q);
            float xr = GeniePerf.evalCubic(right, q);
            approx(GeniePerf.evalAnalyticSd(xl, y, top, bottom, radius, left, right),
                    0.0, 0.005, "mid-left edge parity i=" + i);
            approx(GeniePerf.evalAnalyticSd(xr, y, top, bottom, radius, left, right),
                    0.0, 0.005, "mid-right edge parity i=" + i);
            check(GeniePerf.evalAnalyticSd(xl + 2.0f, y, top, bottom, radius, left, right) > 0.5f,
                    "2px inside left must be solid");
            check(GeniePerf.evalAnalyticSd(xl - 2.0f, y, top, bottom, radius, left, right) < -0.5f,
                    "2px outside left must discard");
        }

        // 2. Sharp-corner edge case (radius == 0): top/bottom edges must still anti-alias cleanly
        float[] flatL = {100.0f, 0.0f, 0.0f, 0.0f};
        float[] flatR = {500.0f, 0.0f, 0.0f, 0.0f};
        approx(GeniePerf.evalAnalyticSd(300.0f, 100.25f, 100.0f, 600.0f, 0.0f, flatL, flatR),
                0.25, 0.001, "sharp top edge inside 0.25px");
        approx(GeniePerf.evalAnalyticSd(300.0f, 99.75f, 100.0f, 600.0f, 0.0f, flatL, flatR),
                -0.25, 0.001, "sharp top edge outside 0.25px");
        approx(GeniePerf.evalAnalyticSd(300.0f, 599.75f, 100.0f, 600.0f, 0.0f, flatL, flatR),
                0.25, 0.001, "sharp bottom edge inside 0.25px");
        approx(GeniePerf.evalAnalyticSd(300.0f, 600.25f, 100.0f, 600.0f, 0.0f, flatL, flatR),
                -0.25, 0.001, "sharp bottom edge outside 0.25px");
    }

    private static void testCubicBoundsExact() {
        // S-curve with BOTH an interior minimum and an interior maximum inside (0, 1)
        float[][] polys = {
                {100.0f, -300.0f, 900.0f, -650.0f},
                {500.0f, 400.0f, -1200.0f, 800.0f},
                {200.0f, -100.0f, 100.0f, 0.0f},    // quadratic (a == 0)
                {300.0f, 50.0f, 0.0f, 0.0f},        // linear
                {420.0f, 0.0f, 0.0f, 0.0f}          // constant
        };
        for (float[] p : polys) {
            float refMin = Float.POSITIVE_INFINITY;
            float refMax = Float.NEGATIVE_INFINITY;
            for (int k = 0; k <= 10000; k++) {
                float q = k / 10000.0f;
                float v = GeniePerf.evalCubic(p, q);
                if (v < refMin) refMin = v;
                if (v > refMax) refMax = v;
            }
            approx(GeniePerf.cubicMin(p), refMin, 1e-3, "cubicMin exact");
            approx(GeniePerf.cubicMax(p), refMax, 1e-3, "cubicMax exact");
        }
    }

    private static void testPerSlotAdpfAndCrop() {
        GeniePerf.setOptimized(true);
        Object slot1 = new Object();
        Object slot2 = new Object();

        // Interleaved 2-frame pipeline: slot1 submits at t=10ms, slot2 submits at t=16ms,
        // slot1 finishes at t=17.5ms (true duration=7.5ms), slot2 finishes at t=24ms (true=8.0ms)
        GeniePerf.markFrameSubmitAt(slot1, 10_000_000L);
        GeniePerf.markFrameSubmitAt(slot2, 16_000_000L);
        check(GeniePerf.consumeSlotDurationAt(slot1, 17_500_000L) == 7_500_000L,
                "slot1 true duration must not be clobbered by slot2 submit");
        check(GeniePerf.consumeSlotDurationAt(slot2, 24_000_000L) == 8_000_000L,
                "slot2 true duration preserved");
        check(GeniePerf.consumeSlotDurationAt(slot1, 30_000_000L) == -1L,
                "consumed slot timestamp resets cleanly");

        // Tight per-slot crop isolation across 2 in-flight frames
        GeniePerf.beginSlotRecord(slot1);
        GeniePerf.recordCurrentSlotCrop(true, 100, 200, 400, 600);
        GeniePerf.endSlotRecord();

        GeniePerf.beginSlotRecord(slot2);
        GeniePerf.recordCurrentSlotCrop(true, 50, 80, 900, 1800);
        GeniePerf.endSlotRecord();

        // Slot1 & Slot2 must NOT overwrite each other's crop rects
        int[] c1 = GeniePerf.peekSlotCropBoundsForTest(slot1);
        int[] c2 = GeniePerf.peekSlotCropBoundsForTest(slot2);
        check(c1 != null && c1[0] == 100 && c1[1] == 200 && c1[2] == 400 && c1[3] == 600,
                "slot1 crop isolated");
        check(c2 != null && c2[0] == 50 && c2[1] == 80 && c2[2] == 900 && c2[3] == 1800,
                "slot2 crop isolated");

        GeniePerf.forgetSlot(slot1);
        GeniePerf.forgetSlot(slot2);
        check(GeniePerf.peekSlotCropBoundsForTest(slot1) == null, "forgotten slot cleaned up");

        // Warm spare pool cap in Optimized mode (6 lightweight 0.75x slots)
        GeniePerf.resetAdaptivePoolForTest();
        check(GeniePerf.poolMaxSpare() == 6, "optimized warm spare cap is 6");
        check(GeniePerf.maxPoolSlots() == 6, "optimized maxPoolSlots is 6");
        GeniePerf.markInvalidReleaseFence();
        check(GeniePerf.poolMaxSpare() == 6, "remains 6 when invalid release fence seen");
        GeniePerf.resetAdaptivePoolForTest();
    }

    public static float fakeGetProgress(int handle) {
        return handle * 0.01f;
    }

    private static void testMethodHandleProgress() {
        try {
            java.lang.reflect.Method m = VerifyPerfTest.class.getMethod("fakeGetProgress", int.class);
            GeniePerf.setOptimized(true);
            approx(GeniePerf.invokeProgress(m, 42), 0.42f, 1e-6, "MethodHandle first invoke");
            approx(GeniePerf.invokeProgress(m, 99), 0.99f, 1e-6, "MethodHandle cached invoke");
            GeniePerf.setOptimized(false);
            approx(GeniePerf.invokeProgress(m, 75), 0.75f, 1e-6, "Reflection fallback invoke");
            GeniePerf.setOptimized(true);
        } catch (Throwable t) {
            throw new AssertionError("invokeProgress failed", t);
        }
    }

    private static void testShouldRecapture() {
        // Seen + explicit recapture (leash adopted mid-animation) always runs immediately
        check(GeniePerf.shouldRecapture(true, false, true, 1, 0.99f), "adopted leash must recapture");
        check(GeniePerf.shouldRecapture(true, true, true, 5, 0.95f), "adopted leash while opening");
        // Closing never recaptures once seen; if unseen & flagged, throttled after tick 1
        check(!GeniePerf.shouldRecapture(false, false, false, 0, 0.5f), "closing unflagged");
        check(!GeniePerf.shouldRecapture(false, false, true, 10, 0.2f), "closing seen");
        check(GeniePerf.shouldRecapture(true, false, false, 1, 0.9f), "closing unseen tick 1");
        check(!GeniePerf.shouldRecapture(true, false, false, 2, 0.9f), "closing unseen throttled tick 2");
        check(GeniePerf.shouldRecapture(true, false, false, 4, 0.9f), "closing unseen retry tick 4");
        // Opening before first seen frame (!seen): tick 1 immediate, then every 4 ticks EVEN IF recapture==true
        check(GeniePerf.shouldRecapture(true, true, false, 1, 0.1f), "unseen tick 1 immediate");
        check(!GeniePerf.shouldRecapture(true, true, false, 2, 0.1f), "unseen tick 2 throttled despite recapture=true");
        check(!GeniePerf.shouldRecapture(true, true, false, 3, 0.1f), "unseen tick 3 throttled despite recapture=true");
        check(GeniePerf.shouldRecapture(true, true, false, 4, 0.1f), "unseen tick 4 retry");
        check(GeniePerf.shouldRecapture(false, true, false, 8, 0.9f), "unseen still probes at high openness");
        // Opening after seen: refresh-rate-aware ~50 ms cadence (60Hz->3, 90Hz->5, 120Hz->6, 144Hz->7)
        GeniePerf.setAdpfTargetForTest(16_666_666L); // 60 Hz
        check(!GeniePerf.shouldRecapture(false, true, true, 2, 0.4f), "60Hz tick 2 skipped");
        check(GeniePerf.shouldRecapture(false, true, true, 3, 0.4f), "60Hz tick 3 recaptured");
        check(!GeniePerf.shouldRecapture(false, true, true, 5, 0.4f), "60Hz tick 5 skipped");
        check(GeniePerf.shouldRecapture(false, true, true, 6, 0.85f), "60Hz tick 6 still recaptures above 0.80");
        check(GeniePerf.shouldRecapture(false, true, true, 9, 0.96f), "60Hz tick 9 still updates statusbar fade");

        GeniePerf.setAdpfTargetForTest(6_944_444L); // 144 Hz
        check(!GeniePerf.shouldRecapture(false, true, true, 4, 0.4f), "144Hz tick 4 skipped (~28ms too frequent)");
        check(!GeniePerf.shouldRecapture(false, true, true, 6, 0.6f), "144Hz tick 6 skipped");
        check(GeniePerf.shouldRecapture(false, true, true, 7, 0.6f), "144Hz tick 7 recaptured (~49ms)");
        check(GeniePerf.shouldRecapture(false, true, true, 14, 0.92f), "144Hz tick 14 recaptured (~97ms)");
        GeniePerf.setAdpfTargetForTest(8_333_333L); // restore 120 Hz default
    }

    private static void testOpeningHandoffFlatCheck() {
        float[] flatLeft = {0.0f, 0.0f, 0.0f, 0.0f};
        float[] flatRight = {1260.0f, 0.0f, 0.0f, 0.0f};
        float[] bentLeft = {0.0f, 18.0f, -36.0f, 18.0f};
        // Fully flat settled opening window -> hand off seamlessly to native window + real StatusBar
        check(GeniePerf.isOpeningFlat(0.996f, 0.996f, 0.0f, 12, 1260, 2800, 0.4f, 2799.6f, 0.002f, flatLeft, flatRight),
                "flat settled opening should hand off");
        // Reject if SF progress isn't settled yet (prevents proxy jump)
        check(!GeniePerf.isOpeningFlat(0.980f, 0.996f, 0.0f, 12, 1260, 2800, 0.0f, 2800.0f, 0.0f, flatLeft, flatRight),
                "early SF progress must not hand off");
        // Reject if Genie curve still has bend on mid-edge (q=0.5)
        check(!GeniePerf.isOpeningFlat(0.998f, 0.998f, 0.0f, 12, 1260, 2800, 0.0f, 2800.0f, 0.0f, bentLeft, flatRight),
                "curved left edge must not hand off");
        // Reject if squeeze still visible
        check(!GeniePerf.isOpeningFlat(0.998f, 0.998f, 0.0f, 12, 1260, 2800, 0.0f, 2800.0f, 0.02f, flatLeft, flatRight),
                "non-zero squeeze must not hand off");
        // Reject if FlyingIcon still visible
        check(!GeniePerf.isOpeningFlat(0.998f, 0.998f, 0.05f, 12, 1260, 2800, 0.0f, 2800.0f, 0.0f, flatLeft, flatRight),
                "visible icon cover must not hand off");
        // Reject if too few Genie frames drawn
        check(!GeniePerf.isOpeningFlat(0.998f, 0.998f, 0.0f, 2, 1260, 2800, 0.0f, 2800.0f, 0.0f, flatLeft, flatRight),
                "drawn < 4 must not hand off");
    }

    private static void testEngineModeAbToggle() {
        float[] flatLeft = {0.0f, 0.0f, 0.0f, 0.0f};
        float[] flatRight = {1260.0f, 0.0f, 0.0f, 0.0f};

        // Switch to Original 1.8 (Unoptimized) mode
        GeniePerf.setOptimized(false);
        check(!GeniePerf.isOptimized(), "unoptimized flag");
        check(GeniePerf.activeShaderSource().equals(GeniePerf.ORIGINAL_SHADER), "original 13-fetch shader selected");
        check(GeniePerf.ORIGINAL_SHADER.contains("for (int i = 0; i < 4; i++)"), "original 4-iter loop intact");
        check(GeniePerf.maxInFlightFrames() == 5, "original unlimited in-flight");
        check(GeniePerf.poolMaxSpare() == 5, "original 5 spare slots");
        check(GeniePerf.poolKeepMs() == 5_000L, "original 5s pool keep");
        check(GeniePerf.poolTidyDelayMs() == 5_100L, "original 5.1s tidy delay");
        check(GeniePerf.shouldCheckPrefs(), "original always checks prefs");
        // Original recapture rule: recapture || (opening && ticks % 4 == 0)
        check(GeniePerf.shouldRecapture(true, true, false, 2, 0.1f), "original recaptures on tick 2 when flagged");
        check(GeniePerf.shouldRecapture(false, true, true, 4, 0.9f), "original recaptures every 4 ticks");
        // Original disables early native handoff
        check(!GeniePerf.isOpeningFlat(0.998f, 0.998f, 0.0f, 12, 1260, 2800, 0.0f, 2800.0f, 0.0f, flatLeft, flatRight),
                "original disables early opening handoff");
        approx(GeniePerf.lookaheadSeconds(new Object(), null), 0.018, 1e-6, "original fixed 18ms lookahead");

        // Switch back to Optimized mode
        GeniePerf.setOptimized(true);
        GeniePerf.resetAdaptivePoolForTest();
        check(GeniePerf.isOptimized(), "optimized flag restored");
        check(GeniePerf.activeShaderSource().equals(GeniePerf.SHADER_ANALYTIC), "optimized single-pass analytic shader selected");
        check(GeniePerf.maxInFlightFrames() == 2, "optimized 2-frame GPU cap");
        check(GeniePerf.poolMaxSpare() == 6, "optimized 6 spare slots");
        check(GeniePerf.poolKeepMs() == 15_000L, "optimized 15s pool keep");
        check(GeniePerf.poolTidyDelayMs() == 15_100L, "optimized 15.1s tidy delay");
        check(!GeniePerf.shouldRecapture(true, true, false, 2, 0.1f), "optimized throttles cold recapture");
        check(GeniePerf.isOpeningFlat(0.998f, 0.998f, 0.0f, 12, 1260, 2800, 0.0f, 2800.0f, 0.0f, flatLeft, flatRight),
                "optimized enables early opening handoff");
    }

    private static void testLookaheadSeconds() {
        long base = 1_000_000_000L;
        // 144Hz steady next timeline (~14ms)
        approx(GeniePerf.computeLookaheadSeconds(base, base + 14_000_000L), 0.014, 1e-6, "144Hz");
        // 120Hz steady next timeline (~18ms)
        approx(GeniePerf.computeLookaheadSeconds(base, base + 18_000_000L), 0.018, 1e-6, "120Hz");
        // 90Hz steady next timeline (~22ms)
        approx(GeniePerf.computeLookaheadSeconds(base, base + 22_222_222L), 0.022222222, 1e-6, "90Hz");
        // 60Hz steady next timeline (~33.3ms -> clamped to 0.032)
        approx(GeniePerf.computeLookaheadSeconds(base, base + 33_333_333L), 0.032, 1e-6, "60Hz clamp");
        // Too tiny (<12ms -> clamped to 0.012)
        approx(GeniePerf.computeLookaheadSeconds(base, base + 3_000_000L), 0.012, 1e-6, "min clamp");
        // Invalid / backwards timestamps -> fallback 0.018
        approx(GeniePerf.computeLookaheadSeconds(base, base), 0.018, 1e-6, "zero delta fallback");
        approx(GeniePerf.computeLookaheadSeconds(base, base - 5_000_000L), 0.018, 1e-6, "neg delta fallback");
        approx(GeniePerf.lookaheadSeconds(null), 0.018, 1e-6, "null FrameData fallback");

        // Monotonic slew-rate limiter across LTPO 120Hz <-> 60Hz jumps
        Object sessA = new Object();
        Object sessB = new Object();
        approx(GeniePerf.smoothLookahead(sessA, 0.020), 0.020, 1e-6, "initializes immediately");
        approx(GeniePerf.smoothLookahead(sessA, 0.032), 0.0205, 1e-6, "upward jump slewed by +0.5ms");
        approx(GeniePerf.smoothLookahead(sessA, 0.014), 0.020, 1e-6, "downward jump slewed by -0.5ms");
        // New session resets immediately to its display's refresh rate
        approx(GeniePerf.smoothLookahead(sessB, 0.032), 0.032, 1e-6, "new session resets cleanly");
    }

    private static void testAdpfAndPrefsDebounce() {
        // ADPF frame period & work duration clamps
        check(GeniePerf.clampFramePeriod(0L) == 8_333_333L, "zero period -> 120Hz default");
        check(GeniePerf.clampFramePeriod(6_944_444L) == 6_944_444L, "144Hz preserved");
        check(GeniePerf.clampFramePeriod(8_333_333L) == 8_333_333L, "120Hz preserved");
        check(GeniePerf.clampFramePeriod(16_666_666L) == 16_666_666L, "60Hz preserved");
        check(GeniePerf.clampFramePeriod(2_000_000L) == 6_000_000L, "min period clamped");
        check(GeniePerf.clampFramePeriod(50_000_000L) == 17_000_000L, "max period clamped");
        check(GeniePerf.clampWorkDuration(0L) == 500_000L, "positive work duration enforced");
        check(GeniePerf.clampWorkDuration(4_200_000L) == 4_200_000L, "mid work duration preserved");
        check(GeniePerf.clampWorkDuration(500_000_000L) == 100_000_000L, "max work duration clamped");

        // XSharedPreferences stat() debounce (250 ms in Optimized mode)
        GeniePerf.setOptimized(true);
        GeniePerf.resetPrefsDebounceForTest();
        check(GeniePerf.shouldCheckPrefsAt(1000L), "first check always runs");
        check(!GeniePerf.shouldCheckPrefsAt(1100L), "100ms skipped");
        check(!GeniePerf.shouldCheckPrefsAt(1249L), "249ms skipped");
        check(GeniePerf.shouldCheckPrefsAt(1250L), "250ms runs");
        check(!GeniePerf.shouldCheckPrefsAt(1350L), "100ms after refresh skipped");
        check(GeniePerf.shouldCheckPrefsAt(500L), "clock wraparound safely refreshes");
    }

    private static void testZeroAllocOutlineBitExact() {
        // Verify cubic evaluator & LUT values match upstream Sheet.kt bit-for-bit
        float[] left = {120.0f, -80.0f, 45.0f, -15.0f};
        float[] right = {960.0f, 60.0f, -90.0f, 30.0f};
        for (int s = 0; s <= 10; s++) {
            float q = s / 10.0f;
            float refL = left[0] + q * (left[1] + q * (left[2] + q * left[3]));
            float refR = right[0] + q * (right[1] + q * (right[2] + q * right[3]));
            approx(GeniePerf.evalCubic(left, q), refL, 0.0, "left cubic exact at q=" + q);
            approx(GeniePerf.evalCubic(right, q), refR, 0.0, "right cubic exact at q=" + q);
        }
        // Verify ADPF session tracking handles end-without-begin safely (e.g. handle < 0)
        Object orphan = new Object();
        GeniePerf.onAnimationEnd(orphan);
        GeniePerf.onAnimationBegin(orphan);
        GeniePerf.onAnimationEnd(orphan);
        GeniePerf.onAnimationEnd(orphan);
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

    private static void testWorkspaceShiftFix() {
        for (boolean opt : new boolean[]{true, false}) {
            GeniePerf.setOptimized(opt);
            check(!GeniePerf.isShiftedOffset(0.0f, 0.0f), "zero offset not shifted");
            check(!GeniePerf.isShiftedOffset(0.4f, -0.4f), "sub-pixel noise ignored");
            check(GeniePerf.isShiftedOffset(-1.0f, 0.0f), "1px horizontal swipe detected");
            check(GeniePerf.isShiftedOffset(-120.0f, 0.0f), "light horizontal swipe detected");
            check(GeniePerf.isShiftedOffset(0.0f, 2.5f), "vertical offset detected");
            check(!GeniePerf.isShiftedOffset(Float.NaN, 0.0f), "NaN x rejected");
            check(!GeniePerf.isShiftedOffset(0.0f, Float.NaN), "NaN y rejected");
            check(!GeniePerf.isShiftedOffset(Float.POSITIVE_INFINITY, 0.0f), "Inf x rejected");
            check(!GeniePerf.isShiftedOffset(0.0f, Float.NEGATIVE_INFINITY), "Inf y rejected");
            // Safe no-ops on null overlay or non-finite coordinates
            GeniePerf.applyShift(null, -120.0f, 0.0f);
            GeniePerf.applyShift(null, Float.NaN, 0.0f);
            GeniePerf.applyShift(null, Float.POSITIVE_INFINITY, 0.0f);
        }
        GeniePerf.setOptimized(true);
    }

    public static final class FakeCloseableBuf implements AutoCloseable {
        int closeCount = 0;

        @Override
        public void close() {
            closeCount++;
        }
    }

    public static final class FakeScreenshotBuf {
        final FakeCloseableBuf hb = new FakeCloseableBuf();
        final FakeCloseableBuf mGainmap = new FakeCloseableBuf();

        public Object getHardwareBuffer() {
            return hb;
        }

        public android.graphics.Bitmap asBitmap() {
            return null;
        }
    }

    private static void testV224CleanOptimizations() {
        // 1. Native HardwareBuffer & Gainmap deterministic close on LayerCapture.take() & SecureContent
        try {
            GeniePerf.setOptimized(true);
            FakeScreenshotBuf s1 = new FakeScreenshotBuf();
            java.lang.reflect.Method asBmp = FakeScreenshotBuf.class.getMethod("asBitmap");
            GeniePerf.extractBitmapAndClose(s1, asBmp);
            check(s1.hb.closeCount == 1, "Optimized extractBitmapAndClose closes HardwareBuffer once");
            check(s1.mGainmap.closeCount == 1, "Optimized extractBitmapAndClose closes Gainmap once");

            // SecureContent path closes directly regardless of mode
            FakeScreenshotBuf s2 = new FakeScreenshotBuf();
            GeniePerf.closeScreenshotBuffer(s2);
            check(s2.hb.closeCount == 1 && s2.mGainmap.closeCount == 1, "closeScreenshotBuffer closes both");

            // Original 1.8 mode preserves upstream behavior in extractBitmapAndClose
            GeniePerf.setOptimized(false);
            FakeScreenshotBuf s3 = new FakeScreenshotBuf();
            GeniePerf.extractBitmapAndClose(s3, asBmp);
            check(s3.hb.closeCount == 0 && s3.mGainmap.closeCount == 0, "Unoptimized leaves wrapper untouched");
            GeniePerf.setOptimized(true);
        } catch (Throwable t) {
            throw new AssertionError("LayerCapture close test failed", t);
        }

        // 2. Refresh-rate-aware opening recapture stride (~50 ms)
        check(GeniePerf.openingRecaptureStride(16_666_666L) == 3, "60Hz -> 3 ticks (~50ms)");
        check(GeniePerf.openingRecaptureStride(11_111_111L) == 5, "90Hz -> 5 ticks (~55ms)");
        check(GeniePerf.openingRecaptureStride(8_333_333L) == 6, "120Hz -> 6 ticks (~50ms)");
        check(GeniePerf.openingRecaptureStride(6_944_444L) == 7, "144Hz -> 7 ticks (~49ms)");
        check(GeniePerf.openingRecaptureStride(0L) == 6, "0 -> default 120Hz -> 6 ticks");

        // 3. Linux /proc/self/task/*/stat nice parser (field 19, handles spaces & parens in comm)
        String rtReal = "1234 (RenderThread) S 1 1 1 0 -1 4194368 100 0 0 0 50 10 0 0 16 -4 80 0 99999";
        String rtHelper = "5678 (RenderThread) S 1 1 1 0 -1 4194368 100 0 0 0 50 10 0 0 20 0 80 0 99999";
        String weirdComm = "9999 (Render (Thread) 2) S 1 1 1 0 -1 4194368 100 0 0 0 50 10 0 0 10 -10 80 0 99999";
        check(GeniePerf.parseNiceFromProcStat(rtReal) == -4, "HWUI RenderThread nice=-4");
        check(GeniePerf.parseNiceFromProcStat(rtHelper) == 0, "Helper RenderThread nice=0");
        check(GeniePerf.parseNiceFromProcStat(weirdComm) == -10, "Weird comm with spaces/parens nice=-10");
        check(GeniePerf.parseNiceFromProcStat(null) == 0, "null stat safe");
        check(GeniePerf.parseNiceFromProcStat("bad") == 0, "malformed stat safe");

        // 4. Main-thread Config cache (caches both active Config and null, invalidates on reload/TTL/mode)
        GeniePerf.setOptimized(true);
        GeniePerf.invalidateConfigCache();
        Object fakeCfg = new Object();
        check(GeniePerf.getCachedConfigAt(null, 1000L) == GeniePerf.CONFIG_CACHE_MISS, "cold miss");
        GeniePerf.putCachedConfigAt(null, fakeCfg, 1000L);
        check(GeniePerf.getCachedConfigAt(null, 1500L) == fakeCfg, "hit within TTL");
        check(GeniePerf.getCachedConfigAt(null, 5999L) == fakeCfg, "hit at 4999ms");
        check(GeniePerf.getCachedConfigAt(null, 6000L) == GeniePerf.CONFIG_CACHE_MISS, "miss at 5000ms TTL");
        // Also caches null (Genie switched OFF) cleanly
        GeniePerf.putCachedConfigAt(null, null, 7000L);
        check(GeniePerf.getCachedConfigAt(null, 7500L) == null, "null config cached distinctly from MISS");
        GeniePerf.invalidateConfigCache();
        check(GeniePerf.getCachedConfigAt(null, 7600L) == GeniePerf.CONFIG_CACHE_MISS, "invalidated cleanly");
        // Unoptimized mode bypasses Config cache
        GeniePerf.putCachedConfigAt(null, fakeCfg, 8000L);
        GeniePerf.setOptimized(false);
        check(GeniePerf.getCachedConfigAt(null, 8100L) == GeniePerf.CONFIG_CACHE_MISS, "Unoptimized bypasses Config cache");

        // 5. Invisible VSync pause flag & safe resume no-op
        check(!GeniePerf.shouldPauseInvisibleVsync(), "Unoptimized does not pause invisible VSync");
        GeniePerf.setOptimized(true);
        check(GeniePerf.shouldPauseInvisibleVsync(), "Optimized pauses invisible VSync");
        GeniePerf.resumeVsyncOnRender(null);
    }

    private static void testV225Hardware144HzFixes() {
        // 1. Overlay dimension: 1.0x native while own GLES3 renderer (GenieGl) is active;
        //    capture-matched 0.75x when falling back to HWUI RenderThread (tested in testV323OwnGlRenderer).
        GeniePerf.setOptimized(true);
        check(GeniePerf.overlayDimension(1260) == 1260, "GenieGl active keeps 1.0x width");
        check(GeniePerf.overlayDimension(2800) == 2800, "GenieGl active keeps 1.0x height");
        check(GeniePerf.overlayDimension(1080) == 1080, "1080 kept at 1.0x with GenieGl");
        check(GeniePerf.overlayDimension(720) == 720, "720p kept at 1.0x");
        GeniePerf.setOptimized(false);
        check(GeniePerf.overlayDimension(1260) == 1260, "Unoptimized keeps 1.0x width");
        check(GeniePerf.overlayDimension(2800) == 2800, "Unoptimized keeps 1.0x height");
        GeniePerf.setOptimized(true);

        // Per-slot HWC upscale factors recorded alongside crop
        Object slot = new Object();
        GeniePerf.beginSlotRecord(slot);
        GeniePerf.recordCurrentSlotCrop(true, 10, 20, 944, 2100, 1260.0f / 944.0f, 2800.0f / 2100.0f);
        GeniePerf.endSlotRecord();
        float[] sc = GeniePerf.peekSlotScaleForTest(slot);
        check(sc != null, "slot scale recorded");
        approx(sc[0], 1260.0 / 944.0, 1e-5, "invX exact");
        approx(sc[1], 2800.0 / 2100.0, 1e-5, "invY exact");
        GeniePerf.forgetSlot(slot);

        // 2. Refresh-rate-scaled invalid-fence REST_MS (fixes 40ms 144Hz slot starvation)
        check(GeniePerf.computeInvalidFenceRestMs(16_666_666L) == 40L, "60Hz -> 40ms");
        check(GeniePerf.computeInvalidFenceRestMs(11_111_111L) == 28L, "90Hz -> 28ms");
        check(GeniePerf.computeInvalidFenceRestMs(8_333_333L) == 21L, "120Hz -> 21ms");
        check(GeniePerf.computeInvalidFenceRestMs(6_944_444L) == 18L, "144Hz -> 18ms");
        GeniePerf.setOptimized(false);
        check(GeniePerf.invalidFenceRestMs() == 40L, "Unoptimized keeps 40ms REST_MS");
        check(GeniePerf.maxPoolSlots() == 5, "Unoptimized keeps 5 maxPoolSlots");
        GeniePerf.setOptimized(true);

        // 3. Deferred CanvasContext Slot.close() while any animation is active
        Object animSession = new Object();
        SmoothPool.Slot s1 = new SmoothPool.Slot();
        check(!GeniePerf.isAnimating(), "idle initially");
        check(!GeniePerf.deferSlotCloseIfBusy(s1), "idle closes immediately");
        GeniePerf.onAnimationBegin(animSession);
        check(GeniePerf.isAnimating(), "animating during session");
        check(GeniePerf.deferSlotCloseIfBusy(s1), "busy defers Slot.close()");
        check(GeniePerf.deferredSlotCloseCountForTest() == 1, "1 deferred slot queued");
        check(GeniePerf.deferSlotCloseIfBusy(s1), "duplicate slot not double-queued");
        check(GeniePerf.deferredSlotCloseCountForTest() == 1, "still 1 deferred slot");
        GeniePerf.onAnimationEnd(animSession);
        check(!GeniePerf.isAnimating(), "idle after session ends");
        GeniePerf.drainDeferredSlotCloses();
        check(GeniePerf.deferredSlotCloseCountForTest() == 0, "deferred slots drained cleanly");

        // 4. skipContentProbe: ONLY skips on clean single-app close (!opening && !hasPrevious)
        GeniePerf.setOptimized(true);
        check(GeniePerf.skipContentProbe(true, true, true), "seen always skips");
        check(GeniePerf.skipContentProbe(false, false, false), "clean close skips 16x16 probe");
        check(!GeniePerf.skipContentProbe(false, true, false), "opening NEVER skips probe");
        check(!GeniePerf.skipContentProbe(false, false, true), "handover close NEVER skips probe");
        check(!GeniePerf.skipContentProbe(false, true, true), "handover open NEVER skips probe");
        GeniePerf.setOptimized(false);
        check(!GeniePerf.skipContentProbe(false, false, false), "Unoptimized never skips probe");
        GeniePerf.setOptimized(true);
    }

    private static void testV322SixtyHzOptimizations() {
        GeniePerf.setOptimized(true);
        GeniePerf.resetSixtyHzStateForTest();

        // 1. ADPF target cap (<= 10 ms) preserves 120/144 Hz exactly while keeping 60 Hz boosted
        check(GeniePerf.computeAdpfTargetNanos(6_944_444L) == 6_944_444L, "144Hz ADPF unchanged");
        check(GeniePerf.computeAdpfTargetNanos(8_333_333L) == 8_333_333L, "120Hz ADPF unchanged");
        check(GeniePerf.computeAdpfTargetNanos(11_111_111L) == 10_000_000L, "90Hz ADPF capped at 10ms");
        check(GeniePerf.computeAdpfTargetNanos(16_666_666L) == 10_000_000L, "60Hz ADPF capped at 10ms");

        // Display period stays separated from capped ADPF target (60Hz keeps 40ms scanout rest!)
        GeniePerf.setAdpfTargetForTest(16_666_666L);
        check(GeniePerf.getAdpfTargetNanosForTest() == 10_000_000L, "60Hz ADPF target is 10ms");
        check(GeniePerf.invalidFenceRestMs() == 40L, "60Hz keeps full 40ms invalid-fence rest");

        // 2. Refresh-rate-aware cold-start (!seen) recapture cadence (~33 ms)
        check(GeniePerf.coldRecaptureStride(16_666_666L) == 2, "60Hz cold retry -> 2 ticks (33.3ms)");
        check(GeniePerf.coldRecaptureStride(11_111_111L) == 3, "90Hz cold retry -> 3 ticks (33.3ms)");
        check(GeniePerf.coldRecaptureStride(8_333_333L) == 4, "120Hz cold retry -> 4 ticks (33.3ms)");
        check(GeniePerf.coldRecaptureStride(6_944_444L) == 4, "144Hz cold retry -> 4 ticks (27.8ms)");
        check(GeniePerf.shouldRecapture(true, true, false, 1, 0.1f), "60Hz cold tick 1 immediate");
        check(GeniePerf.shouldRecapture(false, true, false, 2, 0.2f), "60Hz cold tick 2 retries (~33ms)");
        check(!GeniePerf.shouldRecapture(true, true, false, 3, 0.3f), "60Hz cold tick 3 throttled");
        check(GeniePerf.shouldRecapture(false, true, false, 4, 0.4f), "60Hz cold tick 4 retries (~67ms)");
        // Restoring 120 Hz preserves 4-tick cold cadence
        GeniePerf.setAdpfTargetForTest(8_333_333L);
        check(!GeniePerf.shouldRecapture(false, true, false, 2, 0.2f), "120Hz cold tick 2 throttled");
        check(GeniePerf.shouldRecapture(false, true, false, 4, 0.4f), "120Hz cold tick 4 retries");

        // 3. 60 Hz preferredFrameTimeline selection & hysteresis
        long t0 = 1_000_000_000L;
        long p60 = 16_666_667L;
        long p90 = 11_111_111L;
        long p120 = 8_333_333L;
        long p144 = 6_944_444L;
        // High refresh rates NEVER use preferredFrameTimeline on drawing=true
        check(!GeniePerf.shouldUsePreferredTimeline(p144, t0, t0 + 6_500_000L, 3_000_000L), "144Hz stays on next");
        check(!GeniePerf.shouldUsePreferredTimeline(p120, t0, t0 + 7_500_000L, 3_000_000L), "120Hz stays on next");
        check(!GeniePerf.shouldUsePreferredTimeline(p90, t0, t0 + 9_500_000L, 3_000_000L), "90Hz stays on next");
        // 60 Hz with normal preferred deadline (15.67 ms or 10.5 ms) and normal GPU (4 ms) -> preferred!
        check(GeniePerf.shouldUsePreferredTimeline(p60, t0, t0 + 15_666_667L, 4_000_000L), "60Hz normal uses preferred");
        check(GeniePerf.shouldUsePreferredTimeline(p60, t0, t0 + 10_500_000L, 4_000_000L), "60Hz tight SF uses preferred");
        // 60 Hz with missing/invalid deadline falls back to periodNanos budget
        check(GeniePerf.shouldUsePreferredTimeline(p60, t0, 0L, 4_000_000L), "60Hz zero deadline fallback");
        // 60 Hz with pathological tiny deadline (< 8.5 ms) safely falls back to next
        check(!GeniePerf.shouldUsePreferredTimeline(p60, t0, t0 + 6_000_000L, 4_000_000L), "60Hz tiny deadline -> next");
        // 60 Hz slow GPU (> budget - 2 ms) backs off to next, with 1 ms hysteresis before re-enabling
        check(!GeniePerf.shouldUsePreferredTimeline(p60, t0, t0 + 11_000_000L, 9_500_000L), "60Hz slow GPU backs off");
        check(!GeniePerf.shouldUsePreferredTimeline(p60, t0, t0 + 11_000_000L, 8_500_000L), "hysteresis holds backoff at 8.5ms");
        check(GeniePerf.shouldUsePreferredTimeline(p60, t0, t0 + 11_000_000L, 7_500_000L), "hysteresis re-enables at 7.5ms");
        // Unoptimized mode never alters upstream timeline choice
        GeniePerf.setOptimized(false);
        check(!GeniePerf.shouldUsePreferredTimeline(p60, t0, t0 + 15_666_667L, 3_000_000L), "Unoptimized stays on next");
        GeniePerf.setOptimized(true);

        // 4. GPU duration EWMA + outlier clamping
        GeniePerf.resetSixtyHzStateForTest();
        check(GeniePerf.getEmaGpuNanosForTest() == 4_000_000L, "initial GPU EMA 4ms");
        GeniePerf.recordGpuDurationSample(80_000_000L); // huge cold stall clamped to 20ms -> (12+20)/4 = 8ms
        check(GeniePerf.getEmaGpuNanosForTest() == 8_000_000L, "outlier clamped to 20ms -> 8ms EMA");
        GeniePerf.recordGpuDurationSample(4_000_000L); // (24+4)/4 = 7ms
        check(GeniePerf.getEmaGpuNanosForTest() == 7_000_000L, "EMA converges cleanly");
        GeniePerf.resetSixtyHzStateForTest();
    }

    private static void testV323OwnGlRenderer() {
        // 1. Verify GLSL ES 3.00 fragment shader structure & balanced braces
        String frag = GenieGl.FRAGMENT;
        check(frag.contains("#version 300 es"), "GLES 3.00 shader");
        check(frag.contains("GL_OES_EGL_image_external_essl3"), "external OES zero-copy capture");
        check(frag.contains("uniform highp sampler2D uRows;"), "row-table LUT present");
        verifyBalanced(frag, "GenieGl.FRAGMENT");

        // 2. Verify GenieGl fallback to 0.75x HWUI + auto-shrink scoring against true display period
        try {
            java.lang.reflect.Field failed = GenieGl.class.getDeclaredField("failed");
            java.lang.reflect.Field smaller = GenieGl.class.getDeclaredField("smaller");
            failed.setAccessible(true);
            smaller.setAccessible(true);

            GeniePerf.setOptimized(true);
            GeniePerf.resetSixtyHzStateForTest();
            GeniePerf.setAdpfTargetForTest(16_666_666L); // 60 Hz
            check(GeniePerf.framePeriodNanos() == 16_666_666L,
                    "framePeriodNanos returns real 60Hz period, not capped 10ms ADPF");

            // reportWork feeds GPU EWMA for 60Hz preferredFrameTimeline hysteresis
            GeniePerf.reportWork(8_000_000L); // (12 + 8) / 4 = 5ms
            check(GeniePerf.getEmaGpuNanosForTest() == 5_000_000L, "reportWork updates GPU EMA");

            // At 60 Hz (16.67ms), 1.25x threshold is 20.83ms -> 15ms frames must NOT trigger 0.75x shrink
            for (int i = 0; i < 60; i++) GenieGl.noteTime(15_000_000L);
            check(!GenieGl.isSmaller(), "15ms frames at 60Hz stay full 1.0x");

            // At 120 Hz (8.33ms), 1.25x threshold is 10.42ms -> 30 sustained 20ms frames auto-shrink to 0.75x
            GeniePerf.setAdpfTargetForTest(8_333_333L);
            for (int i = 0; i < 29; i++) GenieGl.noteTime(20_000_000L);
            check(!GenieGl.isSmaller(), "29 slow frames not enough");
            GenieGl.noteTime(20_000_000L);
            check(GenieGl.isSmaller(), "30 slow frames trigger 0.75x adaptive shrink");
            smaller.setBoolean(null, false);

            // When GenieGl fails, overlayDimension automatically restores 0.75x HWUI savings
            failed.setBoolean(null, true);
            check(GeniePerf.overlayDimension(1260) == 944, "fallback restores 0.75x width");
            check(GeniePerf.overlayDimension(2800) == 2100, "fallback restores 0.75x height");
            check(GeniePerf.overlayDimension(720) == 720, "fallback keeps 720p at 1.0x");
            failed.setBoolean(null, false);

            // Anti-flicker invariants: full 40 ms scanout rest on invalid release fence + sufficient pool headroom
            check(GenieGl.INVALID_FENCE_REST_MS == 40L, "GenieGl keeps full 40 ms invalid-fence rest");
            GeniePerf.resetSixtyHzStateForTest();
        } catch (ReflectiveOperationException e) {
            throw new AssertionError("GenieGl reflection test failed", e);
        }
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
