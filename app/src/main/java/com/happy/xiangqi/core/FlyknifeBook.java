package com.happy.xiangqi.core;

import android.content.Context;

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
 * <p>Keys use the first two FEN fields (piece placement and side to move); counters do not
 * affect the position. The asset intentionally starts empty: add only records whose source and
 * redistribution licence have been checked.
 */
public final class FlyknifeBook {
    private static final String ASSET = "flyknife_book.json";

    private FlyknifeBook() {}

    public static final class Hint {
        public final String move;
        public final String notation;
        public final String name;
        public final String source;
        public final String license;

        private Hint(JSONObject json) {
            move = json.optString("move", "").trim();
            notation = json.optString("notation", "").trim();
            name = json.optString("name", "").trim();
            source = json.optString("source", "").trim();
            license = json.optString("license", "").trim();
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

    public static List<Hint> find(Context context, String fen) {
        String key = positionKey(fen);
        if (key.isEmpty()) return Collections.emptyList();

        List<Hint> matches = new ArrayList<>();
        try (InputStream input = context.getAssets().open(ASSET);
             BufferedReader reader = new BufferedReader(
                     new InputStreamReader(input, StandardCharsets.UTF_8))) {
            StringBuilder text = new StringBuilder();
            char[] buffer = new char[4096];
            int n;
            while ((n = reader.read(buffer)) >= 0) text.append(buffer, 0, n);

            JSONArray entries = new JSONObject(text.toString()).optJSONArray("entries");
            if (entries == null) return Collections.emptyList();
            for (int i = 0; i < entries.length(); i++) {
                JSONObject item = entries.optJSONObject(i);
                if (item == null || !key.equals(positionKey(item.optString("fen", "")))) continue;
                String move = item.optString("move", "").trim();
                // Pikafish uses coordinate moves such as a0a1. Ignore malformed book records.
                if (!isCoordinateMove(move)) continue;
                String license = item.optString("license", "").trim();
                String source = item.optString("source", "").trim();
                if (license.isEmpty() || source.isEmpty()) continue;
                matches.add(new Hint(item));
            }
        } catch (Exception ignored) {
            // A missing or malformed optional book must never break engine advice.
        }
        return matches;
    }

    public static String formatHints(List<Hint> hints) {
        if (hints == null || hints.isEmpty()) return "";
        StringBuilder out = new StringBuilder();
        for (Hint hint : hints) {
            if (out.length() > 0) out.append('\n');
            out.append(hint.displayText());
        }
        return out.toString();
    }

    static boolean isCoordinateMove(String move) {
        return move != null && move.matches("[a-i][0-9][a-i][0-9]");
    }

    static String positionKey(String fen) {
        if (fen == null) return "";
        String trimmed = fen.trim();
        if (trimmed.isEmpty()) return "";
        String[] fields = trimmed.split("\\s+");
        if (fields.length < 2) return "";
        return fields[0] + " " + fields[1];
    }
}
