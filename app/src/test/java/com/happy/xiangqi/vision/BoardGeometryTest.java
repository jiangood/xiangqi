package com.happy.xiangqi.vision;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

/**
 * The screen-fraction layout behind {@link BoardGeometry}: the reference defaults, how they
 * scale with the screen, and where the intersections land.
 */
public class BoardGeometryTest {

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
    public void centresFollowTheReferenceLattice() {
        BoardGeometry g = BoardGeometry.fromFractions(1080, 2362, BoardGeometry.DEFAULT);
        assertEquals(70.5, g.centreX(0), 0.5);
        assertEquals(70.5 + 117.29 * 8, g.centreX(8), 0.5);
        assertEquals(657.87, g.centreY(0), 0.5);
        assertEquals(657.87 + 113.525 * 9, g.centreY(9), 0.5);
    }
}
