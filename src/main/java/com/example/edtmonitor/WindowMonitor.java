package com.example.edtmonitor;

import java.awt.AWTEvent;
import java.awt.Toolkit;
import java.awt.Window;
import java.awt.event.AWTEventListener;
import java.awt.event.WindowEvent;
import java.util.Collections;
import java.util.Iterator;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.logging.Level;
import java.util.logging.Logger;

/** Tracks window open/close and windows left open unusually long. */
public class WindowMonitor implements AWTEventListener {

    private static final Logger LOG = Logger.getLogger("edtmonitor");
    private static final int MAX_TRACKED_WINDOWS = 200;

    private final ViolationAggregator aggregator;

    private final Map<Window, Long> openedAt = Collections.synchronizedMap(new WeakHashMap<>());

    public WindowMonitor(ViolationAggregator aggregator) {
        this.aggregator = aggregator;
    }

    public void install() {
        Toolkit.getDefaultToolkit().addAWTEventListener(this, AWTEvent.WINDOW_EVENT_MASK);
    }

    public void uninstall() {
        Toolkit.getDefaultToolkit().removeAWTEventListener(this);
    }

    @Override
    public void eventDispatched(AWTEvent event) {
        if (!(event instanceof WindowEvent)) {
            return;
        }
        WindowEvent we = (WindowEvent) event;
        Window window = we.getWindow();
        switch (we.getID()) {
            case WindowEvent.WINDOW_OPENED:
                trackNewWindow(window);
                break;

            case WindowEvent.WINDOW_CLOSED:
                openedAt.remove(window);
                break;

            default:
                break;
        }
    }

    private void trackNewWindow(Window window) {
        if (openedAt.size() >= MAX_TRACKED_WINDOWS) {
            pruneNonDisplayable();
        }
        if (openedAt.size() < MAX_TRACKED_WINDOWS) {
            openedAt.put(window, System.currentTimeMillis());
        } else {
            LOG.log(Level.WARNING, "[EDT-MONITOR] WindowMonitor: cap of " + MAX_TRACKED_WINDOWS
                    + " tracked windows reached - skipping new ones until some close.");
        }
    }

    public void checkForStuckWindows(long thresholdMillis) {
        long now = System.currentTimeMillis();
        synchronized (openedAt) {
            Iterator<Map.Entry<Window, Long>> it = openedAt.entrySet().iterator();
            while (it.hasNext()) {
                Map.Entry<Window, Long> entry = it.next();
                Window window = entry.getKey();

                if (!window.isDisplayable()) {
                    it.remove();
                    continue;
                }
                if (!window.isShowing()) {
                    continue;
                }

                long ageMillis = now - entry.getValue();
                if (ageMillis > thresholdMillis) {
                    String signature = "Window open unusually long: " + window.getClass().getSimpleName();
                    String detail = "Window '" + window.getName() + "' (" + window.getClass().getName()
                            + ") has been open for " + (ageMillis / 1000) + "s. Modality: " + describeModality(window);
                    aggregator.record(signature, () -> detail);
                }
            }
        }
    }

    public int getTrackedWindowCount() {
        return openedAt.size();
    }

    private void pruneNonDisplayable() {
        synchronized (openedAt) {
            openedAt.keySet().removeIf(window -> !window.isDisplayable());
        }
    }

    private String describeModality(Window window) {
        if (window instanceof java.awt.Dialog) {
            return ((java.awt.Dialog) window).getModalityType().toString();
        }
        return "non-modal (" + window.getClass().getSimpleName() + ")";
    }
}
