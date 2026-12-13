package com.example.edtmonitor;

import javax.swing.RepaintManager;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Default {@link EDTMonitor} implementation: EDT hangs and queue load,
 * uncaught exceptions, thread/deadlock monitoring, window tracking,
 * layout/DPI checks, font checks, PLAF drift, and repaint/paint/layout
 * monitoring. See README for the properties.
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
    private UncaughtExceptionMonitor uncaughtExceptionMonitor;
    private EdtQueueMonitor edtQueueMonitor;
    private EdtMonitorJmx jmx;
    private ScheduledExecutorService windowWatchdog;
    private RepaintManager previousRepaintManager;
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
            release();
            LOG.log(Level.SEVERE, "[EDT-MONITOR] start() failed - "
                    + "monitoring is NOT enabled, but the application continues normally.", e);
        }
    }

    private void doStart() {
        long hangThresholdMs = Long.getLong("edtmonitor.hangThresholdMs", 500L);
        long hangCheckIntervalMs = hangCheckIntervalMillis();
        long checkIntervalSec = Long.getLong("edtmonitor.checkIntervalSec", 60L);
        long deadlockCheckIntervalSec = Long.getLong("edtmonitor.deadlockCheckIntervalSec", 5L);
        long stuckWindowThresholdSec = Long.getLong("edtmonitor.stuckWindowThresholdSec", 1800L);
        long threadCheckIntervalSec = Long.getLong("edtmonitor.threadCheckIntervalSec", 5L);
        long layoutCheckIntervalSec = Long.getLong("edtmonitor.layoutCheckIntervalSec", 60L);
        int repaintStormThreshold = Integer.getInteger("edtmonitor.repaintStormThresholdPerSecond", 100);
        boolean queueMonitorEnabled = Boolean.parseBoolean(
                System.getProperty("edtmonitor.queueMonitor", "true"));

        aggregator = new ViolationAggregator();

        uncaughtExceptionMonitor = new UncaughtExceptionMonitor(aggregator);
        uncaughtExceptionMonitor.install();

        // Only the current RepaintManager is drained by Swing, so the previous one is
        // replaced (not chained to) and restored in stop().
        previousRepaintManager = RepaintManager.currentManager(null);
        RepaintManager.setCurrentManager(new EDTViolationDetector(aggregator, repaintStormThreshold));

        if (queueMonitorEnabled) {
            edtQueueMonitor = new EdtQueueMonitor();
            edtQueueMonitor.install();
        }

        hangMonitor = new EDTHangMonitor(aggregator, hangThresholdMs);
        hangMonitor.start(hangCheckIntervalMs);

        boolean jmxEnabled = Boolean.parseBoolean(System.getProperty("edtmonitor.jmx", "true"));
        if (jmxEnabled) {
            jmx = new EdtMonitorJmx(aggregator, hangMonitor, edtQueueMonitor);
            jmx.register();
        }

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

        windowWatchdog = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "edt-monitor-window-watchdog");
            t.setDaemon(true);
            return t;
        });
        windowWatchdog.scheduleAtFixedRate(() -> windowMonitor.checkForStuckWindows(stuckWindowThresholdSec * 1000L),
                checkIntervalSec, checkIntervalSec, TimeUnit.SECONDS);

        LOG.info("EDT-monitor ENABLED (hangThreshold=" + hangThresholdMs + "ms, "
                + "hangCheckInterval=" + hangCheckIntervalMs + "ms, "
                + "deadlockCheckInterval=" + deadlockCheckIntervalSec + "s, "
                + "threadCheckInterval=" + threadCheckIntervalSec + "s, "
                + "layoutCheckInterval=" + layoutCheckIntervalSec + "s, "
                + "checkInterval=" + checkIntervalSec + "s, "
                + "queueMonitor=" + queueMonitorEnabled + "). "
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

    /** edtmonitor.hangCheckIntervalMs (default 500); falls back to the older ...Sec property. */
    static long hangCheckIntervalMillis() {
        Long millis = Long.getLong("edtmonitor.hangCheckIntervalMs");
        if (millis != null) {
            return millis;
        }
        Long seconds = Long.getLong("edtmonitor.hangCheckIntervalSec");
        return seconds != null ? seconds * 1000L : 500L;
    }

    @Override
    public String edtQueueSnapshot() {
        EdtQueueMonitor m = edtQueueMonitor;
        return m == null ? null : m.snapshot();
    }

    @Override
    public synchronized void stop() {
        if (running) {
            release();
        }
    }

    /** Undoes whatever start() set up; also used when start() fails part-way. */
    private void release() {
        if (jmx != null) {
            jmx.unregister();
            jmx = null;
        }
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
        if (layoutScalingMonitor != null) {
            layoutScalingMonitor.shutdown();
        }
        if (windowWatchdog != null) {
            windowWatchdog.shutdownNow();
        }
        if (edtQueueMonitor != null) {
            edtQueueMonitor.uninstall();
            edtQueueMonitor = null;
        }
        if (RepaintManager.currentManager(null) instanceof EDTViolationDetector) {
            RepaintManager.setCurrentManager(previousRepaintManager);
        }
        if (uncaughtExceptionMonitor != null) {
            uncaughtExceptionMonitor.uninstall();
        }
        running = false;
        GLOBAL_HOOKS_TAKEN.set(false);
    }
}
