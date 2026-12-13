package com.example.edtmonitor;

import java.lang.management.ManagementFactory;
import java.util.logging.Level;
import java.util.logging.Logger;
import javax.management.InstanceNotFoundException;
import javax.management.JMException;
import javax.management.MBeanServer;
import javax.management.ObjectName;

/** {@link EdtMonitorMXBean} backed by the running monitors. */
final class EdtMonitorJmx implements EdtMonitorMXBean {

    private static final Logger LOG = Logger.getLogger("edtmonitor");

    private final ViolationAggregator aggregator;
    private final EDTHangMonitor hangMonitor;
    private final EdtQueueMonitor queueMonitor; // null when disabled

    private ObjectName registeredAs;

    EdtMonitorJmx(ViolationAggregator aggregator, EDTHangMonitor hangMonitor,
            EdtQueueMonitor queueMonitor) {
        this.aggregator = aggregator;
        this.hangMonitor = hangMonitor;
        this.queueMonitor = queueMonitor;
    }

    void register() {
        try {
            ObjectName name = new ObjectName(OBJECT_NAME);
            MBeanServer server = ManagementFactory.getPlatformMBeanServer();
            if (server.isRegistered(name)) {
                server.unregisterMBean(name); // left over from a monitor that was not stopped
            }
            server.registerMBean(this, name);
            registeredAs = name;
        } catch (JMException | RuntimeException e) {
            LOG.log(Level.WARNING, "[EDT-MONITOR] Could not register JMX bean " + OBJECT_NAME, e);
        }
    }

    void unregister() {
        if (registeredAs == null) {
            return;
        }
        try {
            ManagementFactory.getPlatformMBeanServer().unregisterMBean(registeredAs);
        } catch (InstanceNotFoundException e) {
            // already gone
        } catch (JMException | RuntimeException e) {
            LOG.log(Level.WARNING, "[EDT-MONITOR] Could not unregister JMX bean " + OBJECT_NAME, e);
        }
        registeredAs = null;
    }

    @Override
    public long getEdtLagMillis() {
        return hangMonitor.getLagMillis();
    }

    @Override
    public long getHangCount() {
        return hangMonitor.getHangCount();
    }

    @Override
    public long getEdtBusyPercent() {
        return queueMonitor == null ? -1 : queueMonitor.currentLoad().busyPercent();
    }

    @Override
    public long getInvokeLaterBacklog() {
        return queueMonitor == null ? -1 : queueMonitor.currentLoad().invokeLaterBacklog();
    }

    @Override
    public long getMaxInputLatencyMillis() {
        return queueMonitor == null ? -1 : queueMonitor.currentLoad().maxInputLatencyMillis();
    }

    @Override
    public long getViolationCount() {
        return aggregator.getTotalCount();
    }

    @Override
    public int getUniqueViolationSignatures() {
        return aggregator.getUniqueSignatureCount();
    }

    @Override
    public boolean isSignatureCapReached() {
        return aggregator.isOverflowed();
    }

    @Override
    public String queueSnapshot() {
        return queueMonitor == null ? null : queueMonitor.snapshot();
    }
}
