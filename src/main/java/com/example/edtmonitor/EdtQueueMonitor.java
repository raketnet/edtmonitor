package com.example.edtmonitor;

import java.awt.AWTEvent;
import java.awt.EventQueue;
import java.awt.Toolkit;
import java.awt.event.InputEvent;
import java.awt.event.InvocationEvent;
import java.awt.event.MouseEvent;
import java.lang.management.ManagementFactory;
import java.lang.management.ThreadInfo;
import java.lang.management.ThreadMXBean;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.LongAdder;
import java.util.logging.Logger;

/**
 * Shows what fills the EDT queue, where EDT time goes (CPU vs. waiting) and how long user input
 * waits. Hangs are covered by {@link EDTHangMonitor}.
 *
 * <p>Logs a top-N report when the EDT is busy, {@code invokeLater} backlog builds up or input
 * waits too long (thresholds: {@code edtmonitor.queueBusyWarnPercent}, {@code
 * edtmonitor.queueBacklogWarn}, {@code edtmonitor.queueInputLatencyWarnMs}). Backlog is
 * approximate for events AWT merges (repaints, mouse moves).
 */
public class EdtQueueMonitor {

    private static final long CHECK_INTERVAL_MS = 1_000;
    private static final long MIN_MEASURE_MS = 5_000;
    private static final long INPUT_LATENCY_SLOW_MS = 100;
    private static final long SLOW_EVENT_MS = 50;
    private static final long WINDOW_MS = 10_000;
    private static final long REPORT_COOLDOWN_MS = 10_000;
    private static final int MAX_CATEGORIES = 1_000;
    private static final int TOP_N = 10;
    private static final String INVOKE_LATER = "invokeLater ";
    private static final String OTHER = "(other - category cap reached)";

    private static final Logger LOG = Logger.getLogger("edtmonitor");
    private final ThreadMXBean threadBean = ManagementFactory.getThreadMXBean();

    private volatile StatsWindow currentWindow;
    private volatile StatsWindow previousWindow;

    private final AtomicLong lastReportNanos =
            new AtomicLong(System.nanoTime() - ms2ns(REPORT_COOLDOWN_MS));

    private volatile Thread edt;
    private volatile boolean cpuPerEvent;
    private boolean contentionEnabledByUs;

    private final int busyWarnPercent;
    private final long backlogWarn;
    private final long inputLatencyWarnMs;

    /** Event currently being dispatched; only touched on the EDT. */
    private Dispatch current;

    private MonitoringQueue queue;
    private ScheduledExecutorService scheduler;

    /** Thresholds from system properties, with defaults 70%, 500 and 300 ms. */
    public EdtQueueMonitor() {
        this(Integer.getInteger("edtmonitor.queueBusyWarnPercent", 70),
                Long.getLong("edtmonitor.queueBacklogWarn", 500L),
                Long.getLong("edtmonitor.queueInputLatencyWarnMs", 300L));
    }

    public EdtQueueMonitor(int busyWarnPercent, long backlogWarn, long inputLatencyWarnMs) {
        this.busyWarnPercent = busyWarnPercent;
        this.backlogWarn = backlogWarn;
        this.inputLatencyWarnMs = inputLatencyWarnMs;
        currentWindow = newWindow();
        previousWindow = currentWindow;
    }

    public synchronized void install() {
        if (queue != null) {
            return;
        }
        cpuPerEvent = threadBean.isCurrentThreadCpuTimeSupported() && threadBean.isThreadCpuTimeEnabled();
        if (threadBean.isThreadContentionMonitoringSupported()
                && !threadBean.isThreadContentionMonitoringEnabled()) {
            threadBean.setThreadContentionMonitoringEnabled(true);
            contentionEnabledByUs = true;
        }

        queue = new MonitoringQueue();
        Toolkit.getDefaultToolkit().getSystemEventQueue().push(queue);

        scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "edt-queue-monitor");
            t.setDaemon(true);
            return t;
        });
        scheduler.scheduleWithFixedDelay(
                this::checkLoad, CHECK_INTERVAL_MS, CHECK_INTERVAL_MS, TimeUnit.MILLISECONDS);
        scheduler.scheduleWithFixedDelay(
                this::rotateWindow, WINDOW_MS, WINDOW_MS, TimeUnit.MILLISECONDS);
    }

    public synchronized void uninstall() {
        if (queue == null) {
            return;
        }
        scheduler.shutdownNow();
        scheduler = null;
        if (Toolkit.getDefaultToolkit().getSystemEventQueue() == queue) {
            queue.detach();
        } else {
            LOG.warning(() -> "[EDT-MONITOR] Another EventQueue was pushed after ours - "
                    + "leaving ours in place to avoid popping someone else's.");
        }
        if (contentionEnabledByUs) {
            threadBean.setThreadContentionMonitoringEnabled(false);
            contentionEnabledByUs = false;
        }
        queue = null;
    }

    /** On-demand report, e.g. for a debug menu, hotkey or JMX operation. */
    public String snapshot() {
        return buildReport("EDT snapshot");
    }

    // ---------------------------------------------------------------- load check

    /** Load in the current statistics window. */
    public record Load(long windowMillis, long busyPercent, long invokeLaterBacklog,
            long maxInputLatencyMillis) {
    }

    /** Load in the current statistics window (up to {@value #WINDOW_MS} ms of data). */
    public Load currentLoad() {
        StatsWindow w = currentWindow;
        long windowNanos = Math.max(1, System.nanoTime() - w.startNanos);
        long busyNanos = 0;
        long invokeLaterBacklog = 0;
        for (Map.Entry<String, CategoryStats> e : w.stats.entrySet()) {
            CategoryStats s = e.getValue();
            busyNanos += s.totalNanos.sum();
            if (e.getKey().startsWith(INVOKE_LATER)) {
                invokeLaterBacklog += Math.max(0, s.posted.sum() - s.dispatched.sum());
            }
        }
        return new Load(ns2ms(windowNanos), busyNanos * 100 / windowNanos, invokeLaterBacklog,
                w.inputLatencyMax.get());
    }

    private void checkLoad() {
        Load load = currentLoad();
        if (load.windowMillis() < MIN_MEASURE_MS) {
            return;
        }
        EdtJfrEvents.Load jfr = new EdtJfrEvents.Load();
        if (jfr.isEnabled()) {
            jfr.busy = load.busyPercent() / 100.0;
            jfr.invokeLaterBacklog = load.invokeLaterBacklog();
            jfr.maxInputLatencyMillis = load.maxInputLatencyMillis();
            jfr.commit();
        }
        if (load.busyPercent() >= busyWarnPercent
                || load.invokeLaterBacklog() >= backlogWarn
                || load.maxInputLatencyMillis() >= inputLatencyWarnMs) {
            maybeReport("EDT busy " + load.busyPercent() + "% for the last "
                    + load.windowMillis() / 1000 + " s, invokeLater backlog ~"
                    + load.invokeLaterBacklog() + ", max input latency "
                    + load.maxInputLatencyMillis() + " ms");
        }
    }

    private void maybeReport(String header) {
        long now = System.nanoTime();
        long last = lastReportNanos.get();
        if (now - last < ms2ns(REPORT_COOLDOWN_MS) || !lastReportNanos.compareAndSet(last, now)) {
            return;
        }
        String report = buildReport(header);
        LOG.warning(() -> report);
    }

    // ---------------------------------------------------------------- statistics

    private void rotateWindow() {
        previousWindow = currentWindow;
        currentWindow = newWindow();
    }

    private StatsWindow newWindow() {
        return new StatsWindow(System.nanoTime(), edtBlockedMillis());
    }

    /** EDT time blocked on {@code synchronized}, or -1 if unknown. */
    private long edtBlockedMillis() {
        Thread t = edt;
        if (t == null || !threadBean.isThreadContentionMonitoringEnabled()) {
            return -1;
        }
        ThreadInfo info = threadBean.getThreadInfo(t.threadId());
        return info == null ? -1 : info.getBlockedTime();
    }

    private CategoryStats stats(String category) {
        Map<String, CategoryStats> map = currentWindow.stats;
        CategoryStats s = map.get(category);
        if (s == null) {
            String key = map.size() >= MAX_CATEGORIES ? OTHER : category;
            s = map.computeIfAbsent(key, k -> new CategoryStats());
        }
        return s;
    }

    private void recordDispatch(Dispatch d, long elapsedNanos, long cpuNanos) {
        CategoryStats s = stats(d.category);
        s.dispatched.increment();
        if (d.nested) {
            // Contained a nested event loop (modal dialog etc.); its time belongs to the inner events.
            return;
        }
        // Count only the part inside the current window, so busy% can't exceed 100%.
        long inWindow = Math.min(elapsedNanos, System.nanoTime() - currentWindow.startNanos);
        s.totalNanos.add(inWindow);
        if (cpuNanos >= 0) {
            s.cpuNanos.add(Math.min(cpuNanos, inWindow));
        }
        s.maxNanos.accumulateAndGet(elapsedNanos, Math::max);
        if (elapsedNanos >= ms2ns(SLOW_EVENT_MS)) {
            s.slow.increment();
        }
    }

    private void recordInputLatency(AWTEvent event) {
        if (!(event instanceof InputEvent)) {
            return;
        }
        int id = event.getID();
        if (id == MouseEvent.MOUSE_MOVED || id == MouseEvent.MOUSE_ENTERED
                || id == MouseEvent.MOUSE_EXITED) {
            return;
        }
        long when = ((InputEvent) event).getWhen();
        if (when <= 0) {
            return; // synthetic event without a timestamp
        }
        long latency = System.currentTimeMillis() - when;
        if (latency < 0 || latency > 60_000) {
            return; // clock adjustment or bogus timestamp
        }
        StatsWindow w = currentWindow;
        w.inputCount.increment();
        w.inputLatencySum.add(latency);
        w.inputLatencyMax.accumulateAndGet(latency, Math::max);
        if (latency >= INPUT_LATENCY_SLOW_MS) {
            w.inputSlow.increment();
        }
    }

    private String buildReport(String header) {
        StatsWindow prev = previousWindow;
        StatsWindow cur = currentWindow;
        Map<String, Row> merged = new HashMap<>();
        merge(merged, prev.stats);
        if (cur != prev) {
            merge(merged, cur.stats);
        }
        long windowMs = ns2ms(System.nanoTime() - prev.startNanos);

        List<Row> rows = new ArrayList<>(merged.values());
        long busyMs = 0;
        long cpuMs = 0;
        for (Row r : rows) {
            busyMs += ns2ms(r.totalNanos);
            cpuMs += ns2ms(r.cpuNanos);
        }

        StringBuilder sb = new StringBuilder(4096);
        sb.append("[EDT-MONITOR] ").append(header).append(". Last ~").append(windowMs / 1000)
                .append(" s: EDT busy ").append(busyMs).append(" ms (")
                .append(windowMs == 0 ? 0 : busyMs * 100 / windowMs).append("%)\n");

        appendBusyBreakdown(sb, busyMs, cpuMs, prev.edtBlockedMillisAtStart);
        appendInputLatency(sb, prev, cur);

        sb.append("  Top by EDT time:\n");
        rows.sort(Comparator.comparingLong((Row r) -> r.totalNanos).reversed());
        appendRows(sb, rows);

        sb.append("  Top by number posted:\n");
        rows.sort(Comparator.comparingLong((Row r) -> r.posted).reversed());
        appendRows(sb, rows);
        return sb.toString();
    }

    private void appendBusyBreakdown(StringBuilder sb, long busyMs, long cpuMs, long blockedAtStart) {
        if (!cpuPerEvent) {
            sb.append("  Busy breakdown: thread CPU time not available.\n");
            return;
        }
        long blockedNow = edtBlockedMillis();
        long blockedMs = blockedNow >= 0 && blockedAtStart >= 0 ? blockedNow - blockedAtStart : -1;
        long otherMs = Math.max(0, busyMs - cpuMs - Math.max(0, blockedMs));

        sb.append("  Of the busy time: CPU ").append(cpuMs).append(" ms");
        if (blockedMs >= 0) {
            sb.append(", blocked on synchronized ").append(blockedMs).append(" ms");
        }
        sb.append(", other waiting ").append(otherMs)
                .append(" ms (I/O, sleep, ReentrantLock, invokeAndWait ...)");
        if (busyMs > 0 && cpuMs * 2 < busyMs) {
            sb.append("\n    -> EDT is mostly WAITING, not working - look for locks shared with data"
                    + " threads (see CPU ms vs EDT ms per category below)");
        }
        sb.append('\n');
    }

    private static void appendInputLatency(StringBuilder sb, StatsWindow prev, StatsWindow cur) {
        long count = prev.inputCount.sum();
        long sum = prev.inputLatencySum.sum();
        long slow = prev.inputSlow.sum();
        long max = prev.inputLatencyMax.get();
        if (cur != prev) {
            count += cur.inputCount.sum();
            sum += cur.inputLatencySum.sum();
            slow += cur.inputSlow.sum();
            max = Math.max(max, cur.inputLatencyMax.get());
        }
        sb.append("  Input latency: ").append(count).append(" events");
        if (count > 0) {
            sb.append(", avg ").append(sum / count).append(" ms, max ").append(max).append(" ms, ")
                    .append(slow).append(" over ").append(INPUT_LATENCY_SLOW_MS).append(" ms");
        }
        sb.append('\n');
    }

    private static void merge(Map<String, Row> into, Map<String, CategoryStats> window) {
        for (Map.Entry<String, CategoryStats> e : window.entrySet()) {
            CategoryStats s = e.getValue();
            Row r = into.computeIfAbsent(e.getKey(), Row::new);
            r.posted += s.posted.sum();
            r.dispatched += s.dispatched.sum();
            r.slow += s.slow.sum();
            r.totalNanos += s.totalNanos.sum();
            r.cpuNanos += s.cpuNanos.sum();
            r.maxNanos = Math.max(r.maxNanos, s.maxNanos.get());
        }
    }

    private static void appendRows(StringBuilder sb, List<Row> rows) {
        sb.append(String.format("    %8s %7s %7s %7s %6s %7s %8s  %s%n",
                "EDT ms", "CPU ms", "posted", "run", "slow", "max ms", "backlog", "category"));
        int n = Math.min(rows.size(), TOP_N);
        for (int i = 0; i < n; i++) {
            Row r = rows.get(i);
            long backlog = r.posted - r.dispatched;
            sb.append(String.format("    %8d %7d %7d %7d %6d %7d %8s  %s%n",
                    ns2ms(r.totalNanos), ns2ms(r.cpuNanos), r.posted, r.dispatched, r.slow,
                    ns2ms(r.maxNanos), backlog > 0 ? "+" + backlog : "", r.category));
        }
    }

    // ---------------------------------------------------------------- categorisation

    /** {@code invokeLater}: runnable class. Others: event type, id and source class. */
    static String categorize(AWTEvent event) {
        try {
            String params = event.paramString();
            if (event instanceof InvocationEvent) {
                return INVOKE_LATER + runnableName(params);
            }
            int comma = params.indexOf(',');
            String id = comma < 0 ? params : params.substring(0, comma);
            Object source = event.getSource();
            return event.getClass().getSimpleName() + " " + id
                    + (source == null ? "" : " on " + source.getClass().getName());
        } catch (RuntimeException e) {
            return event.getClass().getName();
        }
    }

    private static String runnableName(String params) {
        int i = params.indexOf("runnable=");
        if (i < 0) {
            return "(no runnable)";
        }
        int start = i + "runnable=".length();
        int end = params.indexOf(",notifier=", start);
        if (end < 0) {
            end = params.indexOf(',', start);
        }
        String r = params.substring(start, end < 0 ? params.length() : end);
        int lambda = r.indexOf("$$Lambda");
        if (lambda >= 0) {
            return r.substring(0, lambda) + " (lambda)";
        }
        int at = r.lastIndexOf('@');
        return at > 0 ? r.substring(0, at) : r;
    }

    // ---------------------------------------------------------------- the pushed queue

    private final class MonitoringQueue extends EventQueue {

        @Override
        public void postEvent(AWTEvent event) {
            try {
                stats(categorize(event)).posted.increment();
            } catch (RuntimeException ignored) {
                // never break event posting because of monitoring
            }
            super.postEvent(event);
        }

        @Override
        protected void dispatchEvent(AWTEvent event) {
            edt = Thread.currentThread();
            try {
                recordInputLatency(event);
            } catch (RuntimeException ignored) {
                // never break dispatching because of monitoring
            }
            Dispatch outer = current;
            if (outer != null) {
                outer.nested = true;
            }
            Dispatch d = new Dispatch(categorize(event), System.nanoTime());
            current = d;
            long cpuStart = cpuPerEvent ? threadBean.getCurrentThreadCpuTime() : -1;
            try {
                super.dispatchEvent(event);
            } finally {
                long elapsed = System.nanoTime() - d.startNanos;
                long cpu = cpuStart >= 0 ? threadBean.getCurrentThreadCpuTime() - cpuStart : -1;
                current = outer;
                try {
                    recordDispatch(d, elapsed, cpu);
                } catch (RuntimeException ignored) {
                    // never break dispatching because of monitoring
                }
            }
        }

        void detach() {
            pop();
        }
    }

    // ---------------------------------------------------------------- data holders

    private static final class StatsWindow {
        final Map<String, CategoryStats> stats = new ConcurrentHashMap<>();
        final long startNanos;
        final long edtBlockedMillisAtStart;
        final LongAdder inputCount = new LongAdder();
        final LongAdder inputLatencySum = new LongAdder();
        final LongAdder inputSlow = new LongAdder();
        final AtomicLong inputLatencyMax = new AtomicLong();

        StatsWindow(long startNanos, long edtBlockedMillisAtStart) {
            this.startNanos = startNanos;
            this.edtBlockedMillisAtStart = edtBlockedMillisAtStart;
        }
    }

    private static final class Dispatch {
        final String category;
        final long startNanos;
        boolean nested;

        Dispatch(String category, long startNanos) {
            this.category = category;
            this.startNanos = startNanos;
        }
    }

    private static final class CategoryStats {
        final LongAdder posted = new LongAdder();
        final LongAdder dispatched = new LongAdder();
        final LongAdder slow = new LongAdder();
        final LongAdder totalNanos = new LongAdder();
        final LongAdder cpuNanos = new LongAdder();
        final AtomicLong maxNanos = new AtomicLong();
    }

    private static final class Row {
        final String category;
        long posted;
        long dispatched;
        long slow;
        long totalNanos;
        long cpuNanos;
        long maxNanos;

        Row(String category) {
            this.category = category;
        }
    }

    private static long ms2ns(long ms) {
        return TimeUnit.MILLISECONDS.toNanos(ms);
    }

    private static long ns2ms(long ns) {
        return TimeUnit.NANOSECONDS.toMillis(ns);
    }
}
