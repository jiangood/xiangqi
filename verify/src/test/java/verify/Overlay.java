package verify;

import com.happy.xiangqi.vision.BoardReading;
import com.happy.xiangqi.vision.CellReading;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics2D;
import java.awt.GraphicsEnvironment;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.File;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import javax.imageio.ImageIO;

/**
 * Draws a reading back onto its screenshot, the way the app's {@code BoardRenderer} does, so
 * the result can be checked by eye instead of by reading a FEN.
 *
 * <p>Java2D rather than OpenCV: {@code Imgproc.putText} only knows Hershey fonts, which have
 * no CJK glyphs.
 */
public final class Overlay {

    private Overlay() {
    }

    // Same palette as BoardRenderer.
    private static final Color OK = new Color(0x00, 0xE6, 0x76);
    private static final Color WEAK = new Color(0xFF, 0x52, 0x52);
    private static final Color BAR = new Color(0, 0, 0, 170);
    private static final Color INK = Color.WHITE;

    /** Matches BoardRecogniser.marginThreshold and BoardRenderer.CONFIDENT. */
    private static final float CONFIDENT = 0.12f;

    /** Same glyph table as BoardRenderer.glyph, traditional forms and all. */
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

    /**
     * A font that can actually draw the glyphs above. The logical {@code SansSerif} font is a
     * composite that maps to installed system fonts, so it picks up CJK coverage on Windows
     * and Wine alike; the concrete families are tried first because they render the piece
     * characters more cleanly.
     */
    private static Font cjkFont(int size, boolean bold) {
        int style = bold ? Font.BOLD : Font.PLAIN;
        List<String> preferred = Arrays.asList(
                "Microsoft YaHei", "Microsoft JhengHei", "SimHei", "SimSun", "Noto Sans CJK SC");
        Set<String> installed = new HashSet<>(Arrays.asList(
                GraphicsEnvironment.getLocalGraphicsEnvironment().getAvailableFontFamilyNames()));
        String family = Font.SANS_SERIF;
        for (String candidate : preferred) {
            if (installed.contains(candidate)) {
                family = candidate;
                break;
            }
        }
        return new Font(family, style, size);
    }

    /**
     * {@code source} with the reading drawn on it.
     *
     * <p>Every square that was visited gets a ring; a piece inside it gets its glyph. A piece
     * whose winning template was less than {@link #CONFIDENT} ahead of the best rival type gets
     * a second, thicker red ring.
     */
    public static BufferedImage draw(BufferedImage source, BoardReading reading) {
        BufferedImage out = new BufferedImage(source.getWidth(), source.getHeight(),
                BufferedImage.TYPE_INT_RGB);
        Graphics2D g = out.createGraphics();
        try {
            g.drawImage(source, 0, 0, null);
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING,
                    RenderingHints.VALUE_TEXT_ANTIALIAS_ON);

            double radius = Math.min(reading.geometry.stepX, reading.geometry.stepY) * 0.44;
            BasicStroke ring = new BasicStroke(4f);
            BasicStroke weakStroke = new BasicStroke(6f);
            Font ink = cjkFont(Math.max((int) (radius * 0.95), 8), true);

            for (CellReading cell : reading.cells) {
                g.setColor(OK);
                g.setStroke(ring);
                g.drawOval(
                        (int) (cell.centreX - radius), (int) (cell.centreY - radius),
                        (int) (radius * 2), (int) (radius * 2));
                String code = cell.code;
                if (code == null) {
                    continue;
                }
                g.setFont(ink);
                g.setColor(INK);
                String glyph = glyph(code);
                FontMetrics fm = g.getFontMetrics();
                g.drawString(
                        glyph,
                        (int) (cell.centreX - fm.stringWidth(glyph) / 2.0),
                        (int) (cell.centreY + (fm.getAscent() - fm.getDescent()) / 2.0));
                if (cell.margin < CONFIDENT) {
                    g.setColor(WEAK);
                    g.setStroke(weakStroke);
                    g.drawOval(
                            (int) (cell.centreX - radius), (int) (cell.centreY - radius),
                            (int) (radius * 2), (int) (radius * 2));
                }
            }

            banner(g, reading, source.getWidth());
        } finally {
            g.dispose();
        }
        return out;
    }

    /** Name, piece count, confidence and the FEN across the top, plus a colour legend. */
    private static void banner(Graphics2D g, BoardReading reading, int width) {
        Font title = cjkFont(30, true);
        Font body = new Font(Font.MONOSPACED, Font.PLAIN, 24);
        int height = 118;
        g.setColor(BAR);
        g.fillRect(0, 0, width, height);

        int pieces = reading.getPieceCount();
        int ambiguous = reading.ambiguous.size();
        g.setFont(title);
        g.setColor(INK);
        String head = String.format("识别结果   棋子 %d   平均置信度 %.3f   模糊格 %d",
                pieces, reading.confidence, ambiguous);
        g.drawString(head, 24, 40);

        g.setFont(body);
        g.setColor(new Color(0xCC, 0xCC, 0xCC));
        g.drawString(reading.toFen(), 24, 74);

        g.setFont(cjkFont(22, false));
        g.setColor(OK);
        g.drawString("● 已识别", 24, 104);
        g.setColor(WEAK);
        g.drawString("● margin < 0.12 需人工确认", 150, 104);
    }

    /** Write the annotated copy of {@code source} to {@code target}, creating the directory. */
    public static void write(File source, BoardReading reading, File target) {
        BufferedImage image;
        try {
            image = ImageIO.read(source);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
        if (image == null) {
            throw new IllegalStateException("ImageIO cannot decode " + source);
        }
        File parent = target.getParentFile();
        if (parent != null) {
            parent.mkdirs();
        }
        try {
            ImageIO.write(draw(image, reading), "png", target);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }
}
