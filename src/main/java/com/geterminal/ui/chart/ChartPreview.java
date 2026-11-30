package com.geterminal.ui.chart;

import com.geterminal.model.GeTax;
import com.geterminal.model.PriceSeries;
import com.geterminal.model.WikiItemQuote;
import com.geterminal.ui.Palette;
import com.geterminal.ui.chart.ChartDataAdapter.ChartSeries;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.File;
import javax.imageio.ImageIO;

/**
 * Standalone headless preview harness for {@link PriceChartRenderer} and {@link MarginSparkline}.
 * Run with {@code --out <path.png>} to render a verification PNG without launching RuneLite.
 */
public final class ChartPreview {
    private ChartPreview() {
    }

    public static BufferedImage renderSampleCanvas(int width, int height) {
        PriceSeries sample = buildSampleSeries();
        WikiItemQuote quote = new WikiItemQuote(
                4151,
                "Abyssal whip",
                true,
                70,
                72000,
                1_496_000L,
                1_452_000L,
                1_764_300_000L,
                1_764_300_000L,
                42L,
                28L,
                410L,
                295L,
                1_492_000L,
                1_454_000L);

        ChartSeries series = ChartDataAdapter.from(sample, quote);

        BufferedImage img = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g2 = img.createGraphics();
        try {
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g2.setRenderingHint(
                    RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);

            g2.setColor(Palette.CANVAS_BG);
            g2.fillRect(0, 0, width, height);

            g2.setFont(new Font(Font.MONOSPACED, Font.BOLD, 12));
            g2.setColor(Palette.AMBER_HIGHLIGHT);
            g2.drawString("GE TERMINAL · PLUGIN CHART PREVIEW (OBSIDIAN & TRUE AMBER)", 16, 24);

            // Top full sidebar-style chart with active offers + break-even + hover HUD
            PriceChartRenderer.Options fullOpts = PriceChartRenderer.Options.full();
            fullOpts.activeBuyPrice = 1_452_000L;
            fullOpts.activeSellPrice = 1_496_000L;
            fullOpts.breakEvenPrice = GeTax.breakEvenSellPrice(4151, 1_452_000L);
            fullOpts.hoverX = 16 + (int) ((width - 32) * 0.62);
            PriceChartRenderer.render(
                    g2, new Rectangle(16, 36, width - 32, 230), series, fullOpts);

            // Net-margin-after-tax sparkline
            MarginSparkline.render(g2, new Rectangle(16, 274, width - 32, 34), series);

            // Bottom compact overlay card preview
            PriceChartRenderer.Options compactOpts = PriceChartRenderer.Options.compactOverlay();
            compactOpts.activeBuyPrice = 1_452_000L;
            compactOpts.breakEvenPrice = fullOpts.breakEvenPrice;
            PriceChartRenderer.render(
                    g2, new Rectangle(16, 318, Math.min(340, width - 32), 146), series, compactOpts);
        } finally {
            g2.dispose();
        }
        return img;
    }

    public static PriceSeries buildSampleSeries() {
        int n = 72;
        long baseTs = 1_764_278_400L;
        long[] ts = new long[n];
        long[] hi = new long[n];
        long[] lo = new long[n];
        long[] bv = new long[n];
        long[] sv = new long[n];

        for (int i = 0; i < n; i++) {
            ts[i] = baseTs + (i * 300L);
            double wave = Math.sin(i * 0.17) * 14_000.0 + Math.cos(i * 0.07) * 9_000.0;
            double dip = (i > 48 && i < 64) ? -16_000.0 : 0.0;
            long mid = Math.round(1_476_000.0 + wave + dip);
            long halfSpread = Math.round(21_000.0 + Math.sin(i * 0.29) * 5_500.0);
            hi[i] = mid + halfSpread;
            lo[i] = mid - halfSpread;
            bv[i] = Math.round(22.0 + Math.max(0.0, Math.sin(i * 0.21) * 35.0));
            sv[i] = Math.round(18.0 + Math.max(0.0, Math.cos(i * 0.19) * 30.0));
        }

        return new PriceSeries(4151, "5m", ts, hi, lo, bv, sv, System.currentTimeMillis());
    }

    public static void main(String[] args) throws Exception {
        String outPath = "chart-preview.png";
        for (int i = 0; i < args.length - 1; i++) {
            if ("--out".equals(args[i])) {
                outPath = args[i + 1];
            }
        }
        BufferedImage img = renderSampleCanvas(720, 480);
        File out = new File(outPath);
        if (out.getParentFile() != null) {
            out.getParentFile().mkdirs();
        }
        ImageIO.write(img, "PNG", out);
        System.out.println("WROTE_CHART_PREVIEW=" + out.getAbsolutePath());
    }
}
