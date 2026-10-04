package com.happy.xiangqi.engine;

import java.util.List;

/** One engine recommendation. */
public final class MoveAdvice {
    public final int move;
    public final String uci;
    public final String chinese;
    public final Integer scoreCp;
    public final Integer mateIn;
    public final List<String> pv;
    public final String ponderUci;

    public MoveAdvice(int move, String uci, String chinese, Integer scoreCp, Integer mateIn,
                      List<String> pv) {
        this(move, uci, chinese, scoreCp, mateIn, pv, null);
    }

    public MoveAdvice(int move, String uci, String chinese, Integer scoreCp, Integer mateIn,
                      List<String> pv, String ponderUci) {
        this.move = move;
        this.uci = uci;
        this.chinese = chinese;
        this.scoreCp = scoreCp;
        this.mateIn = mateIn;
        this.pv = pv;
        this.ponderUci = ponderUci;
    }

    /** Score from the side-to-move's point of view, in centipawns. */
    public String scoreText() {
        if (mateIn != null && mateIn > 0) {
            return "绝杀 " + mateIn + " 步";
        }
        if (mateIn != null && mateIn < 0) {
            return "被杀 " + (-mateIn) + " 步";
        }
        if (scoreCp != null) {
            return String.format("%+.1f", scoreCp / 100.0);
        }
        return "—";
    }
}
