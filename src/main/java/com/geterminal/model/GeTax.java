package com.geterminal.model;

import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

/**
 * Exact OSRS Grand Exchange 2% sell tax calculator using 64-bit long math for >2.147B safety.
 */
public final class GeTax {
    private GeTax() {
    }

    public static final long TAX_RATE_NUM = 2L;
    public static final long TAX_RATE_DEN = 100L;
    public static final long TAX_CAP_PER_ITEM = 5_000_000L;
    public static final long TAX_EXEMPT_BELOW = 50L;

    /**
     * All 47 official GE tax-exempt item IDs (13 original Dec 2021 + 34 added May 2025).
     */
    public static final Set<Integer> TAX_EXEMPT_IDS;

    static {
        Set<Integer> ids = new HashSet<>();
        // Original 13 exempt items (Dec 2021)
        Collections.addAll(ids,
                233, 952, 1733, 1735, 1755, 2347, 5325, 5329, 5331, 5341, 5343, 8794, 13190);
        // Additional 34 starter consumables & teleports (May 2025)
        Collections.addAll(ids,
                315, 329, 347, 351, 355, 361, 365, 379, 558, 806, 807, 808, 882, 884, 886,
                1891, 2140, 2142, 2309, 2327, 2552, 3008, 3010, 3012, 3014, 3853,
                8007, 8008, 8009, 8010, 8011, 8013, 28790, 28824);
        TAX_EXEMPT_IDS = Collections.unmodifiableSet(ids);
    }

    public static boolean isExempt(int itemId, long unitSellPrice) {
        if (unitSellPrice < TAX_EXEMPT_BELOW) {
            return true;
        }
        return itemId > 0 && TAX_EXEMPT_IDS.contains(itemId);
    }

    public static long taxPerItem(long unitSellPrice) {
        return taxPerItem(-1, unitSellPrice);
    }

    public static long taxPerItem(int itemId, long unitSellPrice) {
        if (unitSellPrice <= 0L || isExempt(itemId, unitSellPrice)) {
            return 0L;
        }
        long rawTax = (unitSellPrice / TAX_RATE_DEN) * TAX_RATE_NUM
                + ((unitSellPrice % TAX_RATE_DEN) * TAX_RATE_NUM) / TAX_RATE_DEN;
        return Math.min(rawTax, TAX_CAP_PER_ITEM);
    }

    public static long totalTax(int itemId, long unitSellPrice, long quantity) {
        if (quantity <= 0L || unitSellPrice <= 0L) {
            return 0L;
        }
        return Math.multiplyExact(taxPerItem(itemId, unitSellPrice), quantity);
    }

    public static long netSaleUnitPrice(int itemId, long unitSellPrice) {
        if (unitSellPrice <= 0L) {
            return 0L;
        }
        return unitSellPrice - taxPerItem(itemId, unitSellPrice);
    }

    public static long netFlipProfit(
            int itemId, long unitBuyPrice, long unitSellPrice, long quantity) {
        if (quantity <= 0L) {
            return 0L;
        }
        long netPerUnit = netSaleUnitPrice(itemId, unitSellPrice) - unitBuyPrice;
        return Math.multiplyExact(netPerUnit, quantity);
    }

    public static double roiPercent(int itemId, long unitBuyPrice, long unitSellPrice) {
        if (unitBuyPrice <= 0L) {
            return 0.0;
        }
        long netMargin = netSaleUnitPrice(itemId, unitSellPrice) - unitBuyPrice;
        return ((double) netMargin / (double) unitBuyPrice) * 100.0;
    }

    /**
     * Exact lowest integer sell price whose net proceeds recover >= unitBuyPrice after tax.
     */
    public static long breakEvenSellPrice(int itemId, long unitBuyPrice) {
        if (unitBuyPrice <= 0L) {
            return 0L;
        }
        if (isExempt(itemId, unitBuyPrice)) {
            return unitBuyPrice;
        }
        long candidate;
        if (unitBuyPrice >= 245_000_000L) {
            if (unitBuyPrice > Long.MAX_VALUE - TAX_CAP_PER_ITEM) {
                return Long.MAX_VALUE;
            }
            candidate = unitBuyPrice + TAX_CAP_PER_ITEM;
        } else {
            long num = Math.multiplyExact(unitBuyPrice, 100L);
            candidate = (num + 97L) / 98L;
        }
        while (candidate < Long.MAX_VALUE && netSaleUnitPrice(itemId, candidate) < unitBuyPrice) {
            candidate++;
        }
        while (candidate > unitBuyPrice && netSaleUnitPrice(itemId, candidate - 1L) >= unitBuyPrice) {
            candidate--;
        }
        return candidate;
    }
}
