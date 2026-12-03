package com.happy.xiangqi.core;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

/**
 * Best-effort check of the project's GitHub Releases.
 *
 * <p>This is the only network call the app makes on its own: it sends no data, just reads the
 * public "latest release" JSON. Any failure (offline, DNS, proxy, rate limit, malformed JSON) is
 * reported as an {@link IOException} for the caller to ignore or show; nothing in the app depends
 * on the answer.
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

    /** Release notes are shown in a dialog; anything longer is cut here. */
    private static final int MAX_NOTES_CHARS = 1_200;
    private static final int MAX_RESPONSE_BYTES = 128 * 1024;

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

        Latest(String version, String pageUrl, String notes) {
            this.version = version;
            this.pageUrl = pageUrl;
            this.notes = notes;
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
            return new Latest(AppVersion.normalize(tag), page, trimNotes(json.optString("body", "")));
        } catch (JSONException e) {
            throw new IOException("发布信息解析失败：" + e.getMessage(), e);
        } finally {
            if (connection != null) {
                connection.disconnect();
            }
        }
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
}
