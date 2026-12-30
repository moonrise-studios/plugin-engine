package gg.moonrise.engine.telemetry.support;

import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.Iterator;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The collector's rules for a report body, written independently of the client.
 */
public final class ReportContract {

    private static final long MAX_INTEGER = (1L << 53) - 1;
    private static final String UUID_V4 = "[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}";
    private static final Set<String> REQUIRED = Set.of("schema", "reportId", "installationId", "pluginVersion",
            "platform", "minecraftVersion", "players", "metrics");
    private static final Set<String> OPTIONAL = Set.of("onlineMode", "javaVersion", "os", "cores");
    private static final ObjectMapper JSON = JsonMapper.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .build();

    private ReportContract() {
    }

    /**
     * Parses a body and fails when the collector would answer 400 or 413.
     */
    public static JsonNode parse(byte[] body) {
        assertTrue(body.length <= 65_536, "body has " + body.length + " bytes");
        JsonNode report;
        try {
            report = JSON.readTree(body);
        } catch (IOException e) {
            throw new UncheckedIOException(new String(body, StandardCharsets.UTF_8), e);
        }

        Set<String> keys = new HashSet<>();
        report.fieldNames().forEachRemaining(keys::add);
        assertTrue(keys.containsAll(REQUIRED), "missing keys in " + keys);
        keys.removeAll(REQUIRED);
        assertTrue(OPTIONAL.containsAll(keys), "unknown keys in " + keys);

        integer(report.get("schema"), 1, 1);
        assertTrue(report.get("reportId").textValue().matches(UUID_V4));
        assertTrue(report.get("installationId").textValue().matches(UUID_V4));
        for (String key : Set.of("pluginVersion", "platform", "minecraftVersion")) text(report.get(key));
        integer(report.get("players"), 0, 10_000_000);
        if (report.has("onlineMode")) assertTrue(report.get("onlineMode").isBoolean());
        if (report.has("javaVersion")) text(report.get("javaVersion"));
        if (report.has("os")) text(report.get("os"));
        if (report.has("cores")) integer(report.get("cores"), 1, 65_535);

        assertTrue(report.get("metrics").isObject());
        assertTrue(report.get("metrics").size() <= 64);
        for (Iterator<Map.Entry<String, JsonNode>> it = report.get("metrics").fields(); it.hasNext(); ) {
            Map.Entry<String, JsonNode> metric = it.next();
            assertTrue(metric.getKey().matches("[a-zA-Z][a-zA-Z0-9_.-]{0,63}"), metric.getKey());
            metric(metric.getValue());
        }
        return report;
    }

    private static void metric(JsonNode metric) {
        JsonNode value = metric.get("value");
        switch (metric.get("type").textValue()) {
            case "counter" -> integer(value, 0, MAX_INTEGER);
            case "gauge" -> number(value);
            case "category" -> text(value);
            case "counts" -> {
                assertTrue(value.isObject() && value.size() >= 1 && value.size() <= 32, value.toString());
                value.fieldNames().forEachRemaining(ReportContract::text);
                value.forEach(amount -> integer(amount, 0, MAX_INTEGER));
            }
            case "histogram" -> {
                JsonNode bounds = metric.get("bounds");
                JsonNode counts = metric.get("counts");
                assertEquals(3, metric.size());
                assertTrue(bounds.isArray() && bounds.size() >= 1 && bounds.size() <= 31);
                assertEquals(bounds.size() + 1, counts.size());
                for (int i = 0; i < bounds.size(); i++) {
                    number(bounds.get(i));
                    if (i > 0) assertTrue(bounds.get(i).doubleValue() > bounds.get(i - 1).doubleValue());
                }
                counts.forEach(amount -> integer(amount, 0, MAX_INTEGER));
                return;
            }
            default -> throw new AssertionError("unknown metric type " + metric);
        }
        assertEquals(2, metric.size(), "unknown keys in " + metric);
    }

    private static void number(JsonNode value) {
        assertTrue(value.isNumber() && Math.abs(value.doubleValue()) <= 1e15, String.valueOf(value));
    }

    private static void integer(JsonNode value, long min, long max) {
        assertTrue(value.isIntegralNumber() && value.canConvertToLong(), String.valueOf(value));
        assertTrue(value.longValue() >= min && value.longValue() <= max, String.valueOf(value));
    }

    private static void text(JsonNode value) {
        assertTrue(value.isTextual(), String.valueOf(value));
        text(value.textValue());
    }

    private static void text(String value) {
        assertTrue(!value.isBlank(), "blank text");
        assertTrue(value.getBytes(StandardCharsets.UTF_8).length <= 96, value);
        assertTrue(value.codePoints().noneMatch(Character::isISOControl), value);
    }
}
