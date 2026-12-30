package gg.moonrise.engine.bungeecord.telemetry;

import gg.moonrise.engine.telemetry.PlatformSnapshot;
import gg.moonrise.engine.telemetry.Telemetry;
import gg.moonrise.engine.telemetry.TelemetryBuilder;
import gg.moonrise.engine.telemetry.TelemetryLogger;
import net.md_5.bungee.api.ProxyServer;
import net.md_5.bungee.api.plugin.Plugin;

/**
 * Connects {@link Telemetry} to a BungeeCord plugin.
 *
 * <p>In a {@code BungeePlugin}, return the started client from a Spring {@code @Bean} method. Spring closes it after all
 * {@code Disableable} components. Any other plugin calls {@code start()} in {@code onEnable()} and
 * {@link Telemetry#close()} in {@code onDisable()}.
 */
public final class BungeeTelemetry {

    private BungeeTelemetry() {
    }

    /**
     * Prepares a client with the version, data directory, logger and proxy state of a plugin. Hooks run on the telemetry
     * thread. The Minecraft version is the range of versions that the proxy supports.
     *
     * @param plugin the plugin to report
     * @return a builder that still needs an endpoint and a write key
     */
    public static TelemetryBuilder builder(Plugin plugin) {
        ProxyServer proxy = plugin.getProxy();
        return Telemetry.builder()
                .pluginVersion(plugin.getDescription().getVersion())
                .dataDirectory(plugin.getDataFolder().toPath())
                .logger(TelemetryLogger.of(plugin.getLogger()))
                .platform(() -> new PlatformSnapshot(
                        proxy.getName(),
                        proxy.getGameVersion(),
                        proxy.getOnlineCount(),
                        proxy.getConfig().isOnlineMode()
                ));
    }
}
