package gg.moonrise.engine.telemetry;

import com.fasterxml.jackson.databind.JsonNode;
import gg.moonrise.engine.telemetry.ReportResult.Status;
import gg.moonrise.engine.telemetry.support.ReportContract;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Drives the reporter without threads, network or real time.
 */
class ReporterTest {

    private static final PlatformSnapshot PLATFORM = new PlatformSnapshot("Paper", "1.21.8", 12, true);

    @TempDir
    Path data;

    private final AtomicLong clock = new AtomicLong(Long.MAX_VALUE - 1000);
    private final List<byte[]> sent = new ArrayList<>();
    private final Deque<Integer> statuses = new ArrayDeque<>();
    private final List<ReportResult> results = new ArrayList<>();
    private final List<String> log = new ArrayList<>();
    private String retryAfter;
    private Runnable onLog = () -> { };
    private Executor serverExecutor = Runnable::run;
    private Duration serverTimeout = Duration.ofSeconds(5);
    private TelemetryConsent consent = TelemetryConsent.OPT_OUT;
    private MetricRegistry metrics;
    private Reporter reporter;

    @BeforeEach
    void create() throws IOException {
        restart();
        assertTrue(reporter.open());
        log.clear();
    }

    private void restart() {
        metrics = new MetricRegistry();
        Reporter.Settings settings = new Reporter.Settings(consent, "1.2.3", () -> PLATFORM,
                task -> serverExecutor.execute(task), Duration.ofMinutes(1), Duration.ofMinutes(10), 0.1, serverTimeout,
                results::add, (level, message, cause) -> {
                    log.add(message);
                    onLog.run();
                });
        reporter = new Reporter(settings, metrics, new TelemetryStorage(data, null), this::send,
                new RetryPolicy(Duration.ofSeconds(30), Duration.ofMinutes(10), () -> 1), clock::get, () -> 0.5);
    }

    private Transport.Response send(byte[] body) throws IOException {
        sent.add(body);
        int status = statuses.isEmpty() ? 204 : statuses.remove();
        if (status == 0) throw new IOException("connection reset");
        return new Transport.Response(status, retryAfter, "");
    }

    private long stepSeconds() {
        return Duration.ofNanos(reporter.step()).toSeconds();
    }

    private void advance(long seconds) {
        clock.addAndGet(Duration.ofSeconds(seconds).toNanos());
    }

    private Counter counter(String name) {
        return metrics.obtain(name, Counter.class, recording -> new Counter(name, recording));
    }

    private JsonNode report(int index) {
        return ReportContract.parse(sent.get(index));
    }

    @Test
    void reportsOnScheduleWithJitter() {
        assertEquals(90, stepSeconds());
        assertEquals(0, sent.size());

        advance(90);
        assertEquals(600, stepSeconds());
        assertEquals(1, sent.size());
        advance(599);
        assertEquals(1, stepSeconds());
        assertEquals(1, sent.size());
        advance(1);
        stepSeconds();
        assertEquals(2, sent.size());

        assertNotEquals(report(0).get("reportId"), report(1).get("reportId"));
        assertEquals(report(0).get("installationId"), report(1).get("installationId"));
        assertEquals(Status.DELIVERED, reporter.lastResult().status());
        assertEquals(List.of(), log);
    }

    @Test
    void writesTheAgreedBody() {
        counter("joins").add(12);
        metrics.obtain("tps", Gauge.class, r -> new Gauge("tps", r, null)).set(19.98);
        metrics.obtain("storage", Category.class, r -> new Category("storage", r, null)).set("SQLite");
        metrics.obtain("commands", Counts.class, r -> new Counts("commands", r, null)).add("home", 12);
        Histogram latency = metrics.obtain("latency", Histogram.class, r -> new Histogram("latency", r, new double[]{5, 25}));
        latency.record(1);
        latency.record(10);

        reporter.request();
        reporter.step();

        JsonNode report = report(0);
        String cores = String.valueOf(Runtime.getRuntime().availableProcessors());
        assertEquals("{\"schema\":1,\"reportId\":" + report.get("reportId") + ",\"installationId\":"
                        + report.get("installationId") + ",\"pluginVersion\":\"1.2.3\",\"platform\":\"Paper\","
                        + "\"minecraftVersion\":\"1.21.8\",\"players\":12,\"onlineMode\":true,\"javaVersion\":\""
                        + System.getProperty("java.version") + "\",\"os\":\"" + System.getProperty("os.name")
                        + "\",\"cores\":" + cores + ",\"metrics\":{\"joins\":{\"type\":\"counter\",\"value\":12},"
                        + "\"tps\":{\"type\":\"gauge\",\"value\":19.98},\"storage\":{\"type\":\"category\","
                        + "\"value\":\"SQLite\"},\"commands\":{\"type\":\"counts\",\"value\":{\"home\":12}},"
                        + "\"latency\":{\"type\":\"histogram\",\"bounds\":[5.0,25.0],\"counts\":[1,1,0]}}}",
                new String(sent.getFirst(), StandardCharsets.UTF_8));
    }

    @Test
    void retriesTheSameBytesAndKeepsCounting() {
        Counter counter = counter("c");
        counter.add(5);
        statuses.addAll(List.of(0, 503, 500, 204));

        advance(90);
        assertEquals(30, stepSeconds());
        counter.add(7);
        // Neither the interval nor a request gets around the backoff.
        CompletableFuture<ReportResult> request = reporter.request();
        assertEquals(30, stepSeconds());
        assertEquals(Status.RETRYING, request.join().status());
        assertEquals(1, sent.size());

        advance(30);
        assertEquals(60, stepSeconds());
        advance(60);
        assertEquals(120, stepSeconds());
        advance(600);
        assertEquals(600, stepSeconds());

        assertEquals(5, sent.size());
        for (int i = 1; i < 4; i++) assertArrayEquals(sent.getFirst(), sent.get(i));
        assertEquals(5, report(0).at("/metrics/c/value").longValue());
        assertEquals(7, report(4).at("/metrics/c/value").longValue());
        // The first failure, two changes of the problem and the recovery.
        assertEquals(4, log.size(), log.toString());
    }

    @Test
    void onlyTheConfirmationCountsAsDelivered() {
        Counter counter = counter("c");
        for (int status : new int[]{200, 201, 202, 206}) {
            sent.clear();
            log.clear();
            counter.add(5);
            statuses.add(status);
            CompletableFuture<ReportResult> request = reporter.request();

            assertEquals(3600, stepSeconds());
            assertEquals(Status.RETRYING, request.join().status());
            assertEquals(status, request.join().httpStatus());
            assertEquals(1, log.size(), log.toString());

            advance(3600);
            stepSeconds();
            assertArrayEquals(sent.get(0), sent.get(1));
            assertEquals(5, report(1).at("/metrics/c/value").longValue());
            assertEquals(Status.DELIVERED, reporter.lastResult().status());
        }
    }

    @Test
    void logsARepeatedCollectionFailureOnce() {
        serverExecutor = task -> { throw new IllegalStateException("no server thread"); };
        advance(90);
        for (int i = 0; i < 3; i++) {
            assertEquals(600, stepSeconds());
            advance(600);
        }
        assertEquals(3, results.size(), "every failure reaches the listener");
        assertEquals(1, log.size(), log.toString());

        serverExecutor = Runnable::run;
        stepSeconds();
        assertEquals(2, log.size(), log.toString());

        serverExecutor = task -> { throw new IllegalStateException("no server thread"); };
        advance(600);
        stepSeconds();
        assertEquals(3, log.size(), log.toString());
    }

    @Test
    void readsCountsHooksWhenClosingDuringAnOutage() throws IOException {
        AtomicLong events = new AtomicLong(5);
        int[] gaugeReads = {0};
        metrics.create("n", r -> new Counts("n", r, () -> Map.of("a", events.getAndSet(0))));
        metrics.create("g", r -> new Gauge("g", r, () -> ++gaugeReads[0]));
        statuses.addAll(List.of(0, 0));
        advance(90);
        stepSeconds();
        events.set(7);
        advance(30);
        stepSeconds();
        assertEquals(7, events.get(), "hooks are not read while a report waits");

        close();

        assertEquals(1, gaugeReads[0], "only counts are part of the last report");
        List<String> saved = Files.readAllLines(pendingFile());
        assertEquals(2, saved.size());
        assertEquals("{\"n\":{\"type\":\"counts\",\"value\":{\"a\":7}}}",
                ReportContract.parse(saved.getLast().getBytes(StandardCharsets.UTF_8)).get("metrics").toString());
    }

    @Test
    void obeysRetryAfter() {
        statuses.add(429);
        retryAfter = "3000";
        advance(90);
        assertEquals(3600, stepSeconds());
        advance(3599);
        assertEquals(1, stepSeconds());
        assertEquals(1, sent.size());
    }

    @Test
    void dropsRejectedReportsVisibly() {
        for (int status : new int[]{400, 409, 413, 415}) {
            sent.clear();
            log.clear();
            statuses.add(status);
            CompletableFuture<ReportResult> request = reporter.request();
            assertEquals(600, stepSeconds());

            assertEquals(1, sent.size());
            assertEquals(Status.REJECTED, request.join().status());
            assertEquals(status, request.join().httpStatus());
            assertEquals(1, log.size());
        }
    }

    @Test
    void keepsTheReportWhileTheKeyIsRefused() {
        counter("c").add(3);
        statuses.addAll(List.of(401, 401));
        reporter.request();
        assertEquals(3600, stepSeconds());
        advance(3600);
        assertEquals(3600, stepSeconds());
        advance(3600);
        stepSeconds();

        assertArrayEquals(sent.get(0), sent.get(2));
        assertEquals(2, log.size(), log.toString());
    }

    @Test
    void sharesOneReportBetweenRequests() {
        CompletableFuture<ReportResult> first = reporter.request();
        CompletableFuture<ReportResult> second = reporter.request();
        first.complete(null);
        reporter.step();

        assertEquals(Status.DELIVERED, second.join().status());
        assertEquals(1, sent.size());
    }

    @Test
    void savesUndeliveredReportsForTheNextStart() throws IOException {
        Counter counter = counter("c");
        counter.add(5);
        statuses.add(0);
        reporter.request();
        reporter.step();
        counter.add(7);
        metrics.obtain("g", Gauge.class, r -> new Gauge("g", r, null)).set(1);
        close();
        assertEquals(1, sent.size());

        restart();
        assertTrue(reporter.open());
        assertEquals(90, stepSeconds(), "leftovers do not cause a burst after a restart");
        advance(90);
        stepSeconds();

        assertEquals(4, sent.size());
        assertArrayEquals(sent.get(0), sent.get(1));
        assertEquals("{\"c\":{\"type\":\"counter\",\"value\":7}}", report(2).get("metrics").toString());
        assertEquals("{}", report(3).get("metrics").toString());
        assertFalse(Files.exists(pendingFile()));
    }

    @Test
    void closingWithoutNewsLeavesNoFile() {
        counter("c");
        reporter.request();
        reporter.step();
        close();
        assertFalse(Files.exists(pendingFile()));
    }

    @Test
    void boundsWhatIsSavedAcrossRestarts() throws IOException {
        for (int i = 0; i < 12; i++) {
            counter("c").increment();
            close();
            restart();
            assertTrue(reporter.open());
        }

        assertEquals(TelemetryStorage.MAX_PENDING, Files.readAllLines(pendingFile()).size());
        assertTrue(log.stream().anyMatch(message -> message.contains("counts are lost")));
    }

    @Test
    void optingOutDeletesUnsentReportsAndStopsRecording() throws IOException {
        counter("c").increment();
        close();
        assertTrue(Files.exists(pendingFile()));

        consent = TelemetryConsent.OPT_IN;
        restart();
        Counter counter = counter("c");
        assertFalse(reporter.open());
        counter.increment();

        assertFalse(counter.write(new StringBuilder(), true));
        assertFalse(Files.exists(pendingFile()));
    }

    @Test
    void anUnusableConfigurationMeansNo() throws IOException {
        Files.writeString(data.resolve("telemetry/config.properties"), "enabled=\\u00zz");
        restart();
        assertFalse(reporter.open());
        assertEquals(1, log.size());
    }

    @Test
    void splitsWhatDoesNotFit() {
        // Each metric takes about 6 KB, far more than one report can hold.
        for (int m = 0; m < MetricRegistry.MAX_METRICS; m++) {
            String name = "m" + m;
            Counts counts = metrics.obtain(name, Counts.class, r -> new Counts(name, r, null));
            for (int i = 0; i < 32; i++) counts.add("\"".repeat(93) + (10 + i), m + 1);
        }

        Map<String, Long> totals = new HashMap<>();
        for (int i = 0; i < 10; i++) {
            reporter.request();
            reporter.step();
            addCounts(totals, report(i));
        }
        assertEquals(MetricRegistry.MAX_METRICS, totals.size());
        for (int m = 0; m < MetricRegistry.MAX_METRICS; m++) assertEquals(32L * (m + 1), totals.get("m" + m));
    }

    @Test
    void survivesAServerThatDoesNotAnswer() {
        List<Runnable> queued = new ArrayList<>();
        serverExecutor = queued::add;
        serverTimeout = Duration.ofMillis(10);
        restart();
        Counter counter = counter("c");
        counter.increment();
        int[] reads = {0};
        metrics.create("g", r -> new Gauge("g", r, () -> ++reads[0]));

        CompletableFuture<ReportResult> request = reporter.request();
        assertEquals(600, stepSeconds());
        assertEquals(Status.FAILED, request.join().status());
        queued.removeFirst().run();
        assertEquals(0, reads[0], "a late task does nothing");

        serverExecutor = task -> { throw new IllegalStateException("plugin disabled"); };
        reporter.request();
        reporter.step();
        assertEquals(0, sent.size());

        serverExecutor = Runnable::run;
        reporter.request();
        reporter.step();
        assertEquals(1, report(0).at("/metrics/c/value").longValue());
    }

    @Test
    void aSlowServerStartIsNotAFailure() throws Exception {
        BlockingQueue<Runnable> queued = new LinkedBlockingQueue<>();
        CountDownLatch logged = new CountDownLatch(1);
        serverExecutor = queued::add;
        serverTimeout = Duration.ofMillis(10);
        onLog = logged::countDown;

        restart();
        assertTrue(reporter.open());
        log.clear();
        Thread worker = Thread.ofVirtual().start(reporter::awaitServer);
        assertTrue(logged.await(5, TimeUnit.SECONDS));
        assertTrue(worker.isAlive());
        queued.remove().run();
        worker.join();

        assertEquals(List.of("Telemetry waits for the server to run its first task"), log);
        assertEquals(List.of(), results);
    }

    @Test
    void doesNotReportAfterStop() {
        assertTrue(reporter.stop());
        assertFalse(reporter.stop());
        assertEquals(Status.CLOSED, reporter.request().join().status());
        advance(10_000);
        reporter.step();
        assertEquals(0, sent.size());
        assertNull(reporter.lastResult());
    }

    @Test
    @Timeout(60)
    void losesNothingUnderConcurrencyFailuresAndRestarts() throws Exception {
        // The collector stores a report by id. Half of the failures happen after it was stored.
        Map<String, byte[]> stored = new HashMap<>();
        Transport unreliable = body -> {
            int outcome = ThreadLocalRandom.current().nextInt(4);
            if (outcome > 0) {
                byte[] previous = stored.putIfAbsent(ReportContract.parse(body).get("reportId").textValue(), body);
                if (previous != null) assertArrayEquals(previous, body);
            }
            if (outcome < 2) throw new IOException("connection reset");
            return new Transport.Response(204, null, "");
        };

        int threads = 4;
        int perThread = 200_000;
        int rounds = 3;
        for (int round = 0; round < rounds; round++) {
            Reporter.Settings settings = new Reporter.Settings(TelemetryConsent.OPT_OUT, "1", () -> PLATFORM, Runnable::run,
                    Duration.ZERO, Duration.ofMinutes(1), 0, serverTimeout, result -> { }, (level, message, cause) -> { });
            MetricRegistry registry = new MetricRegistry();
            Reporter running = new Reporter(settings, registry, new TelemetryStorage(data, null), unreliable,
                    new RetryPolicy(Duration.ofSeconds(1), Duration.ofSeconds(1), () -> 0), clock::get, () -> 0.5);
            assertTrue(running.open());
            Counter counter = registry.obtain("c", Counter.class, r -> new Counter("c", r));
            Counts counts = registry.obtain("n", Counts.class, r -> new Counts("n", r, null));
            Histogram histogram = registry.obtain("h", Histogram.class, r -> new Histogram("h", r, new double[]{1}));

            try (ExecutorService writers = Executors.newFixedThreadPool(threads)) {
                List<CompletableFuture<Void>> done = new ArrayList<>();
                for (int t = 0; t < threads; t++) {
                    done.add(CompletableFuture.runAsync(() -> {
                        for (int i = 0; i < perThread; i++) {
                            counter.increment();
                            counts.increment("label" + i % 50);
                            histogram.record(i % 3);
                        }
                    }, writers));
                }
                CompletableFuture<Void> all = CompletableFuture.allOf(done.toArray(CompletableFuture[]::new));
                while (!all.isDone()) {
                    advance(60);
                    running.step();
                }
            }
            assertTrue(running.stop());
            running.finish(PLATFORM);
        }

        // One last run delivers what the final shutdown saved.
        restart();
        reporter.open();
        reporter.request();
        reporter.step();
        sent.forEach(body -> stored.put(ReportContract.parse(body).get("reportId").textValue(), body));

        Map<String, Long> totals = new HashMap<>();
        for (byte[] body : stored.values()) addCounts(totals, ReportContract.parse(body));
        long expected = (long) threads * perThread * rounds;
        assertEquals(Map.of("c", expected, "n", expected, "h", expected), totals);
        assertTrue(stored.size() > rounds, "reports were built while threads were counting");
    }

    private void close() {
        assertTrue(reporter.stop());
        reporter.readFinalCounts();
        reporter.finish(reporter.finalPlatform());
    }

    private Path pendingFile() {
        return data.resolve("telemetry/pending-reports.jsonl");
    }

    private static void addCounts(Map<String, Long> totals, JsonNode report) {
        report.get("metrics").fields().forEachRemaining(metric -> {
            JsonNode value = metric.getValue();
            long sum = value.path("value").asLong();
            for (JsonNode amount : value.path("value")) sum += amount.longValue();
            for (JsonNode amount : value.path("counts")) sum += amount.longValue();
            totals.merge(metric.getKey(), sum, Long::sum);
        });
    }
}
