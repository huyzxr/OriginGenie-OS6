package io.github.genie.originos;

import android.app.Activity;
import android.app.BroadcastOptions;
import android.content.ActivityNotFoundException;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.view.Gravity;
import android.view.View;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * Adds a "Force stop launcher" button to OriginGenie's settings screen.
 *
 * Automatically supports both China ROM (`com.bbk.launcher2`) and Global ROM
 * (`com.android.launcher3`):
 *   1. Try root (`am force-stop <launcherPkg>`), which works even before the module
 *      is active in the launcher process.
 *   2. If root is unavailable/denied, send an identity-verified ordered broadcast to our receiver
 *      injected inside the active vivo launcher, which terminates its own process cleanly.
 */
public final class ForceStopLauncher {

    private static final String[] LAUNCHER_PKGS = {
            Os6Contract.LAUNCHER_CN,
            Os6Contract.LAUNCHER_GLOBAL
    };
    private static final String MODULE_PKG = "io.github.genie.originos";
    private static final String ACTION_FORCE_STOP = "io.github.genie.originos.FORCE_STOP_LAUNCHER";
    private static final int RESULT_ACK = 1;
    private static final long KILL_DELAY_MS = 250L;
    private static final long HOME_DELAY_MS = 650L;
    private static final long SU_TIMEOUT_SEC = 15L;

    // Pinned in res/values/public.xml
    private static final int STR_BTN = 0x7f040017;
    private static final int STR_NOTE = 0x7f040018;
    private static final int STR_OK = 0x7f040019;
    private static final int STR_FAIL = 0x7f04001a;

    private ForceStopLauncher() {}

    /** Called from SettingsActivity.content() to append the button & note to the scrollable column. */
    public static void attach(LinearLayout container) {
        Activity activity = (Activity) container.getContext();
        Palette palette = new Palette(activity);
        boolean dark = palette.getDark();

        TextView button = new TextView(activity);
        button.setText(STR_BTN);
        button.setTextSize(16f);
        button.setTextColor(dark ? 0xFFFF6B61 : 0xFFD93025);
        button.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        button.setGravity(Gravity.CENTER);
        button.setMinHeight(dp(activity, 54));

        GradientDrawable card = new GradientDrawable();
        card.setCornerRadius(dp(activity, 24));
        card.setColor(palette.getGroup());
        int rippleColor = (palette.getQuiet() & 0x00FFFFFF) | 0x22000000;
        button.setBackground(new RippleDrawable(ColorStateList.valueOf(rippleColor), card, null));

        button.setAccessibilityDelegate(new View.AccessibilityDelegate() {
            @Override
            public void onInitializeAccessibilityNodeInfo(View host, AccessibilityNodeInfo info) {
                super.onInitializeAccessibilityNodeInfo(host, info);
                info.setClassName("android.widget.Button");
            }
        });
        button.setOnClickListener(v -> triggerStop(activity, v));

        LinearLayout.LayoutParams btnParams = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        btnParams.topMargin = dp(activity, 8);
        container.addView(button, btnParams);

        TextView note = new TextView(activity);
        note.setText(STR_NOTE);
        note.setTextSize(13f);
        note.setTextColor(palette.getQuiet());
        note.setPadding(dp(activity, 4), dp(activity, 12), dp(activity, 4), dp(activity, 12));
        container.addView(note);
    }

    /** Called inside the hooked launcher via HomePicture.register() to handle non-root stop requests. */
    public static void registerReceiver(Context context) {
        context.registerReceiver(new BroadcastReceiver() {
            @Override
            public void onReceive(Context ctx, Intent intent) {
                if (!MODULE_PKG.equals(getSentFromPackage())) {
                    return;
                }
                if (isOrderedBroadcast()) {
                    setResultCode(RESULT_ACK);
                }
                new Handler(Looper.getMainLooper()).postDelayed(
                        () -> Process.killProcess(Process.myPid()), KILL_DELAY_MS);
            }
        }, new IntentFilter(ACTION_FORCE_STOP), Context.RECEIVER_EXPORTED);
    }

    private static List<String> resolveTargetPackages(Context context) {
        List<String> targets = new ArrayList<>(2);
        PackageManager pm = context.getPackageManager();
        // 1. Prefer the active default HOME launcher if it is a supported vivo launcher
        try {
            Intent home = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME);
            ResolveInfo ri = pm.resolveActivity(home, PackageManager.MATCH_DEFAULT_ONLY);
            if (ri != null && ri.activityInfo != null
                    && Os6Contract.isLauncherPackage(ri.activityInfo.packageName)) {
                targets.add(ri.activityInfo.packageName);
            }
        } catch (Throwable ignored) {
        }
        // 2. Include any other installed supported launcher package
        for (String pkg : LAUNCHER_PKGS) {
            if (targets.contains(pkg)) continue;
            try {
                pm.getPackageInfo(pkg, 0);
                targets.add(pkg);
            } catch (Throwable ignored) {
            }
        }
        // 3. Fallback to both if package visibility prevented detection
        if (targets.isEmpty()) {
            for (String pkg : LAUNCHER_PKGS) targets.add(pkg);
        }
        return targets;
    }

    private static void triggerStop(Activity activity, View button) {
        button.setEnabled(false);
        button.setAlpha(0.45f);
        final List<String> targets = resolveTargetPackages(activity);
        new Thread(() -> {
            boolean rootOk = forceStopViaRoot(targets);
            activity.runOnUiThread(() -> {
                if (rootOk) {
                    onStopResult(activity, button, true);
                } else {
                    forceStopViaBroadcast(activity, button, targets, 0);
                }
            });
        }, "genie-force-stop").start();
    }

    private static boolean forceStopViaRoot(List<String> targets) {
        StringBuilder cmd = new StringBuilder();
        for (int i = 0; i < targets.size(); i++) {
            if (i > 0) cmd.append(" ; ");
            cmd.append("am force-stop ").append(targets.get(i));
        }
        java.lang.Process proc = null;
        try {
            proc = new ProcessBuilder("su", "-c", cmd.toString())
                    .redirectErrorStream(true)
                    .start();
            proc.getOutputStream().close();
            return proc.waitFor(SU_TIMEOUT_SEC, TimeUnit.SECONDS) && proc.exitValue() == 0;
        } catch (IOException | InterruptedException | SecurityException ignored) {
            return false;
        } finally {
            if (proc != null) {
                proc.destroyForcibly();
            }
        }
    }

    private static void forceStopViaBroadcast(
            Activity activity, View button, List<String> targets, int index) {
        if (index >= targets.size()) {
            onStopResult(activity, button, false);
            return;
        }
        String pkg = targets.get(index);
        BroadcastReceiver resultReceiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                if (getResultCode() == RESULT_ACK) {
                    onStopResult(activity, button, true);
                } else {
                    forceStopViaBroadcast(activity, button, targets, index + 1);
                }
            }
        };
        Intent intent = new Intent(ACTION_FORCE_STOP)
                .setPackage(pkg)
                .addFlags(Intent.FLAG_RECEIVER_FOREGROUND);
        activity.getApplicationContext().sendOrderedBroadcast(
                intent,
                null,
                BroadcastOptions.makeBasic().setShareIdentityEnabled(true).toBundle(),
                resultReceiver,
                new Handler(Looper.getMainLooper()),
                0,
                null,
                null);
    }

    private static void onStopResult(Activity activity, View button, boolean success) {
        String message = activity.getString(success ? STR_OK : STR_FAIL);
        Toast.makeText(
                activity.getApplicationContext(),
                message,
                success ? Toast.LENGTH_SHORT : Toast.LENGTH_LONG).show();
        button.postDelayed(() -> {
            button.setEnabled(true);
            button.setAlpha(1f);
            if (success && !activity.isDestroyed() && activity.hasWindowFocus()) {
                try {
                    Intent home = new Intent(Intent.ACTION_MAIN)
                            .addCategory(Intent.CATEGORY_HOME)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    activity.startActivity(home);
                } catch (ActivityNotFoundException ignored) {
                }
            }
        }, success ? HOME_DELAY_MS : 0L);
    }

    private static int dp(Context context, int value) {
        return Math.round(value * context.getResources().getDisplayMetrics().density);
    }
}
