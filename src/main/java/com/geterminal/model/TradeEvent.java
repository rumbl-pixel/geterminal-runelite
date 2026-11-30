package com.geterminal.model;

import lombok.Builder;
import lombok.Value;

/**
 * Normalized Grand Exchange trade/offer event for local persistence and optional /api/trades sync.
 */
@Value
@Builder
public class TradeEvent {
    String rsn;
    int slot;
    int itemId;
    String itemName;
    String state;
    long price;
    long totalQty;
    long filledQty;
    long spent;
    long tax;
    long timestamp;
}
