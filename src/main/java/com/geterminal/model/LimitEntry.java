package com.geterminal.model;

/**
 * Rolling 4-hour Grand Exchange buy-limit consumption entry.
 */
public class LimitEntry {
    public int itemId;
    public int quantity;
    public long timestampMs;

    public LimitEntry() {
    }

    public LimitEntry(int itemId, int quantity, long timestampMs) {
        this.itemId = itemId;
        this.quantity = quantity;
        this.timestampMs = timestampMs;
    }
}
