package bookgen;

import com.happy.xiangqi.engine.Notation;
import com.happy.xiangqi.engine.Position;
import com.happy.xiangqi.engine.Uci;

import java.io.File;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Builds {@code app/src/main/assets/opening_book.db} out of CCPD records.
 *
 * <p>Run it with {@code .\gradlew.bat :app:buildOpeningBook -Pccpd=<Dataset dir>}. The generator
 * replays every record through the shipping {@link Position}, so a record only becomes a row when
 * its move is really playable in the position it is stored against; the Chinese notation is
 * rendered at lookup time, not stored, which keeps the asset small.
 *
 * <p>Records that start from an initial position (開局, 對局, 全盤戰術) and records that start from
 * a diagram (中局, 殘局) go through the same path: the position is whatever the record's FEN says,
 * and it is indexed under its own hash, so the app finds it without knowing how the game got
 * there. That is what makes a hint possible after the opening as well.
 *
 * <p>CCPD is CC BY 4.0: the {@code meta} and {@code books} tables carry the attribution and the
 * licence, and {@code docs/FLYKNIFE_BOOK.md} repeats them for readers of the repository.
 */
public final class BookGenerator {

    /**
     * Plies of each record that go into the book. Records that start from the initial position
     * therefore cover the opening; the midgame and endgame subsets start from their own
     * position, so 24 plies there is roughly a dozen moves past the diagram.
     */
    private static final int DEFAULT_MAX_PLY = 24;
    /** Moves kept per position, most played first. */
    private static final int DEFAULT_TOP = 3;

    /**
     * Dataset directories that hold playable lines. 中局 and 殘局 records start from a FEN in the
     * middle of a game, which is what makes the book useful after the opening: the app looks a
     * position up by its own key, so it never needs to know how the board was reached.
     */
    private static final String[] SUBSETS = {
            "\u958b\u5c40",      // 開局  opening variations
            "\u5c0d\u5c40",      // 對局  full games
            "\u4e2d\u5c40",      // 中局  midgame positions
            "\u5168\u76e4\u6230\u8853",  // 全盤戰術 full-board tactics
            "\u6b98\u5c40",      // 殘局  endgame studies
    };

    private static final String START_PLACEMENT =
            "rnbakabnr/9/1c5c1/p1p1p1p1p/9/9/P1P1P1P1P/1C5C1/9/RNBAKABNR";
    private static final String SOURCE =
            "https://github.com/Yvonne761/Chinese-Chess-Practical-Dataset";
    private static final String LICENSE = "CC BY 4.0";
    private static final String ATTRIBUTION =
            "Chinese Chess Practical Dataset (CCPD), Yu-Han Tseng and Bo-Nian Chen, CC BY 4.0. "
                    + "Positions were extracted, de-duplicated, capped and re-keyed for this app.";

    private BookGenerator() {
    }

    public static void main(String[] args) throws Exception {
        if (args.length < 1) {
            System.out.println("usage: BookGenerator <ccpd dataset dir> [out.db] [maxPly] [topMoves]");
            return;
        }
        File dataset = new File(args[0]);
        File out = new File(args.length > 1 ? args[1] : "app/src/main/assets/opening_book.db");
        int maxPly = args.length > 2 ? Integer.parseInt(args[2]) : DEFAULT_MAX_PLY;
        int top = args.length > 3 ? Integer.parseInt(args[3]) : DEFAULT_TOP;

        List<File> files = new ArrayList<>();
        for (String sub : SUBSETS) {
            File dir = new File(dataset, sub);
            if (dir.isDirectory()) {
                collect(dir, files);
            }
        }
        files.sort(Comparator.comparing(File::getPath));
        System.out.println("pgn files: " + files.size());

        Map<Long, Map<String, int[]>> positions = new HashMap<>();
        // Games that reached each position, including the moves the top-N cut removed: a share
        // like "51%" is only honest if the denominator is every move played here, not the sum of
        // the three that were kept.
        Map<Long, Integer> totals = new HashMap<>();
        Set<String> seen = new HashSet<>();
        int games = 0;
        int duplicates = 0;
        int plies = 0;
        int matched = 0;
        int stopped = 0;
        int noFen = 0;

        for (File file : files) {
            String text = decode(file);
            if (text == null) {
                continue;
            }
            Position pos = startPosition(text);
            if (pos == null) {
                noFen++;
                continue;
            }
            List<String> tokens = movetext(text);
            if (tokens.size() < 6) {
                continue;
            }
            // Two records are the same record when they start from the same position and play
            // the same moves. The start has to be part of the key: a midgame diagram that repeats
            // a common opening position is not the same game.
            String signature = pos.fen() + " | "
                    + String.join(" ", tokens.subList(0, Math.min(maxPly, tokens.size())));
            if (!seen.add(signature)) {
                duplicates++;
                continue;
            }
            games++;

            boolean complete = true;
            for (int ply = 0; ply < Math.min(maxPly, tokens.size()); ply++) {
                String token = tokens.get(ply);
                plies++;
                Integer move = resolve(pos, token);
                if (move == null) {
                    complete = false;
                    break;
                }
                matched++;
                long hash = pos.hash();
                Map<String, int[]> moves =
                        positions.computeIfAbsent(hash, k -> new LinkedHashMap<>());
                String uci = pos.toUci(move);
                int[] stat = moves.get(uci);
                if (stat == null) {
                    moves.put(uci, new int[] {1, ply});
                } else {
                    stat[0]++;
                    stat[1] = Math.min(stat[1], ply);
                }
                totals.merge(hash, 1, Integer::sum);
                pos.makeMove(move);
            }
            if (!complete) {
                stopped++;
            }
        }

        List<long[]> order = new ArrayList<>();
        int rows = 0;
        for (Map<String, int[]> moves : positions.values()) {
            List<Map.Entry<String, int[]>> ranked = new ArrayList<>(moves.entrySet());
            ranked.sort((a, b) -> {
                int byCount = Integer.compare(b.getValue()[0], a.getValue()[0]);
                return byCount != 0 ? byCount : a.getKey().compareTo(b.getKey());
            });
            for (int i = 0; i < Math.min(top, ranked.size()); i++) {
                rows++;
            }
        }
        System.out.println("games=" + games + " duplicates=" + duplicates
                + " unusableFen=" + noFen + " plies=" + plies + " matched=" + matched
                + " stopped=" + stopped + " positions=" + positions.size() + " rows=" + rows);

        write(out, positions, totals, top, maxPly, games, duplicates, rows);

        Set<String> allMoves = new HashSet<>();
        for (Map<String, int[]> moves : positions.values()) {
            allMoves.addAll(moves.keySet());
        }
        for (String move : allMoves) {
            if (!Uci.isMove(move)) {
                throw new IllegalStateException("generated a bad move: " + move);
            }
        }
        System.out.println("db: " + out + " bytes=" + out.length()
                + " distinctMoves=" + allMoves.size());
    }

    private static void write(File out, Map<Long, Map<String, int[]>> positions,
                              Map<Long, Integer> totals, int top,
                              int maxPly, int games, int duplicates, int rows) throws Exception {
        File dir = out.getParentFile();
        if (dir != null) {
            dir.mkdirs();
        }
        if (out.exists() && !out.delete()) {
            throw new IllegalStateException("cannot replace " + out);
        }
        Class.forName("org.sqlite.JDBC");
        try (Connection db = DriverManager.getConnection("jdbc:sqlite:" + out.getAbsolutePath())) {
            try (Statement st = db.createStatement()) {
                st.execute("create table meta (key text primary key, value text not null)");
                st.execute("create table books (id integer primary key, name text not null, "
                        + "kind text not null, source text not null, license text not null, "
                        + "attribution text not null)");
                st.execute("create table entries (hash integer not null, move text not null, "
                        + "weight integer not null, total integer not null, ply integer not null, "
                        + "primary key (hash, move)) without rowid");
                st.execute("create index entries_by_move on entries (move)");
            }
            db.setAutoCommit(false);
            try (PreparedStatement ins = db.prepareStatement(
                    "insert into meta (key, value) values (?, ?)")) {
                meta(ins, "formatVersion", "1");
                meta(ins, "generated", Instant.now().toString());
                meta(ins, "generator", "bookgen.BookGenerator");
                meta(ins, "source", SOURCE);
                meta(ins, "license", LICENSE);
                meta(ins, "attribution", ATTRIBUTION);
                meta(ins, "maxPly", Integer.toString(maxPly));
                meta(ins, "topMoves", Integer.toString(top));
                meta(ins, "subsets", String.join(",", SUBSETS));
                meta(ins, "games", Integer.toString(games));
                meta(ins, "duplicateGames", Integer.toString(duplicates));
                meta(ins, "positions", Integer.toString(positions.size()));
                meta(ins, "rows", Integer.toString(rows));
            }
            try (PreparedStatement ins = db.prepareStatement(
                    "insert into books (id, name, kind, source, license, attribution) "
                            + "values (1, ?, ?, ?, ?, ?)")) {
                ins.setString(1, "CCPD repertoire");
                ins.setString(2, "positions");
                ins.setString(3, SOURCE);
                ins.setString(4, LICENSE);
                ins.setString(5, ATTRIBUTION);
                ins.executeUpdate();
            }
            try (PreparedStatement ins = db.prepareStatement(
                    "insert into entries (hash, move, weight, total, ply) values (?, ?, ?, ?, ?)")) {
                List<Long> hashes = new ArrayList<>(positions.keySet());
                Collections.sort(hashes);
                for (long hash : hashes) {
                    List<Map.Entry<String, int[]>> ranked =
                            new ArrayList<>(positions.get(hash).entrySet());
                    ranked.sort((a, b) -> {
                        int byCount = Integer.compare(b.getValue()[0], a.getValue()[0]);
                        return byCount != 0 ? byCount : a.getKey().compareTo(b.getKey());
                    });
                    int total = totals.getOrDefault(hash, 0);
                    for (int i = 0; i < Math.min(top, ranked.size()); i++) {
                        Map.Entry<String, int[]> e = ranked.get(i);
                        ins.setLong(1, hash);
                        ins.setString(2, e.getKey());
                        ins.setInt(3, e.getValue()[0]);
                        ins.setInt(4, total);
                        ins.setInt(5, e.getValue()[1]);
                        ins.addBatch();
                    }
                }
                ins.executeBatch();
            }
            db.commit();
            db.setAutoCommit(true);
            try (Statement st = db.createStatement()) {
                st.execute("vacuum");
            }
        }
    }

    private static void meta(PreparedStatement ins, String key, String value) throws Exception {
        ins.setString(1, key);
        ins.setString(2, value);
        ins.executeUpdate();
    }

    private static void collect(File dir, List<File> out) {
        File[] kids = dir.listFiles();
        if (kids == null) {
            return;
        }
        for (File kid : kids) {
            if (kid.isDirectory()) {
                collect(kid, out);
            } else if (kid.getName().endsWith(".pgn")) {
                out.add(kid);
            }
        }
    }

    /** CCPD game bodies are Big5; anything already UTF-8 wins. */
    private static String decode(File file) {
        try {
            byte[] bytes = Files.readAllBytes(file.toPath());
            try {
                return StandardCharsets.UTF_8.newDecoder()
                        .onMalformedInput(CodingErrorAction.REPORT)
                        .onUnmappableCharacter(CodingErrorAction.REPORT)
                        .decode(ByteBuffer.wrap(bytes)).toString();
            } catch (CharacterCodingException e) {
                return new String(bytes, Charset.forName("Big5"));
            }
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * The position a record starts from: its {@code FEN} header when it has one (midgame and
     * endgame records do), the initial position otherwise. Null when the header cannot be
     * parsed, which drops the record rather than indexing moves against the wrong board.
     */
    private static Position startPosition(String text) {
        String fen = header(text, "FEN");
        Position pos = new Position();
        if (fen == null || fen.trim().isEmpty()) {
            return pos.setFen(START_PLACEMENT + " w - - 0 1") ? pos : null;
        }
        return pos.setFen(fen) ? pos : null;
    }

    private static String header(String text, String name) {
        String tag = "[" + name + " \"";
        int i = text.indexOf(tag);
        if (i < 0) {
            return null;
        }
        int start = i + tag.length();
        int end = text.indexOf('"', start);
        return end < 0 ? null : text.substring(start, end);
    }

    private static List<String> movetext(String text) {
        int fen = text.indexOf("[FEN");
        int body;
        if (fen < 0) {
            int headers = text.lastIndexOf(']');
            body = headers < 0 ? 0 : text.indexOf('\n', headers) + 1;
        } else {
            body = text.indexOf("\n\n", fen);
        }
        String rest = body < 0 ? text : text.substring(body);
        rest = rest.replaceAll("\\{[^}]*}", " ").replaceAll("\\([^)]*\\)", " ");
        List<String> out = new ArrayList<>();
        for (String token : rest.split("\\s+")) {
            String t = token.replaceAll("^\\d+\\.+", "").replaceAll("[+#!?*%\"\\]]+$", "");
            if (t.isEmpty() || t.matches("\\d+[-/]\\d+")) {
                continue;
            }
            if (!containsHan(t)) {
                continue;
            }
            out.add(t);
        }
        return out;
    }

    private static boolean containsHan(String s) {
        for (char c : s.toCharArray()) {
            if (Character.UnicodeScript.of(c) == Character.UnicodeScript.HAN) {
                return true;
            }
        }
        return false;
    }

    private static Integer resolve(Position pos, String token) {
        String want = canon(token);
        int[] legal = pos.legalMoves();
        for (int m : legal) {
            if (canon(Notation.toChinese(pos, m)).equals(want)) {
                return m;
            }
        }
        // Records add or drop the 前/后 prefix by their own rules; ignore it on both sides but
        // only when exactly one legal move still matches.
        String bare = stripPrefix(want);
        Integer only = null;
        int count = 0;
        for (int m : legal) {
            if (stripPrefix(canon(Notation.toChinese(pos, m))).equals(bare)) {
                only = m;
                count++;
            }
        }
        return count == 1 ? only : null;
    }

    private static String stripPrefix(String s) {
        if (!s.isEmpty() && (s.charAt(0) == '\u524d' || s.charAt(0) == '\u540e'
                || s.charAt(0) == '\u4e2d')) {
            return s.substring(1);
        }
        return s;
    }

    /** Fold traditional/simplified pairs and full-width digits so both spellings compare equal. */
    private static String canon(String s) {
        StringBuilder b = new StringBuilder();
        for (char c : s.toCharArray()) {
            char x = c;
            if (x >= '\uff10' && x <= '\uff19') {
                x = (char) ('0' + (x - '\uff10'));
            }
            switch (x) {
                case '\u8eca': case '\u4fe5': x = '\u8f66'; break; // 車俥 -> 车
                case '\u99ac': case '\u508c': x = '\u9a6c'; break; // 馬傌 -> 马
                case '\u7832': case '\u70ae': x = '\u70ae'; break; // 砲炮 -> 炮
                case '\u5c06': case '\u5e25': case '\u5e05': x = '\u5c06'; break; // 將帥帅 -> 将
                case '\u4ed5': case '\u58eb': x = '\u58eb'; break; // 仕士 -> 士
                case '\u76f8': case '\u8c61': x = '\u76f8'; break; // 相象 -> 相
                case '\u5175': case '\u5352': x = '\u5175'; break; // 兵卒 -> 兵
                case '\u9032': case '\u8fdb': x = '\u8fdb'; break; // 進进 -> 进
                case '\u5f8c': case '\u540e': x = '\u540e'; break; // 後后 -> 后
                default: break;
            }
            b.append(x);
        }
        return b.toString();
    }
}
