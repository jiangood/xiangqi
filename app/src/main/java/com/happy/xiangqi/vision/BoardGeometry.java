package com.happy.xiangqi.vision;

/** Geometry of the 9x10 xiangqi lattice in screen pixels. */
public final class BoardGeometry {
    public final double originX;
    public final double originY;
    public final double stepX;
    public final double stepY;

    public BoardGeometry(double originX, double originY, double stepX, double stepY) {
        this.originX = originX;
        this.originY = originY;
        this.stepX = stepX;
        this.stepY = stepY;
    }

    public double centreX(int file) {
        return originX + stepX * file;
    }

    public double centreY(int rank) {
        return originY + stepY * rank;
    }

    /** Board width/height in pixels, used to scale overlays. */
    public double getWidthPx() {
        return stepX * 8;
    }

    public double getHeightPx() {
        return stepY * 9;
    }

    public BoardGeometry copyOf() {
        return new BoardGeometry(originX, originY, stepX, stepY);
    }

    /**
     * Layout of the reference 1080x2362 capture, expressed as fractions of the
     * screen so it scales to other resolutions. Overridable by the user in
     * CalibrationActivity, and refined from the actual capture at runtime.
     */
    public static final BoardGeometry DEFAULT = new BoardGeometry(
            70.5 / 1080.0,
            657.87 / 2362.0,
            117.29 / 1080.0,
            113.525 / 2362.0
    );

    public static BoardGeometry fromFractions(int w, int h, BoardGeometry g) {
        return new BoardGeometry(g.originX * w, g.originY * h, g.stepX * w, g.stepY * h);
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof BoardGeometry)) {
            return false;
        }
        BoardGeometry that = (BoardGeometry) o;
        return Double.compare(that.originX, originX) == 0
                && Double.compare(that.originY, originY) == 0
                && Double.compare(that.stepX, stepX) == 0
                && Double.compare(that.stepY, stepY) == 0;
    }

    @Override
    public int hashCode() {
        return java.util.Objects.hash(originX, originY, stepX, stepY);
    }

    @Override
    public String toString() {
        return "BoardGeometry(originX=" + originX + ", originY=" + originY
                + ", stepX=" + stepX + ", stepY=" + stepY + ")";
    }
}
