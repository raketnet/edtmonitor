package com.example.edtmonitor;

import javax.swing.JComponent;
import javax.swing.RepaintManager;
import javax.swing.SwingUtilities;
import java.util.Collections;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.logging.Level;
import java.util.logging.Logger;

/** Detects Swing calls from off the EDT and repaint storms, via the RepaintManager hook. Chains to any previous custom RepaintManager. */
public class EDTViolationDetector extends RepaintManager {

    private static final Logger LOG = Logger.getLogger("edtmonitor");
    private static final int DEFAULT_REPAINT_STORM_THRESHOLD = 100;

    private final ViolationAggregator aggregator;
    private final int repaintStormThreshold;
    private final RepaintManager previousManager;

    private final Map<JComponent, BucketCounter> repaintCounts = Collections.synchronizedMap(new WeakHashMap<>());

    private static final class BucketCounter {
        long bucketStartSecond = -1;
        int count = 0;
        boolean warnedThisBucket = false;
    }

    public EDTViolationDetector(ViolationAggregator aggregator, RepaintManager previousManager) {
        this.aggregator = aggregator;
        this.repaintStormThreshold = Integer.getInteger(
                "edtmonitor.repaintStormThresholdPerSecond", DEFAULT_REPAINT_STORM_THRESHOLD);
        this.previousManager = (previousManager != null && previousManager.getClass() != RepaintManager.class)
                ? previousManager
                : null;
    }

    @Override
    public synchronized void addInvalidComponent(JComponent component) {
        checkThreadViolation(component, "addInvalidComponent (revalidate)");
        super.addInvalidComponent(component);
        forwardToPrevious(() -> previousManager.addInvalidComponent(component));
    }

    @Override
    public void addDirtyRegion(JComponent component, int x, int y, int w, int h) {
        checkRepaintStorm(component);
        checkThreadViolation(component, "addDirtyRegion (repaint)");
        super.addDirtyRegion(component, x, y, w, h);
        forwardToPrevious(() -> previousManager.addDirtyRegion(component, x, y, w, h));
    }

    private void forwardToPrevious(Runnable call) {
        if (previousManager == null) {
            return;
        }
        try {
            call.run();
        } catch (RuntimeException e) {
            LOG.log(Level.WARNING, "[EDT-MONITOR] Previously installed RepaintManager threw while being forwarded to", e);
        }
    }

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
            String signature = "REPAINT-STORM: " + component.getClass().getSimpleName();
            String detail = "Component '" + component.getName() + "' (" + component.getClass().getName()
                    + ") received over " + repaintStormThreshold + " repaint calls within one second.";
            aggregator.record(signature, () -> detail);
        }
    }

    private void checkThreadViolation(JComponent component, String operation) {
        if (SwingUtilities.isEventDispatchThread()) {
            return;
        }
        if (component == null || !component.isShowing()) {
            return;
        }

        StackTraceElement[] stack = Thread.currentThread().getStackTrace();
        String signature = buildSignature(component, stack);
        aggregator.record(signature, () -> buildDetail(component, operation, stack));
    }

    private String buildSignature(JComponent component, StackTraceElement[] stack) {
        String callSite = "unknown";
        for (StackTraceElement frame : stack) {
            String cn = frame.getClassName();
            if (!cn.startsWith("java.") && !cn.startsWith("javax.swing.")
                    && !cn.startsWith("sun.") && !cn.startsWith("com.example.edtmonitor")) {
                callSite = cn + "." + frame.getMethodName() + ":" + frame.getLineNumber();
                break;
            }
        }
        return component.getClass().getSimpleName() + " @ " + callSite;
    }

    private String buildDetail(JComponent component, String operation, StackTraceElement[] stack) {
        StringBuilder sb = new StringBuilder();
        sb.append("Operation: ").append(operation).append("\n");
        sb.append("Component: ").append(component.getClass().getName())
                .append(" (name=").append(component.getName()).append(")\n");
        sb.append("Thread: ").append(Thread.currentThread().getName()).append("\n");
        sb.append("Stack:\n");
        for (StackTraceElement frame : stack) {
            sb.append("    at ").append(frame).append("\n");
        }
        return sb.toString();
    }
}
