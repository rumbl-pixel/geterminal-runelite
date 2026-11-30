package com.geterminal.ui.chart;

import com.geterminal.ui.Palette;
import com.geterminal.ui.chart.ChartDataAdapter.ChartSeries;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.Stroke;
import java.awt.geom.Path2D;

/**
 * Compact Java2D post-tax net-margin sparkline inspired by 07flip's historical margin view.
 * Draws a 0 GP break-even baseline with green/red segments so flippers can spot margin stability
 * versus one-candle bait spikes at a glance.
 */
public final class MarginSparkline {
    private static final Font FONT_LABEL = new Font(Font.MONOSPACED, Font.BOLD, 9);
    private static final Stroke STROKE_SOLID = new BasicStroke(1.0f);
    private static final Stroke STROKE_LINE =
            new BasicStroke(1.5f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND);
    private static final Stroke STROKE_ZERO = new BasicStroke(
            1.0f, BasicStroke.CAP_BUTT, BasicStroke.JOIN_MITER, 10.0f, new float[]{2.0f, 3.0f}, 0.0f);

    private static final Color GREEN_FILL = new Color(0x55, 0xC4, 0x6A, 48);
    private static final Color RED_FILL = new Color(0xF0, 0x56, 0x3F, 48);

    private MarginSparkline() {
    }

    public static void render(Graphics2D g, Rectangle bounds, ChartSeries series) {
        if (g == null || bounds == null || bounds.width < 40 || bounds.height < 18) {
            return;
        }

        Graphics2D g2 = (Graphics2D) g.create();
        try {
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g2.setRenderingHint(
                    RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            g2.clipRect(bounds.x, bounds.y, bounds.width, bounds.height);

            g2.setColor(Palette.PANEL_SURFACE);
            g2.fillRect(bounds.x, bounds.y, bounds.width, bounds.height);
            g2.setColor(Palette.HAIRLINE_BORDER);
            g2.setStroke(STROKE_SOLID);
            g2.drawRect(bounds.x, bounds.y, bounds.width - 1, bounds.height - 1);

            g2.setFont(FONT_LABEL);
            FontMetrics fm = g2.getFontMetrics();

            if (series == null || !series.hasAnyMargin) {
                g2.setColor(Palette.DIM_TEXT);
                g2.drawString(
                        "NET MARGIN: NO DATA",
                        bounds.x + 6,
                        bounds.y + (bounds.height + fm.getAscent() - fm.getDescent()) / 2);
                return;
            }

            String leftLabel = "NET MARGIN";
            String rightLabel = ChartDataAdapter.formatSignedGp(series.latestNetMargin);
            int leftW = fm.stringWidth(leftLabel) + 10;
            int rightW = fm.stringWidth(rightLabel) + 10;

            int textY = bounds.y + (bounds.height + fm.getAscent() - fm.getDescent()) / 2;
            g2.setColor(Palette.MUTED_LABEL);
            g2.drawString(leftLabel, bounds.x + 5, textY);

            g2.setColor(series.latestNetMargin >= 0L ? Palette.PROFIT_GREEN : Palette.LOSS_RED);
            g2.drawString(rightLabel, bounds.x + bounds.width - rightW + 4, textY);

            int plotX = bounds.x + leftW;
            int plotW = bounds.width - leftW - rightW;
            if (plotW < 16) {
                return;
            }
            int plotY = bounds.y + 3;
            int plotH = Math.max(8, bounds.height - 6);

            long minM = Math.min(0L, series.minMargin);
            long maxM = Math.max(0L, series.maxMargin);
            if (maxM == minM) {
                maxM = minM + 1L;
            }

            int zeroY = marginToY(0L, plotY, plotH, minM, maxM);
            g2.setColor(Palette.DIM_TEXT);
            g2.setStroke(STROKE_ZERO);
            g2.drawLine(plotX, zeroY, plotX + plotW, zeroY);

            Path2D line = new Path2D.Float();
            Path2D area = new Path2D.Float();
            boolean started = false;
            int firstX = plotX;
            int lastX = plotX;

            for (int i = 0; i < series.count; i++) {
                if (!series.hasMargin[i]) {
                    continue;
                }
                int x = series.count <= 1
                        ? plotX + plotW / 2
                        : plotX + (int) Math.round(((double) i / (series.count - 1)) * plotW);
                int y = marginToY(series.netMargins[i], plotY, plotH, minM, maxM);
                if (!started) {
                    line.moveTo(x, y);
                    area.moveTo(x, zeroY);
                    area.lineTo(x, y);
                    firstX = x;
                    started = true;
                } else {
                    line.lineTo(x, y);
                    area.lineTo(x, y);
                }
                lastX = x;
            }

            if (started) {
                area.lineTo(lastX, zeroY);
                area.lineTo(firstX, zeroY);
                area.closePath();
                boolean netPos = series.avgNetMargin >= 0L;
                g2.setColor(netPos ? GREEN_FILL : RED_FILL);
                g2.fill(area);
                g2.setColor(netPos ? Palette.PROFIT_GREEN : Palette.LOSS_RED);
                g2.setStroke(STROKE_LINE);
                g2.draw(line);
            }
        } finally {
            g2.dispose();
        }
    }

    private static int marginToY(long val, int topY, int height, long min, long max) {
        double frac = (double) (val - min) / (double) (max - min);
        frac = Math.max(0.0, Math.min(1.0, frac));
        return topY + height - (int) Math.round(frac * height);
    }
}
