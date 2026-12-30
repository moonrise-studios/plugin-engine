package gg.moonrise.engine.telemetry;

import java.util.Arrays;
import java.util.concurrent.atomic.LongAdder;

/**
 * Counts observations per range, such as query times in milliseconds. Each report carries the observations since the
 * previous report.
 *
 * <p>Bounds are inclusive upper limits. Bounds {@code 5, 25} make the ranges up to 5, above 5 up to 25, and above 25.
 * Safe to call from any thread. Updates do not block and normally do not allocate.
 */
public final class Histogram extends Metric {

    private static final int MAX_BOUNDS = 31;

    private final double[] bounds;
    private final LongAdder[] totals;
    private final long[] reported;
    private final long[] written;

    Histogram(String name, Recording recording, double[] bounds) {
        super(name, recording);
        this.bounds = bounds;
        this.totals = new LongAdder[bounds.length + 1];
        Arrays.setAll(totals, i -> new LongAdder());
        this.reported = new long[totals.length];
        this.written = new long[totals.length];
    }

    /**
     * Counts one observation.
     *
     * @param value the observed value, {@link Double#NaN} is ignored
     */
    public void record(double value) {
        if (!recording.on || Double.isNaN(value)) return;

        int bucket = 0;
        while (bucket < bounds.length && value > bounds[bucket]) bucket++;
        totals[bucket].increment();
    }

    boolean hasBounds(double[] other) {
        return Arrays.equals(bounds, other);
    }

    static double[] checkBounds(double[] bounds) {
        if (bounds.length == 0 || bounds.length > MAX_BOUNDS) {
            throw new IllegalArgumentException("A histogram needs 1 to " + MAX_BOUNDS + " bounds");
        }
        for (int i = 0; i < bounds.length; i++) {
            if (!(Math.abs(bounds[i]) <= MAX_NUMBER) || (i > 0 && bounds[i] <= bounds[i - 1])) {
                throw new IllegalArgumentException(
                        "Histogram bounds must be finite, within 1e15 and strictly increasing: " + Arrays.toString(bounds));
            }
        }
        return bounds.clone();
    }

    @Override
    boolean write(StringBuilder json, boolean accumulatedOnly) {
        boolean empty = true;
        for (int i = 0; i < totals.length; i++) {
            written[i] = delta(totals[i].sum(), reported[i]);
            empty &= written[i] == 0;
        }
        if (empty) return false;

        open(json, "histogram").append(",\"bounds\":[");
        for (int i = 0; i < bounds.length; i++) {
            if (i > 0) json.append(',');
            json.append(bounds[i]);
        }
        json.append("],\"counts\":[");
        for (int i = 0; i < written.length; i++) {
            if (i > 0) json.append(',');
            json.append(written[i]);
        }
        json.append("]}");
        return true;
    }

    @Override
    void commit() {
        for (int i = 0; i < reported.length; i++) reported[i] += written[i];
    }
}
