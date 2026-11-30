package com.geterminal.preview;

import com.geterminal.model.GeTax;
import com.geterminal.ui.Palette;
import com.geterminal.ui.TerminalKit;
import com.geterminal.ui.TerminalKit.Verdict;
import java.awt.BorderLayout;
import java.awt.Dimension;
import java.awt.Graphics;
import java.awt.Graphics2D;
import javax.swing.BorderFactory;
import javax.swing.JComponent;
import javax.swing.JFrame;
import javax.swing.JPanel;
import javax.swing.SwingUtilities;
import javax.swing.WindowConstants;

/**
 * Focused standalone preview of the in-game GE Evidence Card + Live Order Ticket pair.
 */
public final class GeItemCardPreview {
    public static void main(String[] args) throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            JFrame frame = new JFrame("GE Terminal — Evidence Card & Order Ticket Preview");
            frame.setDefaultCloseOperation(WindowConstants.EXIT_ON_CLOSE);
            JPanel root = new JPanel(new BorderLayout(0, 6));
            root.setBackground(Palette.CANVAS_BG);
            root.setBorder(BorderFactory.createEmptyBorder(8, 8, 8, 8));

            JComponent card = new JComponent() {
                @Override
                protected void paintComponent(Graphics g) {
                    Graphics2D g2 = (Graphics2D) g;
                    int w = getWidth();
                    TerminalKit.drawPanelFrame(g2, 0, 0, w, 342, "EVIDENCE // BANDOS TASSETS", "#11834");
                    long[] highs = {18850000, 18910000, 18950000, 18900000, 18980000, 18940000, 18960000};
                    long[] lows = {18360000, 18400000, 18420000, 18390000, 18440000, 18410000, 18420000};
                    TerminalKit.drawPriceCorridorChart(
                            g2, 8, 32, w - 16, 120, highs, lows, 18_440_000L, "BUY");
                    int chipW = TerminalKit.drawVerdictChip(g2, 10, 160, Verdict.COMPETITIVE);
                    g2.setFont(TerminalKit.FONT_MICRO);
                    g2.setColor(Palette.MUTED_LABEL);
                    g2.drawString("1H VOL 82", 18 + chipW, 171);
                    TerminalKit.drawTabularRow(g2, 10, 184, w - 20, "INSTANT SELL", "18,960,000 gp", Palette.AMBER_HIGHLIGHT);
                    TerminalKit.drawTabularRow(g2, 10, 202, w - 20, "INSTANT BUY", "18,420,000 gp", Palette.PROFIT_GREEN);
                    long spread = GeTax.netFlipProfit(11834, 18_420_000L, 18_960_000L, 1L);
                    TerminalKit.drawTabularRow(g2, 10, 220, w - 20, "NET SPREAD", TerminalKit.formatSignedGp(spread), Palette.PROFIT_GREEN);
                    TerminalKit.drawPressureBar(g2, 10, 246, w - 20, 6, 48L, 34L);
                    TerminalKit.drawProgressBar(g2, 10, 266, w - 20, 6, 0.25, Palette.AMBER_PRIMARY, false);

                    TerminalKit.drawPanelFrame(g2, 0, 348, w, 148, "ORDER TICKET // BUY", "64-BIT TAX");
                    TerminalKit.drawTabularRow(g2, 10, 382, w - 20, "BID 2 x 18.44M", "36.88M", Palette.AMBER_HIGHLIGHT);
                    TerminalKit.drawTabularRow(g2, 10, 401, w - 20, "WIKI TARGET SELL", "18,960,000 gp", Palette.MUTED_LABEL);
                    TerminalKit.drawTabularRow(g2, 10, 420, w - 20, "GE SELL TAX (2%)", "-758.4k", Palette.AMBER_PRIMARY);
                    long profit = GeTax.netFlipProfit(11834, 18_440_000L, 18_960_000L, 2L);
                    TerminalKit.drawTabularRow(g2, 10, 439, w - 20, "EST. NET PROFIT", TerminalKit.formatSignedGp(profit), Palette.PROFIT_GREEN);
                    TerminalKit.drawTabularRow(g2, 10, 458, w - 20, "BREAK-EVEN SELL",
                            TerminalKit.formatExactGp(GeTax.breakEvenSellPrice(11834, 18_440_000L)), Palette.AMBER_HIGHLIGHT);
                }
            };
            card.setPreferredSize(new Dimension(292, 498));
            root.add(card, BorderLayout.CENTER);
            frame.setContentPane(root);
            frame.pack();
            frame.setLocationRelativeTo(null);
            frame.setVisible(true);
        });
    }
}
