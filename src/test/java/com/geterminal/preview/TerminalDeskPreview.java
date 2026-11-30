package com.geterminal.preview;

import com.geterminal.model.GeInputParser;
import com.geterminal.model.GeTax;
import com.geterminal.ui.Palette;
import com.geterminal.ui.TerminalKit;
import com.geterminal.ui.TerminalKit.Verdict;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Container;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.FontMetrics;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.image.BufferedImage;
import java.io.File;
import javax.imageio.ImageIO;
import javax.swing.BorderFactory;
import javax.swing.BoxLayout;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import javax.swing.WindowConstants;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;

/**
 * Standalone Swing/Java2D Bloomberg-style terminal preview harness.
 * Run via: `./gradlew previewDesk` or pass `--screenshot <out.png>` for headless verification.
 */
public final class TerminalDeskPreview {
    private static final int DESK_W = 1340;
    private static final int DESK_H = 820;

    private static final class SampleItem {
        final int id;
        final String name;
        final long instantBuy;
        final long instantSell;
        final long activeOffer;
        final String activeSide;
        final long vol24h;
        final long buyVol1h;
        final long sellVol1h;
        final int limit4h;
        final int limitUsed;
        final Verdict verdict;
        final long[] highs5m;
        final long[] lows5m;
        final long[] highs1h;
        final long[] lows1h;
        final long defaultQty;

        SampleItem(
                int id,
                String name,
                long instantBuy,
                long instantSell,
                long activeOffer,
                String activeSide,
                long vol24h,
                long buyVol1h,
                long sellVol1h,
                int limit4h,
                int limitUsed,
                Verdict verdict,
                long[] highs5m,
                long[] lows5m,
                long[] highs1h,
                long[] lows1h,
                long defaultQty) {
            this.id = id;
            this.name = name;
            this.instantBuy = instantBuy;
            this.instantSell = instantSell;
            this.activeOffer = activeOffer;
            this.activeSide = activeSide;
            this.vol24h = vol24h;
            this.buyVol1h = buyVol1h;
            this.sellVol1h = sellVol1h;
            this.limit4h = limit4h;
            this.limitUsed = limitUsed;
            this.verdict = verdict;
            this.highs5m = highs5m;
            this.lows5m = lows5m;
            this.highs1h = highs1h;
            this.lows1h = lows1h;
            this.defaultQty = defaultQty;
        }
    }

    private static final class SlotSnapshot {
        final int slot;
        final String side;
        final String itemName;
        final int filled;
        final int total;
        final long price;
        final String age;
        final Verdict verdict;
        final boolean fillFlash;

        SlotSnapshot(
                int slot,
                String side,
                String itemName,
                int filled,
                int total,
                long price,
                String age,
                Verdict verdict,
                boolean fillFlash) {
            this.slot = slot;
            this.side = side;
            this.itemName = itemName;
            this.filled = filled;
            this.total = total;
            this.price = price;
            this.age = age;
            this.verdict = verdict;
            this.fillFlash = fillFlash;
        }
    }

    private static final SampleItem[] SAMPLES = new SampleItem[]{
            new SampleItem(
                    21946, "Diamond dragon bolts (e)", 2_620L, 2_777L, 2_777L, "SELL",
                    218_400L, 5_900L, 3_800L, 11_000, 9_800, Verdict.COMPETITIVE,
                    new long[]{2740, 2752, 2748, 2765, 2770, 2760, 2782, 2790, 2774, 2768, 2779, 2785, 2772, 2777},
                    new long[]{2605, 2610, 2600, 2615, 2624, 2618, 2630, 2622, 2612, 2615, 2619, 2628, 2616, 2620},
                    new long[]{2710, 2735, 2760, 2790, 2755, 2740, 2768, 2788, 2805, 2792, 2770, 2784, 2795, 2777},
                    new long[]{2590, 2602, 2612, 2625, 2605, 2598, 2610, 2630, 2642, 2628, 2610, 2618, 2626, 2620},
                    9_800L),
            new SampleItem(
                    11834, "Bandos tassets", 18_420_000L, 18_950_000L, 18_440_000L, "BUY",
                    1_840L, 48L, 34L, 8, 2, Verdict.COMPETITIVE,
                    new long[]{18880000, 18910000, 18960000, 18920000, 18990000, 19010000, 18940000, 18970000, 18930000, 18950000},
                    new long[]{18350000, 18390000, 18410000, 18380000, 18440000, 18460000, 18410000, 18430000, 18400000, 18420000},
                    new long[]{18790000, 18840000, 18920000, 18980000, 19040000, 18960000, 18910000, 18990000, 18940000, 18950000},
                    new long[]{18280000, 18320000, 18380000, 18430000, 18480000, 18420000, 18390000, 18440000, 18410000, 18420000},
                    2L),
            new SampleItem(
                    20997, "Twisted bow", 1_645_000_000L, 1_668_000_000L, 1_669_500_000L, "SELL",
                    286L, 11L, 9L, 8, 1, Verdict.UNDERCUT,
                    new long[]{1662000000L, 1665000000L, 1670000000L, 1672000000L, 1669000000L, 1666000000L, 1671000000L, 1668000000L},
                    new long[]{1640000000L, 1642000000L, 1646000000L, 1648000000L, 1644000000L, 1641000000L, 1645000000L, 1645000000L},
                    new long[]{1654000000L, 1660000000L, 1668000000L, 1675000000L, 1671000000L, 1664000000L, 1669000000L, 1668000000L},
                    new long[]{1636000000L, 1639000000L, 1643000000L, 1649000000L, 1646000000L, 1640000000L, 1644000000L, 1645000000L},
                    2L),
            new SampleItem(
                    13190, "Old school bond", 14_820_000L, 15_110_000L, 14_830_000L, "BUY",
                    19_400L, 420L, 380L, 100, 12, Verdict.COMPETITIVE,
                    new long[]{15050000, 15090000, 15120000, 15080000, 15140000, 15100000, 15130000, 15110000},
                    new long[]{14780000, 14800000, 14830000, 14790000, 14840000, 14810000, 14835000, 14820000},
                    new long[]{14980000, 15040000, 15090000, 15150000, 15110000, 15080000, 15120000, 15110000},
                    new long[]{14720000, 14760000, 14800000, 14850000, 14820000, 14790000, 14810000, 14820000},
                    10L),
            new SampleItem(
                    27616, "Ancient essence", 13L, 15L, 13L, "BUY",
                    44_200_000L, 980_000L, 840_000L, 300_000, 300_000, Verdict.STALE,
                    new long[]{14, 15, 14, 15, 15, 14, 15, 15, 14, 15},
                    new long[]{12, 13, 13, 13, 12, 13, 13, 12, 13, 13},
                    new long[]{14, 14, 15, 15, 14, 15, 15, 14, 15, 15},
                    new long[]{12, 12, 13, 13, 12, 13, 13, 12, 13, 13},
                    300_000L)
    };

    private static final SlotSnapshot[] SLOTS = new SlotSnapshot[]{
            new SlotSnapshot(1, "SELL", "Dragonstone tips", 0, 5212, 323L, "3h 12m", Verdict.STALE, false),
            new SlotSnapshot(2, "SELL", "Diam. d.bolts(e)", 7366, 9800, 2777L, "48m", Verdict.COMPETITIVE, true),
            new SlotSnapshot(3, "BUY", "Black d'hide chaps", 70, 70, 3129L, "22m", Verdict.COMPETITIVE, true),
            new SlotSnapshot(4, "BUY", "Ancient essence", 180000, 300000, 13L, "1h 04m", Verdict.COMPETITIVE, false),
            new SlotSnapshot(5, "SELL", "Mahogany plank", 0, 13000, 1858L, "2h 26m", Verdict.UNDERCUT, false),
            new SlotSnapshot(6, "BUY", "Diam. asc. bolts", 12400, 29876, 320L, "19m", Verdict.COMPETITIVE, false),
            new SlotSnapshot(7, "BUY", "Yew longbow (u)", 0, 10000, 160L, "41m", Verdict.STALE, false),
            new SlotSnapshot(8, "BUY", "Diam. asc.(e)", 4500, 11000, 405L, "15m", Verdict.COMPETITIVE, false)
    };

    private SampleItem selectedItem = SAMPLES[0];
    private boolean use1hChart = false;
    private String selectedRsn = "r umbl";
    private String sidebarTab = "LOG";
    private boolean ticketSellSide = true;

    private JPanel deskRoot;
    private JComponent evidencePanel;
    private JComponent sidebarTablePanel;
    private JComponent sessionStripPanel;

    private JTextField buyBasisField;
    private JTextField offerPriceField;
    private JTextField quantityField;
    private JLabel ticketProfitLabel;
    private JLabel ticketRoiLabel;
    private JLabel ticketTaxLabel;
    private JLabel ticketBreakEvenLabel;
    private JLabel ticketTotalsLabel;
    private JButton[] switcherBtns;
    private JButton sideBuyBtn;
    private JButton sideSellBtn;
    private boolean updatingFields = false;

    public static void main(String[] args) throws Exception {
        String screenshotPath = null;
        for (int i = 0; i < args.length - 1; i++) {
            if ("--screenshot".equals(args[i])) {
                screenshotPath = args[i + 1];
            }
        }

        final String outPng = screenshotPath;
        SwingUtilities.invokeAndWait(() -> {
            TerminalDeskPreview app = new TerminalDeskPreview();
            JPanel root = app.buildRootPanel();
            if (outPng != null) {
                renderHeadlessScreenshot(root, outPng);
            } else {
                JFrame frame = new JFrame("GE Terminal — Bloomberg Desk Preview");
                frame.setDefaultCloseOperation(WindowConstants.EXIT_ON_CLOSE);
                frame.setContentPane(root);
                frame.pack();
                frame.setLocationRelativeTo(null);
                frame.setVisible(true);
            }
        });
    }

    private static void renderHeadlessScreenshot(JPanel root, String outPath) {
        try {
            root.setSize(DESK_W, DESK_H);
            layoutRecursively(root);
            BufferedImage img = new BufferedImage(DESK_W, DESK_H, BufferedImage.TYPE_INT_ARGB);
            Graphics2D g = img.createGraphics();
            TerminalKit.enableCrispText(g);
            root.paint(g);
            g.dispose();

            File file = new File(outPath);
            File parent = file.getParentFile();
            if (parent != null && !parent.exists()) {
                parent.mkdirs();
            }
            ImageIO.write(img, "PNG", file);
            System.out.println("Wrote preview screenshot: " + file.getAbsolutePath());
        } catch (Exception ex) {
            throw new RuntimeException("Failed to render preview screenshot", ex);
        }
    }

    private static void layoutRecursively(Container container) {
        container.doLayout();
        for (Component child : container.getComponents()) {
            if (child instanceof Container) {
                layoutRecursively((Container) child);
            }
        }
    }

    private JPanel buildRootPanel() {
        deskRoot = new JPanel(new BorderLayout(8, 8));
        deskRoot.setPreferredSize(new Dimension(DESK_W, DESK_H));
        deskRoot.setBackground(Palette.CANVAS_BG);
        deskRoot.setBorder(BorderFactory.createEmptyBorder(8, 8, 8, 8));

        // 1. Top Session & 8-Slot Strip
        sessionStripPanel = new JComponent() {
            @Override
            protected void paintComponent(Graphics g) {
                paintSessionStrip((Graphics2D) g, getWidth(), getHeight());
            }
        };
        sessionStripPanel.setPreferredSize(new Dimension(DESK_W - 16, 138));
        deskRoot.add(sessionStripPanel, BorderLayout.NORTH);

        // 2. Center Area: Item Switcher + GE Evidence Card + Live Order Ticket
        JPanel centerCol = new JPanel(new BorderLayout(8, 8));
        centerCol.setOpaque(false);

        JPanel switcherBar = buildItemSwitcherBar();
        centerCol.add(switcherBar, BorderLayout.NORTH);

        evidencePanel = new JComponent() {
            @Override
            protected void paintComponent(Graphics g) {
                paintEvidenceCard((Graphics2D) g, getWidth(), getHeight());
            }
        };
        evidencePanel.setPreferredSize(new Dimension(840, 390));
        evidencePanel.addMouseListener(new MouseAdapter() {
            @Override
            public void mouseClicked(MouseEvent e) {
                // Top-right 5m/1h toggle zone
                if (e.getY() <= 26 && e.getX() >= evidencePanel.getWidth() - 180) {
                    use1hChart = !use1hChart;
                    evidencePanel.repaint();
                }
            }
        });
        centerCol.add(evidencePanel, BorderLayout.CENTER);

        JPanel ticketPanel = buildInteractiveOrderTicket();
        centerCol.add(ticketPanel, BorderLayout.SOUTH);

        deskRoot.add(centerCol, BorderLayout.CENTER);

        // 3. Right Sidebar Rail (Log / Flips / Watchlist / Radar)
        JPanel sidebarCol = buildSidebarPanel();
        sidebarCol.setPreferredSize(new Dimension(455, 650));
        deskRoot.add(sidebarCol, BorderLayout.EAST);

        selectItem(SAMPLES[0]);
        return deskRoot;
    }

    private JPanel buildItemSwitcherBar() {
        JPanel bar = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 4));
        bar.setBackground(Palette.PANEL_SURFACE);
        bar.setBorder(BorderFactory.createLineBorder(Palette.HAIRLINE_BORDER, 1));

        JLabel prefix = new JLabel("PREVIEW INSTRUMENT:");
        prefix.setFont(TerminalKit.FONT_MICRO);
        prefix.setForeground(Palette.MUTED_LABEL);
        bar.add(prefix);

        switcherBtns = new JButton[SAMPLES.length];
        for (int i = 0; i < SAMPLES.length; i++) {
            final SampleItem item = SAMPLES[i];
            JButton btn = styleTerminalButton(item.name, i == 0);
            btn.addActionListener(e -> selectItem(item));
            switcherBtns[i] = btn;
            bar.add(btn);
        }
        return bar;
    }

    private void selectItem(SampleItem item) {
        this.selectedItem = item;
        if (switcherBtns != null) {
            for (int i = 0; i < SAMPLES.length; i++) {
                boolean active = SAMPLES[i].id == item.id;
                switcherBtns[i].setBackground(active ? Palette.CHIP_AMBER_BG : Palette.CANVAS_BG);
                switcherBtns[i].setForeground(active ? Palette.AMBER_HIGHLIGHT : Palette.MUTED_LABEL);
            }
        }
        updatingFields = true;
        buyBasisField.setText(String.valueOf(item.instantBuy));
        offerPriceField.setText(String.valueOf(item.instantSell));
        quantityField.setText(String.valueOf(item.defaultQty));
        updatingFields = false;
        recalculateTicket();
        if (evidencePanel != null) {
            evidencePanel.repaint();
        }
    }

    private void paintSessionStrip(Graphics2D g, int w, int h) {
        TerminalKit.drawPanelFrame(
                g, 0, 0, w, h,
                "SESSION & 8-SLOT MONITOR  //  RSN: " + selectedRsn.toUpperCase(),
                "SYNC: LOCAL FIRST");

        int kpiY = 30;
        int colW = (w - 24) / 6;
        drawKpiBox(g, 8, kpiY, colW - 6, "SESSION P&L", "+4,820,400 gp", Palette.PROFIT_GREEN);
        drawKpiBox(g, 8 + colW, kpiY, colW - 6, "DAILY P&L", "+7,412,900 gp", Palette.PROFIT_GREEN);
        drawKpiBox(g, 8 + colW * 2, kpiY, colW - 6, "WEEKLY P&L", "+29,640,110 gp", Palette.AMBER_HIGHLIGHT);
        drawKpiBox(g, 8 + colW * 3, kpiY, colW - 6, "WIN RATE (EX-MC)", "78.4% (29/37)", Palette.AMBER_PRIMARY);
        drawKpiBox(g, 8 + colW * 4, kpiY, colW - 6, "ACTIVE GP/HR", "+3.18M / hr", Palette.PROFIT_GREEN);
        drawKpiBox(g, 8 + colW * 5, kpiY, colW - 6, "IN GE OFFERS", "72.70M (8/8)", Palette.MUTED_LABEL);

        // 8 GE Slots row
        int slotY = 74;
        int slotH = h - slotY - 6;
        int gap = 6;
        int slotW = (w - 16 - gap * 7) / 8;

        for (int i = 0; i < SLOTS.length; i++) {
            SlotSnapshot s = SLOTS[i];
            int sx = 8 + i * (slotW + gap);
            g.setColor(s.fillFlash ? Palette.FILL_FLASH : Palette.CANVAS_BG);
            g.fillRect(sx, slotY, slotW, slotH);
            g.setColor(s.fillFlash ? Palette.PROFIT_GREEN : Palette.HAIRLINE_BORDER);
            g.drawRect(sx, slotY, slotW - 1, slotH - 1);

            g.setFont(TerminalKit.FONT_MICRO);
            g.setColor("SELL".equals(s.side) ? Palette.PROFIT_GREEN : Palette.AMBER_PRIMARY);
            g.drawString("S" + s.slot + " " + s.side, sx + 5, slotY + 12);

            FontMetrics fm = g.getFontMetrics();
            int ageW = fm.stringWidth(s.age);
            g.setColor(Palette.DIM_TEXT);
            g.drawString(s.age, sx + slotW - ageW - 5, slotY + 12);

            g.setFont(TerminalKit.FONT_BODY);
            g.setColor(Palette.AMBER_HIGHLIGHT);
            String shortName = s.itemName.length() > 14 ? s.itemName.substring(0, 13) + "." : s.itemName;
            g.drawString(shortName, sx + 5, slotY + 26);

            double ratio = s.total > 0 ? (double) s.filled / (double) s.total : 0.0;
            Color barCol = "SELL".equals(s.side) ? Palette.PROFIT_GREEN : Palette.AMBER_PRIMARY;
            TerminalKit.drawProgressBar(g, sx + 5, slotY + 32, slotW - 10, 6, ratio, barCol, s.fillFlash);

            g.setFont(TerminalKit.FONT_MICRO);
            g.setColor(Palette.MUTED_LABEL);
            String stat = s.filled + "/" + s.total + " @ " + TerminalKit.formatGp(s.price);
            if (stat.length() > 21) {
                stat = TerminalKit.formatGp(s.price) + " (" + Math.round(ratio * 100) + "%)";
            }
            g.drawString(stat, sx + 5, slotY + 51);
        }
    }

    private void drawKpiBox(Graphics2D g, int x, int y, int w, String label, String val, Color color) {
        g.setColor(Palette.CANVAS_BG);
        g.fillRect(x, y, w, 38);
        g.setColor(Palette.HAIRLINE_BORDER);
        g.drawRect(x, y, w - 1, 37);

        g.setFont(TerminalKit.FONT_MICRO);
        g.setColor(Palette.MUTED_LABEL);
        g.drawString(label, x + 7, y + 13);

        g.setFont(TerminalKit.FONT_VALUE);
        g.setColor(color);
        g.drawString(val, x + 7, y + 30);
    }

    private void paintEvidenceCard(Graphics2D g, int w, int h) {
        SampleItem it = selectedItem;
        String tf = use1hChart ? "1H CORRIDOR [CLICK]" : "5M CORRIDOR [CLICK]";
        TerminalKit.drawPanelFrame(
                g, 0, 0, w, h,
                "GE EVIDENCE  //  " + it.name.toUpperCase() + "  [#" + it.id + "]",
                tf);

        int chartX = 10;
        int chartY = TerminalKit.TITLE_HEIGHT + 10;
        int rightW = 290;
        int chartW = Math.max(260, w - rightW - 26);
        int chartH = h - chartY - 12;

        long[] highs = use1hChart ? it.highs1h : it.highs5m;
        long[] lows = use1hChart ? it.lows1h : it.lows5m;
        TerminalKit.drawPriceCorridorChart(
                g, chartX, chartY, chartW, chartH,
                highs, lows, it.activeOffer, it.activeSide);

        // Right evidence column
        int rx = chartX + chartW + 12;
        int ry = chartY;
        g.setColor(Palette.CANVAS_BG);
        g.fillRect(rx, ry, rightW, chartH);
        g.setColor(Palette.HAIRLINE_BORDER);
        g.drawRect(rx, ry, rightW - 1, chartH - 1);

        int px = rx + 10;
        int pw = rightW - 20;
        int cy = ry + 10;

        int chipW = TerminalKit.drawVerdictChip(g, px, cy, it.verdict);
        g.setFont(TerminalKit.FONT_MICRO);
        g.setColor(Palette.MUTED_LABEL);
        String limitStatus = GeTax.isExempt(it.id, it.instantSell) ? "TAX EXEMPT" : "2% GE TAX";
        g.drawString(limitStatus + "  ·  VOL 24H " + TerminalKit.formatGp(it.vol24h), px + chipW + 8, cy + 11);
        cy += 24;

        TerminalKit.drawTabularRow(g, px, cy, pw, "INSTANT SELL (HIGH)", TerminalKit.formatExactGp(it.instantSell), Palette.AMBER_HIGHLIGHT);
        cy += 20;
        TerminalKit.drawTabularRow(g, px, cy, pw, "INSTANT BUY (LOW)", TerminalKit.formatExactGp(it.instantBuy), Palette.PROFIT_GREEN);
        cy += 20;
        long margin = GeTax.netFlipProfit(it.id, it.instantBuy, it.instantSell, 1L);
        double roi = GeTax.roiPercent(it.id, it.instantBuy, it.instantSell);
        TerminalKit.drawTabularRow(
                g, px, cy, pw, "POST-TAX SPREAD",
                TerminalKit.formatSignedGp(margin) + " (" + TerminalKit.formatPercent(roi) + ")",
                margin >= 0 ? Palette.PROFIT_GREEN : Palette.LOSS_RED);
        cy += 22;

        TerminalKit.drawDivider(g, px, cy, pw);
        cy += 10;

        g.setFont(TerminalKit.FONT_MICRO);
        g.setColor(Palette.MUTED_LABEL);
        g.drawString("1H BUY / SELL PRESSURE (" + it.buyVol1h + " vs " + it.sellVol1h + ")", px, cy + 9);
        cy += 14;
        TerminalKit.drawPressureBar(g, px, cy, pw, 8, it.buyVol1h, it.sellVol1h);
        cy += 18;

        g.setFont(TerminalKit.FONT_MICRO);
        g.setColor(Palette.MUTED_LABEL);
        g.drawString("4H BUY LIMIT (" + it.limitUsed + " / " + it.limit4h + ")", px, cy + 9);
        cy += 14;
        double limitRatio = it.limit4h > 0 ? (double) it.limitUsed / (double) it.limit4h : 0.0;
        TerminalKit.drawProgressBar(g, px, cy, pw, 8, limitRatio, Palette.AMBER_PRIMARY, false);
        cy += 20;

        TerminalKit.drawDivider(g, px, cy, pw);
        cy += 14;

        g.setFont(TerminalKit.FONT_HEADER);
        g.setColor(Palette.AMBER_PRIMARY);
        g.drawString("RECENT COMPLETED FLIPS (" + selectedRsn + ")", px, cy);
        cy += 14;

        String[][] pastFlips = new String[][]{
                {"4h ago", "x" + Math.max(1L, it.defaultQty / 2), TerminalKit.formatSignedGp(margin * Math.max(1L, it.defaultQty / 2))},
                {"1d ago", "x" + it.defaultQty, TerminalKit.formatSignedGp(margin * it.defaultQty)},
                {"3d ago", "x" + Math.max(1L, it.defaultQty / 3), TerminalKit.formatSignedGp(margin * Math.max(1L, it.defaultQty / 3))}
        };
        g.setFont(TerminalKit.FONT_MICRO);
        for (int r = 0; r < pastFlips.length && cy + 12 < ry + chartH; r++) {
            g.setColor(Palette.DIM_TEXT);
            g.drawString(pastFlips[r][0] + "  " + pastFlips[r][1], px, cy + 10);
            g.setColor(margin >= 0 ? Palette.PROFIT_GREEN : Palette.LOSS_RED);
            FontMetrics fm = g.getFontMetrics();
            int pwText = fm.stringWidth(pastFlips[r][2]);
            g.drawString(pastFlips[r][2], px + pw - pwText, cy + 10);
            cy += 16;
        }
    }

    private JPanel buildInteractiveOrderTicket() {
        JPanel outer = new JPanel(new BorderLayout(0, 6));
        outer.setBackground(Palette.PANEL_SURFACE);
        outer.setBorder(BorderFactory.createLineBorder(Palette.HAIRLINE_BORDER, 1));
        outer.setPreferredSize(new Dimension(840, 200));

        // Title Strip
        JPanel titleStrip = new JPanel(new BorderLayout());
        titleStrip.setBackground(Palette.TITLE_STRIP);
        titleStrip.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createMatteBorder(0, 0, 1, 0, Palette.HAIRLINE_BORDER),
                BorderFactory.createEmptyBorder(4, 10, 4, 10)));
        JLabel title = new JLabel("LIVE ORDER TICKET // TAX CALCULATOR");
        title.setFont(TerminalKit.FONT_TITLE);
        title.setForeground(Palette.AMBER_PRIMARY);
        title.setBorder(BorderFactory.createEmptyBorder(0, 0, 0, 16));
        JLabel badge = new JLabel("64-BIT LONG · >2.147B SAFE");
        badge.setFont(TerminalKit.FONT_MICRO);
        badge.setForeground(Palette.AMBER_HIGHLIGHT);
        badge.setBorder(BorderFactory.createEmptyBorder(0, 8, 0, 4));
        titleStrip.add(title, BorderLayout.WEST);
        titleStrip.add(badge, BorderLayout.EAST);
        outer.add(titleStrip, BorderLayout.NORTH);

        JPanel body = new JPanel(new GridBagLayout());
        body.setOpaque(false);
        body.setBorder(BorderFactory.createEmptyBorder(6, 10, 8, 10));

        GridBagConstraints gc = new GridBagConstraints();
        gc.insets = new Insets(3, 6, 3, 6);
        gc.fill = GridBagConstraints.HORIZONTAL;
        gc.weightx = 1.0;

        // Side Toggle
        sideBuyBtn = styleTerminalButton("BUY SETUP", false);
        sideSellBtn = styleTerminalButton("SELL TARGET", true);
        sideBuyBtn.addActionListener(e -> {
            ticketSellSide = false;
            updateSideButtons();
            recalculateTicket();
        });
        sideSellBtn.addActionListener(e -> {
            ticketSellSide = true;
            updateSideButtons();
            recalculateTicket();
        });

        JPanel toggleRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 0));
        toggleRow.setOpaque(false);
        toggleRow.add(sideBuyBtn);
        toggleRow.add(sideSellBtn);

        buyBasisField = styleInputField("2620");
        offerPriceField = styleInputField("2777");
        quantityField = styleInputField("9800");

        DocumentListener dl = new DocumentListener() {
            @Override
            public void insertUpdate(DocumentEvent e) { recalculateTicket(); }
            @Override
            public void removeUpdate(DocumentEvent e) { recalculateTicket(); }
            @Override
            public void changedUpdate(DocumentEvent e) { recalculateTicket(); }
        };
        buyBasisField.getDocument().addDocumentListener(dl);
        offerPriceField.getDocument().addDocumentListener(dl);
        quantityField.getDocument().addDocumentListener(dl);

        gc.gridx = 0; gc.gridy = 0;
        body.add(labeledBox("SIDE", toggleRow), gc);
        gc.gridx = 1;
        body.add(labeledBox("BUY COST BASIS (GP)", buyBasisField), gc);
        gc.gridx = 2;
        body.add(labeledBox("SELL / OFFER PRICE (GP)", offerPriceField), gc);
        gc.gridx = 3;
        body.add(labeledBox("QUANTITY", quantityField), gc);

        ticketProfitLabel = makeOutputLabel(Palette.PROFIT_GREEN);
        ticketRoiLabel = makeOutputLabel(Palette.PROFIT_GREEN);
        ticketTaxLabel = makeOutputLabel(Palette.AMBER_PRIMARY);
        ticketBreakEvenLabel = makeOutputLabel(Palette.AMBER_HIGHLIGHT);
        ticketTotalsLabel = new JLabel(" ");
        ticketTotalsLabel.setFont(TerminalKit.FONT_BODY);
        ticketTotalsLabel.setForeground(Palette.MUTED_LABEL);

        gc.gridy = 1;
        gc.gridx = 0;
        body.add(outputCard("NET PROFIT", ticketProfitLabel), gc);
        gc.gridx = 1;
        body.add(outputCard("NET ROI %", ticketRoiLabel), gc);
        gc.gridx = 2;
        body.add(outputCard("GE SELL TAX", ticketTaxLabel), gc);
        gc.gridx = 3;
        body.add(outputCard("EXACT BREAK-EVEN", ticketBreakEvenLabel), gc);

        gc.gridy = 2;
        gc.gridx = 0;
        gc.gridwidth = 4;
        body.add(ticketTotalsLabel, gc);

        outer.add(body, BorderLayout.CENTER);
        updateSideButtons();
        return outer;
    }

    private void updateSideButtons() {
        sideBuyBtn.setBackground(!ticketSellSide ? Palette.CHIP_AMBER_BG : Palette.CANVAS_BG);
        sideBuyBtn.setForeground(!ticketSellSide ? Palette.AMBER_HIGHLIGHT : Palette.MUTED_LABEL);
        sideSellBtn.setBackground(ticketSellSide ? Palette.CHIP_GREEN_BG : Palette.CANVAS_BG);
        sideSellBtn.setForeground(ticketSellSide ? Palette.PROFIT_GREEN : Palette.MUTED_LABEL);
    }

    private void recalculateTicket() {
        if (updatingFields) {
            return;
        }
        long buyPrice = parseLongSafe(buyBasisField.getText());
        long sellPrice = parseLongSafe(offerPriceField.getText());
        long qty = parseLongSafe(quantityField.getText());

        if (buyPrice <= 0L || sellPrice <= 0L || qty <= 0L) {
            ticketProfitLabel.setText("--");
            ticketRoiLabel.setText("--");
            ticketTaxLabel.setText("--");
            ticketBreakEvenLabel.setText("--");
            ticketTotalsLabel.setText("Enter valid positive integer GP and quantity values.");
            return;
        }

        int itemId = selectedItem.id;
        try {
            long unitTax = GeTax.taxPerItem(itemId, sellPrice);
            long totalTax = GeTax.totalTax(itemId, sellPrice, qty);
            long netProfit = GeTax.netFlipProfit(itemId, buyPrice, sellPrice, qty);
            double roi = GeTax.roiPercent(itemId, buyPrice, sellPrice);
            long breakEven = GeTax.breakEvenSellPrice(itemId, buyPrice);
            long grossBuy = Math.multiplyExact(buyPrice, qty);
            long netProceeds = Math.multiplyExact(GeTax.netSaleUnitPrice(itemId, sellPrice), qty);

            ticketProfitLabel.setForeground(netProfit >= 0L ? Palette.PROFIT_GREEN : Palette.LOSS_RED);
            ticketProfitLabel.setText(TerminalKit.formatSignedGp(netProfit));

            ticketRoiLabel.setForeground(roi >= 0.0 ? Palette.PROFIT_GREEN : Palette.LOSS_RED);
            ticketRoiLabel.setText(TerminalKit.formatPercent(roi));

            String taxTag = GeTax.isExempt(itemId, sellPrice)
                    ? " (EXEMPT)"
                    : (unitTax >= GeTax.TAX_CAP_PER_ITEM ? " (5M CAP)" : " (2%)");
            ticketTaxLabel.setText("-" + TerminalKit.formatGp(totalTax) + taxTag);

            ticketBreakEvenLabel.setText(TerminalKit.formatExactGp(breakEven));
            ticketTotalsLabel.setText(
                    "SIDE: " + (ticketSellSide ? "SELL TARGET" : "BUY SETUP")
                            + "  |  CAPITAL IN: " + TerminalKit.formatGp(grossBuy)
                            + "  |  NET OUT: " + TerminalKit.formatGp(netProceeds)
                            + "  |  PER UNIT TAX: " + TerminalKit.formatExactGp(unitTax));
        } catch (ArithmeticException overflow) {
            ticketProfitLabel.setText("OVERFLOW");
            ticketTotalsLabel.setText("Value exceeds 64-bit signed long range.");
        }
    }

    private JPanel buildSidebarPanel() {
        JPanel panel = new JPanel(new BorderLayout(0, 6));
        panel.setBackground(Palette.PANEL_SURFACE);
        panel.setBorder(BorderFactory.createLineBorder(Palette.HAIRLINE_BORDER, 1));

        // Top controls: RSN switcher + tab bar
        JPanel top = new JPanel();
        top.setLayout(new BoxLayout(top, BoxLayout.Y_AXIS));
        top.setBackground(Palette.TITLE_STRIP);
        top.setBorder(BorderFactory.createMatteBorder(0, 0, 1, 0, Palette.HAIRLINE_BORDER));

        JPanel rsnRow = new JPanel(new BorderLayout(6, 0));
        rsnRow.setOpaque(false);
        rsnRow.setBorder(BorderFactory.createEmptyBorder(6, 8, 4, 8));
        JLabel rsnLbl = new JLabel("SIDEBAR // LEDGER");
        rsnLbl.setFont(TerminalKit.FONT_TITLE);
        rsnLbl.setForeground(Palette.AMBER_PRIMARY);
        rsnLbl.setBorder(BorderFactory.createEmptyBorder(0, 0, 0, 16));
        JComboBox<String> rsnBox = new JComboBox<>(new String[]{"r umbl", "lil rumb"});
        rsnBox.setFont(TerminalKit.FONT_BODY);
        rsnBox.setBackground(Palette.CANVAS_BG);
        rsnBox.setForeground(Palette.AMBER_HIGHLIGHT);
        rsnBox.addActionListener(e -> {
            selectedRsn = String.valueOf(rsnBox.getSelectedItem());
            sessionStripPanel.repaint();
            evidencePanel.repaint();
            sidebarTablePanel.repaint();
        });
        rsnRow.add(rsnLbl, BorderLayout.WEST);
        rsnRow.add(rsnBox, BorderLayout.EAST);
        top.add(rsnRow);

        JPanel tabRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 4));
        tabRow.setOpaque(false);
        tabRow.setBorder(BorderFactory.createEmptyBorder(0, 4, 4, 4));
        final String[] tabs = new String[]{"LOG", "FLIPS", "WATCH", "RADAR"};
        final JButton[] tabBtns = new JButton[tabs.length];
        for (int i = 0; i < tabs.length; i++) {
            final String t = tabs[i];
            JButton btn = styleTerminalButton(t, t.equals(sidebarTab));
            tabBtns[i] = btn;
            btn.addActionListener(e -> {
                sidebarTab = t;
                for (int j = 0; j < tabs.length; j++) {
                    boolean active = tabs[j].equals(sidebarTab);
                    tabBtns[j].setBackground(active ? Palette.CHIP_AMBER_BG : Palette.CANVAS_BG);
                    tabBtns[j].setForeground(active ? Palette.AMBER_HIGHLIGHT : Palette.MUTED_LABEL);
                }
                sidebarTablePanel.repaint();
            });
            tabRow.add(btn);
        }
        top.add(tabRow);
        panel.add(top, BorderLayout.NORTH);

        sidebarTablePanel = new JComponent() {
            @Override
            protected void paintComponent(Graphics g) {
                paintSidebarTable((Graphics2D) g, getWidth(), getHeight());
            }
        };
        panel.add(sidebarTablePanel, BorderLayout.CENTER);
        return panel;
    }

    private void paintSidebarTable(Graphics2D g, int w, int h) {
        TerminalKit.enableCrispText(g);
        g.setColor(Palette.PANEL_SURFACE);
        g.fillRect(0, 0, w, h);

        int y = 10;
        g.setFont(TerminalKit.FONT_MICRO);
        g.setColor(Palette.MUTED_LABEL);

        String[][] rows;
        if ("LOG".equals(sidebarTab)) {
            g.drawString("FIFO FLIP LEDGER  (" + selectedRsn + ") · MC = EXCLUDED FROM WIN%", 10, y + 8);
            rows = new String[][]{
                    {"Magic longbow", "x9,216  1105->1171", "+401.7k", "FLIP"},
                    {"Blood rune", "x25,000  320->329", "+75.0k", "FLIP"},
                    {"Diamond d.bolts", "x1  2620->2777", "+102", "MC"},
                    {"Rune cannonball", "x856  686->735", "+30.0k", "FLIP"},
                    {"Steel dart tip", "x3,410  78->84", "+17.1k", "FLIP"},
                    {"Bandos tassets", "x1  18.4M->18.9M", "+150.0k", "FLIP"},
                    {"Ancient essence", "x300,000  13->14", "+300.0k", "FLIP"},
                    {"Old school bond", "x2  14.8M->15.1M", "+580.0k", "EXEMPT"}
            };
        } else if ("FLIPS".equals(sidebarTab)) {
            g.drawString("ITEM TOTALS  (" + selectedRsn + ") · REALIZED AFTER-TAX", 10, y + 8);
            rows = new String[][]{
                    {"Diamond d.bolts(e)", "4 flips · 14,200 qty", "+1.42M", "COMP"},
                    {"Old school bond", "6 flips · 12 qty", "+1.74M", "EXEMPT"},
                    {"Magic longbow", "9 flips · 68,400 qty", "+1.18M", "COMP"},
                    {"Ancient essence", "5 flips · 1.5M qty", "+1.50M", "COMP"},
                    {"Mahogany plank", "3 flips · 39,000 qty", "-142.0k", "LOSS"}
            };
        } else if ("WATCH".equals(sidebarTab)) {
            g.drawString("WATCHLIST · LIVE WIKI CORRIDORS", 10, y + 8);
            rows = new String[][]{
                    {"Twisted bow", "1.645B / 1.668B", "+18.00M", "CAP 5M"},
                    {"Bandos tassets", "18.42M / 18.95M", "+151.0k", "0.82%"},
                    {"Old school bond", "14.82M / 15.11M", "+290.0k", "EXEMPT"},
                    {"Diamond d.bolts(e)", "2,620 / 2,777", "+102/u", "3.89%"}
            };
        } else {
            g.drawString("FLIP RADAR · MIN VOL 500 · MIN MARGIN 10k · CAP 25M", 10, y + 8);
            rows = new String[][]{
                    {"Dragon dart tip", "1,210 / 1,289 · 4h: 11k", "+583.0k", "SCORE 94"},
                    {"Runite ore", "10,810 / 11,180 · 4h: 4.5k", "+657.0k", "SCORE 91"},
                    {"Black d'hide body", "7,410 / 7,920 · 4h: 70", "+24.6k", "SCORE 86"},
                    {"Superior d.bones", "9,920 / 10,250 · 4h: 7.5k", "+937.5k", "SCORE 84"}
            };
        }

        y += 18;
        for (int i = 0; i < rows.length && y + 48 < h; i++) {
            Color bg = (i % 2 == 0) ? Palette.CANVAS_BG : Palette.ROW_ALT;
            g.setColor(bg);
            g.fillRect(8, y, w - 16, 44);
            g.setColor(Palette.GRIDLINE);
            g.drawRect(8, y, w - 17, 43);

            g.setFont(TerminalKit.FONT_HEADER);
            g.setColor(Palette.AMBER_HIGHLIGHT);
            g.drawString(rows[i][0], 16, y + 17);

            g.setFont(TerminalKit.FONT_BODY);
            g.setColor(Palette.MUTED_LABEL);
            g.drawString(rows[i][1], 16, y + 34);

            boolean neg = rows[i][2].startsWith("-");
            g.setFont(TerminalKit.FONT_VALUE);
            g.setColor(neg ? Palette.LOSS_RED : Palette.PROFIT_GREEN);
            FontMetrics vfm = g.getFontMetrics();
            int vw = vfm.stringWidth(rows[i][2]);
            g.drawString(rows[i][2], w - vw - 16, y + 18);

            g.setFont(TerminalKit.FONT_MICRO);
            String tag = rows[i][3];
            boolean isMc = "MC".equals(tag) || "LOSS".equals(tag);
            g.setColor(isMc ? Palette.LOSS_RED : Palette.AMBER_PRIMARY);
            FontMetrics tfm = g.getFontMetrics();
            int tw = tfm.stringWidth(tag);
            g.drawString(tag, w - tw - 16, y + 34);

            y += 48;
        }
    }

    private JPanel labeledBox(String label, JComponent field) {
        JPanel box = new JPanel(new BorderLayout(0, 3));
        box.setOpaque(false);
        JLabel lbl = new JLabel(label);
        lbl.setFont(TerminalKit.FONT_MICRO);
        lbl.setForeground(Palette.MUTED_LABEL);
        box.add(lbl, BorderLayout.NORTH);
        box.add(field, BorderLayout.CENTER);
        return box;
    }

    private JPanel outputCard(String label, JLabel valueLabel) {
        JPanel card = new JPanel(new BorderLayout(0, 2));
        card.setBackground(Palette.CANVAS_BG);
        card.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(Palette.HAIRLINE_BORDER, 1),
                BorderFactory.createEmptyBorder(4, 8, 4, 8)));
        JLabel lbl = new JLabel(label);
        lbl.setFont(TerminalKit.FONT_MICRO);
        lbl.setForeground(Palette.MUTED_LABEL);
        card.add(lbl, BorderLayout.NORTH);
        card.add(valueLabel, BorderLayout.CENTER);
        return card;
    }

    private JLabel makeOutputLabel(Color fg) {
        JLabel lbl = new JLabel("--");
        lbl.setFont(TerminalKit.FONT_VALUE);
        lbl.setForeground(fg);
        return lbl;
    }

    private JTextField styleInputField(String initial) {
        JTextField field = new JTextField(initial);
        field.setFont(TerminalKit.FONT_VALUE);
        field.setBackground(Palette.CANVAS_BG);
        field.setForeground(Palette.AMBER_HIGHLIGHT);
        field.setCaretColor(Palette.AMBER_HIGHLIGHT);
        field.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(Palette.HAIRLINE_BORDER, 1),
                BorderFactory.createEmptyBorder(4, 6, 4, 6)));
        return field;
    }

    private JButton styleTerminalButton(String text, boolean active) {
        JButton btn = new JButton(text);
        btn.setFont(TerminalKit.FONT_MICRO);
        btn.setFocusPainted(false);
        btn.setBackground(active ? Palette.CHIP_AMBER_BG : Palette.CANVAS_BG);
        btn.setForeground(active ? Palette.AMBER_HIGHLIGHT : Palette.MUTED_LABEL);
        btn.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(Palette.HAIRLINE_BORDER, 1),
                BorderFactory.createEmptyBorder(4, 8, 4, 8)));
        return btn;
    }

    private static long parseLongSafe(String raw) {
        return GeInputParser.parseGpInput(raw);
    }
}
