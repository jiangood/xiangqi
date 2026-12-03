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
    /**
     * True when the engine answered {@code bestmove (none)}: the side to move has no legal move
     * (checkmate, stalemate, or a "dead general"). This is the one case where {@link #best} being
     * null is a real result rather than an engine fault, so the caller can say "no move" instead
     * of "the engine died". An engine that stops without a bestmove line at all never reaches
     * here — {@code PikafishEngine.analyse} throws instead.
     */
    public final boolean noLegalMoves;
    /**
     * True when this answer came from the optional server engine rather than the bundled child
     * process. Diagnostics use it to decide whether there is a local UCI transcript to attach.
     */
    public final boolean fromServer;
    /**
     * Wall-clock time of the HTTP round trip to the server engine, in milliseconds, or {@code 0}
     * when the answer came from the bundled engine. It includes the server's own search time, so
     * it is what the user actually waited for, not just the search.
     */
    public final long serverRoundTripMs;

    public Analysis(String fen, MoveAdvice best, int depth,
                    long nodes, String engineName, long elapsedMs) {
        this(fen, best, best == null
                        ? Collections.<MoveAdvice>emptyList()
                        : Collections.singletonList(best),
                depth, nodes, engineName, elapsedMs, false);
    }

    public Analysis(String fen, MoveAdvice best, List<MoveAdvice> candidates, int depth,
                    long nodes, String engineName, long elapsedMs) {
        this(fen, best, candidates, depth, nodes, engineName, elapsedMs, false);
    }

    public Analysis(String fen, MoveAdvice best, List<MoveAdvice> candidates, int depth,
                    long nodes, String engineName, long elapsedMs, boolean noLegalMoves) {
        this(fen, best, candidates, depth, nodes, engineName, elapsedMs, noLegalMoves, false);
    }

    public Analysis(String fen, MoveAdvice best, List<MoveAdvice> candidates, int depth,
                    long nodes, String engineName, long elapsedMs, boolean noLegalMoves,
                    boolean fromServer) {
        this(fen, best, candidates, depth, nodes, engineName, elapsedMs, noLegalMoves,
                fromServer, 0L);
    }

    public Analysis(String fen, MoveAdvice best, List<MoveAdvice> candidates, int depth,
                    long nodes, String engineName, long elapsedMs, boolean noLegalMoves,
                    boolean fromServer, long serverRoundTripMs) {
        this.fen = fen;
        this.best = best;
        this.candidates = candidates;
        this.depth = depth;
        this.nodes = nodes;
        this.engineName = engineName;
        this.elapsedMs = elapsedMs;
        this.noLegalMoves = noLegalMoves;
        this.fromServer = fromServer;
        this.serverRoundTripMs = serverRoundTripMs;
    }
}
