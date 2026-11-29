package org.openpnp.telemetry;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

import org.openpnp.spi.JobProcessor;
import org.openpnp.spi.Machine;
import org.openpnp.spi.MachineListener;

/**
 * Reports the machine being enabled, disabled and homed, and the status line of the job
 * processor, as telemetry events.
 */
public class MachineEventTap extends MachineListener.Adapter implements JobProcessor.TextStatusListener {
    private final TelemetryBus bus;

    public MachineEventTap(TelemetryBus bus) {
        this.bus = bus;
    }

    @Override
    public void machineEnabled(Machine machine) {
        bus.publish("machine.enabled", Collections.emptyMap());
    }

    @Override
    public void machineEnableFailed(Machine machine, String reason) {
        bus.publish("machine.enable_failed", reason(reason));
    }

    @Override
    public void machineDisabled(Machine machine, String reason) {
        bus.publish("machine.disabled", reason(reason));
    }

    @Override
    public void machineDisableFailed(Machine machine, String reason) {
        bus.publish("machine.disable_failed", reason(reason));
    }

    @Override
    public void machineHomed(Machine machine, boolean isHomed) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("homed", isHomed);
        bus.publish("machine.homed", data);
    }

    @Override
    public void textStatus(String text) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("text", text);
        bus.publish("job.status", data);
    }

    private static Map<String, Object> reason(String reason) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("reason", reason);
        return data;
    }
}
