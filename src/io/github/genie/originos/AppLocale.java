package io.github.genie.originos;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.Locale;

/**
 * In-app language switcher and locale wrapper for SettingsActivity.
 * Supports automatic system locale plus manual selection: VI, EN, ZH-CN, ZH-TW, RU.
 */
public final class AppLocale {

    private static final String PREFS = "ui_prefs";
    private static final String KEY_LANG = "lang";

    // Pinned in res/values/public.xml
    private static final int STR_LANG_TITLE = 0x7f04001b;
    private static final int STR_LANG_SYSTEM = 0x7f04001c;

    private static final String[] TAGS = {"", "vi", "en", "zh-CN", "zh-TW", "ru"};
    private static final String[] LABELS = {"", "Tiếng Việt", "English", "简体中文", "繁體中文", "Русский"};

    private AppLocale() {}

    /** Called from SettingsActivity.attachBaseContext(Context). */
    public static Context wrap(Context base) {
        if (base == null) return null;
        try {
            String tag = readTag(base);
            if (tag.isEmpty()) return base;
            Locale locale = Locale.forLanguageTag(tag);
            Configuration config = new Configuration(base.getResources().getConfiguration());
            config.setLocale(locale);
            config.setLayoutDirection(locale);
            return base.createConfigurationContext(config);
        } catch (Throwable ignored) {
            return base;
        }
    }

    /** Replaces the bare title addView in SettingsActivity.content() with [Title   (Language)]. */
    public static void addHeader(LinearLayout root, View titleView) {
        Activity activity = (Activity) root.getContext();
        Palette palette = new Palette(activity);

        LinearLayout header = new LinearLayout(activity);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);

        LinearLayout.LayoutParams titleParams = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        header.addView(titleView, titleParams);

        TextView badge = new TextView(activity);
        badge.setText(badgeText(activity));
        badge.setTextSize(13f);
        badge.setTextColor(palette.getText());
        badge.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        badge.setGravity(Gravity.CENTER);
        badge.setMinHeight(dp(activity, 34));
        badge.setPadding(dp(activity, 13), dp(activity, 6), dp(activity, 13), dp(activity, 6));
        badge.setContentDescription(activity.getString(STR_LANG_TITLE));

        GradientDrawable pill = new GradientDrawable();
        pill.setCornerRadius(dp(activity, 17));
        pill.setColor(palette.getGroup());
        int ripple = (palette.getQuiet() & 0x00FFFFFF) | 0x22000000;
        badge.setBackground(new RippleDrawable(ColorStateList.valueOf(ripple), pill, null));
        badge.setAccessibilityDelegate(new View.AccessibilityDelegate() {
            @Override
            public void onInitializeAccessibilityNodeInfo(View host, AccessibilityNodeInfo info) {
                super.onInitializeAccessibilityNodeInfo(host, info);
                info.setClassName("android.widget.Button");
            }
        });
        badge.setOnClickListener(v -> showPicker(activity));

        LinearLayout.LayoutParams badgeParams = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        badgeParams.setMarginEnd(dp(activity, 20));
        header.addView(badge, badgeParams);

        root.addView(header, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));
    }

    private static void showPicker(Activity activity) {
        String current = readTag(activity);
        int selected = 0;
        CharSequence[] items = new CharSequence[TAGS.length];
        items[0] = activity.getString(STR_LANG_SYSTEM);
        for (int i = 1; i < TAGS.length; i++) {
            items[i] = LABELS[i];
            if (TAGS[i].equalsIgnoreCase(current)) {
                selected = i;
            }
        }

        boolean dark = (activity.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;
        int theme = dark
                ? android.R.style.Theme_DeviceDefault_Dialog_Alert
                : android.R.style.Theme_DeviceDefault_Light_Dialog_Alert;

        new AlertDialog.Builder(activity, theme)
                .setTitle(STR_LANG_TITLE)
                .setSingleChoiceItems(items, selected, (dialog, which) -> {
                    dialog.dismiss();
                    String chosen = TAGS[which];
                    if (!chosen.equalsIgnoreCase(current)) {
                        saveTag(activity, chosen);
                        activity.recreate();
                    }
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private static String badgeText(Context context) {
        Locale loc = context.getResources().getConfiguration().getLocales().get(0);
        if (loc == null) return "EN";
        String lang = loc.getLanguage();
        if ("vi".equals(lang)) return "VI";
        if ("ru".equals(lang)) return "RU";
        if ("zh".equals(lang)) return "中文";
        return "EN";
    }

    private static String readTag(Context context) {
        SharedPreferences prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String tag = prefs.getString(KEY_LANG, "");
        return tag == null ? "" : tag;
    }

    private static void saveTag(Context context, String tag) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_LANG, tag)
                .apply();
    }

    private static int dp(Context context, int value) {
        return Math.round(value * context.getResources().getDisplayMetrics().density);
    }
}
