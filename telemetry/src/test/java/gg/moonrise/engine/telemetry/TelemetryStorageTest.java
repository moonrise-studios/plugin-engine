package gg.moonrise.engine.telemetry;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TelemetryStorageTest {

    @TempDir
    Path data;

    private final List<String> log = new CopyOnWriteArrayList<>();
    private final TelemetryLogger logger = (level, message, cause) -> log.add(message);

    @Test
    void createsTheConfigOnceAndFollowsThePluginDefault() throws IOException {
        TelemetryStorage storage = new TelemetryStorage(data, null);

        assertTrue(storage.isEnabled(TelemetryConsent.OPT_OUT, logger));
        assertEquals(1, log.size(), "the owner is told how to opt out");
        assertTrue(Files.readString(config()).contains("enabled=default"));

        // The generated file is not consent, so a later switch to opt-in is respected.
        assertFalse(storage.isEnabled(TelemetryConsent.OPT_IN, logger));
        assertTrue(storage.isEnabled(TelemetryConsent.OPT_OUT, logger));
        assertEquals(1, log.size());
    }

    @ParameterizedTest
    @CsvSource({"true,true", "false,false", "' TRUE ',true", "no,false", "'',false"})
    void theOwnerDecides(String value, boolean enabled) throws IOException {
        Files.createDirectories(config().getParent());
        Files.writeString(config(), "enabled=" + value + "\n");

        for (TelemetryConsent consent : TelemetryConsent.values()) {
            assertEquals(enabled, new TelemetryStorage(data, null).isEnabled(consent, logger));
        }
    }

    @Test
    void failsWhenTheOwnerCannotDecide() throws IOException {
        Files.writeString(data.resolve("telemetry"), "a file blocks the directory");

        assertThrows(IOException.class, () -> new TelemetryStorage(data, null).isEnabled(TelemetryConsent.OPT_OUT, logger));
    }

    @Test
    void sharesOneInstallationIdUnderConcurrentStarts() throws Exception {
        for (int round = 0; round < 20; round++) {
            Path shared = data.resolve("shared" + round);
            // Every other round starts with a damaged file that all plugins want to replace.
            if (round % 2 == 1) {
                Files.createDirectories(shared);
                Files.writeString(shared.resolve("installation-id"), "damaged");
            }
            log.clear();

            Set<UUID> ids = startTogether(shared);

            assertEquals(1, ids.size());
            assertEquals(ids, Set.of(new TelemetryStorage(data, shared).installationId(logger)));
            assertEquals(round % 2, log.size(), log.toString());
        }
    }

    private Set<UUID> startTogether(Path shared) throws Exception {
        int plugins = 16;
        List<Future<UUID>> ids = new ArrayList<>();
        try (ExecutorService threads = Executors.newFixedThreadPool(plugins)) {
            CyclicBarrier start = new CyclicBarrier(plugins);
            for (int i = 0; i < plugins; i++) {
                TelemetryStorage plugin = new TelemetryStorage(data.resolve("plugin" + i), shared);
                ids.add(threads.submit(() -> {
                    start.await();
                    return plugin.installationId(logger);
                }));
            }
        }
        Set<UUID> distinct = new HashSet<>();
        for (Future<UUID> id : ids) distinct.add(id.get());
        return distinct;
    }

    @Test
    void keepsTheInstallationId() throws IOException {
        UUID id = new TelemetryStorage(data, null).installationId(logger);

        assertEquals(4, id.version());
        assertEquals(id, new TelemetryStorage(data, null).installationId(logger));
        assertNotEquals(id, new TelemetryStorage(data.resolve("other"), null).installationId(logger));
        assertEquals(List.of(), log);
    }

    @Test
    void replacesADamagedInstallationId() throws IOException {
        Path file = data.resolve("telemetry/installation-id");
        Files.createDirectories(file.getParent());
        // Valid for UUID.fromString, but not canonical.
        Files.writeString(file, "1-2-3-4-5");

        UUID id = new TelemetryStorage(data, null).installationId(logger);

        assertEquals(4, id.version());
        assertEquals(id, new TelemetryStorage(data, null).installationId(logger));
        assertEquals(1, log.size());
    }

    @Test
    void restoresReportsByteForByte() throws IOException {
        TelemetryStorage storage = new TelemetryStorage(data, null);
        UUID installation = UUID.randomUUID();
        Report first = report(installation, "é \u2028 \uD83D\uDE00");
        Report second = report(installation, "b");
        storage.savePending(List.of(first, second));

        List<Report> restored = storage.loadPending(installation, logger);

        assertEquals(List.of(first.id(), second.id()), restored.stream().map(Report::id).toList());
        assertArrayEquals(first.body(), restored.getFirst().body());
        assertEquals(List.of(), log);

        storage.deletePending();
        assertEquals(List.of(), storage.loadPending(installation, logger));
    }

    @Test
    void skipsUnusableReports() throws IOException {
        TelemetryStorage storage = new TelemetryStorage(data, null);
        UUID installation = UUID.randomUUID();
        Report good = report(installation, "good");
        String truncated = new String(good.body(), StandardCharsets.UTF_8).substring(0, 150);
        storage.savePending(List.of(report(UUID.randomUUID(), "other installation"), good,
                new Report(UUID.randomUUID(), truncated.getBytes(StandardCharsets.UTF_8))));

        assertEquals(List.of(good.id()), storage.loadPending(installation, logger).stream().map(Report::id).toList());
        assertEquals(1, log.size());
    }

    private Path config() {
        return data.resolve("telemetry/config.properties");
    }

    private static Report report(UUID installation, String version) {
        UUID id = UUID.randomUUID();
        return new Report(id, ("{\"schema\":1,\"reportId\":\"" + id + "\",\"installationId\":\"" + installation
                + "\",\"pluginVersion\":\"" + version + "\",\"metrics\":{}}").getBytes(StandardCharsets.UTF_8));
    }
}
