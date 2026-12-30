package gg.moonrise.engine.telemetry;

import java.util.function.Supplier;

/**
 * One choice per server, such as the storage backend or language. Charted as a pie of servers per value.
 *
 * <p>Text is trimmed, stripped of control characters and cut to 96 UTF-8 bytes. A category without a value is left out
 * of the report. Never put player names, player ids or addresses in a category. Safe to call from any thread.
 */
public final class Category extends Metric {

    private final Supplier<String> hook;
    private volatile String value;

    Category(String name, Recording recording, Supplier<String> hook) {
        super(name, recording);
        this.hook = hook;
    }

    /**
     * Replaces the value.
     *
     * @param value the current value, null or blank to leave the category out of reports
     */
    public void set(String value) {
        if (recording.on) this.value = value;
    }

    @Override
    void sample() {
        if (hook == null) return;

        value = null;
        set(hook.get());
    }

    @Override
    boolean write(StringBuilder json, boolean accumulatedOnly) {
        String current = value;
        if (accumulatedOnly || current == null) return false;

        String cleaned = Text.clean(current);
        if (cleaned.isEmpty()) return false;

        Text.quote(open(json, "category").append(",\"value\":"), cleaned).append('}');
        return true;
    }
}
