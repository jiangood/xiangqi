package com.happy.xiangqi.core;

import android.content.Context;
import android.content.res.AssetFileDescriptor;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.util.Log;

import com.happy.xiangqi.engine.Notation;
import com.happy.xiangqi.engine.Position;
import com.happy.xiangqi.engine.Uci;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Position-keyed opening hints out of the SQLite book shipped in the APK.
 *
 * <p>The book is keyed by {@link Position#hash()}, a 64-bit Zobrist value over the board and the
 * side to move: move counters are not part of it, so the same position is found however it was
 * reached. Rows hold coordinate moves only; the Chinese notation is rendered here, at lookup
 * time, from {@link Notation} — one copy of the notation rules, and no duplicated text in the
 * asset.
 *
 * <p>A row is only shown when its move is really playable in the position that was just read:
 * membership in {@link Position#legalMoves()} via {@link Uci#toMove}, the same gate every engine
 * recommendation passes. A book record is a repertoire hint, not proof of a good move, so it can
 * never turn a typo (or a wrapping move) into a suggestion the player cannot make.
 *
 * <p>The asset is derived from the Chinese Chess Practical Dataset (CCPD), CC BY 4.0; the
 * attribution and the licence travel inside the file in its {@code meta} and {@code books}
 * tables. {@link #attribution} reads them back for the UI. A missing, stale or unreadable book
 * leaves engine advice untouched.
 *
 * <p>{@link #rank} and {@link #formatHints} are pure so the JVM tests can exercise the gate and
 * the caption; only {@link #find} touches the file system and SQLite.
 */
public final class FlyknifeBook {

    /** Schema version understood by this reader; anything else is ignored as a whole. */
    public static final int FORMAT_VERSION = 1;

    /** How many matching records are shown; the floating caption is small. */
    public static final int MAX_HINTS = 3;

    private static final String ASSET = "opening_book.db";
    private static final String TAG = "FlyknifeBook";

    /** Best first, one row per distinct move. */
    private static final String QUERY =
            "select move from entries where hash = cast(? as integer) order by weight desc limit "
                    + MAX_HINTS;

    /** Opened once per process: the asset cannot change while the app is installed. */
    private static SQLiteDatabase cached;
    private static boolean attempted;
    private static String attribution = "";

    private FlyknifeBook() {
    }

    /** One book record, already checked for legality in the position being looked at. */
    public static final class Hint {
        public final String move;
        public final String notation;

        Hint(String move, String notation) {
            this.move = move;
            this.notation = notation;
        }

        public String displayText() {
            return "飞刀库：" + (notation.isEmpty() ? move : notation);
        }
    }

    /** Hints for the position {@code fen}, after the legality gate and the display cap. */
    public static List<Hint> find(Context context, String fen) {
        Position pos = new Position();
        if (!pos.setFen(fen)) {
            return Collections.emptyList();
        }
        SQLiteDatabase db = database(context);
        if (db == null) {
            return Collections.emptyList();
        }
        List<String> moves = new ArrayList<>();
        try (Cursor cursor = db.rawQuery(QUERY, new String[] {Long.toString(pos.hash())})) {
            while (cursor.moveToNext()) {
                moves.add(cursor.getString(0));
            }
        } catch (Exception e) {
            Log.w(TAG, "cannot read the opening book; engine advice is unaffected", e);
            return Collections.emptyList();
        }
        return rank(moves, pos);
    }

    /**
     * Turn book rows, best first, into hints: drop every move the position does not allow, render
     * the notation, and keep at most {@link #MAX_HINTS}.
     *
     * <p>Pure, and the only place a row becomes something the player sees, so the JVM tests can
     * pin the gate on a position the tests build themselves.
     */
    public static List<Hint> rank(List<String> moves, Position pos) {
        if (moves == null || moves.isEmpty() || pos == null) {
            return Collections.emptyList();
        }
        List<Hint> hints = new ArrayList<>();
        for (String move : moves) {
            Integer m = Uci.toMove(move, pos);
            if (m == null) {
                Log.w(TAG, "book move " + move + " is not legal here; skipped");
                continue;
            }
            hints.add(new Hint(move, Notation.toChinese(pos, m)));
            if (hints.size() == MAX_HINTS) {
                break;
            }
        }
        return hints;
    }

    /** One "飞刀库：…" line per hint, or "" when there is nothing to show. */
    public static String formatHints(List<Hint> hints) {
        if (hints == null || hints.isEmpty()) {
            return "";
        }
        StringBuilder out = new StringBuilder();
        for (Hint hint : hints) {
            if (out.length() > 0) {
                out.append('\n');
            }
            out.append(hint.displayText());
        }
        return out.toString();
    }

    /**
     * The book's own attribution line, read from the database. CC BY 4.0 requires the credit to
     * reach the user, so this is what a settings screen shows next to the feature.
     */
    public static String attribution(Context context) {
        database(context);
        synchronized (FlyknifeBook.class) {
            return attribution;
        }
    }

    /**
     * The book's read-only handle, or null when the asset is absent or not the schema this
     * reader understands. The failure is logged once and never escapes: hints are optional.
     */
    private static SQLiteDatabase database(Context context) {
        synchronized (FlyknifeBook.class) {
            if (attempted) {
                return cached;
            }
            attempted = true;
            try {
                File file = installedCopy(context);
                SQLiteDatabase db = SQLiteDatabase.openDatabase(
                        file.getPath(), null, SQLiteDatabase.OPEN_READONLY);
                String version = meta(db, "formatVersion");
                if (!Integer.toString(FORMAT_VERSION).equals(version)) {
                    Log.w(TAG, "unsupported opening book formatVersion " + version + "; book ignored");
                    db.close();
                    return null;
                }
                attribution = meta(db, "attribution");
                cached = db;
            } catch (Exception e) {
                Log.w(TAG, "cannot open " + ASSET + "; engine advice is unaffected", e);
            }
            return cached;
        }
    }

    private static String meta(SQLiteDatabase db, String key) {
        try (Cursor cursor = db.rawQuery(
                "select value from meta where key = ?", new String[] {key})) {
            return cursor.moveToFirst() ? cursor.getString(0) : "";
        }
    }

    /**
     * SQLite needs a real file, so the asset is copied into {@code filesDir} the first time and
     * again after an upgrade. The APK stores {@code .db} uncompressed (see
     * {@code androidResources.noCompress}), which lets the length in the archive be compared
     * without reading the payload.
     */
    private static File installedCopy(Context context) throws IOException {
        File dir = context.getFilesDir();
        if (dir == null) {
            throw new IOException("no files directory");
        }
        File out = new File(dir, ASSET);
        long length = assetLength(context);
        if (length > 0 && out.isFile() && out.length() == length) {
            return out;
        }
        File tmp = new File(dir, ASSET + ".tmp");
        try (InputStream in = context.getAssets().open(ASSET);
             OutputStream os = new FileOutputStream(tmp)) {
            byte[] buffer = new byte[1 << 16];
            int n;
            while ((n = in.read(buffer)) >= 0) {
                os.write(buffer, 0, n);
            }
        }
        if (!tmp.renameTo(out) && !(out.delete() && tmp.renameTo(out))) {
            throw new IOException("cannot install " + out);
        }
        return out;
    }

    /** Length of the asset in the APK, or -1 when it cannot be read without unpacking it. */
    private static long assetLength(Context context) {
        try (AssetFileDescriptor fd = context.getAssets().openFd(ASSET)) {
            return fd.getLength();
        } catch (FileNotFoundException e) {
            return -1;
        } catch (IOException e) {
            return -1;
        }
    }
}
