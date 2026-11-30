package com.geterminal.ui.chart;

import com.geterminal.ui.Palette;
import com.geterminal.ui.chart.ChartDataAdapter.ChartSeries;
import com.geterminal.ui.chart.ChartDataAdapter.Standing;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.Stroke;
import java.awt.geom.Path2D;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;

/**
 * Pure Java2D Obsidian &amp; Amber dual-pane price + buy/sell volume chart renderer for both
 * RuneLite overlays (compact mode) and the sidebar panel (full mode).
 *
 * <p>Display-only: draws strictly onto a supplied {@link Graphics2D} context with zero client
 * automation or input injection.
 */
public final class PriceChartRenderer {
    private static final DateTimeFormatter TIME_FMT =
            DateTimeFormatter.ofPattern("HH:mm").withZone(ZoneId.systemDefault());

    private static final Font FONT_HEADER = new Font(Font.MONOSPACED, Font.BOLD, 10);
    private static final Font FONT_AXIS = new Font(Font.MONOSPACED, Font.PLAIN, 9);
    private static final Font FONT_HUD = new Font(Font.MONOSPACED, Font.BOLD, 9);

    private static final Stroke STROKE_SOLID_1 = new BasicStroke(1.0f);
    private static final Stroke STROKE_LINE =
            new BasicStroke(1.6f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND);
    private static final Stroke STROKE_DASHED = new BasicStroke(
            1.0f, BasicStroke.CAP_BUTT, BasicStroke.JOIN_MITER, 10.0f, new float[]{4.0f, 3.0f}, 0.0f);
    private static final Stroke STROKE_DOTTED = new BasicStroke(
            1.0f, BasicStroke.CAP_BUTT, BasicStroke.JOIN_MITER, 10.0f, new float[]{2.0f, 3.0f}, 0.0f);

    private static final Color P_BAND_FILL = new Color(0xD9, 0x7B, 0x18, 16);
    private static final Color BUY_VOL_COLOR = new Color(0x55, 0xC4, 0x6A, 185);
    private static final Color SELL_VOL_COLOR = new Color(0xF0, 0x56, 0x3F, 175);
    private static final Color HUD_BG = new Color(0x0D, 0x0D, 0x10, 238);

    private PriceChartRenderer() {
    }

    public static final class Options {
        public boolean compact = false;
        public boolean showVolume = true;
        public boolean showPercentileBand = true;
        public long activeBuyPrice = 0L;
        public long activeSellPrice = 0L;
        public long breakEvenPrice = 0L;
        /** Optional mouse X coordinate in the same coordinate space as {@code bounds}; -1 disables hover. */
        public int hoverX = -1;

        public static Options full() {
            return new Options();
        }

        public static Options compactOverlay() {
            Options o = new Options();
            o.compact = true;
            return o;
        }
    }

    public static void render(
            Graphics2D g, Rectangle bounds, ChartSeries series, Options options) {
        if (g == null || bounds == null || bounds.width < 40 || bounds.height < 40) {
            return;
        }
        Options opts = options != null ? options : Options.full();

        Graphics2D g2 = (Graphics2D) g.create();
        try {
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g2.setRenderingHint(
                    RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            g2.setRenderingHint(
                    RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
            g2.clipRect(bounds.x, bounds.y, bounds.width, bounds.height);

            // Outer frame
            g2.setColor(Palette.CANVAS_BG);
            g2.fillRect(bounds.x, bounds.y, bounds.width, bounds.height);
            g2.setColor(Palette.HAIRLINE_BORDER);
            g2.setStroke(STROKE_SOLID_1);
            g2.drawRect(bounds.x, bounds.y, bounds.width - 1, bounds.height - 1);

            int headerH = opts.compact ? 18 : 22;
            drawHeader(g2, bounds.x + 1, bounds.y + 1, bounds.width - 2, headerH, series, opts);

            if (series == null || series.isEmpty()) {
                g2.setFont(FONT_AXIS);
                g2.setColor(Palette.DIM_TEXT);
                String msg = "NO TIMESERIES DATA";
                FontMetrics fm = g2.getFontMetrics();
                int tx = bounds.x + (bounds.width - fm.stringWidth(msg)) / 2;
                int ty = bounds.y + headerH + (bounds.height - headerH) / 2 + fm.getAscent() / 2;
                g2.drawString(msg, tx, ty);
                return;
            }

            int axisW = opts.compact ? 46 : 54;
            int padL = 6;
            int padR = axisW;
            int plotX = bounds.x + padL;
            int plotW = Math.max(20, bounds.width - padL - padR);

            int bodyY = bounds.y + headerH + 2;
            int bodyH = Math.max(24, bounds.height - headerH - 4);
            int volH = (opts.showVolume && bodyH >= 64)
                    ? Math.max(20, (int) Math.round(bodyH * (opts.compact ? 0.26 : 0.28)))
                    : 0;
            int priceH = bodyH - volH - (volH > 0 ? 4 : 0);
            int priceY = bodyY + 4;
            int pricePlotH = Math.max(16, priceH - 8);

            // Compute Y-axis price bounds (including optional reference lines)
            long yMin = series.minPrice;
            long yMax = series.maxPrice;
            if (opts.activeBuyPrice > 0L) {
                yMin = Math.min(yMin, opts.activeBuyPrice);
                yMax = Math.max(yMax, opts.activeBuyPrice);
            }
            if (opts.activeSellPrice > 0L) {
                yMin = Math.min(yMin, opts.activeSellPrice);
                yMax = Math.max(yMax, opts.activeSellPrice);
            }
            if (opts.breakEvenPrice > 0L) {
                yMin = Math.min(yMin, opts.breakEvenPrice);
                yMax = Math.max(yMax, opts.breakEvenPrice);
            }
            long span = Math.max(1L, yMax - yMin);
            long pad = Math.max(1L, span / 12L);
            long scaleMin = Math.max(0L, yMin - pad);
            long scaleMax = yMax + pad;

            // Gridlines + Y-axis labels
            drawPriceGrid(g2, plotX, priceY, plotW, pricePlotH, bounds.x + bounds.width - 4, scaleMin, scaleMax);

            // PocketGE-style P20–P80 typical range band
            if (opts.showPercentileBand && series.p80Price > series.p20Price) {
                int yP80 = priceToY(series.p80Price, priceY, pricePlotH, scaleMin, scaleMax);
                int yP20 = priceToY(series.p20Price, priceY, pricePlotH, scaleMin, scaleMax);
                g2.setColor(P_BAND_FILL);
                g2.fillRect(plotX, yP80, plotW, Math.max(1, yP20 - yP80));
                g2.setColor(Palette.DIM_TEXT);
                g2.setStroke(STROKE_DOTTED);
                g2.drawLine(plotX, yP80, plotX + plotW, yP80);
                g2.drawLine(plotX, yP20, plotX + plotW, yP20);
            }

            // Shaded spread corridor between High & Low
            drawSpreadCorridor(g2, plotX, priceY, plotW, pricePlotH, series, scaleMin, scaleMax);

            // Instant-Buy (High) & Instant-Sell (Low) polylines
            drawSeriesLine(g2, plotX, priceY, plotW, pricePlotH, series.highs, scaleMin, scaleMax, Palette.AMBER_HIGHLIGHT);
            drawSeriesLine(g2, plotX, priceY, plotW, pricePlotH, series.lows, scaleMin, scaleMax, Palette.PROFIT_GREEN);

            // Reference price lines (Active Buy / Active Sell / Tax Break-Even)
            drawRefLine(g2, plotX, priceY, plotW, pricePlotH, opts.activeSellPrice, scaleMin, scaleMax, Palette.AMBER_PRIMARY, STROKE_DASHED, "SELL");
            drawRefLine(g2, plotX, priceY, plotW, pricePlotH, opts.activeBuyPrice, scaleMin, scaleMax, Palette.PROFIT_GREEN, STROKE_DASHED, "BUY");
            drawRefLine(g2, plotX, priceY, plotW, pricePlotH, opts.breakEvenPrice, scaleMin, scaleMax, Palette.LOSS_RED, STROKE_DOTTED, "B/E");

            // Bottom volume pane
            int volY = bodyY + priceH + 3;
            if (volH > 0) {
                g2.setColor(Palette.HAIRLINE_BORDER);
                g2.setStroke(STROKE_SOLID_1);
                g2.drawLine(bounds.x + 1, volY - 2, bounds.x + bounds.width - 2, volY - 2);
                drawVolumePane(g2, plotX, volY, plotW, volH - 2, series);
            }

            // Optional hover crosshair + floating HUD readout
            if (opts.hoverX >= plotX && opts.hoverX <= plotX + plotW && series.count > 0) {
                int idx = xToIndex(opts.hoverX, plotX, plotW, series.count);
                int cx = indexToX(idx, plotX, plotW, series.count);
                g2.setColor(Palette.DIM_TEXT);
                g2.setStroke(STROKE_DASHED);
                g2.drawLine(cx, priceY, cx, bodyY + bodyH - 2);
                drawHoverHud(g2, plotX, priceY, plotW, pricePlotH, cx, idx, series);
            }
        } finally {
            g2.dispose();
        }
    }

    private static void drawHeader(
            Graphics2D g2, int x, int y, int w, int h, ChartSeries series, Options opts) {
        g2.setColor(Palette.TITLE_STRIP);
        g2.fillRect(x, y, w, h);
        g2.setColor(Palette.HAIRLINE_BORDER);
        g2.drawLine(x, y + h, x + w, y + h);

        g2.setFont(FONT_HEADER);
        FontMetrics fm = g2.getFontMetrics();
        int textY = y + (h + fm.getAscent() - fm.getDescent()) / 2;

        String title = series != null
                ? (series.itemName.toUpperCase() + " · " + series.timestep.toUpperCase())
                : "CHART";
        g2.setColor(Palette.AMBER_HIGHLIGHT);
        g2.drawString(truncate(title, fm, Math.max(40, w - 120)), x + 6, textY);

        if (series != null && !series.isEmpty()) {
            // Standing badge (DIP BUY / FAIR / EXTENDED) + percentile
            String badge = series.standing.label + " P" + series.currentPercentile;
            int badgeW = fm.stringWidth(badge) + 8;
            int badgeX = x + w - badgeW - 5;
            int badgeY = y + 3;
            int badgeH = h - 6;

            Color bg = series.standing == Standing.DIP_BUY
                    ? Palette.CHIP_GREEN_BG
                    : (series.standing == Standing.EXTENDED ? Palette.CHIP_RED_BG : Palette.CHIP_AMBER_BG);
            Color fg = series.standing == Standing.DIP_BUY
                    ? Palette.PROFIT_GREEN
                    : (series.standing == Standing.EXTENDED ? Palette.LOSS_RED : Palette.AMBER_HIGHLIGHT);
            Color border = series.standing == Standing.DIP_BUY
                    ? Palette.CHIP_GREEN_BORDER
                    : (series.standing == Standing.EXTENDED ? Palette.CHIP_RED_BORDER : Palette.HAIRLINE_BORDER);

            g2.setColor(bg);
            g2.fillRect(badgeX, badgeY, badgeW, badgeH);
            g2.setColor(border);
            g2.drawRect(badgeX, badgeY, badgeW, badgeH);
            g2.setColor(fg);
            g2.drawString(badge, badgeX + 4, textY);

            if (!opts.compact && w > 280) {
                String pressure = String.format("B%d%%", Math.round(series.buyPressurePct));
                int pw = fm.stringWidth(pressure);
                g2.setColor(series.buyPressurePct >= 50.0 ? Palette.PROFIT_GREEN : Palette.LOSS_RED);
                g2.drawString(pressure, badgeX - pw - 8, textY);
            }
        }
    }

    private static void drawPriceGrid(
            Graphics2D g2,
            int plotX,
            int priceY,
            int plotW,
            int priceH,
            int rightEdge,
            long scaleMin,
            long scaleMax) {
        g2.setFont(FONT_AXIS);
        FontMetrics fm = g2.getFontMetrics();
        int rows = 3;
        for (int i = 0; i <= rows; i++) {
            double frac = (double) i / rows;
            int y = priceY + (int) Math.round(frac * priceH);
            g2.setColor(Palette.GRIDLINE);
            g2.setStroke(STROKE_SOLID_1);
            g2.drawLine(plotX, y, plotX + plotW, y);

            long val = scaleMax - Math.round(frac * (scaleMax - scaleMin));
            String lbl = ChartDataAdapter.formatGp(val);
            g2.setColor(Palette.MUTED_LABEL);
            int lx = rightEdge - fm.stringWidth(lbl);
            g2.drawString(lbl, lx, Math.max(priceY + fm.getAscent(), y + fm.getAscent() / 2 - 1));
        }
    }

    private static void drawSpreadCorridor(
            Graphics2D g2,
            int plotX,
            int priceY,
            int plotW,
            int priceH,
            ChartSeries series,
            long scaleMin,
            long scaleMax) {
        if (series.count < 2) {
            return;
        }
        g2.setColor(Palette.CORRIDOR_FILL);
        for (int i = 0; i < series.count - 1; i++) {
            long h0 = series.highs[i];
            long l0 = series.lows[i];
            long h1 = series.highs[i + 1];
            long l1 = series.lows[i + 1];
            if (h0 <= 0L || l0 <= 0L || h1 <= 0L || l1 <= 0L) {
                continue;
            }
            int x0 = indexToX(i, plotX, plotW, series.count);
            int x1 = indexToX(i + 1, plotX, plotW, series.count);
            int yh0 = priceToY(h0, priceY, priceH, scaleMin, scaleMax);
            int yl0 = priceToY(l0, priceY, priceH, scaleMin, scaleMax);
            int yh1 = priceToY(h1, priceY, priceH, scaleMin, scaleMax);
            int yl1 = priceToY(l1, priceY, priceH, scaleMin, scaleMax);

            Path2D poly = new Path2D.Float();
            poly.moveTo(x0, yh0);
            poly.lineTo(x1, yh1);
            poly.lineTo(x1, yl1);
            poly.lineTo(x0, yl0);
            poly.closePath();
            g2.fill(poly);
        }
    }

    private static void drawSeriesLine(
            Graphics2D g2,
            int plotX,
            int priceY,
            int plotW,
            int priceH,
            long[] values,
            long scaleMin,
            long scaleMax,
            Color color) {
        Path2D path = new Path2D.Float();
        boolean started = false;
        for (int i = 0; i < values.length; i++) {
            long v = values[i];
            if (v <= 0L) {
                continue;
            }
            int x = indexToX(i, plotX, plotW, values.length);
            int y = priceToY(v, priceY, priceH, scaleMin, scaleMax);
            if (!started) {
                path.moveTo(x, y);
                started = true;
            } else {
                path.lineTo(x, y);
            }
        }
        if (started) {
            g2.setColor(color);
            g2.setStroke(STROKE_LINE);
            g2.draw(path);
        }
    }

    private static void drawRefLine(
            Graphics2D g2,
            int plotX,
            int priceY,
            int plotW,
            int priceH,
            long price,
            long scaleMin,
            long scaleMax,
            Color color,
            Stroke stroke,
            String tag) {
        if (price <= 0L) {
            return;
        }
        int y = priceToY(price, priceY, priceH, scaleMin, scaleMax);
        g2.setColor(color);
        g2.setStroke(stroke);
        g2.drawLine(plotX, y, plotX + plotW, y);
        g2.setFont(FONT_AXIS);
        g2.drawString(tag, plotX + 3, Math.max(priceY + 9, y - 2));
    }

    private static void drawVolumePane(
            Graphics2D g2, int plotX, int volY, int plotW, int volH, ChartSeries series) {
        if (series.maxVolume <= 0L || series.count == 0) {
            return;
        }
        double slotW = (double) plotW / Math.max(1, series.count);
        int barW = Math.max(1, (int) Math.floor(slotW * 0.72));
        int baseY = volY + volH;

        for (int i = 0; i < series.count; i++) {
            long bv = series.buyVols[i];
            long sv = series.sellVols[i];
            long tv = bv + sv;
            if (tv <= 0L) {
                continue;
            }
            int cx = indexToX(i, plotX, plotW, series.count);
            int bx = cx - barW / 2;
            int totalH = Math.max(1, (int) Math.round(((double) tv / series.maxVolume) * (volH - 3)));
            int buyH = bv > 0L ? Math.max(1, (int) Math.round(((double) bv / tv) * totalH)) : 0;
            int sellH = Math.max(0, totalH - buyH);

            if (buyH > 0) {
                g2.setColor(BUY_VOL_COLOR);
                g2.fillRect(bx, baseY - buyH, barW, buyH);
            }
            if (sellH > 0) {
                g2.setColor(SELL_VOL_COLOR);
                g2.fillRect(bx, baseY - buyH - sellH, barW, sellH);
            }
        }
    }

    private static void drawHoverHud(
            Graphics2D g2,
            int plotX,
            int priceY,
            int plotW,
            int priceH,
            int cx,
            int idx,
            ChartSeries series) {
        String timeStr = TIME_FMT.format(Instant.ofEpochSecond(series.timestamps[idx]));
        String hiStr = series.highs[idx] > 0L ? ChartDataAdapter.formatGp(series.highs[idx]) : "—";
        String loStr = series.lows[idx] > 0L ? ChartDataAdapter.formatGp(series.lows[idx]) : "—";
        String netStr = series.hasMargin[idx]
                ? ChartDataAdapter.formatSignedGp(series.netMargins[idx])
                : "—";
        String volStr = "B:" + ChartDataAdapter.formatGp(series.buyVols[idx])
                + " S:" + ChartDataAdapter.formatGp(series.sellVols[idx]);

        String[] lines = new String[]{
                timeStr + " · " + series.timestep.toUpperCase(),
                "BUY(HI) " + hiStr,
                "SEL(LO) " + loStr,
                "NET     " + netStr,
                volStr
        };

        g2.setFont(FONT_HUD);
        FontMetrics fm = g2.getFontMetrics();
        int maxW = 0;
        for (String line : lines) {
            maxW = Math.max(maxW, fm.stringWidth(line));
        }
        int boxW = maxW + 12;
        int lineH = fm.getHeight();
        int boxH = lines.length * lineH + 8;
        int boxX = (cx + 10 + boxW < plotX + plotW) ? cx + 10 : Math.max(plotX + 2, cx - boxW - 10);
        int boxY = priceY + 4;

        g2.setColor(HUD_BG);
        g2.fillRect(boxX, boxY, boxW, boxH);
        g2.setColor(Palette.HAIRLINE_BORDER);
        g2.setStroke(STROKE_SOLID_1);
        g2.drawRect(boxX, boxY, boxW, boxH);

        for (int i = 0; i < lines.length; i++) {
            Color c = Palette.AMBER_HIGHLIGHT;
            if (i == 2) {
                c = Palette.PROFIT_GREEN;
            } else if (i == 3) {
                c = series.hasMargin[idx] && series.netMargins[idx] < 0L
                        ? Palette.LOSS_RED
                        : Palette.PROFIT_GREEN;
            } else if (i == 4) {
                c = Palette.MUTED_LABEL;
            }
            g2.setColor(c);
            g2.drawString(lines[i], boxX + 6, boxY + 4 + (i + 1) * lineH - fm.getDescent());
        }
    }

    private static int indexToX(int index, int plotX, int plotW, int count) {
        if (count <= 1) {
            return plotX + plotW / 2;
        }
        return plotX + (int) Math.round(((double) index / (count - 1)) * plotW);
    }

    private static int xToIndex(int x, int plotX, int plotW, int count) {
        if (count <= 1 || plotW <= 0) {
            return 0;
        }
        double frac = Math.max(0.0, Math.min(1.0, (double) (x - plotX) / plotW));
        return (int) Math.round(frac * (count - 1));
    }

    private static int priceToY(long price, int topY, int height, long min, long max) {
        if (max <= min) {
            return topY + height / 2;
        }
        double frac = (double) (price - min) / (double) (max - min);
        frac = Math.max(0.0, Math.min(1.0, frac));
        return topY + height - (int) Math.round(frac * height);
    }

    private static String truncate(String s, FontMetrics fm, int maxW) {
        if (fm.stringWidth(s) <= maxW) {
            return s;
        }
        String ell = "…";
        int end = s.length();
        while (end > 1 && fm.stringWidth(s.substring(0, end) + ell) > maxW) {
            end--;
        }
        return s.substring(0, end) + ell;
    }
}
