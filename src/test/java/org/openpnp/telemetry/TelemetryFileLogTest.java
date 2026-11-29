package org.openpnp.telemetry;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.google.gson.Gson;

public class TelemetryFileLogTest {
    @TempDir
    Path directory;

    @Test
    public void eachEventIsOneLineOfJsonReadableWhileTheLogIsOpen() throws Exception {
        File logDirectory = new File(directory.toFile(), "telemetry");
        try (TelemetryBus bus = new TelemetryBus();
                TelemetryFileLog log = new TelemetryFileLog(logDirectory, Instant.now())) {
            bus.subscribe(log);
            bus.publish("feeder.feed_completed", Collections.singletonMap("feeder", "PF08-001"));
            bus.publish("text", Collections.singletonMap("text", "line one\nline two µm"));
            assertTrue(bus.awaitDelivery(2000));

            List<String> lines = Files.readAllLines(log.getFile().toPath(), StandardCharsets.UTF_8);

            assertEquals(2, lines.size());
            Map<?, ?> first = new Gson().fromJson(lines.get(0), Map.class);
            assertEquals("feeder.feed_completed", first.get("type"));
            assertEquals("PF08-001", ((Map<?, ?>) first.get("data")).get("feeder"));
            Map<?, ?> second = new Gson().fromJson(lines.get(1), Map.class);
            assertEquals("line one\nline two µm", ((Map<?, ?>) second.get("data")).get("text"));
            assertTrue(log.getFile().getName().matches("telemetry_\\d{4}-\\d\\d-\\d\\d_\\d\\d-\\d\\d-\\d\\d\\.jsonl"),
                    log.getFile().getName());
        }
    }

    @Test
    public void logsOpenedInTheSameSecondGetSeparateFiles() throws Exception {
        Instant now = Instant.now();
        try (TelemetryFileLog first = new TelemetryFileLog(directory.toFile(), now);
                TelemetryFileLog second = new TelemetryFileLog(directory.toFile(), now)) {
            assertNotEquals(first.getFile(), second.getFile());
        }
    }

    @Test
    public void eventsAfterCloseAreIgnored() throws Exception {
        TelemetryFileLog log = new TelemetryFileLog(directory.toFile(), Instant.now());
        try (TelemetryBus bus = new TelemetryBus()) {
            log.accept(bus.publish("one", null));
            log.close();
            log.accept(bus.publish("two", null));
            log.close();
        }
        assertEquals(1, Files.readAllLines(log.getFile().toPath()).size());
    }

    @Test
    public void directoryThatCannotBeCreatedIsAnError() throws Exception {
        File notADirectory = new File(directory.toFile(), "file");
        assertTrue(notADirectory.createNewFile());
        assertThrows(IOException.class,
                () -> new TelemetryFileLog(new File(notADirectory, "telemetry"), Instant.now()));
    }
}
