package org.openpnp.telemetry.api;

import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.Semaphore;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import javax.imageio.ImageIO;

import org.openpnp.telemetry.Json;
import org.openpnp.telemetry.TelemetryBus;
import org.openpnp.telemetry.TelemetryEvent;
import org.pmw.tinylog.Logger;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

/**
 * A read-only HTTP API on this computer's loopback address: the state of the machine, the job and
 * the feeders as JSON, camera frames as JPEG, and telemetry events as a list or a live stream.
 * At its root it serves a status page that shows the overview and refreshes itself.
 *
 * It answers GET only and listens only on the loopback address. Two checks keep other web pages
 * out, since a browser on this computer can reach the loopback address too: requests whose Host
 * header names anything but this computer are refused (a page reaching it under another name),
 * and so are requests a browser marks as coming from any page but the status page itself (an
 * Origin that is not this server, or Sec-Fetch-Site other than "none" or "same-origin"). There
 * is no login: any program running on this computer can read from it.
 */
public class ApiServer implements AutoCloseable {
    public static final String PREFIX = "/api/v1";
    static final int MAX_STREAMS = 8;
    static final int MAX_THREADS = MAX_STREAMS + 8;
    static final int DEFAULT_EVENT_LIMIT = 500;
    private static final String PAGE_RESOURCE = "status-page.html";
    private static final int STREAM_QUEUE_CAPACITY = 2000;
    private static final long HEARTBEAT_MILLIS = 15000;

    private final TelemetryBus bus;
    private final MachineSnapshot snapshot;
    private final HttpServer server;
    private final ExecutorService executor;
    private final AtomicInteger streams = new AtomicInteger();
    /** One frame at a time: a capture and a JPEG encode are the only costly things served. */
    private final Semaphore frames = new Semaphore(1);
    private volatile boolean running = true;

    /**
     * @param port the port to listen on; 0 takes any free port.
     */
    public ApiServer(int port, TelemetryBus bus, MachineSnapshot snapshot) throws IOException {
        this.bus = bus;
        this.snapshot = snapshot;
        this.server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), port), 0);
        AtomicInteger threadNumber = new AtomicInteger();
        // A fixed ceiling on threads; requests beyond it wait their turn.
        ThreadPoolExecutor pool = new ThreadPoolExecutor(MAX_THREADS, MAX_THREADS, 60, TimeUnit.SECONDS,
                new LinkedBlockingQueue<>(), runnable -> {
                    Thread thread = new Thread(runnable, "telemetry-api-" + threadNumber.incrementAndGet());
                    thread.setDaemon(true);
                    return thread;
                });
        pool.allowCoreThreadTimeOut(true);
        this.executor = pool;
        server.setExecutor(executor);
        server.createContext("/", this::handle);
        server.start();
    }

    public int getPort() {
        return server.getAddress().getPort();
    }

    @Override
    public void close() {
        running = false;
        server.stop(0);
        executor.shutdownNow();
    }

    private void handle(HttpExchange exchange) throws IOException {
        try {
            if (!isLocalHost(exchange.getRequestHeaders().getFirst("Host"))) {
                sendError(exchange, 403, "This API only answers requests addressed to localhost.");
                return;
            }
            if (isFromWebPage(exchange)) {
                sendError(exchange, 403, "This API does not answer requests made by web pages.");
                return;
            }
            if (!"GET".equals(exchange.getRequestMethod())) {
                exchange.getResponseHeaders().set("Allow", "GET");
                sendError(exchange, 405, "This API is read-only: only GET is supported.");
                return;
            }
            route(exchange);
        }
        catch (IOException e) {
            // The client went away; nothing to answer.
            Logger.trace(e, "Telemetry API client disconnected");
        }
        catch (Exception e) {
            Logger.warn(e, "Telemetry API request {} failed", exchange.getRequestURI());
            sendError(exchange, 500, "The request failed; see the OpenPnP log.");
        }
        finally {
            exchange.close();
        }
    }

    private void route(HttpExchange exchange) throws Exception {
        String path = exchange.getRequestURI().getPath();
        if (path.endsWith("/") && path.length() > 1) {
            path = path.substring(0, path.length() - 1);
        }
        if (path.equals("/") || path.equals("/dashboard")) {
            sendPage(exchange);
            return;
        }
        if (!path.startsWith(PREFIX)) {
            sendError(exchange, 404, "Not found. The API is under " + PREFIX + ".");
            return;
        }
        String rest = path.substring(PREFIX.length());
        Map<String, String> query;
        try {
            query = parseQuery(exchange.getRequestURI().getRawQuery());
        }
        catch (IllegalArgumentException e) {
            sendError(exchange, 400, "The query string is not validly encoded.");
            return;
        }
        if (rest.isEmpty()) {
            sendData(exchange, index());
        }
        else if (rest.equals("/status")) {
            sendData(exchange, snapshot.status());
        }
        else if (rest.equals("/overview")) {
            sendData(exchange, snapshot.overview());
        }
        else if (rest.equals("/machine")) {
            sendData(exchange, snapshot.machine());
        }
        else if (rest.equals("/job")) {
            sendData(exchange, snapshot.job());
        }
        else if (rest.equals("/feeders")) {
            sendData(exchange, snapshot.feeders());
        }
        else if (rest.equals("/events")) {
            sendEvents(exchange, query);
        }
        else if (rest.equals("/events/stream")) {
            streamEvents(exchange, query);
        }
        else if (rest.startsWith("/cameras/") && rest.endsWith("/frame")) {
            String camera = rest.substring("/cameras/".length(), rest.length() - "/frame".length());
            sendFrame(exchange, camera);
        }
        else {
            sendError(exchange, 404, "Not found. GET " + PREFIX + " lists what there is.");
        }
    }

    private static List<String> index() {
        return Arrays.asList(
                PREFIX + "/status",
                PREFIX + "/overview",
                PREFIX + "/machine",
                PREFIX + "/job",
                PREFIX + "/feeders",
                PREFIX + "/cameras/{id or name}/frame",
                PREFIX + "/events?since={seq}&limit={n}",
                PREFIX + "/events/stream?since={seq}");
    }

    /**
     * @return whether a browser marks the request as made by a web page other than the status
     *         page this server serves itself. That page's own requests are same-origin; when a
     *         browser adds an Origin header to them it is this server's own address.
     */
    private static boolean isFromWebPage(HttpExchange exchange) {
        String site = exchange.getRequestHeaders().getFirst("Sec-Fetch-Site");
        if (site != null && !site.trim().equalsIgnoreCase("none")
                && !site.trim().equalsIgnoreCase("same-origin")) {
            return true;
        }
        String origin = exchange.getRequestHeaders().getFirst("Origin");
        String host = exchange.getRequestHeaders().getFirst("Host");
        return origin != null && !origin.trim().equalsIgnoreCase("http://" + (host == null ? "" : host.trim()));
    }

    /** The status page: one file, with its script and styles inside it. */
    private static byte[] readPage() throws IOException {
        try (InputStream in = ApiServer.class.getResourceAsStream(PAGE_RESOURCE)) {
            if (in == null) {
                throw new IOException("The status page " + PAGE_RESOURCE + " is missing from this build.");
            }
            return in.readAllBytes();
        }
    }

    private void sendPage(HttpExchange exchange) throws IOException {
        byte[] bytes = readPage();
        exchange.getResponseHeaders().set("Content-Type", "text/html; charset=utf-8");
        exchange.getResponseHeaders().set("Cache-Control", "no-store");
        // The page may run its own script and read this server, and nothing else at all.
        exchange.getResponseHeaders().set("Content-Security-Policy",
                "default-src 'none'; script-src 'unsafe-inline'; style-src 'unsafe-inline'; "
                        + "connect-src 'self'; img-src 'self'; base-uri 'none'; form-action 'none'; "
                        + "frame-ancestors 'none'");
        exchange.getResponseHeaders().set("X-Content-Type-Options", "nosniff");
        exchange.getResponseHeaders().set("Referrer-Policy", "no-referrer");
        exchange.sendResponseHeaders(200, bytes.length);
        exchange.getResponseBody().write(bytes);
    }

    static boolean isLocalHost(String hostHeader) {
        if (hostHeader == null) {
            return false;
        }
        String host = hostHeader.trim().toLowerCase();
        if (host.startsWith("[")) {
            int end = host.indexOf(']');
            return end > 0 && host.substring(0, end + 1).equals("[::1]")
                    && isPortSuffix(host.substring(end + 1));
        }
        int colon = host.indexOf(':');
        String name = colon < 0 ? host : host.substring(0, colon);
        return (name.equals("localhost") || name.equals("127.0.0.1"))
                && isPortSuffix(colon < 0 ? "" : host.substring(colon));
    }

    private static boolean isPortSuffix(String suffix) {
        return suffix.isEmpty() || suffix.matches(":\\d{1,5}");
    }

    static Map<String, String> parseQuery(String rawQuery) {
        Map<String, String> query = new LinkedHashMap<>();
        if (rawQuery == null || rawQuery.isEmpty()) {
            return query;
        }
        for (String pair : rawQuery.split("&")) {
            int equals = pair.indexOf('=');
            String key = equals < 0 ? pair : pair.substring(0, equals);
            String value = equals < 0 ? "" : pair.substring(equals + 1);
            query.put(URLDecoder.decode(key, StandardCharsets.UTF_8),
                    URLDecoder.decode(value, StandardCharsets.UTF_8));
        }
        return query;
    }

    private static long parseLong(Map<String, String> query, String name, long fallback, long min) {
        String value = query.get(name);
        if (value == null || value.isEmpty()) {
            return fallback;
        }
        long parsed;
        try {
            parsed = Long.parseLong(value);
        }
        catch (NumberFormatException e) {
            throw new BadRequestException("Parameter " + name + " must be a whole number.");
        }
        if (parsed < min) {
            throw new BadRequestException("Parameter " + name + " must be at least " + min + ".");
        }
        return parsed;
    }

    @SuppressWarnings("serial")
    private static class BadRequestException extends RuntimeException {
        BadRequestException(String message) {
            super(message);
        }
    }

    private void sendEvents(HttpExchange exchange, Map<String, String> query) throws IOException {
        long since;
        long limit;
        try {
            since = parseLong(query, "since", 0, 0);
            limit = parseLong(query, "limit", DEFAULT_EVENT_LIMIT, 1);
        }
        catch (BadRequestException e) {
            sendError(exchange, 400, e.getMessage());
            return;
        }
        List<TelemetryEvent> events = bus.getRecent(since);
        List<Object> list = new ArrayList<>();
        for (TelemetryEvent event : events.subList(0, (int) Math.min(limit, events.size()))) {
            list.add(event.toMap());
        }
        sendData(exchange, list);
    }

    /**
     * Sends events as they happen, as server-sent events. A client that reconnects says where it
     * got to (the Last-Event-ID header, or since=) and is first sent what it missed, as far back
     * as the bus still remembers.
     */
    private void streamEvents(HttpExchange exchange, Map<String, String> query) throws IOException {
        long since = -1;
        try {
            String lastEventId = exchange.getRequestHeaders().getFirst("Last-Event-ID");
            if (query.containsKey("since")) {
                since = parseLong(query, "since", 0, 0);
            }
            else if (lastEventId != null) {
                since = sequenceOfThisRun(lastEventId.trim());
            }
        }
        catch (BadRequestException e) {
            sendError(exchange, 400, e.getMessage());
            return;
        }
        if (streams.incrementAndGet() > MAX_STREAMS) {
            streams.decrementAndGet();
            sendError(exchange, 503, "Too many event streams are open (" + MAX_STREAMS + " at most).");
            return;
        }
        BlockingQueue<TelemetryEvent> queue = new LinkedBlockingQueue<>(STREAM_QUEUE_CAPACITY);
        AtomicLong missed = new AtomicLong();
        // Subscribed before the starting point is read, so nothing published in between is
        // missed; events seen twice are skipped by their sequence number.
        try (TelemetryBus.Subscription subscription = bus.subscribe(event -> {
            if (!queue.offer(event)) {
                missed.incrementAndGet();
            }
        })) {
            long lastSent = since < 0 ? bus.getPublishedCount() : since;
            exchange.getResponseHeaders().set("Content-Type", "text/event-stream; charset=utf-8");
            exchange.getResponseHeaders().set("Cache-Control", "no-store");
            exchange.sendResponseHeaders(200, 0);
            OutputStream out = exchange.getResponseBody();
            out.write(": connected\n\n".getBytes(StandardCharsets.UTF_8));
            out.flush();
            if (since >= 0) {
                for (TelemetryEvent event : bus.getRecent(since)) {
                    writeEvent(out, event);
                    lastSent = event.getSequence();
                }
            }
            long lastWrite = System.currentTimeMillis();
            while (running) {
                long gap = missed.getAndSet(0);
                if (gap > 0) {
                    // The client read too slowly and events were left out; tell it so, so that
                    // it can fetch them from /events rather than believe it has them all.
                    out.write(("event: stream.gap\ndata: {\"dropped\":" + gap + "}\n\n")
                            .getBytes(StandardCharsets.UTF_8));
                    out.flush();
                }
                TelemetryEvent event = queue.poll(500, TimeUnit.MILLISECONDS);
                if (event != null) {
                    if (event.getSequence() > lastSent) {
                        writeEvent(out, event);
                        lastSent = event.getSequence();
                        lastWrite = System.currentTimeMillis();
                    }
                }
                else if (System.currentTimeMillis() - lastWrite > HEARTBEAT_MILLIS) {
                    // Also how a client that has gone away is noticed: the write fails.
                    out.write(": keep-alive\n\n".getBytes(StandardCharsets.UTF_8));
                    out.flush();
                    lastWrite = System.currentTimeMillis();
                }
            }
        }
        catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        finally {
            streams.decrementAndGet();
        }
    }

    /**
     * @return the sequence number in an event id this server sent ("run:sequence"), or 0, meaning
     *         everything still remembered, when the id is from an earlier run: its numbers mean
     *         nothing now.
     */
    private long sequenceOfThisRun(String eventId) {
        int colon = eventId.lastIndexOf(':');
        if (colon < 0 || !eventId.substring(0, colon).equals(bus.getRunId())) {
            return 0;
        }
        try {
            return Math.max(0, Long.parseLong(eventId.substring(colon + 1)));
        }
        catch (NumberFormatException e) {
            return 0;
        }
    }

    private void writeEvent(OutputStream out, TelemetryEvent event) throws IOException {
        String message = "id: " + bus.getRunId() + ":" + event.getSequence() + "\nevent: " + event.getType() + "\ndata: "
                + event.toJson() + "\n\n";
        out.write(message.getBytes(StandardCharsets.UTF_8));
        out.flush();
    }

    private void sendFrame(HttpExchange exchange, String camera) throws Exception {
        if (!frames.tryAcquire(5, TimeUnit.SECONDS)) {
            sendError(exchange, 503, "Another camera frame is still being served; try again.");
            return;
        }
        BufferedImage image;
        try {
            image = snapshot.captureFrame(camera);
        }
        finally {
            frames.release();
        }
        if (image == null) {
            sendError(exchange, 404, "There is no camera with the id or name " + camera + ".");
            return;
        }
        // JPEG has no alpha channel; ImageIO writes nothing at all for an image that has one.
        BufferedImage rgb = new BufferedImage(image.getWidth(), image.getHeight(), BufferedImage.TYPE_INT_RGB);
        Graphics2D graphics = rgb.createGraphics();
        graphics.drawImage(image, 0, 0, null);
        graphics.dispose();
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        if (!ImageIO.write(rgb, "jpg", bytes)) {
            throw new IOException("No JPEG writer is available.");
        }
        exchange.getResponseHeaders().set("Content-Type", "image/jpeg");
        exchange.getResponseHeaders().set("Cache-Control", "no-store");
        exchange.sendResponseHeaders(200, bytes.size());
        exchange.getResponseBody().write(bytes.toByteArray());
    }

    private static void sendData(HttpExchange exchange, Object data) throws IOException {
        Map<String, Object> envelope = new LinkedHashMap<>();
        envelope.put("success", true);
        envelope.put("data", Json.plain(data));
        envelope.put("error", null);
        sendJson(exchange, 200, envelope);
    }

    private static void sendError(HttpExchange exchange, int status, String message) throws IOException {
        Map<String, Object> envelope = new LinkedHashMap<>();
        envelope.put("success", false);
        envelope.put("data", null);
        envelope.put("error", message);
        sendJson(exchange, status, envelope);
    }

    private static void sendJson(HttpExchange exchange, int status, Object body) throws IOException {
        byte[] bytes = Json.write(body).getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        exchange.getResponseHeaders().set("Cache-Control", "no-store");
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
    }
}
