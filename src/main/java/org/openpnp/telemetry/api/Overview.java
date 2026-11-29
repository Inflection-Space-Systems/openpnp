package org.openpnp.telemetry.api;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.openpnp.model.BoardLocation;
import org.openpnp.model.Job;
import org.openpnp.model.Placement;
import org.openpnp.spi.Feeder;
import org.openpnp.spi.Machine;
import org.openpnp.telemetry.ObjectDescriber;
import org.openpnp.telemetry.SessionStats;

/**
 * The few things worth seeing at a glance while a job runs: how far it has got and at what pace,
 * which feeders are disabled or have reported faults, and the latest faults. Built from the job
 * and feeders as they are now and from the session's running totals; nothing here changes
 * anything.
 */
final class Overview {
    static final String STATE_BLOCKING = "Disabled, job needs it";
    static final String STATE_FAULTS = "Faults";
    static final String STATE_DISABLED = "Disabled";
    private static final int RECENT_FAULTS = 50;

    private Overview() {
    }

    static Map<String, Object> read(Machine machine, Job job, SessionStats stats, Instant now) {
        Map<String, Object> map = new LinkedHashMap<>();
        Map<String, Integer> remainingByPart = new HashMap<>();
        int placements = 0;
        int placed = 0;
        List<Object> boards = new ArrayList<>();
        if (job != null) {
            for (BoardLocation boardLocation : job.getBoardLocations()) {
                int boardPlacements = 0;
                int boardPlaced = 0;
                for (Placement placement : boardLocation.getBoard().getPlacements()) {
                    if (!job.retrieveEnabledState(boardLocation, placement)
                            || placement.getType() != Placement.Type.Placement
                            || placement.getSide() != boardLocation.getGlobalSide()) {
                        continue;
                    }
                    boardPlacements++;
                    if (job.retrievePlacedStatus(boardLocation, placement.getId())) {
                        boardPlaced++;
                    }
                    else if (boardLocation.isEnabled() && placement.getPart() != null) {
                        remainingByPart.merge(placement.getPart().getId(), 1, Integer::sum);
                    }
                }
                Map<String, Object> boardMap = new LinkedHashMap<>();
                boardMap.put("id", boardLocation.getUniqueId());
                boardMap.put("side", boardLocation.getGlobalSide() == null ? null : boardLocation.getGlobalSide().name());
                boardMap.put("enabled", boardLocation.isEnabled());
                boardMap.put("placements", boardPlacements);
                boardMap.put("placed", boardPlaced);
                boards.add(boardMap);
                if (boardLocation.isEnabled()) {
                    placements += boardPlacements;
                    placed += boardPlaced;
                }
            }
        }
        map.put("progress", progress(placements, placed, stats, now));
        map.put("boards", boards);
        map.put("feeders", feeders(machine, remainingByPart, stats));

        Map<String, Object> faults = new LinkedHashMap<>();
        List<Map<String, Object>> recent = stats == null ? new ArrayList<>() : stats.getRecentFaults();
        faults.put("total", stats == null ? 0 : stats.getFaultCount());
        faults.put("fromFeeders", stats == null ? 0 : stats.getFeederFaultCount());
        faults.put("recent", recent.subList(0, Math.min(RECENT_FAULTS, recent.size())));
        map.put("faults", faults);
        return map;
    }

    private static Map<String, Object> progress(int placements, int placed, SessionStats stats, Instant now) {
        int remaining = placements - placed;
        Double perMinute = stats == null ? null : stats.getPlacementsPerMinute(now);
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("placements", placements);
        map.put("placed", placed);
        map.put("remaining", remaining);
        map.put("percent", placements == 0 ? null : round(100.0 * placed / placements));
        map.put("perMinute", perMinute == null ? null : round(perMinute));
        map.put("minutesLeft", perMinute == null ? null : Math.round(remaining / perMinute));
        map.put("runningMinutes", stats == null ? null : round(stats.getRunningSeconds(now) / 60.0));
        return map;
    }

    private static Map<String, Object> feeders(Machine machine, Map<String, Integer> remainingByPart,
            SessionStats stats) {
        List<Feeder> all = new ArrayList<>(machine.getFeeders());
        Set<String> partsOnEnabledFeeders = new HashSet<>();
        for (Feeder feeder : all) {
            if (feeder.isEnabled() && feeder.getPart() != null) {
                partsOnEnabledFeeders.add(feeder.getPart().getId());
            }
        }
        int disabled = 0;
        int faulted = 0;
        int blocking = 0;
        List<Map<String, Object>> attention = new ArrayList<>();
        for (Feeder feeder : all) {
            String part = feeder.getPart() == null ? null : feeder.getPart().getId();
            int remaining = part == null ? 0 : remainingByPart.getOrDefault(part, 0);
            SessionStats.FeederTally tally = stats == null ? null : stats.getFeeder(feeder.getId());
            int faults = tally == null ? 0 : tally.getFaults();
            // A disabled feeder only holds the job up if no enabled feeder has the same part.
            boolean isBlocking = !feeder.isEnabled() && remaining > 0 && !partsOnEnabledFeeders.contains(part);
            if (!feeder.isEnabled()) {
                disabled++;
            }
            if (faults > 0) {
                faulted++;
            }
            if (isBlocking) {
                blocking++;
            }
            if (feeder.isEnabled() && faults == 0) {
                continue;
            }
            Map<String, Object> row = ObjectDescriber.identity(feeder);
            row.put("type", feeder.getClass().getSimpleName());
            row.put("part", part);
            row.put("enabled", feeder.isEnabled());
            row.put("state", isBlocking ? STATE_BLOCKING : faults > 0 ? STATE_FAULTS : STATE_DISABLED);
            row.put("rank", isBlocking ? 0 : faults > 0 ? 1 : 2);
            row.put("remaining", remaining);
            row.put("feeds", tally == null ? 0 : tally.getFeeds());
            row.put("faults", faults);
            row.put("lastFault", tally == null ? null : tally.getLastFault());
            row.put("lastFaultTime", tally == null || tally.getLastFaultTime() == null ? null
                    : tally.getLastFaultTime().toString());
            attention.add(row);
        }
        attention.sort(Comparator.<Map<String, Object>, Integer> comparing(row -> (Integer) row.get("rank"))
                .thenComparing(row -> -(Integer) row.get("faults"))
                .thenComparing(row -> String.valueOf(row.get("name"))));
        int placementsBlocked = 0;
        for (Map.Entry<String, Integer> entry : remainingByPart.entrySet()) {
            if (!partsOnEnabledFeeders.contains(entry.getKey())) {
                placementsBlocked += entry.getValue();
            }
        }
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("total", all.size());
        map.put("disabled", disabled);
        map.put("faulted", faulted);
        map.put("blocking", blocking);
        // Placements still to do whose part is on no enabled feeder at all.
        map.put("placementsBlocked", placementsBlocked);
        map.put("attention", attention);
        return map;
    }

    private static double round(double value) {
        return Math.round(value * 10.0) / 10.0;
    }
}
