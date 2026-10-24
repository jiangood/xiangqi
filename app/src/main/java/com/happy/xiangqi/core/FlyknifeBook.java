package com.happy.xiangqi.core;

import android.content.Context;
import android.util.Log;

import com.happy.xiangqi.engine.Position;
import com.happy.xiangqi.engine.Uci;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Optional position-keyed flyknife/opening hints.
 *
 * <p>Keys use the first two FEN fields (piece placement and side to move); move counters do not
 * affect the position. A record is only shown when its move is really playable in the position
 * that was just read: membership in {@link Position#legalMoves()} via {@link Uci#toMove}, the same
 * gate every engine recommendation passes. A book record is a repertoire hint, not proof of a
 * good move, so it can never turn a typo (or a wrapping move) into a suggestion the player cannot
 * make.
 *
 * <p>The asset intentionally starts empty: add only records whose source and redistribution
 * licence have been checked. A missing, empty or malformed book leaves engine advice untouched.
 *
 * <p>{@link #parse}, {@link #select} and {@link #formatHints} are pure so the JVM tests can
 * exercise them; only {@link #load} reads the asset. This is the same split as {@link Uci}, which
 * lives outside {@code PikafishEngine} for exactly that reason.
 */
public final class FlyknifeBook {

    /** Schema version understood by {@link #parse}; anything else is ignored as a whole. */
    public static final int FORMAT_VERSION = 1;

    /** How many matching records are shown; the floating caption is small. */
    public static final int MAX_HINTS = 3;

    private static final String ASSET = "flyknife_book.json";
    private static final String TAG = "FlyknifeBook";

    /** Parsed once per process: the asset ships with the APK and cannot change at runtime. */
    private static List<Hint> cached;

    private FlyknifeBook() {
    }

    /** One book record, already validated for shape and provenance. */
    public static final class Hint {
        /** FEN piece placement + side to move; the position the record applies to. */
        final String key;
        public final String move;
        public final String notation;
        public final String name;
        public final String source;
        public final String license;

        Hint(String key, String move, String notation, String name, String source, String license) {
            this.key = key;
            this.move = move;
            this.notation = notation;
            this.name = name;
            this.source = source;
            this.license = license;
        }

        public String displayText() {
            StringBuilder out = new StringBuilder("飞刀库：");
            if (!notation.isEmpty()) {
                out.append(notation);
            } else {
                out.append(move);
            }
            if (!name.isEmpty()) {
                out.append("（").append(name).append("）");
            }
            return out.toString();
        }
    }

    /**
     * The book shipped in the APK. Empty when the asset is absent, empty or malformed; the
     * failure is logged once and never escapes, because hints are optional.
     */
    public static List<Hint> load(Context context) {
        synchronized (FlyknifeBook.class) {
            if (cached != null) {
                return cached;
            }
            List<Hint> hints = Collections.emptyList();
            try (InputStream input = context.getAssets().open(ASSET);
                 BufferedReader reader = new BufferedReader(
                         new InputStreamReader(input, StandardCharsets.UTF_8))) {
                StringBuilder text = new StringBuilder();
                char[] buffer = new char[4096];
                int n;
                while ((n = reader.read(buffer)) >= 0) {
                    text.append(buffer, 0, n);
                }
                hints = Collections.unmodifiableList(parse(text.toString()));
            } catch (Exception e) {
                Log.w(TAG, "cannot read " + ASSET + "; engine advice is unaffected", e);
            }
            cached = hints;
            return hints;
        }
    }

    /** Hints for the position {@code fen}, after the legality gate and the display cap. */
    public static List<Hint> find(Context context, String fen) {
        return select(load(context), fen);
    }

    /**
     * Parse the book JSON into usable records. Skipped records are logged with their index so a
     * missing hint can be traced back to the typo that caused it; a bad {@code formatVersion}
     * discards the whole book rather than reading it with the wrong schema.
     */
    public static List<Hint> parse(String json) {
        if (json == null || json.trim().isEmpty()) {
            return Collections.emptyList();
        }
        try {
            JSONObject root = new JSONObject(json);
            int version = root.optInt("formatVersion", 0);
            if (version != FORMAT_VERSION) {
                Log.w(TAG, "unsupported flyknife formatVersion " + version + "; book ignored");
                return Collections.emptyList();
            }
            JSONArray entries = root.optJSONArray("entries");
            if (entries == null) {
                return Collections.emptyList();
            }
            List<Hint> hints = new ArrayList<>();
            for (int i = 0; i < entries.length(); i++) {
                JSONObject item = entries.optJSONObject(i);
                if (item == null) {
                    Log.w(TAG, "entry " + i + " is not an object; skipped");
                    continue;
                }
                String key = positionKey(item.optString("fen", ""));
                String move = item.optString("move", "").trim();
                String source = item.optString("source", "").trim();
                String license = item.optString("license", "").trim();
                if (key.isEmpty()) {
                    Log.w(TAG, "entry " + i + " has no usable fen; skipped");
                    continue;
                }
                if (!Uci.isMove(move)) {
                    Log.w(TAG, "entry " + i + " has no coordinate move; skipped");
                    continue;
                }
                if (source.isEmpty() || license.isEmpty()) {
                    Log.w(TAG, "entry " + i + " has no source/licence; skipped");
                    continue;
                }
                hints.add(new Hint(key, move,
                        item.optString("notation", "").trim(),
                        item.optString("name", "").trim(),
                        source, license));
            }
            return hints;
        } catch (Exception e) {
            Log.w(TAG, "cannot parse the flyknife book; book ignored", e);
            return Collections.emptyList();
        }
    }

    /**
     * The records for {@code fen}, keeping only those whose move is legal in that exact position.
     * The position in the record is not trusted for legality: the recognised board is what the
     * player is looking at, so that is what the move has to be playable in.
     */
    public static List<Hint> select(List<Hint> entries, String fen) {
        String key = positionKey(fen);
        if (key.isEmpty() || entries == null || entries.isEmpty()) {
            return Collections.emptyList();
        }
        Position pos = new Position();
        if (!pos.setFen(fen)) {
            return Collections.emptyList();
        }
        List<Hint> matches = new ArrayList<>();
        for (Hint hint : entries) {
            if (!key.equals(hint.key)) {
                continue;
            }
            if (Uci.toMove(hint.move, pos) == null) {
                Log.w(TAG, "book move " + hint.move + " is not legal in " + key + "; skipped");
                continue;
            }
            matches.add(hint);
            if (matches.size() == MAX_HINTS) {
                break;
            }
        }
        return matches;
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

    /** Piece placement + side to move, so move counters and the " - - " fields do not matter. */
    static String positionKey(String fen) {
        if (fen == null) {
            return "";
        }
        String trimmed = fen.trim();
        if (trimmed.isEmpty()) {
            return "";
        }
        String[] fields = trimmed.split("\\s+");
        if (fields.length < 2) {
            return "";
        }
        return fields[0] + " " + fields[1];
    }
}
