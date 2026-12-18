package com.happy.xiangqi.core;

import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.net.Uri;

import androidx.core.content.FileProvider;
import androidx.core.content.pm.PackageInfoCompat;

import com.happy.xiangqi.BuildConfig;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

/**
 * Best-effort check of the project's GitHub Releases, plus in-app download/install of the
 * release APK.
 *
 * <p>The check sends no data, just reads the public "latest release" JSON. Any failure (offline,
 * DNS, proxy, rate limit, malformed JSON) is reported as an {@link IOException} for the caller
 * to ignore or show; nothing in the app depends on the answer.
 *
 * <p>The request goes straight to {@code api.github.com}, no mirror/proxy. GitHub requires a
 * User-Agent, hence the fixed one below.
 */
public final class UpdateChecker {

    public static final String LATEST_RELEASE_URL =
            "https://api.github.com/repos/jiangood/xiangqi/releases/latest";

    /** A cold phone network can be slow; longer than this and the check is not worth waiting for. */
    public static final int CONNECT_TIMEOUT_MS = 4_000;
    public static final int READ_TIMEOUT_MS = 6_000;
    /** Downloads are large (tens of MB), so the read timeout applies between chunks, not whole file. */
    public static final int DOWNLOAD_CONNECT_TIMEOUT_MS = 20_000;
    public static final int DOWNLOAD_READ_TIMEOUT_MS = 30_000;

    /** Release notes are shown in a dialog; anything longer is cut here. */
    private static final int MAX_NOTES_CHARS = 1_200;
    private static final int MAX_RESPONSE_BYTES = 128 * 1024;
    private static final int MAX_REDIRECTS = 5;

    private UpdateChecker() {
    }

    /** The latest published release. */
    public static final class Latest {

        /** Version without the tag's {@code v} prefix, e.g. {@code 1.0.36}. */
        public final String version;
        /** Web page for the release, so the user can pick the APK themselves. */
        public final String pageUrl;
        /** Release notes, already trimmed for the dialog (may be empty). */
        public final String notes;
        /** Direct download URL for the release APK, or empty if the release has no asset. */
        public final String downloadUrl;

        Latest(String version, String pageUrl, String notes, String downloadUrl) {
            this.version = version;
            this.pageUrl = pageUrl;
            this.notes = notes;
            this.downloadUrl = downloadUrl == null ? "" : downloadUrl;
        }
    }

    /**
     * Read the latest release from GitHub.
     *
     * @throws IOException on any transport, HTTP or parsing failure; the message is suitable for
     *                     showing to the user
     */
    public static Latest fetchLatest() throws IOException {
        HttpURLConnection connection = null;
        try {
            connection = (HttpURLConnection) new URL(LATEST_RELEASE_URL).openConnection();
            connection.setConnectTimeout(CONNECT_TIMEOUT_MS);
            connection.setReadTimeout(READ_TIMEOUT_MS);
            connection.setRequestProperty("Accept", "application/vnd.github+json");
            connection.setRequestProperty("User-Agent", "xiangqi-android-update-check");
            int code = connection.getResponseCode();
            if (code == HttpURLConnection.HTTP_NOT_FOUND) {
                throw new IOException("HTTP 404：仓库未公开或还没有发布 Release");
            }
            if (code != HttpURLConnection.HTTP_OK) {
                throw new IOException("GitHub 返回 HTTP " + code);
            }
            JSONObject json = new JSONObject(read(connection.getInputStream()));
            String tag = json.optString("tag_name", "").trim();
            if (tag.isEmpty()) {
                throw new IOException("发布信息缺少版本号");
            }
            String page = json.optString("html_url", "").trim();
            if (page.isEmpty()) {
                page = "https://github.com/jiangood/xiangqi/releases";
            }
            return new Latest(AppVersion.normalize(tag), page,
                    trimNotes(json.optString("body", "")),
                    findApkUrl(json.optJSONArray("assets")));
        } catch (JSONException e) {
            throw new IOException("发布信息解析失败：" + e.getMessage(), e);
        } finally {
            if (connection != null) {
                connection.disconnect();
            }
        }
    }

    private static String findApkUrl(JSONArray assets) {
        if (assets == null) {
            return "";
        }
        String release = "";
        String arm64 = "";
        String any = "";
        for (int i = 0; i < assets.length(); i++) {
            JSONObject asset = assets.optJSONObject(i);
            if (asset == null) {
                continue;
            }
            String name = asset.optString("name", "");
            String url = asset.optString("browser_download_url", "").trim();
            if (!name.toLowerCase(Locale.US).endsWith(".apk") || url.isEmpty()) {
                continue;
            }
            if (any.isEmpty()) {
                any = url;
            }
            String lower = name.toLowerCase(Locale.US);
            if (lower.contains("arm64") && arm64.isEmpty()) {
                arm64 = url;
            }
            if (lower.contains("release") && release.isEmpty()) {
                release = url;
            }
        }
        return !release.isEmpty() ? release : !arm64.isEmpty() ? arm64 : any;
    }

    private static String read(InputStream in) throws IOException {
        try (InputStream input = in) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8 * 1024];
            int n;
            while ((n = input.read(buf)) != -1) {
                out.write(buf, 0, n);
                if (out.size() > MAX_RESPONSE_BYTES) {
                    throw new IOException("发布信息过大");
                }
            }
            return out.toString(StandardCharsets.UTF_8.name());
        }
    }

    private static String trimNotes(String body) {
        String notes = body == null ? "" : body.trim();
        if (notes.length() <= MAX_NOTES_CHARS) {
            return notes;
        }
        return notes.substring(0, MAX_NOTES_CHARS).trim() + "…";
    }

    /** Cancellation handle for an in-flight update download. */
    public static final class Download {
        private volatile boolean cancelled;

        public void cancel() {
            cancelled = true;
        }

        public boolean isCancelled() {
            return cancelled || Thread.currentThread().isInterrupted();
        }
    }

    /** Receives download progress; {@code totalBytes} is -1 when the server did not say. */
    public interface Progress {
        void onProgress(long downloadedBytes, long totalBytes);
    }

    /**
     * Download the release APK into the app cache, replacing any stale update files. The file is
     * verified to be a newer build of this app with the advertised version before it is returned.
     */
    public static File downloadApk(Context context, Latest latest, Download cancellation,
                                   Progress progress) throws IOException {
        if (latest.downloadUrl.isEmpty()) {
            throw new IOException("该版本没有可下载的安装包");
        }
        File base = context.getCacheDir();
        if (base == null) {
            throw new IOException("缓存目录不可用");
        }
        File dir = new File(base, "updates");
        if (!dir.isDirectory() && !dir.mkdirs()) {
            throw new IOException("无法创建更新目录");
        }
        String safe = latest.version.replaceAll("[^A-Za-z0-9._-]", "_");
        File target = new File(dir, "xiangqi-" + safe + ".apk");
        File part = new File(dir, target.getName() + ".part");
        File[] leftovers = dir.listFiles();
        if (leftovers != null) {
            for (File file : leftovers) {
                if (!file.getName().equals(part.getName())) {
                    deleteRecursively(file);
                }
            }
        }
        //noinspection ResultOfMethodCallIgnored
        target.delete();

        HttpURLConnection connection = null;
        try {
            connection = openDownload(latest.downloadUrl, 0);
            long total = contentLength(connection);
            long downloaded = 0;
            long lastNotify = 0;
            if (progress != null) {
                progress.onProgress(0, total);
            }
            try (InputStream in = connection.getInputStream();
                 OutputStream out = new FileOutputStream(part)) {
                byte[] buf = new byte[64 * 1024];
                int n;
                while ((n = in.read(buf)) != -1) {
                    if (cancellation != null && cancellation.isCancelled()) {
                        throw new IOException("已取消下载");
                    }
                    out.write(buf, 0, n);
                    downloaded += n;
                    long now = System.currentTimeMillis();
                    if (progress != null && (now - lastNotify >= 150)) {
                        lastNotify = now;
                        progress.onProgress(downloaded, total);
                    }
                }
            }
            if (cancellation != null && cancellation.isCancelled()) {
                throw new IOException("已取消下载");
            }
            if (progress != null) {
                progress.onProgress(downloaded, total);
            }
            if (!part.renameTo(target)) {
                throw new IOException("无法保存下载的安装包");
            }
            if (!isInstallable(context, target, latest)) {
                //noinspection ResultOfMethodCallIgnored
                target.delete();
                throw new IOException("下载的安装包不是更新的 " + latest.version + " 版本");
            }
            return target;
        } catch (IOException | RuntimeException e) {
            //noinspection ResultOfMethodCallIgnored
            part.delete();
            //noinspection ResultOfMethodCallIgnored
            target.delete();
            if (e instanceof IOException) {
                throw (IOException) e;
            }
            throw new IOException("下载失败：" + e.getMessage(), e);
        } finally {
            if (connection != null) {
                connection.disconnect();
            }
        }
    }

    /** Open the download URL, following the release-asset redirects GitHub hands out. */
    private static HttpURLConnection openDownload(String url, int redirects) throws IOException {
        HttpURLConnection connection = null;
        try {
            connection = (HttpURLConnection) new URL(url).openConnection();
            connection.setInstanceFollowRedirects(false);
            connection.setConnectTimeout(DOWNLOAD_CONNECT_TIMEOUT_MS);
            connection.setReadTimeout(DOWNLOAD_READ_TIMEOUT_MS);
            connection.setRequestProperty("User-Agent", "xiangqi-android-update-download");
            connection.setRequestProperty("Accept", "application/octet-stream");
            int code = connection.getResponseCode();
            if (code == HttpURLConnection.HTTP_MOVED_PERM
                    || code == HttpURLConnection.HTTP_MOVED_TEMP
                    || code == HttpURLConnection.HTTP_SEE_OTHER
                    || code == 307 || code == 308) {
                String location = connection.getHeaderField("Location");
                connection.disconnect();
                connection = null;
                if (location == null || location.trim().isEmpty()) {
                    throw new IOException("下载重定向缺少地址");
                }
                if (redirects >= MAX_REDIRECTS) {
                    throw new IOException("下载重定向次数过多");
                }
                String next = new URL(new URL(url), location.trim()).toString();
                return openDownload(next, redirects + 1);
            }
            if (code != HttpURLConnection.HTTP_OK) {
                throw new IOException("下载失败：HTTP " + code);
            }
            return connection;
        } catch (IOException | RuntimeException e) {
            if (connection != null) {
                connection.disconnect();
            }
            if (e instanceof IOException) {
                throw (IOException) e;
            }
            throw new IOException("下载失败：" + e.getMessage(), e);
        }
    }

    private static long contentLength(HttpURLConnection connection) {
        String value = connection.getHeaderField("Content-Length");
        if (value == null) {
            return -1;
        }
        try {
            long n = Long.parseLong(value.trim());
            return n > 0 ? n : -1;
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    /**
     * Confirms the downloaded APK is actually newer than the running app and carries the version
     * advertised by the release. Installing an APK that is not newer makes Android reject the
     * update with a "same version" error.
     */
    static boolean isInstallable(Context context, File apk, Latest expected) {
        PackageInfo archive = context.getPackageManager()
                .getPackageArchiveInfo(apk.getAbsolutePath(), 0);
        if (archive == null) {
            return false;
        }
        if (archive.packageName != null
                && !archive.packageName.equals(context.getPackageName())) {
            return false;
        }
        long versionCode = PackageInfoCompat.getLongVersionCode(archive);
        String versionName = archive.versionName == null ? "" : archive.versionName;
        int dash = versionName.indexOf('-');
        if (dash >= 0) {
            versionName = versionName.substring(0, dash);
        }
        return versionCode > BuildConfig.VERSION_CODE
                && versionName.equals(expected.version);
    }

    /** Ask the system package installer to install {@code apk} through a content URI. */
    public static void install(Context context, File apk) throws IOException {
        Uri uri = FileProvider.getUriForFile(
                context,
                context.getPackageName() + ".fileprovider",
                apk);
        Intent intent = new Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            context.startActivity(intent);
        } catch (ActivityNotFoundException e) {
            throw new IOException("没有可用的安装器", e);
        }
    }

    private static void deleteRecursively(File file) {
        if (file.isDirectory()) {
            File[] children = file.listFiles();
            if (children != null) {
                for (File child : children) {
                    deleteRecursively(child);
                }
            }
        }
        //noinspection ResultOfMethodCallIgnored
        file.delete();
    }
}
