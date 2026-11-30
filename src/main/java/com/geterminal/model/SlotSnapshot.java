package com.geterminal.model;

/**
 * Live state snapshot for one of the 8 Grand Exchange offer slots.
 */
public class SlotSnapshot {
    public int slot;
    public int itemId;
    public String itemName;
    public String state;
    public long price;
    public int totalQty;
    public int filledQty;
    public long spent;
    public long openedAtMs;
    public long lastFillAtMs;
    public long lastUpdatedMs;

    public SlotSnapshot() {
    }

    public static SlotSnapshot empty(int slot, long nowMs) {
        SlotSnapshot s = new SlotSnapshot();
        s.slot = slot;
        s.state = "EMPTY";
        s.itemName = "";
        s.lastUpdatedMs = nowMs;
        return s;
    }

    public boolean isEmpty() {
        return itemId <= 0 || "EMPTY".equals(state);
    }

    public boolean isBuy() {
        return "BUYING".equals(state) || "BOUGHT".equals(state) || "CANCELLED_BUY".equals(state);
    }

    public boolean isSell() {
        return "SELLING".equals(state) || "SOLD".equals(state) || "CANCELLED_SELL".equals(state);
    }

    public boolean isTerminal() {
        return "BOUGHT".equals(state)
                || "SOLD".equals(state)
                || "CANCELLED_BUY".equals(state)
                || "CANCELLED_SELL".equals(state);
    }

    public boolean isFlashActive(long nowMs, long flashWindowMs) {
        return lastFillAtMs > 0L && nowMs >= lastFillAtMs && (nowMs - lastFillAtMs) <= flashWindowMs;
    }
}
