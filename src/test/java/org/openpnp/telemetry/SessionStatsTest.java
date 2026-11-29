package org.openpnp.telemetry;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

public class SessionStatsTest {
    private static final Instant START = Instant.parse("2026-11-28T12:00:00Z");
    private SessionStats stats;
    private long sequence;

    @BeforeEach
    public void setUp() {
        stats = new SessionStats();
        sequence = 0;
    }

    private static Map<String, Object> map(Object... keysAndValues) {
        Map<String, Object> map = new HashMap<>();
        for (int i = 0; i < keysAndValues.length; i += 2) {
            map.put((String) keysAndValues[i], keysAndValues[i + 1]);
        }
        return map;
    }

    private static Map<String, Object> feeder(String id) {
        return map("id", id, "name", "Feeder " + id, "part", "PART-" + id);
    }

    private void event(long secondsIn, String type, Map<String, Object> data) {
        stats.accept(new TelemetryEvent(++sequence, START.plusSeconds(secondsIn), type, data));
    }

    private void fault(long secondsIn, String feederId, String message) {
        event(secondsIn, "feeder.fault", map("feeder", feeder(feederId), "exception", map("message", message)));
    }

    @Test
    public void feedsAndFaultsAreCountedForEachFeeder() {
        event(1, "feeder.feed_completed", map("feeder", feeder("A")));
        event(2, "feeder.feed_completed", map("feeder", feeder("A")));
        event(3, "feeder.feed_completed", map("feeder", feeder("B")));
        fault(4, "A", "No part\nvacuum-detected after pick.");

        SessionStats.FeederTally a = stats.getFeeder("A");
        assertEquals(2, a.getFeeds());
        assertEquals(1, a.getFaults());
        assertEquals("No part vacuum-detected after pick.", a.getLastFault());
        assertEquals(START.plusSeconds(4), a.getLastFaultTime());
        assertEquals(1, stats.getFeeder("B").getFeeds());
        assertEquals(0, stats.getFeeder("B").getFaults());
        assertNull(stats.getFeeder("never-seen"));
    }

    @Test
    public void faultsOfEveryKindAreListedNewestFirst() {
        fault(1, "A", "first");
        event(2, "job.operator_action_required", map("exception", map("message", "Change the nozzle tip.")));
        event(3, "job.error", map("exception", map("message", "Something broke.")));
        event(4, "feeder.vision_calibrated", map("feeder", feeder("B"), "outcome", "applied", "distance", 0.2));
        event(5, "feeder.vision_calibrated", map("feeder", feeder("B"), "outcome", "no_holes"));
        event(6, "feeder.vision_calibrated", map("feeder", feeder("B"), "outcome", "too_large", "distance", 1.61));

        List<Map<String, Object>> faults = stats.getRecentFaults();

        assertEquals(5, faults.size());
        assertEquals(5, stats.getFaultCount());
        assertEquals(3, stats.getFeederFaultCount());
        assertEquals("Hole vision rejected", faults.get(0).get("kind"));
        assertEquals("Feeder B", faults.get(0).get("feeder"));
        assertEquals("Hole vision rejected", faults.get(1).get("kind"));
        assertEquals("Job error", faults.get(2).get("kind"));
        assertEquals("Something broke.", faults.get(2).get("message"));
        assertEquals("Operator prompt", faults.get(3).get("kind"));
        assertEquals("Feeder fault", faults.get(4).get("kind"));
        assertEquals("first", faults.get(4).get("message"));
        assertEquals("PART-A", faults.get(4).get("part"));
        assertEquals(START.plusSeconds(1).toString(), faults.get(4).get("time"));
        // A rejected measurement counts against its feeder; an applied one does not.
        assertEquals(2, stats.getFeeder("B").getFaults());
    }

    @Test
    public void onlyTheMostRecentFaultsAreKeptButAllAreCounted() {
        for (int i = 0; i < SessionStats.MAX_RECENT_FAULTS + 10; i++) {
            fault(i, "A", "fault " + i);
        }

        assertEquals(SessionStats.MAX_RECENT_FAULTS, stats.getRecentFaults().size());
        assertEquals(SessionStats.MAX_RECENT_FAULTS + 10, stats.getFaultCount());
        assertEquals("fault " + (SessionStats.MAX_RECENT_FAULTS + 9), stats.getRecentFaults().get(0).get("message"));
    }

    @Test
    public void paceCountsOnlyTheTimeTheJobWasRunning() {
        assertNull(stats.getPlacementsPerMinute(START));

        event(0, "job.state_changed", map("previousState", "Stopped", "state", "Running"));
        for (int i = 0; i < 10; i++) {
            event(10 + i, "placement.completed", map());
        }
        event(120, "job.state_changed", map("previousState", "Running", "state", "Pausing"));
        event(121, "job.state_changed", map("previousState", "Pausing", "state", "Paused"));
        // Ten minutes paused.
        event(720, "job.state_changed", map("previousState", "Paused", "state", "Running"));
        for (int i = 0; i < 10; i++) {
            event(730 + i, "placement.completed", map());
        }

        Instant now = START.plusSeconds(840);
        assertEquals(20, stats.getPlacementsCompleted());
        // Running for 120 s, then for 120 s more up to now.
        assertEquals(240.0, stats.getRunningSeconds(now), 1e-9);
        assertEquals(5.0, stats.getPlacementsPerMinute(now), 1e-9);
    }

    @Test
    public void paceIsNotGivenUntilTheJobHasRunForAMinute() {
        event(0, "job.state_changed", map("previousState", "Stopped", "state", "Running"));
        event(5, "placement.completed", map());

        assertNull(stats.getPlacementsPerMinute(START.plusSeconds(30)));
    }

    @Test
    public void runningClockIsCorrectedFromTheLiveJobState() {
        event(0, "job.state_changed", map("previousState", "Stopped", "state", "Running"));
        // The change to Stopped was never delivered; the live state says so 90 s in.
        stats.syncJobState("Stopped", START.plusSeconds(90));
        stats.syncJobState("Stopped", START.plusSeconds(500));

        assertEquals(90.0, stats.getRunningSeconds(START.plusSeconds(1000)), 1e-9);

        // And a missed change to Running starts the clock; an unknown state changes nothing.
        stats.syncJobState("Running", START.plusSeconds(1000));
        stats.syncJobState(null, START.plusSeconds(1010));
        assertEquals(110.0, stats.getRunningSeconds(START.plusSeconds(1020)), 1e-9);
    }

    @Test
    public void faultWithoutAMessageIsNamedByItsExceptionType() {
        event(1, "feeder.fault", map("feeder", feeder("A"), "exception", map("type", "NullPointerException")));
        event(2, "job.error", map());

        assertEquals("No details were given.", stats.getRecentFaults().get(0).get("message"));
        assertEquals("NullPointerException", stats.getRecentFaults().get(1).get("message"));
        assertEquals("NullPointerException", stats.getFeeder("A").getLastFault());
    }

    @Test
    public void eventsWithoutTheExpectedDataAreIgnored() {
        event(1, "feeder.fault", map());
        event(2, "feeder.feed_completed", map("feeder", "not a map"));
        event(3, "job.state_changed", map());
        event(4, "feeder.vision_calibrated", map("feeder", feeder("A")));

        assertEquals(1, stats.getFaultCount());
        assertNull(stats.getRecentFaults().get(0).get("feeder"));
        assertEquals(0.0, stats.getRunningSeconds(START.plusSeconds(100)), 1e-9);
    }
}
