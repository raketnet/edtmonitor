package com.example.edtmonitor;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

/** Captures records written to the "edtmonitor" logger. Close to detach. */
final class LogCapture extends Handler implements AutoCloseable {

    private final Logger logger = Logger.getLogger("edtmonitor");
    private final List<LogRecord> records = new CopyOnWriteArrayList<>();

    LogCapture() {
        setLevel(Level.ALL);
        logger.addHandler(this);
    }

    long count(Level level, String substring) {
        return records.stream()
                .filter(r -> r.getLevel() == level && r.getMessage().contains(substring))
                .count();
    }

    @Override
    public void publish(LogRecord record) {
        records.add(record);
    }

    @Override
    public void flush() {
    }

    @Override
    public void close() {
        logger.removeHandler(this);
    }
}
