package com.geterminal;

import static org.junit.Assert.assertEquals;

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

        // Sign-extended negative 32-bit overflow between 2.147B and 4.29B
        long wrapped3_5B = (long) (int) 3_500_000_000L;
        assertEquals(3_500_000_000L, GeTerminalPlugin.resolveOfferSpent(wrapped3_5B, 1_750_000_000L, 2));

        // Zero spent fallback when filledQty > 0 and price > 0
        assertEquals(3_000_000L, GeTerminalPlugin.resolveOfferSpent(0L, 1_500_000L, 2));

        // Zero filled qty -> 0
        assertEquals(0L, GeTerminalPlugin.resolveOfferSpent(0L, 1_500_000L, 0));
    }
}
