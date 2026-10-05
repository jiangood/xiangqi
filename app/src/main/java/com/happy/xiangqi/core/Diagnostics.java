package com.happy.xiangqi.core;

import android.content.Context;
import android.graphics.Bitmap;
import android.util.Log;

import com.happy.xiangqi.engine.Analysis;
import com.happy.xiangqi.engine.MoveAdvice;
import com.happy.xiangqi.vision.BoardReading;
import com.happy.xiangqi.vision.BoardRenderer;
import com.happy.xiangqi.vision.CellReading;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * A manually triggered "this recommendation was wrong" report.
 *
 * <p>Nothing is written automatically: the player taps 记错 on a card whose move turned out to be
 * wrong, and this saves the exact evidence for that recommendation. Everything lands under
 * {@code <external files>/diagnostics/} — on a real device
 * {@code /sdcard/Android/data/com.happy.xiangqi/files/diagnostics/} — so a session is one pull:
 *
 * <pre>adb pull /sdcard/Android/data/com.happy.xiangqi/files/diagnostics</pre>
 *
 * <p>Each report is a pair:
 * <ul>
 *   <li>{@code diag_<timestamp>.txt} — when, which entry point, why it was reported, the recognised
 *       board (FEN, text grid, geometry, confidence), the recommended move and score, and the raw
 *       UCI exchange from that search;</li>
 *   <li>{@code diag_<timestamp>.png} — the frame that was read, so the board can be checked against
 *       what the app saw.</li>
 * </ul>
 *
 * <p>Reports are pruned to the most recent few so the folder cannot grow without bound.
 */
public final class Diagnostics {

    private static final String TAG = "Diagnostics";
    public static final String DIR = "diagnostics";
    private static final String BUNDLE_PREFIX = "diag_";
    /** Distinct reports to keep; each is two files. */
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
     * Save a wrong-recommendation report: the frame, the board that was read, the move the engine
     * gave, and its raw output. Safe to call with any argument null. Returns the report file, or
     * null if it could not be written.
     */
    public static File report(Context context, String where, String reason,
                              BoardReading reading, Analysis analysis,
                              List<String> transcript, Bitmap frame) {
        synchronized (LOCK) {
            File folder = dir(context);
            String stamp = STAMP.format(new Date());
            File txt = new File(folder, BUNDLE_PREFIX + stamp + ".txt");

            StringBuilder body = new StringBuilder();
            body.append("time: ").append(HUMAN.format(new Date())).append('\n');
            body.append("where: ").append(where).append('\n');
            body.append("reason: ").append(reason == null ? "(none)" : reason).append('\n');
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

            Log.w(TAG, "report [" + where + "] " + reason
                    + (wroteText ? " -> " + txt.getAbsolutePath() : " (text write failed)")
                    + (frameName != null ? " + " + frameName : ""));
            prune(folder);
            return wroteText ? txt : null;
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

    /** Keep only the newest {@link #KEEP_BUNDLES} reports (each is a .txt and a .png). */
    private static void prune(File folder) {
        File[] files = folder.listFiles((d, name) -> name.startsWith(BUNDLE_PREFIX));
        if (files == null) {
            return;
        }
        List<File> sorted = new ArrayList<>(Arrays.asList(files));
        // Timestamped names sort chronologically; delete the oldest whole reports.
        sorted.sort(Comparator.comparing(File::getName));
        int keepFiles = KEEP_BUNDLES * 2;
        for (int i = 0; i < sorted.size() - keepFiles; i++) {
            //noinspection ResultOfMethodCallIgnored
            sorted.get(i).delete();
        }
    }
}
