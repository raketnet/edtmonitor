package com.example.edtmonitor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import javax.swing.RepaintManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class DefaultEDTMonitorTest {

    private final DefaultEDTMonitor first = new DefaultEDTMonitor();
    private final DefaultEDTMonitor second = new DefaultEDTMonitor();

    private RepaintManager originalRepaintManager;
    private Thread.UncaughtExceptionHandler originalHandler;

    @BeforeEach
    void enable() {
        originalRepaintManager = RepaintManager.currentManager(null);
        originalHandler = Thread.getDefaultUncaughtExceptionHandler();
        System.setProperty("edtmonitor.enabled", "true");
    }

    @AfterEach
    void cleanUp() {
        first.stop();
        second.stop();
        System.clearProperty("edtmonitor.enabled");
        System.clearProperty("edtmonitor.queueMonitor");
        System.clearProperty("edtmonitor.hangCheckIntervalMs");
        System.clearProperty("edtmonitor.hangCheckIntervalSec");
    }

    @Test
    void hangCheckIntervalPrefersMillisAndFallsBackToSeconds() {
        assertEquals(500L, DefaultEDTMonitor.hangCheckIntervalMillis());

        System.setProperty("edtmonitor.hangCheckIntervalSec", "2");
        assertEquals(2000L, DefaultEDTMonitor.hangCheckIntervalMillis());

        System.setProperty("edtmonitor.hangCheckIntervalMs", "250");
        assertEquals(250L, DefaultEDTMonitor.hangCheckIntervalMillis());
    }

    @Test
    void doesNothingUnlessEnabled() {
        System.clearProperty("edtmonitor.enabled");
        first.start();

        assertFalse(first.isRunning());
        assertSame(originalRepaintManager, RepaintManager.currentManager(null));
    }

    @Test
    void installsHooksAndRestoresThemOnStop() {
        first.start();
        assertTrue(first.isRunning());
        assertInstanceOf(EDTViolationDetector.class, RepaintManager.currentManager(null));
        assertInstanceOf(UncaughtExceptionMonitor.class, Thread.getDefaultUncaughtExceptionHandler());
        assertNotNull(first.edtQueueSnapshot());

        first.stop();
        assertFalse(first.isRunning());
        assertSame(originalRepaintManager, RepaintManager.currentManager(null));
        assertSame(originalHandler, Thread.getDefaultUncaughtExceptionHandler());
        assertNull(first.edtQueueSnapshot());
    }

    @Test
    void secondInstanceCannotStartWhileFirstRuns() {
        first.start();
        second.start();

        assertTrue(first.isRunning());
        assertFalse(second.isRunning());
    }

    @Test
    void stoppingAnInstanceThatNeverStartedLeavesTheRunningOneAlone() {
        first.start();
        second.stop();

        assertTrue(first.isRunning());
        assertInstanceOf(EDTViolationDetector.class, RepaintManager.currentManager(null));
    }

    @Test
    void canRestartAfterStop() {
        first.start();
        first.stop();
        second.start();

        assertTrue(second.isRunning());
    }

    @Test
    void queueSnapshotIsAvailableThroughTheInterface() {
        EDTMonitor monitor = first;
        assertNull(monitor.edtQueueSnapshot());

        monitor.start();
        assertNotNull(monitor.edtQueueSnapshot());
    }

    @Test
    void queueMonitorCanBeDisabled() {
        System.setProperty("edtmonitor.queueMonitor", "false");
        first.start();

        assertTrue(first.isRunning());
        assertNull(first.edtQueueSnapshot());
    }
}
