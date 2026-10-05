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
     * True when the capture shows the board rotated 180&deg;, i.e. red's back rank is at the top
     * of the screen. Screen file 0 always means "leftmost column"; this flag records how that
     * maps onto the engine's file and rank numbering. A board held the other way up is a
     * rotation, not a mirror, so both axes reverse: engine file {@code f} sits on screen file
     * {@code 8 - f}, engine rank {@code r} on screen rank {@code 9 - r}.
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

    /**
     * Engine file (0 = leftmost from Red's side, the engine's {@code a}) -> file within this
     * capture. A flipped capture is the board rotated 180&deg;, so the engine's file 0 appears
     * at the right of the screen.
     */
    public int screenFile(int engineFile) {
        return flipped ? 8 - engineFile : engineFile;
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
     * <p>The FEN starts at black's back rank (the engine's rank 0) and ends at red's. With the
     * normal layout (red at the bottom) that is the top of the screen, so screen ranks run 0..9;
     * a flipped capture is the board rotated 180&deg;, so its screen ranks run 9..0 and its
     * screen files 8..0. Both axes reverse, which is what keeps the position the engine sees the
     * same handedness as the position on the screen.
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
                String code = codeAt(screenFile(f), r);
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
