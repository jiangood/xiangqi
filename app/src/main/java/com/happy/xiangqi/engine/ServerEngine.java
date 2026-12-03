package com.happy.xiangqi.engine;

import android.util.Log;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Optional server-side Pikafish, reached over a tiny JSON API.
 *
 * <p>The server only ever sees the FEN (about 60 bytes), never the screenshot: recognition stays
 * on the device, where it already takes ~100 ms. That keeps the upload cost negligible and means
 * the app can fall back to the bundled engine on any failure without changing what the user sees.
 *
 * <p>Every move that comes back passes the same {@link Uci#toMove} gate as the local engine, so a
 * bad or stale server answer is rejected instead of being drawn on the board. A rejected answer
 * is reported as an exception; callers treat that as "server unavailable" and use the local engine.
 *
 * <p>No Android types beyond {@code Log} are used here, so the JVM test can drive it against a
 * local {@code ServerSocket} HTTP stub.
 */
public final class ServerEngine {

    private static final String TAG = "ServerEngine";

    /** A slow phone network stays inside these budgets; beyond them the local engine wins. */
    public static final int CONNECT_TIMEOUT_MS = 2_500;
    /**
     * The server stops its own search at 10 s and then still has to serialise the answer, so the
     * client waits a little longer (12 s) rather than cutting the response off mid-write.
     */
    public static final int READ_TIMEOUT_MS = 12_000;

    private ServerEngine() {
    }

    /**
     * Normalise what the user typed into a base URL: a missing scheme defaults to HTTP and
     * trailing slashes are dropped. Package-private so the tests can pin it.
     */
    static String resolveBase(String endpoint) {
        String url = endpoint == null ? "" : endpoint.trim();
        if (url.isEmpty()) {
            return url;
        }
        if (url.indexOf("://") < 0) {
            url = "http://" + url;
        }
        int hostStart = url.indexOf("://") + 3;
        while (url.length() > hostStart && url.endsWith("/")) {
            url = url.substring(0, url.length() - 1);
        }
        return url;
    }

    /**
     * Complete what the user typed into a URL the client can POST to. People enter just
     * {@code 192.168.1.10:8765}, so a missing scheme defaults to HTTP and a missing path becomes
     * {@code /analyse}; a full URL is left alone. Public so the settings dialog can show the
     * address that was actually requested when a test fails.
     */
    public static String resolveEndpoint(String endpoint) {
        String url = resolveBase(endpoint);
        if (url.isEmpty()) {
            return url;
        }
        int hostStart = url.indexOf("://") + 3;
        if (url.indexOf('/', hostStart) < 0) {
            url += "/analyse";
        }
        return url;
    }

    /**
     * The sibling {@code /warmup} URL for the same server: a bare address and a full
     * {@code .../analyse} URL both end up on the same base path.
     */
    static String resolveWarmup(String endpoint) {
        String url = resolveEndpoint(endpoint);
        if (url.isEmpty()) {
            return url;
        }
        String analyse = "/analyse";
        if (url.endsWith(analyse)) {
            return url.substring(0, url.length() - analyse.length()) + "/warmup";
        }
        return url + "/warmup";
    }

    /**
     * Ask the server endpoint for a search of {@code fen}.
     *
     * @param endpoint server base URL such as {@code http://192.168.1.10:8765}, or a full
     *                 {@code .../analyse} URL; a bare host/port is completed here
     * @throws IllegalStateException on any transport, protocol or legality failure
     */
    public static Analysis analyse(String endpoint, String fen, int depth, int multiPv) {
        return analyse(endpoint, fen, depth, multiPv, 0);
    }

    /**
     * Same as {@link #analyse(String, String, int, int)} with an explicit server thread count.
     *
     * @param threads threads the server engine should use; {@code 0} lets the server decide
     */
    public static Analysis analyse(String endpoint, String fen, int depth, int multiPv,
                                   int threads) {
        long t0 = System.currentTimeMillis();
        JSONObject body = new JSONObject();
        try {
            body.put("fen", fen);
            body.put("depth", depth);
            body.put("multipv", Math.max(1, multiPv));
            if (threads > 0) {
                body.put("threads", threads);
            }
        } catch (JSONException e) {
            throw new IllegalStateException("服务端请求构造失败：" + e.getMessage(), e);
        }
        byte[] payload = body.toString().getBytes(StandardCharsets.UTF_8);
        String url = resolveEndpoint(endpoint);

        HttpURLConnection connection = null;
        try {
            connection = (HttpURLConnection) new URL(url).openConnection();
            connection.setConnectTimeout(CONNECT_TIMEOUT_MS);
            connection.setReadTimeout(READ_TIMEOUT_MS);
            connection.setRequestMethod("POST");
            connection.setDoOutput(true);
            connection.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            connection.setRequestProperty("Accept", "application/json");
            try (OutputStream out = connection.getOutputStream()) {
                out.write(payload);
            }

            int code = connection.getResponseCode();
            InputStream in = code >= 200 && code < 300
                    ? connection.getInputStream()
                    : connection.getErrorStream();
            String response = readAll(in);
            if (code < 200 || code >= 300) {
                throw new IllegalStateException(
                        "服务端返回 HTTP " + code + "：" + abbreviate(response));
            }
            return parse(fen, new JSONObject(response),
                    System.currentTimeMillis() - t0);
        } catch (IOException | JSONException e) {
            throw new IllegalStateException("服务端引擎不可用：" + e.getMessage(), e);
        } finally {
            if (connection != null) {
                connection.disconnect();
            }
        }
    }

    /**
     * Start the server engine without searching, so the first real search does not pay the
     * cold start (loading the NNUE takes a few hundred milliseconds). This is best-effort: the
     * caller logs and ignores failures, and the next {@link #analyse} still reports the problem.
     *
     * @param endpoint same base URL accepted by {@link #analyse}
     * @throws IllegalStateException if the server is unreachable or refuses to start
     */
    public static void warmUp(String endpoint) {
        warmUp(endpoint, 0);
    }

    /**
     * Warm the engine with the thread count the next search will ask for, so the pool is
     * already the right size when the first real request arrives.
     *
     * @param threads threads the server engine should use; {@code 0} lets the server decide
     */
    public static void warmUp(String endpoint, int threads) {
        String url = resolveWarmup(endpoint);
        JSONObject body = new JSONObject();
        try {
            if (threads > 0) {
                body.put("threads", threads);
            }
        } catch (JSONException e) {
            throw new IllegalStateException("服务端预热请求构造失败：" + e.getMessage(), e);
        }
        byte[] payload = body.toString().getBytes(StandardCharsets.UTF_8);
        HttpURLConnection connection = null;
        try {
            connection = (HttpURLConnection) new URL(url).openConnection();
            connection.setConnectTimeout(CONNECT_TIMEOUT_MS);
            connection.setReadTimeout(READ_TIMEOUT_MS);
            connection.setRequestMethod("POST");
            connection.setDoOutput(true);
            connection.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            connection.setRequestProperty("Accept", "application/json");
            try (OutputStream out = connection.getOutputStream()) {
                out.write(payload);
            }

            int code = connection.getResponseCode();
            InputStream in = code >= 200 && code < 300
                    ? connection.getInputStream()
                    : connection.getErrorStream();
            String response = readAll(in);
            if (code < 200 || code >= 300) {
                throw new IllegalStateException(
                        "服务端预热返回 HTTP " + code + "：" + abbreviate(response));
            }
        } catch (IOException e) {
            throw new IllegalStateException("服务端预热失败：" + e.getMessage(), e);
        } finally {
            if (connection != null) {
                connection.disconnect();
            }
        }
    }

    /** Depth the settings dialog's connection test asks for: deep enough to prove the engine
     * really searched, shallow enough to answer in well under a second. */
    public static final int PROBE_DEPTH = 12;

    /**
     * Test the configured server from the settings dialog: a real shallow search on the opening
     * position, so the check covers exactly what an analysis does (URL completion, HTTP, JSON and
     * the move-legality gate) instead of a ping that could succeed while the engine is unusable.
     *
     * @param threads threads to ask the server for; {@code 0} lets the server decide
     * @throws IllegalStateException with the same wording {@link #analyse} uses, so the dialog
     *                               shows the error the user would otherwise see after a capture
     */
    public static Analysis probe(String endpoint, int threads) {
        return analyse(endpoint, Position.START_FEN + " w - - 0 1", PROBE_DEPTH, 1, threads);
    }

    /**
     * Turn the server's JSON into the same {@link Analysis} shape the local engine produces.
     * Package-private so the JVM test can feed it a fixture without a socket.
     */
    static Analysis parse(String fen, JSONObject root, long roundTripMs) {
        Position pos = new Position();
        if (!pos.setFen(fen)) {
            throw new IllegalStateException("局面 FEN 不可用：" + fen);
        }

        String bestMove = root.optString("bestmove", "").trim();
        boolean bestSaysNone = "(none)".equals(bestMove) || "0000".equals(bestMove);
        boolean noLegalMoves = root.optBoolean("noLegalMoves", false) || bestSaysNone;

        List<MoveAdvice> candidates = new ArrayList<>();
        JSONArray lines = root.optJSONArray("lines");
        if (lines != null) {
            for (int i = 0; i < lines.length(); i++) {
                JSONObject line = lines.optJSONObject(i);
                if (line == null) {
                    continue;
                }
                List<String> pv = new ArrayList<>();
                JSONArray pvArray = line.optJSONArray("pv");
                if (pvArray != null) {
                    for (int j = 0; j < pvArray.length(); j++) {
                        String token = pvArray.optString(j, "");
                        if (!token.isEmpty()) {
                            pv.add(token);
                        }
                    }
                }
                String move = line.optString("move", "");
                if (move.isEmpty() && !pv.isEmpty()) {
                    move = pv.get(0);
                }
                Integer packed = Uci.toMove(move, pos);
                if (packed == null) {
                    // A stale or corrupted line is dropped; a legal sibling can still be used.
                    continue;
                }
                candidates.add(new MoveAdvice(
                        packed,
                        move,
                        Notation.toChinese(pos, packed),
                        optInteger(line, "scoreCp"),
                        optInteger(line, "mateIn"),
                        pv));
            }
        }

        if (!bestSaysNone && !bestMove.isEmpty()) {
            Integer packed = Uci.toMove(bestMove, pos);
            if (packed == null) {
                throw new IllegalStateException("服务端返回的着法不合法：" + bestMove);
            }
            int existing = indexOfUci(candidates, bestMove);
            if (existing > 0) {
                // Keep the score/PV that belongs to the authoritative bestmove.
                candidates.add(0, candidates.remove(existing));
            } else if (existing < 0) {
                candidates.add(0, new MoveAdvice(
                        packed,
                        bestMove,
                        Notation.toChinese(pos, packed),
                        null,
                        null,
                        Collections.singletonList(bestMove)));
            }
        }

        MoveAdvice best = candidates.isEmpty() ? null : candidates.get(0);
        if (best == null && !noLegalMoves) {
            throw new IllegalStateException("服务端没有返回可执行的着法");
        }

        long engineMs = root.optLong("timeMs", 0L);
        Log.d(TAG, "server answered in " + roundTripMs + " ms, engine " + engineMs + " ms");
        return new Analysis(
                fen,
                best,
                candidates,
                root.optInt("depth", 0),
                root.optLong("nodes", 0L),
                root.optString("engine", "服务端 Pikafish"),
                engineMs > 0 ? engineMs : roundTripMs,
                noLegalMoves && best == null,
                true,
                roundTripMs);
    }

    private static int indexOfUci(List<MoveAdvice> candidates, String uci) {
        for (int i = 0; i < candidates.size(); i++) {
            if (uci.equals(candidates.get(i).uci)) {
                return i;
            }
        }
        return -1;
    }

    private static Integer optInteger(JSONObject object, String key) {
        if (!object.has(key) || object.isNull(key)) {
            return null;
        }
        return object.optInt(key, 0);
    }

    private static String readAll(InputStream in) throws IOException {
        if (in == null) {
            return "";
        }
        try (InputStream input = in;
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[4096];
            int n;
            while ((n = input.read(buffer)) >= 0) {
                out.write(buffer, 0, n);
            }
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    private static String abbreviate(String text) {
        String oneLine = text == null ? "" : text.replace('\n', ' ').trim();
        return oneLine.length() <= 160 ? oneLine : oneLine.substring(0, 160) + "…";
    }
}
