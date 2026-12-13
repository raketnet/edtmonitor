package com.example.edtmonitor;

/**
 * Injectable interface for Swing EDT/thread/window/layout/font/PLAF/repaint
 * monitoring. Bind to {@link DefaultEDTMonitor} in your DI container and
 * inject it wherever you want to control or query monitoring.
 */
public interface EDTMonitor {

    /**
     * Starts monitoring if enabled via "-Dedtmonitor.enabled=true"; a no-op
     * otherwise. Call once, before any Swing component is created.
     */
    void start();

    /** Stops monitoring and releases its resources. Also runs automatically on JVM exit. */
    void stop();

    boolean isRunning();

    /** Registers a listener notified synchronously for new violation samples. No-op if not running. */
    void addViolationListener(ViolationListener listener);

    /** On-demand EDT queue report, or null if the queue monitor is not running. */
    default String edtQueueSnapshot() {
        return null;
    }
}
