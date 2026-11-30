package com.geterminal.model;

/**
 * Completed FIFO flip record (or margin check when marginCheck == true).
 */
public class FlipRecord {
    public String id;
    public String rsn;
    public int itemId;
    public String itemName;
    public int quantity;
    public long buyUnitPrice;
    public long sellUnitPrice;
    public long taxPaid;
    public long netProfit;
    public long openedAtMs;
    public long closedAtMs;
    public boolean marginCheck;

    public FlipRecord() {
    }

    public FlipRecord(
            String id,
            String rsn,
            int itemId,
            String itemName,
            int quantity,
            long buyUnitPrice,
            long sellUnitPrice,
            long taxPaid,
            long netProfit,
            long openedAtMs,
            long closedAtMs,
            boolean marginCheck) {
        this.id = id;
        this.rsn = rsn;
        this.itemId = itemId;
        this.itemName = itemName;
        this.quantity = quantity;
        this.buyUnitPrice = buyUnitPrice;
        this.sellUnitPrice = sellUnitPrice;
        this.taxPaid = taxPaid;
        this.netProfit = netProfit;
        this.openedAtMs = openedAtMs;
        this.closedAtMs = closedAtMs;
        this.marginCheck = marginCheck;
    }
}
