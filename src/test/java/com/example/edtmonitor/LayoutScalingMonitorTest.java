package com.example.edtmonitor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

import java.awt.GraphicsEnvironment;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import javax.swing.Box;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.SwingUtilities;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Needs a display (run under xvfb-run on CI). */
class LayoutScalingMonitorTest {

    private final ViolationAggregator aggregator = new ViolationAggregator();
    private final LayoutScalingMonitor monitor = new LayoutScalingMonitor(aggregator);
    private final List<String> reported = new CopyOnWriteArrayList<>();

    private JFrame frame;
    private JLabel label;

    @BeforeEach
    void showFrame() throws Exception {
        assumeFalse(GraphicsEnvironment.isHeadless(), "needs a display");
        aggregator.addListener((signature, detail, count) -> reported.add(signature));
        SwingUtilities.invokeAndWait(() -> {
            frame = new JFrame("LayoutScalingMonitorTest");
            frame.getContentPane().setLayout(null);
            label = new JLabel("zero");
            label.setBounds(10, 10, 0, 0);
            frame.getContentPane().add(label);
            var glue = Box.createHorizontalGlue();
            glue.setBounds(20, 20, 0, 10);
            frame.getContentPane().add(glue);
            frame.setSize(300, 200);
            frame.setVisible(true);
        });
    }

    @AfterEach
    void disposeFrame() throws Exception {
        if (frame != null) {
            SwingUtilities.invokeAndWait(frame::dispose);
        }
    }

    @Test
    void reportsZeroSizeComponentOnceAndIgnoresBoxFiller() throws Exception {
        scan();
        scan();

        assertEquals(1, zeroSizeReports("JLabel"));
        assertEquals(0, zeroSizeReports("Filler"));
    }

    @Test
    void reportsAgainAfterComponentIsFixedAndBreaksAgain() throws Exception {
        scan();
        SwingUtilities.invokeAndWait(() -> label.setBounds(10, 10, 50, 20));
        scan();
        SwingUtilities.invokeAndWait(() -> label.setBounds(10, 10, 0, 0));
        scan();

        assertEquals(2, zeroSizeReports("JLabel"));
    }

    private void scan() throws Exception {
        SwingUtilities.invokeAndWait(monitor::scanAllWindowsOnEdt);
    }

    private long zeroSizeReports(String componentClass) {
        return reported.stream()
                .filter(s -> s.startsWith("Layout: 0-size component while showing: " + componentClass + " "))
                .count();
    }
}
