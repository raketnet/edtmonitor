package com.example.edtmonitor;

/** Callback for new violation samples; register via EDTMonitor.addViolationListener() after start(). */
@FunctionalInterface
public interface ViolationListener {

    void onViolation(String signature, String detail, long occurrenceCount);
}
