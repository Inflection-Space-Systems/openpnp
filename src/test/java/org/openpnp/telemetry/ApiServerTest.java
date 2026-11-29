package org.openpnp.telemetry;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.image.BufferedImage;
import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.InetAddress;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import javax.imageio.ImageIO;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openpnp.model.Board;
import org.openpnp.model.BoardLocation;
import org.openpnp.model.Configuration;
import org.openpnp.model.Job;
import org.openpnp.model.Part;
import org.openpnp.model.Placement;
import org.openpnp.spi.Camera;
import org.openpnp.spi.Feeder;
import org.openpnp.spi.Machine;
import org.openpnp.telemetry.api.ApiServer;
import org.openpnp.telemetry.api.MachineSnapshot;

import com.google.common.io.Files;
import com.google.gson.Gson;

@org.junit.jupiter.api.Timeout(30)
public class ApiServerTest {
    private TelemetryBus bus;
    private SessionStats stats;
    private ApiServer server;
    private Machine machine;
    private Job job;
    private HttpClient client;

    @BeforeEach
    public void setUp() throws Exception {
        File workingDirectory = new File(Files.createTempDir(), ".openpnp");
        Configuration.initialize(workingDirectory);
        Configuration.get().load();
        machine = Configuration.get().getMachine();
        bus = new TelemetryBus();
        stats = new SessionStats();
        bus.subscribe(stats);
        server = new ApiServer(0, bus, new MachineSnapshot(machine, bus, () -> job, () -> "Stopped", stats));
        client = HttpClient.newHttpClient();
    }

    @AfterEach
    public void tearDown() {
        server.close();
        bus.close();
    }

    private URI uri(String path) {
        return URI.create("http://127.0.0.1:" + server.getPort() + path);
    }

    private HttpResponse<String> get(String path) throws Exception {
        return client.send(HttpRequest.newBuilder(uri(path)).build(), HttpResponse.BodyHandlers.ofString());
    }

    private Map<?, ?> json(HttpResponse<String> response) {
        return new Gson().fromJson(response.body(), Map.class);
    }

    private Object data(String path) throws Exception {
        HttpResponse<String> response = get(path);
        assertEquals(200, response.statusCode(), response.body());
        assertTrue(response.headers().firstValue("Content-Type").get().startsWith("application/json"));
        Map<?, ?> envelope = json(response);
        assertEquals(true, envelope.get("success"));
        assertNull(envelope.get("error"));
        return envelope.get("data");
    }

    @Test
    public void statusReportsTheMachineTheJobAndTheBus() throws Exception {
        bus.publish("e", null);

        Map<?, ?> status = (Map<?, ?>) data("/api/v1/status");

        Map<?, ?> machineState = (Map<?, ?>) status.get("machine");
        assertEquals(false, machineState.get("enabled"));
        assertEquals(false, machineState.get("homed"));
        assertEquals("Stopped", ((Map<?, ?>) status.get("job")).get("state"));
        assertNull(((Map<?, ?>) status.get("job")).get("file"));
        assertEquals(1.0, ((Map<?, ?>) status.get("telemetry")).get("published"));
        assertNotNull(status.get("version"));
    }

    @Test
    public void machineListsHeadsNozzlesAndCamerasWithLocations() throws Exception {
        Map<?, ?> described = (Map<?, ?>) data("/api/v1/machine");

        List<?> heads = (List<?>) described.get("heads");
        assertEquals(machine.getHeads().size(), heads.size());
        Map<?, ?> head = (Map<?, ?>) heads.get(0);
        List<?> nozzles = (List<?>) head.get("nozzles");
        assertEquals(machine.getHeads().get(0).getNozzles().size(), nozzles.size());
        Map<?, ?> nozzle = (Map<?, ?>) nozzles.get(0);
        assertEquals(machine.getHeads().get(0).getNozzles().get(0).getName(), nozzle.get("name"));
        assertNotNull(((Map<?, ?>) nozzle.get("location")).get("x"));
        assertFalse(((List<?>) head.get("cameras")).isEmpty());
    }

    @Test
    public void feedersAreListedWithTheirParts() throws Exception {
        List<?> feeders = (List<?>) data("/api/v1/feeders");

        assertEquals(machine.getFeeders().size(), feeders.size());
        assertFalse(feeders.isEmpty());
        Map<?, ?> feeder = (Map<?, ?>) feeders.get(0);
        assertEquals(machine.getFeeders().get(0).getName(), feeder.get("name"));
        assertEquals(machine.getFeeders().get(0).getClass().getSimpleName(), feeder.get("type"));
    }

    @Test
    public void jobReportsPlacementsAndWhichArePlaced() throws Exception {
        assertEquals(false, ((Map<?, ?>) data("/api/v1/job")).get("loaded"));

        Board board = new Board();
        board.setName("test-board");
        Part part = new Part("R0402-10K");
        for (String id : new String[] {"R1", "R2", "R3"}) {
            Placement placement = new Placement(id);
            placement.setPart(part);
            board.addPlacement(placement);
        }
        BoardLocation boardLocation = new BoardLocation(board);
        job = new Job();
        job.addBoardOrPanelLocation(boardLocation);
        job.storePlacedStatus(boardLocation, "R2", true);

        Map<?, ?> described = (Map<?, ?>) data("/api/v1/job");

        assertEquals(true, described.get("loaded"));
        assertEquals(3.0, described.get("activePlacements"));
        assertEquals(1.0, described.get("placedPlacements"));
        List<?> boards = (List<?>) described.get("boards");
        assertEquals(1, boards.size());
        List<?> placements = (List<?>) ((Map<?, ?>) boards.get(0)).get("placements");
        assertEquals(3, placements.size());
        Map<?, ?> second = (Map<?, ?>) placements.get(1);
        assertEquals("R2", second.get("id"));
        assertEquals("R0402-10K", second.get("part"));
        assertEquals(true, second.get("placed"));
        assertEquals(false, ((Map<?, ?>) placements.get(0)).get("placed"));
    }

    @Test
    public void cameraFrameIsServedAsJpeg() throws Exception {
        Camera camera = machine.getHeads().get(0).getDefaultCamera();
        HttpResponse<byte[]> response = client.send(
                HttpRequest.newBuilder(uri("/api/v1/cameras/" + camera.getId() + "/frame")).build(),
                HttpResponse.BodyHandlers.ofByteArray());

        assertEquals(200, response.statusCode());
        assertEquals("image/jpeg", response.headers().firstValue("Content-Type").get());
        BufferedImage image = ImageIO.read(new ByteArrayInputStream(response.body()));
        assertEquals(camera.getWidth(), image.getWidth());
        assertEquals(camera.getHeight(), image.getHeight());

        assertEquals(404, get("/api/v1/cameras/no-such-camera/frame").statusCode());
    }

    @Test
    public void eventsCanBeListedFromASequenceNumberWithALimit() throws Exception {
        for (int i = 0; i < 5; i++) {
            bus.publish("e" + i, Collections.singletonMap("i", i));
        }

        List<?> all = (List<?>) data("/api/v1/events");
        List<?> later = (List<?>) data("/api/v1/events?since=3");
        List<?> limited = (List<?>) data("/api/v1/events?since=1&limit=2");

        assertEquals(5, all.size());
        assertEquals(2, later.size());
        assertEquals("e3", ((Map<?, ?>) later.get(0)).get("type"));
        assertEquals(4.0, ((Map<?, ?>) later.get(0)).get("seq"));
        assertEquals(2, limited.size());
        assertEquals("e1", ((Map<?, ?>) limited.get(0)).get("type"));
        assertEquals(400, get("/api/v1/events?since=abc").statusCode());
        assertEquals(400, get("/api/v1/events?limit=0").statusCode());
    }

    @Test
    public void streamReplaysWhatWasMissedThenSendsEventsAsTheyHappen() throws Exception {
        bus.publish("before.one", null);
        bus.publish("before.two", null);

        HttpResponse<InputStream> response = client.send(
                HttpRequest.newBuilder(uri("/api/v1/events/stream"))
                        .header("Last-Event-ID", bus.getRunId() + ":1").build(),
                HttpResponse.BodyHandlers.ofInputStream());
        assertEquals(200, response.statusCode());
        assertTrue(response.headers().firstValue("Content-Type").get().startsWith("text/event-stream"));
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(response.body(), StandardCharsets.UTF_8))) {
            assertEquals(": connected", reader.readLine());
            assertEquals("", reader.readLine());
            assertEquals("id: " + bus.getRunId() + ":2", reader.readLine());
            assertEquals("event: before.two", reader.readLine());

            bus.publish("live", Collections.singletonMap("n", 7));

            String line;
            do {
                line = reader.readLine();
            }
            while (line != null && !line.equals("id: " + bus.getRunId() + ":3"));
            assertEquals("event: live", reader.readLine());
            String dataLine = reader.readLine();
            assertTrue(dataLine.startsWith("data: "), dataLine);
            Map<?, ?> event = new Gson().fromJson(dataLine.substring(6), Map.class);
            assertEquals("live", event.get("type"));
            assertEquals(7.0, ((Map<?, ?>) event.get("data")).get("n"));
        }
    }

    @Test
    public void streamWithoutAStartingPointSendsOnlyNewEvents() throws Exception {
        bus.publish("old", null);

        HttpResponse<InputStream> response = client.send(
                HttpRequest.newBuilder(uri("/api/v1/events/stream")).build(),
                HttpResponse.BodyHandlers.ofInputStream());
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(response.body(), StandardCharsets.UTF_8))) {
            assertEquals(": connected", reader.readLine());
            assertEquals("", reader.readLine());
            bus.publish("new", null);
            assertEquals("id: " + bus.getRunId() + ":2", reader.readLine());
            assertEquals("event: new", reader.readLine());
        }
    }

    @Test
    public void streamResumedWithAnIdFromAnEarlierRunStartsFromTheBeginning() throws Exception {
        bus.publish("first", null);
        bus.publish("second", null);

        HttpResponse<InputStream> response = client.send(
                HttpRequest.newBuilder(uri("/api/v1/events/stream"))
                        .header("Last-Event-ID", "earlier-run:5000").build(),
                HttpResponse.BodyHandlers.ofInputStream());
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(response.body(), StandardCharsets.UTF_8))) {
            assertEquals(": connected", reader.readLine());
            assertEquals("", reader.readLine());
            assertEquals("id: " + bus.getRunId() + ":1", reader.readLine());
            assertEquals("event: first", reader.readLine());
        }
    }

    @Test
    public void closingTheServerEndsOpenStreams() throws Exception {
        HttpResponse<InputStream> response = client.send(
                HttpRequest.newBuilder(uri("/api/v1/events/stream")).build(),
                HttpResponse.BodyHandlers.ofInputStream());
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(response.body(), StandardCharsets.UTF_8))) {
            assertEquals(": connected", reader.readLine());

            server.close();

            try {
                String line;
                do {
                    line = reader.readLine();
                }
                while (line != null);
            }
            catch (java.io.IOException e) {
                // Also an end of the stream.
            }
        }
    }

    @Test
    public void requestsMadeByWebPagesAreRefused() throws Exception {
        assertEquals(403, client.send(HttpRequest.newBuilder(uri("/api/v1/status"))
                .header("Origin", "http://localhost:" + server.getPort()).build(),
                HttpResponse.BodyHandlers.ofString()).statusCode());
        assertEquals(403, client.send(HttpRequest.newBuilder(uri("/api/v1/cameras/x/frame"))
                .header("Sec-Fetch-Site", "cross-site").build(),
                HttpResponse.BodyHandlers.ofString()).statusCode());
        assertEquals(200, client.send(HttpRequest.newBuilder(uri("/api/v1/status"))
                .header("Sec-Fetch-Site", "none").build(),
                HttpResponse.BodyHandlers.ofString()).statusCode());
    }

    @Test
    public void cameraFrameDoesNotRaiseTheCaptureScriptingEvents() throws Exception {
        List<String> raised = Collections.synchronizedList(new java.util.ArrayList<>());
        org.openpnp.scripting.Scripting.EventListener listener = (event, globals) -> raised.add(event);
        Configuration.get().getScripting().addEventListener(listener);
        try {
            Camera camera = machine.getHeads().get(0).getDefaultCamera();
            assertEquals(200, client.send(
                    HttpRequest.newBuilder(uri("/api/v1/cameras/" + camera.getId() + "/frame")).build(),
                    HttpResponse.BodyHandlers.discarding()).statusCode());
        }
        finally {
            Configuration.get().getScripting().removeEventListener(listener);
        }
        assertTrue(raised.isEmpty(), raised.toString());
    }

    @Test
    public void badlyEncodedQueryIsABadRequest() throws Exception {
        try (Socket socket = new Socket(InetAddress.getLoopbackAddress(), server.getPort())) {
            socket.getOutputStream().write(("GET /api/v1/events?since=%zz HTTP/1.1\r\nHost: localhost\r\n"
                    + "Connection: close\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
            socket.getOutputStream().flush();
            BufferedReader reader = new BufferedReader(
                    new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
            assertTrue(reader.readLine().contains(" 400 "));
        }
    }

    @Test
    public void anythingButGetIsRefused() throws Exception {
        HttpResponse<String> response = client.send(
                HttpRequest.newBuilder(uri("/api/v1/status")).POST(HttpRequest.BodyPublishers.ofString("{}")).build(),
                HttpResponse.BodyHandlers.ofString());

        assertEquals(405, response.statusCode());
        assertEquals(false, json(response).get("success"));
        assertEquals(405, client.send(
                HttpRequest.newBuilder(uri("/api/v1/status")).DELETE().build(),
                HttpResponse.BodyHandlers.ofString()).statusCode());
    }

    @Test
    public void overviewReportsProgressAndTheFeedersThatNeedAttention() throws Exception {
        List<Feeder> feeders = machine.getFeeders();
        assertTrue(feeders.size() >= 2, "the default machine has feeders to test with");
        Feeder needed = feeders.get(0);
        Feeder faulty = feeders.get(1);
        Part part = new Part("ONLY-ON-ONE-FEEDER");
        needed.setPart(part);
        needed.setEnabled(false);
        faulty.setPart(new Part("SOMETHING-ELSE"));
        faulty.setEnabled(true);
        Board board = new Board();
        for (String id : new String[] {"R1", "R2", "R3"}) {
            Placement placement = new Placement(id);
            placement.setPart(part);
            board.addPlacement(placement);
        }
        BoardLocation boardLocation = new BoardLocation(board);
        job = new Job();
        job.addBoardOrPanelLocation(boardLocation);
        job.storePlacedStatus(boardLocation, "R2", true);
        Map<String, Object> fault = new java.util.HashMap<>();
        fault.put("feeder", ObjectDescriber.feeder(faulty));
        fault.put("exception", Collections.singletonMap("message", "No part vacuum-detected after pick."));
        bus.publish("feeder.fault", fault);
        assertTrue(bus.awaitDelivery(2000));

        Map<?, ?> overview = (Map<?, ?>) data("/api/v1/overview");

        assertEquals("Stopped", ((Map<?, ?>) overview.get("job")).get("state"));
        Map<?, ?> progress = (Map<?, ?>) overview.get("progress");
        assertEquals(3.0, progress.get("placements"));
        assertEquals(1.0, progress.get("placed"));
        assertEquals(2.0, progress.get("remaining"));
        assertEquals(33.3, (Double) progress.get("percent"), 0.05);
        assertNull(progress.get("perMinute"));
        List<?> boards = (List<?>) overview.get("boards");
        assertEquals(1, boards.size());
        assertEquals(1.0, ((Map<?, ?>) boards.get(0)).get("placed"));
        Map<?, ?> feederSummary = (Map<?, ?>) overview.get("feeders");
        assertEquals((double) feeders.size(), feederSummary.get("total"));
        assertEquals(1.0, feederSummary.get("blocking"));
        assertEquals(2.0, feederSummary.get("placementsBlocked"));
        assertEquals(1.0, feederSummary.get("faulted"));
        List<?> attention = (List<?>) feederSummary.get("attention");
        Map<?, ?> first = (Map<?, ?>) attention.get(0);
        assertEquals(needed.getName(), first.get("name"));
        assertEquals("Disabled, job needs it", first.get("state"));
        assertEquals(2.0, first.get("remaining"));
        Map<?, ?> second = (Map<?, ?>) attention.get(1);
        assertEquals(faulty.getName(), second.get("name"));
        assertEquals("Faults", second.get("state"));
        assertEquals(1.0, second.get("faults"));
        assertEquals("No part vacuum-detected after pick.", second.get("lastFault"));
        Map<?, ?> faults = (Map<?, ?>) overview.get("faults");
        assertEquals(1.0, faults.get("total"));
        assertEquals("Feeder fault", ((Map<?, ?>) ((List<?>) faults.get("recent")).get(0)).get("kind"));
    }

    @Test
    public void disabledFeederIsNotBlockingWhenAnotherFeederHasItsPart() throws Exception {
        List<Feeder> feeders = machine.getFeeders();
        Part part = new Part("ON-TWO-FEEDERS");
        feeders.get(0).setPart(part);
        feeders.get(0).setEnabled(false);
        feeders.get(1).setPart(part);
        feeders.get(1).setEnabled(true);
        Board board = new Board();
        Placement placement = new Placement("R1");
        placement.setPart(part);
        board.addPlacement(placement);
        job = new Job();
        job.addBoardOrPanelLocation(new BoardLocation(board));

        Map<?, ?> feederSummary = (Map<?, ?>) ((Map<?, ?>) data("/api/v1/overview")).get("feeders");

        assertEquals(0.0, feederSummary.get("blocking"));
        assertEquals(0.0, feederSummary.get("placementsBlocked"));
        Map<?, ?> first = (Map<?, ?>) ((List<?>) feederSummary.get("attention")).get(0);
        assertEquals("Disabled", first.get("state"));
    }

    @Test
    public void overviewWithoutAJobStillAnswers() throws Exception {
        Map<?, ?> overview = (Map<?, ?>) data("/api/v1/overview");

        assertEquals(false, ((Map<?, ?>) overview.get("job")).get("loaded"));
        assertEquals(0.0, ((Map<?, ?>) overview.get("progress")).get("placements"));
        assertNull(((Map<?, ?>) overview.get("progress")).get("percent"));
    }

    @Test
    public void statusPageIsServedAtTheRoot() throws Exception {
        for (String path : new String[] {"/", "/dashboard"}) {
            HttpResponse<String> response = get(path);

            assertEquals(200, response.statusCode());
            assertTrue(response.headers().firstValue("Content-Type").get().startsWith("text/html"));
            assertTrue(response.headers().firstValue("Content-Security-Policy").get().contains("default-src 'none'"));
            assertEquals("no-store", response.headers().firstValue("Cache-Control").get());
            assertTrue(response.body().contains("api/v1/overview"), "the page reads the overview");
            assertFalse(response.body().contains("innerHTML"), "the page never writes data as HTML");
            assertTrue(response.body().contains("id=\"sound\""), "the page has the fault sound switch");
        }
    }

    @Test
    public void thePagesOwnRequestsAreAnsweredButOtherPagesAreStillRefused() throws Exception {
        String own = "http://127.0.0.1:" + server.getPort();
        assertEquals(200, client.send(HttpRequest.newBuilder(uri("/api/v1/overview"))
                .header("Sec-Fetch-Site", "same-origin").build(),
                HttpResponse.BodyHandlers.ofString()).statusCode());
        assertEquals(200, client.send(HttpRequest.newBuilder(uri("/api/v1/overview"))
                .header("Sec-Fetch-Site", "same-origin").header("Origin", own).build(),
                HttpResponse.BodyHandlers.ofString()).statusCode());
        assertEquals(403, client.send(HttpRequest.newBuilder(uri("/api/v1/overview"))
                .header("Sec-Fetch-Site", "same-site").build(),
                HttpResponse.BodyHandlers.ofString()).statusCode());
        assertEquals(403, client.send(HttpRequest.newBuilder(uri("/api/v1/overview"))
                .header("Origin", "http://127.0.0.1:" + (server.getPort() + 1)).build(),
                HttpResponse.BodyHandlers.ofString()).statusCode());
        assertEquals(403, client.send(HttpRequest.newBuilder(uri("/api/v1/overview"))
                .header("Sec-Fetch-Site", "cross-site").header("Origin", own).build(),
                HttpResponse.BodyHandlers.ofString()).statusCode());
        assertEquals(403, client.send(HttpRequest.newBuilder(uri("/"))
                .header("Sec-Fetch-Site", "cross-site").build(),
                HttpResponse.BodyHandlers.ofString()).statusCode());
    }

    @Test
    public void unknownPathsAreNotFound() throws Exception {
        assertEquals(404, get("/api/v1/nothing").statusCode());
        assertEquals(404, get("/nothing").statusCode());
        assertEquals(404, get("/api/v2/status").statusCode());
        assertEquals(8, ((List<?>) data("/api/v1")).size());
        assertEquals(8, ((List<?>) data("/api/v1/")).size());
    }

    private String rawRequest(String hostHeader) throws Exception {
        try (Socket socket = new Socket(InetAddress.getLoopbackAddress(), server.getPort())) {
            String request = "GET /api/v1/status HTTP/1.1\r\n"
                    + (hostHeader == null ? "" : "Host: " + hostHeader + "\r\n")
                    + "Connection: close\r\n\r\n";
            socket.getOutputStream().write(request.getBytes(StandardCharsets.US_ASCII));
            socket.getOutputStream().flush();
            BufferedReader reader = new BufferedReader(
                    new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
            return reader.readLine();
        }
    }

    @Test
    public void requestsAddressedToAnotherHostNameAreRefused() throws Exception {
        assertTrue(rawRequest("localhost:" + server.getPort()).contains(" 200 "));
        assertTrue(rawRequest("127.0.0.1").contains(" 200 "));
        assertTrue(rawRequest("[::1]:" + server.getPort()).contains(" 200 "));
        assertTrue(rawRequest("evil.example.com:" + server.getPort()).contains(" 403 "));
        assertTrue(rawRequest("localhost.evil.example.com").contains(" 403 "));
        assertTrue(rawRequest("127.0.0.1.evil.example.com:80").contains(" 403 "));
        assertTrue(rawRequest("localhost:80@evil.example.com").contains(" 403 "));
    }

    @Test
    public void serverListensOnTheLoopbackAddressOnly() throws Exception {
        InetAddress other = null;
        for (java.net.NetworkInterface nic : Collections.list(java.net.NetworkInterface.getNetworkInterfaces())) {
            for (InetAddress address : Collections.list(nic.getInetAddresses())) {
                if (!address.isLoopbackAddress() && address instanceof java.net.Inet4Address && nic.isUp()) {
                    other = address;
                }
            }
        }
        org.junit.jupiter.api.Assumptions.assumeTrue(other != null, "no non-loopback address to try");
        InetAddress address = other;
        org.junit.jupiter.api.Assertions.assertThrows(java.io.IOException.class, () -> {
            try (Socket socket = new Socket()) {
                socket.connect(new java.net.InetSocketAddress(address, server.getPort()), 1000);
            }
        });
    }
}
