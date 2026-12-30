package gg.moonrise.engine.telemetry.tool;

import com.sun.management.ThreadMXBean;
import gg.moonrise.engine.telemetry.Counter;
import gg.moonrise.engine.telemetry.Counts;
import gg.moonrise.engine.telemetry.Histogram;
import gg.moonrise.engine.telemetry.PlatformSnapshot;
import gg.moonrise.engine.telemetry.ReportResult.Status;
import gg.moonrise.engine.telemetry.Telemetry;
import gg.moonrise.engine.telemetry.TelemetryConsent;
import gg.moonrise.engine.telemetry.support.LocalCollector;

import java.io.ByteArrayInputStream;
import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.zip.GZIPInputStream;

/**
 * Measures what clients cost in one JVM: retained heap, platform threads, allocation and time per update, and the size of
 * a report. Run it with {@code ./gradlew :telemetry:footprint}.
 *
 * <p>Every client has 14 metrics: 5 counters, 3 gauges, 2 categories, 2 counts with 31 labels and 2 histograms with 10
 * bounds. Every simulated player causes 20 updates from 8 threads, spread over all clients.
 */
public final class Footprint {

    private static final int THREADS = 8;
    private static final int UPDATES_PER_PLAYER = 20;
    private static final String[] LABELS = new String[Counts.MAX_LABELS];

    static {
        for (int i = 0; i < LABELS.length; i++) LABELS[i] = "command" + i;
    }

    private Footprint() {
    }

    /**
     * Runs all scenarios.
     *
     * @param args not used
     */
    public static void main(String[] args) throws Exception {
        try (LocalCollector collector = new LocalCollector()) {
            // Load classes and compile the hot path first.
            measure(collector, 10, 100_000);
            System.out.printf("%n%9s %9s %11s %12s %9s %10s %9s%n", "clients", "players", "updates", "KB/client",
                    "threads", "B/update", "ns/update");
            print(measure(collector, 1, 100));
            print(measure(collector, 30, 200));
            print(measure(collector, 30, 1_000));
            print(measure(collector, 30, 100_000));
            print(measure(collector, 1_000, 1_000));
            print(measure(collector, 1_000, 1_000_000));
            System.out.printf("%nReport body of one client: %d bytes, sent as %d bytes%n", lastBody, lastWire);
        }
    }

    private record Result(int clients, int players, long updates, double kilobytesPerClient, int threads,
                          double bytesPerUpdate, double nanosPerUpdate) {
    }

    private static long lastBody;
    private static long lastWire;

    private static Result measure(LocalCollector collector, int clients, int players) throws Exception {
        Path data = Files.createTempDirectory("telemetry-footprint");
        ThreadMXBean threads = (ThreadMXBean) ManagementFactory.getThreadMXBean();
        long heapBefore = usedHeap();
        int threadsBefore = platformThreads();

        List<Plugin> plugins = new ArrayList<>(clients);
        for (int i = 0; i < clients; i++) plugins.add(new Plugin(collector, data.resolve("plugin" + i), players));
        for (Plugin plugin : plugins) {
            if (!plugin.telemetry.ready().get(1, TimeUnit.MINUTES)) throw new IllegalStateException("not enabled");
        }

        long updatesPerThread = Math.max(1, (long) players * UPDATES_PER_PLAYER / THREADS);
        List<CompletableFuture<long[]>> work = new ArrayList<>();
        try (ExecutorService executor = Executors.newFixedThreadPool(THREADS)) {
            for (int t = 0; t < THREADS; t++) {
                int offset = t;
                work.add(CompletableFuture.supplyAsync(() -> {
                    long allocated = threads.getCurrentThreadAllocatedBytes();
                    long start = System.nanoTime();
                    for (long i = 0; i < updatesPerThread; i++) {
                        plugins.get((int) ((i + offset) % clients)).update((int) i);
                    }
                    return new long[]{System.nanoTime() - start, threads.getCurrentThreadAllocatedBytes() - allocated};
                }, executor));
            }
            CompletableFuture.allOf(work.toArray(CompletableFuture[]::new)).join();
        }

        // Reports build and drop their buffers, so measure after one.
        for (Plugin plugin : plugins) {
            Status status = plugin.telemetry.reportNow().get(1, TimeUnit.MINUTES).status();
            if (status != Status.DELIVERED) throw new IllegalStateException("report was " + status);
        }
        lastWire = collector.requests.getLast().body().length;
        lastBody = decodedLength(collector.requests.getLast());
        collector.requests.clear();

        int threadsAdded = platformThreads() - threadsBefore;
        double heap = (usedHeap() - heapBefore) / 1024.0 / clients;
        long updates = updatesPerThread * THREADS;
        double nanos = 0;
        double bytes = 0;
        for (CompletableFuture<long[]> result : work) {
            nanos += result.join()[0];
            bytes += result.join()[1];
        }

        for (Plugin plugin : plugins) plugin.telemetry.close();
        delete(data);
        return new Result(clients, players, updates, heap, threadsAdded, bytes / updates, nanos / updates);
    }

    private static void print(Result result) {
        System.out.printf(Locale.ROOT, "%9d %9d %11d %12.1f %9d %10.2f %9.1f%n", result.clients, result.players,
                result.updates, result.kilobytesPerClient, result.threads, result.bytesPerUpdate, result.nanosPerUpdate);
    }

    private static long decodedLength(LocalCollector.Request request) throws Exception {
        if (request.header("Content-Encoding") == null) return request.body().length;
        try (var gzip = new GZIPInputStream(new ByteArrayInputStream(request.body()))) {
            return gzip.readAllBytes().length;
        }
    }

    private static long usedHeap() throws InterruptedException {
        for (int i = 0; i < 4; i++) {
            System.gc();
            Thread.sleep(50);
        }
        return ManagementFactory.getMemoryMXBean().getHeapMemoryUsage().getUsed();
    }

    /** Platform threads without the ones that the JVM shares between all users of virtual threads and connections. */
    private static int platformThreads() {
        return (int) Thread.getAllStackTraces().keySet().stream()
                .filter(thread -> !thread.getName().startsWith("ForkJoinPool-1-worker"))
                .filter(thread -> !thread.getName().equals("Keep-Alive-Timer"))
                .count();
    }

    private static void delete(Path directory) throws Exception {
        List<Path> paths;
        try (var walk = Files.walk(directory)) {
            paths = walk.toList().reversed();
        }
        for (Path path : paths) Files.delete(path);
    }

    private static final class Plugin {

        private final Telemetry telemetry;
        private final Counter[] counters = new Counter[5];
        private final Counts[] counts = new Counts[2];
        private final Histogram[] histograms = new Histogram[2];

        private Plugin(LocalCollector collector, Path data, int players) {
            telemetry = Telemetry.builder()
                    .endpoint(collector.endpoint())
                    .writeKey("footprint")
                    .pluginVersion("1.0.0")
                    .dataDirectory(data)
                    .platform(() -> new PlatformSnapshot("Paper", "1.21.8", players, true))
                    .consent(TelemetryConsent.OPT_OUT)
                    .logger((level, message, cause) -> { })
                    .start();
            for (int i = 0; i < counters.length; i++) counters[i] = telemetry.counter("counter" + i);
            for (int i = 0; i < counts.length; i++) counts[i] = telemetry.counts("counts" + i);
            for (int i = 0; i < histograms.length; i++) {
                histograms[i] = telemetry.histogram("histogram" + i, 1, 2, 5, 10, 25, 50, 100, 250, 500, 1000);
            }
            for (int i = 0; i < 3; i++) telemetry.gauge("gauge" + i, () -> players);
            for (int i = 0; i < 2; i++) telemetry.category("category" + i, () -> "SQLite");
        }

        private void update(int i) {
            switch (i % 4) {
                case 0, 1 -> counters[i % counters.length].increment();
                case 2 -> counts[(i >> 2) % counts.length].increment(LABELS[(i >> 3) % LABELS.length]);
                default -> histograms[(i >> 2) % histograms.length].record(i % 1500);
            }
        }
    }
}
