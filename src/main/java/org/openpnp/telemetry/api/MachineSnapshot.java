package org.openpnp.telemetry.api;

import java.awt.image.BufferedImage;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

import org.openpnp.Main;
import org.openpnp.model.BoardLocation;
import org.openpnp.model.Job;
import org.openpnp.model.Placement;
import org.openpnp.spi.Actuator;
import org.openpnp.spi.Camera;
import org.openpnp.spi.Feeder;
import org.openpnp.spi.Head;
import org.openpnp.spi.Machine;
import org.openpnp.spi.Nozzle;
import org.openpnp.telemetry.ObjectDescriber;
import org.openpnp.telemetry.SessionStats;
import org.openpnp.telemetry.TelemetryBus;

/**
 * Reads the present state of the machine, the loaded job and the feeders for the API. Everything
 * here is read from memory: no call moves the machine, sends a command to a driver or changes the
 * configuration, and none runs a script. {@link #captureFrame} takes a frame from a camera the
 * way the camera view on screen does.
 *
 * The values are read on the caller's thread while the machine and the screen may be changing
 * them. A list that changes while it is being read is read again; single values may be a moment
 * out of date.
 */
public class MachineSnapshot {
    private final Machine machine;
    private final TelemetryBus bus;
    private final Supplier<Job> jobSupplier;
    private final Supplier<String> jobStateSupplier;
    private final SessionStats stats;

    public MachineSnapshot(Machine machine, TelemetryBus bus, Supplier<Job> jobSupplier,
            Supplier<String> jobStateSupplier) {
        this(machine, bus, jobSupplier, jobStateSupplier, null);
    }

    /**
     * @param stats the session's running totals, for {@link #overview}; null leaves the overview
     *        without faults and pace.
     */
    public MachineSnapshot(Machine machine, TelemetryBus bus, Supplier<Job> jobSupplier,
            Supplier<String> jobStateSupplier, SessionStats stats) {
        this.machine = machine;
        this.bus = bus;
        this.jobSupplier = jobSupplier;
        this.jobStateSupplier = jobStateSupplier;
        this.stats = stats;
    }

    /**
     * @return the status, with progress through the job, the feeders that are disabled or have
     *         reported faults, and the latest faults: what the built-in status page shows.
     */
    public Map<String, Object> overview() {
        return readConsistently(() -> {
            Map<String, Object> map = status();
            Job job = jobSupplier.get();
            @SuppressWarnings("unchecked")
            Map<String, Object> jobState = (Map<String, Object>) map.get("job");
            jobState.put("loaded", job != null);
            Instant now = Instant.now();
            if (stats != null) {
                stats.syncJobState(jobStateSupplier.get(), now);
            }
            map.putAll(Overview.read(machine, job, stats, now));
            return map;
        });
    }

    public Map<String, Object> status() {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("version", Main.getVersion());
        map.put("time", Instant.now().toString());

        Map<String, Object> machineState = new LinkedHashMap<>();
        machineState.put("enabled", machine.isEnabled());
        machineState.put("homed", machine.isHomed());
        machineState.put("busy", machine.isBusy());
        map.put("machine", machineState);

        Job job = jobSupplier.get();
        Map<String, Object> jobState = new LinkedHashMap<>();
        jobState.put("state", jobStateSupplier.get());
        jobState.put("file", job == null || job.getFile() == null ? null : job.getFile().getPath());
        map.put("job", jobState);

        Map<String, Object> telemetry = new LinkedHashMap<>();
        telemetry.put("run", bus.getRunId());
        telemetry.put("published", bus.getPublishedCount());
        telemetry.put("dropped", bus.getDroppedCount());
        map.put("telemetry", telemetry);
        return map;
    }

    public Map<String, Object> machine() {
        return readConsistently(this::readMachine);
    }

    private Map<String, Object> readMachine() {
        Map<String, Object> map = new LinkedHashMap<>();
        List<Object> heads = new ArrayList<>();
        for (Head head : machine.getHeads()) {
            Map<String, Object> headMap = ObjectDescriber.identity(head);
            List<Object> nozzles = new ArrayList<>();
            for (Nozzle nozzle : head.getNozzles()) {
                Map<String, Object> nozzleMap = ObjectDescriber.nozzle(nozzle);
                nozzleMap.put("location", ObjectDescriber.location(nozzle.getLocation()));
                nozzles.add(nozzleMap);
            }
            headMap.put("nozzles", nozzles);
            headMap.put("cameras", cameras(head.getCameras()));
            List<Object> actuators = new ArrayList<>();
            for (Actuator actuator : head.getActuators()) {
                actuators.add(ObjectDescriber.identity(actuator));
            }
            headMap.put("actuators", actuators);
            heads.add(headMap);
        }
        map.put("heads", heads);
        map.put("cameras", cameras(machine.getCameras()));
        return map;
    }

    private static List<Object> cameras(List<Camera> cameras) {
        List<Object> list = new ArrayList<>();
        for (Camera camera : cameras) {
            Map<String, Object> cameraMap = ObjectDescriber.identity(camera);
            cameraMap.put("looking", camera.getLooking() == null ? null : camera.getLooking().name());
            cameraMap.put("location", ObjectDescriber.location(camera.getLocation()));
            cameraMap.put("unitsPerPixel", ObjectDescriber.location(camera.getUnitsPerPixel()));
            list.add(cameraMap);
        }
        return list;
    }

    private static final int READ_ATTEMPTS = 5;

    private static <T> T readConsistently(Supplier<T> reader) {
        // The job and machine threads change what is read here without locks. A read that trips
        // over a change, whichever way it shows, is simply made again.
        RuntimeException last = null;
        for (int attempt = 0; attempt < READ_ATTEMPTS; attempt++) {
            try {
                return reader.get();
            }
            catch (RuntimeException e) {
                last = e;
            }
        }
        throw last;
    }

    public Map<String, Object> job() {
        return readConsistently(this::readJob);
    }

    private Map<String, Object> readJob() {
        Job job = jobSupplier.get();
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("state", jobStateSupplier.get());
        if (job == null) {
            map.put("loaded", false);
            return map;
        }
        map.put("loaded", true);
        map.put("file", job.getFile() == null ? null : job.getFile().getPath());
        map.put("dirty", job.isDirty());
        int total = 0;
        int placed = 0;
        List<Object> boards = new ArrayList<>();
        for (BoardLocation boardLocation : job.getBoardLocations()) {
            Map<String, Object> boardMap = ObjectDescriber.placementsHolderLocation(boardLocation);
            boardMap.put("enabled", boardLocation.isEnabled());
            List<Object> placements = new ArrayList<>();
            for (Placement placement : boardLocation.getBoard().getPlacements()) {
                Map<String, Object> placementMap = ObjectDescriber.placement(placement);
                boolean enabled = job.retrieveEnabledState(boardLocation, placement);
                boolean isPlaced = job.retrievePlacedStatus(boardLocation, placement.getId());
                placementMap.put("enabled", enabled);
                placementMap.put("placed", isPlaced);
                placements.add(placementMap);
                if (boardLocation.isEnabled() && enabled && placement.getType() == Placement.Type.Placement
                        && placement.getSide() == boardLocation.getGlobalSide()) {
                    total++;
                    if (isPlaced) {
                        placed++;
                    }
                }
            }
            boardMap.put("placements", placements);
            boards.add(boardMap);
        }
        map.put("activePlacements", total);
        map.put("placedPlacements", placed);
        map.put("boards", boards);
        return map;
    }

    public List<Object> feeders() {
        return readConsistently(this::readFeeders);
    }

    private List<Object> readFeeders() {
        List<Object> list = new ArrayList<>();
        for (Feeder feeder : machine.getFeeders()) {
            list.add(ObjectDescriber.feeder(feeder));
        }
        return list;
    }

    /**
     * @return a frame from the camera with the given id or name as it is now, without moving it,
     *         switching its light, waiting for it to settle or raising the capture scripting
     *         events; null if there is no such camera.
     */
    public BufferedImage captureFrame(String idOrName) throws Exception {
        Camera camera = findCamera(idOrName);
        return camera == null ? null : camera.captureTransformed();
    }

    private Camera findCamera(String idOrName) {
        List<Camera> cameras = new ArrayList<>(machine.getCameras());
        for (Head head : machine.getHeads()) {
            cameras.addAll(head.getCameras());
        }
        for (Camera camera : cameras) {
            if (idOrName.equals(camera.getId()) || idOrName.equals(camera.getName())) {
                return camera;
            }
        }
        return null;
    }
}
