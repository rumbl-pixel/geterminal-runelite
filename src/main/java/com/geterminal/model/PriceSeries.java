package com.geterminal.model;

/**
 * Historical OSRS Wiki timeseries window (`5m` or `1h`) for one item.
 */
public final class PriceSeries {
    public final int itemId;
    public final String timestep;
    public final long[] timestamps;
    public final long[] highs;
    public final long[] lows;
    public final long[] highVols;
    public final long[] lowVols;
    public final long fetchedAtMs;

    public PriceSeries(
            int itemId,
            String timestep,
            long[] timestamps,
            long[] highs,
            long[] lows,
            long[] highVols,
            long[] lowVols,
            long fetchedAtMs) {
        this.itemId = itemId;
        this.timestep = timestep;
        this.timestamps = timestamps;
        this.highs = highs;
        this.lows = lows;
        this.highVols = highVols;
        this.lowVols = lowVols;
        this.fetchedAtMs = fetchedAtMs;
    }

    public boolean isExpired(long nowMs, long ttlMs) {
        return (nowMs - fetchedAtMs) > ttlMs;
    }

    public long totalHighVolume() {
        long sum = 0L;
        for (long v : highVols) {
            sum += v;
        }
        return sum;
    }

    public long totalLowVolume() {
        long sum = 0L;
        for (long v : lowVols) {
            sum += v;
        }
        return sum;
    }
}
