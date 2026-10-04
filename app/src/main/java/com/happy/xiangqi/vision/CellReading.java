package com.happy.xiangqi.vision;

import java.util.Objects;

/** What the recogniser found for one intersection. */
public final class CellReading {
    public final int file;
    public final int rank;
    /** null = no piece */
    public final String code;
    /** correlation of the winning template */
    public final float score;
    /**
     * How far the winning template is ahead of the best template belonging to a *different*
     * piece type. This, not {@link #score}, says whether the classification is trustworthy: a
     * crop can score poorly and still be unambiguous (see
     * {@code BoardRecogniser.marginThreshold}), whereas a genuine confusion sits right on top
     * of the runner-up.
     */
    public final float margin;
    public final float centreX;
    public final float centreY;
    /** local refinement relative to the predicted lattice */
    public final float offsetX;
    public final float offsetY;

    public CellReading(int file, int rank, String code, float score, float margin,
                       float centreX, float centreY, float offsetX, float offsetY) {
        this.file = file;
        this.rank = rank;
        this.code = code;
        this.score = score;
        this.margin = margin;
        this.centreX = centreX;
        this.centreY = centreY;
        this.offsetX = offsetX;
        this.offsetY = offsetY;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof CellReading)) {
            return false;
        }
        CellReading that = (CellReading) o;
        return file == that.file
                && rank == that.rank
                && Float.compare(that.score, score) == 0
                && Float.compare(that.margin, margin) == 0
                && Float.compare(that.centreX, centreX) == 0
                && Float.compare(that.centreY, centreY) == 0
                && Float.compare(that.offsetX, offsetX) == 0
                && Float.compare(that.offsetY, offsetY) == 0
                && Objects.equals(code, that.code);
    }

    @Override
    public int hashCode() {
        return Objects.hash(file, rank, code, score, margin, centreX, centreY, offsetX, offsetY);
    }

    @Override
    public String toString() {
        return "CellReading(file=" + file + ", rank=" + rank + ", code=" + code
                + ", score=" + score + ", margin=" + margin + ")";
    }
}
