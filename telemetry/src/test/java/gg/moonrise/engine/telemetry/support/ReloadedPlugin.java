package gg.moonrise.engine.telemetry.support;

import gg.moonrise.engine.telemetry.PlatformSnapshot;
import gg.moonrise.engine.telemetry.ReportResult.Status;
import gg.moonrise.engine.telemetry.Telemetry;
import gg.moonrise.engine.telemetry.TelemetryConsent;

import java.nio.file.Path;
import java.util.concurrent.TimeUnit;
import java.util.function.BiConsumer;

/**
 * A plugin that starts, reports and stops. Tests run it in a class loader of its own.
 */
public final class ReloadedPlugin implements BiConsumer<String, Path> {

    @Override
    public void accept(String endpoint, Path data) {
        try (Telemetry telemetry = Telemetry.builder()
                .endpoint(endpoint)
                .writeKey("test")
                .pluginVersion("1")
                .dataDirectory(data)
                .platform(() -> new PlatformSnapshot("Paper", "1.21.8", 1, true))
                .consent(TelemetryConsent.OPT_OUT)
                .start()) {
            telemetry.gauge("g", () -> 1);
            Status status = telemetry.reportNow().get(5, TimeUnit.SECONDS).status();
            if (status != Status.DELIVERED) throw new IllegalStateException("report was " + status);
            telemetry.counter("c").increment();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
