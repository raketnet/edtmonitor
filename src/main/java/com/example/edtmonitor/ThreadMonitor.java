package com.example.edtmonitor;

import java.lang.management.ManagementFactory;
import java.lang.management.ThreadInfo;
import java.lang.management.ThreadMXBean;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/** Periodic thread census: BLOCKED/WAITING counts, and a possible-leak signal from a rising thread count. */
public class ThreadMonitor {

    private static final int CONSECUTIVE_INCREASES_FOR_LEAK_WARNING = 5;

    private final ViolationAggregator aggregator;
    private final ThreadMXBean threadBean = ManagementFactory.getThreadMXBean();
    private final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "edt-monitor-thread-census");
        t.setDaemon(true);
        return t;
    });

    private volatile int previousThreadCount = -1;
    private final AtomicInteger consecutiveIncreases = new AtomicInteger(0);

    private volatile int lastTotalThreadCount = 0;
    private volatile int lastBlockedCount = 0;
    private volatile int lastWaitingCount = 0;

    public ThreadMonitor(ViolationAggregator aggregator) {
        this.aggregator = aggregator;
    }

    public void start(long intervalSeconds) {
        scheduler.scheduleAtFixedRate(this::check, intervalSeconds, intervalSeconds, TimeUnit.SECONDS);
    }

    private void check() {
        long[] allIds = threadBean.getAllThreadIds();
        ThreadInfo[] infos = threadBean.getThreadInfo(allIds);

        int blocked = 0;
        int waiting = 0;
        int total = 0;
        for (ThreadInfo info : infos) {
            if (info == null) {
                continue;
            }
            total++;
            switch (info.getThreadState()) {
                case BLOCKED:
                    blocked++;
                    break;
                case WAITING:
                case TIMED_WAITING:
                    waiting++;
                    break;
                default:
                    break;
            }
        }

        lastTotalThreadCount = total;
        lastBlockedCount = blocked;
        lastWaitingCount = waiting;

        checkForLeak(total);
    }

    private void checkForLeak(int currentTotal) {
        if (previousThreadCount >= 0 && currentTotal > previousThreadCount) {
            int increases = consecutiveIncreases.incrementAndGet();
            if (increases == CONSECUTIVE_INCREASES_FOR_LEAK_WARNING) {
                String signature = "POSSIBLE THREAD-LEAK (thread count increased " + increases + " measurements in a row)";
                String detail = "Total thread count increased " + increases + " measurements in a row, now " + currentTotal + ".";
                aggregator.record(signature, () -> detail);
            }
        } else {
            consecutiveIncreases.set(0);
        }
        previousThreadCount = currentTotal;
    }

    public int getLastTotalThreadCount() {
        return lastTotalThreadCount;
    }

    public int getLastBlockedCount() {
        return lastBlockedCount;
    }

    public int getLastWaitingCount() {
        return lastWaitingCount;
    }

    public void shutdown() {
        scheduler.shutdownNow();
    }
}
