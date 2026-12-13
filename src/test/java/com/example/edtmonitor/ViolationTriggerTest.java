package com.example.edtmonitor;

import javax.swing.JComponent;
import javax.swing.JDialog;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.SwingUtilities;
import javax.swing.UIManager;
import java.awt.GraphicsEnvironment;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArraySet;

/** Triggers every violation category and verifies each was detected. Plain main(), no JUnit dependency. */
public class ViolationTriggerTest {

    private static final Set<String> capturedSignatures = new CopyOnWriteArraySet<>();
    private static final long MAX_WAIT_MILLIS = 20_000;
    private static final long POLL_INTERVAL_MILLIS = 300;

    public static void main(String[] args) throws Exception {
        configureAggressiveThresholds();

        EDTMonitor monitor = new DefaultEDTMonitor();
        monitor.start();
        if (!monitor.isRunning()) {
            System.err.println("EDT-monitor did not start.");
            System.exit(1);
        }
        monitor.addViolationListener((signature, detail, occurrenceCount) -> capturedSignatures.add(signature));

        boolean headless = GraphicsEnvironment.isHeadless();
        if (headless) {
            System.out.println("Running headless - EDT violation, layout, and window-stuck checks will be SKIPPED.");
        }

        Map<String, Check> checks = new LinkedHashMap<>();
        checks.put("EDT violation", new Check("JLabel", true));
        checks.put("EDT hang (live, in progress)", new Check("EDT-HANG ", false));
        checks.put("EDT hang (ended)", new Check(" ENDED", false));
        checks.put("Uncaught exception", new Check("UNCAUGHT-EXCEPTION", false));
        checks.put("Deadlock", new Check("DEADLOCK", false));
        checks.put("Thread leak", new Check("THREAD-LEAK", false));
        checks.put("Repaint storm", new Check("REPAINT-STORM", false));
        checks.put("Layout: 0-size component", new Check("Layout: 0-size component", true));
        checks.put("Layout: clipping", new Check("Layout: component clips outside parent", true));
        checks.put("PLAF mismatch", new Check("PLAF-MISMATCH", false));
        checks.put("Window open unusually long", new Check("open unusually long", true));
        checks.put("Slow paint", new Check("SLOW-PAINT", true));

        System.out.println("Triggering all violation categories...");

        triggerEdtHang();
        triggerUncaughtException();
        triggerDeadlock();
        triggerThreadLeak();
        triggerRepaintStorm();
        triggerPlafMismatch();
        if (!headless) {
            triggerEdtViolation();
            triggerLayoutZeroSize();
            triggerLayoutClipping();
            triggerStuckWindow();
            triggerSlowPaint();
        }

        System.out.println("All triggers fired. Waiting up to " + (MAX_WAIT_MILLIS / 1000) + "s...");

        waitForChecks(checks, headless);

        boolean allPassed = printResultsAndReturnSuccess(checks, headless);

        monitor.stop();
        System.out.println(allPassed ? "\nRESULT: ALL CHECKS PASSED" : "\nRESULT: SOME CHECKS FAILED");
        System.exit(allPassed ? 0 : 1);
    }

    private static final class Check {
        final String expectedSubstring;
        final boolean requiresHeadful;
        volatile boolean found = false;

        Check(String expectedSubstring, boolean requiresHeadful) {
            this.expectedSubstring = expectedSubstring;
            this.requiresHeadful = requiresHeadful;
        }
    }

    private static void configureAggressiveThresholds() {
        System.setProperty("edtmonitor.enabled", "true");
        System.setProperty("edtmonitor.hangThresholdMs", "300");
        System.setProperty("edtmonitor.hangCheckIntervalSec", "1");
        System.setProperty("edtmonitor.checkIntervalSec", "2");
        System.setProperty("edtmonitor.deadlockCheckIntervalSec", "1");
        System.setProperty("edtmonitor.threadCheckIntervalSec", "1");
        System.setProperty("edtmonitor.stuckWindowThresholdSec", "1");
        System.setProperty("edtmonitor.layoutCheckIntervalSec", "2");
        System.setProperty("edtmonitor.repaintStormThresholdPerSecond", "20");
    }

    private static void triggerEdtViolation() throws Exception {
        JLabel[] labelHolder = new JLabel[1];
        SwingUtilities.invokeAndWait(() -> {
            JFrame frame = new JFrame("ViolationTriggerTest - EDT violation");
            JLabel label = new JLabel("initial");
            frame.add(label);
            frame.setSize(200, 100);
            frame.setVisible(true);
            labelHolder[0] = label;
        });
        new Thread(() -> labelHolder[0].setText("updated from wrong thread"), "violation-test-edt-violation").start();
    }

    private static void triggerEdtHang() {
        SwingUtilities.invokeLater(() -> {
            try {
                // Long enough to span multiple check-interval ticks, so the
                // "still blocked" live-capture path (not just the final
                // latency measurement) is reliably exercised regardless of
                // exact timing alignment with the check schedule.
                Thread.sleep(3500);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
        });
    }

    private static void triggerUncaughtException() {
        new Thread(() -> {
            throw new IllegalStateException("ViolationTriggerTest uncaught exception");
        }, "violation-test-uncaught").start();
    }

    private static void triggerSlowPaint() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            JFrame frame = new JFrame("ViolationTriggerTest - slow paint");
            frame.add(new JComponent() {
                @Override
                protected void paintComponent(java.awt.Graphics g) {
                    sleepQuietly(120);
                }
            });
            frame.setSize(200, 100);
            frame.setVisible(true);
        });
    }

    private static void triggerDeadlock() {
        Object lockA = new Object();
        Object lockB = new Object();

        Thread t1 = new Thread(() -> {
            synchronized (lockA) {
                sleepQuietly(300);
                synchronized (lockB) {
                }
            }
        }, "violation-test-deadlock-1");
        Thread t2 = new Thread(() -> {
            synchronized (lockB) {
                sleepQuietly(300);
                synchronized (lockA) {
                }
            }
        }, "violation-test-deadlock-2");
        t1.setDaemon(true);
        t2.setDaemon(true);
        t1.start();
        t2.start();
    }

    private static void triggerThreadLeak() {
        for (int i = 0; i < 8; i++) {
            final int index = i;
            new Thread(() -> sleepQuietly(60_000), "violation-test-leaked-thread-" + index) {
                {
                    setDaemon(true);
                }
            }.start();
            sleepQuietly(1100);
        }
    }

    private static void triggerRepaintStorm() {
        JComponent component = new JPanel();
        for (int i = 0; i < 40; i++) {
            component.repaint();
        }
    }

    private static void triggerLayoutZeroSize() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            JFrame frame = new JFrame("ViolationTriggerTest - zero size");
            frame.setLayout(null);
            JLabel zeroSize = new JLabel("invisible");
            zeroSize.setBounds(0, 0, 0, 0);
            frame.add(zeroSize);
            frame.setSize(200, 100);
            frame.setVisible(true);
        });
    }

    private static void triggerLayoutClipping() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            JFrame frame = new JFrame("ViolationTriggerTest - clipping");
            frame.getContentPane().setLayout(null);
            JLabel clipped = new JLabel("clipped");
            clipped.setBounds(5000, 5000, 50, 20);
            frame.getContentPane().add(clipped);
            frame.setSize(200, 100);
            frame.setVisible(true);
        });
    }

    private static void triggerPlafMismatch() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            try {
                UIManager.setLookAndFeel(new DummyLookAndFeel());
            } catch (Exception e) {
                System.err.println("Could not switch Look & Feel: " + e);
            }
        });
    }

    private static final class DummyLookAndFeel extends javax.swing.plaf.metal.MetalLookAndFeel {
        @Override
        public String getName() {
            return "ViolationTriggerTest Dummy L&F";
        }
    }

    private static void triggerStuckWindow() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            JFrame owner = new JFrame();
            JDialog dialog = new JDialog(owner, "ViolationTriggerTest - stuck window");
            dialog.setSize(150, 80);
            dialog.setVisible(true);
        });
    }

    private static void sleepQuietly(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static void waitForChecks(Map<String, Check> checks, boolean headless) {
        long deadline = System.currentTimeMillis() + MAX_WAIT_MILLIS;
        while (System.currentTimeMillis() < deadline) {
            boolean allDone = true;
            for (Check check : checks.values()) {
                if (check.requiresHeadful && headless) {
                    continue;
                }
                if (!check.found) {
                    for (String signature : capturedSignatures) {
                        if (signature.contains(check.expectedSubstring)) {
                            check.found = true;
                            break;
                        }
                    }
                    if (!check.found) {
                        allDone = false;
                    }
                }
            }
            if (allDone) {
                return;
            }
            sleepQuietly(POLL_INTERVAL_MILLIS);
        }
    }

    private static boolean printResultsAndReturnSuccess(Map<String, Check> checks, boolean headless) {
        System.out.println("\n===== ViolationTriggerTest results =====");
        boolean allPassed = true;
        List<String> failures = new ArrayList<>();
        for (Map.Entry<String, Check> entry : checks.entrySet()) {
            String name = entry.getKey();
            Check check = entry.getValue();
            String status;
            if (check.requiresHeadful && headless) {
                status = "SKIPPED (headless)";
            } else if (check.found) {
                status = "PASS";
            } else {
                status = "FAIL";
                allPassed = false;
                failures.add(name);
            }
            System.out.printf("  %-32s %s%n", name, status);
        }
        System.out.println("=========================================");
        if (!failures.isEmpty()) {
            System.out.println("Not detected: " + String.join(", ", failures));
        }
        return allPassed;
    }
}
