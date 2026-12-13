package com.example.edtmonitor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class ApplicationFramesTest {

    @Test
    void returnsFirstFrameOutsideJdkAndMonitor() {
        StackTraceElement[] stack = {
                frame("java.lang.Thread", "getStackTrace"),
                frame("com.example.edtmonitor.EDTViolationDetector", "addDirtyRegion"),
                frame("javax.swing.JComponent", "repaint"),
                frame("org.acme.ui.TrackPanel", "update", 42),
                frame("org.acme.ui.Main", "main", 7),
        };
        assertEquals("org.acme.ui.TrackPanel.update:42", ApplicationFrames.first(stack));
    }

    @Test
    void returnsEmptyWhenOnlyJdkFrames() {
        StackTraceElement[] stack = {
                frame("java.lang.Thread", "run"),
                frame("jdk.internal.misc.Unsafe", "park"),
                frame("sun.awt.SunToolkit", "postEvent"),
        };
        assertEquals("", ApplicationFrames.first(stack));
    }

    @Test
    void rendersOneLinePerFrame() {
        String rendered = ApplicationFrames.render(new StackTraceElement[] {
                frame("a.B", "c", 1), frame("d.E", "f", 2)});
        assertEquals(2, rendered.lines().count());
        assertTrue(rendered.startsWith("    at a.B.c("));
    }

    private static StackTraceElement frame(String cls, String method) {
        return frame(cls, method, 1);
    }

    private static StackTraceElement frame(String cls, String method, int line) {
        return new StackTraceElement(cls, method, cls.substring(cls.lastIndexOf('.') + 1) + ".java", line);
    }
}
