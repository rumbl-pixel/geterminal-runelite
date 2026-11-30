package com.geterminal.ui.chart;

import com.geterminal.model.GeTax;
import com.geterminal.model.PriceSeries;
import com.geterminal.model.WikiItemQuote;
import java.util.Arrays;
import java.util.Locale;

/**
 * Adapts the plugin's existing OSRS Wiki {@link PriceSeries} ({@code 5m}/{@code 1h}) and optional
 * {@link WikiItemQuote} into an immutable, precomputed {@link ChartSeries} ready for Java2D rendering.
 *
 * <p>Uses exact 64-bit {@link GeTax} calculations (2% floor, 5M/item cap, &lt;50 GP exempt, all 47
 * exempt IDs) and computes PocketGE-style P20–P80 typical range percentiles plus 07flip-style
 * historical post-tax net margins.
 */
public final class ChartDataAdapter {
    private ChartDataAdapter() {
    }

    public enum Standing {
        DIP_BUY("DIP BUY"),
        FAIR("FAIR"),
        EXTENDED("EXTENDED"),
        UNKNOWN("NO DATA");

        public final String label;

        Standing(String label) {
            this.label = label;
        }
    }

    public static final class ChartSeries {
        public final int itemId;
        public final String itemName;
        public final String timestep;
        public final int count;
        public final long[] timestamps;
        public final long[] highs;
        public final long[] lows;
        public final long[] netMargins;
        public final boolean[] hasMargin;
        public final long[] buyVols;
        public final long[] sellVols;
        public final long minPrice;
        public final long maxPrice;
        public final long p20Price;
        public final long p80Price;
        public final int currentPercentile;
        public final Standing standing;
        public final long maxVolume;
        public final long totalBuyVol;
        public final long totalSellVol;
        public final double buyPressurePct;
        public final long avgNetMargin;
        public final long latestNetMargin;
        public final long minMargin;
        public final long maxMargin;
        public final boolean hasAnyMargin;
        public final long latestHigh;
        public final long latestLow;

        ChartSeries(
                int itemId,
                String itemName,
                String timestep,
                int count,
                long[] timestamps,
                long[] highs,
                long[] lows,
                long[] netMargins,
                boolean[] hasMargin,
                long[] buyVols,
                long[] sellVols,
                long minPrice,
                long maxPrice,
                long p20Price,
                long p80Price,
                int currentPercentile,
                Standing standing,
                long maxVolume,
                long totalBuyVol,
                long totalSellVol,
                double buyPressurePct,
                long avgNetMargin,
                long latestNetMargin,
                long minMargin,
                long maxMargin,
                boolean hasAnyMargin,
                long latestHigh,
                long latestLow) {
            this.itemId = itemId;
            this.itemName = itemName;
            this.timestep = timestep;
            this.count = count;
            this.timestamps = timestamps;
            this.highs = highs;
            this.lows = lows;
            this.netMargins = netMargins;
            this.hasMargin = hasMargin;
            this.buyVols = buyVols;
            this.sellVols = sellVols;
            this.minPrice = minPrice;
            this.maxPrice = maxPrice;
            this.p20Price = p20Price;
            this.p80Price = p80Price;
            this.currentPercentile = currentPercentile;
            this.standing = standing;
            this.maxVolume = maxVolume;
            this.totalBuyVol = totalBuyVol;
            this.totalSellVol = totalSellVol;
            this.buyPressurePct = buyPressurePct;
            this.avgNetMargin = avgNetMargin;
            this.latestNetMargin = latestNetMargin;
            this.minMargin = minMargin;
            this.maxMargin = maxMargin;
            this.hasAnyMargin = hasAnyMargin;
            this.latestHigh = latestHigh;
            this.latestLow = latestLow;
        }

        public boolean isEmpty() {
            return count == 0 || maxPrice <= 0L;
        }

        public long totalVolume() {
            return totalBuyVol + totalSellVol;
        }
    }

    public static ChartSeries from(PriceSeries series, WikiItemQuote quote) {
        String name = quote != null && quote.name != null && !quote.name.isEmpty()
                ? quote.name
                : (series != null ? "Item #" + series.itemId : "Item");
        int itemId = series != null ? series.itemId : (quote != null ? quote.id : -1);
        String timestep = series != null && series.timestep != null ? series.timestep : "5m";

        if (series == null || series.timestamps == null || series.timestamps.length == 0) {
            return empty(itemId, name, timestep);
        }

        int n = Math.min(
                series.timestamps.length,
                Math.min(
                        series.highs != null ? series.highs.length : 0,
                        series.lows != null ? series.lows.length : 0));
        if (n <= 0) {
            return empty(itemId, name, timestep);
        }

        long[] timestamps = new long[n];
        long[] highs = new long[n];
        long[] lows = new long[n];
        long[] netMargins = new long[n];
        boolean[] hasMargin = new boolean[n];
        long[] buyVols = new long[n];
        long[] sellVols = new long[n];
        long[] mids = new long[n];
        int midCount = 0;

        long minPrice = Long.MAX_VALUE;
        long maxPrice = 0L;
        long maxVolume = 0L;
        long totalBuyVol = 0L;
        long totalSellVol = 0L;
        long marginSum = 0L;
        int marginCount = 0;
        long latestNetMargin = 0L;
        long minMargin = Long.MAX_VALUE;
        long maxMargin = Long.MIN_VALUE;
        long latestHigh = 0L;
        long latestLow = 0L;

        for (int i = 0; i < n; i++) {
            timestamps[i] = series.timestamps[i];
            long hi = Math.max(0L, series.highs[i]);
            long lo = Math.max(0L, series.lows[i]);
            highs[i] = hi;
            lows[i] = lo;

            if (hi > 0L) {
                minPrice = Math.min(minPrice, hi);
                maxPrice = Math.max(maxPrice, hi);
                latestHigh = hi;
            }
            if (lo > 0L) {
                minPrice = Math.min(minPrice, lo);
                maxPrice = Math.max(maxPrice, lo);
                latestLow = lo;
            }

            long mid = (hi > 0L && lo > 0L) ? (hi + lo) / 2L : (hi > 0L ? hi : lo);
            if (mid > 0L) {
                mids[midCount++] = mid;
            }

            if (hi > 0L && lo > 0L) {
                long net = GeTax.netFlipProfit(itemId, lo, hi, 1L);
                netMargins[i] = net;
                hasMargin[i] = true;
                marginSum += net;
                marginCount++;
                latestNetMargin = net;
                minMargin = Math.min(minMargin, net);
                maxMargin = Math.max(maxMargin, net);
            }

            long bv = (series.highVols != null && i < series.highVols.length)
                    ? Math.max(0L, series.highVols[i])
                    : 0L;
            long sv = (series.lowVols != null && i < series.lowVols.length)
                    ? Math.max(0L, series.lowVols[i])
                    : 0L;
            buyVols[i] = bv;
            sellVols[i] = sv;
            totalBuyVol += bv;
            totalSellVol += sv;
            maxVolume = Math.max(maxVolume, bv + sv);
        }

        if (minPrice == Long.MAX_VALUE || maxPrice <= 0L) {
            return empty(itemId, name, timestep);
        }

        long p20 = minPrice;
        long p80 = maxPrice;
        int pctRank = 50;
        Standing standing = Standing.UNKNOWN;

        if (midCount > 0) {
            long[] sortedMids = Arrays.copyOf(mids, midCount);
            Arrays.sort(sortedMids);
            p20 = percentile(sortedMids, 0.20);
            p80 = percentile(sortedMids, 0.80);

            long refMid;
            if (quote != null && quote.instantBuy > 0L && quote.instantSell > 0L) {
                refMid = (quote.instantBuy + quote.instantSell) / 2L;
            } else {
                refMid = mids[midCount - 1];
            }

            int belowOrEqual = 0;
            for (int i = 0; i < midCount; i++) {
                if (sortedMids[i] <= refMid) {
                    belowOrEqual++;
                }
            }
            pctRank = (int) Math.round((belowOrEqual * 100.0) / midCount);
            pctRank = Math.max(0, Math.min(100, pctRank));
            if (pctRank <= 25) {
                standing = Standing.DIP_BUY;
            } else if (pctRank >= 75) {
                standing = Standing.EXTENDED;
            } else {
                standing = Standing.FAIR;
            }
        }

        long totalVol = totalBuyVol + totalSellVol;
        double buyPressurePct = totalVol > 0L ? (totalBuyVol * 100.0) / totalVol : 50.0;
        long avgNetMargin = marginCount > 0 ? marginSum / marginCount : 0L;
        boolean hasAnyMargin = marginCount > 0;
        if (!hasAnyMargin) {
            minMargin = 0L;
            maxMargin = 0L;
        }

        return new ChartSeries(
                itemId,
                name,
                timestep,
                n,
                timestamps,
                highs,
                lows,
                netMargins,
                hasMargin,
                buyVols,
                sellVols,
                minPrice,
                maxPrice,
                p20,
                p80,
                pctRank,
                standing,
                maxVolume,
                totalBuyVol,
                totalSellVol,
                buyPressurePct,
                avgNetMargin,
                latestNetMargin,
                minMargin,
                maxMargin,
                hasAnyMargin,
                latestHigh > 0L ? latestHigh : (quote != null ? quote.instantSell : 0L),
                latestLow > 0L ? latestLow : (quote != null ? quote.instantBuy : 0L));
    }

    private static ChartSeries empty(int itemId, String name, String timestep) {
        return new ChartSeries(
                itemId,
                name,
                timestep,
                0,
                new long[0],
                new long[0],
                new long[0],
                new long[0],
                new boolean[0],
                new long[0],
                new long[0],
                0L,
                0L,
                0L,
                0L,
                50,
                Standing.UNKNOWN,
                0L,
                0L,
                0L,
                50.0,
                0L,
                0L,
                0L,
                0L,
                false,
                0L,
                0L);
    }

    private static long percentile(long[] sorted, double p) {
        if (sorted.length == 0) {
            return 0L;
        }
        double idx = p * (sorted.length - 1);
        int lo = (int) Math.floor(idx);
        int hi = (int) Math.ceil(idx);
        if (lo == hi) {
            return sorted[lo];
        }
        double frac = idx - lo;
        return Math.round(sorted[lo] + frac * (sorted[hi] - sorted[lo]));
    }

    /**
     * Formats 64-bit GP amounts cleanly (supports values above 2.147B).
     */
    public static String formatGp(long gp) {
        boolean neg = gp < 0L;
        long abs = gp == Long.MIN_VALUE ? Long.MAX_VALUE : Math.abs(gp);
        String prefix = neg ? "-" : "";
        if (abs >= 1_000_000_000L) {
            return String.format(Locale.US, "%s%.2fB", prefix, abs / 1_000_000_000.0);
        }
        if (abs >= 1_000_000L) {
            return String.format(Locale.US, "%s%.2fM", prefix, abs / 1_000_000.0);
        }
        if (abs >= 10_000L) {
            return String.format(Locale.US, "%s%.1fk", prefix, abs / 1_000.0);
        }
        return String.format(Locale.US, "%s%,d", prefix, abs);
    }

    public static String formatSignedGp(long gp) {
        return gp > 0L ? "+" + formatGp(gp) : formatGp(gp);
    }
}
