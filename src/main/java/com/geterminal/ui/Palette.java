package com.geterminal.ui;

import java.awt.Color;

/**
 * High-contrast obsidian and amber Bloomberg-style financial terminal color palette.
 */
public final class Palette {
    private Palette() {
    }

    public static final Color CANVAS_BG = new Color(0x08, 0x08, 0x0A);
    public static final Color PANEL_SURFACE = new Color(0x0D, 0x0D, 0x10);
    public static final Color ROW_ALT = new Color(0x11, 0x11, 0x15);
    public static final Color TITLE_STRIP = new Color(0x15, 0x0E, 0x08);
    public static final Color HAIRLINE_BORDER = new Color(0x3D, 0x27, 0x12);
    public static final Color GRIDLINE = new Color(0x1F, 0x15, 0x0C);

    public static final Color AMBER_PRIMARY = new Color(0xD9, 0x7B, 0x18);
    public static final Color AMBER_HIGHLIGHT = new Color(0xF2, 0x9A, 0x2E);
    public static final Color MUTED_LABEL = new Color(0xA6, 0x7E, 0x56);
    public static final Color DIM_TEXT = new Color(0x63, 0x49, 0x30);

    public static final Color PROFIT_GREEN = new Color(0x55, 0xC4, 0x6A);
    public static final Color LOSS_RED = new Color(0xF0, 0x56, 0x3F);
    public static final Color FILL_FLASH = new Color(0x1E, 0x3A, 0x22);

    // Derived translucent surfaces for verdict chips, active markers, and charts
    public static final Color CHIP_GREEN_BG = new Color(0x1E, 0x3A, 0x22);
    public static final Color CHIP_GREEN_BORDER = new Color(0x38, 0x7A, 0x45);
    public static final Color CHIP_RED_BG = new Color(0x2D, 0x14, 0x12);
    public static final Color CHIP_RED_BORDER = new Color(0x7E, 0x33, 0x29);
    public static final Color CHIP_MUTED_BG = new Color(0x17, 0x12, 0x0D);
    public static final Color CHIP_MUTED_BORDER = new Color(0x4D, 0x36, 0x20);
    public static final Color CHIP_AMBER_BG = new Color(0x26, 0x17, 0x08);

    public static final Color CORRIDOR_FILL = new Color(0xD9, 0x7B, 0x18, 28);
    public static final Color PRESSURE_SELL_DIM = new Color(0x5A, 0x27, 0x20);
}
