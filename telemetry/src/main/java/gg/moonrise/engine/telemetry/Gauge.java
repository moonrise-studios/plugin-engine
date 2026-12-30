package gg.moonrise.engine.telemetry;

import java.util.concurrent.atomic.AtomicLong;
import java.util.function.DoubleSupplier;

/**
 * A number that goes up and down, such as TPS or open auctions. Each report carries the current value.
 *
 * <p>A gauge without a value is left out of the report. So is a value that is not finite or whose magnitude is above
 * {@code 1e15}. Safe to call from any thread, without blocking or allocating.
 */
public final class Gauge extends Metric {

    private static final long UNSET = Double.doubleToRawLongBits(Double.NaN);

    private final AtomicLong bits = new AtomicLong(UNSET);
    private final DoubleSupplier hook;

    Gauge(String name, Recording recording, DoubleSupplier hook) {
        super(name, recording);
        this.hook = hook;
    }

    /**
     * Replaces the value.
     *
     * @param value the current value, {@link Double#NaN} to leave the gauge out of reports
     */
    public void set(double value) {
        if (recording.on) bits.set(Double.doubleToRawLongBits(value));
    }

    /**
     * Changes the value by an amount, starting from zero when the gauge has no value.
     *
     * @param amount the change, may be negative
     */
    public void add(double amount) {
        if (!recording.on) return;

        long current;
        double value;
        do {
            current = bits.get();
            value = Double.longBitsToDouble(current);
        } while (!bits.compareAndSet(
                current, Double.doubleToRawLongBits(Double.isNaN(value) ? amount : value + amount)));
    }

    @Override
    void sample() {
        if (hook == null) return;

        bits.set(UNSET);
        set(hook.getAsDouble());
    }

    @Override
    boolean write(StringBuilder json, boolean accumulatedOnly) {
        double value = Double.longBitsToDouble(bits.get());
        if (accumulatedOnly || !(Math.abs(value) <= MAX_NUMBER)) return false;

        open(json, "gauge").append(",\"value\":").append(value).append('}');
        return true;
    }
}
