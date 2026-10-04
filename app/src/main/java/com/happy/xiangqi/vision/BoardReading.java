package com.happy.xiangqi.vision;

import java.util.List;

/** A recognised board plus a confidence measure. */
public final class BoardReading {
    public final List<CellReading> cells;
    public final BoardGeometry geometry;
    public final boolean redSideToMove;
    public final float confidence;
    public final List<CellReading> ambiguous;
    /**
     * True when the capture shows the board the other way round, i.e. red's back rank is at
     * the top of the screen. Rank 0 always means "top row of the screen"; this flag records
     * how that maps onto the engine's rank numbering.
     */
    public final boolean flipped;

    public BoardReading(List<CellReading> cells, BoardGeometry geometry, boolean redSideToMove,
                        float confidence, List<CellReading> ambiguous) {
        this(cells, geometry, redSideToMove, confidence, ambiguous, false);
    }

    public BoardReading(List<CellReading> cells, BoardGeometry geometry, boolean redSideToMove,
                        float confidence, List<CellReading> ambiguous, boolean flipped) {
        this.cells = cells;
        this.geometry = geometry;
        this.redSideToMove = redSideToMove;
        this.confidence = confidence;
        this.ambiguous = ambiguous;
        this.flipped = flipped;
    }

    public CellReading pieceAt(int file, int rank) {
        for (CellReading cell : cells) {
            if (cell.file == file && cell.rank == rank) {
                return cell;
            }
        }
        return null;
    }

    public int getPieceCount() {
        int n = 0;
        for (CellReading cell : cells) {
            if (cell.code != null) {
                n++;
            }
        }
        return n;
    }

    /** Engine rank (0 = black's back rank) -> rank within this capture. */
    public int screenRank(int engineRank) {
        return flipped ? 9 - engineRank : engineRank;
    }

    /** This reading with the board orientation set the other way up. */
    public BoardReading withFlipped(boolean value) {
        return new BoardReading(cells, geometry, redSideToMove, confidence, ambiguous, value);
    }

    /** This reading with the side to move set explicitly. */
    public BoardReading withRedSideToMove(boolean red) {
        return new BoardReading(cells, geometry, red, confidence, ambiguous, flipped);
    }

    /** This reading with the confidence and ambiguous set replaced. */
    public BoardReading withResult(float confidence, List<CellReading> ambiguous) {
        return new BoardReading(cells, geometry, redSideToMove, confidence, ambiguous, flipped);
    }

    private String codeAt(int file, int rank) {
        for (CellReading cell : cells) {
            if (cell.file == file && cell.rank == rank) {
                return cell.code;
            }
        }
        return null;
    }

    /**
     * Build a FEN string from the recognised grid.
     *
     * <p>A FEN lists red's back rank first, which is rank 9 of the engine's numbering. With the
     * normal layout (red at the bottom) that is the bottom row of the screen, so rank 0 is
     * written first; with a flipped board the top row is rank 9 and the order reverses.
     */
    public String toFen() {
        StringBuilder whole = new StringBuilder();
        int start = flipped ? 9 : 0;
        int end = flipped ? -1 : 10;
        int step = flipped ? -1 : 1;
        boolean first = true;
        for (int r = start; r != end; r += step) {
            if (!first) {
                whole.append('/');
            }
            first = false;
            StringBuilder sb = new StringBuilder();
            int run = 0;
            for (int f = 0; f < 9; f++) {
                String code = codeAt(f, r);
                if (code == null) {
                    run++;
                } else {
                    if (run > 0) {
                        sb.append(run);
                        run = 0;
                    }
                    sb.append(codeToFen(code));
                }
            }
            if (run > 0) {
                sb.append(run);
            }
            whole.append(sb);
        }
        return whole + (redSideToMove ? " w" : " b") + " - - 0 1";
    }

    /**
     * Template code -> FEN letter. The template files are named after the game
     * glyphs, so the mapping stays explicit and reviewable.
     */
    public static char codeToFen(String code) {
        int underscore = code.indexOf('_');
        String suffix = underscore >= 0 ? code.substring(underscore + 1) : code;
        char base;
        switch (suffix) {
            case "ju": base = 'r'; break;
            case "ma": base = 'n'; break;
            case "xiang": base = 'b'; break;
            case "shi": base = 'a'; break;
            case "jiang": base = 'k'; break;
            case "pao": base = 'c'; break;
            case "bing":
            case "zu": base = 'p'; break;
            default: base = 'p'; break;
        }
        return code.startsWith("b_") ? base : Character.toUpperCase(base);
    }
}
