package com.example.edtmonitor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;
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

    @Test
    void skipsMonitorClassesIncludingNestedOnes() {
        assertFalse(ApplicationFrames.isApplicationFrame("com.example.edtmonitor.EdtQueueMonitor"));
        assertFalse(ApplicationFrames.isApplicationFrame(
                "com.example.edtmonitor.EdtQueueMonitor$MonitoringQueue"));
    }

    @Test
    void countsOtherClassesInTheSamePackage() {
        assertTrue(ApplicationFrames.isApplicationFrame("com.example.edtmonitor.ViolationTriggerTest"));
        assertTrue(ApplicationFrames.isApplicationFrame("com.example.edtmonitor.MyAppScreen$1"));
    }

    /** Fails if a new monitor class is added without being listed in MONITOR_CLASSES. */
    @Test
    void everyMainClassInThePackageIsListed() throws IOException, URISyntaxException {
        Path dir = Path.of(ApplicationFrames.class.getProtectionDomain().getCodeSource()
                .getLocation().toURI()).resolve("com/example/edtmonitor");
        List<String> unlisted;
        try (Stream<Path> files = Files.list(dir)) {
            unlisted = files.map(f -> f.getFileName().toString())
                    .filter(n -> n.endsWith(".class") && !n.contains("$"))
                    .map(n -> n.substring(0, n.length() - ".class".length()))
                    .filter(n -> !ApplicationFrames.MONITOR_CLASSES.contains(n))
                    .toList();
        }
        assertEquals(List.of(), unlisted);
    }

    private static StackTraceElement frame(String cls, String method) {
        return frame(cls, method, 1);
    }

    private static StackTraceElement frame(String cls, String method, int line) {
        return new StackTraceElement(cls, method, cls.substring(cls.lastIndexOf('.') + 1) + ".java", line);
    }
}
