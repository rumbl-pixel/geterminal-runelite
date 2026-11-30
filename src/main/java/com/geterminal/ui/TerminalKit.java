package com.geterminal.ui;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics2D;
import java.awt.Polygon;
import java.awt.RenderingHints;
import java.awt.Stroke;
import java.util.Locale;

/**
 * Shared Java2D rendering primitives for obsidian-amber Bloomberg terminal overlays and previews.
 */
public final class TerminalKit {
    private TerminalKit() {
    }

    public enum Verdict {
        COMPETITIVE,
        UNDERCUT,
        STALE
    }

    public static final Font FONT_TITLE = new Font(Font.MONOSPACED, Font.BOLD, 12);
    public static final Font FONT_HEADER = new Font(Font.MONOSPACED, Font.BOLD, 11);
    public static final Font FONT_VALUE = new Font(Font.MONOSPACED, Font.BOLD, 13);
    public static final Font FONT_BODY = new Font(Font.MONOSPACED, Font.PLAIN, 11);
    public static final Font FONT_MICRO = new Font(Font.MONOSPACED, Font.PLAIN, 10);

    public static final int TITLE_HEIGHT = 24;

    public static void enableCrispText(Graphics2D g) {
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_FRACTIONALMETRICS, RenderingHints.VALUE_FRACTIONALMETRICS_ON);
        g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
    }

    /**
     * Truncates text to fit within {@code maxWidth} pixels using the given {@link FontMetrics}.
     */
    public static String clipText(FontMetrics fm, String text, int maxWidth) {
        if (text == null || text.isEmpty() || maxWidth <= 0) {
            return "";
        }
        if (fm.stringWidth(text) <= maxWidth) {
            return text;
        }
        String ellipsis = "...";
        int ellW = fm.stringWidth(ellipsis);
        if (ellW >= maxWidth) {
            ellipsis = ".";
            ellW = fm.stringWidth(ellipsis);
        }
        int end = text.length();
        while (end > 1 && fm.stringWidth(text.substring(0, end)) + ellW > maxWidth) {
            end--;
        }
        return text.substring(0, Math.max(1, end)) + ellipsis;
    }

    public static void drawPanelFrame(
            Graphics2D g, int x, int y, int w, int h, String title, String rightBadge) {
        enableCrispText(g);

        g.setColor(Palette.PANEL_SURFACE);
        g.fillRect(x, y, w, h);

        g.setColor(Palette.TITLE_STRIP);
        g.fillRect(x + 1, y + 1, Math.max(0, w - 2), TITLE_HEIGHT);

        g.setColor(Palette.HAIRLINE_BORDER);
        g.drawRect(x, y, w - 1, h - 1);
        g.drawLine(x, y + TITLE_HEIGHT, x + w - 1, y + TITLE_HEIGHT);

        int badgeReserve = 0;
        if (rightBadge != null && !rightBadge.isEmpty()) {
            g.setFont(FONT_MICRO);
            FontMetrics microFm = g.getFontMetrics();
            int badgeW = microFm.stringWidth(rightBadge) + 10;
            int badgeH = 16;
            int bx = x + w - badgeW - 6;
            int by = y + (TITLE_HEIGHT - badgeH) / 2;
            g.setColor(Palette.CHIP_AMBER_BG);
            g.fillRect(bx, by, badgeW, badgeH);
            g.setColor(Palette.HAIRLINE_BORDER);
            g.drawRect(bx, by, badgeW, badgeH);
            g.setColor(Palette.AMBER_HIGHLIGHT);
            int bTextY = by + ((badgeH - microFm.getHeight()) / 2) + microFm.getAscent();
            g.drawString(rightBadge, bx + 5, bTextY);
            badgeReserve = badgeW + 14;
        }

        g.setFont(FONT_TITLE);
        FontMetrics fm = g.getFontMetrics();
        int baseline = y + ((TITLE_HEIGHT - fm.getHeight()) / 2) + fm.getAscent();
        int maxTitleW = Math.max(20, w - 16 - badgeReserve);
        g.setColor(Palette.AMBER_PRIMARY);
        g.drawString(clipText(fm, title, maxTitleW), x + 8, baseline);
    }

    public static void drawDivider(Graphics2D g, int x, int y, int w) {
        g.setColor(Palette.GRIDLINE);
        g.drawLine(x, y, x + w, y);
    }

    public static void drawTabularRow(
            Graphics2D g, int x, int y, int w, String label, String value, Color valueColor) {
        enableCrispText(g);
        String safeVal = value != null ? value : "--";
        g.setFont(FONT_VALUE);
        FontMetrics valFm = g.getFontMetrics();
        int vw = valFm.stringWidth(safeVal);

        g.setFont(FONT_BODY);
        FontMetrics bodyFm = g.getFontMetrics();
        int maxLabelW = Math.max(16, w - vw - 8);
        g.setColor(Palette.MUTED_LABEL);
        g.drawString(clipText(bodyFm, label, maxLabelW), x, y + bodyFm.getAscent());

        g.setFont(FONT_VALUE);
        g.setColor(valueColor);
        g.drawString(safeVal, x + w - vw, y + bodyFm.getAscent());
    }

    /**
     * Draw a compact status chip (`COMPETITIVE`, `UNDERCUT`, `STALE`) and return its width.
     */
    public static int drawVerdictChip(Graphics2D g, int x, int y, Verdict verdict) {
        enableCrispText(g);
        String label = verdict.name();
        g.setFont(FONT_MICRO);
        FontMetrics fm = g.getFontMetrics();
        int width = fm.stringWidth(label) + 10;
        int height = 15;

        Color bg;
        Color border;
        Color fg;
        if (verdict == Verdict.COMPETITIVE) {
            bg = Palette.CHIP_GREEN_BG;
            border = Palette.CHIP_GREEN_BORDER;
            fg = Palette.PROFIT_GREEN;
        } else if (verdict == Verdict.UNDERCUT) {
            bg = Palette.CHIP_RED_BG;
            border = Palette.CHIP_RED_BORDER;
            fg = Palette.LOSS_RED;
        } else {
            bg = Palette.CHIP_MUTED_BG;
            border = Palette.CHIP_MUTED_BORDER;
            fg = Palette.MUTED_LABEL;
        }

        g.setColor(bg);
        g.fillRect(x, y, width, height);
        g.setColor(border);
        g.drawRect(x, y, width - 1, height - 1);
        g.setColor(fg);
        int ty = y + ((height - fm.getHeight()) / 2) + fm.getAscent();
        g.drawString(label, x + 5, ty);
        return width;
    }

    public static void drawPressureBar(
            Graphics2D g, int x, int y, int w, int h, long buyVol, long sellVol) {
        enableCrispText(g);
        long total = Math.max(1L, buyVol + sellVol);
        double buyRatio = Math.max(0.0, Math.min(1.0, (double) buyVol / (double) total));
        int buyWidth = (int) Math.round(w * buyRatio);

        g.setColor(Palette.PANEL_SURFACE);
        g.fillRect(x, y, w, h);

        if (buyWidth > 0) {
            g.setColor(Palette.PROFIT_GREEN);
            g.fillRect(x, y, buyWidth, h);
        }
        if (buyWidth < w) {
            g.setColor(Palette.LOSS_RED);
            g.fillRect(x + buyWidth, y, w - buyWidth, h);
        }

        g.setColor(Palette.HAIRLINE_BORDER);
        g.drawRect(x, y, w - 1, h - 1);
    }

    public static void drawProgressBar(
            Graphics2D g, int x, int y, int w, int h, double ratio, Color fillColor, boolean flash) {
        double clamped = Math.max(0.0, Math.min(1.0, ratio));
        g.setColor(flash ? Palette.FILL_FLASH : Palette.CANVAS_BG);
        g.fillRect(x, y, w, h);

        int fillW = (int) Math.round((w - 2) * clamped);
        if (fillW > 0) {
            g.setColor(fillColor);
            g.fillRect(x + 1, y + 1, fillW, Math.max(1, h - 2));
        }

        g.setColor(Palette.HAIRLINE_BORDER);
        g.drawRect(x, y, w - 1, h - 1);
    }

    public static void drawMiniSparkline(
            Graphics2D g, int x, int y, int w, int h, long[] values, Color strokeColor) {
        if (values == null || values.length < 2) {
            return;
        }
        enableCrispText(g);
        long min = Long.MAX_VALUE;
        long max = Long.MIN_VALUE;
        for (long v : values) {
            if (v < min) min = v;
            if (v > max) max = v;
        }
        long span = Math.max(1L, max - min);

        int[] xs = new int[values.length];
        int[] ys = new int[values.length];
        for (int i = 0; i < values.length; i++) {
            xs[i] = x + (int) Math.round((double) i * (w - 1) / (values.length - 1));
            double norm = (double) (values[i] - min) / (double) span;
            ys[i] = y + h - 2 - (int) Math.round(norm * Math.max(1, h - 4));
        }

        Stroke prev = g.getStroke();
        g.setStroke(new BasicStroke(1.3f));
        g.setColor(strokeColor);
        g.drawPolyline(xs, ys, values.length);
        g.setStroke(prev);
    }

    /**
     * Draw an instant-buy / instant-sell price corridor chart with an optional horizontal offer marker.
     */
    public static void drawPriceCorridorChart(
            Graphics2D g,
            int x,
            int y,
            int w,
            int h,
            long[] highs,
            long[] lows,
            Long activeOfferPrice,
            String activeOfferLabel) {
        enableCrispText(g);

        g.setColor(Palette.CANVAS_BG);
        g.fillRect(x, y, w, h);
        g.setColor(Palette.HAIRLINE_BORDER);
        g.drawRect(x, y, w - 1, h - 1);

        if (highs == null || lows == null || highs.length < 2 || lows.length < 2) {
            g.setFont(FONT_BODY);
            g.setColor(Palette.DIM_TEXT);
            g.drawString("NO PRICE HISTORY", x + 12, y + h / 2);
            return;
        }

        int n = Math.min(highs.length, lows.length);
        long min = Long.MAX_VALUE;
        long max = Long.MIN_VALUE;
        for (int i = 0; i < n; i++) {
            if (lows[i] > 0 && lows[i] < min) min = lows[i];
            if (highs[i] > max) max = highs[i];
        }
        if (activeOfferPrice != null && activeOfferPrice > 0) {
            if (activeOfferPrice < min) min = activeOfferPrice;
            if (activeOfferPrice > max) max = activeOfferPrice;
        }
        if (min == Long.MAX_VALUE || max <= min) {
            min = Math.max(0L, min == Long.MAX_VALUE ? 0L : min - 10L);
            max = min + 20L;
        }

        long padding = Math.max(1L, Math.round((max - min) * 0.10));
        long yMin = Math.max(0L, min - padding);
        long yMax = max + padding;
        long ySpan = Math.max(1L, yMax - yMin);

        int axisW = 62;
        int plotX = x + 8;
        int plotY = y + 10;
        int plotW = Math.max(40, w - axisW - 14);
        int plotH = Math.max(40, h - 20);

        // Horizontal gridlines & Y-axis labels
        g.setFont(FONT_MICRO);
        FontMetrics fm = g.getFontMetrics();
        int gridRows = 4;
        for (int r = 0; r <= gridRows; r++) {
            int gy = plotY + (int) Math.round((double) r * plotH / gridRows);
            g.setColor(Palette.GRIDLINE);
            g.drawLine(plotX, gy, plotX + plotW, gy);

            long priceAtLine = yMax - Math.round((double) r * ySpan / gridRows);
            String label = formatGp(priceAtLine);
            g.setColor(Palette.DIM_TEXT);
            int lw = fm.stringWidth(label);
            g.drawString(label, x + w - lw - 6, gy + fm.getAscent() / 2 - 1);
        }

        // Vertical gridlines
        int gridCols = 6;
        for (int c = 1; c < gridCols; c++) {
            int gx = plotX + (int) Math.round((double) c * plotW / gridCols);
            g.setColor(Palette.GRIDLINE);
            g.drawLine(gx, plotY, gx, plotY + plotH);
        }

        int[] xs = new int[n];
        int[] highYs = new int[n];
        int[] lowYs = new int[n];
        for (int i = 0; i < n; i++) {
            xs[i] = plotX + (int) Math.round((double) i * plotW / (n - 1));
            highYs[i] = plotY + plotH - (int) Math.round((double) (highs[i] - yMin) * plotH / ySpan);
            lowYs[i] = plotY + plotH - (int) Math.round((double) (lows[i] - yMin) * plotH / ySpan);
        }

        // Shaded spread corridor
        Polygon corridor = new Polygon();
        for (int i = 0; i < n; i++) {
            corridor.addPoint(xs[i], highYs[i]);
        }
        for (int i = n - 1; i >= 0; i--) {
            corridor.addPoint(xs[i], lowYs[i]);
        }
        g.setColor(Palette.CORRIDOR_FILL);
        g.fillPolygon(corridor);

        Stroke prevStroke = g.getStroke();
        g.setStroke(new BasicStroke(1.6f));
        g.setColor(Palette.PROFIT_GREEN);
        g.drawPolyline(xs, lowYs, n);

        g.setColor(Palette.AMBER_PRIMARY);
        g.drawPolyline(xs, highYs, n);

        // Active offer horizontal marker
        if (activeOfferPrice != null && activeOfferPrice > 0) {
            int offerY = plotY + plotH
                    - (int) Math.round((double) (activeOfferPrice - yMin) * plotH / ySpan);
            offerY = Math.max(plotY, Math.min(plotY + plotH, offerY));

            g.setStroke(new BasicStroke(
                    1.2f, BasicStroke.CAP_BUTT, BasicStroke.JOIN_MITER, 10.0f, new float[]{4f, 4f}, 0f));
            g.setColor(Palette.AMBER_HIGHLIGHT);
            g.drawLine(plotX, offerY, plotX + plotW, offerY);

            String tag = (activeOfferLabel != null ? activeOfferLabel + " " : "OFFER ")
                    + formatGp(activeOfferPrice);
            int tagW = fm.stringWidth(tag) + 8;
            int tagH = 14;
            int tagY = Math.max(plotY, Math.min(plotY + plotH - tagH, offerY - tagH - 2));
            g.setStroke(prevStroke);
            g.setColor(Palette.CHIP_AMBER_BG);
            g.fillRect(plotX + 4, tagY, tagW, tagH);
            g.setColor(Palette.AMBER_HIGHLIGHT);
            g.drawRect(plotX + 4, tagY, tagW - 1, tagH - 1);
            g.drawString(tag, plotX + 8, tagY + ((tagH - fm.getHeight()) / 2) + fm.getAscent());
        }
        g.setStroke(prevStroke);
    }

    public static String formatGp(long gp) {
        if (gp == Long.MIN_VALUE) {
            return "-9.22EB";
        }
        long abs = Math.abs(gp);
        String sign = gp < 0 ? "-" : "";
        if (abs >= 1_000_000_000L) {
            return sign + String.format(Locale.US, "%.2fB", abs / 1_000_000_000.0);
        }
        if (abs >= 1_000_000L) {
            return sign + String.format(Locale.US, "%.2fM", abs / 1_000_000.0);
        }
        if (abs >= 10_000L) {
            return sign + String.format(Locale.US, "%.1fk", abs / 1_000.0);
        }
        return String.format(Locale.US, "%,d", gp);
    }

    public static String formatSignedGp(long gp) {
        if (gp > 0) {
            return "+" + formatGp(gp);
        }
        return formatGp(gp);
    }

    public static String formatExactGp(long gp) {
        return String.format(Locale.US, "%,d gp", gp);
    }

    public static String formatPercent(double pct) {
        if (Double.isNaN(pct) || Double.isInfinite(pct)) {
            return "0.00%";
        }
        String sign = pct > 0 ? "+" : "";
        return sign + String.format(Locale.US, "%.2f%%", pct);
    }
}
