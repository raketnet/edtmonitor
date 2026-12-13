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
- **`ViolationAggregator`** — logs violations live, deduplicated by signature; rate-limits new signatures once the cap is reached.
- **`ViolationListener`** — callback for new violation samples.
- **`UncaughtExceptionMonitor`** — logs uncaught exceptions with stack traces; chains to any previously installed handler.
- **`EDTHangMonitor`** — detects EDT latency/hangs; reports each hang once with the EDT stack, lock owner, CPU and GC time.
- **`EdtQueueMonitor`** — shows what fills the EDT queue, CPU vs. waiting time per category, and input latency.
- **`DeadlockMonitor`** — detects deadlocked threads via `ThreadMXBean`.
- **`ThreadMonitor`** — tracks BLOCKED/WAITING thread counts and a rising-thread-count leak signal.
- **`WindowMonitor`** — tracks window open/close and windows left open unusually long.
- **`LayoutScalingMonitor`** — logs DPI/scaling at startup; detects zero-size or clipped components (reported once each, `Box.Filler` ignored).
- **`FontMonitor`** — logs font metrics at startup; warns on missing expected fonts.
- **`PLAFMonitor`** — detects Look & Feel drift from the expected baseline.
- **`EDTViolationDetector`** — `RepaintManager` hook; detects off-EDT Swing calls, repaint storms, and slow paint/layout cycles.

## Configuration

| Property | Default | Description |
|---|---|---|
| `edtmonitor.enabled` | `false` | Master switch. |
| `edtmonitor.hangThresholdMs` | `500` | EDT latency that counts as a hang. |
| `edtmonitor.hangCheckIntervalMs` | `500` | EDT ping interval. The older `edtmonitor.hangCheckIntervalSec` is still read if this is not set. |
| `edtmonitor.checkIntervalSec` | `60` | Window / PLAF check interval. |
| `edtmonitor.deadlockCheckIntervalSec` | `5` | Deadlock check interval. |
| `edtmonitor.threadCheckIntervalSec` | `5` | Thread census interval. |
| `edtmonitor.stuckWindowThresholdSec` | `1800` | How long a window may stay open before being flagged. |
| `edtmonitor.layoutCheckIntervalSec` | `60` | Component-tree scan interval. |
| `edtmonitor.repaintStormThresholdPerSecond` | `100` | Repaints/second on one component that counts as a storm. |
| `edtmonitor.queueMonitor` | `true` | Enables `EdtQueueMonitor` (pushes its own `EventQueue`). |
| `edtmonitor.queueBusyWarnPercent` | `70` | Report when the EDT has been busy this share of the time. |
| `edtmonitor.queueBacklogWarn` | `500` | Report when this many `invokeLater` events are waiting. |
| `edtmonitor.queueInputLatencyWarnMs` | `300` | Report when a click or key press waited this long. |
| `edtmonitor.expectedLookAndFeel` | startup L&F | Expected Look & Feel class name. |
| `edtmonitor.expectedFonts` | — | Comma-separated fonts expected to be installed. |

## Testing

Unit tests use JUnit 5 (test scope only; the library itself has no dependencies).
`ViolationTriggerTest` triggers every violation category and checks that each is detected.
Both need a display for the Swing tests; on a headless machine run them under `xvfb-run`
(without a display, the layout tests are skipped):

```sh
xvfb-run -a mvn -B package
xvfb-run -a java -cp target/classes:target/test-classes com.example.edtmonitor.ViolationTriggerTest
```
