package com.example.edtmonitor;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class EDTViolationDetectorTest {

    @Test
    void directRepaintFromApplicationCodeIsAllowed() {
        StackTraceElement[] stack = {
                frame("java.lang.Thread", "getStackTrace"),
                frame("com.example.edtmonitor.EDTViolationDetector", "addDirtyRegion"),
                frame("javax.swing.JComponent", "repaint"),
                frame("java.awt.Component", "repaint"),
                frame("org.acme.ui.TrackPanel", "onData"),
        };
        assertTrue(EDTViolationDetector.isDirectRepaintCall(stack));
    }

    @Test
    void repaintTriggeredBySwingSetterIsAViolation() {
        StackTraceElement[] stack = {
                frame("java.lang.Thread", "getStackTrace"),
                frame("com.example.edtmonitor.EDTViolationDetector", "addDirtyRegion"),
                frame("javax.swing.JComponent", "repaint"),
                frame("javax.swing.JLabel", "setText"),
                frame("org.acme.ui.TrackPanel", "onData"),
        };
        assertFalse(EDTViolationDetector.isDirectRepaintCall(stack));
    }

    @Test
    void revalidateWithoutRepaintIsAViolation() {
        StackTraceElement[] stack = {
                frame("com.example.edtmonitor.EDTViolationDetector", "addInvalidComponent"),
                frame("javax.swing.JComponent", "revalidate"),
                frame("org.acme.ui.TrackPanel", "onData"),
        };
        assertFalse(EDTViolationDetector.isDirectRepaintCall(stack));
    }

    private static StackTraceElement frame(String cls, String method) {
        return new StackTraceElement(cls, method, null, -1);
    }
}
