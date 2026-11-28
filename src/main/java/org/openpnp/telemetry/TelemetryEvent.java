package org.openpnp.telemetry;

import java.time.Instant;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * One thing that happened on the machine: a feed, a pick, a placement, a job starting. Events are
 * immutable, numbered in the order they were published and carry only plain values (strings,
 * numbers, booleans, lists and maps of those), so they can be written as JSON as they are.
 */
public final class TelemetryEvent {
    private final long sequence;
    private final Instant time;
    private final String type;
    private final Map<String, Object> data;

    TelemetryEvent(long sequence, Instant time, String type, Map<String, Object> data) {
        this.sequence = sequence;
        this.time = time;
        this.type = type;
        this.data = Collections.unmodifiableMap(data);
    }

    public long getSequence() {
        return sequence;
    }

    public Instant getTime() {
        return time;
    }

    public String getType() {
        return type;
    }

    public Map<String, Object> getData() {
        return data;
    }

    public Map<String, Object> toMap() {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("seq", sequence);
        map.put("time", time.toString());
        map.put("type", type);
        map.put("data", data);
        return map;
    }

    public String toJson() {
        return Json.write(toMap());
    }

    @Override
    public String toString() {
        return toJson();
    }
}
