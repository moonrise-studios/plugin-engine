package gg.moonrise.engine.velocity.telemetry;

import com.velocitypowered.api.event.EventManager;
import com.velocitypowered.api.event.proxy.ProxyInitializeEvent;
import com.velocitypowered.api.event.proxy.ProxyShutdownEvent;
import com.velocitypowered.api.network.ProtocolVersion;
import com.velocitypowered.api.plugin.PluginContainer;
import com.velocitypowered.api.plugin.PluginDescription;
import com.velocitypowered.api.plugin.PluginManager;
import com.velocitypowered.api.proxy.ProxyServer;
import com.velocitypowered.api.proxy.config.ProxyConfig;
import com.velocitypowered.api.scheduler.Scheduler;
import com.velocitypowered.api.util.ProxyVersion;
import gg.moonrise.engine.telemetry.Telemetry;
import gg.moonrise.engine.velocity.telemetry.example.ExampleVelocityPlugin;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class VelocityTelemetryTest {

    @TempDir
    Path dataDirectory;

    @Test
    void followsTheLifecycleOfAnEnginePlugin() throws Exception {
        PluginDescription description = fake(PluginDescription.class, Map.of("getVersion", Optional.of("1.2.3")));
        PluginContainer container = fake(PluginContainer.class, Map.of("getDescription", description));
        ProxyServer server = fake(ProxyServer.class, Map.of(
                "getPluginManager", fake(PluginManager.class, Map.of("fromInstance", Optional.of(container))),
                "getEventManager", fake(EventManager.class, Map.of()),
                "getScheduler", fake(Scheduler.class, Map.of("tasksByPlugin", List.of())),
                "getVersion", new ProxyVersion("Velocity", "Example", "3.4.0"),
                "getConfiguration", fake(ProxyConfig.class, Map.of("isOnlineMode", true)),
                "getPlayerCount", 7
        ));
        ExampleVelocityPlugin plugin = new ExampleVelocityPlugin(server, dataDirectory);

        plugin.onProxyInitialization(new ProxyInitializeEvent());
        Telemetry telemetry = ExampleVelocityPlugin.CONTEXT.getBean(Telemetry.class);
        assertTrue(telemetry.ready().get());
        telemetry.counter("joins").increment();
        plugin.onProxyShutdown(new ProxyShutdownEvent());

        assertFalse(telemetry.isEnabled());
        String report = Files.readString(dataDirectory.resolve("telemetry/pending-reports.jsonl"));
        assertTrue(report.contains("\"pluginVersion\":\"1.2.3\",\"platform\":\"Velocity\",\"minecraftVersion\":\""
                + ProtocolVersion.MAXIMUM_VERSION.getMostRecentSupportedVersion()
                + "\",\"players\":7,\"onlineMode\":true"), report);
    }

    private static <T> T fake(Class<T> type, Map<String, Object> results) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type},
                (proxy, method, args) -> results.get(method.getName())));
    }
}
