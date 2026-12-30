package gg.moonrise.engine.telemetry;

import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.locks.LockSupport;
import java.util.function.DoubleSupplier;
import java.util.function.Supplier;

/**
 * Anonymous usage statistics of one plugin on one server.
 *
 * <p>Create it with {@link #builder()} when the plugin starts and {@link #close()} it when the plugin stops. Metrics can
 * be recorded from any thread and cost next to nothing while reporting is off. Files, network and waiting are left to one
 * virtual thread, which ends when the server owner does not allow reports. No platform thread is created.
 *
 * <p>Metric names match {@code [a-zA-Z][a-zA-Z0-9_.-]{0,63}}. A plugin can have up to 64 metrics. Methods without a hook
 * return the same metric for the same name. Hooks run on the server thread before each report and must be quick.
 */
public final class Telemetry implements AutoCloseable {

    private static final long SAVE_TIMEOUT_MILLIS = 1000;

    private final MetricRegistry metrics;
    private final Reporter reporter;
    private final CompletableFuture<Boolean> ready = new CompletableFuture<>();
    private final CompletableFuture<Void> closed = new CompletableFuture<>();
    private final Thread worker = newThread(this::run);
    /** The thread that reads hooks and the server one last time, otherwise null. */
    private volatile Thread finalReader;

    Telemetry(MetricRegistry metrics, Reporter reporter) {
        this.metrics = metrics;
        this.reporter = reporter;
    }

    /**
     * Starts the configuration of a client.
     *
     * @return a new builder
     */
    public static TelemetryBuilder builder() {
        return new TelemetryBuilder();
    }

    Telemetry start() {
        worker.start();
        return this;
    }

    /**
     * Turns the client off before it touches any file.
     */
    Telemetry disable() {
        metrics.stopRecording();
        reporter.stop();
        ready.complete(false);
        closed.complete(null);
        return this;
    }

    /**
     * Whether this server sends reports. False until the server owner's choice has been read, see {@link #ready()}.
     *
     * @return true when reports are sent
     */
    public boolean isEnabled() {
        return reporter.isEnabled() && !reporter.isClosed();
    }

    /**
     * Completes, normally within milliseconds after the start, with whether the server owner allows reports. Metrics can
     * be used before that. Do not wait for it on the server thread.
     *
     * @return the server owner's choice, false when the client was closed first
     */
    public CompletableFuture<Boolean> ready() {
        return ready.copy();
    }

    /**
     * Counts events.
     *
     * @param name metric name
     * @return the counter with this name
     */
    public Counter counter(String name) {
        return metrics.obtain(name, Counter.class, recording -> new Counter(name, recording));
    }

    /**
     * Reports a number that the plugin updates.
     *
     * @param name metric name
     * @return the gauge with this name
     */
    public Gauge gauge(String name) {
        return metrics.obtain(name, Gauge.class, recording -> new Gauge(name, recording, null));
    }

    /**
     * Reports a number that is read before each report.
     *
     * @param name metric name, not used before
     * @param hook reads the current value
     */
    public void gauge(String name, DoubleSupplier hook) {
        metrics.create(name, recording -> new Gauge(name, recording, hook));
    }

    /**
     * Reports one choice per server that the plugin updates.
     *
     * @param name metric name
     * @return the category with this name
     */
    public Category category(String name) {
        return metrics.obtain(name, Category.class, recording -> new Category(name, recording, null));
    }

    /**
     * Reports one choice per server that is read before each report.
     *
     * @param name metric name, not used before
     * @param hook reads the current value, may return null
     */
    public void category(String name, Supplier<String> hook) {
        metrics.create(name, recording -> new Category(name, recording, hook));
    }

    /**
     * Counts events per label.
     *
     * @param name metric name
     * @return the counts with this name
     */
    public Counts counts(String name) {
        return metrics.obtain(name, Counts.class, recording -> new Counts(name, recording, null));
    }

    /**
     * Counts events per label that the plugin already tracks elsewhere. The collector adds up the amounts of all
     * reports, so the hook must return only what is new since its previous call. It is also read by {@link #close()}.
     *
     * @param name metric name, not used before
     * @param hook returns new events per label, may return null
     */
    public void counts(String name, Supplier<? extends Map<String, ? extends Number>> hook) {
        metrics.create(name, recording -> new Counts(name, recording, hook));
    }

    /**
     * Counts observations per range.
     *
     * @param name   metric name
     * @param bounds 1 to 31 strictly increasing inclusive upper limits, the same on every call for one name
     * @return the histogram with this name
     */
    public Histogram histogram(String name, double... bounds) {
        double[] checked = Histogram.checkBounds(bounds);
        Histogram histogram = metrics.obtain(name, Histogram.class, recording -> new Histogram(name, recording, checked));
        if (!histogram.hasBounds(checked)) {
            throw new IllegalStateException("Metric '" + name + "' is already registered with other bounds");
        }
        return histogram;
    }

    /**
     * Sends a report now instead of waiting for the interval. While the client backs off after a failure, no request is
     * made and the result is that failure. Calls in quick succession share one report.
     *
     * <p>Never wait for the result on the server thread, which has to read the hooks first.
     *
     * @return completes with the outcome of this attempt, never exceptionally
     */
    public CompletableFuture<ReportResult> reportNow() {
        CompletableFuture<ReportResult> result = reporter.request();
        LockSupport.unpark(worker);
        return result;
    }

    /**
     * Returns the latest outcome, for example for a status command.
     *
     * @return the outcome, empty before the first attempt
     */
    public Optional<ReportResult> lastResult() {
        return Optional.ofNullable(reporter.lastResult());
    }

    /**
     * Stops reporting and waits up to two seconds until undelivered counts are saved, normally a few milliseconds. Call
     * it on the server thread when the plugin stops, before its class loader is closed.
     *
     * <p>Hooks of {@link #counts(String, Supplier)} are read one last time. Undelivered counts are sent after the next
     * start. A running request is aborted and no new one is made. Files are written on a telemetry thread. Later updates
     * and calls are ignored.
     */
    @Override
    public void close() {
        // A result listener closes the client. The worker cannot wait for itself.
        boolean wait = Thread.currentThread() != worker;
        try {
            // A hook closes the client while another close() waits for that hook. Waiting in turn would block both.
            if (!shutDown() && isInHook()) wait = false;
        } finally {
            if (wait) awaitClosed();
        }
    }

    private boolean isInHook() {
        return finalReader == Thread.currentThread() || reporter.isReadingHooks();
    }

    private void awaitClosed() {
        // The class loader is closed after this, so an earlier interrupt must not skip the wait for the files.
        boolean interrupted = Thread.interrupted();
        try {
            closed.get(SAVE_TIMEOUT_MILLIS, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            interrupted = true;
        } catch (TimeoutException e) {
            reporter.warn("Telemetry did not stop in time, its latest counts may be lost", null);
        } catch (ExecutionException e) {
            reporter.warn("Telemetry did not stop cleanly, its latest counts may be lost", e.getCause());
        } finally {
            if (interrupted) Thread.currentThread().interrupt();
        }
    }

    /**
     * Stops reporting like {@link #close()}, without waiting for files or the network. Reads the state of the server and
     * the hooks of {@link #counts(String, Supplier)} before returning, so call it on the server thread too. The plugin's
     * class loader must stay open, and the JVM running, until the result is complete.
     *
     * @return completes when everything is saved and no telemetry thread is left
     */
    public CompletableFuture<Void> closeAsync() {
        shutDown();
        return closed.copy();
    }

    /**
     * Reads the last counts, which can take up to a second if a hook is already running, and starts saving them. An
     * {@link Error} of a hook is passed on, but does not keep the client from stopping.
     *
     * @return false when the client was stopped before
     */
    private boolean shutDown() {
        if (!reporter.stop()) return false;

        boolean enabled = reporter.isEnabled();
        PlatformSnapshot platform = null;
        finalReader = Thread.currentThread();
        try {
            // Before the interrupt, which could hit a hook on the worker halfway through.
            if (enabled) {
                platform = reporter.finalPlatform();
                // Without it nothing new can be reported, so hooks would only lose what they return.
                if (platform != null) reporter.readFinalCounts();
            }
        } finally {
            finalReader = null;
            saveAndJoin(enabled, platform);
        }
        return true;
    }

    private void saveAndJoin(boolean enabled, PlatformSnapshot platform) {
        worker.interrupt();
        newThread(() -> {
            try {
                // Save first, the worker may be stuck in a DNS lookup that cannot be aborted.
                if (enabled) reporter.finish(platform);
                worker.join();
                closed.complete(null);
            } catch (InterruptedException | RuntimeException | Error e) {
                closed.completeExceptionally(e);
            }
        }).start();
    }

    private void run() {
        try {
            ready.complete(reporter.open() && !reporter.isClosed());
            if (reporter.isEnabled() && !reporter.isClosed()) reporter.awaitServer();
            while (reporter.isEnabled() && !reporter.isClosed()) {
                long wait = reporter.step();
                // An interrupt that is not from closing must not turn waiting into a busy loop.
                if (!reporter.isClosed()) Thread.interrupted();
                if (wait > 0 && !reporter.hasRequest() && !reporter.isClosed()) LockSupport.parkNanos(this, wait);
            }
        } finally {
            // Not allowed to report, or failed for good. Otherwise closeAsync() did this already.
            ready.complete(false);
            if (reporter.stop()) closed.complete(null);
        }
    }

    private static Thread newThread(Runnable task) {
        return Thread.ofVirtual().name("plugin-telemetry").inheritInheritableThreadLocals(false).unstarted(task);
    }
}
