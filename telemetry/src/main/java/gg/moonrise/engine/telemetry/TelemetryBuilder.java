package gg.moonrise.engine.telemetry;

import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.Executor;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Consumer;
import java.util.function.DoubleSupplier;
import java.util.function.Supplier;
import java.util.logging.Logger;

/**
 * Configures a {@link Telemetry} client. Endpoint, write key, plugin version, data directory and platform are required.
 * The Plugin Engine platform adapters fill in all but the first two.
 */
public final class TelemetryBuilder {

    private static final String DISABLED_PROPERTY = "moonrise.telemetry.disabled";
    private static final String DISABLED_VARIABLE = "MOONRISE_TELEMETRY_DISABLED";
    private static final Duration SERVER_TIMEOUT = Duration.ofSeconds(30);

    private URI endpoint;
    private String writeKey;
    private String pluginVersion;
    private Path dataDirectory;
    private Path sharedInstallationDirectory;
    private Supplier<PlatformSnapshot> platform;
    private Executor serverExecutor = Runnable::run;
    private TelemetryConsent consent = TelemetryConsent.OPT_IN;
    private Duration initialDelay = Duration.ofMinutes(1);
    private Duration interval = Duration.ofMinutes(10);
    private double jitter = 0.1;
    private Duration initialBackoff = Duration.ofSeconds(30);
    private Duration maxBackoff = Duration.ofMinutes(10);
    private Duration requestTimeout = Duration.ofSeconds(10);
    private Consumer<ReportResult> listener = result -> { };
    private TelemetryLogger logger = TelemetryLogger.of(Logger.getLogger(Telemetry.class.getName()));

    TelemetryBuilder() {
    }

    /**
     * Sets the address of the collector, without {@code /v1/reports}. Must use HTTPS unless it is a loopback address.
     *
     * @param endpoint base URL, such as {@code https://telemetry.example.com}
     * @return this builder
     */
    public TelemetryBuilder endpoint(String endpoint) {
        this.endpoint = URI.create(endpoint);
        return this;
    }

    /**
     * Sets the write key of the project. Anyone can read it from the plugin jar. It can only add reports.
     *
     * @param writeKey the key
     * @return this builder
     */
    public TelemetryBuilder writeKey(String writeKey) {
        this.writeKey = Objects.requireNonNull(writeKey, "writeKey");
        return this;
    }

    /**
     * Sets the version of the plugin.
     *
     * @param pluginVersion the version
     * @return this builder
     */
    public TelemetryBuilder pluginVersion(String pluginVersion) {
        this.pluginVersion = Objects.requireNonNull(pluginVersion, "pluginVersion");
        return this;
    }

    /**
     * Sets the data directory of the plugin. The client keeps its files in the {@code telemetry} directory inside.
     *
     * @param dataDirectory the directory, created when missing
     * @return this builder
     */
    public TelemetryBuilder dataDirectory(Path dataDirectory) {
        this.dataDirectory = Objects.requireNonNull(dataDirectory, "dataDirectory");
        return this;
    }

    /**
     * Shares one random installation id between plugins that set the same directory, so that a collector can count the
     * server once. Consent and undelivered reports stay separate per plugin. By default every plugin has its own id, and
     * its reports cannot be linked to those of other plugins.
     *
     * @param directory directory of the shared {@code installation-id} file, created when missing
     * @return this builder
     */
    public TelemetryBuilder sharedInstallationId(Path directory) {
        this.sharedInstallationDirectory = Objects.requireNonNull(directory, "directory");
        return this;
    }

    /**
     * Sets how to read the state of the server. Called through {@link #serverExecutor} and directly
     * by {@link Telemetry#close()}. It may return null there while the plugin is still loading. The client then stops
     * without reading hooks or saving new counts.
     *
     * @param platform reads the current state
     * @return this builder
     */
    public TelemetryBuilder platform(Supplier<PlatformSnapshot> platform) {
        this.platform = Objects.requireNonNull(platform, "platform");
        return this;
    }

    /**
     * Sets how to get to the thread that may use the server API. By default everything runs on the telemetry thread,
     * which suits proxies with a thread-safe API.
     *
     * <p>Nothing is sent or read by hooks until it has run a first, empty task. It is called on the telemetry thread and
     * may block until the server accepts tasks. {@link Telemetry#close()} interrupts it.
     *
     * @param serverExecutor runs tasks on the server thread
     * @return this builder
     */
    public TelemetryBuilder serverExecutor(Executor serverExecutor) {
        this.serverExecutor = Objects.requireNonNull(serverExecutor, "serverExecutor");
        return this;
    }

    /**
     * Sets what happens until the server owner decides. The default is {@link TelemetryConsent#OPT_IN}.
     *
     * @param consent the default behaviour
     * @return this builder
     */
    public TelemetryBuilder consent(TelemetryConsent consent) {
        this.consent = Objects.requireNonNull(consent, "consent");
        return this;
    }

    /**
     * Sets the earliest time of the first report. Jitter is added on top. The default is 1 minute.
     *
     * @param initialDelay zero to 1 hour
     * @return this builder
     */
    public TelemetryBuilder initialDelay(Duration initialDelay) {
        this.initialDelay = requireBetween(initialDelay, Duration.ZERO, Duration.ofHours(1), "initialDelay");
        return this;
    }

    /**
     * Sets the average time between reports. The default of 10 minutes matches what the collector expects.
     *
     * @param interval 1 minute to 1 hour
     * @return this builder
     */
    public TelemetryBuilder interval(Duration interval) {
        this.interval = requireBetween(interval, Duration.ofMinutes(1), Duration.ofHours(1), "interval");
        return this;
    }

    /**
     * Sets how much each interval varies, so that servers do not report at the same moment. The default of 0.1 turns
     * 10 minutes into 9 to 11 minutes.
     *
     * @param jitter fraction of the interval, 0 to 0.5
     * @return this builder
     */
    public TelemetryBuilder jitter(double jitter) {
        if (!(jitter >= 0 && jitter <= 0.5)) throw new IllegalArgumentException("jitter must be 0 to 0.5: " + jitter);
        this.jitter = jitter;
        return this;
    }

    /**
     * Sets the wait after failed attempts. It doubles from the first to the longest wait, minus up to half as jitter. The
     * default is 30 seconds to 10 minutes. A longer {@code Retry-After} of the collector wins.
     *
     * @param initial wait after the first failure, at least 1 second
     * @param max     longest wait, at most 1 day
     * @return this builder
     */
    public TelemetryBuilder retryBackoff(Duration initial, Duration max) {
        requireBetween(max, Duration.ofSeconds(1), Duration.ofDays(1), "max");
        this.initialBackoff = requireBetween(initial, Duration.ofSeconds(1), max, "initial");
        this.maxBackoff = max;
        return this;
    }

    /**
     * Sets how long to wait for a connection and for a response. The default is 10 seconds each.
     *
     * @param requestTimeout 1 second to 1 minute
     * @return this builder
     */
    public TelemetryBuilder requestTimeout(Duration requestTimeout) {
        this.requestTimeout = requireBetween(requestTimeout, Duration.ofSeconds(1), Duration.ofMinutes(1), "requestTimeout");
        return this;
    }

    /**
     * Sets where messages go.
     *
     * @param logger the target
     * @return this builder
     */
    public TelemetryBuilder logger(TelemetryLogger logger) {
        this.logger = Objects.requireNonNull(logger, "logger");
        return this;
    }

    /**
     * Sets a listener for the outcome of every attempt. It runs on the telemetry thread and must not touch the server.
     *
     * @param listener receives outcomes
     * @return this builder
     */
    public TelemetryBuilder onResult(Consumer<ReportResult> listener) {
        this.listener = Objects.requireNonNull(listener, "listener");
        return this;
    }

    /**
     * Checks the settings and starts the client. Files are read and created on a telemetry thread, so this is safe to
     * call on the server thread.
     *
     * @return the client, also when the server owner does not allow reports
     * @throws IllegalArgumentException when the endpoint or write key is unusable
     */
    public Telemetry start() {
        Objects.requireNonNull(endpoint, "endpoint");
        Objects.requireNonNull(writeKey, "writeKey");
        Objects.requireNonNull(pluginVersion, "pluginVersion");
        Objects.requireNonNull(dataDirectory, "dataDirectory");
        Objects.requireNonNull(platform, "platform");

        DoubleSupplier random = () -> ThreadLocalRandom.current().nextDouble();
        MetricRegistry metrics = new MetricRegistry();
        Reporter.Settings settings = new Reporter.Settings(consent, pluginVersion, platform, serverExecutor, initialDelay,
                interval, jitter, SERVER_TIMEOUT, listener, logger);
        Telemetry telemetry = new Telemetry(metrics, new Reporter(settings, metrics,
                new TelemetryStorage(dataDirectory, sharedInstallationDirectory),
                new HttpTransport(endpoint, writeKey, Math.toIntExact(requestTimeout.toMillis())),
                new RetryPolicy(initialBackoff, maxBackoff, random), System::nanoTime, random));

        boolean disabled = Boolean.getBoolean(DISABLED_PROPERTY)
                || Boolean.parseBoolean(System.getenv(DISABLED_VARIABLE));
        return disabled ? telemetry.disable() : telemetry.start();
    }

    private static Duration requireBetween(Duration value, Duration min, Duration max, String name) {
        if (value.compareTo(min) < 0 || value.compareTo(max) > 0) {
            throw new IllegalArgumentException(name + " must be between " + min + " and " + max + ": " + value);
        }
        return value;
    }
}
