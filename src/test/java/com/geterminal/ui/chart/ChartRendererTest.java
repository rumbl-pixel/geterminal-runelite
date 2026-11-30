package com.geterminal.ui.chart;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.geterminal.model.PriceSeries;
import com.geterminal.ui.Palette;
import com.geterminal.ui.chart.ChartDataAdapter.ChartSeries;
import com.geterminal.ui.chart.ChartDataAdapter.Standing;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.image.BufferedImage;
import org.junit.Test;

public class ChartRendererTest {

    @Test
    public void adapterComputesExactGeTaxPercentilesAnd64BitFormatting() {
        // Tax-exempt Old school bond (ID 13190) at >2.147B price safety check
        long[] ts = {1000L, 1300L, 1600L, 1900L, 2200L};
        long[] hi = {2_500_000_000L, 2_520_000_000L, 2_510_000_000L, 2_505_000_000L, 2_490_000_000L};
        long[] lo = {2_480_000_000L, 2_490_000_000L, 2_485_000_000L, 2_480_000_000L, 2_470_000_000L};
        long[] bv = {5L, 8L, 6L, 4L, 7L};
        long[] sv = {2L, 3L, 4L, 5L, 6L};

        PriceSeries raw = new PriceSeries(13190, "5m", ts, hi, lo, bv, sv, 0L);
        ChartSeries series = ChartDataAdapter.from(raw, null);

        assertFalse(series.isEmpty());
        assertEquals(5, series.count);
        assertEquals(2_470_000_000L, series.minPrice);
        assertEquals(2_520_000_000L, series.maxPrice);
        assertTrue(series.p20Price <= series.p80Price);
        // Latest candle is the lowest -> DIP_BUY standing
        assertEquals(Standing.DIP_BUY, series.standing);
        // Exempt item ID 13190 pays 0 tax: netMargin = hi - lo = 20,000,000
        assertEquals(20_000_000L, series.latestNetMargin);
        assertEquals(30L, series.totalBuyVol);
        assertEquals(20L, series.totalSellVol);
        assertEquals(60.0, series.buyPressurePct, 0.01);
        assertEquals("2.50B", ChartDataAdapter.formatGp(2_500_000_000L));
    }

    @Test
    public void adapterHandlesNullAndEmptySeriesSafely() {
        ChartSeries empty = ChartDataAdapter.from(null, null);
        assertTrue(empty.isEmpty());
        assertEquals(Standing.UNKNOWN, empty.standing);
        assertFalse(empty.hasAnyMargin);
    }

    @Test
    public void priceChartRendererAndSparklineRenderHeadlessWithoutErrors() {
        BufferedImage img = ChartPreview.renderSampleCanvas(640, 460);
        assertEquals(640, img.getWidth());
        assertEquals(460, img.getHeight());

        // Verify non-blank pixels exist (drawn in amber/green/red over CANVAS_BG)
        int bgRgb = Palette.CANVAS_BG.getRGB();
        int nonBgPixels = 0;
        for (int y = 0; y < img.getHeight(); y += 2) {
            for (int x = 0; x < img.getWidth(); x += 2) {
                if (img.getRGB(x, y) != bgRgb) {
                    nonBgPixels++;
                }
            }
        }
        assertTrue("Expected chart canvas to contain rendered primitives", nonBgPixels > 1000);

        // Also verify empty series renders cleanly without throwing
        BufferedImage emptyImg = new BufferedImage(220, 120, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g2 = emptyImg.createGraphics();
        try {
            ChartSeries empty = ChartDataAdapter.from(null, null);
            PriceChartRenderer.render(
                    g2, new Rectangle(0, 0, 220, 90), empty, PriceChartRenderer.Options.compactOverlay());
            MarginSparkline.render(g2, new Rectangle(0, 92, 220, 26), empty);
        } finally {
            g2.dispose();
        }
    }
}
