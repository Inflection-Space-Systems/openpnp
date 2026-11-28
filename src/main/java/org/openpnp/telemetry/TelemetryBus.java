package org.openpnp.telemetry;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

import org.pmw.tinylog.Logger;

/**
 * Takes events from the machine and hands them to whoever is listening, without ever making the
 * machine wait. Publishing only numbers the event and puts it on a queue; a thread of the bus's
 * own delivers it. When listeners cannot keep up the queue fills and further events are counted
 * as dropped rather than held.
 *
 * The most recent events are also kept in memory so that a listener that connects late, or
 * reconnects, can ask for what it missed.
 */
public class TelemetryBus implements AutoCloseable {
    public static final int DEFAULT_QUEUE_CAPACITY = 10000;
    public static final int DEFAULT_RECENT_CAPACITY = 2000;

    /** Returned by {@link #subscribe}; closing it stops the deliveries. */
    public interface Subscription extends AutoCloseable {
        @Override
        void close();
    }

    private final Clock clock;
    private final String runId;
    private final int recentCapacity;
    private final Deque<TelemetryEvent> recent = new ArrayDeque<>();
    private final BlockingQueue<TelemetryEvent> queue;
    private final List<Consumer<TelemetryEvent>> subscribers = new CopyOnWriteArrayList<>();
    private final AtomicLong dropped = new AtomicLong();
    private final AtomicLong delivered = new AtomicLong();
    private final Thread dispatcher;
    private long published = 0;
    private volatile boolean running = true;

    public TelemetryBus() {
        this(Clock.systemUTC(), DEFAULT_QUEUE_CAPACITY, DEFAULT_RECENT_CAPACITY);
    }

    public TelemetryBus(Clock clock, int queueCapacity, int recentCapacity) {
        this.clock = clock;
        this.runId = Long.toString(clock.millis(), 36) + "-"
                + Integer.toString(new java.util.Random().nextInt(36 * 36 * 36), 36);
        this.recentCapacity = recentCapacity;
        this.queue = new LinkedBlockingQueue<>(queueCapacity);
        this.dispatcher = new Thread(this::dispatch, "telemetry-dispatch");
        this.dispatcher.setDaemon(true);
        this.dispatcher.start();
    }

    /**
     * Publish an event. Returns at once and never throws.
     * 
     * @return the event, or null once the bus is closed.
     */
    public TelemetryEvent publish(String type, Map<String, ?> data) {
        if (!running) {
            return null;
        }
        Map<String, Object> plain;
        try {
            plain = Json.plainMap(data);
        }
        catch (RuntimeException e) {
            Logger.warn(e, "Telemetry event {} could not be described", type);
            plain = Json.plainMap(null);
        }
        TelemetryEvent event;
        synchronized (recent) {
            event = new TelemetryEvent(++published, Instant.now(clock), type, plain);
            recent.addLast(event);
            while (recent.size() > recentCapacity) {
                recent.removeFirst();
            }
            // Queued under the same lock, so events are delivered in the order they are numbered.
            if (!queue.offer(event)) {
                dropped.incrementAndGet();
            }
        }
        return event;
    }

    public Subscription subscribe(Consumer<TelemetryEvent> subscriber) {
        subscribers.add(subscriber);
        return () -> subscribers.remove(subscriber);
    }

    /**
     * @return the events still in memory that were published after the one with the given
     *         sequence number, oldest first.
     */
    public List<TelemetryEvent> getRecent(long afterSequence) {
        List<TelemetryEvent> events = new ArrayList<>();
        synchronized (recent) {
            for (TelemetryEvent event : recent) {
                if (event.getSequence() > afterSequence) {
                    events.add(event);
                }
            }
        }
        return events;
    }

    /**
     * @return a name for this bus that differs from one run to the next. Sequence numbers start
     *         again at 1 for each bus, so a sequence number only means something with its run.
     */
    public String getRunId() {
        return runId;
    }

    public long getPublishedCount() {
        synchronized (recent) {
            return published;
        }
    }

    /** @return how many events were not delivered to subscribers because the queue was full. */
    public long getDroppedCount() {
        return dropped.get();
    }

    /**
     * Wait until everything published so far has been delivered.
     * 
     * @return false if that did not happen within the timeout.
     */
    public boolean awaitDelivery(long timeoutMillis) throws InterruptedException {
        long target = getPublishedCount();
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMillis);
        while (delivered.get() + dropped.get() < target) {
            if (System.nanoTime() > deadline) {
                return false;
            }
            Thread.sleep(2);
        }
        return true;
    }

    private void dispatch() {
        while (running || !queue.isEmpty()) {
            TelemetryEvent event;
            try {
                event = queue.poll(200, TimeUnit.MILLISECONDS);
            }
            catch (InterruptedException e) {
                continue;
            }
            if (event == null) {
                continue;
            }
            for (Consumer<TelemetryEvent> subscriber : subscribers) {
                try {
                    subscriber.accept(event);
                }
                catch (Throwable t) {
                    Logger.warn(t, "Telemetry subscriber failed on {}", event.getType());
                }
            }
            delivered.incrementAndGet();
        }
    }

    /** Stop taking events, deliver what is queued, and stop the delivery thread. */
    @Override
    public void close() {
        running = false;
        // Not interrupted: an interrupt in the middle of a file write would close the file and
        // lose the rest of the queue. The thread sees the flag within its poll timeout.
        try {
            dispatcher.join(2000);
        }
        catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
