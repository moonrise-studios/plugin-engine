package gg.moonrise.engine.velocity.telemetry.example;

import com.velocitypowered.api.proxy.ProxyServer;
import gg.moonrise.engine.telemetry.Telemetry;
import gg.moonrise.engine.telemetry.TelemetryConsent;
import gg.moonrise.engine.velocity.VelocityPlugin;
import gg.moonrise.engine.velocity.telemetry.VelocityTelemetry;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class ExampleTelemetry {

    @Bean
    public Telemetry telemetry(ProxyServer server, VelocityPlugin plugin) {
        return VelocityTelemetry.builder(server, plugin)
                // Nothing listens here, so reports stay in the pending file where the test reads them.
                .endpoint("http://127.0.0.1:1")
                .writeKey("example")
                .consent(TelemetryConsent.OPT_OUT)
                .start();
    }
}
