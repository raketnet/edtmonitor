package com.example.edtmonitor;

import javax.swing.SwingUtilities;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Set;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.regex.Pattern;

/**
 * Logs uncaught exceptions (EDT included) with stack traces via the default
 * uncaught-exception handler; chains to any previously installed handler.
 */
public class UncaughtExceptionMonitor implements Thread.UncaughtExceptionHandler {

    private static final Logger LOG = Logger.getLogger("edtmonitor");

    /** Strips digits from thread names so pool threads share a signature. */
    private static final Pattern DIGITS = Pattern.compile("\\d+");

    private final ViolationAggregator aggregator;

    private volatile Thread.UncaughtExceptionHandler previousDefaultHandler;
    private volatile boolean installed;

    public UncaughtExceptionMonitor(ViolationAggregator aggregator) {
        this.aggregator = aggregator;
    }

    public synchronized void install() {
        if (installed) {
            return; // a second install would chain to ourselves and recurse forever
        }
        Thread.UncaughtExceptionHandler current = Thread.getDefaultUncaughtExceptionHandler();
        previousDefaultHandler = current == this ? null : current;
        Thread.setDefaultUncaughtExceptionHandler(this);
        installed = true;
    }

    public synchronized void uninstall() {
        if (!installed) {
            return;
        }
        if (Thread.getDefaultUncaughtExceptionHandler() == this) {
            Thread.setDefaultUncaughtExceptionHandler(previousDefaultHandler);
        }
        installed = false;
    }

    @Override
    public void uncaughtException(Thread thread, Throwable throwable) {
        try {
            if (installed) {
                report(throwable, thread);
            }
        } finally {
            // With no previous handler, the aggregator's SEVERE log is the only output.
            Thread.UncaughtExceptionHandler previous = previousDefaultHandler;
            if (previous != null) {
                previous.uncaughtException(thread, throwable);
            }
        }
    }

    private void report(Throwable throwable, Thread thread) {
        try {
            boolean onEdt = SwingUtilities.isEventDispatchThread();
            String location = firstApplicationLocation(throwable);
            String threadKey = onEdt ? "EDT" : DIGITS.matcher(thread.getName()).replaceAll("#");
            String signature = "UNCAUGHT-EXCEPTION [" + threadKey + "]: "
                    + throwable.getClass().getName() + (location.isEmpty() ? "" : " @ " + location);
            aggregator.record(signature, () -> renderThrowable(throwable, thread, onEdt), true);
        } catch (RuntimeException e) {
            LOG.log(Level.SEVERE, "[EDT-MONITOR] Failed to record uncaught exception " + throwable, e);
        }
    }

    /** First application frame anywhere in the cause chain. */
    private static String firstApplicationLocation(Throwable throwable) {
        Set<Throwable> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        for (Throwable t = throwable; t != null && seen.add(t); t = t.getCause()) {
            String location = ApplicationFrames.first(t.getStackTrace());
            if (!location.isEmpty()) {
                return location;
            }
        }
        return "";
    }

    private static String renderThrowable(Throwable throwable, Thread thread, boolean onEdt) {
        StringWriter sw = new StringWriter(1024);
        sw.write("Thread: " + thread.getName() + (onEdt ? " (EDT)\n" : "\n"));
        throwable.printStackTrace(new PrintWriter(sw));
        return sw.toString();
    }
}
