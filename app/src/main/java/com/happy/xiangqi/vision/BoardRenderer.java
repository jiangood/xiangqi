package com.happy.xiangqi.vision;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Typeface;

import com.happy.xiangqi.engine.Board;
import com.happy.xiangqi.engine.Move;

/**
 * Draws a recognised board over a screenshot so a person can check the reading.
 *
 * <p>Shared by the calibration screen and the share flow, which need the same picture: which
 * squares were read, what each one was read as, and where the recommended move goes.
 */
public final class BoardRenderer {

    private static final int OK = 0xFF00E676;
    private static final int WEAK = 0xFFFF5252;
    private static final int FROM = 0xFF2196F3;
    private static final int TO = 0xFFFF9800;
    private static final int ARROW = 0xFFFFFFFF;

    /**
     * A piece whose winning template is less than this far ahead of the best rival piece type
     * is drawn as suspect. Matches {@code BoardRecogniser.marginThreshold}, so the rings shown
     * here are exactly the pieces {@link BoardValidator} complains about.
     */
    public static final float CONFIDENT = 0.12f;

    private BoardRenderer() {
    }

    /** Copy of {@code source} with the reading drawn on it. */
    public static Bitmap annotate(Bitmap source, BoardReading reading) {
        return annotate(source, reading, -1);
    }

    /** Copy of {@code source} with the reading drawn on it. */
    public static Bitmap annotate(Bitmap source, BoardReading reading, int move) {
        Bitmap out = source.copy(Bitmap.Config.ARGB_8888, true);
        Canvas canvas = new Canvas(out);
        draw(canvas, reading, move, source.getWidth(), source.getHeight());
        return out;
    }

    public static void draw(Canvas canvas, BoardReading reading) {
        draw(canvas, reading, -1, 0, 0);
    }

    public static void draw(Canvas canvas, BoardReading reading, int move) {
        draw(canvas, reading, move, 0, 0);
    }

    public static void draw(Canvas canvas, BoardReading reading, int move, int width, int height) {
        BoardGeometry g = reading.geometry;
        float radius = (float) (Math.min(g.stepX, g.stepY) * 0.44);

        Paint ring = new Paint(Paint.ANTI_ALIAS_FLAG);
        ring.setStyle(Paint.Style.STROKE);
        ring.setStrokeWidth(4f);
        ring.setColor(OK);

        Paint weak = new Paint(Paint.ANTI_ALIAS_FLAG);
        weak.setStyle(Paint.Style.STROKE);
        weak.setStrokeWidth(6f);
        weak.setColor(WEAK);

        Paint fromPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        fromPaint.setStyle(Paint.Style.FILL);
        fromPaint.setColor(FROM);

        Paint toPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        toPaint.setStyle(Paint.Style.FILL);
        toPaint.setColor(TO);

        Paint arrow = new Paint(Paint.ANTI_ALIAS_FLAG);
        arrow.setStyle(Paint.Style.STROKE);
        arrow.setStrokeWidth(radius * 0.22f);
        arrow.setStrokeCap(Paint.Cap.ROUND);
        arrow.setColor(ARROW);

        Paint ink = new Paint(Paint.ANTI_ALIAS_FLAG);
        ink.setColor(Color.WHITE);
        ink.setTextSize(radius * 0.95f);
        ink.setTypeface(Typeface.DEFAULT_BOLD);
        ink.setTextAlign(Paint.Align.CENTER);

        for (CellReading cell : reading.cells) {
            canvas.drawCircle(cell.centreX, cell.centreY, radius, ring);
            String code = cell.code;
            if (code == null) {
                continue;
            }
            canvas.drawText(glyph(code), cell.centreX, cell.centreY + radius * 0.34f, ink);
            if (cell.margin < CONFIDENT) {
                canvas.drawCircle(cell.centreX, cell.centreY, radius, weak);
            }
        }

        if (move < 0) {
            return;
        }
        float fx = (float) g.centreX(reading.screenFile(Board.file(Move.from(move))));
        float fy = (float) g.centreY(reading.screenRank(Board.rank(Move.from(move))));
        float tx = (float) g.centreX(reading.screenFile(Board.file(Move.to(move))));
        float ty = (float) g.centreY(reading.screenRank(Board.rank(Move.to(move))));

        canvas.drawCircle(fx, fy, radius, fromPaint);
        canvas.drawCircle(tx, ty, radius, toPaint);
        canvas.drawCircle(fx, fy, radius, ring);
        canvas.drawCircle(tx, ty, radius, ring);

        // Arrow trimmed so the head lands inside the target ring.
        float dx = tx - fx;
        float dy = ty - fy;
        float len = Math.max((float) Math.hypot(dx, dy), 1f);
        float ux = dx / len;
        float uy = dy / len;
        float startX = fx + ux * radius * 0.9f;
        float startY = fy + uy * radius * 0.9f;
        float endX = tx - ux * radius * 1.5f;
        float endY = ty - uy * radius * 1.5f;
        canvas.drawLine(startX, startY, endX, endY, arrow);
        Paint head = new Paint(Paint.ANTI_ALIAS_FLAG);
        head.setColor(ARROW);
        canvas.drawCircle(endX, endY, radius * 0.16f, head);
    }

    /** The game glyph for a piece code, so a reading can be checked by eye. */
    public static String glyph(String code) {
        switch (code) {
            case "r_ju": return "俥";
            case "r_ma": return "傌";
            case "r_xiang": return "相";
            case "r_shi": return "仕";
            case "r_jiang": return "帅";
            case "r_pao": return "炮";
            case "r_bing": return "兵";
            case "b_ju": return "車";
            case "b_ma": return "馬";
            case "b_xiang": return "象";
            case "b_shi": return "士";
            case "b_jiang": return "将";
            case "b_pao": return "砲";
            case "b_zu": return "卒";
            default: return "?";
        }
    }
}
