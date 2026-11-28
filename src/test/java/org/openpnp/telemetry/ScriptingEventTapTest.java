package org.openpnp.telemetry;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.openpnp.model.Length;
import org.openpnp.model.LengthUnit;
import org.openpnp.model.Location;
import org.openpnp.model.Part;
import org.openpnp.model.Placement;
import org.openpnp.scripting.Scripting;

public class ScriptingEventTapTest {
    @Test
    public void scriptingEventsBecomeTelemetryEventsEvenWithoutAScriptsDirectory() throws Exception {
        try (TelemetryBus bus = new TelemetryBus()) {
            Scripting scripting = new Scripting(null);
            scripting.addEventListener(new ScriptingEventTap(bus));
            Part part = new Part("R0402-10K");
            part.setHeight(new Length(0.35, LengthUnit.Millimeters));
            Placement placement = new Placement("R7");
            placement.setPart(part);
            placement.setLocation(new Location(LengthUnit.Millimeters, 10, 20, 0, 90));
            Map<String, Object> globals = new HashMap<>();
            globals.put("part", part);
            globals.put("placement", placement);
            globals.put("placementLocation", new Location(LengthUnit.Millimeters, 110.5, 220.25, -3, 90));
            globals.put("jobProcessor", new Object());
            globals.put("exception", new IllegalStateException("vacuum too low"));

            scripting.on("Job.Placement.Complete", globals);

            List<TelemetryEvent> events = bus.getRecent(0);
            assertEquals(1, events.size());
            TelemetryEvent event = events.get(0);
            assertEquals("placement.completed", event.getType());
            assertEquals("R0402-10K", ((Map<?, ?>) event.getData().get("part")).get("id"));
            assertEquals(0.35, ((Map<?, ?>) ((Map<?, ?>) event.getData().get("part")).get("height")).get("value"));
            Map<?, ?> describedPlacement = (Map<?, ?>) event.getData().get("placement");
            assertEquals("R7", describedPlacement.get("id"));
            assertEquals("R0402-10K", describedPlacement.get("part"));
            Map<?, ?> location = (Map<?, ?>) event.getData().get("placementLocation");
            assertEquals(110.5, location.get("x"));
            assertEquals(-3.0, location.get("z"));
            assertEquals("Millimeters", location.get("units"));
            assertEquals("vacuum too low", ((Map<?, ?>) event.getData().get("exception")).get("message"));
            // Objects with no description are left out rather than dumped.
            assertFalse(event.getData().containsKey("jobProcessor"));
        }
    }

    @Test
    public void eventsThatAreNotReportedAndNullGlobalsAreHandled() throws Exception {
        try (TelemetryBus bus = new TelemetryBus()) {
            Scripting scripting = new Scripting(null);
            scripting.addEventListener(new ScriptingEventTap(bus));

            scripting.on("Camera.AfterCapture", new HashMap<>());
            scripting.on("Startup", null);
            scripting.on("Job.Starting", null);

            List<TelemetryEvent> events = bus.getRecent(0);
            assertEquals(1, events.size());
            assertEquals("job.started", events.get(0).getType());
            assertTrue(events.get(0).getData().isEmpty());
            assertNull(ScriptingEventTap.getType("Camera.AfterCapture"));
        }
    }

    private static TelemetryEvent raiseJobError(Exception exception) throws Exception {
        try (TelemetryBus bus = new TelemetryBus()) {
            Scripting scripting = new Scripting(null);
            scripting.addEventListener(new ScriptingEventTap(bus));
            Map<String, Object> globals = new HashMap<>();
            globals.put("exception", exception);
            scripting.on("Job.Error", globals);
            return bus.getRecent(0).get(0);
        }
    }

    @Test
    public void requestForAManualNozzleTipChangeIsNotReportedAsAnError() throws Exception {
        Exception prompt = new org.openpnp.machine.reference.ReferenceNozzle.ManualUnloadException(
                null, "Task interrupted: Please perform a manual nozzle tip N24 unload");
        Exception wrapped = new org.openpnp.spi.JobProcessor.JobProcessorException(null, prompt);
        Exception failure = new org.openpnp.spi.JobProcessor.JobProcessorException(null,
                new IllegalStateException("vacuum too low"));

        assertEquals("job.operator_action_required", raiseJobError(prompt).getType());
        TelemetryEvent wrappedEvent = raiseJobError(wrapped);
        assertEquals("job.operator_action_required", wrappedEvent.getType());
        assertTrue(((String) ((Map<?, ?>) wrappedEvent.getData().get("exception")).get("message"))
                .contains("manual nozzle tip N24 unload"));
        assertEquals(true, ((Map<?, ?>) wrappedEvent.getData().get("exception")).get("interrupting"));
        TelemetryEvent failureEvent = raiseJobError(failure);
        assertEquals("job.error", failureEvent.getType());
        assertEquals(false, ((Map<?, ?>) failureEvent.getData().get("exception")).get("interrupting"));
        assertEquals("job.error", raiseJobError(new IllegalStateException("plain")).getType());
        assertEquals("job.error", raiseJobError(null).getType());
    }

    @Test
    public void jobStateChangesAreReportedWithTheStateBeforeAndAfter() throws Exception {
        try (TelemetryBus bus = new TelemetryBus()) {
            Scripting scripting = new Scripting(null);
            scripting.addEventListener(new ScriptingEventTap(bus));
            Map<String, Object> globals = new HashMap<>();
            globals.put("previousState", "Running");
            globals.put("state", "Stopping");
            globals.put("job", null);

            scripting.on("Job.StateChanged", globals);

            TelemetryEvent event = bus.getRecent(0).get(0);
            assertEquals("job.state_changed", event.getType());
            assertEquals("Running", event.getData().get("previousState"));
            assertEquals("Stopping", event.getData().get("state"));
        }
    }

    @Test
    public void failingListenerDoesNotFailTheOperationThatRaisedTheEvent() throws Exception {
        Scripting scripting = new Scripting(null);
        int[] calls = new int[1];
        scripting.addEventListener((event, globals) -> {
            throw new IllegalStateException("broken listener");
        });
        Scripting.EventListener counting = (event, globals) -> calls[0]++;
        scripting.addEventListener(counting);

        scripting.on("Feeder.AfterFeed", new HashMap<>());
        scripting.removeEventListener(counting);
        scripting.on("Feeder.AfterFeed", new HashMap<>());

        assertEquals(1, calls[0]);
    }
}
