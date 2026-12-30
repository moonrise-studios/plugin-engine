package gg.moonrise.engine.velocity.telemetry;

import com.velocitypowered.api.network.ProtocolVersion;
import com.velocitypowered.api.proxy.ProxyServer;
import gg.moonrise.engine.telemetry.PlatformSnapshot;
import gg.moonrise.engine.telemetry.Telemetry;
import gg.moonrise.engine.telemetry.TelemetryBuilder;
import gg.moonrise.engine.telemetry.TelemetryLogger;
import gg.moonrise.engine.velocity.VelocityPlugin;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Path;

/**
 * Connects {@link Telemetry} to a Velocity plugin.
 *
 * <p>In a {@link VelocityPlugin}, return the started client from a Spring {@code @Bean} method. Spring closes it after
 * all {@code Disableable} components. Any other plugin calls {@code start()} on {@code ProxyInitializeEvent} and
 * {@link Telemetry#close()} on {@code ProxyShutdownEvent}.
 */
public final class VelocityTelemetry {

    private VelocityTelemetry() {
    }

    /**
     * Prepares a client for an Engine plugin.
     *
     * @param server the proxy
     * @param plugin the plugin to report
     * @return a builder that still needs an endpoint and a write key
     */
    public static TelemetryBuilder builder(ProxyServer server, VelocityPlugin plugin) {
        return builder(server, plugin, plugin.directory());
    }

    /**
     * Prepares a client with the version, logger and proxy state of a plugin. Hooks run on the telemetry thread. The
     * Minecraft version is the newest version that the proxy supports.
     *
     * @param server        the proxy
     * @param plugin        the plugin instance to report
     * @param dataDirectory the injected {@code @DataDirectory} of the plugin
     * @return a builder that still needs an endpoint and a write key
     */
    public static TelemetryBuilder builder(ProxyServer server, Object plugin, Path dataDirectory) {
        String version = server.getPluginManager().fromInstance(plugin)
                .flatMap(container -> container.getDescription().getVersion())
                .orElse("unknown");
        return Telemetry.builder()
                .pluginVersion(version)
                .dataDirectory(dataDirectory)
                .logger(logger(LoggerFactory.getLogger(plugin.getClass())))
                .platform(() -> new PlatformSnapshot(
                        server.getVersion().getName(),
                        ProtocolVersion.MAXIMUM_VERSION.getMostRecentSupportedVersion(),
                        server.getPlayerCount(),
                        server.getConfiguration().isOnlineMode()
                ));
    }

    private static TelemetryLogger logger(Logger logger) {
        return (level, message, cause) -> {
            if (level == System.Logger.Level.INFO) {
                logger.info(message, cause);
            } else {
                logger.warn(message, cause);
            }
        };
    }
}
