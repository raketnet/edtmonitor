package com.example.edtmonitor;

import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.GraphicsEnvironment;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;
import java.util.logging.Logger;

/** Logs default font metrics at startup and warns if an expected font (see "edtmonitor.expectedFonts") is missing. */
public class FontMonitor {

    private static final Logger LOG = Logger.getLogger("edtmonitor");

    public void runStartupChecks() {
        logAvailableVsExpectedFonts();
        logUiManagerFontMetrics();
    }

    private void logAvailableVsExpectedFonts() {
        String raw = System.getProperty("edtmonitor.expectedFonts", "");
        if (raw.trim().isEmpty()) {
            return;
        }
        Set<String> available = new HashSet<>(Arrays.asList(
                GraphicsEnvironment.getLocalGraphicsEnvironment().getAvailableFontFamilyNames()));

        for (String expected : raw.split(",")) {
            String name = expected.trim();
            if (name.isEmpty()) {
                continue;
            }
            if (!available.contains(name)) {
                LOG.warning("[EDT-MONITOR] Expected font '" + name + "' is NOT present on this system - "
                        + "Java will fall back to a substitute font, which can change the layout.");
            }
        }
    }

    private void logUiManagerFontMetrics() {
        BufferedImage scratch = new BufferedImage(1, 1, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = scratch.createGraphics();
        try {
            Font labelFont = javax.swing.UIManager.getFont("Label.font");
            Font buttonFont = javax.swing.UIManager.getFont("Button.font");
            logMetricsFor(g, "Label.font", labelFont);
            logMetricsFor(g, "Button.font", buttonFont);
        } finally {
            g.dispose();
        }
    }

    private void logMetricsFor(Graphics2D g, String label, Font font) {
        if (font == null) {
            return;
        }
        FontMetrics fm = g.getFontMetrics(font);
        String sample = "Wg0O";
        LOG.info("EDT-monitor font metrics [" + label + "]: family=" + font.getFamily()
                + ", size=" + font.getSize() + ", ascent=" + fm.getAscent()
                + ", descent=" + fm.getDescent() + ", height=" + fm.getHeight()
                + ", stringWidth('" + sample + "')=" + fm.stringWidth(sample));
    }
}
