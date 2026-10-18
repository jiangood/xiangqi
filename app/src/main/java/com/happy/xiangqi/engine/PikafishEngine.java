package com.happy.xiangqi.engine;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Runs the bundled Pikafish binary (UCI) as a child process.
 *
 * <p>The executable lives in jniLibs and therefore in {@code nativeLibraryDir}. Android 10+
 * refuses to execute files from the app's writable data directory (SELinux denies
 * execute_no_trans on app_data_file), so the binary must *not* be copied to filesDir.
 * The NNUE network is plain data and is extracted from assets on first use.
 *
 * <p>The Kotlin original exposed {@code start} and {@code analyse} as suspend functions;
 * here they are plain blocking calls and the caller is expected to run them off the UI
 * thread.
 *
 * <p>A single instance is not safe to drive from several threads at once: the UCI stream is
 * request/response, so two searches would interleave their commands and read each other's
 * output. The lifecycle methods are therefore synchronized on the instance; {@link #close()}
 * waits for an in-flight search (bounded by its {@code movetime}) before tearing the process
 * down, so a teardown on another thread can no longer null the streams out from under a search.
 */
public class PikafishEngine {

    private static final String TAG = "PikafishEngine";
    public static final String BINARY_NAME = "libpikafish.so";
    public static final String NET_NAME = "pikafish.nnue";
    public static final String ASSET_NET = "engine/" + NET_NAME;
    public static final long EXPECTED_NET_BYTES = 50_706_378L;

    /**
     * SHA-256 of {@code assets/engine/pikafish.nnue}, the identity the on-device cache is keyed
     * on. Update it whenever the asset is replaced; a wrong value simply forces one
     * re-extraction, it never feeds a bad network to the engine.
     */
    public static final String NET_SHA256 =
            "7d13d73569a9b571ba0eb20cf1596247bc2a42738967e61afef6482b231e900e";

    /**
     * Depth used when a caller asks for neither a time nor a depth budget. The app always passes
     * the user's configured depth; this is only a guard against an unbounded {@code go}.
     */
    public static final int FALLBACK_DEPTH = 16;

    private final Context context;
    private Process process;
    private BufferedWriter writer;
    private BufferedReader reader;
    private volatile boolean ready = false;
    private volatile String engineId = "Pikafish";
    /** Raw lines of the last search; see {@link #lastExchange()}. Never null. */
    private volatile List<String> lastExchange = Collections.emptyList();

    public PikafishEngine(Context context) {
        this.context = context;
    }

    public boolean isReady() {
        return ready;
    }

    // ------------------------------------------------------------------ setup
    public void start() {
        start(defaultThreads(), 64);
    }

    public void start(int threads) {
        start(threads, 64);
    }

    public synchronized void start(int threads, int hashMb) {
        File binary = new File(context.getApplicationInfo().nativeLibraryDir, BINARY_NAME);
        if (!binary.exists()) {
            throw new IllegalStateException(
                    "引擎文件缺失（安装包的引擎库只带 arm64-v8a）: " + binary.getAbsolutePath());
        }
        if (!binary.canExecute()) {
            throw new IllegalStateException("引擎文件不可执行: " + binary.getAbsolutePath());
        }

        File net = ensureNet();
        // Keep the network in the working directory so EvalFile resolves relatively.
        File workDir = net.getParentFile();
        setEvalFileEnv(workDir);

        try {
            ProcessBuilder pb = new ProcessBuilder(binary.getAbsolutePath());
            pb.directory(workDir);
            pb.redirectErrorStream(true);
            process = pb.start();
            writer = new BufferedWriter(new OutputStreamWriter(process.getOutputStream()));
            reader = new BufferedReader(new InputStreamReader(process.getInputStream()));

            command("uci");
            boolean sawUciok = false;
            while (true) {
                String line = reader.readLine();
                if (line == null) {
                    break;
                }
                Log.d(TAG, "< " + line);
                if (line.startsWith("id name ")) {
                    engineId = line.substring("id name ".length()).trim();
                }
                if ("uciok".equals(line)) {
                    sawUciok = true;
                    break;
                }
            }
            if (!sawUciok) {
                throw new IllegalStateException("引擎未响应 uciok");
            }

            command("setoption name Threads value " + threads);
            command("setoption name Hash value " + hashMb);
            command("setoption name NumaPolicy value none");
            command("isready");
            boolean sawReadyok = false;
            while (true) {
                String line = reader.readLine();
                if (line == null) {
                    break;
                }
                Log.d(TAG, "< " + line);
                if ("readyok".equals(line)) {
                    sawReadyok = true;
                    break;
                }
            }
            if (!sawReadyok) {
                // The stream ended before readyok: the process failed to load the network or
                // died. Marking it ready here is what made every later tap report "no move"
                // instead of "engine not ready", so fail the start loudly instead.
                close();
                throw new IllegalStateException("引擎未响应 readyok（可能神经网络加载失败）");
            }
            ready = true;
            Log.i(TAG, "Pikafish ready: " + engineId);
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
    }

    /**
     * Copy the NNUE network out of assets once; it is ~50 MB so it is not kept in memory.
     *
     * <p>The cached copy is identified by {@link #NET_SHA256}, not by its length. The 1.0.6
     * network was a corrupt zstd stream that happened to be *exactly* the same size as the
     * current one, so a length-only test kept serving the corrupt file after an in-place
     * upgrade and the engine still answered 引擎没有给出走法. The stamp is written only once the
     * freshly copied bytes have been verified, so a stale or truncated cache is always
     * replaced.
     */
    private File ensureNet() {
        File target = new File(context.getFilesDir(), NET_NAME);
        File stamp = new File(context.getFilesDir(), NET_NAME + ".sha256");
        if (target.length() == EXPECTED_NET_BYTES && readTrimmed(stamp).equals(NET_SHA256)) {
            return target;
        }

        File tmp = new File(context.getCacheDir(), NET_NAME + ".part");
        try (InputStream input = context.getAssets().open(ASSET_NET);
             OutputStream output = new FileOutputStream(tmp)) {
            copy(input, output, 1 << 16);
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
        String digest = sha256(tmp);
        if (!digest.equals(NET_SHA256)) {
            tmp.delete();
            stamp.delete();
            throw new IllegalStateException("神经网络文件校验失败（sha256=" + digest + "）");
        }
        File parent = target.getParentFile();
        if (parent != null) {
            parent.mkdirs();
        }
        if (!tmp.renameTo(target)) {
            try (InputStream in = new java.io.FileInputStream(tmp);
                 OutputStream out = new FileOutputStream(target)) {
                copy(in, out, 1 << 16);
            } catch (IOException e) {
                throw new RuntimeException(e);
            }
            tmp.delete();
        }
        writeText(stamp, NET_SHA256);
        return target;
    }

    private static String sha256(File file) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            try (InputStream input = new java.io.FileInputStream(file)) {
                byte[] buf = new byte[1 << 16];
                int n;
                while ((n = input.read(buf)) >= 0) {
                    md.update(buf, 0, n);
                }
            }
            StringBuilder sb = new StringBuilder();
            for (byte b : md.digest()) {
                sb.append(String.format("%02x", b & 0xFF));
            }
            return sb.toString();
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    private static String readTrimmed(File file) {
        try {
            return new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8).trim();
        } catch (IOException e) {
            return "";
        }
    }

    private static void writeText(File file, String text) {
        try {
            Files.write(file.toPath(), text.getBytes(StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
    }

    private static void copy(InputStream in, OutputStream out, int bufferSize) throws IOException {
        byte[] buf = new byte[bufferSize];
        int n;
        while ((n = in.read(buf)) > 0) {
            out.write(buf, 0, n);
        }
    }

    private void setEvalFileEnv(File dir) {
        // Some builds read the network from a fixed relative path.
        try {
            SharedPreferences prefs = context.getSharedPreferences("pikafish", Context.MODE_PRIVATE);
            prefs.edit().putString("evalFile", new File(dir, NET_NAME).getAbsolutePath()).apply();
        } catch (Exception ignored) {
        }
    }

    // ---------------------------------------------------------------- analyse
    public Analysis analyse(String fen, long timeMs) {
        return analyse(fen, timeMs, 24, Collections.<String>emptyList(), 1);
    }

    /** Search {@code fen} to {@code depth} plies, with no wall-clock limit. */
    public Analysis analyseDepth(String fen, int depth, int multiPv) {
        return analyse(fen, 0, depth, Collections.<String>emptyList(), multiPv);
    }

    public Analysis analyse(String fen, long timeMs, int maxDepth) {
        return analyse(fen, timeMs, maxDepth, Collections.<String>emptyList(), 1);
    }

    public Analysis analyse(String fen, long timeMs, int maxDepth, int multiPv) {
        return analyse(fen, timeMs, maxDepth, Collections.<String>emptyList(), multiPv);
    }

    /**
     * Search {@code fen}. If {@code moves} is non-empty only those root moves are considered
     * (used to rule out a repetition of the game just played).
     */
    public Analysis analyse(String fen, long timeMs, int maxDepth, List<String> moves) {
        return analyse(fen, timeMs, maxDepth, moves, 1);
    }

    /**
     * Search {@code fen}, asking the engine for {@code multiPv} ranked candidates. The returned
     * {@link Analysis} carries them best-first in {@link Analysis#candidates}; {@code best} is the
     * first. A value of 1 is a plain single-PV search.
     */
    public synchronized Analysis analyse(String fen, long timeMs, int maxDepth,
                                         List<String> moves, int multiPv) {
        long t0 = System.currentTimeMillis();
        if (!ready) {
            throw new IllegalStateException("引擎未就绪");
        }
        Process proc = process;
        if (proc == null || !proc.isAlive()) {
            // The child was killed (LMK) or crashed after a previous search; nothing watched it,
            // so ready was still true. Fail here rather than reading an empty stream and letting
            // the caller report a terminal position.
            ready = false;
            throw new IllegalStateException("引擎进程已退出");
        }
        int pvCount = Math.max(1, multiPv);
        command("stop");
        drain();
        command("setoption name MultiPV value " + pvCount);
        command("position fen " + fen);
        StringBuilder go = new StringBuilder("go");
        if (timeMs > 0) {
            go.append(" movetime ").append(Math.max(timeMs, 200));
        }
        if (maxDepth > 0) {
            go.append(" depth ").append(maxDepth);
        } else if (timeMs <= 0) {
            // A bare "go" would search until stopped; only reachable through a caller mistake.
            go.append(" depth ").append(FALLBACK_DEPTH);
        }
        if (moves != null && !moves.isEmpty()) {
            go.append(" searchmoves ");
            for (String move : moves) {
                go.append(move).append(' ');
            }
        }
        command(go.toString());

        // Keep the last-seen line per multipv index: the deepest report for that index wins.
        // Without MultiPV the field is absent and everything lands under index 1.
        Map<Integer, MoveAdvice> byIndex = new TreeMap<>();
        String bestMove = null;
        String ponder = null;
        long nodes = 0L;
        int bestDepth = 0;
        boolean sawBestmove = false;
        // Raw engine output for this search, kept so a bad recommendation can be examined after
        // the fact (see Diagnostics). Bounded: a long search prints a lot of info lines.
        List<String> exchange = new ArrayList<>();
        lastExchange = exchange;

        while (true) {
            String line;
            try {
                line = reader != null ? reader.readLine() : null;
            } catch (IOException e) {
                break;
            }
            if (line == null) {
                break;
            }
            if (exchange.size() < 200) {
                exchange.add(line);
            }
            if (line.startsWith("info ")) {
                Integer d = parseInt(line, "depth");
                if (d != null && d > 0) {
                    bestDepth = Math.max(bestDepth, d);
                }
                Long n = parseLong(line, "nodes");
                if (n != null) {
                    nodes = n;
                }
                int[] score = parseScore(line);
                List<String> pv = parsePv(line);
                if (!pv.isEmpty()) {
                    Integer mpv = parseInt(line, "multipv");
                    int index = mpv != null ? mpv : 1;
                    byIndex.put(index, new MoveAdvice(
                            0,
                            pv.get(0),
                            "",
                            score != null ? score[0] : null,
                            score != null ? score[1] : null,
                            pv
                    ));
                }
            } else if (line.startsWith("bestmove")) {
                String[] parts = line.split(" ");
                bestMove = parts.length > 1 ? parts[1] : null;
                ponder = parts.length > 3 ? parts[3] : null;
                sawBestmove = true;
                break;
            }
        }

        if (!sawBestmove) {
            // The stream ended without a bestmove line: the child died mid-search (crash/OOM/LMK).
            // Returning best == null here would be reported as "no legal move", which is a lie;
            // the caller needs to know the engine is gone so it can restart it.
            ready = false;
            throw new IllegalStateException(
                    "引擎没有返回着法（进程已退出，已读 " + exchange.size() + " 行输出）");
        }
        // bestmove (none) (some builds write 0000) is the engine's only honest "no move": the
        // side to move has none. Everything else means the search really produced a move.
        boolean noMoves = "(none)".equals(bestMove) || "0000".equals(bestMove);

        Position pos = new Position();
        pos.setFen(fen);
        List<MoveAdvice> candidates = new ArrayList<>();
        for (MoveAdvice raw : byIndex.values()) {
            Integer mv = Uci.toMove(raw.uci, pos);
            if (mv != null) {
                candidates.add(new MoveAdvice(mv, raw.uci, Notation.toChinese(pos, mv),
                        raw.scoreCp, raw.mateIn, raw.pv, null));
            }
        }
        // The bestmove line is authoritative when it disagrees with the last info line
        // (the search can be cut off before that pv is complete).
        if (bestMove != null && (candidates.isEmpty() || !bestMove.equals(candidates.get(0).uci))) {
            Integer mv = Uci.toMove(bestMove, pos);
            if (mv != null) {
                candidates.add(0, new MoveAdvice(mv, bestMove, Notation.toChinese(pos, mv),
                        null, null, Collections.singletonList(bestMove), ponder));
            }
        }
        if (!candidates.isEmpty()) {
            MoveAdvice b = candidates.get(0);
            String p = ponder != null && !ponder.trim().isEmpty() && !"(none)".equals(ponder)
                    ? ponder : null;
            if (p != null && b.ponderUci == null) {
                candidates.set(0, new MoveAdvice(b.move, b.uci, b.chinese,
                        b.scoreCp, b.mateIn, b.pv, p));
            }
        }
        MoveAdvice best = candidates.isEmpty() ? null : candidates.get(0);
        return new Analysis(
                fen,
                best,
                candidates,
                bestDepth,
                nodes,
                engineId,
                System.currentTimeMillis() - t0,
                noMoves
        );
    }

    /**
     * The raw UCI output of the most recent search, oldest line first, as far as it was read
     * before the search ended. Bounded to the last 200 lines. Used by the on-device diagnostics
     * to explain a bad or missing recommendation. Empty before the first search.
     */
    public List<String> lastExchange() {
        return lastExchange;
    }

    /** Read and discard pending output so the next command starts from a clean state. */
    private void drain() {
        Process proc = process;
        if (proc == null || !proc.isAlive()) {
            return;
        }
        command("isready");
        while (true) {
            String line;
            try {
                line = reader != null ? reader.readLine() : null;
            } catch (IOException e) {
                return;
            }
            if (line == null || "readyok".equals(line)) {
                break;
            }
        }
    }

    public synchronized void stop() {
        try {
            if (writer != null) {
                writer.write("stop\n");
                writer.flush();
            }
        } catch (IOException ignored) {
        }
    }

    public synchronized void close() {
        try {
            if (writer != null) {
                writer.write("quit\n");
                writer.flush();
            }
        } catch (IOException ignored) {
        }
        try {
            if (process != null) {
                process.destroy();
            }
        } catch (Exception ignored) {
        }
        process = null;
        writer = null;
        reader = null;
        ready = false;
    }

    // ------------------------------------------------------------------- I/O
    private void command(String cmd) {
        Log.d(TAG, "> " + cmd);
        try {
            if (writer != null) {
                writer.write(cmd);
                writer.write("\n");
                writer.flush();
            }
        } catch (IOException ignored) {
        }
    }

    private static Integer parseInt(String line, String key) {
        int p = line.indexOf(" " + key + " ");
        if (p < 0) {
            return null;
        }
        String[] parts = line.substring(p + key.length() + 2).split(" ");
        if (parts.length == 0 || parts[0].isEmpty()) {
            return null;
        }
        try {
            return Integer.parseInt(parts[0]);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static Long parseLong(String line, String key) {
        int p = line.indexOf(" " + key + " ");
        if (p < 0) {
            return null;
        }
        String[] parts = line.substring(p + key.length() + 2).split(" ");
        if (parts.length == 0 || parts[0].isEmpty()) {
            return null;
        }
        try {
            return Long.parseLong(parts[0]);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** Returns (centipawns, mateInMoves); exactly one is non-null. */
    private static int[] parseScore(String line) {
        int p = line.indexOf(" score ");
        if (p < 0) {
            return null;
        }
        String[] parts = line.substring(p + 7).split(" ");
        if (parts.length < 2) {
            return null;
        }
        String kind = parts[0];
        int v;
        try {
            v = Integer.parseInt(parts[1]);
        } catch (NumberFormatException e) {
            return null;
        }
        if ("cp".equals(kind)) {
            return new int[]{v, 0};
        }
        if ("mate".equals(kind)) {
            return new int[]{0, v};
        }
        return null;
    }

    private static List<String> parsePv(String line) {
        int p = line.indexOf(" pv ");
        if (p < 0) {
            return Collections.emptyList();
        }
        List<String> out = new ArrayList<>();
        for (String token : line.substring(p + 4).split(" ")) {
            if (Uci.isMove(token)) {
                out.add(token);
            }
        }
        return out;
    }

    public static int defaultThreads() {
        int n = Runtime.getRuntime().availableProcessors();
        if (n <= 2) {
            return 1;
        }
        if (n <= 4) {
            return 2;
        }
        return Math.min(n - 2, 8);
    }

    /** Resolve the configured thread count: 0 means auto, otherwise clamp to the core count. */
    public static int resolveThreads(int configured) {
        int cores = Runtime.getRuntime().availableProcessors();
        if (configured <= 0) {
            return defaultThreads();
        }
        return Math.max(1, Math.min(configured, cores));
    }
}
