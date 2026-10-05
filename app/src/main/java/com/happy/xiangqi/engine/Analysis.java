package com.happy.xiangqi.engine;

import java.util.Collections;
import java.util.List;

public final class Analysis {
    public final String fen;
    public final MoveAdvice best;
    /**
     * Ranked engine candidates, best first. With a single-PV search this holds just
     * {@link #best}; with MultiPV it is the whole returned list.
     */
    public final List<MoveAdvice> candidates;
    public final int depth;
    public final long nodes;
    public final String engineName;
    public final long elapsedMs;

    public Analysis(String fen, MoveAdvice best, int depth,
                    long nodes, String engineName, long elapsedMs) {
        this(fen, best, best == null
                        ? Collections.<MoveAdvice>emptyList()
                        : Collections.singletonList(best),
                depth, nodes, engineName, elapsedMs);
    }

    public Analysis(String fen, MoveAdvice best, List<MoveAdvice> candidates, int depth,
                    long nodes, String engineName, long elapsedMs) {
        this.fen = fen;
        this.best = best;
        this.candidates = candidates;
        this.depth = depth;
        this.nodes = nodes;
        this.engineName = engineName;
        this.elapsedMs = elapsedMs;
    }
}
