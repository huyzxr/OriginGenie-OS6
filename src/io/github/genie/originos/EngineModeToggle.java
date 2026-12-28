package io.github.genie.originos;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

/**
 * Adds a 2-button A/B engine mode selector ("Unoptimized (1.8)" vs "Optimized") to OriginGenie's
 * settings screen so the user can directly compare the original OriginGenie 1.8 engine against
 * Smooth Engine v1.9.0 in real time without restarting the launcher.
 */
public final class EngineModeToggle {

    private static final String PREF_FILE = "tuning";
    private static final String FALLBACK_FILE = "disconnected";

    // Pinned in res/values/public.xml
    private static final int STR_TITLE = 0x7f04003d;
    private static final int STR_ORIG = 0x7f04003e;
    private static final int STR_OPT = 0x7f04003f;
    private static final int STR_DESC_OPT = 0x7f040040;
    private static final int STR_DESC_ORIG = 0x7f040041;
    private static final int STR_TOAST_OPT = 0x7f040042;
    private static final int STR_TOAST_ORIG = 0x7f040043;

    private EngineModeToggle() {}

    /** Called from SettingsActivity.content() right below the main Genie switch card. */
    public static void attach(LinearLayout container) {
        Activity activity = (Activity) container.getContext();
        Palette palette = new Palette(activity);
        SharedPreferences prefs = openPrefs(activity);
        boolean initialOpt = prefs.getBoolean(GeniePerf.PREF_KEY_OPTIMIZED, true);
        GeniePerf.setOptimized(initialOpt);

        // Section caption matching SettingsActivity.caption()
        TextView caption = new TextView(activity);
        caption.setText(STR_TITLE);
        caption.setTextSize(13f);
        caption.setTextColor(palette.getQuiet());
        caption.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        caption.setPadding(dp(activity, 4), dp(activity, 18), dp(activity, 4), dp(activity, 8));
        container.addView(caption);

        // Rounded outer card matching SettingsActivity.group()
        LinearLayout card = new LinearLayout(activity);
        card.setOrientation(LinearLayout.HORIZONTAL);
        int pad = dp(activity, 5);
        card.setPadding(pad, pad, pad, pad);
        GradientDrawable cardBg = new GradientDrawable();
        cardBg.setCornerRadius(dp(activity, 24));
        cardBg.setColor(palette.getGroup());
        card.setBackground(cardBg);

        TextView origBtn = makeSegment(activity, STR_ORIG);
        TextView optBtn = makeSegment(activity, STR_OPT);

        LinearLayout.LayoutParams segParamsLeft = new LinearLayout.LayoutParams(
                0, dp(activity, 44), 1f);
        segParamsLeft.rightMargin = dp(activity, 3);
        LinearLayout.LayoutParams segParamsRight = new LinearLayout.LayoutParams(
                0, dp(activity, 44), 1f);
        segParamsRight.leftMargin = dp(activity, 3);

        card.addView(origBtn, segParamsLeft);
        card.addView(optBtn, segParamsRight);
        container.addView(card, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));

        // Live description explaining the active mode
        TextView desc = new TextView(activity);
        desc.setTextSize(12.5f);
        desc.setTextColor(palette.getQuiet());
        desc.setPadding(dp(activity, 4), dp(activity, 8), dp(activity, 4), dp(activity, 2));
        container.addView(desc);

        // Apply initial state
        renderState(activity, palette, origBtn, optBtn, desc, initialOpt);

        origBtn.setOnClickListener(v -> {
            if (!prefs.getBoolean(GeniePerf.PREF_KEY_OPTIMIZED, true)) return;
            prefs.edit().putBoolean(GeniePerf.PREF_KEY_OPTIMIZED, false).commit();
            GeniePerf.setOptimized(false);
            renderState(activity, palette, origBtn, optBtn, desc, false);
            Toast.makeText(activity.getApplicationContext(), STR_TOAST_ORIG, Toast.LENGTH_SHORT).show();
        });

        optBtn.setOnClickListener(v -> {
            if (prefs.getBoolean(GeniePerf.PREF_KEY_OPTIMIZED, true)) return;
            prefs.edit().putBoolean(GeniePerf.PREF_KEY_OPTIMIZED, true).commit();
            GeniePerf.setOptimized(true);
            renderState(activity, palette, origBtn, optBtn, desc, true);
            Toast.makeText(activity.getApplicationContext(), STR_TOAST_OPT, Toast.LENGTH_SHORT).show();
        });
    }

    private static TextView makeSegment(Context context, int textRes) {
        TextView tv = new TextView(context);
        tv.setText(textRes);
        tv.setTextSize(14.5f);
        tv.setGravity(Gravity.CENTER);
        tv.setSingleLine(true);
        tv.setAccessibilityDelegate(new View.AccessibilityDelegate() {
            @Override
            public void onInitializeAccessibilityNodeInfo(View host, AccessibilityNodeInfo info) {
                super.onInitializeAccessibilityNodeInfo(host, info);
                info.setClassName("android.widget.Button");
            }
        });
        return tv;
    }

    private static void renderState(
            Context context,
            Palette palette,
            TextView origBtn,
            TextView optBtn,
            TextView desc,
            boolean optimized) {
        styleSegment(context, palette, origBtn, !optimized, false);
        styleSegment(context, palette, optBtn, optimized, true);
        desc.setText(optimized ? STR_DESC_OPT : STR_DESC_ORIG);
    }

    private static void styleSegment(
            Context context,
            Palette palette,
            TextView btn,
            boolean active,
            boolean isOptimizedBtn) {
        int rippleColor = (palette.getQuiet() & 0x00FFFFFF) | 0x26000000;
        GradientDrawable pill = new GradientDrawable();
        pill.setCornerRadius(dp(context, 19));
        if (active) {
            int activeBg = isOptimizedBtn
                    ? palette.getAccent()
                    : (palette.getDark() ? 0xFF3A3A46 : 0xFF5A5D6C);
            pill.setColor(activeBg);
            btn.setTextColor(0xFFFFFFFF);
            btn.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        } else {
            pill.setColor(0x00000000);
            btn.setTextColor(palette.getText());
            btn.setTypeface(Typeface.DEFAULT);
        }
        btn.setBackground(new RippleDrawable(ColorStateList.valueOf(rippleColor), pill, null));
        btn.setSelected(active);
    }

    @SuppressWarnings("deprecation")
    private static SharedPreferences openPrefs(Context context) {
        try {
            return context.getSharedPreferences(PREF_FILE, Context.MODE_WORLD_READABLE);
        } catch (SecurityException ignored) {
            return context.getSharedPreferences(FALLBACK_FILE, Context.MODE_PRIVATE);
        }
    }

    private static int dp(Context context, int value) {
        return Math.round(value * context.getResources().getDisplayMetrics().density);
    }
}
