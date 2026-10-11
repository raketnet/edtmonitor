package com.example.edtmonitor;

import java.lang.management.ManagementFactory;
import java.lang.management.ThreadInfo;
import java.lang.management.ThreadMXBean;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/** Periodically checks for deadlocked threads via ThreadMXBean. */
public class DeadlockMonitor {

    private final ViolationAggregator aggregator;
    private final ThreadMXBean threadBean = ManagementFactory.getThreadMXBean();
    private final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "edt-monitor-deadlock-watchdog");
        t.setDaemon(true);
        return t;
    });

    public DeadlockMonitor(ViolationAggregator aggregator) {
        this.aggregator = aggregator;
    }

    public void start(long intervalSeconds) {
        scheduler.scheduleAtFixedRate(this::check, intervalSeconds, intervalSeconds, TimeUnit.SECONDS);
    }

    private void check() {
        long[] deadlockedIds = threadBean.findDeadlockedThreads();
        if (deadlockedIds == null || deadlockedIds.length == 0) {
            return;
        }

        ThreadInfo[] infos = threadBean.getThreadInfo(deadlockedIds, true, true);
        StringBuilder detail = new StringBuilder();
        detail.append("DEADLOCK detected between ").append(deadlockedIds.length).append(" threads:\n");
        String signatureThreads = "";

        for (ThreadInfo info : infos) {
            if (info == null) {
                continue;
            }
            signatureThreads += info.getThreadName() + ";";
            detail.append("  Thread '").append(info.getThreadName())
                    .append("' is ").append(info.getThreadState())
                    .append(", waiting on: ").append(info.getLockName())
                    .append(" (held by thread '").append(info.getLockOwnerName()).append("')\n");
            for (StackTraceElement frame : info.getStackTrace()) {
                detail.append("      at ").append(frame).append("\n");
            }
        }

        aggregator.record("DEADLOCK between [" + signatureThreads + "]", () -> detail.toString());
    }

    public void shutdown() {
        scheduler.shutdownNow();
    }
}
