package com.example.edtmonitor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Level;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class ViolationAggregatorTest {

    private static final String PREFIX = "[EDT-MONITOR] ";

    private final LogCapture log = new LogCapture();
    private final ViolationAggregator aggregator = new ViolationAggregator();

    @AfterEach
    void detach() {
        log.close();
    }

    @Test
    void countsOccurrencesOfSameSignature() {
        for (int i = 0; i < 5; i++) {
            aggregator.record("SIG-A", () -> "detail-A");
        }
        assertEquals(1, aggregator.getUniqueSignatureCount());
        assertEquals(5, log.count(Level.WARNING, PREFIX + "SIG-A"));
    }

    @Test
    void buildsDetailOnlyForFirstThreeOccurrences() {
        AtomicInteger detailCalls = new AtomicInteger();
        for (int i = 0; i < 10; i++) {
            aggregator.record("SIG-B", () -> {
                detailCalls.incrementAndGet();
                return "DETAIL-B";
            });
        }
        assertEquals(3, detailCalls.get());
        assertEquals(3, log.count(Level.WARNING, "DETAIL-B"));
        assertEquals(10, log.count(Level.WARNING, PREFIX + "SIG-B"));
    }

    @Test
    void severeRecordsLogAtSevere() {
        aggregator.record("SIG-S", () -> "d", true);
        assertEquals(1, log.count(Level.SEVERE, PREFIX + "SIG-S"));
        assertEquals(0, log.count(Level.WARNING, PREFIX + "SIG-S"));
    }

    @Test
    void notifiesListenersOnlyForDetailedSamples() {
        AtomicInteger notified = new AtomicInteger();
        aggregator.addListener((signature, detail, count) -> notified.incrementAndGet());
        for (int i = 0; i < 5; i++) {
            aggregator.record("SIG-L", () -> "d");
        }
        assertEquals(3, notified.get());
    }

    @Test
    void failingListenerDoesNotBreakRecording() {
        aggregator.addListener((signature, detail, count) -> {
            throw new IllegalStateException("boom");
        });
        aggregator.record("SIG-F", () -> "d");
        assertTrue(aggregator.hasSignatureContaining("SIG-F"));
    }

    @Test
    void stopsTrackingAtCapAndLogsOverflowOnce() {
        fillToCap();
        assertFalse(aggregator.isOverflowed());

        aggregator.record("SIG-500", () -> "d");
        aggregator.record("SIG-501", () -> "d");

        assertTrue(aggregator.isOverflowed());
        assertEquals(500, aggregator.getUniqueSignatureCount());
        assertEquals(1, log.count(Level.SEVERE, "OVERFLOW"));
    }

    @Test
    void rateLimitsUntrackedSignaturesAfterOverflow() {
        fillToCap();
        for (int i = 0; i < 100; i++) {
            aggregator.record("UNTRACKED-SIG", () -> "d");
        }
        // Occurrences 1 and 100 are logged; 2..99 are suppressed.
        assertEquals(2, log.count(Level.WARNING, "untracked, signature cap reached"));
    }

    @Test
    void existingSignaturesStillCountAfterOverflow() {
        fillToCap();
        aggregator.record("SIG-0", () -> "d");
        assertEquals(2, log.count(Level.WARNING, PREFIX + "SIG-0 "));
    }

    private void fillToCap() {
        for (int i = 0; i < 500; i++) {
            aggregator.record("SIG-" + i, () -> "d");
        }
    }
}
