package org.openpnp.telemetry;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

import org.openpnp.scripting.Scripting;

/**
 * Turns the events OpenPnP already raises for scripts into telemetry events. The telemetry names
 * are this package's own, so they stay the same if a scripting event is renamed. Scripting events
 * not listed here (camera captures and the like) are left out.
 */
public class ScriptingEventTap implements Scripting.EventListener {
    private static final Map<String, String> TYPES;
    static {
        Map<String, String> types = new LinkedHashMap<>();
        types.put("Job.Starting", "job.started");
        types.put("Job.Finished", "job.finished");
        types.put("Job.Error", "job.error");
        types.put("Job.Placement.Starting", "placement.started");
        types.put("Job.Placement.Complete", "placement.completed");
        types.put("Job.BeforeDiscard", "part.discard_started");
        types.put("Job.AfterDiscard", "part.discard_completed");
        types.put("Feeder.BeforeFeed", "feeder.feed_started");
        types.put("Feeder.AfterFeed", "feeder.feed_completed");
        types.put("Feeder.Fault", "feeder.fault");
        types.put("Feeder.AfterVisionCalibration", "feeder.vision_calibrated");
        types.put("Nozzle.BeforePick", "nozzle.pick_started");
        types.put("Nozzle.AfterPick", "nozzle.pick_completed");
        types.put("Nozzle.BeforePlace", "nozzle.place_started");
        types.put("Nozzle.AfterPlace", "nozzle.place_completed");
        types.put("NozzleTip.Loaded", "nozzle_tip.loaded");
        types.put("NozzleTip.Unloaded", "nozzle_tip.unloaded");
        types.put("Vision.PartAlignment.Before", "alignment.started");
        types.put("Vision.PartAlignment.After", "alignment.completed");
        TYPES = Collections.unmodifiableMap(types);
    }

    private final TelemetryBus bus;

    public ScriptingEventTap(TelemetryBus bus) {
        this.bus = bus;
    }

    /** @return the telemetry type for a scripting event, or null if it is not reported. */
    public static String getType(String scriptingEvent) {
        return TYPES.get(scriptingEvent);
    }

    @Override
    public void scriptingEvent(String event, Map<String, Object> globals) {
        String type = TYPES.get(event);
        if (type == null) {
            return;
        }
        Map<String, Object> data = new LinkedHashMap<>();
        if (globals != null) {
            for (Map.Entry<String, Object> entry : globals.entrySet()) {
                Object described = ObjectDescriber.describe(entry.getValue());
                if (described != null) {
                    data.put(entry.getKey(), described);
                }
            }
        }
        bus.publish(type, data);
    }
}
