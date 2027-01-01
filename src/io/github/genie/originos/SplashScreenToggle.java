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
import android.database.ContentObserver;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.view.ViewOutlineProvider;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.WeakHashMap;
import java.util.concurrent.TimeUnit;

/**
 * Adds a recommended "SplashScreen" notice and live 2-way synced switch to OriginGenie's settings.
 *
 * Syncs directly with OriginOS Developer Options' SplashScreen toggle
 * (`Settings.System["splash_screen_use_legacy_v2"]`, default 1 = ON, 0 = OFF):
 *   - Reading + real-time ContentObserver: reflects changes made in Developer Options immediately.
 *   - Writing:
 *       1. Identity-verified ordered broadcast (`setShareIdentityEnabled(true)`) to our receiver
 *          inside the hooked vivo System Launcher (which holds WRITE_SETTINGS + WRITE_SECURE_SETTINGS),
 *          enabling instant zero-root sync.
 *       2. Fallback to root (`su -c "settings put system splash_screen_use_legacy_v2 <0|1>"`).
 *       3. Includes a 1-tap shortcut straight to Developer Options for manual control / verification.
 */
public final class SplashScreenToggle {

    public static final String SETTING_KEY = "splash_screen_use_legacy_v2";
    static final int DEFAULT_VALUE = 1; // ON by default in OriginOS Developer Options

    private static final String[] LAUNCHER_PKGS = {
            Os6Contract.LAUNCHER_CN,
            Os6Contract.LAUNCHER_GLOBAL
    };
    private static final String MODULE_PKG = "io.github.genie.originos";
    private static final String ACTION_SET_SPLASH = "io.github.genie.originos.SET_SPLASH_SCREEN";
    private static final String EXTRA_VALUE = "value";
    private static final int RESULT_ACK = 1;
    private static final long SU_TIMEOUT_SEC = 10L;

    private static final int C_OK_LIGHT = 0xFF218C45;
    private static final int C_OK_DARK = 0xFF4CD97B;
    private static final int C_WARN_LIGHT = 0xFFC77700;
    private static final int C_WARN_DARK = 0xFFFFB74D;

    // Pinned in res/values/public.xml
    private static final int STR_SECTION = 0x7f040044;
    private static final int STR_TITLE = 0x7f040045;
    private static final int STR_STATE_OFF = 0x7f040046;
    private static final int STR_STATE_ON = 0x7f040047;
    private static final int STR_NOTE = 0x7f040048;
    private static final int STR_OPEN_DEV = 0x7f040049;
    private static final int STR_TOAST_OFF = 0x7f04004a;
    private static final int STR_TOAST_ON = 0x7f04004b;
    private static final int STR_TOAST_FAIL = 0x7f04004c;
    private static final int STR_DEV_FAIL = 0x7f04004d;

    private static final WeakHashMap<Activity, SplashScreenToggle> INSTANCES = new WeakHashMap<>();

    private final Activity activity;
    private final Palette palette;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ContentObserver observer;

    private LinearLayout rowView;
    private TextView statusView;
    private Toggle toggleView;
    private boolean observing;
    private boolean busy;
    private boolean currentOn;

    private SplashScreenToggle(Activity activity) {
        this.activity = activity;
        this.palette = new Palette(activity);
        this.observer = new ContentObserver(main) {
            @Override
            public void onChange(boolean selfChange) {
                syncFromSystem();
            }

            @Override
            public void onChange(boolean selfChange, Uri uri) {
                syncFromSystem();
            }
        };
    }

    /** Called from SettingsActivity.content() right below EngineModeToggle. */
    public static void attach(LinearLayout container) {
        Activity act = (Activity) container.getContext();
        SplashScreenToggle prev = INSTANCES.remove(act);
        if (prev != null) prev.stop();
        SplashScreenToggle inst = new SplashScreenToggle(act);
        INSTANCES.put(act, inst);
        inst.buildUi(container);
    }

    /** Called from SettingsActivity.onStart() to begin live 2-way sync with Developer Options. */
    public static void onStart(Activity act) {
        SplashScreenToggle inst = INSTANCES.get(act);
        if (inst != null) inst.start();
    }

    /** Called from SettingsActivity.onStop(). */
    public static void onStop(Activity act) {
        SplashScreenToggle inst = INSTANCES.get(act);
        if (inst != null) inst.stop();
    }

    /** Called from SettingsActivity.onDestroy(). */
    public static void onDestroy(Activity act) {
        SplashScreenToggle inst = INSTANCES.remove(act);
        if (inst != null) inst.stop();
    }

    /**
     * Called inside the hooked System Launcher via HomePicture.register() so OriginGenie can
     * update `Settings.System["splash_screen_use_legacy_v2"]` instantaneously without needing root.
     */
    public static void registerReceiver(Context context) {
        context.registerReceiver(new BroadcastReceiver() {
            @Override
            public void onReceive(Context ctx, Intent intent) {
                if (!MODULE_PKG.equals(getSentFromPackage())) {
                    return;
                }
                int value = intent.getIntExtra(EXTRA_VALUE, -1);
                if (!isValidSettingValue(value)) {
                    return;
                }
                boolean ok = false;
                try {
                    ok = Settings.System.putInt(ctx.getContentResolver(), SETTING_KEY, value)
                            && Settings.System.getInt(ctx.getContentResolver(), SETTING_KEY, -1) == value;
                } catch (Throwable ignored) {
                }
                if (ok && isOrderedBroadcast()) {
                    setResultCode(RESULT_ACK);
                }
            }
        }, new IntentFilter(ACTION_SET_SPLASH), Context.RECEIVER_EXPORTED);
    }

    private void start() {
        syncFromSystem();
        if (observing) return;
        try {
            Uri uri = Settings.System.getUriFor(SETTING_KEY);
            if (uri != null) {
                activity.getContentResolver().registerContentObserver(uri, false, observer);
                observing = true;
            }
        } catch (Throwable ignored) {
        }
    }

    private void stop() {
        if (!observing) return;
        observing = false;
        try {
            activity.getContentResolver().unregisterContentObserver(observer);
        } catch (Throwable ignored) {
        }
    }

    private void buildUi(LinearLayout container) {
        // Section caption matching SettingsActivity.caption() & EngineModeToggle
        TextView caption = new TextView(activity);
        caption.setText(STR_SECTION);
        caption.setTextSize(13f);
        caption.setTextColor(palette.getQuiet());
        caption.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        caption.setPadding(dp(4), dp(16), dp(4), dp(8));
        container.addView(caption);

        // Rounded outer card matching SettingsActivity.group()
        LinearLayout card = new LinearLayout(activity);
        card.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable cardBg = new GradientDrawable();
        cardBg.setCornerRadius(dp(24));
        cardBg.setColor(palette.getGroup());
        card.setBackground(cardBg);
        card.setOutlineProvider(ViewOutlineProvider.BACKGROUND);
        card.setClipToOutline(true);

        // Top row: SplashScreen title + live status + native OriginGenie Toggle switch
        rowView = new LinearLayout(activity);
        rowView.setOrientation(LinearLayout.HORIZONTAL);
        rowView.setGravity(Gravity.CENTER_VERTICAL);
        rowView.setMinimumHeight(dp(64));
        rowView.setPadding(dp(16), dp(12), dp(16), dp(12));
        rowView.setBackground(rippleBg(0x00000000, 0));

        LinearLayout textCol = new LinearLayout(activity);
        textCol.setOrientation(LinearLayout.VERTICAL);

        TextView title = new TextView(activity);
        title.setText(STR_TITLE);
        title.setTextSize(16f);
        title.setTextColor(palette.getText());
        title.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        textCol.addView(title);

        statusView = new TextView(activity);
        statusView.setTextSize(12.5f);
        statusView.setPadding(0, dp(3), dp(12), 0);
        textCol.addView(statusView);

        rowView.addView(textCol, new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        toggleView = new Toggle(activity, palette);
        rowView.addView(toggleView);

        rowView.setAccessibilityDelegate(new View.AccessibilityDelegate() {
            @Override
            @SuppressWarnings("deprecation")
            public void onInitializeAccessibilityNodeInfo(View host, AccessibilityNodeInfo info) {
                super.onInitializeAccessibilityNodeInfo(host, info);
                info.setClassName("android.widget.Switch");
                info.setCheckable(true);
                info.setChecked(currentOn);
            }
        });
        rowView.setOnClickListener(v -> onToggleClicked());
        card.addView(rowView, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));

        // Hairline divider
        View divider = new View(activity);
        divider.setBackgroundColor(palette.getLine());
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 1);
        dlp.setMarginStart(dp(16));
        dlp.setMarginEnd(dp(16));
        card.addView(divider, dlp);

        // Bottom note + 1-tap Developer Options button
        LinearLayout footer = new LinearLayout(activity);
        footer.setOrientation(LinearLayout.VERTICAL);
        footer.setPadding(dp(16), dp(12), dp(16), dp(14));

        TextView note = new TextView(activity);
        note.setText(STR_NOTE);
        note.setTextSize(12.5f);
        note.setTextColor(palette.getQuiet());
        note.setLineSpacing(0f, 1.2f);
        footer.addView(note);

        int accent = palette.getAccent();
        TextView devBtn = new TextView(activity);
        devBtn.setText(activity.getString(STR_OPEN_DEV) + "  ↗");
        devBtn.setTextSize(13f);
        devBtn.setTextColor(accent);
        devBtn.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        devBtn.setPadding(dp(13), dp(7), dp(13), dp(7));
        devBtn.setBackground(rippleBg((accent & 0x00FFFFFF) | 0x22000000, 14));
        devBtn.setAccessibilityDelegate(new View.AccessibilityDelegate() {
            @Override
            public void onInitializeAccessibilityNodeInfo(View host, AccessibilityNodeInfo info) {
                super.onInitializeAccessibilityNodeInfo(host, info);
                info.setClassName("android.widget.Button");
            }
        });
        devBtn.setOnClickListener(v -> openDeveloperOptions());

        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        blp.topMargin = dp(10);
        footer.addView(devBtn, blp);

        card.addView(footer, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));

        container.addView(card, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));

        syncFromSystem();
    }

    private void syncFromSystem() {
        if (activity.isDestroyed() || toggleView == null) return;
        boolean enabled = readEnabled(activity);
        applyUiState(enabled);
    }

    private void applyUiState(boolean enabled) {
        currentOn = enabled;
        toggleView.setChecked(enabled);
        boolean dark = palette.getDark();
        if (enabled) {
            statusView.setText(STR_STATE_ON);
            statusView.setTextColor(dark ? C_WARN_DARK : C_WARN_LIGHT);
        } else {
            statusView.setText(STR_STATE_OFF);
            statusView.setTextColor(dark ? C_OK_DARK : C_OK_LIGHT);
        }
    }

    private void onToggleClicked() {
        if (busy) return;
        boolean desiredOn = !currentOn;
        int targetValue = toSettingValue(desiredOn);
        busy = true;
        rowView.setAlpha(0.65f);
        applyUiState(desiredOn);

        List<String> targets = resolveLauncherPackages(activity);
        tryWriteViaLauncher(targets, 0, targetValue, desiredOn);
    }

    private void tryWriteViaLauncher(List<String> targets, int index, int targetValue, boolean desiredOn) {
        if (index >= targets.size()) {
            // Tier 2: fall back to root `su -c "settings put system splash_screen_use_legacy_v2 <0|1>"`
            new Thread(() -> {
                boolean ok = writeViaRoot(targetValue) && verifySystemValue(activity, targetValue);
                main.post(() -> finishWrite(ok, desiredOn));
            }, "genie-splash-toggle").start();
            return;
        }
        String pkg = targets.get(index);
        BroadcastReceiver resultReceiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                if (getResultCode() == RESULT_ACK && verifySystemValue(activity, targetValue)) {
                    finishWrite(true, desiredOn);
                } else {
                    tryWriteViaLauncher(targets, index + 1, targetValue, desiredOn);
                }
            }
        };
        try {
            Intent intent = new Intent(ACTION_SET_SPLASH)
                    .setPackage(pkg)
                    .putExtra(EXTRA_VALUE, targetValue)
                    .addFlags(Intent.FLAG_RECEIVER_FOREGROUND);
            activity.getApplicationContext().sendOrderedBroadcast(
                    intent,
                    null,
                    BroadcastOptions.makeBasic().setShareIdentityEnabled(true).toBundle(),
                    resultReceiver,
                    main,
                    0,
                    null,
                    null);
        } catch (Throwable ignored) {
            tryWriteViaLauncher(targets, index + 1, targetValue, desiredOn);
        }
    }

    private void finishWrite(boolean success, boolean desiredOn) {
        if (activity.isDestroyed()) return;
        busy = false;
        rowView.setAlpha(1f);
        if (success) {
            applyUiState(desiredOn);
            Toast.makeText(
                    activity.getApplicationContext(),
                    desiredOn ? STR_TOAST_ON : STR_TOAST_OFF,
                    Toast.LENGTH_SHORT).show();
        } else {
            syncFromSystem();
            Toast.makeText(
                    activity.getApplicationContext(),
                    STR_TOAST_FAIL,
                    Toast.LENGTH_LONG).show();
        }
    }

    private void openDeveloperOptions() {
        try {
            activity.startActivity(new Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS));
            return;
        } catch (ActivityNotFoundException | SecurityException ignored) {
        }
        try {
            activity.startActivity(new Intent(Settings.ACTION_SETTINGS));
            Toast.makeText(activity.getApplicationContext(), STR_DEV_FAIL, Toast.LENGTH_LONG).show();
        } catch (Throwable ignored) {
        }
    }

    /** Reads the exact Developer Options SplashScreen state (1 = ON [default], 0 = OFF). */
    public static boolean readEnabled(Context context) {
        try {
            int raw = Settings.System.getInt(context.getContentResolver(), SETTING_KEY, DEFAULT_VALUE);
            return fromSettingValue(raw);
        } catch (Throwable ignored) {
            return fromSettingValue(DEFAULT_VALUE);
        }
    }

    private static boolean verifySystemValue(Context context, int expected) {
        try {
            return Settings.System.getInt(context.getContentResolver(), SETTING_KEY, -1) == expected;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean writeViaRoot(int value) {
        if (!isValidSettingValue(value)) return false;
        String cmd = buildSettingsPutCommand(value);
        java.lang.Process proc = null;
        try {
            proc = new ProcessBuilder("su", "-c", cmd)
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

    static boolean isValidSettingValue(int value) {
        return value == 0 || value == 1;
    }

    static int toSettingValue(boolean enabled) {
        return enabled ? 1 : 0;
    }

    static boolean fromSettingValue(int raw) {
        return raw != 0;
    }

    static String buildSettingsPutCommand(int value) {
        if (!isValidSettingValue(value)) {
            throw new IllegalArgumentException("Invalid splash screen value: " + value);
        }
        return "settings put system " + SETTING_KEY + " " + value;
    }

    private static List<String> resolveLauncherPackages(Context context) {
        List<String> targets = new ArrayList<>(2);
        PackageManager pm = context.getPackageManager();
        try {
            Intent home = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME);
            ResolveInfo ri = pm.resolveActivity(home, PackageManager.MATCH_DEFAULT_ONLY);
            if (ri != null && ri.activityInfo != null
                    && Os6Contract.isLauncherPackage(ri.activityInfo.packageName)) {
                targets.add(ri.activityInfo.packageName);
            }
        } catch (Throwable ignored) {
        }
        for (String pkg : LAUNCHER_PKGS) {
            if (targets.contains(pkg)) continue;
            try {
                pm.getPackageInfo(pkg, 0);
                targets.add(pkg);
            } catch (Throwable ignored) {
            }
        }
        if (targets.isEmpty()) {
            for (String pkg : LAUNCHER_PKGS) targets.add(pkg);
        }
        return targets;
    }

    private RippleDrawable rippleBg(int bgColor, int radiusDp) {
        GradientDrawable content = null;
        if (bgColor != 0) {
            content = new GradientDrawable();
            content.setCornerRadius(dp(radiusDp));
            content.setColor(bgColor);
        }
        GradientDrawable mask = new GradientDrawable();
        mask.setCornerRadius(dp(radiusDp));
        mask.setColor(0xFFFFFFFF);
        int ripple = (palette.getQuiet() & 0x00FFFFFF) | 0x22000000;
        return new RippleDrawable(ColorStateList.valueOf(ripple), content, mask);
    }

    private int dp(int value) {
        return Math.round(value * activity.getResources().getDisplayMetrics().density);
    }
}
