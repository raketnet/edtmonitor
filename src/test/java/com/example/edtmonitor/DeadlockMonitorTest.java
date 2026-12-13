package com.example.edtmonitor;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import org.junit.jupiter.api.Test;

class DeadlockMonitorTest {

    @Test
    void signatureDoesNotDependOnReportOrder() {
        assertEquals(DeadlockMonitor.signature(List.of("worker-1", "data-feed")),
                DeadlockMonitor.signature(List.of("data-feed", "worker-1")));
    }

    @Test
    void signatureListsSortedThreadNames() {
        assertEquals("DEADLOCK between [a;b;c]", DeadlockMonitor.signature(List.of("c", "a", "b")));
    }
}
