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
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;
import java.util.WeakHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Real-time Authors, Avatars, and GitHub Source cards for OriginGenie (OriginOS 6 port).
 *
 * Credits both:
 *   - huyzxr (OriginOS 6 port, Force Stop Launcher, 4-language UI & live GitHub sync)
 *   - proshiv85-byte / rDev (original OriginGenie creator for OriginOS 7)
 *
 * Fetches live profiles, avatars, repository stats, and latest release directly from the
 * GitHub REST API using ETag conditional requests (304 Not Modified does not consume rate limit),
 * auto-refreshes every 5 minutes and on onStart(), and caches JSON + avatars on disk for instant
 * offline rendering.
 */
public final class AuthorGitHub {

    static final String OWNER = "huyzxr";
    static final String REPO = "OriginGenie-OS6";
    static final String ORIG_OWNER = "proshiv85-byte";
    static final String ORIG_REPO = "OriginGenie";
    static final String SMOOTH_REPO = "SmoothOrigin";

    private static final String PROFILE_URL = "https://github.com/" + OWNER;
    private static final String REPO_URL = "https://github.com/" + OWNER + "/" + REPO;
    private static final String ORIG_PROFILE_URL = "https://github.com/" + ORIG_OWNER;
    private static final String ORIG_REPO_URL = "https://github.com/" + ORIG_OWNER + "/" + ORIG_REPO;
    private static final String RELEASES_URL = REPO_URL + "/releases";
    private static final String SMOOTH_RELEASES_URL = "https://github.com/" + OWNER + "/" + SMOOTH_REPO + "/releases/latest";
    private static final String WEBSITE_URL = "https://" + OWNER + ".github.io/" + REPO + "/";

    private static final long PERIOD_MS = 5 * 60 * 1000L;
    private static final int[] BRAND_PORT = {0xFF2D6BFF, 0xFF6A45FF, 0xFFB43CF0};
    private static final int[] BRAND_ORIG = {0xFF0EA5E9, 0xFF2563EB, 0xFF4F46E5};
    private static final int C_OK = 0xFF30B058;
    private static final int C_TEAL = 0xFF0EA5E9;
    private static final int C_AMBER = 0xFFF59E0B;
    private static final int C_PURPLE = 0xFF8E5CFF;

    // Pinned in res/values/public.xml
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
    private static final int STR_ROLE_PORT = 0x7f04002d;
    private static final int STR_ROLE_ORIG = 0x7f04002e;
    private static final int STR_ORIG_REPO = 0x7f04002f;
    private static final int STR_UPD_TAP_HINT = 0x7f04003a;
    private static final int STR_SMOOTH_TITLE = 0x7f04003b;
    private static final int STR_SMOOTH_SUB = 0x7f04003c;

    private static final WeakHashMap<Activity, AuthorGitHub> INSTANCES = new WeakHashMap<>();

    private static final class AuthorSlot {
        final String login;
        final String profileUrl;
        final String cacheKey;
        final int roleResId;
        final int[] bannerColors;
        final File avatarFile;

        JSONObject userJson;
        Bitmap avatarBitmap;

        ImageView vAvatar;
        TextView vInitial;
        TextView vName;
        TextView vBio;
        TextView vRepos;
        TextView vFollowers;
        TextView vFollowing;

        AuthorSlot(String login, String profileUrl, String cacheKey, int roleResId,
                   int[] bannerColors, File filesDir) {
            this.login = login;
            this.profileUrl = profileUrl;
            this.cacheKey = cacheKey;
            this.roleResId = roleResId;
            this.bannerColors = bannerColors;
            this.avatarFile = new File(filesDir, "gh_avatar_" + cacheKey + ".png");
        }
    }

    private final Activity activity;
    private final Palette palette;
    private final SharedPreferences prefs;
    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final String installedVersion;

    private final AuthorSlot portAuthor;
    private final AuthorSlot origAuthor;

    private JSONObject repoJson;
    private JSONObject origRepoJson;
    private JSONObject releaseJson;
    private JSONObject smoothReleaseJson;
    private long syncedAt;
    private boolean running;
    private boolean fetching;

    private TextView vRepoSub;
    private TextView vOrigRepoSub;
    private TextView vRelSub;
    private TextView vRelBadge;
    private TextView vSmoothSub;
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

        String ver = "1.8.4-os56";
        try {
            String vn = activity.getPackageManager()
                    .getPackageInfo(activity.getPackageName(), 0).versionName;
            if (vn != null && !vn.isEmpty()) ver = vn;
        } catch (Exception ignored) {
        }
        this.installedVersion = ver;

        File filesDir = activity.getFilesDir();
        this.portAuthor = new AuthorSlot(OWNER, PROFILE_URL, "user", STR_ROLE_PORT, BRAND_PORT, filesDir);
        this.origAuthor = new AuthorSlot(ORIG_OWNER, ORIG_PROFILE_URL, "orig_user", STR_ROLE_ORIG, BRAND_ORIG, filesDir);

        loadSlotCache(portAuthor);
        loadSlotCache(origAuthor);
        this.repoJson = readCache("repo");
        this.origRepoJson = readCache("orig_repo");
        this.releaseJson = readCache("release");
        this.smoothReleaseJson = readCache("smooth_release");
        this.syncedAt = prefs.getLong("synced_at", 0L);
    }

    private void loadSlotCache(AuthorSlot slot) {
        slot.userJson = readCache(slot.cacheKey);
        if (slot.avatarFile.exists()) {
            slot.avatarBitmap = BitmapFactory.decodeFile(slot.avatarFile.getPath());
        }
    }

    /** Called from SettingsActivity.content() to attach Authors + GitHub Source cards. */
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
        InAppUpdater.resumePendingInstallIfPermitted(act);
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
            JSONObject uPort = fetchJson(portAuthor.cacheKey, "https://api.github.com/users/" + OWNER);
            JSONObject uOrig = fetchJson(origAuthor.cacheKey, "https://api.github.com/users/" + ORIG_OWNER);
            JSONObject rPort = fetchJson("repo", "https://api.github.com/repos/" + OWNER + "/" + REPO);
            JSONObject rOrig = fetchJson("orig_repo", "https://api.github.com/repos/" + ORIG_OWNER + "/" + ORIG_REPO);
            JSONObject rel = fetchJson("release", "https://api.github.com/repos/" + OWNER + "/" + REPO + "/releases/latest");
            JSONObject smoothRel = fetchJson("smooth_release", "https://api.github.com/repos/" + OWNER + "/" + SMOOTH_REPO + "/releases/latest");
            Bitmap avPort = fetchSlotAvatar(portAuthor, uPort);
            Bitmap avOrig = fetchSlotAvatar(origAuthor, uOrig);

            final boolean ok = (uPort != null && uPort.has("login"))
                    || (uOrig != null && uOrig.has("login"));
            main.post(() -> {
                fetching = false;
                if (activity.isDestroyed()) return;
                if (uPort != null) portAuthor.userJson = uPort;
                if (uOrig != null) origAuthor.userJson = uOrig;
                if (avPort != null) portAuthor.avatarBitmap = avPort;
                if (avOrig != null) origAuthor.avatarBitmap = avOrig;
                if (rPort != null) repoJson = rPort;
                if (rOrig != null) origRepoJson = rOrig;
                if (rel != null) releaseJson = rel;
                if (smoothRel != null) smoothReleaseJson = smoothRel;
                if (ok) {
                    syncedAt = System.currentTimeMillis();
                    prefs.edit().putLong("synced_at", syncedAt).apply();
                }
                render();
            });
        });
    }

    private Bitmap fetchSlotAvatar(AuthorSlot slot, JSONObject userJson) {
        if (userJson == null) return null;
        String avUrl = userJson.optString("avatar_url", "");
        if (avUrl.isEmpty() || "null".equals(avUrl)) return null;
        return fetchAvatar(slot.cacheKey + "_avatar_etag", slot.avatarFile,
                avUrl + (avUrl.contains("?") ? "&" : "?") + "s=240");
    }

    private HttpURLConnection openConnection(String url, String etag) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) URI.create(url).toURL().openConnection();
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

    private Bitmap fetchAvatar(String etagKey, File file, String url) {
        HttpURLConnection conn = null;
        try {
            String etag = file.exists() ? prefs.getString(etagKey, null) : null;
            conn = openConnection(url, etag);
            int code = conn.getResponseCode();
            if (code == 200) {
                byte[] data = readBytes(conn.getInputStream());
                Bitmap bmp = BitmapFactory.decodeByteArray(data, 0, data.length);
                if (bmp != null) {
                    try (FileOutputStream fos = new FileOutputStream(file)) {
                        fos.write(data);
                    }
                    prefs.edit().putString(etagKey, conn.getHeaderField("ETag")).apply();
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
        container.addView(buildAuthorCard(portAuthor, true));
        container.addView(buildAuthorCard(origAuthor, false));
        container.addView(buildSourceCard());
        render();
    }

    private View buildAuthorCard(AuthorSlot slot, boolean isFirst) {
        LinearLayout card = new LinearLayout(activity);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(roundRect(palette.getGroup(), 24));
        card.setOutlineProvider(ViewOutlineProvider.BACKGROUND);
        card.setClipToOutline(true);
        card.setClipChildren(false);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        clp.topMargin = isFirst ? dp(8) : 0;
        clp.bottomMargin = dp(12);
        card.setLayoutParams(clp);

        // Gradient banner with role label
        FrameLayout banner = new FrameLayout(activity);
        banner.setBackground(new GradientDrawable(GradientDrawable.Orientation.TL_BR, slot.bannerColors));
        Locale loc = currentLocale();
        TextView tag = label(activity.getString(slot.roleResId).toUpperCase(loc), 11f, 0xE6FFFFFF, true);
        tag.setLetterSpacing(0.10f);
        FrameLayout.LayoutParams tp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.TOP | Gravity.END);
        tp.setMargins(0, dp(12), dp(16), 0);
        banner.addView(tag, tp);
        card.addView(banner, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(68)));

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
        GradientDrawable oval = new GradientDrawable(GradientDrawable.Orientation.TL_BR, slot.bannerColors);
        oval.setShape(GradientDrawable.OVAL);
        inner.setBackground(oval);
        inner.setOutlineProvider(ViewOutlineProvider.BACKGROUND);
        inner.setClipToOutline(true);

        slot.vInitial = label(slot.login.substring(0, 1).toUpperCase(Locale.US), 26f, 0xFFFFFFFF, true);
        slot.vInitial.setGravity(Gravity.CENTER);
        inner.addView(slot.vInitial, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        slot.vAvatar = new ImageView(activity);
        slot.vAvatar.setScaleType(ImageView.ScaleType.CENTER_CROP);
        inner.addView(slot.vAvatar, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        ring.addView(inner, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        LinearLayout.LayoutParams avParams = new LinearLayout.LayoutParams(dp(80), dp(80));
        avParams.topMargin = -dp(40);
        top.addView(ring, avParams);
        top.addView(new View(activity), new LinearLayout.LayoutParams(0, 1, 1f));

        int accent = palette.getAccent();
        TextView btn = label(activity.getString(STR_VIEW_GH) + "  ↗", 13f, accent, true);
        btn.setBackground(rippleRound(softColor(accent), 16));
        btn.setPadding(dp(14), dp(8), dp(14), dp(8));
        btn.setOnClickListener(v -> openUrl(slot.profileUrl));
        LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        bp.topMargin = dp(10);
        top.addView(btn, bp);
        body.addView(top);

        slot.vName = label(slot.login, 19f, palette.getText(), true);
        slot.vName.setPadding(0, dp(8), 0, 0);
        TextView loginView = label("@" + slot.login, 14f, palette.getQuiet(), false);
        slot.vBio = label("", 14f, palette.getText(), false);
        slot.vBio.setPadding(0, dp(6), 0, 0);
        slot.vBio.setLineSpacing(0f, 1.15f);
        body.addView(slot.vName);
        body.addView(loginView);
        body.addView(slot.vBio);

        HorizontalScrollView hs = new HorizontalScrollView(activity);
        hs.setHorizontalScrollBarEnabled(false);
        hs.setOverScrollMode(View.OVER_SCROLL_NEVER);
        LinearLayout chips = new LinearLayout(activity);
        chips.setOrientation(LinearLayout.HORIZONTAL);
        slot.vRepos = createChip(chips, "📁");
        slot.vFollowers = createChip(chips, "👥");
        slot.vFollowing = createChip(chips, "➕");
        hs.addView(chips);
        LinearLayout.LayoutParams hp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        hp.topMargin = dp(10);
        body.addView(hs, hp);

        card.setOnClickListener(v -> openUrl(slot.profileUrl));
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

        vRepoSub = addLinkRow(card, "📦", palette.getAccent(), activity.getString(STR_REPO), REPO_URL, false, false, null);
        vOrigRepoSub = addLinkRow(card, "🌱", C_TEAL, activity.getString(STR_ORIG_REPO), ORIG_REPO_URL, true, false, null);
        vRelSub = addLinkRow(card, "🏷️", C_OK, activity.getString(STR_RELEASES), RELEASES_URL, true, true, null);
        vSmoothSub = addLinkRow(card, "✨", C_AMBER, activity.getString(STR_SMOOTH_TITLE), SMOOTH_RELEASES_URL, true, false,
                v -> {
                    if (InAppUpdater.findApkAsset(smoothReleaseJson) != null) {
                        InAppUpdater.showDialog(activity, palette, smoothReleaseJson, null,
                                activity.getString(STR_SMOOTH_TITLE));
                    } else {
                        openUrl(SMOOTH_RELEASES_URL);
                    }
                });
        TextView webSub = addLinkRow(card, "🌐", C_PURPLE, activity.getString(STR_WEBSITE), WEBSITE_URL, true, false, null);
        webSub.setText(OWNER + ".github.io/" + REPO);

        vSync = label("", 12f, palette.getQuiet(), false);
        vSync.setPadding(0, dp(10), 0, dp(2));
        vSync.setOnClickListener(v -> refreshNow());
        card.addView(vSync);
        return card;
    }

    private TextView addLinkRow(LinearLayout card, String icon, int color, String title,
                                String url, boolean divider, boolean withReleaseBadge,
                                View.OnClickListener customClick) {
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
        row.setOnClickListener(customClick != null ? customClick : v -> {
            if (withReleaseBadge && hasDirectApkUpdate()) {
                InAppUpdater.showDialog(activity, palette, releaseJson, installedVersion);
            } else {
                openUrl(url);
            }
        });
        card.addView(row);
        return sub;
    }

    private boolean hasDirectApkUpdate() {
        if (releaseJson == null || !releaseJson.has("tag_name")) return false;
        String tag = releaseJson.optString("tag_name", "");
        return isNewerVersion(tag, installedVersion) && InAppUpdater.findApkAsset(releaseJson) != null;
    }

    private void render() {
        renderSlot(portAuthor);
        renderSlot(origAuthor);
        if (vRepoSub == null) return;

        vRepoSub.setText(formatRepoLine(repoJson, OWNER + "/" + REPO));
        vOrigRepoSub.setText(formatRepoLine(origRepoJson, ORIG_OWNER + "/" + ORIG_REPO));

        if (releaseJson != null && releaseJson.has("tag_name")) {
            String tag = releaseJson.optString("tag_name", "");
            String date = formatShortDate(releaseJson.optString("published_at", ""));
            boolean newer = isNewerVersion(tag, installedVersion);
            String line = activity.getString(STR_RELEASE_LINE, tag, date, installedVersion)
                    .replace(" ·  · ", " · ");
            if (newer && InAppUpdater.findApkAsset(releaseJson) != null) {
                line = line + " · " + activity.getString(STR_UPD_TAP_HINT);
            }
            vRelSub.setText(line);
            vRelBadge.setVisibility(newer ? View.VISIBLE : View.GONE);
        } else {
            vRelSub.setText(releaseJson == null
                    ? activity.getString(STR_LOADING)
                    : activity.getString(STR_RELEASE_NONE, installedVersion));
            vRelBadge.setVisibility(View.GONE);
        }

        if (vSmoothSub != null) {
            InAppUpdater.ApkAsset smoothAsset = InAppUpdater.findApkAsset(smoothReleaseJson);
            if (smoothAsset != null) {
                String sizePart = smoothAsset.size > 0 ? " · " + InAppUpdater.formatBytes(smoothAsset.size) : "";
                vSmoothSub.setText(smoothAsset.tag + sizePart + " · " + activity.getString(STR_SMOOTH_SUB));
            } else {
                vSmoothSub.setText(activity.getString(STR_SMOOTH_SUB));
            }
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

    private void renderSlot(AuthorSlot slot) {
        if (slot.vName == null) return;
        if (slot.avatarBitmap != null) {
            slot.vAvatar.setImageBitmap(slot.avatarBitmap);
            slot.vInitial.setVisibility(View.GONE);
        }
        if (slot.userJson != null && slot.userJson.has("login")) {
            String name = slot.userJson.optString("name", "").trim();
            slot.vName.setText(name.isEmpty() || "null".equals(name) ? slot.login : name);
            String bio = slot.userJson.optString("bio", "").trim();
            if ("null".equals(bio)) bio = "";
            slot.vBio.setText(bio);
            slot.vBio.setVisibility(bio.isEmpty() ? View.GONE : View.VISIBLE);
            setChip(slot.vRepos, activity.getString(STR_REPOS_COUNT, slot.userJson.optInt("public_repos")));
            setChip(slot.vFollowers, activity.getString(STR_FOLLOWERS_COUNT, slot.userJson.optInt("followers")));
            setChip(slot.vFollowing, activity.getString(STR_FOLLOWING_COUNT, slot.userJson.optInt("following")));
            slot.vFollowers.setVisibility(View.VISIBLE);
            slot.vFollowing.setVisibility(View.VISIBLE);
        } else {
            slot.vName.setText(slot.login);
            slot.vBio.setVisibility(View.GONE);
            setChip(slot.vRepos, activity.getString(STR_LOADING));
            slot.vFollowers.setVisibility(View.GONE);
            slot.vFollowing.setVisibility(View.GONE);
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
        // A trial build ("3.0.0-thu1") comes before the release with the same number.
        return installed != null && installed.contains("-thu") && a.length > 0;
    }

    private static int[] parseVersion(String raw) {
        if (raw == null) return new int[0];
        String base = raw.replaceFirst("-.*$", "");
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
