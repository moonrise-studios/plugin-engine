package gg.moonrise.engine.telemetry;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.Supplier;

/**
 * Counts events per label, such as uses of each command. Charted as a bar or pie. Each report carries the events since
 * the previous report.
 *
 * <p>Use a small fixed set of labels. The first {@value #MAX_LABELS} labels are kept until the plugin stops and all
 * further labels are counted together as {@value #OTHER}, so memory stays bounded and no event is lost. Labels are
 * cleaned like {@link Category} text. Never use player names, player ids or addresses as labels.
 *
 * <p>Safe to call from any thread. Updates of a known label do not block and normally do not allocate.
 */
public final class Counts extends Metric {

    /** Number of distinct labels, not counting {@link #OTHER}. */
    public static final int MAX_LABELS = 31;
    /** Label for everything beyond {@link #MAX_LABELS}. */
    public static final String OTHER = "Other";

    private static final String BLANK = "Unknown";

    private final Map<String, Series> series = new ConcurrentHashMap<>();
    private final Supplier<? extends Map<String, ? extends Number>> hook;
    private volatile Series overflow;

    Counts(String name, Recording recording, Supplier<? extends Map<String, ? extends Number>> hook) {
        super(name, recording);
        this.hook = hook;
    }

    /**
     * Adds one to a label.
     *
     * @param label what happened, null or blank counts as {@code Unknown}
     */
    public void increment(String label) {
        add(label, 1);
    }

    /**
     * Adds an amount to a label.
     *
     * @param label  what happened, null or blank counts as {@code Unknown}
     * @param amount zero or more
     */
    public void add(String label, long amount) {
        requireNotNegative(amount);
        if (recording.on) series(label).total.add(amount);
    }

    private Series series(String label) {
        Series known = label == null ? null : series.get(label);
        if (known != null) return known;

        String cleaned = Text.clean(label, BLANK);
        known = series.get(cleaned);
        if (known != null) return known;

        Series other = overflow;
        return other != null ? other : register(cleaned);
    }

    private synchronized Series register(String label) {
        Series known = series.get(label);
        if (known != null) return known;

        int labels = series.size() - (series.containsKey(OTHER) ? 1 : 0);
        if (labels < MAX_LABELS || label.equals(OTHER)) {
            return series.computeIfAbsent(label, ignored -> new Series());
        }

        overflow = series.computeIfAbsent(OTHER, ignored -> new Series());
        return overflow;
    }

    @Override
    void sample() {
        if (hook == null) return;

        Map<String, ? extends Number> amounts = hook.get();
        if (amounts == null) return;
        // Check everything first, so that a bad entry does not leave the map half counted.
        amounts.values().forEach(amount -> requireNotNegative(amount.longValue()));
        amounts.forEach((label, amount) -> add(label, amount.longValue()));
    }

    @Override
    boolean write(StringBuilder json, boolean accumulatedOnly) {
        open(json, "counts").append(",\"value\":{");
        boolean empty = true;
        for (Map.Entry<String, Series> entry : series.entrySet()) {
            Series counted = entry.getValue();
            counted.written = delta(counted.total.sum(), counted.reported);
            if (counted.written == 0) continue;

            if (!empty) json.append(',');
            Text.quote(json, entry.getKey()).append(':').append(counted.written);
            empty = false;
        }
        json.append("}}");
        return !empty;
    }

    @Override
    void commit() {
        for (Series counted : series.values()) {
            counted.reported += counted.written;
            counted.written = 0;
        }
    }

    private static final class Series {
        private final LongAdder total = new LongAdder();
        private long reported;
        private long written;
    }
}
