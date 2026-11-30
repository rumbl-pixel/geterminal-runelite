package com.geterminal.model;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

public class GeInputParserTest {
    @Test
    public void testParsesExactAndSuffixInputs() {
        assertEquals(1_250L, GeInputParser.parseGpInput("1250"));
        assertEquals(1_250L, GeInputParser.parseGpInput("1,250*"));
        assertEquals(25_000L, GeInputParser.parseGpInput("25k*"));
        assertEquals(2_500L, GeInputParser.parseGpInput("2.5k"));
        assertEquals(18_420_000L, GeInputParser.parseGpInput("18.42m"));
        assertEquals(3_000_000_000L, GeInputParser.parseGpInput("3b*"));
        assertEquals(1_650_000_000L, GeInputParser.parseGpInput("1.65B gp"));
    }

    @Test
    public void testRejectsInvalidOrNegativeInputs() {
        assertEquals(-1L, GeInputParser.parseGpInput(null));
        assertEquals(-1L, GeInputParser.parseGpInput(""));
        assertEquals(-1L, GeInputParser.parseGpInput("*"));
        assertEquals(-1L, GeInputParser.parseGpInput("-500"));
        assertEquals(-1L, GeInputParser.parseGpInput("abc"));
        assertEquals(-1L, GeInputParser.parseGpInput("1e6"));
        assertEquals(-1L, GeInputParser.parseGpInput("99999999999999999999b"));
        assertEquals(25_000L, GeInputParser.parseGpInput("25k**"));
        assertEquals(0L, GeInputParser.parseGpInput("0"));
    }
}
