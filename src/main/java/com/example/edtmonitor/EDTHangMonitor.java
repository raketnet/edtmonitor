package com.example.edtmonitor;

import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.lang.management.ThreadInfo;
import java.lang.management.ThreadMXBean;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.LongAdder;
import javax.swing.SwingUtilities;

/**
 * Pings the EDT and reports hangs once each, with EDT stack, lock owner, CPU and GC time.
 * Mostly-GC hangs are tagged {@code [GC]}.
 *
 * <p>Slow pings not caught in progress are logged as {@code EDT-LATENCY}: usually many short
 * events, see {@link EdtQueueMonitor}.
 */
public class EDTHangMonitor {

    private static final int STACK_DEPTH = 25;
    /** A hang counts as GC when at least this share of its duration was GC pauses. */
    private static final int GC_DOMINANT_PERCENT = 50;

    private final ViolationAggregator aggregator;
    private final long thresholdMillis;
    private final ThreadMXBean threadBean = ManagementFactory.getThreadMXBean();
    private final List<GarbageCollectorMXBean> gcBeans =
            ManagementFactory.getGarbageCollectorMXBeans();

    private final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "edt-monitor-hang-watchdog");
        t.setDaemon(true);
        return t;
    });

    private final AtomicReference<Thread> edtThread = new AtomicReference<>();
    private final AtomicReference<Ping> inFlight = new AtomicReference<>();
    private final LongAdder hangCount = new LongAdder();
    private volatile long lastLatencyMillis;

    public EDTHangMonitor(ViolationAggregator aggregator, long thresholdMillis) {
        this.aggregator = aggregator;
        this.thresholdMillis = thresholdMillis;
    }

    public void start(long intervalMillis) {
        SwingUtilities.invokeLater(() -> edtThread.set(Thread.currentThread()));
        scheduler.scheduleAtFixedRate(this::check, intervalMillis, intervalMillis, TimeUnit.MILLISECONDS);
    }

    public void shutdown() {
        scheduler.shutdownNow();
    }

    private void check() {
        Ping ping = inFlight.get();
        if (ping != null) {
            long blockedMillis = ping.elapsedMillis();
            if (blockedMillis > thresholdMillis && !ping.reported) {
                ping.reported = true;
                reportInProgress(ping, blockedMillis);
            }
            return;
        }

        Ping next = new Ping(System.nanoTime(), totalGcPauseMillis(), cpuNanos(edtThread.get()));
        inFlight.set(next);
        SwingUtilities.invokeLater(() -> onPingReceived(next));
    }

    /** Runs on the EDT. */
    private void onPingReceived(Ping ping) {
        edtThread.set(Thread.currentThread()); // follow EDT restarts
        inFlight.compareAndSet(ping, null);

        ping.jfr.end();
        long latency = ping.elapsedMillis();
        lastLatencyMillis = latency;
        if (latency <= thresholdMillis) {
            return;
        }
        hangCount.increment();
        long gcMillis = totalGcPauseMillis() - ping.gcMillisAtSend;
        if (ping.jfr.isEnabled()) {
            ping.jfr.location = ping.reported ? ping.signature : "";
            ping.jfr.gcPauseMillis = gcMillis;
            ping.jfr.commit();
        }

        if (ping.reported) {
            String signature = ping.signature + " ENDED";
            aggregator.record(signature,
                    () -> "EDT hang ended after " + latency + " ms (GC pauses " + gcMillis + " ms).");
        } else {
            String signature = "EDT-LATENCY (> " + thresholdMillis + "ms)"
                    + (isGcDominant(gcMillis, latency) ? " [GC]" : "");
            aggregator.record(signature,
                    () -> "EDT responded after " + latency + " ms (GC pauses " + gcMillis + " ms). "
                            + "Ended before a stack could be captured - usually many short events rather "
                            + "than one hang; see EdtQueueMonitor for what filled the queue.");
        }
    }

    private void reportInProgress(Ping ping, long blockedMillis) {
        long gcMillis = totalGcPauseMillis() - ping.gcMillisAtSend;
        Thread edt = edtThread.get();
        long cpuNow = cpuNanos(edt);
        long cpuMillis = cpuNow >= 0 && ping.cpuNanosAtSend >= 0
                ? TimeUnit.NANOSECONDS.toMillis(cpuNow - ping.cpuNanosAtSend)
                : -1;
        ThreadInfo info = edt == null ? null : threadBean.getThreadInfo(edt.threadId(), STACK_DEPTH);
        ThreadInfo ownerInfo = info == null || info.getLockOwnerId() < 0
                ? null
                : threadBean.getThreadInfo(info.getLockOwnerId(), STACK_DEPTH);

        String where;
        if (isGcDominant(gcMillis, blockedMillis)) {
            where = "[GC]";
        } else if (info == null) {
            where = "[EDT not captured]";
        } else {
            String location = ApplicationFrames.first(info.getStackTrace());
            where = location.isEmpty() ? "[no application frame]" : "@ " + location;
        }
        String signature = "EDT-HANG " + where;
        ping.signature = signature;

        aggregator.record(signature,
                () -> describe(blockedMillis, gcMillis, cpuMillis, info, ownerInfo));
    }

    private static String describe(long blockedMillis, long gcMillis, long cpuMillis,
            ThreadInfo info, ThreadInfo ownerInfo) {
        StringBuilder sb = new StringBuilder(2048);
        sb.append("EDT has not responded for at least ").append(blockedMillis).append(" ms so far.\n");
        sb.append("GC pauses in that time: ").append(gcMillis).append(" ms. ");
        if (cpuMillis >= 0) {
            sb.append("EDT CPU in that time: ").append(cpuMillis).append(" ms");
            if (cpuMillis * 2 < blockedMillis) {
                sb.append(" (low - the EDT is mostly waiting, not working)");
            }
        }
        sb.append('\n');

        if (info == null) {
            sb.append("EDT thread info not available.\n");
            return sb.toString();
        }
        sb.append("EDT state: ").append(info.getThreadState());
        if (info.getLockName() != null) {
            sb.append(" on ").append(info.getLockName());
        }
        if (info.getLockOwnerName() != null) {
            sb.append(" held by \"").append(info.getLockOwnerName()).append('"');
        }
        sb.append('\n');
        appendStack(sb, "EDT stack:", info);
        if (ownerInfo != null) {
            appendStack(sb, "Lock owner \"" + ownerInfo.getThreadName() + "\" ("
                    + ownerInfo.getThreadState() + ") stack:", ownerInfo);
        }
        return sb.toString();
    }

    private static void appendStack(StringBuilder sb, String title, ThreadInfo info) {
        sb.append(title).append('\n');
        for (StackTraceElement frame : info.getStackTrace()) {
            sb.append("    at ").append(frame).append('\n');
        }
    }

    private boolean isGcDominant(long gcMillis, long totalMillis) {
        return totalMillis > 0 && gcMillis * 100 >= totalMillis * GC_DOMINANT_PERCENT;
    }

    /** Stop-the-world GC time; concurrent collector beans are skipped. */
    private long totalGcPauseMillis() {
        long total = 0;
        for (GarbageCollectorMXBean bean : gcBeans) {
            String name = bean.getName();
            if (name.contains("Concurrent") || name.contains("Cycles")) {
                continue;
            }
            long time = bean.getCollectionTime();
            if (time > 0) {
                total += time;
            }
        }
        return total;
    }

    private long cpuNanos(Thread thread) {
        if (thread == null || !threadBean.isThreadCpuTimeSupported()) {
            return -1;
        }
        try {
            return threadBean.getThreadCpuTime(thread.threadId());
        } catch (UnsupportedOperationException e) {
            return -1;
        }
    }

    /** Current EDT lag: the in-flight ping's wait so far, or the last measured latency. */
    public long getLagMillis() {
        Ping ping = inFlight.get();
        return ping != null ? Math.max(lastLatencyMillis, ping.elapsedMillis()) : lastLatencyMillis;
    }

    /** Pings that took longer than the threshold. */
    public long getHangCount() {
        return hangCount.sum();
    }

    private static final class Ping {
        final EdtJfrEvents.Hang jfr = new EdtJfrEvents.Hang();
        final long sentNanos;
        final long gcMillisAtSend;
        final long cpuNanosAtSend;
        volatile boolean reported;
        volatile String signature;

        Ping(long sentNanos, long gcMillisAtSend, long cpuNanosAtSend) {
            this.sentNanos = sentNanos;
            this.gcMillisAtSend = gcMillisAtSend;
            this.cpuNanosAtSend = cpuNanosAtSend;
            jfr.begin();
        }

        long elapsedMillis() {
            return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - sentNanos);
        }
    }
}
