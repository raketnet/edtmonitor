package com.example.edtmonitor;

import java.awt.Component;
import java.awt.Container;
import java.awt.GraphicsDevice;
import java.awt.GraphicsEnvironment;
import java.awt.Rectangle;
import java.awt.Toolkit;
import java.awt.Window;
import java.awt.geom.AffineTransform;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Logger;

/** Logs DPI/scaling at startup and periodically scans component trees for 0-size or clipped components. */
public class LayoutScalingMonitor {

    private static final Logger LOG = Logger.getLogger("edtmonitor");

    private final ViolationAggregator aggregator;
    private final AtomicBoolean dpiLogged = new AtomicBoolean(false);

    public LayoutScalingMonitor(ViolationAggregator aggregator) {
        this.aggregator = aggregator;
    }

    public void logDpiAndScalingOnce() {
        if (!dpiLogged.compareAndSet(false, true)) {
            return;
        }
        if (GraphicsEnvironment.isHeadless()) {
            LOG.warning("[EDT-MONITOR] Running in headless mode - cannot read DPI/screen info.");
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

    public void start(long intervalSeconds) {
        Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "edt-monitor-layout-scan");
            t.setDaemon(true);
            return t;
        }).scheduleAtFixedRate(this::scanAllWindows, intervalSeconds, intervalSeconds, TimeUnit.SECONDS);
    }

    private void scanAllWindows() {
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

    private void checkComponent(Component component) {
        if (!component.isShowing()) {
            return;
        }

        Rectangle bounds = component.getBounds();
        if (bounds.width <= 0 || bounds.height <= 0) {
            String signature = "Layout: 0-size component while showing: " + component.getClass().getSimpleName();
            String detail = "Component '" + component.getName() + "' (" + component.getClass().getName()
                    + ") has bounds " + bounds.width + "x" + bounds.height + " but is showing=true.";
            aggregator.record(signature, () -> detail);
            return;
        }

        Container parent = component.getParent();
        if (parent == null) {
            return;
        }
        Rectangle parentBounds = new Rectangle(0, 0, parent.getWidth(), parent.getHeight());
        if (!parentBounds.contains(bounds)) {
            String signature = "Layout: component clips outside parent: " + component.getClass().getSimpleName();
            String detail = "Component '" + component.getName() + "' (" + component.getClass().getName()
                    + ") has bounds " + bounds + " which don't fit within parent '"
                    + parent.getClass().getSimpleName() + "' of size "
                    + parent.getWidth() + "x" + parent.getHeight() + ".";
            aggregator.record(signature, () -> detail);
        }
    }
}
