package com.example.edtmonitor;

/**
 * EDT health over JMX, registered as {@value #OBJECT_NAME} while the monitor runs. Readable from
 * JConsole, JDK Mission Control or any JMX-based metrics agent.
 */
public interface EdtMonitorMXBean {

    String OBJECT_NAME = "com.example.edtmonitor:type=EDTMonitor";

    /** Current EDT lag: how long the in-flight ping has waited, or the last measured latency. */
    long getEdtLagMillis();

    /** EDT pings that took longer than the hang threshold. */
    long getHangCount();

    /** Share of the current statistics window the EDT was busy; -1 if the queue monitor is off. */
    long getEdtBusyPercent();

    /** invokeLater events posted but not yet run; -1 if the queue monitor is off. */
    long getInvokeLaterBacklog();

    /** Longest wait of a click or key press in the current window; -1 if the queue monitor is off. */
    long getMaxInputLatencyMillis();

    /** All recorded violations, every monitor included. */
    long getViolationCount();

    /** Distinct violation signatures recorded. */
    int getUniqueViolationSignatures();

    /** True once the signature cap is reached and new signatures are no longer tracked. */
    boolean isSignatureCapReached();

    /** The EDT queue report; null if the queue monitor is off. */
    String queueSnapshot();
}
