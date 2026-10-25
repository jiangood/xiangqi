package bookgen;

import com.happy.xiangqi.engine.Notation;
import com.happy.xiangqi.engine.Position;

import java.io.File;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Reading CCPD records: which files are games, how their Big5 bodies decode, where the move text
 * starts, and how a Chinese move token maps to a move of the position.
 *
 * <p>Kept apart from {@link BookGenerator} so the reading rules - which records count, how a Big5
 * body decodes, how a Chinese move token resolves against a position - sit in one place instead of
 * being tangled with the aggregation and the SQLite writing.
 */
final class Corpus {

    /** Dataset directories that hold playable lines, in the order they are read. */
    static final String[] SUBSETS = {
            "\u958b\u5c40",      // 開局  opening variations
            "\u5c0d\u5c40",      // 對局  full games
            "\u4e2d\u5c40",      // 中局  midgame positions
            "\u5168\u76e4\u6230\u8853",  // 全盤戰術 full-board tactics
            "\u6b98\u5c40",      // 殘局  endgame studies
    };

    static final String START_PLACEMENT =
            "rnbakabnr/9/1c5c1/p1p1p1p1p/9/9/P1P1P1P1P/1C5C1/9/RNBAKABNR";

    private Corpus() {
    }

    /** Every {@code .pgn} under the dataset directories that exist, in a stable order. */
    static List<File> files(File dataset) {
        List<File> files = new ArrayList<>();
        for (String sub : SUBSETS) {
            File dir = new File(dataset, sub);
            if (dir.isDirectory()) {
                collect(dir, files);
            }
        }
        files.sort(Comparator.comparing(File::getPath));
        return files;
    }

    static void collect(File dir, List<File> out) {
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
    static String decode(File file) {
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
    static Position startPosition(String text) {
        String fen = header(text, "FEN");
        Position pos = new Position();
        if (fen == null || fen.trim().isEmpty()) {
            return pos.setFen(START_PLACEMENT + " w - - 0 1") ? pos : null;
        }
        return pos.setFen(fen) ? pos : null;
    }

    static String header(String text, String name) {
        String tag = "[" + name + " \"";
        int i = text.indexOf(tag);
        if (i < 0) {
            return null;
        }
        int start = i + tag.length();
        int end = text.indexOf('"', start);
        return end < 0 ? null : text.substring(start, end);
    }

    /** The move tokens of a record, in order, with numbering, results and comments removed. */
    static List<String> movetext(String text) {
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

    /**
     * The move {@code token} names in {@code pos}, or null when nothing (or more than one thing)
     * matches. Records add or drop the 前/后 prefix by their own rules, so it is ignored on both
     * sides — but only accepted when exactly one legal move still matches.
     */
    static Integer resolve(Position pos, String token) {
        String want = canon(token);
        int[] legal = pos.legalMoves();
        for (int m : legal) {
            if (canon(Notation.toChinese(pos, m)).equals(want)) {
                return m;
            }
        }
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
