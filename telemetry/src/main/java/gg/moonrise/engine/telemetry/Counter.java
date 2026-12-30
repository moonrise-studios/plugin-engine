package gg.moonrise.engine.telemetry;

import java.util.concurrent.atomic.LongAdder;

/**
 * Counts events, such as joins or executed commands. Each report carries the events since the previous report.
 *
 * <p>Safe to call from any thread. Updates do not block and normally do not allocate.
 */
public final class Counter extends Metric {

    private final LongAdder total = new LongAdder();
    private long reported;
    private long written;

    Counter(String name, Recording recording) {
        super(name, recording);
    }

    /**
     * Adds one.
     */
    public void increment() {
        if (recording.on) total.increment();
    }

    /**
     * Adds an amount.
     *
     * @param amount zero or more
     */
    public void add(long amount) {
        requireNotNegative(amount);
        if (recording.on) total.add(amount);
    }

    @Override
    boolean write(StringBuilder json, boolean accumulatedOnly) {
        written = delta(total.sum(), reported);
        if (written == 0 && accumulatedOnly) return false;

        open(json, "counter").append(",\"value\":").append(written).append('}');
        return true;
    }

    @Override
    void commit() {
        reported += written;
    }
}
