package com.geterminal.model;

/**
 * Combined OSRS Wiki mapping, latest quote, and 5m/1h flow snapshot for one tradeable item.
 */
public final class WikiItemQuote {
    public final int id;
    public final String name;
    public final boolean members;
    public final int buyLimit;
    public final int highAlch;
    public final long instantSell;
    public final long instantBuy;
    public final long highTime;
    public final long lowTime;
    public final long highVol5m;
    public final long lowVol5m;
    public final long highVol1h;
    public final long lowVol1h;
    public final long avgHigh1h;
    public final long avgLow1h;

    public WikiItemQuote(
            int id,
            String name,
            boolean members,
            int buyLimit,
            int highAlch,
            long instantSell,
            long instantBuy,
            long highTime,
            long lowTime,
            long highVol5m,
            long lowVol5m,
            long highVol1h,
            long lowVol1h,
            long avgHigh1h,
            long avgLow1h) {
        this.id = id;
        this.name = name;
        this.members = members;
        this.buyLimit = buyLimit;
        this.highAlch = highAlch;
        this.instantSell = instantSell;
        this.instantBuy = instantBuy;
        this.highTime = highTime;
        this.lowTime = lowTime;
        this.highVol5m = highVol5m;
        this.lowVol5m = lowVol5m;
        this.highVol1h = highVol1h;
        this.lowVol1h = lowVol1h;
        this.avgHigh1h = avgHigh1h;
        this.avgLow1h = avgLow1h;
    }

    public long netMargin() {
        if (instantBuy <= 0L || instantSell <= 0L) {
            return 0L;
        }
        return GeTax.netFlipProfit(id, instantBuy, instantSell, 1L);
    }

    public double roiPct() {
        return GeTax.roiPercent(id, instantBuy, instantSell);
    }

    public long vol1h() {
        return Math.max(0L, highVol1h) + Math.max(0L, lowVol1h);
    }

    public long vol5m() {
        return Math.max(0L, highVol5m) + Math.max(0L, lowVol5m);
    }

    public long potential4hProfit() {
        if (buyLimit <= 0) {
            return 0L;
        }
        long m = netMargin();
        return m > 0L ? m * (long) buyLimit : 0L;
    }

    public boolean isStale(long nowSec, long maxAgeSec) {
        long newest = Math.max(highTime, lowTime);
        if (newest <= 0L) {
            return true;
        }
        return (nowSec - newest) > maxAgeSec;
    }
}
