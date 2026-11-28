package org.openpnp.telemetry;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Clock;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;

import com.google.gson.Gson;

@org.junit.jupiter.api.Timeout(30)
public class TelemetryBusTest {
    private static Map<String, Object> data(String key, Object value) {
        Map<String, Object> map = new HashMap<>();
        map.put(key, value);
        return map;
    }

    @Test
    public void eventsAreNumberedAndDeliveredInOrder() throws Exception {
        try (TelemetryBus bus = new TelemetryBus()) {
            List<TelemetryEvent> seen = Collections.synchronizedList(new ArrayList<>());
            bus.subscribe(seen::add);

            for (int i = 0; i < 200; i++) {
                bus.publish("test.event", data("i", i));
            }

            assertTrue(bus.awaitDelivery(2000));
            assertEquals(200, seen.size());
            for (int i = 0; i < 200; i++) {
                assertEquals(i + 1, seen.get(i).getSequence());
                assertEquals(i, seen.get(i).getData().get("i"));
            }
            assertEquals(200, bus.getPublishedCount());
            assertEquals(0, bus.getDroppedCount());
        }
    }

    @Test
    public void closedSubscriptionReceivesNothingMore() throws Exception {
        try (TelemetryBus bus = new TelemetryBus()) {
            List<TelemetryEvent> seen = Collections.synchronizedList(new ArrayList<>());
            TelemetryBus.Subscription subscription = bus.subscribe(seen::add);
            bus.publish("one", null);
            assertTrue(bus.awaitDelivery(2000));

            subscription.close();
            bus.publish("two", null);
            assertTrue(bus.awaitDelivery(2000));

            assertEquals(1, seen.size());
            assertEquals("one", seen.get(0).getType());
        }
    }

    @Test
    public void failingSubscriberDoesNotStopTheOthers() throws Exception {
        try (TelemetryBus bus = new TelemetryBus()) {
            List<TelemetryEvent> seen = Collections.synchronizedList(new ArrayList<>());
            bus.subscribe(event -> {
                throw new IllegalStateException("broken subscriber");
            });
            bus.subscribe(seen::add);

            bus.publish("one", null);
            bus.publish("two", null);

            assertTrue(bus.awaitDelivery(2000));
            assertEquals(2, seen.size());
        }
    }

    @Test
    public void publishingNeverWaitsForASlowSubscriber() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch entered = new CountDownLatch(1);
        try (TelemetryBus bus = new TelemetryBus(Clock.systemUTC(), 2, 100)) {
            bus.subscribe(event -> {
                entered.countDown();
                try {
                    release.await();
                }
                catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            });
            bus.publish("held", null);
            assertTrue(entered.await(2, TimeUnit.SECONDS));

            long start = System.nanoTime();
            for (int i = 0; i < 10; i++) {
                bus.publish("queued", null);
            }
            long millis = (System.nanoTime() - start) / 1000000;

            assertTrue(millis < 500, "publishing took " + millis + " ms");
            // One is with the subscriber and two fit the queue; the other eight are dropped.
            assertEquals(8, bus.getDroppedCount());
            // Dropped events are still remembered for anyone who asks later.
            assertEquals(11, bus.getRecent(0).size());
            release.countDown();
            assertTrue(bus.awaitDelivery(2000));
        }
        finally {
            release.countDown();
        }
    }

    @Test
    public void recentEventsAreKeptUpToTheCapacityAndFilteredBySequence() {
        try (TelemetryBus bus = new TelemetryBus(Clock.systemUTC(), 100, 5)) {
            for (int i = 0; i < 8; i++) {
                bus.publish("e", null);
            }

            List<TelemetryEvent> all = bus.getRecent(0);
            assertEquals(5, all.size());
            assertEquals(4, all.get(0).getSequence());
            assertEquals(8, all.get(4).getSequence());
            assertEquals(2, bus.getRecent(6).size());
            assertTrue(bus.getRecent(8).isEmpty());
        }
    }

    @Test
    public void dataIsCopiedAndReducedToPlainValues() {
        try (TelemetryBus bus = new TelemetryBus()) {
            Map<String, Object> data = new HashMap<>();
            data.put("nan", Double.NaN);
            data.put("infinite", Double.POSITIVE_INFINITY);
            data.put("list", Arrays.asList(1, "two", Float.NaN));
            data.put("object", new StringBuilder("text"));
            data.put("nested", data("x", 1.5));

            TelemetryEvent event = bus.publish("e", data);
            data.put("later", true);

            assertNull(event.getData().get("nan"));
            assertNull(event.getData().get("infinite"));
            assertEquals(Arrays.asList(1, "two", null), event.getData().get("list"));
            assertEquals("text", event.getData().get("object"));
            assertFalse(event.getData().containsKey("later"));
            assertThrows(UnsupportedOperationException.class, () -> event.getData().put("x", 1));

            Map<?, ?> parsed = new Gson().fromJson(event.toJson(), Map.class);
            assertEquals("e", parsed.get("type"));
            assertEquals(1.0, parsed.get("seq"));
            assertEquals(1.5, ((Map<?, ?>) ((Map<?, ?>) parsed.get("data")).get("nested")).get("x"));
            assertEquals(event.getTime().toString(), parsed.get("time"));
        }
    }

    @Test
    public void closedBusTakesNoMoreEventsButDeliversWhatWasQueued() throws Exception {
        TelemetryBus bus = new TelemetryBus();
        List<TelemetryEvent> seen = Collections.synchronizedList(new ArrayList<>());
        bus.subscribe(seen::add);
        for (int i = 0; i < 50; i++) {
            bus.publish("e", null);
        }

        bus.close();

        assertEquals(50, seen.size());
        assertNull(bus.publish("late", null));
        assertEquals(50, bus.getPublishedCount());
    }
}
