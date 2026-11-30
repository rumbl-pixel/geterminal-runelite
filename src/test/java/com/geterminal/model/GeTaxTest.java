package com.geterminal.model;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class GeTaxTest {
    @Test
    public void testSubFiftyGpItemsAreTaxExempt() {
        assertEquals(0L, GeTax.taxPerItem(0L));
        assertEquals(0L, GeTax.taxPerItem(1L));
        assertEquals(0L, GeTax.taxPerItem(13L));
        assertEquals(0L, GeTax.taxPerItem(49L));
        assertTrue(GeTax.isExempt(7936, 49L));

        assertEquals(1L, GeTax.taxPerItem(50L));
        assertFalse(GeTax.isExempt(7936, 50L));
    }

    @Test
    public void testStandardTwoPercentFloorRounding() {
        assertEquals(1L, GeTax.taxPerItem(99L));
        assertEquals(2L, GeTax.taxPerItem(100L));
        assertEquals(4L, GeTax.taxPerItem(204L));
        assertEquals(4L, GeTax.taxPerItem(205L));
        assertEquals(30_000L, GeTax.taxPerItem(4151, 1_500_000L));
        assertEquals(1_470_000L, GeTax.netSaleUnitPrice(4151, 1_500_000L));
    }

    @Test
    public void testFiveMillionTaxCap() {
        assertEquals(4_999_999L, GeTax.taxPerItem(249_999_999L));
        assertEquals(5_000_000L, GeTax.taxPerItem(250_000_000L));
        assertEquals(5_000_000L, GeTax.taxPerItem(20997, 1_750_000_000L));
        assertEquals(5_000_000L, GeTax.taxPerItem(20997, 3_000_000_000L));
    }

    @Test
    public void testOfficialExemptItemIdsPayZeroTax() {
        assertEquals(47, GeTax.TAX_EXEMPT_IDS.size());
        // Old school bond (13190), Shrimps (315), Ardougne tablet (8011), Civitas fortis (28824)
        assertEquals(0L, GeTax.taxPerItem(13190, 15_000_000L));
        assertEquals(15_000_000L, GeTax.netSaleUnitPrice(13190, 15_000_000L));
        assertEquals(0L, GeTax.taxPerItem(315, 500L));
        assertEquals(0L, GeTax.taxPerItem(8011, 950L));
        assertEquals(0L, GeTax.taxPerItem(28824, 1_200L));
    }

    @Test
    public void testPlatinumTokenOverTwoBillionNoIntOverflow() {
        int itemId = 20997; // Twisted bow / high-tier gear ID
        long buyPrice = 3_000_000_000L;
        long sellPrice = 3_020_000_000L;
        long qty = 4L;

        assertEquals(20_000_000L, GeTax.totalTax(itemId, sellPrice, qty));
        assertEquals(60_000_000L, GeTax.netFlipProfit(itemId, buyPrice, sellPrice, qty));
        assertTrue(GeTax.netFlipProfit(itemId, buyPrice, sellPrice, qty) > 0L);
    }

    @Test
    public void testBreakEvenSellPriceExactness() {
        assertEquals(49L, GeTax.breakEvenSellPrice(7936, 49L));
        assertEquals(204L, GeTax.breakEvenSellPrice(9999, 200L));
        assertTrue(GeTax.netSaleUnitPrice(9999, 204L) >= 200L);
        assertTrue(GeTax.netSaleUnitPrice(9999, 203L) < 200L);

        assertEquals(249_999_999L, GeTax.breakEvenSellPrice(4151, 245_000_000L));
        assertEquals(245_000_000L, GeTax.netSaleUnitPrice(4151, 249_999_999L));

        assertEquals(3_005_000_000L, GeTax.breakEvenSellPrice(20997, 3_000_000_000L));
        assertEquals(15_000_000L, GeTax.breakEvenSellPrice(13190, 15_000_000L));
    }

    @Test
    public void testRoiPercentCalculations() {
        double bondRoi = GeTax.roiPercent(13190, 10_000_000L, 10_500_000L);
        assertEquals(5.0, bondRoi, 0.001);

        double cappedRoi = GeTax.roiPercent(20997, 1_000_000_000L, 1_025_000_000L);
        assertEquals(2.0, cappedRoi, 0.001);

        // Zero buy price -> 0.0% (no division by zero)
        assertEquals(0.0, GeTax.roiPercent(4151, 0L, 1_500_000L), 0.0001);
        // Near-Long.MAX_VALUE break-even does not overflow negative
        assertEquals(Long.MAX_VALUE, GeTax.breakEvenSellPrice(20997, Long.MAX_VALUE - 100L));
    }
}
