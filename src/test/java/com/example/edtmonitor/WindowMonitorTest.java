package com.example.edtmonitor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

import java.awt.GraphicsEnvironment;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import javax.swing.JFrame;
import javax.swing.SwingUtilities;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Needs a display (run under xvfb-run on CI). */
class WindowMonitorTest {

    private final ViolationAggregator aggregator = new ViolationAggregator();
    private final WindowMonitor monitor = new WindowMonitor(aggregator);
    private final List<String> reported = new CopyOnWriteArrayList<>();

    private JFrame frame;

    @BeforeEach
    void showFrame() throws Exception {
        assumeFalse(GraphicsEnvironment.isHeadless(), "needs a display");
        aggregator.addListener((signature, detail, count) -> reported.add(signature));
        monitor.install();
        SwingUtilities.invokeAndWait(() -> {
            frame = new JFrame("WindowMonitorTest");
            frame.setSize(200, 100);
            frame.setVisible(true);
        });
        waitUntilTracked();
    }

    @AfterEach
    void cleanUp() throws Exception {
        monitor.uninstall();
        if (frame != null) {
            SwingUtilities.invokeAndWait(frame::dispose);
        }
    }

    @Test
    void reportsEachLongOpenWindowOnce() {
        monitor.checkForStuckWindows(0);
        monitor.checkForStuckWindows(0);
        monitor.checkForStuckWindows(0);

        assertEquals(1, reported.stream().filter(s -> s.contains("open unusually long")).count());
    }

    private void waitUntilTracked() throws InterruptedException {
        // WINDOW_OPENED reaches the monitor asynchronously on the EDT.
        for (int i = 0; i < 50 && monitor.getTrackedWindowCount() == 0; i++) {
            Thread.sleep(50);
        }
        assertEquals(1, monitor.getTrackedWindowCount());
        Thread.sleep(5); // make sure the window's age is above a 0 ms threshold
    }
}
