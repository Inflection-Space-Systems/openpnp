package org.openpnp.telemetry;

import java.io.File;
import java.util.LinkedHashMap;
import java.util.Map;

import org.openpnp.machine.photon.PhotonFeeder;
import org.openpnp.model.Identifiable;
import org.openpnp.model.Job;
import org.openpnp.model.Length;
import org.openpnp.model.Location;
import org.openpnp.model.Named;
import org.openpnp.model.Part;
import org.openpnp.model.Placement;
import org.openpnp.model.PlacementsHolder;
import org.openpnp.model.PlacementsHolderLocation;
import org.openpnp.spi.Feeder;
import org.openpnp.spi.JobProcessor.JobProcessorException;
import org.openpnp.spi.Nozzle;
import org.openpnp.spi.PartAlignment.PartAlignmentOffset;

/**
 * Reduces the objects OpenPnP passes around (parts, feeders, nozzles, locations) to the handful
 * of plain values that identify them in an event or an API answer. Only getters that read a field
 * are used: nothing here may move the machine or talk to a driver.
 */
public final class ObjectDescriber {
    private ObjectDescriber() {}

    /**
     * @return a plain value for the object, or null for null and for kinds of object that have
     *         no description.
     */
    public static Object describe(Object value) {
        if (value == null || value instanceof String || value instanceof Boolean
                || value instanceof Number) {
            return value;
        }
        if (value instanceof Enum) {
            return ((Enum<?>) value).name();
        }
        if (value instanceof Location) {
            return location((Location) value);
        }
        if (value instanceof Length) {
            return length((Length) value);
        }
        if (value instanceof Part) {
            return part((Part) value);
        }
        if (value instanceof Feeder) {
            return feeder((Feeder) value);
        }
        if (value instanceof Nozzle) {
            return nozzle((Nozzle) value);
        }
        if (value instanceof Placement) {
            return placement((Placement) value);
        }
        if (value instanceof PlacementsHolderLocation) {
            return placementsHolderLocation((PlacementsHolderLocation<?>) value);
        }
        if (value instanceof Job) {
            return job((Job) value);
        }
        if (value instanceof PartAlignmentOffset) {
            PartAlignmentOffset offset = (PartAlignmentOffset) value;
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("location", location(offset.getLocation()));
            map.put("preRotated", offset.getPreRotated());
            return map;
        }
        if (value instanceof Throwable) {
            Throwable throwable = (Throwable) value;
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("type", throwable.getClass().getSimpleName());
            map.put("message", throwable.getMessage());
            if (throwable instanceof JobProcessorException) {
                // Whether the job had to stop for it, rather than carry on with other placements.
                map.put("interrupting", ((JobProcessorException) throwable).isInterrupting());
            }
            return map;
        }
        if (value instanceof Identifiable || value instanceof Named) {
            return identity(value);
        }
        return null;
    }

    public static Map<String, Object> identity(Object value) {
        if (value == null) {
            return null;
        }
        Map<String, Object> map = new LinkedHashMap<>();
        if (value instanceof Identifiable) {
            map.put("id", ((Identifiable) value).getId());
        }
        if (value instanceof Named) {
            map.put("name", ((Named) value).getName());
        }
        return map;
    }

    public static Map<String, Object> location(Location location) {
        if (location == null) {
            return null;
        }
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("x", location.getX());
        map.put("y", location.getY());
        map.put("z", location.getZ());
        map.put("rotation", location.getRotation());
        map.put("units", location.getUnits().name());
        return map;
    }

    public static Map<String, Object> length(Length length) {
        if (length == null) {
            return null;
        }
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("value", length.getValue());
        map.put("units", length.getUnits().name());
        return map;
    }

    public static Map<String, Object> part(Part part) {
        if (part == null) {
            return null;
        }
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("id", part.getId());
        map.put("name", part.getName());
        map.put("package", part.getPackage() == null ? null : part.getPackage().getId());
        map.put("height", length(part.getHeight()));
        return map;
    }

    public static Map<String, Object> feeder(Feeder feeder) {
        if (feeder == null) {
            return null;
        }
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("id", feeder.getId());
        map.put("name", feeder.getName());
        map.put("type", feeder.getClass().getSimpleName());
        map.put("enabled", feeder.isEnabled());
        map.put("part", feeder.getPart() == null ? null : feeder.getPart().getId());
        if (feeder instanceof PhotonFeeder) {
            PhotonFeeder photon = (PhotonFeeder) feeder;
            map.put("slotAddress", photon.getSlotAddress());
            map.put("hardwareId", photon.getHardwareId());
            map.put("partPitch", photon.getPartPitch());
            map.put("visionOffset", location(photon.getVisionOffset()));
        }
        return map;
    }

    public static Map<String, Object> nozzle(Nozzle nozzle) {
        if (nozzle == null) {
            return null;
        }
        Map<String, Object> map = identity(nozzle);
        map.put("nozzleTip", nozzle.getNozzleTip() == null ? null : nozzle.getNozzleTip().getName());
        map.put("part", nozzle.getPart() == null ? null : nozzle.getPart().getId());
        return map;
    }

    public static Map<String, Object> placement(Placement placement) {
        if (placement == null) {
            return null;
        }
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("id", placement.getId());
        map.put("part", placement.getPart() == null ? null : placement.getPart().getId());
        map.put("side", placement.getSide() == null ? null : placement.getSide().name());
        map.put("type", placement.getType() == null ? null : placement.getType().name());
        map.put("location", location(placement.getLocation()));
        return map;
    }

    public static Map<String, Object> placementsHolderLocation(PlacementsHolderLocation<?> holderLocation) {
        if (holderLocation == null) {
            return null;
        }
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("id", holderLocation.getUniqueId());
        PlacementsHolder<?> holder = holderLocation.getPlacementsHolder();
        map.put("name", holder == null ? null : holder.getName());
        map.put("side", holderLocation.getGlobalSide() == null ? null : holderLocation.getGlobalSide().name());
        map.put("location", location(holderLocation.getGlobalLocation()));
        return map;
    }

    public static Map<String, Object> job(Job job) {
        if (job == null) {
            return null;
        }
        Map<String, Object> map = new LinkedHashMap<>();
        File file = job.getFile();
        map.put("file", file == null ? null : file.getPath());
        return map;
    }
}
