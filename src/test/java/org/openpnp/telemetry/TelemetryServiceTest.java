package org.openpnp.telemetry;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.io.StringWriter;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openpnp.machine.reference.ReferenceMachine;
import org.openpnp.model.Configuration;
import org.openpnp.model.Part;
import org.openpnp.scripting.Scripting;
import org.simpleframework.xml.Serializer;
import org.simpleframework.xml.core.Persister;

import com.google.gson.Gson;

@org.junit.jupiter.api.Timeout(30)
public class TelemetryServiceTest {
    private File configurationDirectory;
    private ReferenceMachine machine;
    private Scripting scripting;
    private TelemetryService service;

    @BeforeEach
    public void setUp() throws Exception {
        configurationDirectory = new File(com.google.common.io.Files.createTempDir(), ".openpnp");
        Configuration.initialize(configurationDirectory);
        Configuration.get().load();
        machine = (ReferenceMachine) Configuration.get().getMachine();
        scripting = Configuration.get().getScripting();
        service = new TelemetryService();
        service.setJobSuppliers(() -> null, () -> "Stopped");
    }

    @AfterEach
    public void tearDown() {
        service.stop();
    }

    private void raiseFeed() throws Exception {
        Map<String, Object> globals = new HashMap<>();
        globals.put("part", new Part("C0603-100N"));
        scripting.on("Feeder.AfterFeed", globals);
    }

    @Test
    public void aNewMachineHasTelemetryOffAndNothingListening() throws Exception {
        TelemetryService loaded = machine.getTelemetry();

        assertFalse(loaded.isLogEnabled());
        assertFalse(loaded.isApiEnabled());
        assertEquals(TelemetryService.DEFAULT_API_PORT, loaded.getApiPort());
        assertFalse(loaded.isRunning());
        assertEquals(-1, loaded.getListeningPort());
        assertFalse(new File(configurationDirectory, TelemetryService.LOG_DIRECTORY).exists());
    }

    @Test
    public void startingWithEverythingDisabledStartsNothing() throws Exception {
        service.start(machine, scripting, configurationDirectory);
        raiseFeed();

        assertFalse(service.isRunning());
        assertNull(service.getLogFile());
        assertFalse(new File(configurationDirectory, TelemetryService.LOG_DIRECTORY).exists());
    }

    @Test
    public void enabledLogRecordsMachineAndScriptingEvents() throws Exception {
        service.setLogEnabled(true);
        service.start(machine, scripting, configurationDirectory);

        raiseFeed();
        machine.fireMachineHomed(true);
        assertTrue(service.getBus().awaitDelivery(2000));

        List<String> lines = Files.readAllLines(service.getLogFile().toPath());
        assertEquals(2, lines.size());
        Map<?, ?> feed = new Gson().fromJson(lines.get(0), Map.class);
        assertEquals("feeder.feed_completed", feed.get("type"));
        assertEquals("C0603-100N", ((Map<?, ?>) ((Map<?, ?>) feed.get("data")).get("part")).get("id"));
        Map<?, ?> homed = new Gson().fromJson(lines.get(1), Map.class);
        assertEquals("machine.homed", homed.get("type"));
        assertEquals(true, ((Map<?, ?>) homed.get("data")).get("homed"));
        assertEquals(configurationDirectory, service.getLogFile().getParentFile().getParentFile());
        // The API was not asked for.
        assertEquals(-1, service.getListeningPort());
    }

    @Test
    public void stoppingClosesTheLogAndStopsListening() throws Exception {
        service.setLogEnabled(true);
        service.start(machine, scripting, configurationDirectory);
        raiseFeed();
        File log = service.getLogFile();

        service.stop();
        raiseFeed();
        machine.fireMachineHomed(true);

        assertFalse(service.isRunning());
        assertEquals(1, Files.readAllLines(log.toPath()).size());
    }

    @Test
    public void enabledApiAnswersAndRestartAppliesChangedSettings() throws Exception {
        int port = freePort();
        service.setApiEnabled(true);
        service.setApiPort(port);
        service.start(machine, scripting, configurationDirectory);

        assertEquals(port, service.getListeningPort());
        assertEquals(200, status(port));
        // The log was not asked for.
        assertNull(service.getLogFile());

        service.setApiEnabled(false);
        service.setLogEnabled(true);
        service.restart();

        assertEquals(-1, service.getListeningPort());
        assertThrows(java.io.IOException.class, () -> status(port));
        assertNotNull(service.getLogFile());
    }

    @Test
    public void portAlreadyInUseIsAnErrorAndLeavesNothingRunning() throws Exception {
        try (ServerSocket taken = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            service.setLogEnabled(true);
            service.setApiEnabled(true);
            service.setApiPort(taken.getLocalPort());

            assertThrows(java.io.IOException.class,
                    () -> service.start(machine, scripting, configurationDirectory));

            assertFalse(service.isRunning());
            assertNull(service.getLogFile());
            raiseFeed();
        }
    }

    @Test
    public void portOutsideTheValidRangeIsRefused() {
        assertThrows(IllegalArgumentException.class, () -> service.setApiPort(0));
        assertThrows(IllegalArgumentException.class, () -> service.setApiPort(65536));
        assertEquals(TelemetryService.DEFAULT_API_PORT, service.getApiPort());
    }

    @Test
    public void settingsAreSavedWithTheMachineAndReadBack() throws Exception {
        service.setLogEnabled(true);
        service.setApiEnabled(true);
        service.setApiPort(9123);
        Serializer serializer = new Persister();
        StringWriter xml = new StringWriter();
        serializer.write(service, xml);

        TelemetryService read = serializer.read(TelemetryService.class, xml.toString());

        assertTrue(read.isLogEnabled());
        assertTrue(read.isApiEnabled());
        assertEquals(9123, read.getApiPort());
        assertFalse(read.isRunning());
        TelemetryService defaults = serializer.read(TelemetryService.class, "<telemetry/>");
        assertFalse(defaults.isLogEnabled());
        assertFalse(defaults.isApiEnabled());
    }

    private static int freePort() throws Exception {
        try (ServerSocket socket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            return socket.getLocalPort();
        }
    }

    private static int status(int port) throws Exception {
        return HttpClient.newHttpClient().send(
                HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/v1/status")).build(),
                HttpResponse.BodyHandlers.ofString()).statusCode();
    }
}
