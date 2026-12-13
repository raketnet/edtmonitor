package com.example.edtmonitor;

/** Finds and renders application stack frames, skipping JDK and monitor frames. */
final class ApplicationFrames {

    private static final String[] SKIPPED_PREFIXES = {
            "java.", "javax.", "jdk.", "sun.", "com.sun.", "com.example.edtmonitor."
    };

    private ApplicationFrames() {
    }

    /** {@code class.method:line} of the first application frame, or "" if there is none. */
    static String first(StackTraceElement[] stack) {
        for (StackTraceElement frame : stack) {
            if (isApplicationFrame(frame)) {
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

    private static boolean isApplicationFrame(StackTraceElement frame) {
        String cls = frame.getClassName();
        for (String prefix : SKIPPED_PREFIXES) {
            if (cls.startsWith(prefix)) {
                return false;
            }
        }
        return true;
    }
}
