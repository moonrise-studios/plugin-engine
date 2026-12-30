package gg.moonrise.engine.telemetry;

import java.io.IOException;
import java.io.InputStream;
import java.io.StringReader;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.locks.LockSupport;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Files in the plugin's {@code telemetry} directory: the owner's choice, the installation id, and reports that were not
 * delivered before the last shutdown. Only used on telemetry threads, never on the server thread.
 */
final class TelemetryStorage {

    /** Reports kept in memory and on disk. While the plugin runs only one is waiting, the rest come from restarts. */
    static final int MAX_PENDING = 8;

    private static final int LOCK_ATTEMPTS = 100;
    private static final long LOCK_RETRY_NANOS = 20_000_000;

    private static final String UUID_V4 = "[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}";
    private static final Pattern INSTALLATION_ID = Pattern.compile(UUID_V4);
    private static final Pattern REPORT = Pattern.compile(
            "\\{\"schema\":1,\"reportId\":\"(" + UUID_V4 + ")\",\"installationId\":\"(" + UUID_V4 + ")\",.*}}", Pattern.DOTALL);

    private final Path directory;
    private final Path config;
    private final Path installationId;
    private final boolean shared;
    private final Path pending;

    /**
     * @param sharedDirectory where to keep the installation id, or null to keep it with the other files
     */
    TelemetryStorage(Path dataDirectory, Path sharedDirectory) {
        this.directory = dataDirectory.resolve("telemetry");
        this.config = directory.resolve("config.properties");
        this.shared = sharedDirectory != null;
        this.installationId = (sharedDirectory == null ? directory : sharedDirectory).resolve("installation-id");
        this.pending = directory.resolve("pending-reports.jsonl");
    }

    /**
     * Reads the owner's choice and creates the file on first start. Anything unclear means no.
     *
     * @throws IllegalArgumentException when the file has an invalid escape sequence
     */
    boolean isEnabled(TelemetryConsent consent, TelemetryLogger logger) throws IOException {
        boolean byDefault = consent == TelemetryConsent.OPT_OUT;
        if (Files.notExists(config)) {
            write(config, configTemplate(byDefault));
            logger.log(System.Logger.Level.INFO, byDefault
                    ? "This plugin reports anonymous usage statistics. To turn this off, set enabled=false in " + config
                    : "This plugin can report anonymous usage statistics. To allow this, set enabled=true in " + config,
                    null);
            return byDefault;
        }

        Properties properties = new Properties();
        properties.load(new StringReader(Files.readString(config)));
        String choice = properties.getProperty("enabled", "default").strip().toLowerCase(Locale.ROOT);
        return switch (choice) {
            case "default" -> byDefault;
            case "true" -> true;
            case "false" -> false;
            default -> {
                logger.log(System.Logger.Level.WARNING, "Telemetry is off: enabled must be default, true or false in "
                        + config, null);
                yield false;
            }
        };
    }

    /**
     * Returns the random id of this installation, creating it on first use. Plugins that share the file may do this at
     * the same time and all get the same id.
     */
    UUID installationId(TelemetryLogger logger) throws IOException {
        UUID id = readInstallationId();
        if (id != null) return id;
        if (!shared) return createInstallationId(logger);

        Files.createDirectories(installationId.getParent());
        Path lockFile = installationId.resolveSibling("installation-id.lock");
        try (FileChannel channel = FileChannel.open(lockFile, StandardOpenOption.CREATE, StandardOpenOption.WRITE);
             FileLock ignored = lock(channel)) {
            // Another plugin may have been faster.
            id = readInstallationId();
            return id != null ? id : createInstallationId(logger);
        }
    }

    private UUID createInstallationId(TelemetryLogger logger) throws IOException {
        if (Files.exists(installationId)) {
            logger.log(System.Logger.Level.WARNING, "Replacing the invalid telemetry id in " + installationId, null);
        }
        UUID id = UUID.randomUUID();
        write(installationId, id + "\n");
        return id;
    }

    private static FileLock lock(FileChannel channel) throws IOException {
        for (int attempt = 0; attempt < LOCK_ATTEMPTS; attempt++) {
            try {
                FileLock lock = channel.tryLock();
                if (lock != null) return lock;
            } catch (OverlappingFileLockException e) {
                // Held by another plugin in this JVM.
            }
            LockSupport.parkNanos(LOCK_RETRY_NANOS);
        }
        throw new IOException("Another plugin keeps the shared installation id locked");
    }

    private UUID readInstallationId() throws IOException {
        if (Files.notExists(installationId)) return null;

        String id = Files.readString(installationId, StandardCharsets.ISO_8859_1).strip();
        return INSTALLATION_ID.matcher(id).matches() ? UUID.fromString(id) : null;
    }

    /**
     * Reads reports left by the last shutdown. Damaged ones and those of another installation id are skipped.
     */
    List<Report> loadPending(UUID installation, TelemetryLogger logger) throws IOException {
        if (Files.notExists(pending)) return List.of();

        byte[] content;
        try (InputStream in = Files.newInputStream(pending)) {
            content = in.readNBytes(MAX_PENDING * (Report.MAX_BYTES + 1));
        }

        List<Report> reports = new ArrayList<>();
        int skipped = 0;
        for (String line : new String(content, StandardCharsets.UTF_8).split("\n")) {
            Matcher report = REPORT.matcher(line);
            byte[] body = line.getBytes(StandardCharsets.UTF_8);
            if (report.matches() && report.group(2).equals(installation.toString())
                    && body.length <= Report.MAX_BYTES && reports.size() < MAX_PENDING) {
                reports.add(new Report(UUID.fromString(report.group(1)), body));
            } else {
                skipped++;
            }
        }
        if (skipped > 0) {
            logger.log(System.Logger.Level.WARNING, "Skipped " + skipped + " unusable telemetry reports in " + pending, null);
        }
        return reports;
    }

    void savePending(Collection<Report> reports) throws IOException {
        StringBuilder lines = new StringBuilder();
        for (Report report : reports) {
            lines.append(new String(report.body(), StandardCharsets.UTF_8)).append('\n');
        }
        write(pending, lines.toString());
    }

    void deletePending() throws IOException {
        Files.deleteIfExists(pending);
    }

    /**
     * Replaces a file in one step, so that a crash leaves the old or the new content.
     */
    private void write(Path file, String content) throws IOException {
        Files.createDirectories(file.getParent());
        Path temporary = file.resolveSibling(file.getFileName() + "." + UUID.randomUUID() + ".tmp");
        try {
            Files.writeString(temporary, content);
            try {
                Files.move(temporary, file, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    private static String configTemplate(boolean byDefault) {
        return """
                # Anonymous usage statistics for the developers of this plugin.
                #
                # Reports contain a random id for this installation, the plugin, Minecraft and Java versions, server
                # software, operating system, CPU cores, online mode, the number of players and the plugin's own
                # statistics. They contain no player names, player ids or IP addresses.
                #
                # true     send reports
                # false    never send reports
                # default  let the plugin decide, which meant %s when this file was created
                #
                # Restart the server after a change.
                enabled=default
                """.formatted(byDefault);
    }
}
