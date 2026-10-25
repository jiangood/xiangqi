package bookgen;

import com.happy.xiangqi.engine.Position;
import com.happy.xiangqi.engine.Uci;

import java.io.File;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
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
 * <p>Records that start from an initial position (opening variations, full games, full-board
 * tactics) and records that start from a diagram (midgame and endgame studies) go through the
 * same path: the position is whatever the record's FEN says, and it is indexed under its own
 * hash, so the app finds it without knowing how the game got there. That is what makes a hint
 * possible after the opening as well.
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

        List<File> files = Corpus.files(dataset);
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
            String text = Corpus.decode(file);
            if (text == null) {
                continue;
            }
            Position pos = Corpus.startPosition(text);
            if (pos == null) {
                noFen++;
                continue;
            }
            List<String> tokens = Corpus.movetext(text);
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
                Integer move = Corpus.resolve(pos, token);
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
                meta(ins, "subsets", String.join(",", Corpus.SUBSETS));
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
}
