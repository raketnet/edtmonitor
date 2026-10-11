package com.example.edtmonitor;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Logs every violation live, as it happens - deduplicated by code-location
 * signature so a bug hit thousands of times doesn't cost thousands of
 * expensive detail builds. Every occurrence gets a log line immediately;
 * only the first few occurrences of a given signature pay for the full
 * detail (e.g. a stack trace) - later ones log a cheap one-liner instead.
 */
public class ViolationAggregator {

    private static final Logger LOG = Logger.getLogger("edtmonitor");

    private static final int MAX_DETAIL_SAMPLES_PER_SIGNATURE = 3;
    private static final int MAX_UNIQUE_SIGNATURES = 500;

    private final Map<String, AtomicLong> countsBySignature = new ConcurrentHashMap<>();
    private final AtomicBoolean overflowLogged = new AtomicBoolean(false);
    private final List<ViolationListener> listeners = new CopyOnWriteArrayList<>();

    public void addListener(ViolationListener listener) {
        listeners.add(listener);
    }

    /**
     * Logs immediately, every time this is called. detailSupplier is only
     * invoked for the first MAX_DETAIL_SAMPLES_PER_SIGNATURE occurrences of
     * a signature - after that, only a signature + occurrence-count line is
     * logged, without paying for the detail again.
     */
    public void record(String signature, Supplier<String> detailSupplier) {
        AtomicLong counter = countsBySignature.get(signature);
        if (counter == null) {
            if (countsBySignature.size() >= MAX_UNIQUE_SIGNATURES) {
                if (overflowLogged.compareAndSet(false, true)) {
                    LOG.log(Level.SEVERE, "[EDT-MONITOR] OVERFLOW: over " + MAX_UNIQUE_SIGNATURES
                            + " unique signatures recorded - no longer adding new ones.");
                }
                return;
            }
            counter = countsBySignature.computeIfAbsent(signature, k -> new AtomicLong());
        }

        long n = counter.incrementAndGet();

        if (n <= MAX_DETAIL_SAMPLES_PER_SIGNATURE) {
            String detail = detailSupplier.get();
            LOG.log(Level.WARNING, "[EDT-MONITOR] " + signature + " (#" + n + ")\n" + detail);
            notifyListeners(signature, detail, n);
        } else {
            LOG.log(Level.WARNING, "[EDT-MONITOR] " + signature + " (#" + n + ")");
        }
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
