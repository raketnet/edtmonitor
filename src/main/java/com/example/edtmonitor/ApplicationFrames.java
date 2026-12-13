package com.example.edtmonitor;

import java.util.Set;

/** Finds and renders application stack frames, skipping JDK and monitor frames. */
final class ApplicationFrames {

    private static final String[] JDK_PREFIXES = {"java.", "javax.", "jdk.", "sun.", "com.sun."};

    private static final String PACKAGE = "com.example.edtmonitor.";

    /**
     * The monitor's own classes. Listed by name rather than skipping the whole package, so
     * application or test code in this package still counts. ApplicationFramesTest checks that
     * every class in the package is listed.
     */
    static final Set<String> MONITOR_CLASSES = Set.of(
            "ApplicationFrames", "DeadlockMonitor", "DefaultEDTMonitor", "EDTHangMonitor",
            "EDTMonitor", "EDTViolationDetector", "EdtJfrEvents", "EdtMonitorJmx", "EdtMonitorMXBean",
            "EdtQueueMonitor", "FontMonitor",
            "LayoutScalingMonitor", "PLAFMonitor", "ThreadMonitor", "UncaughtExceptionMonitor",
            "ViolationAggregator", "ViolationListener", "WindowMonitor");

    private ApplicationFrames() {
    }

    /** {@code class.method:line} of the first application frame, or "" if there is none. */
    static String first(StackTraceElement[] stack) {
        for (StackTraceElement frame : stack) {
            if (isApplicationFrame(frame.getClassName())) {
                return frame.getClassName() + "." + frame.getMethodName() + ":" + frame.getLineNumber();
            }
        }
        return "";
    }

    static String render(StackTraceElement[] stack) {
        StringBuilder sb = new StringBuilder(stack.length * 64);
        for (StackTraceElement frame : stack) {
            sb.append("    at ").append(frame).append('\n');
        }
        return sb.toString();
    }

    static boolean isApplicationFrame(String className) {
        for (String prefix : JDK_PREFIXES) {
            if (className.startsWith(prefix)) {
                return false;
            }
        }
        if (className.startsWith(PACKAGE)) {
            String simple = className.substring(PACKAGE.length());
            int nested = simple.indexOf('$');
            return !MONITOR_CLASSES.contains(nested < 0 ? simple : simple.substring(0, nested));
        }
        return true;
    }
}
