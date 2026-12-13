package com.example.edtmonitor;

import jdk.jfr.Category;
import jdk.jfr.Description;
import jdk.jfr.Event;
import jdk.jfr.Label;
import jdk.jfr.Name;
import jdk.jfr.Percentage;
import jdk.jfr.StackTrace;
import jdk.jfr.Threshold;
import jdk.jfr.Timespan;

/**
 * Java Flight Recorder events, shown under "EDT Monitor" in JDK Mission Control. They cost next
 * to nothing when no recording is running. Start one with e.g. {@code
 * -XX:StartFlightRecording=filename=app.jfr}.
 */
final class EdtJfrEvents {

    private static final String CATEGORY = "EDT Monitor";

    private EdtJfrEvents() {
    }

    @Name("edtmonitor.Violation")
    @Label("EDT Violation")
    @Description("A violation recorded by any monitor (hang, slow paint, off-EDT call, deadlock ...)")
    @Category(CATEGORY)
    @StackTrace(false)
    static final class Violation extends Event {
        @Label("Signature")
        String signature;

        @Label("Occurrence")
        @Description("Occurrence number of this signature; -1 once the signature cap is reached")
        long occurrence;

        @Label("Severe")
        boolean severe;
    }

    @Name("edtmonitor.Hang")
    @Label("EDT Hang")
    @Description("The EDT took longer than the hang threshold to run a ping")
    @Category(CATEGORY)
    @StackTrace(false)
    static final class Hang extends Event {
        @Label("Location")
        @Description("Hang signature (first application frame), or empty if not caught in progress")
        String location;

        @Label("GC Pause Time")
        @Timespan(Timespan.MILLISECONDS)
        long gcPauseMillis;
    }

    @Name("edtmonitor.PaintCycle")
    @Label("EDT Paint/Layout Cycle")
    @Description("One RepaintManager paint or layout cycle")
    @Category(CATEGORY)
    @StackTrace(false)
    @Threshold("20 ms")
    static final class PaintCycle extends Event {
        @Label("Kind")
        String kind;

        @Label("Components")
        @Description("Number of components that requested the cycle")
        int componentCount;

        @Label("Top Component")
        String topComponent;
    }

    @Name("edtmonitor.Load")
    @Label("EDT Load")
    @Description("EDT load in the current statistics window, sampled every second")
    @Category(CATEGORY)
    @StackTrace(false)
    static final class Load extends Event {
        @Label("Busy")
        @Percentage
        double busy;

        @Label("invokeLater Backlog")
        @Description("invokeLater events posted but not yet run")
        long invokeLaterBacklog;

        @Label("Max Input Latency")
        @Timespan(Timespan.MILLISECONDS)
        long maxInputLatencyMillis;
    }
}
