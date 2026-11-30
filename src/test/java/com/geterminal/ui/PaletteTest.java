package com.geterminal.ui;

import static org.junit.Assert.assertEquals;

import java.awt.Color;
import org.junit.Test;

public class PaletteTest {
    @Test
    public void testTrueBloombergAmberPaletteHexValues() {
        assertEquals(new Color(0xF2, 0x9A, 0x2E), Palette.AMBER_HIGHLIGHT);
        assertEquals(new Color(0xD9, 0x7B, 0x18), Palette.AMBER_PRIMARY);
        assertEquals(new Color(0xA6, 0x7E, 0x56), Palette.MUTED_LABEL);
        assertEquals(new Color(0x63, 0x49, 0x30), Palette.DIM_TEXT);
        assertEquals(new Color(0x3D, 0x27, 0x12), Palette.HAIRLINE_BORDER);
        assertEquals(new Color(0x1F, 0x15, 0x0C), Palette.GRIDLINE);
        assertEquals(new Color(0x26, 0x17, 0x08), Palette.CHIP_AMBER_BG);
        assertEquals(new Color(0x15, 0x0E, 0x08), Palette.TITLE_STRIP);

        // Preserved obsidian surfaces & profit/loss accents
        assertEquals(new Color(0x08, 0x08, 0x0A), Palette.CANVAS_BG);
        assertEquals(new Color(0x0D, 0x0D, 0x10), Palette.PANEL_SURFACE);
        assertEquals(new Color(0x11, 0x11, 0x15), Palette.ROW_ALT);
        assertEquals(new Color(0x55, 0xC4, 0x6A), Palette.PROFIT_GREEN);
        assertEquals(new Color(0x1E, 0x3A, 0x22), Palette.FILL_FLASH);
        assertEquals(new Color(0xF0, 0x56, 0x3F), Palette.LOSS_RED);
        assertEquals(new Color(0x2D, 0x14, 0x12), Palette.CHIP_RED_BG);
    }
}
