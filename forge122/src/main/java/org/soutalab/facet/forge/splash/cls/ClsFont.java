package org.soutalab.facet.forge.splash.cls;

import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;

final class ClsFont {
    static final int HEIGHT = 8;
    private static final Font AWT = new Font(Font.SANS_SERIF, Font.PLAIN, HEIGHT);

    private final BufferedImage[] glyphs = new BufferedImage[128];
    private final int[] advances = new int[128];
    private final BufferedImage tinted = new BufferedImage(HEIGHT, HEIGHT, BufferedImage.TYPE_INT_ARGB);

    ClsFont(BufferedImage sheet) {
        if (sheet == null || sheet.getWidth() < 16 || sheet.getHeight() < 16
                || sheet.getWidth() % 16 != 0 || sheet.getHeight() % 16 != 0) return;
        int cellW = sheet.getWidth() / 16;
        int cellH = sheet.getHeight() / 16;
        for (int ch = 33; ch < 127; ch++) {
            int x = ch % 16 * cellW;
            int y = ch / 16 * cellH;
            BufferedImage glyph = new BufferedImage(HEIGHT, HEIGHT, BufferedImage.TYPE_INT_ARGB);
            Graphics2D g = glyph.createGraphics();
            try {
                g.drawImage(sheet, 0, 0, HEIGHT, HEIGHT, x, y, x + cellW, y + cellH, null);
            } finally {
                g.dispose();
            }
            int right = 0;
            for (int row = 0; row < cellH; row++) {
                for (int col = right; col < cellW; col++) {
                    if (sheet.getRGB(x + col, y + row) >>> 24 != 0) right = col + 1;
                }
            }
            glyphs[ch] = glyph;
            advances[ch] = (int) Math.round(right * 8.0 / cellW) + 1;
        }
    }

    int width(Graphics2D g, String text) {
        int width = 0;
        for (int i = 0; i < text.length();) {
            int ch = text.codePointAt(i);
            String character = text.substring(i, i += Character.charCount(ch));
            width += advance(g, ch, character);
        }
        return width;
    }

    void draw(Graphics2D g, String text, int x, int y, int argb, boolean shadow) {
        if (shadow) draw(g, text, x + 1, y + 1, (argb & 0xff000000) | (argb & 0xfcfcfc) >>> 2);
        draw(g, text, x, y, argb);
    }

    private void draw(Graphics2D g, String text, int x, int y, int argb) {
        g.setFont(AWT);
        g.setColor(new Color(argb, true));
        for (int i = 0; i < text.length();) {
            int ch = text.codePointAt(i);
            String character = text.substring(i, i += Character.charCount(ch));
            if (bitmap(ch)) {
                BufferedImage glyph = glyphs[ch];
                for (int row = 0; row < HEIGHT; row++) {
                    for (int col = 0; col < HEIGHT; col++) {
                        int alpha = (argb >>> 24) * (glyph.getRGB(col, row) >>> 24) / 255;
                        tinted.setRGB(col, row, (argb & 0xffffff) | alpha << 24);
                    }
                }
                g.drawImage(tinted, x, y, null);
            } else if (ch != ' ') {
                g.drawString(character, x, y + g.getFontMetrics().getAscent());
            }
            x += advance(g, ch, character);
        }
    }

    private int advance(Graphics2D g, int ch, String character) {
        if (ch == ' ') return 4;
        return bitmap(ch) ? advances[ch] : g.getFontMetrics(AWT).stringWidth(character);
    }

    private boolean bitmap(int ch) {
        return ch < glyphs.length && glyphs[ch] != null;
    }
}
