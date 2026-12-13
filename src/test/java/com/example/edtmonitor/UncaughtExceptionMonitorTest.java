package com.example.edtmonitor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class UncaughtExceptionMonitorTest {

    private final ViolationAggregator aggregator = new ViolationAggregator();
    private final UncaughtExceptionMonitor monitor = new UncaughtExceptionMonitor(aggregator);
    private final AtomicInteger previousCalls = new AtomicInteger();
    private final Thread.UncaughtExceptionHandler previous = (t, e) -> previousCalls.incrementAndGet();

    private Thread.UncaughtExceptionHandler original;

    @BeforeEach
    void installPrevious() {
        original = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler(previous);
    }

    @AfterEach
    void restore() {
        monitor.uninstall();
        Thread.setDefaultUncaughtExceptionHandler(original);
    }

    @Test
    void recordsAndChainsToPreviousHandler() {
        monitor.install();
        monitor.uncaughtException(new Thread("worker-7"), new IllegalStateException("x"));

        assertEquals(1, previousCalls.get());
        assertTrue(aggregator.hasSignatureContaining("UNCAUGHT-EXCEPTION [worker-#]"));
        assertTrue(aggregator.hasSignatureContaining("IllegalStateException"));
    }

    @Test
    void secondInstallDoesNotChainToItself() {
        monitor.install();
        monitor.install();
        monitor.uncaughtException(new Thread("t"), new RuntimeException());

        // Would be a StackOverflowError if the second install had chained to itself.
        assertEquals(1, previousCalls.get());
    }

    @Test
    void uninstallRestoresPreviousHandler() {
        monitor.install();
        assertSame(monitor, Thread.getDefaultUncaughtExceptionHandler());

        monitor.uninstall();
        assertSame(previous, Thread.getDefaultUncaughtExceptionHandler());
    }

    @Test
    void threadNamesWithNumbersShareOneSignature() {
        monitor.install();
        // Same throw site, so only the thread name differs between the two.
        for (String name : new String[] {"pool-3-thread-1", "pool-3-thread-17"}) {
            monitor.uncaughtException(new Thread(name), new IllegalStateException());
        }

        assertEquals(1, aggregator.getUniqueSignatureCount());
    }
}
