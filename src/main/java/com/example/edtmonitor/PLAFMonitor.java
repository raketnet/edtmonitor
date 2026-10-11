package com.example.edtmonitor;

import javax.swing.UIManager;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Logger;

/** Confirms the expected Look & Feel stays active; baseline is the startup L&F unless "edtmonitor.expectedLookAndFeel" is set. */
public class PLAFMonitor {

    private static final Logger LOG = Logger.getLogger("edtmonitor");

    private final ViolationAggregator aggregator;
    private final String expectedLookAndFeelClassName;
    private final AtomicBoolean mismatchDetected = new AtomicBoolean(false);
    private final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "edt-monitor-plaf-check");
        t.setDaemon(true);
        return t;
    });

    public PLAFMonitor(ViolationAggregator aggregator) {
        this.aggregator = aggregator;
        String configured = System.getProperty("edtmonitor.expectedLookAndFeel", "").trim();
        if (!configured.isEmpty()) {
            this.expectedLookAndFeelClassName = configured;
        } else if (UIManager.getLookAndFeel() != null) {
            this.expectedLookAndFeelClassName = UIManager.getLookAndFeel().getClass().getName();
        } else {
            this.expectedLookAndFeelClassName = null;
        }
        LOG.info("EDT-monitor PLAF baseline: " + expectedLookAndFeelClassName);
    }

    public void start(long intervalSeconds) {
        if (expectedLookAndFeelClassName == null) {
            return;
        }
        scheduler.scheduleAtFixedRate(this::check, intervalSeconds, intervalSeconds, TimeUnit.SECONDS);
    }

    private void check() {
        if (UIManager.getLookAndFeel() == null) {
            return;
        }
        String actual = UIManager.getLookAndFeel().getClass().getName();
        if (!actual.equals(expectedLookAndFeelClassName)) {
            mismatchDetected.set(true);
            String signature = "PLAF-MISMATCH (expected " + expectedLookAndFeelClassName + ")";
            String detail = "Expected: " + expectedLookAndFeelClassName + ", actual: " + actual;
            aggregator.record(signature, () -> detail);
        }
    }

    public boolean isMismatchDetected() {
        return mismatchDetected.get();
    }

    public void shutdown() {
        scheduler.shutdownNow();
    }
}
