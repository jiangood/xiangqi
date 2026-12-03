package com.happy.xiangqi.core;

import android.content.Context;
import android.graphics.Bitmap;
import android.util.Log;

import com.happy.xiangqi.engine.Analysis;
import com.happy.xiangqi.engine.MoveAdvice;
import com.happy.xiangqi.vision.BoardReading;
import com.happy.xiangqi.vision.BoardRenderer;
import com.happy.xiangqi.vision.CellReading;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * The record store: every completed recommendation is written here automatically, so a position
 * and the advice it produced can be looked back at from the main screen. Everything lands under
 * {@code <external files>/diagnostics/} — on a real device
 * {@code /sdcard/Android/data/com.happy.xiangqi/files/diagnostics/} — so a session is still one
 * pull:
 *
 * <pre>adb pull /sdcard/Android/data/com.happy.xiangqi/files/diagnostics</pre>
 *
 * <p>Each record is a pair:
 * <ul>
 *   <li>{@code diag_<timestamp>.txt} — when, which entry point, the recognised board (FEN, text
 *       grid, geometry, confidence), the duration of each main stage, the recommended move and
 *       score, and the raw UCI exchange from that search;</li>
 *   <li>{@code diag_<timestamp>.png} — the frame that was read, so the board can be checked against
 *       what the app saw.</li>
 * </ul>
 *
 * <p>Records are pruned to the most recent few so the folder cannot grow without bound.
 */
public final class Diagnostics {

    private static final String TAG = "Diagnostics";
    public static final String DIR = "diagnostics";
    private static final String BUNDLE_PREFIX = "diag_";
    /** Distinct records to keep; each is two files. */
    private static final int KEEP_BUNDLES = 40;

    private static final Object LOCK = new Object();
    private static final SimpleDateFormat STAMP =
            new SimpleDateFormat("yyyyMMdd-HHmmss-SSS", Locale.US);
    private static final SimpleDateFormat HUMAN =
            new SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US);

    private Diagnostics() {
    }

    /** The diagnostics folder, created if needed. Falls back to internal storage. */
    public static File dir(Context context) {
        File base = context.getExternalFilesDir(null);
        if (base == null) {
            base = context.getFilesDir();
        }
        File d = new File(base, DIR);
        if (!d.isDirectory()) {
            //noinspection ResultOfMethodCallIgnored
            d.mkdirs();
        }
        return d;
    }

    /**
     * Save one completed recommendation: the frame, the board that was read, the move the engine
     * gave, and its raw output. Safe to call with any argument null. Returns the record file, or
     * null if it could not be written.
     */
    public static File record(Context context, String where, String reason,
                              BoardReading reading, Analysis analysis,
                              List<String> transcript, Bitmap frame) {
        return record(context, where, reason, reading, analysis, transcript, frame, null);
    }

    /**
     * As {@link #record(Context, String, String, BoardReading, Analysis, List, Bitmap)}, plus the
     * per-stage durations. They are written near the top of the report, so the detail view shows
     * where a slow capture spent its time without pulling a logcat.
     */
    public static File record(Context context, String where, String reason,
                              BoardReading reading, Analysis analysis,
                              List<String> transcript, Bitmap frame, Timings timings) {
        synchronized (LOCK) {
            File folder = dir(context);
            String stamp = STAMP.format(new Date());
            File txt = new File(folder, BUNDLE_PREFIX + stamp + ".txt");

            StringBuilder body = new StringBuilder();
            body.append("time: ").append(HUMAN.format(new Date())).append('\n');
            body.append("where: ").append(where).append('\n');
            body.append("reason: ").append(reason == null ? "(none)" : reason).append('\n');
            if (timings != null) {
                body.append(timings.render());
            }
            if (reading != null) {
                body.append("fen: ").append(reading.toFen()).append('\n');
                body.append("pieceCount: ").append(reading.getPieceCount()).append('\n');
                body.append("confidence: ").append(String.format(Locale.US, "%.3f", reading.confidence)).append('\n');
                body.append("flipped: ").append(reading.flipped).append('\n');
                body.append("ambiguous: ").append(reading.ambiguous.size()).append('\n');
                body.append("geometry: originX=").append(reading.geometry.originX)
                        .append(" originY=").append(reading.geometry.originY)
                        .append(" stepX=").append(reading.geometry.stepX)
                        .append(" stepY=").append(reading.geometry.stepY).append('\n');
                body.append("board:\n").append(grid(reading)).append('\n');
            }
            if (analysis != null) {
                body.append("engine: ").append(analysis.engineName).append('\n');
                body.append("engineSource: ").append(analysis.fromServer ? "远程" : "本地").append('\n');
                if (analysis.fromServer) {
                    body.append("serverRoundTripMs: ")
                            .append(analysis.serverRoundTripMs).append('\n');
                }
                body.append("depth: ").append(analysis.depth).append('\n');
                body.append("nodes: ").append(analysis.nodes).append('\n');
                body.append("elapsedMs: ").append(analysis.elapsedMs).append('\n');
                body.append("noLegalMoves: ").append(analysis.noLegalMoves).append('\n');
                MoveAdvice best = analysis.best;
                body.append("best: ").append(best == null ? "(none)"
                        : best.uci + " " + best.chinese + " " + best.scoreText()).append('\n');
            }
            if (transcript != null) {
                body.append("transcript (").append(transcript.size()).append(" lines):\n");
                for (String l : transcript) {
                    body.append("  ").append(l).append('\n');
                }
            }

            boolean wroteText = writeText(txt, body.toString());
            String frameName = null;
            if (frame != null) {
                File png = new File(folder, BUNDLE_PREFIX + stamp + ".png");
                if (writePng(png, frame)) {
                    frameName = png.getName();
                }
            }

            Log.w(TAG, "record [" + where + "] " + reason
                    + (wroteText ? " -> " + txt.getAbsolutePath() : " (text write failed)")
                    + (frameName != null ? " + " + frameName : ""));
            prune(folder);
            return wroteText ? txt : null;
        }
    }

    /** One recorded recommendation, parsed from its text file. */
    public static final class Record {
        /** The {@code diag_*.txt} file. */
        public final File text;
        /** The companion {@code diag_*.png} frame; may not exist. */
        public final File image;
        /** Human-readable capture time, or "(unknown)". */
        public final String time;
        /** Entry point that produced the record: {@code overlay} or {@code shot}. */
        public final String where;
        /** Recommended move and score, or a placeholder when there was none. */
        public final String move;
        /** FEN of the recognised position, or null. */
        public final String fen;
        /** Per-stage durations from the report, or null for a record written without timings. */
        public final String timings;
        /** Which engine answered: {@code 远程} or {@code 本地}, or null for old records. */
        public final String source;
        /** Server round trip in milliseconds, or 0 when this came from the local engine. */
        public final long serverRoundTripMs;
        /** The whole report, for the detail view. */
        public final String body;

        Record(File text, File image, String time, String where,
               String move, String fen, String timings, String source,
               long serverRoundTripMs, String body) {
            this.text = text;
            this.image = image;
            this.time = time;
            this.where = where;
            this.move = move;
            this.fen = fen;
            this.timings = timings;
            this.source = source;
            this.serverRoundTripMs = serverRoundTripMs;
            this.body = body;
        }
    }

    /**
     * Wall-clock durations of the main stages of one recommendation. {@link #mark(String)} closes
     * the stage that was running and starts the next one, so the printed line is contiguous from
     * construction (or from the first {@code 读图}/{@code 取帧} mark) to the last mark. It is
     * written as one line so the record detail can show it without a special section, and so it
     * still reads well when the file is pulled over adb.
     */
    public static final class Timings {

        private final List<String> labels = new ArrayList<>();
        private final List<Long> millis = new ArrayList<>();
        private final long startAt = System.currentTimeMillis();
        private long lastAt = startAt;

        /** Close the current stage and open one called {@code label}. */
        public synchronized Timings mark(String label) {
            long now = System.currentTimeMillis();
            labels.add(label);
            millis.add(now - lastAt);
            lastAt = now;
            return this;
        }

        /** Time from construction to the last mark. */
        public synchronized long totalMs() {
            return lastAt - startAt;
        }

        /** The one-line block written into the record body. */
        private synchronized String render() {
            StringBuilder sb = new StringBuilder("timings: ");
            for (int i = 0; i < labels.size(); i++) {
                if (i > 0) {
                    sb.append(" | ");
                }
                sb.append(labels.get(i)).append(' ').append(millis.get(i)).append(" ms");
            }
            if (!labels.isEmpty()) {
                sb.append(" | ");
            }
            sb.append("总计 ").append(totalMs()).append(" ms\n");
            return sb.toString();
        }
    }

    /** Every record, newest first. */
    public static List<Record> records(Context context) {
        synchronized (LOCK) {
            File folder = dir(context);
            File[] files = folder.listFiles((d, name) ->
                    name.startsWith(BUNDLE_PREFIX) && name.endsWith(".txt"));
            if (files == null) {
                return Collections.emptyList();
            }
            List<File> sorted = new ArrayList<>(Arrays.asList(files));
            // Timestamped names sort chronologically; newest first for the list.
            sorted.sort(Comparator.comparing(File::getName).reversed());
            List<Record> out = new ArrayList<>(sorted.size());
            for (File f : sorted) {
                out.add(parse(folder, f));
            }
            return out;
        }
    }

    private static Record parse(File folder, File text) {
        String body = readText(text);
        String time = field(body, "time:");
        String where = field(body, "where:");
        String fen = field(body, "fen:");
        String timings = field(body, "timings:");
        String source = field(body, "engineSource:");
        long roundTripMs = parseLong(field(body, "serverRoundTripMs:"));
        String move;
        String best = field(body, "best:");
        if (best == null) {
            move = "（没有走法）";
        } else if (best.startsWith("(none)")) {
            move = "无可走之着";
        } else {
            // "best: <uci> <chinese> <score>"
            String[] parts = best.split("\\s+");
            move = parts.length >= 3 ? parts[1] + "  " + parts[2] : best;
        }
        String base = text.getName().substring(0, text.getName().length() - 4);
        File image = new File(folder, base + ".png");
        return new Record(text, image, time, where, move, fen, timings, source,
                roundTripMs, body);
    }

    private static long parseLong(String s) {
        if (s == null) {
            return 0L;
        }
        try {
            return Long.parseLong(s);
        } catch (NumberFormatException e) {
            return 0L;
        }
    }

    /** The value of a {@code key: value} line, or null. */
    private static String field(String body, String key) {
        int at = body.indexOf(key);
        if (at < 0) {
            return null;
        }
        int start = at + key.length();
        while (start < body.length() && body.charAt(start) == ' ') {
            start++;
        }
        int end = body.indexOf('\n', start);
        if (end < 0) {
            end = body.length();
        }
        return body.substring(start, end).trim();
    }

    /** Read a report file as UTF-8 text; empty string on failure. */
    public static String readText(File file) {
        try (FileInputStream in = new FileInputStream(file)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
            }
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            Log.w(TAG, "cannot read " + file, e);
            return "";
        }
    }

    /** Delete one record and its frame. */
    public static void delete(Record record) {
        synchronized (LOCK) {
            if (record == null) {
                return;
            }
            //noinspection ResultOfMethodCallIgnored
            record.text.delete();
            if (record.image != null) {
                //noinspection ResultOfMethodCallIgnored
                record.image.delete();
            }
        }
    }

    /** Delete every record. */
    public static void clear(Context context) {
        synchronized (LOCK) {
            File folder = dir(context);
            File[] files = folder.listFiles((d, name) -> name.startsWith(BUNDLE_PREFIX));
            if (files == null) {
                return;
            }
            for (File f : files) {
                //noinspection ResultOfMethodCallIgnored
                f.delete();
            }
        }
    }

    /** The recognised board as a rank-0-first grid, matching the sidecar/report format. */
    private static String grid(BoardReading reading) {
        StringBuilder sb = new StringBuilder();
        for (int rank = 0; rank < 10; rank++) {
            sb.append(String.format(Locale.US, "%2d  ", rank));
            for (int file = 0; file < 9; file++) {
                if (file > 0) {
                    sb.append(' ');
                }
                CellReading cell = reading.pieceAt(file, rank);
                sb.append(cell == null || cell.code == null ? "．" : BoardRenderer.glyph(cell.code));
            }
            sb.append('\n');
        }
        return sb.toString();
    }

    private static boolean writeText(File file, String text) {
        try (Writer w = new OutputStreamWriter(new FileOutputStream(file), StandardCharsets.UTF_8)) {
            w.write(text);
            return true;
        } catch (IOException e) {
            Log.w(TAG, "cannot write " + file, e);
            return false;
        }
    }

    private static boolean writePng(File file, Bitmap bitmap) {
        try (FileOutputStream os = new FileOutputStream(file)) {
            return bitmap.compress(Bitmap.CompressFormat.PNG, 100, os);
        } catch (Exception e) {
            Log.w(TAG, "cannot write " + file, e);
            return false;
        }
    }

    /** Keep only the newest {@link #KEEP_BUNDLES} records (each is a .txt and a .png). */
    private static void prune(File folder) {
        File[] files = folder.listFiles((d, name) -> name.startsWith(BUNDLE_PREFIX));
        if (files == null) {
            return;
        }
        List<File> sorted = new ArrayList<>(Arrays.asList(files));
        // Timestamped names sort chronologically; delete the oldest whole records.
        sorted.sort(Comparator.comparing(File::getName));
        int keepFiles = KEEP_BUNDLES * 2;
        for (int i = 0; i < sorted.size() - keepFiles; i++) {
            //noinspection ResultOfMethodCallIgnored
            sorted.get(i).delete();
        }
    }
}
