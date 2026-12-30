package gg.moonrise.engine.telemetry;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

class MetricTest {

    private final MetricRegistry registry = new MetricRegistry();
    private final Recording on = new Recording();

    @Test
    void counterReportsTheDifference() {
        Counter counter = new Counter("joins", on);
        counter.increment();
        counter.add(2);

        assertEquals("\"joins\":{\"type\":\"counter\",\"value\":3}", write(counter));
        // Not committed, so still unreported.
        assertEquals("\"joins\":{\"type\":\"counter\",\"value\":3}", write(counter));
        counter.increment();
        counter.commit();
        assertEquals("\"joins\":{\"type\":\"counter\",\"value\":1}", write(counter));
        counter.commit();
        assertEquals("\"joins\":{\"type\":\"counter\",\"value\":0}", write(counter));
        assertFalse(counter.write(new StringBuilder(), true));
    }

    @Test
    void counterCarriesWhatExceedsTheProtocolMaximum() {
        Counter counter = new Counter("c", on);
        counter.add(Metric.MAX_INTEGER);
        counter.add(5);

        assertEquals("\"c\":{\"type\":\"counter\",\"value\":" + Metric.MAX_INTEGER + "}", write(counter));
        counter.commit();
        assertEquals("\"c\":{\"type\":\"counter\",\"value\":5}", write(counter));

        // Even a total beyond the range of a long is reported in full steps.
        counter.commit();
        counter.add(Long.MAX_VALUE);
        counter.add(Long.MAX_VALUE);
        assertEquals("\"c\":{\"type\":\"counter\",\"value\":" + Metric.MAX_INTEGER + "}", write(counter));
        assertThrows(IllegalArgumentException.class, () -> counter.add(-1));
    }

    @Test
    void gaugeReportsTheCurrentValue() {
        Gauge gauge = new Gauge("g", on, null);
        assertNull(write(gauge));

        gauge.add(2.5);
        gauge.add(-1);
        assertEquals("\"g\":{\"type\":\"gauge\",\"value\":1.5}", write(gauge));
        gauge.set(1e15);
        assertEquals("\"g\":{\"type\":\"gauge\",\"value\":1.0E15}", write(gauge));
        assertFalse(gauge.write(new StringBuilder(), true));
    }

    @ParameterizedTest
    @ValueSource(doubles = {Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY, 1.1e15, -1.1e15})
    void gaugeLeavesOutUnusableValues(double value) {
        Gauge gauge = new Gauge("g", on, null);
        gauge.set(value);
        assertNull(write(gauge));
    }

    @Test
    void categoryCleansText() {
        Category category = new Category("storage", on, null);
        assertNull(write(category));
        category.set(" My\"SQL\n");
        assertEquals("\"storage\":{\"type\":\"category\",\"value\":\"My\\\"SQL\"}", write(category));
        category.set("\n");
        assertNull(write(category));
        category.set(null);
        assertNull(write(category));
    }

    @Test
    void countsReportsNewEventsPerLabel() {
        Counts counts = new Counts("commands", on, null);
        assertNull(write(counts));
        counts.increment("home");
        counts.add("home", 2);
        counts.add("spawn", 0);
        counts.increment(" home\n");

        assertEquals("\"commands\":{\"type\":\"counts\",\"value\":{\"home\":4}}", write(counts));
        counts.commit();
        counts.increment(null);
        assertEquals("\"commands\":{\"type\":\"counts\",\"value\":{\"Unknown\":1}}", write(counts));
        assertThrows(IllegalArgumentException.class, () -> counts.add("home", -1));
    }

    @Test
    void countsGroupsLabelsBeyondTheLimit() {
        Counts counts = new Counts("c", on, null);
        for (int round = 0; round < 2; round++) {
            for (int i = 0; i < 1000; i++) counts.increment("label" + i);
        }

        String json = write(counts);
        assertEquals(32, json.split("\":\\d").length - 1);
        assertEquals(true, json.contains("\"label30\":2"));
        assertEquals(true, json.contains("\"Other\":" + 2 * (1000 - Counts.MAX_LABELS)));
    }

    @Test
    void histogramUsesInclusiveUpperBounds() {
        Histogram histogram = new Histogram("latency", on, new double[]{5, 25});
        assertNull(write(histogram));
        for (double value : new double[]{-1, 5, 5.1, 25, 26, Double.POSITIVE_INFINITY, Double.NaN}) histogram.record(value);

        assertEquals("\"latency\":{\"type\":\"histogram\",\"bounds\":[5.0,25.0],\"counts\":[2,2,2]}", write(histogram));
        histogram.commit();
        assertNull(write(histogram));
    }

    @Test
    void histogramRefusesInvalidBounds() {
        double[][] invalid = {{}, new double[32], {1, 1}, {2, 1}, {Double.NaN}, {1, Double.NaN}, {1.1e15},
                {Double.NEGATIVE_INFINITY}};
        for (double[] bounds : invalid) {
            assertThrows(IllegalArgumentException.class, () -> Histogram.checkBounds(bounds));
        }
    }

    @Test
    void hooksAreReadAndMayFail() {
        AtomicInteger logged = new AtomicInteger();
        AtomicInteger reads = new AtomicInteger();
        TelemetryLogger logger = (level, message, cause) -> logged.incrementAndGet();
        Gauge gauge = new Gauge("g", on, () -> {
            if (reads.incrementAndGet() > 1) throw new IllegalStateException("broken");
            return 7;
        });
        gauge.sampleSafely(logger);
        assertEquals("\"g\":{\"type\":\"gauge\",\"value\":7.0}", write(gauge));

        // An old value must not look current.
        gauge.sampleSafely(logger);
        gauge.sampleSafely(logger);
        assertNull(write(gauge));
        assertEquals(1, logged.get());

        Category category = new Category("c", on, () -> "x");
        category.sampleSafely(logger);
        assertEquals("\"c\":{\"type\":\"category\",\"value\":\"x\"}", write(category));
    }

    @Test
    void countsHookIsAllOrNothing() {
        Map<String, Integer> amounts = new LinkedHashMap<>();
        Counts counts = new Counts("c", on, () -> amounts);
        amounts.put("a", 1);
        amounts.put("b", -1);
        counts.sampleSafely((level, message, cause) -> { });
        assertNull(write(counts));

        amounts.put("b", 2);
        counts.sampleSafely((level, message, cause) -> { });
        String json = write(counts);
        assertEquals(true, json.contains("\"a\":1") && json.contains("\"b\":2"), json);
    }

    @Test
    void nothingIsRecordedWhileOff() {
        on.on = false;
        Counter counter = new Counter("c", on);
        counter.increment();
        Gauge gauge = new Gauge("g", on, null);
        gauge.set(1);
        gauge.add(1);
        Category category = new Category("k", on, null);
        category.set("x");
        Counts counts = new Counts("n", on, null);
        counts.increment("x");
        Histogram histogram = new Histogram("h", on, new double[]{1});
        histogram.record(1);

        assertFalse(counter.write(new StringBuilder(), true));
        for (Metric metric : new Metric[]{gauge, category, counts, histogram}) assertNull(write(metric), metric.name);
    }

    @Test
    void registryReusesMetricsAndFindsMistakes() {
        Counter counter = registry.obtain("a", Counter.class, recording -> new Counter("a", recording));
        assertSame(counter, registry.obtain("a", Counter.class, recording -> new Counter("a", recording)));
        assertThrows(IllegalStateException.class,
                () -> registry.obtain("a", Gauge.class, recording -> new Gauge("a", recording, null)));
        assertThrows(IllegalStateException.class,
                () -> registry.create("a", recording -> new Gauge("a", recording, () -> 1)));
        for (String name : new String[]{"", "1a", "a b", "ä", "a".repeat(65), "a\""}) {
            assertThrows(IllegalArgumentException.class,
                    () -> registry.create(name, recording -> new Counter(name, recording)));
        }

        for (int i = 1; i < MetricRegistry.MAX_METRICS; i++) {
            String name = "m" + i;
            registry.create(name, recording -> new Counter(name, recording));
        }
        assertThrows(IllegalStateException.class,
                () -> registry.create("oneTooMany", recording -> new Counter("oneTooMany", recording)));
        assertEquals(MetricRegistry.MAX_METRICS, registry.all().size());
    }

    @Test
    void concurrentUpdatesAreAllCounted() {
        Counter counter = new Counter("c", on);
        Counts counts = new Counts("n", on, null);
        Histogram histogram = new Histogram("h", on, new double[]{0.5});
        Gauge gauge = new Gauge("g", on, null);
        try (ExecutorService threads = Executors.newFixedThreadPool(8)) {
            for (int t = 0; t < 8; t++) {
                threads.submit(() -> {
                    for (int i = 0; i < 50_000; i++) {
                        counter.increment();
                        counts.increment("label" + i % 40);
                        histogram.record(i % 2);
                        gauge.add(1);
                    }
                });
            }
        }

        assertEquals("\"c\":{\"type\":\"counter\",\"value\":400000}", write(counter));
        assertEquals("\"h\":{\"type\":\"histogram\",\"bounds\":[0.5],\"counts\":[200000,200000]}", write(histogram));
        assertEquals("\"g\":{\"type\":\"gauge\",\"value\":400000.0}", write(gauge));
        assertEquals(true, write(counts).contains("\"Other\":90000"), write(counts));
    }

    private static String write(Metric metric) {
        StringBuilder json = new StringBuilder();
        return metric.write(json, false) ? json.toString() : null;
    }
}
