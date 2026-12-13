package com.example.edtmonitor;

import java.awt.Dialog;
import java.awt.Frame;
import java.awt.Window;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.TimeUnit;
import javax.swing.JComponent;
import javax.swing.RepaintManager;
import javax.swing.SwingUtilities;

/**
 * Detects Swing calls from off the EDT, repaint storms, and slow paint and layout cycles, via the
 * RepaintManager hook.
 * <p>
 * While installed, this manager IS the current RepaintManager (the previously installed manager
 * is kept by DefaultEDTMonitor and restored on stop()). Forwarding calls to the previous
 * manager's public methods would be wrong: Swing only drains the *current* manager's queues, so
 * work added to the previous manager would never be processed.
 */
public class EDTViolationDetector extends RepaintManager {

    private static final long SLOW_PAINT_MS = 50;
    private static final long SLOW_LAYOUT_MS = 30;
    /** A dirty region covering this share of a component counts as a full repaint. */
    private static final int FULL_REPAINT_PERCENT = 90;
    /** Full repaints of smaller components are not worth flagging. */
    private static final long FULL_REPAINT_MIN_AREA = 200_000;
    private static final int MAX_TRACKED_PER_CYCLE = 2_000;
    private static final int TOP_N = 5;

    private final ViolationAggregator aggregator;
    private final int repaintStormThreshold;

    private final Map<JComponent, BucketCounter> repaintCounts = Collections.synchronizedMap(new WeakHashMap<>());

    private final Object cycleLock = new Object();
    private Map<JComponent, CycleStats> dirtyThisCycle = new IdentityHashMap<>();
    private Map<JComponent, CycleStats> invalidThisCycle = new IdentityHashMap<>();

    private static final class BucketCounter {
        long bucketStartSecond = -1;
        int count = 0;
        boolean warnedThisBucket = false;
    }

    /** What one component asked for since the last paint or layout cycle. */
    private static final class CycleStats {
        int calls;
        long area;
        int fullRepaints;
    }

    public EDTViolationDetector(ViolationAggregator aggregator, int repaintStormThreshold) {
        this.aggregator = aggregator;
        this.repaintStormThreshold = repaintStormThreshold;
    }

    // ---------------------------------------------------------------- hooks

    @Override
    public synchronized void addInvalidComponent(JComponent component) {
        checkThreadViolation(component, "addInvalidComponent (revalidate)");
        trackInvalid(component);
        super.addInvalidComponent(component);
    }

    @Override
    public void addDirtyRegion(JComponent component, int x, int y, int w, int h) {
        checkRepaintStorm(component);
        checkThreadViolation(component, "addDirtyRegion (repaint)");
        trackDirty(component, w, h);
        super.addDirtyRegion(component, x, y, w, h);
    }

    @Override
    public void validateInvalidComponents() {
        Map<JComponent, CycleStats> invalid = drainInvalid();
        EdtJfrEvents.PaintCycle jfr = new EdtJfrEvents.PaintCycle();
        jfr.begin();
        long start = System.nanoTime();
        try {
            super.validateInvalidComponents();
        } finally {
            long ms = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
            commitJfr(jfr, "Layout", invalid);
            if (ms >= SLOW_LAYOUT_MS) {
                reportSlowCycle("SLOW-LAYOUT (>" + SLOW_LAYOUT_MS + "ms)", "Layout", ms, invalid);
            }
        }
    }

    @Override
    public void paintDirtyRegions() {
        Map<JComponent, CycleStats> dirty = drainDirty();
        EdtJfrEvents.PaintCycle jfr = new EdtJfrEvents.PaintCycle();
        jfr.begin();
        long start = System.nanoTime();
        try {
            super.paintDirtyRegions();
        } finally {
            long ms = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
            commitJfr(jfr, "Paint", dirty);
            if (ms >= SLOW_PAINT_MS) {
                reportSlowCycle("SLOW-PAINT (>" + SLOW_PAINT_MS + "ms)", "Paint", ms, dirty);
            }
        }
    }

    // ---------------------------------------------------------------- slow paint / layout

    private void trackDirty(JComponent component, int w, int h) {
        if (component == null || w <= 0 || h <= 0) {
            return;
        }
        long area = (long) w * h;
        long componentArea = (long) component.getWidth() * component.getHeight();
        boolean full = componentArea >= FULL_REPAINT_MIN_AREA
                && area * 100 >= componentArea * FULL_REPAINT_PERCENT;
        synchronized (cycleLock) {
            CycleStats s = statsFor(dirtyThisCycle, component);
            if (s != null) {
                s.calls++;
                s.area += area;
                if (full) {
                    s.fullRepaints++;
                }
            }
        }
    }

    private void trackInvalid(JComponent component) {
        if (component == null) {
            return;
        }
        synchronized (cycleLock) {
            CycleStats s = statsFor(invalidThisCycle, component);
            if (s != null) {
                s.calls++;
            }
        }
    }

    private static CycleStats statsFor(Map<JComponent, CycleStats> map, JComponent component) {
        CycleStats s = map.get(component);
        if (s == null && map.size() < MAX_TRACKED_PER_CYCLE) {
            s = new CycleStats();
            map.put(component, s);
        }
        return s;
    }

    private Map<JComponent, CycleStats> drainDirty() {
        synchronized (cycleLock) {
            Map<JComponent, CycleStats> m = dirtyThisCycle;
            dirtyThisCycle = new IdentityHashMap<>();
            return m;
        }
    }

    private Map<JComponent, CycleStats> drainInvalid() {
        synchronized (cycleLock) {
            Map<JComponent, CycleStats> m = invalidThisCycle;
            invalidThisCycle = new IdentityHashMap<>();
            return m;
        }
    }

    private static void commitJfr(EdtJfrEvents.PaintCycle jfr, String kind,
            Map<JComponent, CycleStats> requests) {
        jfr.end();
        if (!jfr.shouldCommit()) {
            return; // no recording, or shorter than the event's threshold
        }
        jfr.kind = kind;
        jfr.componentCount = requests.size();
        JComponent top = null;
        long topWeight = -1;
        for (Map.Entry<JComponent, CycleStats> e : requests.entrySet()) {
            long w = weight(e.getValue());
            if (w > topWeight) {
                topWeight = w;
                top = e.getKey();
            }
        }
        jfr.topComponent = top == null ? "" : top.getClass().getName();
        jfr.commit();
    }

    /** Runs on the EDT, right after the slow cycle. */
    private void reportSlowCycle(String prefix, String what, long ms,
            Map<JComponent, CycleStats> requests) {
        List<Map.Entry<JComponent, CycleStats>> top = new ArrayList<>(requests.entrySet());
        top.sort((a, b) -> Long.compare(weight(b.getValue()), weight(a.getValue())));
        if (top.size() > TOP_N) {
            top = new ArrayList<>(top.subList(0, TOP_N));
        }

        String signature = prefix + " "
                + (top.isEmpty() ? "[system/expose]" : top.get(0).getKey().getClass().getSimpleName());

        List<Map.Entry<JComponent, CycleStats>> rows = top;
        int total = requests.size();
        aggregator.record(signature, () -> {
            StringBuilder sb = new StringBuilder(1024);
            sb.append(what).append(" cycle took ").append(ms).append(" ms. ")
                    .append(total).append(" component(s) requested it; top ").append(rows.size())
                    .append(":\n");
            sb.append(String.format("    %10s %6s %5s  %s%n", "area px", "calls", "full", "component"));
            for (Map.Entry<JComponent, CycleStats> e : rows) {
                CycleStats s = e.getValue();
                sb.append(String.format("    %10d %6d %5d  %s%n",
                        s.area, s.calls, s.fullRepaints, describe(e.getKey())));
            }
            return sb.toString();
        });
    }

    /** Paint: by area. Layout: by revalidate count (area is 0). */
    private static long weight(CycleStats s) {
        return s.area > 0 ? s.area : s.calls;
    }

    private static String describe(JComponent c) {
        StringBuilder sb = new StringBuilder(c.getClass().getName());
        if (c.getName() != null) {
            sb.append(" '").append(c.getName()).append('\'');
        }
        sb.append(' ').append(c.getWidth()).append('x').append(c.getHeight());
        Window w = SwingUtilities.getWindowAncestor(c);
        if (w != null) {
            String title = w instanceof Frame ? ((Frame) w).getTitle()
                    : w instanceof Dialog ? ((Dialog) w).getTitle() : null;
            sb.append(" in ").append(w.getClass().getSimpleName());
            if (title != null && !title.isEmpty()) {
                sb.append(" \"").append(title).append('"');
            }
        }
        return sb.toString();
    }

    // ---------------------------------------------------------------- repaint storms

    private void checkRepaintStorm(JComponent component) {
        if (component == null) {
            return;
        }
        long nowSecond = System.currentTimeMillis() / 1000L;
        BucketCounter counter = repaintCounts.computeIfAbsent(component, c -> new BucketCounter());

        boolean shouldReport = false;
        synchronized (counter) {
            if (counter.bucketStartSecond != nowSecond) {
                counter.bucketStartSecond = nowSecond;
                counter.count = 0;
                counter.warnedThisBucket = false;
            }
            counter.count++;
            if (counter.count == repaintStormThreshold && !counter.warnedThisBucket) {
                counter.warnedThisBucket = true;
                shouldReport = true;
            }
        }

        if (shouldReport) {
            // Captured on the offending thread, so the caller stack shows who is hammering repaint().
            StackTraceElement[] callerStack = Thread.currentThread().getStackTrace();
            String callSite = ApplicationFrames.first(callerStack);
            String signature = "REPAINT-STORM: " + component.getClass().getSimpleName()
                    + (callSite.isEmpty() ? "" : " @ " + callSite);
            String detail = "Component '" + component.getName() + "' (" + component.getClass().getName()
                    + ") received over " + repaintStormThreshold + " repaint calls within one second.\n"
                    + "Caller stack:\n" + ApplicationFrames.render(callerStack);
            aggregator.record(signature, () -> detail);
        }
    }

    // ---------------------------------------------------------------- thread violations

    private void checkThreadViolation(JComponent component, String operation) {
        if (SwingUtilities.isEventDispatchThread()) {
            return;
        }
        if (component == null || !component.isShowing()) {
            return;
        }

        StackTraceElement[] stack = Thread.currentThread().getStackTrace();
        if (isDirectRepaintCall(stack)) {
            return; // repaint() is documented as safe from any thread
        }
        String signature = buildSignature(component, stack);
        aggregator.record(signature, () -> buildDetail(component, operation, stack));
    }

    /**
     * True if repaint() was called directly by application code (allowed off the EDT), rather than
     * by a Swing setter such as setText() (a real violation).
     */
    static boolean isDirectRepaintCall(StackTraceElement[] stack) {
        boolean repaint = false;
        boolean fromSwing = false;
        for (StackTraceElement frame : stack) {
            String cls = frame.getClassName();
            if (repaint && cls.startsWith("javax.swing.") && !cls.startsWith("javax.swing.SwingWorker")) {
                fromSwing = true;
            }
            if ("repaint".equals(frame.getMethodName())) {
                repaint = true;
                fromSwing = false;
            }
        }
        return repaint && !fromSwing;
    }

    private String buildSignature(JComponent component, StackTraceElement[] stack) {
        String callSite = ApplicationFrames.first(stack);
        return component.getClass().getSimpleName() + " @ " + (callSite.isEmpty() ? "unknown" : callSite);
    }

    private String buildDetail(JComponent component, String operation, StackTraceElement[] stack) {
        StringBuilder sb = new StringBuilder();
        sb.append("Operation: ").append(operation).append("\n");
        sb.append("Component: ").append(component.getClass().getName())
                .append(" (name=").append(component.getName()).append(")\n");
        sb.append("Thread: ").append(Thread.currentThread().getName()).append("\n");
        sb.append("Stack:\n").append(ApplicationFrames.render(stack));
        return sb.toString();
    }
}
