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
 * The two buttons of the settings screen that pick the engine: "Unoptimized" is the untouched animation of
 * OriginGenie 1.8, "Optimized" the changed copy of it. The launcher reads the choice at the next animation,
 * so it needs no restart.
 */
public final class EngineModeToggle {

    private static final String PREF_FILE = "tuning";
    private static final String FALLBACK_FILE = "disconnected";

    // Ids from port_strings.xml, see patch_smali.py 3f
    private static final int STR_TITLE = 0x7f040047;
    private static final int STR_ORIG = 0x7f040048;
    private static final int STR_OPT = 0x7f040049;
    private static final int STR_DESC_OPT = 0x7f04004a;
    private static final int STR_DESC_ORIG = 0x7f04004b;
    private static final int STR_TOAST_OPT = 0x7f04004c;
    private static final int STR_TOAST_ORIG = 0x7f04004d;

    private EngineModeToggle() {}

    /** Called from SettingsActivity.content() right below the main Genie switch card. */
    public static void attach(LinearLayout container) {
        Activity activity = (Activity) container.getContext();
        Palette palette = new Palette(activity);
        SharedPreferences prefs = openPrefs(activity);
        boolean initialOpt = prefs.getBoolean(EngineSwitch.PREF_SMOOTH, EngineSwitch.SMOOTH_BY_DEFAULT);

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
            if (!prefs.getBoolean(EngineSwitch.PREF_SMOOTH, EngineSwitch.SMOOTH_BY_DEFAULT)) return;
            prefs.edit().putBoolean(EngineSwitch.PREF_SMOOTH, false).commit();
            renderState(activity, palette, origBtn, optBtn, desc, false);
            Toast.makeText(activity.getApplicationContext(), STR_TOAST_ORIG, Toast.LENGTH_SHORT).show();
        });

        optBtn.setOnClickListener(v -> {
            if (prefs.getBoolean(EngineSwitch.PREF_SMOOTH, EngineSwitch.SMOOTH_BY_DEFAULT)) return;
            prefs.edit().putBoolean(EngineSwitch.PREF_SMOOTH, EngineSwitch.SMOOTH_BY_DEFAULT).commit();
            renderState(activity, palette, origBtn, optBtn, desc, true);
            Toast.makeText(activity.getApplicationContext(), STR_TOAST_OPT, Toast.LENGTH_SHORT).show();
        });
    }

    private static TextView makeSegment(Context context, int textRes) {
        TextView tv = new TextView(context);
        tv.setText(textRes);
        tv.setTextSize(14.5f);
        tv.setGravity(Gravity.CENTER);
        tv.setMaxLines(1);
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
            // The accent colour is a light one in the dark theme.
            btn.setTextColor(isOptimizedBtn && palette.getDark() ? 0xFF101A33 : 0xFFFFFFFF);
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
