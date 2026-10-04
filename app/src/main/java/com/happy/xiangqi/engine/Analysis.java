package com.happy.xiangqi.engine;

import java.util.List;

public final class Analysis {
    public final String fen;
    public final MoveAdvice best;
    public final List<MoveAdvice> alternatives;
    public final int depth;
    public final long nodes;
    public final String engineName;
    public final long elapsedMs;

    public Analysis(String fen, MoveAdvice best, List<MoveAdvice> alternatives, int depth,
                    long nodes, String engineName, long elapsedMs) {
        this.fen = fen;
        this.best = best;
        this.alternatives = alternatives;
        this.depth = depth;
        this.nodes = nodes;
        this.engineName = engineName;
        this.elapsedMs = elapsedMs;
    }
}
