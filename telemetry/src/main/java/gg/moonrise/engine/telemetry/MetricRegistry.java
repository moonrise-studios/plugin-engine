package gg.moonrise.engine.telemetry;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Function;
import java.util.regex.Pattern;

/**
 * The metrics of one plugin, in registration order.
 */
final class MetricRegistry {

    static final int MAX_METRICS = 64;

    private static final Pattern NAME = Pattern.compile("[a-zA-Z][a-zA-Z0-9_.-]{0,63}");

    private final Map<String, Metric> byName = new ConcurrentHashMap<>();
    private final List<Metric> ordered = new CopyOnWriteArrayList<>();
    private final Recording recording = new Recording();

    /**
     * Makes all current and future metrics ignore updates.
     */
    void stopRecording() {
        recording.on = false;
    }

    /**
     * Returns the metric with this name, creating it on first use.
     */
    <T extends Metric> T obtain(String name, Class<T> type, Function<Recording, T> factory) {
        Metric existing = byName.get(name);
        if (existing == null) {
            synchronized (this) {
                existing = byName.get(name);
                if (existing == null) return register(name, factory.apply(recording));
            }
        }
        if (type.isInstance(existing)) return type.cast(existing);
        throw new IllegalStateException("Metric '" + name + "' is already registered with another type");
    }

    /**
     * Registers a metric that reads from a hook. Two hooks for one name are a mistake, so this never reuses a metric.
     */
    synchronized <T extends Metric> T create(String name, Function<Recording, T> factory) {
        if (byName.containsKey(name)) {
            throw new IllegalStateException("Metric '" + name + "' is already registered");
        }
        return register(name, factory.apply(recording));
    }

    List<Metric> all() {
        return ordered;
    }

    private <T extends Metric> T register(String name, T metric) {
        if (!NAME.matcher(name).matches()) {
            throw new IllegalArgumentException("Metric name '" + name + "' must match " + NAME.pattern());
        }
        if (ordered.size() >= MAX_METRICS) {
            throw new IllegalStateException("At most " + MAX_METRICS + " metrics can be registered");
        }
        ordered.add(metric);
        byName.put(name, metric);
        return metric;
    }
}
