package io.github.genie.originos;

import android.app.Activity;
import android.app.BroadcastOptions;
import android.content.ActivityNotFoundException;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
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
import java.util.concurrent.TimeUnit;

/**
 * Adds a "Force stop launcher" button to OriginGenie's settings screen.
 *
 * Stopping strategy:
 *   1. Try root (`su -c "am force-stop com.bbk.launcher2"`), which works even before the module
 *      is active in the launcher process.
 *   2. If root is unavailable/denied, send an identity-verified ordered broadcast to our receiver
 *      injected inside `com.bbk.launcher2`, which terminates its own process cleanly.
 */
public final class ForceStopLauncher {

    private static final String LAUNCHER_PKG = "com.bbk.launcher2";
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

    /** Called inside com.bbk.launcher2 via HomePicture.register() to handle non-root stop requests. */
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

    private static void triggerStop(Activity activity, View button) {
        button.setEnabled(false);
        button.setAlpha(0.45f);
        new Thread(() -> {
            boolean rootOk = forceStopViaRoot();
            activity.runOnUiThread(() -> {
                if (rootOk) {
                    onStopResult(activity, button, true);
                } else {
                    forceStopViaBroadcast(activity, button);
                }
            });
        }, "genie-force-stop").start();
    }

    private static boolean forceStopViaRoot() {
        java.lang.Process proc = null;
        try {
            proc = new ProcessBuilder("su", "-c", "am force-stop " + LAUNCHER_PKG)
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

    private static void forceStopViaBroadcast(Activity activity, View button) {
        BroadcastReceiver resultReceiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                onStopResult(activity, button, getResultCode() == RESULT_ACK);
            }
        };
        Intent intent = new Intent(ACTION_FORCE_STOP)
                .setPackage(LAUNCHER_PKG)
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
