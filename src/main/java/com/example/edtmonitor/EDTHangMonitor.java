package com.example.edtmonitor;

import javax.swing.SwingUtilities;
import java.lang.management.ManagementFactory;
import java.lang.management.ThreadInfo;
import java.lang.management.ThreadMXBean;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Pings the EDT periodically and reports if it doesn't respond in time.
 * While EDT is still blocked, captures its live stack trace via ThreadMXBean
 * so the report says what class/method the EDT was actually executing, not
 * just that it was slow - checked again on every subsequent tick the block
 * continues, so repeated captures can show whether it's stuck in one place
 * or progressing.
 */
public class EDTHangMonitor {

    private static final int STACK_DEPTH = 25;

    private final ViolationAggregator aggregator;
    private final long thresholdMillis;
    private final ThreadMXBean threadBean = ManagementFactory.getThreadMXBean();
    private final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "edt-monitor-hang-watchdog");
        t.setDaemon(true);
        return t;
    });

    private final AtomicLong pingsInFlight = new AtomicLong();
    private final AtomicReference<Thread> edtThread = new AtomicReference<>();
    private volatile long pingSentAt = 0L;

    public EDTHangMonitor(ViolationAggregator aggregator, long thresholdMillis) {
        this.aggregator = aggregator;
        this.thresholdMillis = thresholdMillis;
    }

    public void start(long intervalSeconds) {
        // Cheap, one-off: captures a reference to the real EDT thread up front,
        // so the very first hang (not just the second one onward) can still
        // have its stack captured while blocked.
        SwingUtilities.invokeLater(() -> edtThread.compareAndSet(null, Thread.currentThread()));
        scheduler.scheduleAtFixedRate(this::check, intervalSeconds, intervalSeconds, TimeUnit.SECONDS);
    }

    private void check() {
        if (pingsInFlight.get() > 0) {
            // The previous ping hasn't come back - EDT has been busy since at
            // least pingSentAt. Report what it's doing RIGHT NOW instead of
            // waiting for it to eventually free up and only measuring latency.
            long blockedForMillis = System.currentTimeMillis() - pingSentAt;
            if (blockedForMillis > thresholdMillis) {
                reportInProgress(blockedForMillis);
            }
            return; // don't stack a second ping on top of the outstanding one
        }

        pingsInFlight.incrementAndGet();
        pingSentAt = System.currentTimeMillis();
        long sentAt = pingSentAt;

        SwingUtilities.invokeLater(() -> {
            edtThread.compareAndSet(null, Thread.currentThread());
            pingsInFlight.decrementAndGet();
            long latency = System.currentTimeMillis() - sentAt;
            if (latency > thresholdMillis) {
                String signature = "EDT-HANG (latency > " + thresholdMillis + "ms)";
                String detail = "Measured latency: " + latency + "ms at " + new java.util.Date(sentAt);
                aggregator.record(signature, () -> detail);
            }
        });
    }

    private void reportInProgress(long blockedForMillis) {
        String stackInfo = captureEdtStack();
        String signature = "EDT-HANG-IN-PROGRESS (blocked over " + thresholdMillis + "ms)";
        String detail = "EDT has not responded for at least " + blockedForMillis + "ms so far.\n" + stackInfo;
        aggregator.record(signature, () -> detail);
    }

    private String captureEdtStack() {
        Thread thread = edtThread.get();
        if (thread == null) {
            return "EDT thread reference not yet captured.";
        }
        ThreadInfo info = threadBean.getThreadInfo(thread.threadId(), STACK_DEPTH);
        if (info == null) {
            return "Could not obtain EDT thread info (thread may have exited).";
        }
        StringBuilder sb = new StringBuilder("EDT currently executing:\n");
        for (StackTraceElement frame : info.getStackTrace()) {
            sb.append("    at ").append(frame).append("\n");
        }
        return sb.toString();
    }

    public void shutdown() {
        scheduler.shutdownNow();
    }
}
