package com.example.edtmonitor;

import java.awt.Component;
import java.awt.Container;
import java.awt.Dialog;
import java.awt.Frame;
import java.awt.GraphicsDevice;
import java.awt.GraphicsEnvironment;
import java.awt.Rectangle;
import java.awt.Toolkit;
import java.awt.Window;
import java.awt.geom.AffineTransform;
import java.util.Collections;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.swing.Box;
import javax.swing.JViewport;
import javax.swing.SwingUtilities;
import java.util.logging.Logger;

/**
 * Logs DPI/scaling at startup and periodically scans component trees for 0-size or clipped
 * components.
 */
public class LayoutScalingMonitor {

    private static final Logger LOG = Logger.getLogger("edtmonitor");

    private final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "edt-monitor-layout-scan");
        t.setDaemon(true);
        return t;
    });
    private final ViolationAggregator aggregator;
    private final AtomicBoolean dpiLogged = new AtomicBoolean(false);
    private final AtomicBoolean scanInFlight = new AtomicBoolean(false);

    // Components currently in a bad state and already reported; EDT only. A component is reported
    // again only after it has been fixed and breaks again.
    private final Set<Component> reportedZeroSize = Collections.newSetFromMap(new WeakHashMap<>());
    private final Set<Component> reportedClipped = Collections.newSetFromMap(new WeakHashMap<>());

    public LayoutScalingMonitor(ViolationAggregator aggregator) {
        this.aggregator = aggregator;
    }

    public void start(long intervalSeconds) {
        scheduler.scheduleAtFixedRate(this::check, intervalSeconds, intervalSeconds, TimeUnit.SECONDS);
    }

    public void shutdown() {
        scheduler.shutdownNow();
    }

    public void logDpiAndScalingOnce() {
        if (!dpiLogged.compareAndSet(false, true)) {
            return;
        }
        if (GraphicsEnvironment.isHeadless()) {
            LOG.warning(() -> "[EDT-MONITOR] Running in headless mode - cannot read DPI/screen info.");
            return;
        }

        int dpi = Toolkit.getDefaultToolkit().getScreenResolution();
        StringBuilder sb = new StringBuilder("EDT-monitor DPI/scaling: screenResolution=" + dpi + " dpi");

        GraphicsEnvironment ge = GraphicsEnvironment.getLocalGraphicsEnvironment();
        for (GraphicsDevice device : ge.getScreenDevices()) {
            AffineTransform tx = device.getDefaultConfiguration().getDefaultTransform();
            sb.append(", ").append(device.getIDstring())
                    .append(": scaleX=").append(tx.getScaleX())
                    .append(" scaleY=").append(tx.getScaleY());
        }
        LOG.info(sb.toString());
    }

    /**
     * Scans all showing windows. The tree walk runs on the EDT (component state is not safe to
     * query off-EDT); if a scan is already queued - e.g. because the EDT is busy or hung - the
     * tick is skipped.
     */
    private void check() {
        if (!scanInFlight.compareAndSet(false, true)) {
            return;
        }
        SwingUtilities.invokeLater(() -> {
            try {
                scanAllWindowsOnEdt();
            } finally {
                scanInFlight.set(false);
            }
        });
    }

    private void scanAllWindowsOnEdt() {
        for (Window window : Window.getWindows()) {
            if (window.isShowing()) {
                scanTree(window);
            }
        }
    }

    private void scanTree(Container container) {
        for (Component child : container.getComponents()) {
            checkComponent(child);
            if (child instanceof Container) {
                scanTree((Container) child);
            }
        }
    }

    /**
     * Application-side origin of a component: the parent chain from the owning root (the window)
     * down to the component, as {@code class('name')} steps. The first step identifies the
     * dialog/screen class that owns the component - the scan itself runs proactively on the EDT,
     * so no culprit call stack exists to print.
     */
    static String describeOrigin(Component component) {
        StringBuilder path = new StringBuilder();
        for (Component c = component; c != null; c = c.getParent()) {
            if (path.length() > 0) {
                path.insert(0, " < ");
            }
            String step = c.getClass().getName()
                    + (c.getName() == null || c.getName().isEmpty() ? "" : "('" + c.getName() + "')")
                    + titleSuffix(c);
            path.insert(0, step);
        }
        return path.toString();
    }

    /** Top of the component hierarchy (the owning window), for use in signatures. */
    static String rootWindowOf(Component component) {
        Component c = component;
        while (c.getParent() != null) {
            c = c.getParent();
        }
        return c.getClass().getSimpleName()
                + (c.getName() == null || c.getName().isEmpty() ? "" : "('" + c.getName() + "')")
                + titleSuffix(c);
    }

    /** Frame/Dialog title, empty for other component types. */
    private static String titleSuffix(Component c) {
        if (c instanceof Dialog dialog && !dialog.getTitle().isEmpty()) {
            return " title='" + dialog.getTitle() + "'";
        }
        if (c instanceof Frame frame && !frame.getTitle().isEmpty()) {
            return " title='" + frame.getTitle() + "'";
        }
        return "";
    }

    /** Layout manager of the component's parent - what produced the violating bounds. */
    private static String layoutDescription(Component component) {
        Container parent = component.getParent();
        if (parent == null || parent.getLayout() == null) {
            return "none";
        }
        return parent.getLayout().getClass().getName();
    }

    private void checkComponent(Component component) {
        // Box glue/struts are 0-size by design.
        if (!component.isShowing() || component instanceof Box.Filler) {
            return;
        }

        Rectangle bounds = component.getBounds();
        boolean zeroSize = bounds.width <= 0 || bounds.height <= 0;
        if (!zeroSize) {
            reportedZeroSize.remove(component);
        } else if (reportedZeroSize.add(component)) {
            String signature = "Layout: 0-size component while showing: " + component.getClass().getSimpleName()
                    + " in " + rootWindowOf(component);
            String detail = "Component '" + component.getName() + "' (" + component.getClass().getName()
                    + ") has bounds " + bounds.width + "x" + bounds.height + " but is showing=true.\n"
                    + "Origin (component hierarchy, root = owning window): " + describeOrigin(component) + "\n"
                    + "Parent layout: " + layoutDescription(component);
            aggregator.record(signature, () -> detail);
        }
        if (zeroSize) {
            return;
        }

        Container parent = component.getParent();
        if (parent == null) {
            return;
        }
        // A JViewport intentionally clips its view, so the bounds check would false-positive.
        if (parent instanceof JViewport) {
            return;
        }
        Rectangle parentBounds = new Rectangle(0, 0, parent.getWidth(), parent.getHeight());
        if (parentBounds.contains(bounds)) {
            reportedClipped.remove(component);
        } else if (reportedClipped.add(component)) {
            String signature = "Layout: component clips outside parent: " + component.getClass().getSimpleName()
                    + " in " + rootWindowOf(component);
            String detail = "Component '" + component.getName() + "' (" + component.getClass().getName()
                    + ") has bounds " + bounds + " which don't fit within parent '"
                    + parent.getClass().getSimpleName() + "' of size "
                    + parent.getWidth() + "x" + parent.getHeight() + ".\n"
                    + "Origin (component hierarchy, root = owning window): " + describeOrigin(component) + "\n"
                    + "Parent layout: " + layoutDescription(component);
            aggregator.record(signature, () -> detail);
        }
    }
}
