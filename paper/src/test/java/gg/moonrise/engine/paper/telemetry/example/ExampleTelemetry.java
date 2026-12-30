package gg.moonrise.engine.paper.telemetry.example;

import gg.moonrise.engine.paper.PaperPlugin;
import gg.moonrise.engine.paper.telemetry.PaperTelemetry;
import gg.moonrise.engine.telemetry.Telemetry;
import gg.moonrise.engine.telemetry.TelemetryConsent;
import gg.moonrise.moss.spring.Enableable;
import org.springframework.beans.factory.ListableBeanFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class ExampleTelemetry {

    @Bean
    public Telemetry telemetry(PaperPlugin plugin, ListableBeanFactory beans) {
        // Any component may look for others while the plugin loads. Spring caches the answer, which must not hide
        // the enable signal from Moss later.
        beans.getBeanNamesForType(Enableable.class);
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
