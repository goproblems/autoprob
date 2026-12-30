package autoprob.fromgame;

import autoprob.go.Board;
import autoprob.go.Intersection;
import autoprob.go.parse.Parser;

import javax.imageio.ImageIO;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.RadialGradientPaint;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

/** Render just the setup saved by the scanner, never the solution tree. */
final class BacklogBoard {
    private static final int STEP = 52, PAD = 63, RADIUS = 25;
    private static final Color INK = new Color(0x50381f);
    private static final Color[] BLACK = {new Color(0x505257), new Color(0x222326), new Color(0x08090b)};
    private static final Color[] WHITE = {Color.WHITE, new Color(0xfbfaf6), new Color(0xd9dad7)};

    static Path image(Path directory, GameBacklog.Item item) throws Exception {
        String sgf = item.finding().get("sgf").getAsString();
        Path folder = directory.resolve("backlog-boards");
        Path png = folder.resolve("#" + item.number() + "-" + Integer.toHexString(sgf.hashCode()) + ".png");
        if (Files.isRegularFile(png)) return png;

        Board board = new Parser().parse(sgf).board;
        BufferedImage image = draw(board);
        Files.createDirectories(folder);
        Path tmp = Files.createTempFile(folder, "board-", ".tmp");
        try {
            if (!ImageIO.write(image, "png", tmp.toFile())) throw new IOException("No PNG writer");
            Files.move(tmp, png, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(tmp);
        }
        return png;
    }

    private static BufferedImage draw(Board board) {
        int left = 19, right = -1, top = 19, bottom = -1;
        for (int x = 0; x < 19; x++) for (int y = 0; y < 19; y++) {
            if (board.board[x][y].stone == Intersection.EMPTY) continue;
            left = Math.min(left, x);
            right = Math.max(right, x);
            top = Math.min(top, y);
            bottom = Math.max(bottom, y);
        }
        if (right < left) throw new IllegalArgumentException("Empty setup");
        left = Math.max(0, left - 2);
        top = Math.max(0, top - 2);
        right = Math.min(18, right + 2);
        bottom = Math.min(18, bottom + 2);
        int endX = PAD + (right - left) * STEP, endY = PAD + (bottom - top) * STEP;
        int width = endX + PAD, height = endY + PAD;
        var image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = image.createGraphics();
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            g.setColor(new Color(0xe9bd7d));
            g.fillRect(0, 0, width, height);
            g.setColor(INK);
            g.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 21));

            // Extend the grid past the last visible intersection only on cropped sides.
            for (int x = left; x <= right; x++) {
                int px = PAD + STEP * (x - left);
                g.setStroke(new BasicStroke(x == 0 || x == 18 ? 3f : 1.8f));
                g.drawLine(px, top == 0 ? PAD : PAD - 20, px, bottom == 18 ? endY : endY + 20);
                String letter = Intersection.toGTPloc(x, 0).substring(0, 1);
                label(g, letter, px, 20);
                label(g, letter, px, height - 20);
            }
            for (int y = top; y <= bottom; y++) {
                int py = PAD + STEP * (y - top);
                g.setStroke(new BasicStroke(y == 0 || y == 18 ? 3f : 1.8f));
                g.drawLine(left == 0 ? PAD : PAD - 20, py, right == 18 ? endX : endX + 20, py);
                label(g, String.valueOf(19 - y), 20, py);
                label(g, String.valueOf(19 - y), width - 20, py);
                if (y == 3 || y == 9 || y == 15) {
                    for (int x : new int[]{3, 9, 15}) if (x >= left && x <= right) {
                        g.fillOval(PAD + STEP * (x - left) - 5, py - 5, 10, 10);
                    }
                }
            }
            for (int x = left; x <= right; x++) for (int y = top; y <= bottom; y++) {
                Intersection point = board.board[x][y];
                if (point.stone != Intersection.EMPTY) {
                    stone(g, PAD + STEP * (x - left), PAD + STEP * (y - top), point);
                }
            }
        } finally {
            g.dispose();
        }
        return image;
    }

    private static void label(Graphics2D g, String text, int x, int y) {
        var metrics = g.getFontMetrics();
        g.drawString(text, x - metrics.stringWidth(text) / 2, y + (metrics.getAscent() - metrics.getDescent()) / 2);
    }

    private static void stone(Graphics2D g, int x, int y, Intersection point) {
        boolean black = point.stone == Intersection.BLACK;
        int r = RADIUS;
        g.setColor(new Color(60, 37, 14, 65));
        g.fillOval(x - r + 2, y - r + 3, r * 2, r * 2);
        g.setPaint(new RadialGradientPaint(x - 8, y - 10, 36, new float[]{0, .55f, 1}, black ? BLACK : WHITE));
        g.fillOval(x - r, y - r, r * 2, r * 2);
        g.setColor(black ? Color.BLACK : new Color(0x6e624f));
        g.setStroke(new BasicStroke(1.3f));
        g.drawOval(x - r, y - r, r * 2, r * 2);
        if (point.markup == Intersection.MARK_TRIANGLE) {
            g.setColor(black ? Color.WHITE : Color.BLACK);
            g.setStroke(new BasicStroke(3, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            g.drawPolygon(new int[]{x, x + 13, x - 13}, new int[]{y - 14, y + 9, y + 9}, 3);
        }
    }
}
