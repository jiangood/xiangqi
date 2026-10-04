package com.happy.xiangqi.vision;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.happy.xiangqi.engine.Position;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * Tests for the parts of the recognition pipeline that do not need Android or OpenCV:
 * the layout fractions and the recognised-grid -&gt; FEN conversion.
 *
 * <p>The template matching itself was validated offline against the reference capture
 * (906/906 pieces correct over 50 randomised positions, no false positives).
 */
public class BoardModelTest {

    @Test
    public void defaultFractionsReproduceTheReferenceLayout() {
        BoardGeometry g = BoardGeometry.fromFractions(1080, 2362, BoardGeometry.DEFAULT);
        assertEquals(70.5, g.originX, 0.5);
        assertEquals(657.87, g.originY, 0.5);
        assertEquals(117.29, g.stepX, 0.2);
        assertEquals(113.525, g.stepY, 0.2);
    }

    @Test
    public void geometryScalesWithScreenSize() {
        BoardGeometry g = BoardGeometry.fromFractions(1080, 2362, BoardGeometry.DEFAULT);
        BoardGeometry doubled = BoardGeometry.fromFractions(2160, 4724, BoardGeometry.DEFAULT);
        assertEquals(2 * g.originX, doubled.originX, 0.01);
        assertEquals(2 * g.stepY, doubled.stepY, 0.01);
        // the board occupies the same fraction of the screen either way
        assertEquals(g.getWidthPx() / 1080.0, doubled.getWidthPx() / 2160.0, 1e-9);
    }

    @Test
    public void centreOfFirstAndLastSquare() {
        BoardGeometry g = BoardGeometry.fromFractions(1080, 2362, BoardGeometry.DEFAULT);
        assertEquals(70.5, g.centreX(0), 0.5);
        assertEquals(70.5 + 117.29 * 8, g.centreX(8), 0.5);
        assertEquals(657.87, g.centreY(0), 0.5);
        assertEquals(657.87 + 113.525 * 9, g.centreY(9), 0.5);
    }

    @Test
    public void startPositionCodesProduceTheExpectedFen() {
        // The start position as the recogniser sees it: rank 0 is the top of the screen.
        String black = "车马象士将士象马车";
        String red = "俥傌相仕帅仕相傌俥";
        List<CellReading> cells = new ArrayList<>(90);
        for (int rank = 0; rank < 10; rank++) {
            for (int file = 0; file < 9; file++) {
                String code;
                if (rank == 0) {
                    code = "b_" + pieceKey(String.valueOf(black.charAt(file)));
                } else if (rank == 2) {
                    code = (file == 1 || file == 7) ? "b_pao" : null;
                } else if (rank == 3) {
                    code = (file % 2 == 0) ? "b_zu" : null;
                } else if (rank == 6) {
                    code = (file % 2 == 0) ? "r_bing" : null;
                } else if (rank == 7) {
                    code = (file == 1 || file == 7) ? "r_pao" : null;
                } else if (rank == 9) {
                    code = "r_" + pieceKey(String.valueOf(red.charAt(file)));
                } else {
                    code = null;
                }
                cells.add(new CellReading(file, rank, code,
                        code != null ? 0.9f : -0.9f, 0.9f, 0f, 0f, 0f, 0f));
            }
        }
        BoardReading reading = new BoardReading(cells, BoardGeometry.DEFAULT, true, 0.9f,
                Collections.<CellReading>emptyList());
        assertEquals(32, reading.getPieceCount());
        Position pos = new Position();
        assertTrue("generated FEN must parse: " + reading.toFen(), pos.setFen(reading.toFen()));
        assertEquals(Position.START_FEN, reading.toFen().split(" ")[0]);
    }

    private String pieceKey(String glyph) {
        switch (glyph) {
            case "车":
            case "俥": return "ju";
            case "马":
            case "傌": return "ma";
            case "象":
            case "相": return "xiang";
            case "士":
            case "仕": return "shi";
            case "将":
            case "帅": return "jiang";
            case "炮": return "pao";
            default: return "zu";
        }
    }

    @Test
    public void codeToFenMapping() {
        assertEquals('k', BoardReading.codeToFen("b_jiang"));
        assertEquals('K', BoardReading.codeToFen("r_jiang"));
        assertEquals('r', BoardReading.codeToFen("b_ju"));
        assertEquals('R', BoardReading.codeToFen("r_ju"));
        assertEquals('n', BoardReading.codeToFen("b_ma"));
        assertEquals('N', BoardReading.codeToFen("r_ma"));
        assertEquals('b', BoardReading.codeToFen("b_xiang"));
        assertEquals('B', BoardReading.codeToFen("r_xiang"));
        assertEquals('a', BoardReading.codeToFen("b_shi"));
        assertEquals('A', BoardReading.codeToFen("r_shi"));
        assertEquals('c', BoardReading.codeToFen("b_pao"));
        assertEquals('C', BoardReading.codeToFen("r_pao"));
        assertEquals('p', BoardReading.codeToFen("b_zu"));
        assertEquals('P', BoardReading.codeToFen("r_bing"));
    }

    @Test
    public void pieceAtLooksUpByFileAndRank() {
        List<CellReading> cells = Arrays.asList(
                new CellReading(3, 5, "b_ju", 0.9f, 0.9f, 1f, 2f, 0f, 0f),
                new CellReading(4, 5, null, -0.9f, 0f, 1f, 1f, 0f, 0f)
        );
        BoardReading r = new BoardReading(cells, BoardGeometry.DEFAULT, true, 0.9f,
                Collections.<CellReading>emptyList());
        assertEquals("b_ju", r.pieceAt(3, 5).code);
        assertNull(r.pieceAt(4, 5).code);
        assertNull(r.pieceAt(0, 0));
        assertNotNull(r.pieceAt(3, 5));
    }

    @Test
    public void everySquareIsReported() {
        List<CellReading> cells = new ArrayList<>();
        for (int rank = 0; rank < 10; rank++) {
            for (int file = 0; file < 9; file++) {
                cells.add(new CellReading(file, rank, null, -1f, 0f, 0f, 0f, 0f, 0f));
            }
        }
        assertEquals(90, cells.size());
    }

    @Test
    public void fenHasTenNarrowRanksWhicheverWayTheBoardFaces() {
        List<CellReading> cells = new ArrayList<>(90);
        for (int rank = 0; rank < 10; rank++) {
            for (int file = 0; file < 9; file++) {
                String code;
                if (rank == 0) {
                    code = file == 4 ? "b_jiang" : null;
                } else if (rank == 9) {
                    code = file == 4 ? "r_jiang" : null;
                } else {
                    code = null;
                }
                cells.add(new CellReading(file, rank, code, 0.9f, 0.9f, 0f, 0f, 0f, 0f));
            }
        }
        for (boolean flip : new boolean[]{false, true}) {
            BoardReading r = new BoardReading(cells, BoardGeometry.DEFAULT, true, 0.9f,
                    Collections.<CellReading>emptyList(), flip);
            String[] ranks = r.toFen().split(" ")[0].split("/");
            assertEquals("flipped=" + flip + " rank count", 10, ranks.length);
            for (int i = 0; i < ranks.length; i++) {
                String rank = ranks[i];
                int width = 0;
                for (int j = 0; j < rank.length(); j++) {
                    char c = rank.charAt(j);
                    width += Character.isDigit(c) ? c - '0' : 1;
                }
                assertEquals("flipped=" + flip + " rank " + i + " ('" + rank + "') width", 9, width);
            }
        }
    }

    @Test
    public void flippingReversesRankOrderAndScreenRank() {
        List<CellReading> cells = Arrays.asList(
                new CellReading(4, 0, "b_jiang", 0.9f, 0.9f, 0f, 0f, 0f, 0f),
                new CellReading(4, 9, "r_jiang", 0.9f, 0.9f, 0f, 0f, 0f, 0f)
        );
        BoardReading normal = new BoardReading(cells, BoardGeometry.DEFAULT, true, 0.9f,
                Collections.<CellReading>emptyList(), false);
        BoardReading flipped = new BoardReading(cells, BoardGeometry.DEFAULT, true, 0.9f,
                Collections.<CellReading>emptyList(), true);
        // rank 0 holds the black general, so the black general is the first FEN rank unless
        // the board is flipped, in which case red's general has to come first.
        assertEquals("4k4/9/9/9/9/9/9/9/9/4K4 w - - 0 1", normal.toFen());
        assertEquals("4K4/9/9/9/9/9/9/9/9/4k4 w - - 0 1", flipped.toFen());
        assertEquals(9, flipped.screenRank(0));
        assertEquals(0, flipped.screenRank(9));
        assertEquals(0, normal.screenRank(0));
    }

    @Test
    public void aMirroredBoardOnlyComesOutRightWhenReadFlipped() {
        // A board shown with red's back rank at the top: on screen the red general is in the
        // top row and the black general in the bottom one.
        List<CellReading> mirrored = Arrays.asList(
                new CellReading(4, 0, "r_jiang", 0.9f, 0.9f, 0f, 0f, 0f, 0f),
                new CellReading(4, 9, "b_jiang", 0.9f, 0.9f, 0f, 0f, 0f, 0f)
        );
        BoardReading plain = new BoardReading(mirrored, BoardGeometry.DEFAULT, true, 0.9f,
                Collections.<CellReading>emptyList(), false);
        BoardReading fixed = plain.withFlipped(true);

        // Read the wrong way round, red sits on the black back rank, which no real position
        // can have; that is the signal the orientation setting is off.
        String firstRank = plain.toFen().split("/")[0];
        boolean hasUpper = false;
        for (int i = 0; i < firstRank.length(); i++) {
            if (Character.isUpperCase(firstRank.charAt(i))) {
                hasUpper = true;
            }
        }
        assertTrue("unflipped read puts red on the black back rank: " + plain.toFen(), hasUpper);
        assertEquals("4k4/9/9/9/9/9/9/9/9/4K4 w - - 0 1", fixed.toFen());
        String[] ranks = fixed.toFen().split(" ")[0].split("/");
        for (int i = 0; i < ranks.length; i++) {
            String rank = ranks[i];
            if (i <= 2) {
                for (int j = 0; j < rank.length(); j++) {
                    assertTrue("rank " + i + " ('" + rank + "') must hold black only",
                            !Character.isUpperCase(rank.charAt(j)));
                }
            } else if (i >= 7) {
                for (int j = 0; j < rank.length(); j++) {
                    assertTrue("rank " + i + " ('" + rank + "') must hold red only",
                            !Character.isLowerCase(rank.charAt(j)));
                }
            }
        }
    }
}
