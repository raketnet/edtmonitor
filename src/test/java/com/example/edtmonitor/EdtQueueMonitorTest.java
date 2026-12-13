package com.example.edtmonitor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Toolkit;
import java.awt.event.ComponentEvent;
import java.awt.event.InvocationEvent;
import javax.swing.JPanel;
import org.junit.jupiter.api.Test;

class EdtQueueMonitorTest {

    private static final Object SOURCE = Toolkit.getDefaultToolkit();

    @Test
    void groupsLambdasByEnclosingClass() {
        Runnable lambda = () -> { };
        String category = EdtQueueMonitor.categorize(new InvocationEvent(SOURCE, lambda));
        assertEquals("invokeLater " + EdtQueueMonitorTest.class.getName() + " (lambda)", category);
    }

    @Test
    void usesRunnableClassForNamedAndAnonymousClasses() {
        assertEquals("invokeLater " + NamedTask.class.getName(),
                EdtQueueMonitor.categorize(new InvocationEvent(SOURCE, new NamedTask())));

        Runnable anonymous = new Runnable() {
            @Override
            public void run() {
            }
        };
        assertEquals("invokeLater " + anonymous.getClass().getName(),
                EdtQueueMonitor.categorize(new InvocationEvent(SOURCE, anonymous)));
    }

    @Test
    void keepsCustomToStringContainingCommas() {
        Runnable custom = new Runnable() {
            @Override
            public void run() {
            }

            @Override
            public String toString() {
                return "TrackUpdate[a,b,c]";
            }
        };
        assertEquals("invokeLater TrackUpdate[a,b,c]",
                EdtQueueMonitor.categorize(new InvocationEvent(SOURCE, custom)));
    }

    @Test
    void survivesThrowingToString() {
        Runnable broken = new Runnable() {
            @Override
            public void run() {
            }

            @Override
            public String toString() {
                throw new IllegalStateException("boom");
            }
        };
        assertEquals(InvocationEvent.class.getName(),
                EdtQueueMonitor.categorize(new InvocationEvent(SOURCE, broken)));
    }

    @Test
    void otherEventsUseTypeIdAndSource() {
        String category = EdtQueueMonitor.categorize(
                new ComponentEvent(new JPanel(), ComponentEvent.COMPONENT_RESIZED));
        assertTrue(category.startsWith("ComponentEvent COMPONENT_RESIZED"), category);
        assertTrue(category.endsWith(" on javax.swing.JPanel"), category);
    }

    @Test
    void snapshotWorksWithoutInstall() {
        String report = new EdtQueueMonitor().snapshot();
        assertTrue(report.contains("EDT snapshot"), report);
    }

    private static final class NamedTask implements Runnable {
        @Override
        public void run() {
        }
    }
}
