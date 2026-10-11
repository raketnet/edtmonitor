package com.example.edtmonitor;

import javax.swing.RepaintManager;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Default {@link EDTMonitor} implementation. Covers 7 areas: EDT hangs,
 * thread/deadlock monitoring, window tracking, layout/DPI checks, font
 * checks, PLAF drift, and repaint-storm detection.
 *
 * Properties: hangThresholdMs (500), hangCheckIntervalSec (2),
 * checkIntervalSec (60), deadlockCheckIntervalSec (5),
 * stuckWindowThresholdSec (1800), threadCheckIntervalSec (5),
 * layoutCheckIntervalSec (60), repaintStormThresholdPerSecond (100),
 * expectedLookAndFeel, expectedFonts.
 *
 * The only shared static state is a guard against two instances both
 * trying to take over the JVM's single `RepaintManager` - that is a
 * genuinely process-wide resource, not something an instance "owns".
 */
public class DefaultEDTMonitor implements EDTMonitor {

    private static final Logger LOG = Logger.getLogger("edtmonitor");
    private static final AtomicBoolean GLOBAL_HOOKS_TAKEN = new AtomicBoolean(false);

    private ViolationAggregator aggregator;
    private EDTHangMonitor hangMonitor;
    private DeadlockMonitor deadlockMonitor;
    private ThreadMonitor threadMonitor;
    private WindowMonitor windowMonitor;
    private PLAFMonitor plafMonitor;
    private LayoutScalingMonitor layoutScalingMonitor;
    private volatile boolean running = false;

    @Override
    public void start() {
        if (!Boolean.getBoolean("edtmonitor.enabled")) {
            return;
        }

        if (!GLOBAL_HOOKS_TAKEN.compareAndSet(false, true)) {
            LOG.warning("[EDT-MONITOR] start() called while another EDTMonitor instance is already "
                    + "active in this JVM - ignoring. Call stop() on that instance first.");
            return;
        }

        try {
            doStart();
            running = true;
        } catch (RuntimeException | LinkageError e) {
            GLOBAL_HOOKS_TAKEN.set(false);
            LOG.log(Level.SEVERE, "[EDT-MONITOR] start() failed - "
                    + "monitoring is NOT enabled, but the application continues normally.", e);
        }
    }

    private void doStart() {
        long hangThresholdMs = Long.getLong("edtmonitor.hangThresholdMs", 500L);
        long hangCheckIntervalSec = Long.getLong("edtmonitor.hangCheckIntervalSec", 2L);
        long checkIntervalSec = Long.getLong("edtmonitor.checkIntervalSec", 60L);
        long deadlockCheckIntervalSec = Long.getLong("edtmonitor.deadlockCheckIntervalSec", 5L);
        long stuckWindowThresholdSec = Long.getLong("edtmonitor.stuckWindowThresholdSec", 1800L);
        long threadCheckIntervalSec = Long.getLong("edtmonitor.threadCheckIntervalSec", 5L);
        long layoutCheckIntervalSec = Long.getLong("edtmonitor.layoutCheckIntervalSec", 60L);

        aggregator = new ViolationAggregator();

        RepaintManager previousRepaintManager = RepaintManager.currentManager(null);
        RepaintManager.setCurrentManager(new EDTViolationDetector(aggregator, previousRepaintManager));

        hangMonitor = new EDTHangMonitor(aggregator, hangThresholdMs);
        hangMonitor.start(hangCheckIntervalSec);

        deadlockMonitor = new DeadlockMonitor(aggregator);
        deadlockMonitor.start(deadlockCheckIntervalSec);

        threadMonitor = new ThreadMonitor(aggregator);
        threadMonitor.start(threadCheckIntervalSec);

        windowMonitor = new WindowMonitor(aggregator);
        windowMonitor.install();

        layoutScalingMonitor = new LayoutScalingMonitor(aggregator);
        layoutScalingMonitor.logDpiAndScalingOnce();
        layoutScalingMonitor.start(layoutCheckIntervalSec);

        new FontMonitor().runStartupChecks();

        plafMonitor = new PLAFMonitor(aggregator);
        plafMonitor.start(checkIntervalSec);

        java.util.concurrent.Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "edt-monitor-window-watchdog");
            t.setDaemon(true);
            return t;
        }).scheduleAtFixedRate(() -> windowMonitor.checkForStuckWindows(stuckWindowThresholdSec * 1000L),
                checkIntervalSec, checkIntervalSec, TimeUnit.SECONDS);

        LOG.info("EDT-monitor ENABLED (hangThreshold=" + hangThresholdMs + "ms, "
                + "hangCheckInterval=" + hangCheckIntervalSec + "s, "
                + "deadlockCheckInterval=" + deadlockCheckIntervalSec + "s, "
                + "threadCheckInterval=" + threadCheckIntervalSec + "s, "
                + "layoutCheckInterval=" + layoutCheckIntervalSec + "s, "
                + "checkInterval=" + checkIntervalSec + "s). "
                + "Remember: must NOT be enabled in production.");

        Runtime.getRuntime().addShutdownHook(new Thread(this::stop, "edt-monitor-shutdown"));
    }

    @Override
    public void addViolationListener(ViolationListener listener) {
        if (aggregator != null) {
            aggregator.addListener(listener);
        }
    }

    @Override
    public boolean isRunning() {
        return running;
    }

    @Override
    public void stop() {
        if (hangMonitor != null) {
            hangMonitor.shutdown();
        }
        if (deadlockMonitor != null) {
            deadlockMonitor.shutdown();
        }
        if (threadMonitor != null) {
            threadMonitor.shutdown();
        }
        if (windowMonitor != null) {
            windowMonitor.uninstall();
        }
        if (plafMonitor != null) {
            plafMonitor.shutdown();
        }
        running = false;
        GLOBAL_HOOKS_TAKEN.set(false);
    }
}
