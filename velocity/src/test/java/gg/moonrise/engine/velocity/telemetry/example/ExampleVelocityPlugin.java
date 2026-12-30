package gg.moonrise.engine.velocity.telemetry.example;

import com.velocitypowered.api.proxy.ProxyServer;
import gg.moonrise.engine.velocity.VelocityPlugin;

import java.nio.file.Path;

public class ExampleVelocityPlugin extends VelocityPlugin {

    public ExampleVelocityPlugin(ProxyServer server, Path dataDirectory) {
        super(server, dataDirectory);
    }
}
