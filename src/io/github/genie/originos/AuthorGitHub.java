package io.github.genie.originos;

import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewOutlineProvider;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;
import java.util.WeakHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Real-time Author, Avatar, and GitHub Source cards for OriginGenie (OriginOS 6 port).
 *
 * Fetches live profile, avatar, repo stats, and latest release directly from the GitHub REST API
 * using ETag conditional requests (304 Not Modified does not count against rate limits),
 * auto-refreshes every 5 minutes and on every onStart(), and caches JSON + avatar on disk
 * so everything renders immediately even offline.
 */
public final class AuthorGitHub {

    static final String OWNER = "huyzxr";
    static final String REPO = "OriginGenie-OS6";
    private static final String PROFILE_URL = "https://github.com/" + OWNER;
    private static final String REPO_URL = "https://github.com/" + OWNER + "/" + REPO;
    private static final String RELEASES_URL = REPO_URL + "/releases";
    private static final String WEBSITE_URL = "https://" + OWNER + ".github.io/" + REPO + "/";
    private static final long PERIOD_MS = 5 * 60 * 1000L;
    private static final int[] BRAND = {0xFF2D6BFF, 0xFF6A45FF, 0xFFB43CF0};
    private static final int C_OK = 0xFF30B058;
    private static final int C_PURPLE = 0xFF8E5CFF;

    // Pinned in res/values/public.xml
    private static final int STR_AUTHOR = 0x7f04001d;
    private static final int STR_VIEW_GH = 0x7f04001e;
    private static final int STR_SOURCE = 0x7f04001f;
    private static final int STR_REPO = 0x7f040020;
    private static final int STR_RELEASES = 0x7f040021;
    private static final int STR_WEBSITE = 0x7f040022;
    private static final int STR_REPOS_COUNT = 0x7f040023;
    private static final int STR_FOLLOWERS_COUNT = 0x7f040024;
    private static final int STR_FOLLOWING_COUNT = 0x7f040025;
    private static final int STR_LOADING = 0x7f040026;
    private static final int STR_RELEASE_LINE = 0x7f040027;
    private static final int STR_RELEASE_NONE = 0x7f040028;
    private static final int STR_NEW_BADGE = 0x7f040029;
    private static final int STR_SYNC_AT = 0x7f04002a;
    private static final int STR_SYNC_NEVER = 0x7f04002b;
    private static final int STR_BROWSER_FAIL = 0x7f04002c;

    private static final WeakHashMap<Activity, AuthorGitHub> INSTANCES = new WeakHashMap<>();

    private final Activity activity;
    private final Palette palette;
    private final SharedPreferences prefs;
    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final File avatarFile;
    private final String installedVersion;

    private JSONObject userJson;
    private JSONObject repoJson;
    private JSONObject releaseJson;
    private Bitmap avatarBitmap;
    private long syncedAt;
    private boolean running;
    private boolean fetching;

    private ImageView vAvatar;
    private TextView vInitial;
    private TextView vName;
    private TextView vLogin;
    private TextView vBio;
    private TextView vRepos;
    private TextView vFollowers;
    private TextView vFollowing;
    private TextView vRepoSub;
    private TextView vRelSub;
    private TextView vRelBadge;
    private TextView vSync;

    private final Runnable periodicRefresh = new Runnable() {
        @Override
        public void run() {
            if (!running) return;
            refreshNow();
            main.postDelayed(this, PERIOD_MS);
        }
    };

    private AuthorGitHub(Activity activity) {
        this.activity = activity;
        this.palette = new Palette(activity);
        this.prefs = activity.getSharedPreferences("github_sync", Activity.MODE_PRIVATE);
        this.avatarFile = new File(activity.getFilesDir(), "gh_avatar.png");
        String ver = "1.8-os6";
        try {
            String vn = activity.getPackageManager()
                    .getPackageInfo(activity.getPackageName(), 0).versionName;
            if (vn != null && !vn.isEmpty()) ver = vn;
        } catch (Exception ignored) {
        }
        this.installedVersion = ver;
        this.userJson = readCache("user");
        this.repoJson = readCache("repo");
        this.releaseJson = readCache("release");
        this.syncedAt = prefs.getLong("synced_at", 0L);
        if (avatarFile.exists()) {
            this.avatarBitmap = BitmapFactory.decodeFile(avatarFile.getPath());
        }
    }

    /** Called from SettingsActivity.content() to attach Author + GitHub Source cards. */
    public static void attach(LinearLayout container) {
        Activity act = (Activity) container.getContext();
        AuthorGitHub prev = INSTANCES.remove(act);
        if (prev != null) prev.destroy();
        AuthorGitHub inst = new AuthorGitHub(act);
        INSTANCES.put(act, inst);
        inst.buildUi(container);
    }

    /** Called from SettingsActivity.onStart(). */
    public static void onStart(Activity act) {
        AuthorGitHub inst = INSTANCES.get(act);
        if (inst != null) inst.start();
    }

    /** Called from SettingsActivity.onStop(). */
    public static void onStop(Activity act) {
        AuthorGitHub inst = INSTANCES.get(act);
        if (inst != null) inst.stop();
    }

    /** Called from SettingsActivity.onDestroy(). */
    public static void onDestroy(Activity act) {
        AuthorGitHub inst = INSTANCES.remove(act);
        if (inst != null) inst.destroy();
    }

    private void start() {
        if (running) return;
        running = true;
        main.removeCallbacks(periodicRefresh);
        main.post(periodicRefresh);
    }

    private void stop() {
        running = false;
        main.removeCallbacks(periodicRefresh);
    }

    private void destroy() {
        stop();
        executor.shutdownNow();
    }

    private void refreshNow() {
        if (fetching || executor.isShutdown()) return;
        fetching = true;
        executor.execute(() -> {
            JSONObject u = fetchJson("user", "https://api.github.com/users/" + OWNER);
            JSONObject r = fetchJson("repo", "https://api.github.com/repos/" + OWNER + "/" + REPO);
            JSONObject rel = fetchJson("release", "https://api.github.com/repos/" + OWNER + "/" + REPO + "/releases/latest");
            Bitmap av = null;
            if (u != null) {
                String avUrl = u.optString("avatar_url", "");
                if (!avUrl.isEmpty() && !"null".equals(avUrl)) {
                    av = fetchAvatar(avUrl + (avUrl.contains("?") ? "&" : "?") + "s=240");
                }
            }
            final Bitmap avFinal = av;
            final boolean ok = (u != null && u.has("login"));
            main.post(() -> {
                fetching = false;
                if (activity.isDestroyed()) return;
                if (u != null) userJson = u;
                if (r != null) repoJson = r;
                if (rel != null) releaseJson = rel;
                if (avFinal != null) avatarBitmap = avFinal;
                if (ok) {
                    syncedAt = System.currentTimeMillis();
                    prefs.edit().putLong("synced_at", syncedAt).apply();
                }
                render();
            });
        });
    }

    private HttpURLConnection openConnection(String url, String etag) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        conn.setConnectTimeout(8000);
        conn.setReadTimeout(10000);
        conn.setUseCaches(false);
        conn.setRequestProperty("User-Agent", "OriginGenie-OS6");
        conn.setRequestProperty("Accept", "application/vnd.github+json");
        if (etag != null && !etag.isEmpty()) {
            conn.setRequestProperty("If-None-Match", etag);
        }
        return conn;
    }

    private JSONObject fetchJson(String key, String url) {
        HttpURLConnection conn = null;
        try {
            conn = openConnection(url, prefs.getString(key + "_etag", null));
            int code = conn.getResponseCode();
            if (code == 200) {
                String body = new String(readBytes(conn.getInputStream()), StandardCharsets.UTF_8);
                prefs.edit()
                        .putString(key, body)
                        .putString(key + "_etag", conn.getHeaderField("ETag"))
                        .apply();
                return new JSONObject(body);
            }
            if (code == 404) {
                prefs.edit().remove(key).remove(key + "_etag").apply();
                return new JSONObject();
            }
        } catch (Exception ignored) {
        } finally {
            if (conn != null) conn.disconnect();
        }
        return readCache(key);
    }

    private Bitmap fetchAvatar(String url) {
        HttpURLConnection conn = null;
        try {
            String etag = avatarFile.exists() ? prefs.getString("avatar_etag", null) : null;
            conn = openConnection(url, etag);
            int code = conn.getResponseCode();
            if (code == 200) {
                byte[] data = readBytes(conn.getInputStream());
                Bitmap bmp = BitmapFactory.decodeByteArray(data, 0, data.length);
                if (bmp != null) {
                    try (FileOutputStream fos = new FileOutputStream(avatarFile)) {
                        fos.write(data);
                    }
                    prefs.edit().putString("avatar_etag", conn.getHeaderField("ETag")).apply();
                }
                return bmp;
            }
        } catch (Exception ignored) {
        } finally {
            if (conn != null) conn.disconnect();
        }
        return null;
    }

    private static byte[] readBytes(InputStream in) throws Exception {
        try (InputStream stream = in) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = stream.read(buf)) > 0) {
                out.write(buf, 0, n);
            }
            return out.toByteArray();
        }
    }

    private JSONObject readCache(String key) {
        String s = prefs.getString(key, null);
        if (s == null) return null;
        try {
            return new JSONObject(s);
        } catch (Exception ignored) {
            return null;
        }
    }

    private void buildUi(LinearLayout container) {
        container.addView(buildAuthorCard());
        container.addView(buildSourceCard());
        render();
    }

    private View buildAuthorCard() {
        LinearLayout card = new LinearLayout(activity);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(roundRect(palette.getGroup(), 24));
        card.setOutlineProvider(ViewOutlineProvider.BACKGROUND);
        card.setClipToOutline(true);
        card.setClipChildren(false);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        clp.topMargin = dp(8);
        clp.bottomMargin = dp(12);
        card.setLayoutParams(clp);

        // Gradient banner with "AUTHOR" tag
        FrameLayout banner = new FrameLayout(activity);
        banner.setBackground(new GradientDrawable(GradientDrawable.Orientation.TL_BR, BRAND));
        Locale loc = currentLocale();
        TextView tag = label(activity.getString(STR_AUTHOR).toUpperCase(loc), 11f, 0xE6FFFFFF, true);
        tag.setLetterSpacing(0.12f);
        FrameLayout.LayoutParams tp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.TOP | Gravity.END);
        tp.setMargins(0, dp(12), dp(16), 0);
        banner.addView(tag, tp);
        card.addView(banner, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(72)));

        LinearLayout body = new LinearLayout(activity);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(dp(16), 0, dp(16), dp(16));
        body.setClipChildren(false);
        body.setClipToPadding(false);
        card.addView(body);

        // Avatar overlapping banner + "GitHub ↗" button
        LinearLayout top = new LinearLayout(activity);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.BOTTOM);
        top.setClipChildren(false);
        top.setClipToPadding(false);

        FrameLayout ring = new FrameLayout(activity);
        GradientDrawable ringBg = new GradientDrawable();
        ringBg.setShape(GradientDrawable.OVAL);
        ringBg.setColor(palette.getGroup());
        ring.setBackground(ringBg);
        int pad = dp(4);
        ring.setPadding(pad, pad, pad, pad);

        FrameLayout inner = new FrameLayout(activity);
        GradientDrawable oval = new GradientDrawable(GradientDrawable.Orientation.TL_BR, BRAND);
        oval.setShape(GradientDrawable.OVAL);
        inner.setBackground(oval);
        inner.setOutlineProvider(ViewOutlineProvider.BACKGROUND);
        inner.setClipToOutline(true);

        vInitial = label(OWNER.substring(0, 1).toUpperCase(Locale.US), 28f, 0xFFFFFFFF, true);
        vInitial.setGravity(Gravity.CENTER);
        inner.addView(vInitial, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        vAvatar = new ImageView(activity);
        vAvatar.setScaleType(ImageView.ScaleType.CENTER_CROP);
        inner.addView(vAvatar, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        ring.addView(inner, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        LinearLayout.LayoutParams avParams = new LinearLayout.LayoutParams(dp(84), dp(84));
        avParams.topMargin = -dp(42);
        top.addView(ring, avParams);
        top.addView(new View(activity), new LinearLayout.LayoutParams(0, 1, 1f));

        int accent = palette.getAccent();
        TextView btn = label(activity.getString(STR_VIEW_GH) + "  ↗", 13f, accent, true);
        btn.setBackground(rippleRound(softColor(accent), 16));
        btn.setPadding(dp(14), dp(8), dp(14), dp(8));
        btn.setOnClickListener(v -> openUrl(PROFILE_URL));
        LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        bp.topMargin = dp(10);
        top.addView(btn, bp);
        body.addView(top);

        vName = label(OWNER, 20f, palette.getText(), true);
        vName.setPadding(0, dp(8), 0, 0);
        vLogin = label("@" + OWNER, 14f, palette.getQuiet(), false);
        vBio = label("", 14f, palette.getText(), false);
        vBio.setPadding(0, dp(8), 0, 0);
        vBio.setLineSpacing(0f, 1.15f);
        body.addView(vName);
        body.addView(vLogin);
        body.addView(vBio);

        HorizontalScrollView hs = new HorizontalScrollView(activity);
        hs.setHorizontalScrollBarEnabled(false);
        hs.setOverScrollMode(View.OVER_SCROLL_NEVER);
        LinearLayout chips = new LinearLayout(activity);
        chips.setOrientation(LinearLayout.HORIZONTAL);
        vRepos = createChip(chips, "📁");
        vFollowers = createChip(chips, "👥");
        vFollowing = createChip(chips, "➕");
        hs.addView(chips);
        LinearLayout.LayoutParams hp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        hp.topMargin = dp(12);
        body.addView(hs, hp);

        card.setOnClickListener(v -> openUrl(PROFILE_URL));
        return card;
    }

    private TextView createChip(LinearLayout parent, String icon) {
        TextView tv = label("", 12f, palette.getText(), false);
        int bg = palette.getDark() ? 0xFF28282E : 0xFFF1F2F6;
        tv.setBackground(roundRect(bg, 13));
        tv.setPadding(dp(9), dp(5), dp(10), dp(5));
        tv.setTag(icon);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.setMarginEnd(dp(6));
        parent.addView(tv, lp);
        return tv;
    }

    private View buildSourceCard() {
        LinearLayout card = new LinearLayout(activity);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(roundRect(palette.getGroup(), 24));
        card.setClipToOutline(true);
        card.setPadding(dp(16), dp(16), dp(16), dp(14));
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        clp.bottomMargin = dp(18);
        card.setLayoutParams(clp);

        TextView heading = label(activity.getString(STR_SOURCE), 17f, palette.getText(), true);
        heading.setPadding(0, 0, 0, dp(4));
        card.addView(heading);

        vRepoSub = addLinkRow(card, "📦", palette.getAccent(), activity.getString(STR_REPO), REPO_URL, false, false);
        vRelSub = addLinkRow(card, "🏷️", C_OK, activity.getString(STR_RELEASES), RELEASES_URL, true, true);
        TextView webSub = addLinkRow(card, "🌐", C_PURPLE, activity.getString(STR_WEBSITE), WEBSITE_URL, true, false);
        webSub.setText(OWNER + ".github.io/" + REPO);

        vSync = label("", 12f, palette.getQuiet(), false);
        vSync.setPadding(0, dp(10), 0, dp(2));
        vSync.setOnClickListener(v -> refreshNow());
        card.addView(vSync);
        return card;
    }

    private TextView addLinkRow(LinearLayout card, String icon, int color, String title,
                                String url, boolean divider, boolean withReleaseBadge) {
        if (divider) {
            View line = new View(activity);
            line.setBackgroundColor(palette.getLine());
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, 1);
            lp.setMarginStart(dp(52));
            card.addView(line, lp);
        }

        LinearLayout row = new LinearLayout(activity);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(2), dp(10), dp(2), dp(10));
        row.setBackground(rippleRound(0x00000000, 14));

        TextView tile = label(icon, 18f, palette.getText(), false);
        tile.setGravity(Gravity.CENTER);
        tile.setBackground(roundRect(softColor(color), 12));
        LinearLayout.LayoutParams ip = new LinearLayout.LayoutParams(dp(40), dp(40));
        ip.setMarginEnd(dp(12));
        row.addView(tile, ip);

        LinearLayout col = new LinearLayout(activity);
        col.setOrientation(LinearLayout.VERTICAL);
        col.addView(label(title, 15f, palette.getText(), true));
        TextView sub = label("", 13f, palette.getQuiet(), false);
        col.addView(sub);
        row.addView(col, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        if (withReleaseBadge) {
            vRelBadge = label(activity.getString(STR_NEW_BADGE), 11f, 0xFFFFFFFF, true);
            vRelBadge.setBackground(roundRect(C_OK, 10));
            vRelBadge.setPadding(dp(8), dp(3), dp(8), dp(3));
            vRelBadge.setVisibility(View.GONE);
            LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            bp.setMarginEnd(dp(6));
            row.addView(vRelBadge, bp);
        }

        row.addView(label("›", 22f, palette.getQuiet(), false));
        row.setOnClickListener(v -> openUrl(url));
        card.addView(row);
        return sub;
    }

    private void render() {
        if (vName == null) return;
        if (avatarBitmap != null) {
            vAvatar.setImageBitmap(avatarBitmap);
            vInitial.setVisibility(View.GONE);
        }
        if (userJson != null && userJson.has("login")) {
            String name = userJson.optString("name", "");
            vName.setText(name.isEmpty() || "null".equals(name) ? OWNER : name);
            String bio = userJson.optString("bio", "");
            if ("null".equals(bio)) bio = "";
            vBio.setText(bio);
            vBio.setVisibility(bio.isEmpty() ? View.GONE : View.VISIBLE);
            setChip(vRepos, activity.getString(STR_REPOS_COUNT, userJson.optInt("public_repos")));
            setChip(vFollowers, activity.getString(STR_FOLLOWERS_COUNT, userJson.optInt("followers")));
            setChip(vFollowing, activity.getString(STR_FOLLOWING_COUNT, userJson.optInt("following")));
            vFollowers.setVisibility(View.VISIBLE);
            vFollowing.setVisibility(View.VISIBLE);
        } else {
            vName.setText(OWNER);
            vBio.setVisibility(View.GONE);
            setChip(vRepos, activity.getString(STR_LOADING));
            vFollowers.setVisibility(View.GONE);
            vFollowing.setVisibility(View.GONE);
        }

        vRepoSub.setText(formatRepoLine(repoJson, OWNER + "/" + REPO));

        if (releaseJson != null && releaseJson.has("tag_name")) {
            String tag = releaseJson.optString("tag_name", "");
            String date = formatShortDate(releaseJson.optString("published_at", ""));
            String line = activity.getString(STR_RELEASE_LINE, tag, date, installedVersion)
                    .replace(" ·  · ", " · ");
            vRelSub.setText(line);
            vRelBadge.setVisibility(isNewerVersion(tag, installedVersion) ? View.VISIBLE : View.GONE);
        } else {
            vRelSub.setText(releaseJson == null
                    ? activity.getString(STR_LOADING)
                    : activity.getString(STR_RELEASE_NONE, installedVersion));
            vRelBadge.setVisibility(View.GONE);
        }

        if (syncedAt == 0L) {
            vSync.setText(activity.getString(STR_SYNC_NEVER));
            vSync.setTextColor(palette.getQuiet());
        } else {
            String time = new SimpleDateFormat("HH:mm · dd/MM", Locale.US).format(new Date(syncedAt));
            vSync.setText("● " + activity.getString(STR_SYNC_AT, time));
            vSync.setTextColor(C_OK);
        }
    }

    private static void setChip(TextView tv, String text) {
        tv.setText(tv.getTag() + " " + text);
    }

    private static String formatRepoLine(JSONObject r, String fallback) {
        if (r == null || !r.has("full_name")) return fallback;
        StringBuilder sb = new StringBuilder();
        sb.append("★ ").append(r.optInt("stargazers_count"))
                .append("  ·  fork ").append(r.optInt("forks_count"));
        JSONObject lic = r.optJSONObject("license");
        if (lic != null) {
            String spdx = lic.optString("spdx_id", "");
            if (!spdx.isEmpty() && !"NOASSERTION".equals(spdx) && !"null".equals(spdx)) {
                sb.append("  ·  ").append(spdx);
            }
        }
        return sb.toString();
    }

    private String formatShortDate(String iso) {
        if (iso == null || iso.isEmpty()) return "";
        try {
            SimpleDateFormat in = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US);
            in.setTimeZone(TimeZone.getTimeZone("UTC"));
            Date d = in.parse(iso);
            if (d == null) return "";
            Locale loc = currentLocale();
            String pattern = "zh".equals(loc.getLanguage()) ? "yyyy/M/d" : "dd/MM/yyyy";
            return new SimpleDateFormat(pattern, loc).format(d);
        } catch (Exception ignored) {
            return "";
        }
    }

    static boolean isNewerVersion(String remoteTag, String installed) {
        int[] a = parseVersion(remoteTag);
        int[] b = parseVersion(installed);
        int len = Math.max(a.length, b.length);
        for (int i = 0; i < len; i++) {
            int x = i < a.length ? a[i] : 0;
            int y = i < b.length ? b[i] : 0;
            if (x != y) return x > y;
        }
        return false;
    }

    private static int[] parseVersion(String raw) {
        if (raw == null) return new int[0];
        String base = raw.replaceFirst("(?i)-os\\d+.*$", "");
        String cleaned = base.replaceAll("[^0-9.]", "");
        if (cleaned.isEmpty()) return new int[0];
        String[] parts = cleaned.split("\\.");
        int[] out = new int[parts.length];
        for (int i = 0; i < parts.length; i++) {
            try {
                out[i] = Integer.parseInt(parts[i]);
            } catch (NumberFormatException ignored) {
                out[i] = 0;
            }
        }
        return out;
    }

    private void openUrl(String url) {
        try {
            activity.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
        } catch (Exception ignored) {
            Toast.makeText(activity.getApplicationContext(),
                    activity.getString(STR_BROWSER_FAIL), Toast.LENGTH_SHORT).show();
        }
    }

    private Locale currentLocale() {
        Locale loc = activity.getResources().getConfiguration().getLocales().get(0);
        return loc != null ? loc : Locale.getDefault();
    }

    private TextView label(String text, float sp, int color, boolean medium) {
        TextView tv = new TextView(activity);
        tv.setText(text);
        tv.setTextSize(sp);
        tv.setTextColor(color);
        if (medium) {
            tv.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        }
        return tv;
    }

    private GradientDrawable roundRect(int color, int radiusDp) {
        GradientDrawable d = new GradientDrawable();
        d.setCornerRadius(dp(radiusDp));
        d.setColor(color);
        return d;
    }

    private RippleDrawable rippleRound(int bgColor, int radiusDp) {
        GradientDrawable content = roundRect(bgColor, radiusDp);
        GradientDrawable mask = roundRect(0xFFFFFFFF, radiusDp);
        int ripple = (palette.getQuiet() & 0x00FFFFFF) | 0x22000000;
        return new RippleDrawable(ColorStateList.valueOf(ripple), bgColor == 0 ? null : content, mask);
    }

    private static int softColor(int color) {
        return (color & 0x00FFFFFF) | 0x26000000;
    }

    private int dp(int value) {
        return Math.round(value * activity.getResources().getDisplayMetrics().density);
    }
}
