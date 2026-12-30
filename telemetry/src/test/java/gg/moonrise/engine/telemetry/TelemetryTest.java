package gg.moonrise.engine.telemetry;

import com.fasterxml.jackson.databind.JsonNode;
import gg.moonrise.engine.telemetry.ReportResult.Status;
import gg.moonrise.engine.telemetry.support.LocalCollector;
import gg.moonrise.engine.telemetry.support.LocalCollector.Response;
import gg.moonrise.engine.telemetry.support.ReloadedPlugin;
import gg.moonrise.engine.telemetry.support.ReportContract;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.lang.ref.WeakReference;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiConsumer;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Uses the public API with real threads, files and HTTP.
 */
@Timeout(30)
class TelemetryTest {

    private static final String KEY = "test-key-123";

    @TempDir
    Path data;

    private final List<String> log = new CopyOnWriteArrayList<>();
    private LocalCollector collector;

    @BeforeEach
    void startCollector() throws IOException {
        collector = new LocalCollector();
    }

    @AfterEach
    void stopCollector() {
        collector.close();
    }

    @Test
    void deliversEveryKindOfMetric() throws Exception {
        try (Telemetry telemetry = builder().start()) {
            // Usable before the configuration has been read.
            telemetry.counter("joins").increment();
            telemetry.gauge("open").set(3);
            telemetry.gauge("tps", () -> 19.98);
            telemetry.category("language").set("en");
            telemetry.category("storage", () -> "SQLite");
            telemetry.counts("commands").increment("home");
            telemetry.counts("worlds", () -> Map.of("nether", 2, "end", 1L));
            telemetry.histogram("latency", 5, 25).record(7);
            assertThrows(IllegalStateException.class, () -> telemetry.histogram("latency", 5));

            assertTrue(telemetry.ready().get(5, TimeUnit.SECONDS));
            assertTrue(telemetry.isEnabled());
            ReportResult result = telemetry.reportNow().get(5, TimeUnit.SECONDS);

            assertEquals(Status.DELIVERED, result.status(), result.detail());
            assertEquals(204, result.httpStatus());
            JsonNode report = ReportContract.parse(collector.requests.getFirst().body());
            assertEquals(result.reportId().toString(), report.get("reportId").textValue());
            assertEquals(8, report.get("metrics").size());
            assertEquals(3, report.at("/metrics/worlds/value/nether").intValue() + report.at("/metrics/worlds/value/end").intValue());
            assertEquals(Status.DELIVERED, telemetry.lastResult().orElseThrow().status());
        }
    }

    @Test
    void sendsNothingWithoutConsent() throws Exception {
        Telemetry telemetry = Telemetry.builder().endpoint(collector.endpoint()).writeKey(KEY).pluginVersion("1")
                .dataDirectory(data).platform(() -> new PlatformSnapshot("Paper", "1.21.8", 1, true)).start();
        telemetry.counter("c").increment();

        assertFalse(telemetry.ready().get(5, TimeUnit.SECONDS), "the default is opt-in");
        assertFalse(telemetry.isEnabled());
        assertEquals(Status.DISABLED, telemetry.reportNow().get(5, TimeUnit.SECONDS).status());
        telemetry.closeAsync().get(5, TimeUnit.SECONDS);

        assertEquals(List.of(), collector.requests);
        try (var files = Files.list(data.resolve("telemetry"))) {
            assertEquals(List.of(data.resolve("telemetry/config.properties")), files.toList());
        }

        Files.writeString(data.resolve("telemetry/config.properties"), "enabled=true");
        try (Telemetry allowed = builder().consent(TelemetryConsent.OPT_IN).start()) {
            assertEquals(Status.DELIVERED, allowed.reportNow().get(5, TimeUnit.SECONDS).status());
        }
    }

    @Test
    void theJvmWideSwitchTouchesNoFile() throws Exception {
        System.setProperty("moonrise.telemetry.disabled", "true");
        try (Telemetry telemetry = builder().start()) {
            telemetry.counter("c").increment();
            assertFalse(telemetry.ready().get(5, TimeUnit.SECONDS));
            assertEquals(Status.DISABLED, telemetry.reportNow().get(5, TimeUnit.SECONDS).status());
        } finally {
            System.clearProperty("moonrise.telemetry.disabled");
        }
        assertFalse(Files.exists(data.resolve("telemetry")));
        assertEquals(List.of(), collector.requests);
    }

    @Test
    void keepsServerWorkOnTheServerThread() throws Exception {
        Set<Thread> readers = ConcurrentHashMap.newKeySet();
        AtomicReference<Thread> serverThread = new AtomicReference<>();
        try (ExecutorService server = Executors.newSingleThreadExecutor(task -> {
            Thread thread = new Thread(task, "server");
            serverThread.set(thread);
            return thread;
        })) {
            Telemetry telemetry = builder().serverExecutor(server).platform(() -> {
                readers.add(Thread.currentThread());
                return new PlatformSnapshot("Paper", "1.21.8", 1, null);
            }).start();
            telemetry.gauge("g", () -> {
                readers.add(Thread.currentThread());
                return 1;
            });
            assertEquals(Status.DELIVERED, telemetry.reportNow().get(5, TimeUnit.SECONDS).status());

            telemetry.counter("c").increment();
            server.submit(telemetry::close).get(5, TimeUnit.SECONDS);
            assertEquals(Set.of(serverThread.get()), readers);
        }
    }

    @Test
    void closingAbortsARunningRequestAndSavesTheReport() throws Exception {
        Telemetry telemetry;
        byte[] unanswered;
        try (ServerSocket silent = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            telemetry = builder().endpoint("http://127.0.0.1:" + silent.getLocalPort())
                    .requestTimeout(Duration.ofMinutes(1)).start();
            telemetry.counter("c").add(5);
            CompletableFuture<ReportResult> request = telemetry.reportNow();
            try (Socket accepted = silent.accept()) {
                accepted.getInputStream().read();
                telemetry.counter("c").add(7);

                long start = System.nanoTime();
                telemetry.close();
                assertTrue(System.nanoTime() - start < TimeUnit.SECONDS.toNanos(2));
                assertEquals(Status.CLOSED, request.get(1, TimeUnit.SECONDS).status());
            }
            unanswered = Files.readAllBytes(data.resolve("telemetry/pending-reports.jsonl"));
        }
        telemetry.counter("c").increment();
        telemetry.close();
        assertEquals(Status.CLOSED, telemetry.reportNow().get(1, TimeUnit.SECONDS).status());
        assertArrayEquals(unanswered, Files.readAllBytes(data.resolve("telemetry/pending-reports.jsonl")));
        assertEquals(List.of(), log);

        try (Telemetry next = builder().start()) {
            ReportResult result = next.reportNow().get(5, TimeUnit.SECONDS);
            assertEquals(Status.DELIVERED, result.status(), result.detail());
        }
        assertEquals(List.of(5, 7), collector.requests.stream().limit(2)
                .map(request -> ReportContract.parse(request.body()).at("/metrics/c/value").intValue()).toList());
        assertEquals(3, collector.requests.size());
    }

    @Test
    void showsFailuresWithoutTheKey() throws Exception {
        collector.responses.add(new Response(403, Map.of(), "{\"error\":{\"code\":\"forbidden\",\"message\":\"" + KEY + "\"}}"));
        List<ReportResult> results = new CopyOnWriteArrayList<>();
        try (Telemetry telemetry = builder().onResult(results::add).start()) {
            ReportResult result = telemetry.reportNow().get(5, TimeUnit.SECONDS);

            assertEquals(Status.RETRYING, result.status());
            assertEquals(403, result.httpStatus());
            assertEquals(List.of(result), results);
        }
        assertEquals(1, log.size());
        assertTrue(log.getFirst().contains("forbidden"));
        assertFalse(log.getFirst().contains(KEY));
    }

    @Test
    void aListenerMayCloseTheClientOrFail() throws Exception {
        AtomicReference<Telemetry> running = new AtomicReference<>();
        Telemetry telemetry = builder().onResult(result -> {
            running.get().close();
            throw new IllegalStateException("broken listener");
        }).start();
        running.set(telemetry);

        telemetry.reportNow().get(5, TimeUnit.SECONDS);
        telemetry.closeAsync().get(5, TimeUnit.SECONDS);
        assertFalse(telemetry.isEnabled());
    }

    @Test
    void closingRightAfterTheStartIsQuiet() throws Exception {
        for (int i = 0; i < 200; i++) {
            Telemetry telemetry = builder().dataDirectory(data.resolve("plugin" + i % 10)).start();
            telemetry.counter("c").increment();
            telemetry.close();
            telemetry.closeAsync().get(5, TimeUnit.SECONDS);
        }
        // Sharing data directories between runs fills the queue, everything else would be a bug.
        assertEquals(List.of(), log.stream().filter(message -> !message.contains("Too many")).toList());
    }

    @Test
    void leavesNoPlatformThreadBehind() throws Exception {
        Set<Thread> before = Thread.getAllStackTraces().keySet();
        Telemetry telemetry = builder().start();
        telemetry.reportNow().get(5, TimeUnit.SECONDS);

        // Carriers of virtual threads and the timer that closes pooled connections belong to the JVM.
        List<String> added = Thread.getAllStackTraces().keySet().stream()
                .filter(thread -> !before.contains(thread))
                .map(Thread::getName)
                .filter(name -> !name.startsWith("ForkJoinPool-1-worker") && !name.startsWith("VirtualThread")
                        && !name.startsWith("Read-Poller") && !name.startsWith("Write-Poller")
                        && !name.equals("Keep-Alive-Timer"))
                .toList();
        assertEquals(List.of(), added);
        telemetry.close();
    }

    @Test
    void aClosedClientReleasesTheClassLoader() throws Exception {
        WeakReference<ClassLoader> loader = runReloadedPlugin();
        for (int i = 0; i < 100 && loader.get() != null; i++) {
            System.gc();
            Thread.sleep(50);
        }
        assertNull(loader.get());
        assertEquals(1, collector.requests.size());
        assertTrue(Files.exists(data.resolve("telemetry/pending-reports.jsonl")));
    }

    private WeakReference<ClassLoader> runReloadedPlugin() throws Exception {
        URL[] classes = {
                Telemetry.class.getProtectionDomain().getCodeSource().getLocation(),
                ReloadedPlugin.class.getProtectionDomain().getCodeSource().getLocation()
        };
        try (URLClassLoader loader = new URLClassLoader(classes, ClassLoader.getPlatformClassLoader())) {
            Object plugin = loader.loadClass(ReloadedPlugin.class.getName()).getConstructor().newInstance();
            assertNotSame(ReloadedPlugin.class, plugin.getClass());
            @SuppressWarnings("unchecked")
            BiConsumer<String, Path> run = (BiConsumer<String, Path>) plugin;
            run.accept(collector.endpoint(), data);
            return new WeakReference<>(loader);
        }
    }

    @Test
    void refusesInvalidSettings() {
        assertThrows(IllegalArgumentException.class, () -> builder().interval(Duration.ofSeconds(59)));
        assertThrows(IllegalArgumentException.class, () -> builder().interval(Duration.ofMinutes(61)));
        assertThrows(IllegalArgumentException.class, () -> builder().jitter(Double.NaN));
        assertThrows(IllegalArgumentException.class, () -> builder().jitter(0.6));
        assertThrows(IllegalArgumentException.class, () -> builder().initialDelay(Duration.ofSeconds(-1)));
        assertThrows(IllegalArgumentException.class,
                () -> builder().retryBackoff(Duration.ofSeconds(3), Duration.ofSeconds(2)));
        assertThrows(IllegalArgumentException.class, () -> builder().requestTimeout(Duration.ZERO));
        assertThrows(IllegalArgumentException.class, () -> builder().endpoint("http://telemetry.example.com").start());
        assertThrows(NullPointerException.class, () -> Telemetry.builder().start());
        assertFalse(Files.exists(data.resolve("telemetry")));
    }

    private TelemetryBuilder builder() {
        return Telemetry.builder()
                .endpoint(collector.endpoint())
                .writeKey(KEY)
                .pluginVersion("1.2.3")
                .dataDirectory(data)
                .platform(() -> new PlatformSnapshot("Paper", "1.21.8", 12, true))
                .consent(TelemetryConsent.OPT_OUT)
                .logger((level, message, cause) -> {
                    if (level == System.Logger.Level.WARNING) log.add(message);
                });
    }
}
