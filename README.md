<p align="center">
  <img src="docs/assets/edt-monitor-icon.svg" alt="EDT Monitor logo" width="128" height="128">
</p>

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
- **`EdtMonitorMXBean`** — EDT lag, load and violation counts over JMX.
- **`EdtJfrEvents`** — Java Flight Recorder events for violations, hangs, paint/layout cycles and EDT load.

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
| `edtmonitor.jmx` | `true` | Registers the JMX bean `com.example.edtmonitor:type=EDTMonitor`. |
| `edtmonitor.expectedLookAndFeel` | startup L&F | Expected Look & Feel class name. |
| `edtmonitor.expectedFonts` | — | Comma-separated fonts expected to be installed. |

## JMX

While running, the monitor registers `com.example.edtmonitor:type=EDTMonitor` with these
attributes: `EdtLagMillis`, `HangCount`, `EdtBusyPercent`, `InvokeLaterBacklog`,
`MaxInputLatencyMillis`, `ViolationCount`, `UniqueViolationSignatures`, `SignatureCapReached`;
and the operation `queueSnapshot()`. Queue-based values are `-1` when the queue monitor is off.
View them in JConsole or JDK Mission Control, or scrape them with any JMX-based metrics agent.

## Java Flight Recorder

The monitor emits JFR events under the "EDT Monitor" category. They cost next to nothing
unless a recording is running:

| Event | What |
|---|---|
| `edtmonitor.Violation` | Every recorded violation (hang, slow paint, off-EDT call, deadlock ...). |
| `edtmonitor.Hang` | An EDT ping over the hang threshold, with its duration and GC pause time. |
| `edtmonitor.PaintCycle` | Paint and layout cycles over 20 ms, with the top requesting component. |
| `edtmonitor.Load` | EDT busy %, `invokeLater` backlog and input latency, every second. |

Record with `-XX:StartFlightRecording=filename=app.jfr` and open the file in JDK Mission
Control, where the events line up with GC, CPU and allocation on one timeline.

## License

MIT, see [LICENSE](LICENSE).

## Testing

Unit tests use JUnit 5 (test scope only; the library itself has no dependencies).
`ViolationTriggerTest` triggers every violation category and checks that each is detected.
Both need a display for the Swing tests; on a headless machine run them under `xvfb-run`
(without a display, the layout tests are skipped):

```sh
xvfb-run -a mvn -B package
xvfb-run -a java -cp target/classes:target/test-classes com.example.edtmonitor.ViolationTriggerTest
```
