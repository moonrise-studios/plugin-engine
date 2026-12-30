package gg.moonrise.engine.telemetry;

import gg.moonrise.engine.telemetry.ReportResult.Status;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Consumer;
import java.util.function.DoubleSupplier;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/**
 * Builds and delivers reports. One worker calls {@link #open()} and then {@link #step()} in a loop. After {@link #stop()}
 * another telemetry thread calls {@link #finish} to save what is left, even while the worker is still stuck in a request.
 *
 * <p>A new report is built only when no other report is waiting. During an outage the metrics keep accumulating and the
 * waiting report is retried unchanged, so neither memory nor counts depend on how long the outage lasts.
 */
final class Reporter {

    /**
     * What to report and how, fixed at start.
     */
    record Settings(
            TelemetryConsent consent,
            String pluginVersion,
            Supplier<PlatformSnapshot> platform,
            Executor serverExecutor,
            Duration initialDelay,
            Duration interval,
            double jitter,
            Duration serverTimeout,
            Consumer<ReportResult> listener,
            TelemetryLogger logger
    ) {
    }

    private static final long HOOK_TIMEOUT_MILLIS = 1000;

    private final Settings settings;
    private final MetricRegistry metrics;
    private final TelemetryStorage storage;
    private final Transport transport;
    private final RetryPolicy retryPolicy;
    private final LongSupplier clock;
    private final DoubleSupplier random;

    private final AtomicReference<CompletableFuture<ReportResult>> requested = new AtomicReference<>();
    private volatile ReportResult lastResult;
    private volatile boolean enabled;
    private volatile boolean closed;

    /**
     * Guards everything below and the building of reports. Only telemetry threads take it, because files are used while
     * it is held. Never held while waiting for the server or the network.
     */
    private final ReentrantLock lock = new ReentrantLock();
    /** Held while hooks run, so that two threads never read the same hook at once. */
    private final ReentrantLock hooks = new ReentrantLock();
    private final ArrayDeque<Report> pending = new ArrayDeque<>();
    private UUID installationId;
    private boolean pendingOnDisk;
    private int firstMetric;

    // Only touched by the worker.
    private long nextCollection;
    private long retryAt;
    private int failures;
    /** The problem in the log that is not over yet, or null. */
    private String loggedProblem;

    Reporter(Settings settings, MetricRegistry metrics, TelemetryStorage storage, Transport transport,
             RetryPolicy retryPolicy, LongSupplier clock, DoubleSupplier random) {
        this.settings = settings;
        this.metrics = metrics;
        this.storage = storage;
        this.transport = transport;
        this.retryPolicy = retryPolicy;
        this.clock = clock;
        this.random = random;
        this.nextCollection = clock.getAsLong() + settings.initialDelay().toNanos()
                + (long) (settings.interval().toNanos() * settings.jitter() * random.getAsDouble());
    }

    /**
     * Reads the server owner's choice.
     *
     * @return whether reports may be sent
     */
    boolean open() {
        try {
            enabled = storage.isEnabled(settings.consent(), settings.logger());
            if (enabled) return true;

            metrics.stopRecording();
            storage.deletePending();
        } catch (IOException | IllegalArgumentException e) {
            metrics.stopRecording();
            // Closing aborts whatever the worker is doing.
            if (!closed) warn("Telemetry is off: could not use its configuration", e);
        }
        return false;
    }

    /**
     * Waits until the server runs a first task, so that a slow start does not cost the first report. Closing interrupts
     * it.
     */
    void awaitServer() {
        CountDownLatch reached = new CountDownLatch(1);
        try {
            settings.serverExecutor().execute(reached::countDown);
            if (reached.await(settings.serverTimeout().toNanos(), TimeUnit.NANOSECONDS)) return;

            settings.logger().log(System.Logger.Level.INFO, "Telemetry waits for the server to run its first task", null);
            reached.await();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (RuntimeException e) {
            // Closed while waiting. Otherwise the first report runs into the same problem and logs it.
        }
    }

    /**
     * Does whatever is due and returns the nanoseconds until the next call.
     */
    long step() {
        CompletableFuture<ReportResult> request = requested.getAndSet(null);
        try {
            long now = clock.getAsLong();
            boolean waitingForRetry = failures > 0 && now - retryAt < 0;
            boolean due = failures > 0 || request != null || now - nextCollection >= 0;
            if (!waitingForRetry && due) work(request != null);
        } catch (RuntimeException e) {
            scheduleNextCollection();
            fail("Unexpected error", e);
        } finally {
            if (request != null) request.complete(closed ? idleResult() : lastResult);
        }
        return Math.max(0, (failures > 0 ? retryAt : nextCollection) - clock.getAsLong());
    }

    /**
     * Asks for a report now. Requests that arrive before the worker gets to it share one report.
     */
    CompletableFuture<ReportResult> request() {
        CompletableFuture<ReportResult> request = requested.updateAndGet(
                current -> current == null ? new CompletableFuture<>() : current);
        if (closed) request.complete(idleResult());
        // Callers get their own stage, so that one cannot complete the future for the others.
        return request.copy();
    }

    boolean hasRequest() {
        return requested.get() != null;
    }

    boolean isEnabled() {
        return enabled;
    }

    boolean isClosed() {
        return closed;
    }

    ReportResult lastResult() {
        return lastResult;
    }

    /**
     * Ends reporting without waiting for anything.
     *
     * @return false when it had ended before
     */
    synchronized boolean stop() {
        if (closed) return false;
        closed = true;

        CompletableFuture<ReportResult> request = requested.getAndSet(null);
        if (request != null) request.complete(idleResult());
        return true;
    }

    /**
     * Saves everything not delivered yet, for the next start. Requires {@link #stop()}.
     *
     * @param platform final state of the server, or null when it could not be read
     */
    void finish(PlatformSnapshot platform) {
        lock.lock();
        try {
            if (hasUnreportedCounts()) {
                loadStorage();
                if (platform != null) sealRemaining(platform);
            }
            if (!pending.isEmpty()) storage.savePending(pending);
        } catch (IOException e) {
            warn("Could not save the last telemetry report, its counts are lost", e);
        } finally {
            lock.unlock();
        }
    }

    /**
     * Reads new events from the hooks of {@link Counts} on the calling thread, after a hook that is still running
     * elsewhere. Requires {@link #stop()}.
     */
    void readFinalCounts() {
        // A hook closes the client. Reading it again from inside itself cannot work.
        if (hooks.isHeldByCurrentThread()) return;

        try {
            // Without a timeout first, which also works on a thread that is already interrupted.
            if (!hooks.tryLock() && !hooks.tryLock(HOOK_TIMEOUT_MILLIS, TimeUnit.MILLISECONDS)) {
                warn("A telemetry hook is still running, its latest counts are lost", null);
                return;
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            warn("Interrupted while a telemetry hook is running, its latest counts are lost", null);
            return;
        }
        Error failure = null;
        try {
            for (Metric metric : metrics.all()) {
                if (!(metric instanceof Counts)) continue;
                try {
                    metric.sampleSafely(settings.logger());
                } catch (Error e) {
                    // Not for us to handle, but the other hooks have counts too.
                    if (failure == null) failure = e;
                }
            }
        } finally {
            hooks.unlock();
        }
        if (failure != null) throw failure;
    }

    /**
     * Whether the current thread is inside a hook that was called for a report.
     */
    boolean isReadingHooks() {
        return hooks.isHeldByCurrentThread();
    }

    /**
     * Reads the server on the calling thread.
     *
     * @return null when it could not be read or the plugin is still loading
     */
    PlatformSnapshot finalPlatform() {
        try {
            return settings.platform().get();
        } catch (Exception | LinkageError e) {
            warn("Could not read the server state for the last telemetry report, its counts are lost", e);
            return null;
        }
    }

    private void work(boolean requestedNow) {
        if (!prepare() || !deliverPending()) return;

        if (requestedNow || clock.getAsLong() - nextCollection >= 0) {
            if (collect()) deliverPending();
        }
    }

    /**
     * Loads the installation id and leftover reports on first use.
     */
    private boolean prepare() {
        lock.lock();
        try {
            if (closed) return false;
            loadStorage();
            return true;
        } catch (IOException e) {
            scheduleNextCollection();
            fail("Could not read or create the telemetry files", e);
            return false;
        } finally {
            lock.unlock();
        }
    }

    private void loadStorage() throws IOException {
        if (installationId != null) return;

        UUID id = storage.installationId(settings.logger());
        pending.addAll(storage.loadPending(id, settings.logger()));
        pendingOnDisk = !pending.isEmpty();
        installationId = id;
    }

    /**
     * Sends waiting reports in order.
     *
     * @return true when none is left
     */
    private boolean deliverPending() {
        while (true) {
            Report report;
            lock.lock();
            try {
                if (closed) return false;
                report = pending.peek();
                if (report == null) return true;
            } finally {
                lock.unlock();
            }

            ReportResult result = send(report);

            lock.lock();
            try {
                // finish() saves the report. Sending it again after the restart is harmless.
                if (closed) return false;
                if (result.status() != Status.RETRYING) {
                    pending.remove();
                    if (pending.isEmpty() && pendingOnDisk) deletePendingFile();
                }
            } finally {
                lock.unlock();
            }

            publish(result);
            if (result.status() == Status.RETRYING) return false;
        }
    }

    private ReportResult send(Report report) {
        int httpStatus = 0;
        String retryAfter = null;
        String detail;
        try {
            Transport.Response response = transport.send(report.body());
            httpStatus = response.status();
            retryAfter = response.retryAfter();
            detail = "HTTP " + httpStatus + (response.message().isEmpty() ? "" : ": " + response.message());
            if (httpStatus < 400 && !RetryPolicy.isDelivered(httpStatus)) detail += " is not from a telemetry collector";
        } catch (IOException | RuntimeException e) {
            detail = e.toString();
        }

        if (RetryPolicy.isDelivered(httpStatus)) {
            failures = 0;
            return new ReportResult(Status.DELIVERED, report.id(), httpStatus, detail);
        }
        if (RetryPolicy.isRejected(httpStatus)) {
            failures = 0;
            return new ReportResult(Status.REJECTED, report.id(), httpStatus, detail);
        }

        failures++;
        retryAt = clock.getAsLong() + retryPolicy.nanos(failures, httpStatus, retryAfter);
        return new ReportResult(Status.RETRYING, report.id(), httpStatus, detail);
    }

    private void deletePendingFile() {
        try {
            storage.deletePending();
            pendingOnDisk = false;
        } catch (IOException e) {
            warn("Could not delete delivered telemetry reports, they are sent again after a restart", e);
        }
    }

    /**
     * Reads the server and builds a report.
     */
    private boolean collect() {
        scheduleNextCollection();
        PlatformSnapshot platform;
        try {
            platform = sampleOnServerThread();
        } catch (InterruptedException e) {
            fail("Interrupted", e);
            return false;
        } catch (TimeoutException e) {
            fail("The server did not answer within " + settings.serverTimeout().toSeconds() + "s", null);
            return false;
        } catch (ExecutionException e) {
            fail("Could not read the server state", e.getCause());
            return false;
        } catch (RuntimeException e) {
            fail("Could not reach the server thread", e);
            return false;
        }

        lock.lock();
        try {
            if (closed) return false;
            seal(platform, false);
            return true;
        } finally {
            lock.unlock();
        }
    }

    private PlatformSnapshot sampleOnServerThread() throws InterruptedException, ExecutionException, TimeoutException {
        CompletableFuture<PlatformSnapshot> sample = new CompletableFuture<>();
        settings.serverExecutor().execute(() -> {
            if (!hooks.tryLock()) {
                sample.completeExceptionally(new IllegalStateException("The previous read has not finished"));
                return;
            }
            try {
                // The worker gave up or the plugin stopped while this was queued.
                if (sample.isDone() || closed) return;

                PlatformSnapshot platform = settings.platform().get();
                for (Metric metric : metrics.all()) {
                    // readFinalCounts() waits for the current hook and reads the rest.
                    if (closed) return;
                    metric.sampleSafely(settings.logger());
                }
                sample.complete(platform);
            } catch (Exception | LinkageError e) {
                sample.completeExceptionally(e);
            } finally {
                hooks.unlock();
            }
        });
        try {
            return sample.get(settings.serverTimeout().toNanos(), TimeUnit.NANOSECONDS);
        } finally {
            sample.cancel(false);
        }
    }

    private boolean hasUnreportedCounts() {
        StringBuilder discarded = new StringBuilder();
        for (Metric metric : metrics.all()) {
            if (metric.write(discarded, true)) return true;
        }
        return false;
    }

    private void sealRemaining(PlatformSnapshot platform) {
        boolean complete = false;
        while (!complete && pending.size() < TelemetryStorage.MAX_PENDING) complete = seal(platform, true);
        if (!complete) warn("Too many telemetry reports are waiting, the latest counts are lost", null);
    }

    /**
     * Moves the current values into a new waiting report.
     *
     * @return false when metrics had to be left for the next report because of the size limit
     */
    private boolean seal(PlatformSnapshot platform, boolean accumulatedOnly) {
        UUID id = UUID.randomUUID();
        StringBuilder json = new StringBuilder(1024);
        appendHeader(json, id, platform);

        int bytes = Text.utf8Length(json, 0, json.length());
        List<Metric> all = metrics.all();
        int count = all.size();
        List<Metric> included = new ArrayList<>(count);
        boolean complete = true;
        for (int i = 0; i < count; i++) {
            Metric metric = all.get((firstMetric + i) % count);
            int mark = json.length();
            if (!included.isEmpty()) json.append(',');
            if (!metric.write(json, accumulatedOnly)) {
                json.setLength(mark);
                continue;
            }

            bytes += Text.utf8Length(json, mark, json.length());
            if (bytes > Report.MAX_BYTES - 2) {
                json.setLength(mark);
                // Start here next time, so that every metric gets its turn.
                firstMetric = (firstMetric + i) % count;
                complete = false;
                break;
            }
            included.add(metric);
        }
        json.append("}}");

        pending.add(new Report(id, json.toString().getBytes(StandardCharsets.UTF_8)));
        included.forEach(Metric::commit);
        return complete;
    }

    private void appendHeader(StringBuilder json, UUID id, PlatformSnapshot platform) {
        json.append("{\"schema\":1,\"reportId\":\"").append(id)
                .append("\",\"installationId\":\"").append(installationId).append('"');
        appendText(json, "pluginVersion", Text.clean(settings.pluginVersion(), "unknown"));
        appendText(json, "platform", Text.clean(platform.platform(), "unknown"));
        appendText(json, "minecraftVersion", Text.clean(platform.minecraftVersion(), "unknown"));
        json.append(",\"players\":").append(Math.clamp(platform.players(), 0, 10_000_000));
        if (platform.onlineMode() != null) json.append(",\"onlineMode\":").append(platform.onlineMode().booleanValue());
        appendText(json, "javaVersion", Text.clean(System.getProperty("java.version"), ""));
        appendText(json, "os", Text.clean(System.getProperty("os.name"), ""));
        json.append(",\"cores\":").append(Math.clamp(Runtime.getRuntime().availableProcessors(), 1, 65_535));
        json.append(",\"metrics\":{");
    }

    private static void appendText(StringBuilder json, String key, String clean) {
        if (!clean.isEmpty()) Text.quote(json.append(",\"").append(key).append("\":"), clean);
    }

    private void scheduleNextCollection() {
        double factor = 1 + settings.jitter() * (2 * random.getAsDouble() - 1);
        nextCollection = clock.getAsLong() + (long) (settings.interval().toNanos() * factor);
    }

    private void fail(String problem, Throwable cause) {
        // Closing aborts whatever the worker is doing.
        if (closed) return;

        warnOnce(problem, "No telemetry report was built: " + problem, cause);
        publish(ReportResult.withoutReport(Status.FAILED, problem));
    }

    private void publish(ReportResult result) {
        lastResult = result;
        logResult(result);
        try {
            settings.listener().accept(result);
        } catch (Exception | LinkageError e) {
            warn("The telemetry result listener failed", e);
        }
    }

    private void logResult(ReportResult result) {
        switch (result.status()) {
            case DELIVERED -> {
                if (loggedProblem != null) {
                    settings.logger().log(System.Logger.Level.INFO, "Telemetry reports are delivered again", null);
                }
                loggedProblem = null;
            }
            case RETRYING -> {
                long seconds = Math.max(1, TimeUnit.NANOSECONDS.toSeconds(retryAt - clock.getAsLong()));
                warnOnce("HTTP " + result.httpStatus(),
                        "Telemetry report failed (" + result.detail() + "), next attempt in " + seconds + "s", null);
            }
            case REJECTED -> warn("Telemetry report was rejected and dropped (" + result.detail() + ")", null);
            default -> {
                // Logged where it happened.
            }
        }
    }

    /**
     * Logs the start of a problem, not every attempt that runs into it again.
     */
    private void warnOnce(String problem, String message, Throwable cause) {
        if (!problem.equals(loggedProblem)) warn(message, cause);
        loggedProblem = problem;
    }

    void warn(String message, Throwable cause) {
        settings.logger().log(System.Logger.Level.WARNING, message, cause);
    }

    private ReportResult idleResult() {
        return enabled
                ? ReportResult.withoutReport(Status.CLOSED, "Telemetry is closed")
                : ReportResult.withoutReport(Status.DISABLED, "Telemetry is turned off on this server");
    }
}
