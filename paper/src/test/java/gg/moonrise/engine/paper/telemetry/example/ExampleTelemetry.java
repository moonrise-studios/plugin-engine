package gg.moonrise.engine.paper.telemetry.example;

import gg.moonrise.engine.paper.PaperPlugin;
import gg.moonrise.engine.paper.telemetry.PaperTelemetry;
import gg.moonrise.engine.telemetry.Telemetry;
import gg.moonrise.engine.telemetry.TelemetryConsent;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class ExampleTelemetry {

    @Bean
    public Telemetry telemetry(PaperPlugin plugin) {
        Telemetry telemetry = PaperTelemetry.builder(plugin)
                // Nothing listens here, so reports stay in the pending file where the test reads them.
                .endpoint("http://127.0.0.1:1")
                .writeKey("example")
                .consent(TelemetryConsent.OPT_OUT)
                .start();
        telemetry.category("thread", () -> Thread.currentThread().getName());
        return telemetry;
    }
}
