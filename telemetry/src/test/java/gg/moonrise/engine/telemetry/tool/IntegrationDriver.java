package gg.moonrise.engine.telemetry.tool;

import gg.moonrise.engine.telemetry.PlatformSnapshot;
import gg.moonrise.engine.telemetry.ReportResult;
import gg.moonrise.engine.telemetry.ReportResult.Status;
import gg.moonrise.engine.telemetry.Telemetry;
import gg.moonrise.engine.telemetry.TelemetryBuilder;
import gg.moonrise.engine.telemetry.TelemetryConsent;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Logger;

/**
 * Sends real reports with the packaged client to a running collector. Exits with 0 when every step worked.
 *
 * <pre>{@code
 * TELEMETRY_ENDPOINT=http://127.0.0.1:8080 TELEMETRY_KEY=... ./gradlew :telemetry:integrationDriver
 * }</pre>
 *
 * <p>{@code TELEMETRY_ENDPOINT} is the base URL and {@code TELEMETRY_KEY} the write key of a project for tests. Set
 * {@code TELEMETRY_DATA} to keep the client's files, by default a temporary directory is used and deleted. The driver
 * makes 5 requests: 3 reports that are stored, and 2 with a wrong key that must be refused. Afterwards the project has
 * one installation with version {@code 1.0.0-driver}, 42 players and these totals:
 *
 * <table>
 *   <caption>Expected metrics</caption>
 *   <tr><td>driver.joins</td><td>counter</td><td>12</td></tr>
 *   <tr><td>driver.tps</td><td>gauge</td><td>19.98</td></tr>
 *   <tr><td>driver.storage</td><td>category</td><td>SQLite</td></tr>
 *   <tr><td>driver.commands</td><td>counts</td><td>home 3, spawn 1</td></tr>
 *   <tr><td>driver.latency</td><td>histogram, bounds 5 and 25</td><td>1, 2, 3</td></tr>
 * </table>
 */
public final class IntegrationDriver {

    private final String endpoint;
    private final String key;
    private final Path data;

    private IntegrationDriver(String endpoint, String key, Path data) {
        this.endpoint = endpoint;
        this.key = key;
        this.data = data;
    }

    /**
     * Runs the driver.
     *
     * @param args not used, everything comes from the environment so that the key stays out of the process list
     */
    public static void main(String[] args) throws Exception {
        String endpoint = required("TELEMETRY_ENDPOINT");
        String key = required("TELEMETRY_KEY");
        String directory = System.getenv("TELEMETRY_DATA");
        Path data = directory == null ? Files.createTempDirectory("telemetry-driver") : Path.of(directory);
        try {
            new IntegrationDriver(endpoint, key, data).run();
        } finally {
            if (directory == null) delete(data);
        }
        System.out.println("OK: the collector accepted all reports");
    }

    private void run() throws Exception {
        // Without the owner's consent nothing may be sent.
        try (Telemetry telemetry = builder(key).start()) {
            check(!telemetry.ready().get(10, TimeUnit.SECONDS), "off by default");
            expect(telemetry, Status.DISABLED, 0);
        }

        // 1 stored report.
        try (Telemetry telemetry = allowed(key).start()) {
            telemetry.counter("driver.joins").add(5);
            telemetry.gauge("driver.tps", () -> 19.98);
            telemetry.category("driver.storage", () -> "SQLite");
            telemetry.counts("driver.commands").add("home", 3);
            var latency = telemetry.histogram("driver.latency", 5, 25);
            for (double millis : new double[]{5, 6, 25, 26, 100, 1000}) latency.record(millis);
            expect(telemetry, Status.DELIVERED, 204);

            // Not reported before the shutdown, so the client has to save this.
            telemetry.counter("driver.joins").add(7);
            telemetry.counts("driver.commands").increment("spawn");
        }

        // A refused key must neither lose the saved report nor be hidden.
        try (Telemetry telemetry = allowed("wrong-key").start()) {
            expect(telemetry, Status.RETRYING, 401);
        }
        try (Telemetry telemetry = allowed("wrong-key").start()) {
            expect(telemetry, Status.RETRYING, 401);
        }

        // 2 stored reports, the saved one and a new one.
        AtomicLong delivered = new AtomicLong();
        try (Telemetry telemetry = allowed(key).onResult(result -> {
            if (result.status() == Status.DELIVERED) delivered.incrementAndGet();
        }).start()) {
            telemetry.gauge("driver.tps", () -> 19.98);
            telemetry.category("driver.storage", () -> "SQLite");
            expect(telemetry, Status.DELIVERED, 204);
        }
        check(delivered.get() == 2, "saved report delivered");
        check(!Files.exists(data.resolve("telemetry/pending-reports.jsonl")), "nothing left to send");
        System.out.println("installationId " + Files.readString(data.resolve("telemetry/installation-id")).strip());
    }

    private TelemetryBuilder allowed(String writeKey) {
        return builder(writeKey).consent(TelemetryConsent.OPT_OUT);
    }

    private TelemetryBuilder builder(String writeKey) {
        return Telemetry.builder()
                .endpoint(endpoint)
                .writeKey(writeKey)
                .pluginVersion("1.0.0-driver")
                .dataDirectory(data)
                .platform(() -> new PlatformSnapshot("Paper", "1.21.8", 42, true))
                .logger((level, message, cause) -> Logger.getAnonymousLogger().info(message));
    }

    private static void expect(Telemetry telemetry, Status status, int httpStatus) throws Exception {
        ReportResult result = telemetry.reportNow().get(1, TimeUnit.MINUTES);
        check(result.status() == status && result.httpStatus() == httpStatus,
                "expected " + status + " " + httpStatus + ", got " + result);
    }

    private static void check(boolean condition, String what) {
        if (!condition) throw new IllegalStateException("FAILED: " + what);
        System.out.println("passed: " + what);
    }

    private static String required(String variable) {
        String value = System.getenv(variable);
        if (value == null || value.isBlank()) throw new IllegalStateException("Set the environment variable " + variable);
        return value;
    }

    private static void delete(Path directory) throws Exception {
        List<Path> paths;
        try (var walk = Files.walk(directory)) {
            paths = walk.toList().reversed();
        }
        for (Path path : paths) Files.delete(path);
    }
}
