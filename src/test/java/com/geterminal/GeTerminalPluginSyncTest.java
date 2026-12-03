package com.geterminal;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class GeTerminalPluginSyncTest {
    @Test
    public void testResolveOfferSpentHandlesNative64BitSubOfferAndOverflowFallback() {
        // Normal trade
        assertEquals(6_000_000L, GeTerminalPlugin.resolveOfferSpent(6_000_000L, 1_500_000L, 4));

        // Better-than-offer fill (spent < price * qty) preserves exact actual spent
        assertEquals(5_800_000L, GeTerminalPlugin.resolveOfferSpent(5_800_000L, 1_500_000L, 4));

        // Native 64-bit >2.147B Platinum-token trade (no truncation)
        assertEquals(3_500_000_000L, GeTerminalPlugin.resolveOfferSpent(3_500_000_000L, 3_500_000_000L, 1));
        assertEquals(10_500_000_000L, GeTerminalPlugin.resolveOfferSpent(10_500_000_000L, 3_500_000_000L, 3));

        // Sign-extended negative 32-bit overflow between 2.147B and 4.294B
        long wrapped3_5B = (long) (int) 3_500_000_000L;
        assertEquals(3_500_000_000L, GeTerminalPlugin.resolveOfferSpent(wrapped3_5B, 1_750_000_000L, 2));

        // Positive >4.294B 32-bit wraparound (e.g., 3x 1.5B = 4.5B wraps to +205,032,704)
        long wrapped4_5B = (long) (int) 4_500_000_000L;
        assertTrue(wrapped4_5B > 0L);
        assertEquals(4_500_000_000L, GeTerminalPlugin.resolveOfferSpent(wrapped4_5B, 1_500_000_000L, 3));

        // Better-than-offer fill with positive >4.294B wraparound (offered 4.5B, filled 4.44B)
        long wrapped4_44B = (long) (int) 4_440_000_000L;
        assertTrue(wrapped4_44B > 0L);
        assertEquals(4_440_000_000L, GeTerminalPlugin.resolveOfferSpent(wrapped4_44B, 1_500_000_000L, 3));

        // Double wraparound (>8.59B) landing on positive int (3x 3.5B = 10.5B)
        long wrapped10_5B = (long) (int) 10_500_000_000L;
        assertTrue(wrapped10_5B > 0L);
        assertEquals(10_500_000_000L, GeTerminalPlugin.resolveOfferSpent(wrapped10_5B, 3_500_000_000L, 3));

        // Zero spent fallback when filledQty > 0 and price > 0
        assertEquals(3_000_000L, GeTerminalPlugin.resolveOfferSpent(0L, 1_500_000L, 2));

        // Zero filled qty -> 0
        assertEquals(0L, GeTerminalPlugin.resolveOfferSpent(0L, 1_500_000L, 0));
    }

    @Test
    public void testInputFillModePromptGuardPreventsPriceIntoQuantityBox() {
        assertTrue(GeTerminalPlugin.isPromptMatchingMode(
                "Set a price for each item:", GeTerminalPlugin.InputFillMode.PRICE));
        assertFalse(GeTerminalPlugin.isPromptMatchingMode(
                "How many do you wish to buy?", GeTerminalPlugin.InputFillMode.PRICE));
        assertFalse(GeTerminalPlugin.isPromptMatchingMode(
                "How many would you like to make?", GeTerminalPlugin.InputFillMode.PRICE));

        assertTrue(GeTerminalPlugin.isPromptMatchingMode(
                "How many do you wish to buy?", GeTerminalPlugin.InputFillMode.QUANTITY));
        assertFalse(GeTerminalPlugin.isPromptMatchingMode(
                "Set a price for each item:", GeTerminalPlugin.InputFillMode.QUANTITY));
        assertFalse(GeTerminalPlugin.isPromptMatchingMode(null, GeTerminalPlugin.InputFillMode.PRICE));
    }
}
