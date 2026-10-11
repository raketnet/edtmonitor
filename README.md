# EDT Monitor

Dependency-free Java 21 library for monitoring a Swing application's EDT,
threads, windows, layout, fonts, PLAF, and repaint behavior.

## Usage

```java
EDTMonitor monitor = new DefaultEDTMonitor();
monitor.start(); // first line, before any UI is created
```

Enable with `-Dedtmonitor.enabled=true`; without it, `start()` is a no-op.
Call `monitor.stop()` to shut down (also runs automatically on JVM exit).
For DI: bind `EDTMonitor` to `DefaultEDTMonitor`, inject the interface.

## Classes

- **`EDTMonitor`** — interface: `start()`, `stop()`, `isRunning()`, `addViolationListener(...)`.
- **`DefaultEDTMonitor`** — implementation; wires up and owns all monitors below.
- **`ViolationAggregator`** — logs violations live, deduplicated by signature.
- **`ViolationListener`** — callback for new violation samples.
- **`EDTHangMonitor`** — detects EDT latency/hangs; captures the EDT's live stack trace while blocked.
- **`DeadlockMonitor`** — detects deadlocked threads via `ThreadMXBean`.
- **`ThreadMonitor`** — tracks BLOCKED/WAITING thread counts and a rising-thread-count leak signal.
- **`WindowMonitor`** — tracks window open/close and windows left open unusually long.
- **`LayoutScalingMonitor`** — logs DPI/scaling at startup; detects zero-size or clipped components.
- **`FontMonitor`** — logs font metrics at startup; warns on missing expected fonts.
- **`PLAFMonitor`** — detects Look & Feel drift from the expected baseline.
- **`EDTViolationDetector`** — `RepaintManager` hook; detects off-EDT Swing calls and repaint storms.

## Configuration

| Property | Default | Description |
|---|---|---|
| `edtmonitor.enabled` | `false` | Master switch. |
| `edtmonitor.hangThresholdMs` | `500` | EDT latency that counts as a hang. |
| `edtmonitor.hangCheckIntervalSec` | `2` | EDT ping interval. |
| `edtmonitor.checkIntervalSec` | `60` | Window / PLAF check interval. |
| `edtmonitor.deadlockCheckIntervalSec` | `5` | Deadlock check interval. |
| `edtmonitor.threadCheckIntervalSec` | `5` | Thread census interval. |
| `edtmonitor.stuckWindowThresholdSec` | `1800` | How long a window may stay open before being flagged. |
| `edtmonitor.layoutCheckIntervalSec` | `60` | Component-tree scan interval. |
| `edtmonitor.repaintStormThresholdPerSecond` | `100` | Repaints/second on one component that counts as a storm. |
| `edtmonitor.expectedLookAndFeel` | startup L&F | Expected Look & Feel class name. |
| `edtmonitor.expectedFonts` | — | Comma-separated fonts expected to be installed. |
