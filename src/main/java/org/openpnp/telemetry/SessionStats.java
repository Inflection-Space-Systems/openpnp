package org.openpnp.telemetry;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;

/**
 * Running totals of what has happened since telemetry started: feeds and faults for each feeder,
 * the most recent faults and operator prompts, placements completed and how long the job has
 * actually been running. It is fed every event from the {@link TelemetryBus}, so the totals cover
 * the whole session even after the bus has forgotten the older events.
 */
public class SessionStats implements Consumer<TelemetryEvent> {
    public static final int MAX_RECENT_FAULTS = 200;
    /** Below this much running time a rate would be a guess. */
    private static final double MIN_SECONDS_FOR_PACE = 60;
    private static final String RUNNING = "Running";

    /** What one feeder has done. Read through {@link SessionStats#getFeeder}, which copies it. */
    public static final class FeederTally {
        private int feeds;
        private int faults;
        private String lastFault;
        private Instant lastFaultTime;

        private FeederTally copy() {
            FeederTally copy = new FeederTally();
            copy.feeds = feeds;
            copy.faults = faults;
            copy.lastFault = lastFault;
            copy.lastFaultTime = lastFaultTime;
            return copy;
        }

        public int getFeeds() {
            return feeds;
        }

        /** Faults raised while feeding or picking, and sprocket-hole measurements not applied. */
        public int getFaults() {
            return faults;
        }

        public String getLastFault() {
            return lastFault;
        }

        public Instant getLastFaultTime() {
            return lastFaultTime;
        }
    }

    private final Map<String, FeederTally> feeders = new HashMap<>();
    private final Deque<Map<String, Object>> recentFaults = new ArrayDeque<>();
    private int faultCount;
    private int feederFaultCount;
    private long placementsCompleted;
    private double runningSeconds;
    private Instant runningSince;

    @Override
    public synchronized void accept(TelemetryEvent event) {
        Map<String, Object> data = event.getData();
        switch (event.getType()) {
            case "feeder.feed_completed": {
                FeederTally tally = tally(data);
                if (tally != null) {
                    tally.feeds++;
                }
                break;
            }
            case "feeder.fault":
                feederFault(event, "Feeder fault", exceptionMessage(data));
                break;
            case "feeder.vision_calibrated": {
                Object outcome = data.get("outcome");
                if ("no_holes".equals(outcome)) {
                    feederFault(event, "Hole vision rejected", "No sprocket holes found.");
                }
                else if ("too_large".equals(outcome)) {
                    Object distance = data.get("distance");
                    feederFault(event, "Hole vision rejected", distance instanceof Number
                            ? String.format(Locale.ROOT, "A correction of %.2f mm is over the limit.",
                                    ((Number) distance).doubleValue())
                            : "The correction is over the limit.");
                }
                break;
            }
            case "job.error":
                addFault(event, "Job error", exceptionMessage(data));
                break;
            case "job.operator_action_required":
                addFault(event, "Operator prompt", exceptionMessage(data));
                break;
            case "placement.completed":
                placementsCompleted++;
                break;
            case "job.state_changed":
                stateChanged(event.getTime(), data.get("state"));
                break;
            default:
                break;
        }
    }

    /**
     * Correct the running clock from the job state as it is now. Events can be dropped when the
     * bus is overloaded; without this, a missed change to Paused or Stopped would leave the clock
     * running for good.
     */
    public synchronized void syncJobState(String state, Instant now) {
        stateChanged(now, state);
    }

    private void stateChanged(Instant time, Object state) {
        if (RUNNING.equals(state)) {
            if (runningSince == null) {
                runningSince = time;
            }
        }
        else if (state != null && runningSince != null) {
            runningSeconds += seconds(runningSince, time);
            runningSince = null;
        }
    }

    private void feederFault(TelemetryEvent event, String kind, String message) {
        feederFaultCount++;
        FeederTally tally = tally(event.getData());
        if (tally != null) {
            tally.faults++;
            tally.lastFault = message;
            tally.lastFaultTime = event.getTime();
        }
        addFault(event, kind, message);
    }

    private void addFault(TelemetryEvent event, String kind, String message) {
        Map<String, Object> feeder = asMap(event.getData().get("feeder"));
        Map<String, Object> fault = new LinkedHashMap<>();
        fault.put("seq", event.getSequence());
        fault.put("time", event.getTime().toString());
        fault.put("kind", kind);
        fault.put("feeder", feeder == null ? null : feeder.get("name"));
        fault.put("part", feeder == null ? null : feeder.get("part"));
        fault.put("message", message);
        faultCount++;
        recentFaults.addFirst(fault);
        while (recentFaults.size() > MAX_RECENT_FAULTS) {
            recentFaults.removeLast();
        }
    }

    private FeederTally tally(Map<String, Object> data) {
        Map<String, Object> feeder = asMap(data.get("feeder"));
        Object id = feeder == null ? null : feeder.get("id");
        return id == null ? null : feeders.computeIfAbsent(id.toString(), key -> new FeederTally());
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> asMap(Object value) {
        return value instanceof Map ? (Map<String, Object>) value : null;
    }

    private static String exceptionMessage(Map<String, Object> data) {
        Map<String, Object> exception = asMap(data.get("exception"));
        Object message = exception == null ? null : exception.get("message");
        if (message == null || message.toString().trim().isEmpty()) {
            // An exception without a message still has a name.
            Object type = exception == null ? null : exception.get("type");
            return type == null ? "No details were given." : type.toString();
        }
        // Messages meant for a dialog come with line breaks.
        return message.toString().trim().replaceAll("\\s+", " ");
    }

    private static double seconds(Instant from, Instant to) {
        return Math.max(0, Duration.between(from, to).toNanos() / 1e9);
    }

    /** @return a copy of what the feeder with this id has done, or null if it has done nothing. */
    public synchronized FeederTally getFeeder(String id) {
        FeederTally tally = feeders.get(id);
        return tally == null ? null : tally.copy();
    }

    /** @return the most recent faults and prompts, newest first, {@value #MAX_RECENT_FAULTS} at most. */
    public synchronized List<Map<String, Object>> getRecentFaults() {
        List<Map<String, Object>> list = new ArrayList<>();
        for (Map<String, Object> fault : recentFaults) {
            list.add(new LinkedHashMap<>(fault));
        }
        return list;
    }

    /** @return every fault and prompt since the start, including those no longer listed. */
    public synchronized int getFaultCount() {
        return faultCount;
    }

    public synchronized int getFeederFaultCount() {
        return feederFaultCount;
    }

    public synchronized long getPlacementsCompleted() {
        return placementsCompleted;
    }

    /** @return how long the job has been in the Running state, pauses and stops left out. */
    public synchronized double getRunningSeconds(Instant now) {
        return runningSeconds + (runningSince == null ? 0 : seconds(runningSince, now));
    }

    /** @return placements completed per minute of running, or null before a minute has run. */
    public synchronized Double getPlacementsPerMinute(Instant now) {
        double running = getRunningSeconds(now);
        if (running < MIN_SECONDS_FOR_PACE || placementsCompleted == 0) {
            return null;
        }
        return placementsCompleted / (running / 60.0);
    }
}
