package com.example.edtmonitor;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Deduplicates violations by signature. Full detail for the first few of each; past the
 * signature cap, new ones are logged (rate-limited) but not tracked.
 */
public class ViolationAggregator {

    private static final Logger LOG = Logger.getLogger("edtmonitor");

    private static final int MAX_DETAIL_SAMPLES_PER_SIGNATURE = 3;
    private static final int MAX_UNIQUE_SIGNATURES = 500;
    private static final int UNTRACKED_LOG_EVERY = 100;

    private final Map<String, AtomicLong> countsBySignature = new ConcurrentHashMap<>();
    private final AtomicBoolean overflowLogged = new AtomicBoolean(false);
    private final AtomicLong untrackedCount = new AtomicLong();
    private final LongAdder totalCount = new LongAdder();
    private final List<ViolationListener> listeners = new CopyOnWriteArrayList<>();

    public void addListener(ViolationListener listener) {
        listeners.add(listener);
    }

    /** Records a violation at WARNING level. */
    public void record(String signature, Supplier<String> detailSupplier) {
        record(signature, detailSupplier, false);
    }

    /** Records a violation; {@code severe} logs at SEVERE instead of WARNING. */
    public void record(String signature, Supplier<String> detailSupplier, boolean severe) {
        Level level = severe ? Level.SEVERE : Level.WARNING;
        totalCount.increment();
        AtomicLong counter = countsBySignature.get(signature);
        if (counter == null) {
            if (countsBySignature.size() >= MAX_UNIQUE_SIGNATURES) {
                if (overflowLogged.compareAndSet(false, true)) {
                    LOG.log(Level.SEVERE, "[EDT-MONITOR] OVERFLOW: over " + MAX_UNIQUE_SIGNATURES
                            + " unique signatures recorded - new ones are logged but no longer tracked.");
                }
                logUntracked(signature, level);
                commitJfr(signature, -1, severe);
                return;
            }
            counter = countsBySignature.computeIfAbsent(signature, k -> new AtomicLong());
        }

        long n = counter.incrementAndGet();
        commitJfr(signature, n, severe);

        if (n <= MAX_DETAIL_SAMPLES_PER_SIGNATURE) {
            String detail = detailSupplier.get();
            LOG.log(level, "[EDT-MONITOR] " + signature + " (#" + n + ")\n" + detail);
            notifyListeners(signature, detail, n);
        } else {
            LOG.log(level, "[EDT-MONITOR] " + signature + " (#" + n + ")");
        }
    }

    /** Past the cap: logs the 1st and every {@value #UNTRACKED_LOG_EVERY}th occurrence. */
    private void logUntracked(String signature, Level level) {
        long n = untrackedCount.incrementAndGet();
        if (n == 1 || n % UNTRACKED_LOG_EVERY == 0) {
            LOG.log(level, "[EDT-MONITOR] " + signature
                    + " (untracked, signature cap reached; " + n + " untracked so far)");
        }
    }

    private static void commitJfr(String signature, long occurrence, boolean severe) {
        EdtJfrEvents.Violation event = new EdtJfrEvents.Violation();
        if (event.isEnabled()) {
            event.signature = signature;
            event.occurrence = occurrence;
            event.severe = severe;
            event.commit();
        }
    }

    /** All recorded occurrences, including those past the signature cap. */
    public long getTotalCount() {
        return totalCount.sum();
    }

    public int getUniqueSignatureCount() {
        return countsBySignature.size();
    }

    public boolean isOverflowed() {
        return overflowLogged.get();
    }

    public boolean hasSignatureContaining(String substring) {
        for (String signature : countsBySignature.keySet()) {
            if (signature.contains(substring)) {
                return true;
            }
        }
        return false;
    }

    private void notifyListeners(String signature, String detail, long occurrenceCount) {
        for (ViolationListener listener : listeners) {
            try {
                listener.onViolation(signature, detail, occurrenceCount);
            } catch (RuntimeException e) {
                LOG.log(Level.WARNING, "[EDT-MONITOR] A ViolationListener threw an exception", e);
            }
        }
    }
}
