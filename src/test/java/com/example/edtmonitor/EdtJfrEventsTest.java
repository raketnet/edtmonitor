package com.example.edtmonitor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import javax.swing.SwingUtilities;
import jdk.jfr.Recording;
import jdk.jfr.consumer.RecordedEvent;
import jdk.jfr.consumer.RecordingFile;
import org.junit.jupiter.api.Test;

class EdtJfrEventsTest {

    @Test
    void violationsAreRecorded() throws Exception {
        List<RecordedEvent> events = record("edtmonitor.Violation", () -> {
            ViolationAggregator aggregator = new ViolationAggregator();
            aggregator.record("JFR-TEST-SIG", () -> "d", true);
            aggregator.record("JFR-TEST-SIG", () -> "d", true);
        });

        List<RecordedEvent> ours = events.stream()
                .filter(e -> "JFR-TEST-SIG".equals(e.getString("signature")))
                .toList();
        assertEquals(2, ours.size());
        assertEquals(2, ours.get(1).getLong("occurrence"));
        assertTrue(ours.get(0).getBoolean("severe"));
    }

    @Test
    void hangsAreRecordedWithTheirDuration() throws Exception {
        List<RecordedEvent> events = record("edtmonitor.Hang", () -> {
            EDTHangMonitor monitor = new EDTHangMonitor(new ViolationAggregator(), 100);
            monitor.start(50);
            try {
                Thread.sleep(200); // let a few pings through first
                SwingUtilities.invokeAndWait(() -> sleep(400));
                Thread.sleep(300);
            } finally {
                monitor.shutdown();
            }
        });

        assertFalse(events.isEmpty(), "no hang event recorded");
        assertTrue(events.stream().anyMatch(e -> e.getDuration().compareTo(Duration.ofMillis(300)) >= 0),
                "expected a hang of at least 300 ms");
    }

    private static List<RecordedEvent> record(String eventName, ThrowingRunnable action) throws Exception {
        Path file = Files.createTempFile("edtmonitor", ".jfr");
        try (Recording recording = new Recording()) {
            recording.enable(eventName).withThreshold(Duration.ZERO);
            recording.start();
            action.run();
            recording.stop();
            recording.dump(file);
            return RecordingFile.readAllEvents(file).stream()
                    .filter(e -> e.getEventType().getName().equals(eventName))
                    .toList();
        } finally {
            Files.deleteIfExists(file);
        }
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    @FunctionalInterface
    private interface ThrowingRunnable {
        void run() throws Exception;
    }
}
