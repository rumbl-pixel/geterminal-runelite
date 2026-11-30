package com.geterminal.model;

/**
 * Unmatched FIFO buy inventory lot waiting to pair against future GE sells.
 */
public class OpenLot {
    public int itemId;
    public String itemName;
    public long unitPrice;
    public int originalQty;
    public int remainingQty;
    public long openedAtMs;

    public OpenLot() {
    }

    public OpenLot(int itemId, String itemName, long unitPrice, int originalQty, int remainingQty, long openedAtMs) {
        this.itemId = itemId;
        this.itemName = itemName;
        this.unitPrice = unitPrice;
        this.originalQty = originalQty;
        this.remainingQty = remainingQty;
        this.openedAtMs = openedAtMs;
    }
}
