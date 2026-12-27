package io.github.genie.originos;

import android.app.Activity;
import android.app.Dialog;
import android.content.ClipData;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * In-app GitHub Release updater for OriginGenie.
 *
 * Streams the official APK directly from GitHub Releases over HTTPS (verifying allowed GitHub
 * hosts across every redirect and checking ZIP/APK magic bytes + file size), caches it under
 * {@code <cacheDir>/updates/}, handles Android's {@code REQUEST_INSTALL_PACKAGES} permission
 * seamlessly, and launches Android's native PackageInstaller via {@link UpdateFileProvider}.
 */
public final class InAppUpdater {

    // Pinned in res/values/public.xml
    private static final int STR_UPD_TITLE = 0x7f040030;
    private static final int STR_UPD_INSTALL = 0x7f040031;
    private static final int STR_UPD_INSTALL_NOW = 0x7f040032;
    private static final int STR_UPD_DOWNLOADING = 0x7f040033;
    private static final int STR_UPD_DOWNLOADING_INDET = 0x7f040034;
    private static final int STR_UPD_PERM_NEEDED = 0x7f040035;
    private static final int STR_UPD_FAILED = 0x7f040036;
    private static final int STR_UPD_CANCEL = 0x7f040037;
    private static final int STR_UPD_CLOSE = 0x7f040038;
    private static final int STR_UPD_NO_NOTES = 0x7f040039;
    private static final int STR_VIEW_GH = 0x7f04001e;
    private static final int STR_BROWSER_FAIL = 0x7f04002c;

    private static final int C_OK = 0xFF30B058;
    private static final int MAX_REDIRECTS = 6;
    private static volatile File pendingInstallApk;

    static final class ApkAsset {
        final String tag;
        final String name;
        final String downloadUrl;
        final String htmlUrl;
        final String notes;
        final long size;

        ApkAsset(String tag, String name, String downloadUrl, String htmlUrl, String notes, long size) {
            this.tag = tag;
            this.name = name;
            this.downloadUrl = downloadUrl;
            this.htmlUrl = htmlUrl;
            this.notes = notes;
            this.size = size;
        }
    }

    private InAppUpdater() {}

    /** Extracts the primary .apk asset from a GitHub Release JSON object, or null if absent. */
    static ApkAsset findApkAsset(JSONObject releaseJson) {
        if (releaseJson == null) return null;
        String tag = releaseJson.optString("tag_name", "").trim();
        if (tag.isEmpty()) return null;
        String htmlUrl = releaseJson.optString("html_url",
                "https://github.com/" + AuthorGitHub.OWNER + "/" + AuthorGitHub.REPO + "/releases");
        String notes = releaseJson.optString("body", "");
        JSONArray assets = releaseJson.optJSONArray("assets");
        if (assets == null) return null;
        for (int i = 0; i < assets.length(); i++) {
            JSONObject a = assets.optJSONObject(i);
            if (a == null) continue;
            String name = a.optString("name", "");
            String url = a.optString("browser_download_url", "");
            long size = a.optLong("size", -1L);
            if (name.endsWith(".apk") && isAllowedDownloadUrl(url)) {
                return new ApkAsset(tag, sanitizeFilename(name), url, htmlUrl, notes, size);
            }
        }
        return null;
    }

    /** Called from Activity.onStart() so returning from Android's Unknown Sources setting installs immediately. */
    public static void resumePendingInstallIfPermitted(Activity activity) {
        File apk = pendingInstallApk;
        if (apk == null || activity == null || activity.isDestroyed() || activity.isFinishing()) {
            return;
        }
        if (!apk.isFile()) {
            pendingInstallApk = null;
            return;
        }
        if (activity.getPackageManager().canRequestPackageInstalls()) {
            pendingInstallApk = null;
            launchInstaller(activity, apk);
        }
    }

    /** Shows the native OriginOS-styled update dialog with live in-app download & install. */
    public static void showDialog(Activity activity, Palette palette, JSONObject releaseJson, String installedVersion) {
        showDialog(activity, palette, releaseJson, installedVersion, null);
    }

    /** Shows the download & install dialog for either a self-update or a companion GitHub Release APK. */
    public static void showDialog(Activity activity, Palette palette, JSONObject releaseJson,
                                  String installedVersion, String customTitle) {
        String fallbackUrl = (releaseJson != null && !releaseJson.optString("html_url", "").isEmpty())
                ? releaseJson.optString("html_url")
                : "https://github.com/" + AuthorGitHub.OWNER + "/" + AuthorGitHub.REPO + "/releases";
        ApkAsset asset = findApkAsset(releaseJson);
        if (asset == null) {
            openBrowser(activity, fallbackUrl);
            return;
        }

        final Handler main = new Handler(Looper.getMainLooper());
        final AtomicBoolean cancelled = new AtomicBoolean(false);
        final AtomicBoolean downloading = new AtomicBoolean(false);
        final File targetFile = new File(UpdateFileProvider.updatesDir(activity), asset.name);
        final boolean alreadyCached = isValidCachedApk(targetFile, asset.size);

        Dialog dialog = new Dialog(activity);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);

        LinearLayout root = new LinearLayout(activity);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackground(roundRect(activity, palette.getGroup(), 26));
        root.setPadding(dp(activity, 20), dp(activity, 20), dp(activity, 20), dp(activity, 18));

        // Top badge + version comparison row
        LinearLayout topRow = new LinearLayout(activity);
        topRow.setOrientation(LinearLayout.HORIZONTAL);
        topRow.setGravity(Gravity.CENTER_VERTICAL);

        TextView pill = label(activity, asset.tag, 12f, 0xFFFFFFFF, true);
        pill.setBackground(roundRect(activity, C_OK, 10));
        pill.setPadding(dp(activity, 9), dp(activity, 3), dp(activity, 9), dp(activity, 3));
        topRow.addView(pill);

        String metaText;
        if (installedVersion != null && !installedVersion.isEmpty()) {
            metaText = "  " + installedVersion + "  →  " + asset.tag
                    + (asset.size > 0 ? "  ·  " + formatBytes(asset.size) : "");
        } else {
            metaText = asset.size > 0 ? "  " + formatBytes(asset.size) : "";
        }
        TextView meta = label(activity, metaText, 12.5f, palette.getQuiet(), false);
        topRow.addView(meta);
        root.addView(topRow);

        String heading = (customTitle != null && !customTitle.isEmpty())
                ? customTitle
                : activity.getString(STR_UPD_TITLE);
        TextView title = label(activity, heading, 19f, palette.getText(), true);
        title.setPadding(0, dp(activity, 10), 0, dp(activity, 4));
        root.addView(title);

        TextView fileLine = label(activity, asset.name, 12.5f, palette.getQuiet(), false);
        fileLine.setPadding(0, 0, 0, dp(activity, 10));
        root.addView(fileLine);

        // Release notes box
        ScrollView notesScroll = new ScrollView(activity);
        int noteBg = palette.getDark() ? 0xFF1F1F26 : 0xFFF3F4F8;
        notesScroll.setBackground(roundRect(activity, noteBg, 16));
        notesScroll.setPadding(dp(activity, 13), dp(activity, 11), dp(activity, 13), dp(activity, 11));
        String cleanedNotes = cleanReleaseNotes(asset.notes);
        if (cleanedNotes.isEmpty()) {
            cleanedNotes = activity.getString(STR_UPD_NO_NOTES);
        }
        TextView notesView = label(activity, cleanedNotes, 13f, palette.getText(), false);
        notesView.setLineSpacing(0f, 1.25f);
        notesScroll.addView(notesView);
        LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(activity, 170));
        sp.bottomMargin = dp(activity, 14);
        root.addView(notesScroll, sp);

        // Progress block (hidden until download starts)
        LinearLayout progBox = new LinearLayout(activity);
        progBox.setOrientation(LinearLayout.VERTICAL);
        progBox.setVisibility(View.GONE);
        LinearLayout.LayoutParams pbp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        pbp.bottomMargin = dp(activity, 12);
        progBox.setLayoutParams(pbp);

        ProgressBar bar = new ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal);
        bar.setMax(100);
        bar.setProgressTintList(ColorStateList.valueOf(palette.getAccent()));
        bar.setProgressBackgroundTintList(ColorStateList.valueOf(palette.getLine()));
        progBox.addView(bar, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        TextView statusTv = label(activity, "", 12.5f, palette.getQuiet(), false);
        statusTv.setPadding(0, dp(activity, 4), 0, 0);
        progBox.addView(statusTv);
        root.addView(progBox);

        // Action buttons
        int accent = palette.getAccent();
        TextView primaryBtn = label(activity,
                activity.getString(alreadyCached ? STR_UPD_INSTALL_NOW : STR_UPD_INSTALL),
                15f, 0xFFFFFFFF, true);
        primaryBtn.setGravity(Gravity.CENTER);
        primaryBtn.setBackground(rippleRound(activity, accent, 16, 0x33FFFFFF));
        primaryBtn.setPadding(dp(activity, 16), dp(activity, 13), dp(activity, 16), dp(activity, 13));
        LinearLayout.LayoutParams btn1Lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        btn1Lp.bottomMargin = dp(activity, 8);
        root.addView(primaryBtn, btn1Lp);

        LinearLayout secRow = new LinearLayout(activity);
        secRow.setOrientation(LinearLayout.HORIZONTAL);
        int softBg = palette.getDark() ? 0xFF282830 : 0xFFECEEF4;

        TextView ghBtn = label(activity, activity.getString(STR_VIEW_GH) + " ↗", 13.5f, palette.getText(), true);
        ghBtn.setGravity(Gravity.CENTER);
        ghBtn.setBackground(rippleRound(activity, softBg, 14, 0x22000000));
        ghBtn.setPadding(dp(activity, 12), dp(activity, 11), dp(activity, 12), dp(activity, 11));
        LinearLayout.LayoutParams half1 = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        half1.setMarginEnd(dp(activity, 8));
        secRow.addView(ghBtn, half1);

        TextView closeBtn = label(activity, activity.getString(STR_UPD_CLOSE), 13.5f, palette.getQuiet(), true);
        closeBtn.setGravity(Gravity.CENTER);
        closeBtn.setBackground(rippleRound(activity, softBg, 14, 0x22000000));
        closeBtn.setPadding(dp(activity, 12), dp(activity, 11), dp(activity, 12), dp(activity, 11));
        secRow.addView(closeBtn, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        root.addView(secRow);

        ghBtn.setOnClickListener(v -> openBrowser(activity, asset.htmlUrl));
        closeBtn.setOnClickListener(v -> {
            cancelled.set(true);
            dialog.dismiss();
        });
        dialog.setOnCancelListener(d -> cancelled.set(true));

        primaryBtn.setOnClickListener(v -> {
            if (downloading.get()) return;
            if (isValidCachedApk(targetFile, asset.size)) {
                dialog.dismiss();
                requestInstallOrGrant(activity, targetFile);
                return;
            }
            downloading.set(true);
            cancelled.set(false);
            primaryBtn.setEnabled(false);
            primaryBtn.setAlpha(0.55f);
            closeBtn.setText(activity.getString(STR_UPD_CANCEL));
            progBox.setVisibility(View.VISIBLE);
            bar.setIndeterminate(asset.size <= 0);
            bar.setProgress(0);
            statusTv.setTextColor(palette.getQuiet());
            statusTv.setText(activity.getString(STR_UPD_DOWNLOADING_INDET, "0 KB"));

            Thread t = new Thread(() -> {
                try {
                    downloadApk(activity, asset, targetFile, cancelled, (done, total) -> main.post(() -> {
                        if (!dialog.isShowing() || activity.isDestroyed()) return;
                        if (total > 0) {
                            int pct = (int) Math.min(100L, (done * 100L) / total);
                            bar.setIndeterminate(false);
                            bar.setProgress(pct);
                            statusTv.setText(activity.getString(
                                    STR_UPD_DOWNLOADING, pct, formatBytes(done), formatBytes(total)));
                        } else {
                            bar.setIndeterminate(true);
                            statusTv.setText(activity.getString(STR_UPD_DOWNLOADING_INDET, formatBytes(done)));
                        }
                    }));
                    main.post(() -> {
                        downloading.set(false);
                        if (cancelled.get() || activity.isDestroyed() || activity.isFinishing()) return;
                        dialog.dismiss();
                        requestInstallOrGrant(activity, targetFile);
                    });
                } catch (Throwable err) {
                    main.post(() -> {
                        downloading.set(false);
                        if (cancelled.get() || !dialog.isShowing() || activity.isDestroyed()) return;
                        primaryBtn.setEnabled(true);
                        primaryBtn.setAlpha(1.0f);
                        primaryBtn.setText(activity.getString(STR_UPD_INSTALL));
                        closeBtn.setText(activity.getString(STR_UPD_CLOSE));
                        bar.setIndeterminate(false);
                        statusTv.setTextColor(0xFFE03E3E);
                        String msg = err.getMessage();
                        if (msg == null || msg.isEmpty()) msg = err.getClass().getSimpleName();
                        statusTv.setText(activity.getString(STR_UPD_FAILED, msg));
                    });
                }
            }, "genie-updater");
            t.start();
        });

        dialog.setContentView(root);
        Window w = dialog.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new ColorDrawable(0x00000000));
            int screenW = activity.getResources().getDisplayMetrics().widthPixels;
            int width = Math.min(screenW - dp(activity, 32), dp(activity, 420));
            w.setLayout(width, WindowManager.LayoutParams.WRAP_CONTENT);
            w.setGravity(Gravity.CENTER);
        }
        dialog.show();
    }

    private interface ProgressSink {
        void onProgress(long downloaded, long total);
    }

    private static void downloadApk(
            Activity activity, ApkAsset asset, File targetFile, AtomicBoolean cancelled, ProgressSink sink)
            throws IOException {
        File dir = UpdateFileProvider.updatesDir(activity);
        File partFile = new File(dir, asset.name + ".part");
        //noinspection ResultOfMethodCallIgnored
        partFile.delete();

        HttpURLConnection conn = openWithRedirects(asset.downloadUrl);
        try {
            int code = conn.getResponseCode();
            if (code != 200) {
                throw new IOException("HTTP " + code);
            }
            long total = conn.getContentLengthLong();
            if (total <= 0) total = asset.size;

            long downloaded = 0L;
            long lastNotify = 0L;
            byte[] buf = new byte[32 * 1024];
            try (InputStream in = conn.getInputStream();
                 FileOutputStream out = new FileOutputStream(partFile)) {
                int n;
                while ((n = in.read(buf)) >= 0) {
                    if (cancelled.get()) {
                        throw new IOException("Cancelled");
                    }
                    out.write(buf, 0, n);
                    downloaded += n;
                    long now = System.currentTimeMillis();
                    if (now - lastNotify >= 120L || (total > 0 && downloaded >= total)) {
                        lastNotify = now;
                        sink.onProgress(downloaded, total);
                    }
                }
                out.flush();
            }

            if (cancelled.get()) {
                throw new IOException("Cancelled");
            }
            if (!hasZipMagic(partFile)) {
                throw new IOException("Invalid APK file");
            }
            if (asset.size > 0 && partFile.length() != asset.size) {
                throw new IOException("Incomplete download");
            }
            if (targetFile.exists()) {
                //noinspection ResultOfMethodCallIgnored
                targetFile.delete();
            }
            if (!partFile.renameTo(targetFile)) {
                throw new IOException("Cannot save APK");
            }
            cleanupOldFiles(dir, targetFile.getName());
        } catch (IOException e) {
            //noinspection ResultOfMethodCallIgnored
            partFile.delete();
            throw e;
        } finally {
            conn.disconnect();
        }
    }

    private static HttpURLConnection openWithRedirects(String startUrl) throws IOException {
        String current = startUrl;
        for (int hops = 0; hops <= MAX_REDIRECTS; hops++) {
            if (!isAllowedDownloadUrl(current)) {
                throw new IOException("Blocked untrusted host");
            }
            HttpURLConnection conn = (HttpURLConnection) URI.create(current).toURL().openConnection();
            conn.setInstanceFollowRedirects(false);
            conn.setConnectTimeout(12000);
            conn.setReadTimeout(25000);
            conn.setRequestProperty("User-Agent", "OriginGenie-OS6");
            conn.setRequestProperty("Accept", "application/octet-stream");
            int code = conn.getResponseCode();
            if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                String loc = conn.getHeaderField("Location");
                conn.disconnect();
                if (loc == null || loc.isEmpty()) {
                    throw new IOException("Empty redirect");
                }
                current = URI.create(current).resolve(loc).toString();
                continue;
            }
            return conn;
        }
        throw new IOException("Too many redirects");
    }

    private static void requestInstallOrGrant(Activity activity, File apkFile) {
        if (!activity.getPackageManager().canRequestPackageInstalls()) {
            pendingInstallApk = apkFile;
            Toast.makeText(activity.getApplicationContext(),
                    activity.getString(STR_UPD_PERM_NEEDED), Toast.LENGTH_LONG).show();
            try {
                Intent perm = new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:" + activity.getPackageName()));
                activity.startActivity(perm);
            } catch (Exception e) {
                Toast.makeText(activity.getApplicationContext(),
                        activity.getString(STR_UPD_FAILED, e.getMessage()), Toast.LENGTH_LONG).show();
            }
            return;
        }
        pendingInstallApk = null;
        launchInstaller(activity, apkFile);
    }

    private static void launchInstaller(Activity activity, File apkFile) {
        try {
            Uri uri = UpdateFileProvider.uriForFile(apkFile);
            Intent intent = new Intent(Intent.ACTION_VIEW);
            intent.setDataAndType(uri, UpdateFileProvider.APK_MIME);
            intent.setClipData(ClipData.newRawUri(null, uri));
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
            activity.startActivity(intent);
        } catch (Exception e) {
            Toast.makeText(activity.getApplicationContext(),
                    activity.getString(STR_UPD_FAILED, e.getMessage()), Toast.LENGTH_LONG).show();
        }
    }

    private static void cleanupOldFiles(File dir, String keepName) {
        File[] list = dir.listFiles();
        if (list == null) return;
        for (File f : list) {
            if (!f.getName().equals(keepName)) {
                //noinspection ResultOfMethodCallIgnored
                f.delete();
            }
        }
    }

    private static boolean isValidCachedApk(File file, long expectedSize) {
        if (file == null || !file.isFile() || file.length() < 1024L) return false;
        if (expectedSize > 0 && file.length() != expectedSize) return false;
        return hasZipMagic(file);
    }

    private static boolean hasZipMagic(File file) {
        byte[] hdr = new byte[4];
        try (FileInputStream in = new FileInputStream(file)) {
            return in.read(hdr) == 4
                    && hdr[0] == 0x50 && hdr[1] == 0x4B && hdr[2] == 0x03 && hdr[3] == 0x04;
        } catch (IOException ignored) {
            return false;
        }
    }

    static boolean isAllowedDownloadUrl(String url) {
        if (url == null || url.isEmpty()) return false;
        try {
            URI u = URI.create(url);
            if (!"https".equalsIgnoreCase(u.getScheme())) return false;
            String host = u.getHost();
            if (host == null) return false;
            String h = host.toLowerCase(Locale.US);
            return "github.com".equals(h)
                    || "objects.githubusercontent.com".equals(h)
                    || "release-assets.githubusercontent.com".equals(h)
                    || h.endsWith(".githubusercontent.com");
        } catch (Exception ignored) {
            return false;
        }
    }

    static String sanitizeFilename(String raw) {
        if (raw == null || raw.isEmpty()) return "OriginGenie-update.apk";
        String cleaned = raw.replaceAll("[^A-Za-z0-9._-]", "_").replace("..", "_");
        while (cleaned.startsWith(".")) cleaned = cleaned.substring(1);
        if (!cleaned.endsWith(".apk")) cleaned = cleaned + ".apk";
        return cleaned;
    }

    static String cleanReleaseNotes(String raw) {
        if (raw == null) return "";
        String[] lines = raw.replace("\r\n", "\n").split("\n");
        StringBuilder sb = new StringBuilder();
        for (String line : lines) {
            String trimmed = line.trim();
            if (trimmed.equals("---") || trimmed.equals("***")) {
                if (sb.length() > 0) break; // Keep primary section concise
                continue;
            }
            if (trimmed.startsWith("### ")) trimmed = trimmed.substring(4);
            else if (trimmed.startsWith("## ")) trimmed = trimmed.substring(3);
            else if (trimmed.startsWith("# ")) trimmed = trimmed.substring(2);
            else if (trimmed.startsWith("- ")) trimmed = "• " + trimmed.substring(2);
            trimmed = trimmed.replace("**", "").replace("`", "");
            // Strip markdown link syntax [label](url) -> label
            trimmed = trimmed.replaceAll("\\[([^\\]]+)\\]\\([^)]+\\)", "$1");
            if (sb.length() > 0) sb.append('\n');
            sb.append(trimmed);
            if (sb.length() > 1400) break;
        }
        return sb.toString().trim();
    }

    static String formatBytes(long bytes) {
        if (bytes < 1024L) return bytes + " B";
        if (bytes < 1024L * 1024L) return String.format(Locale.US, "%.0f KB", bytes / 1024.0);
        return String.format(Locale.US, "%.2f MB", bytes / (1024.0 * 1024.0));
    }

    private static void openBrowser(Activity activity, String url) {
        try {
            activity.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
        } catch (Exception ignored) {
            Toast.makeText(activity.getApplicationContext(),
                    activity.getString(STR_BROWSER_FAIL), Toast.LENGTH_SHORT).show();
        }
    }

    private static TextView label(Activity a, String text, float sp, int color, boolean medium) {
        TextView tv = new TextView(a);
        tv.setText(text);
        tv.setTextSize(sp);
        tv.setTextColor(color);
        if (medium) tv.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        return tv;
    }

    private static GradientDrawable roundRect(Activity a, int color, int radiusDp) {
        GradientDrawable d = new GradientDrawable();
        d.setCornerRadius(dp(a, radiusDp));
        d.setColor(color);
        return d;
    }

    private static RippleDrawable rippleRound(Activity a, int bgColor, int radiusDp, int rippleColor) {
        GradientDrawable content = roundRect(a, bgColor, radiusDp);
        GradientDrawable mask = roundRect(a, 0xFFFFFFFF, radiusDp);
        return new RippleDrawable(ColorStateList.valueOf(rippleColor), content, mask);
    }

    private static int dp(Activity a, int v) {
        return Math.round(v * a.getResources().getDisplayMetrics().density);
    }
}
