package gg.moonrise.engine.paper.telemetry;

import gg.moonrise.engine.telemetry.PlatformSnapshot;
import gg.moonrise.engine.telemetry.Telemetry;
import gg.moonrise.engine.telemetry.TelemetryBuilder;
import gg.moonrise.engine.telemetry.TelemetryLogger;
import org.bukkit.Server;
import org.bukkit.plugin.Plugin;

/**
 * Connects {@link Telemetry} to a Paper or Folia plugin.
 *
 * <p>In a {@code PaperPlugin}, declare the client as a bean. Spring closes it after all {@code Disableable} components.
 *
 * <pre>{@code
 * @Configuration
 * public class TelemetryConfiguration {
 *
 *     @Bean
 *     public Telemetry telemetry(PaperPlugin plugin) {
 *         return PaperTelemetry.builder(plugin)
 *                 .endpoint("https://telemetry.example.com")
 *                 .writeKey("...")
 *                 .start();
 *     }
 * }
 * }</pre>
 *
 * <p>Any other plugin calls {@code start()} in {@code onEnable()} and {@link Telemetry#close()} in {@code onDisable()}.
 */
public final class PaperTelemetry {

    private PaperTelemetry() {
    }

    /**
     * Prepares a client with the version, data directory, logger and server state of a plugin. Hooks run on the global
     * region thread, which is the main thread on Paper.
     *
     * @param plugin the plugin to report
     * @return a builder that still needs an endpoint and a write key
     */
    public static TelemetryBuilder builder(Plugin plugin) {
        Server server = plugin.getServer();
        return Telemetry.builder()
                .pluginVersion(plugin.getPluginMeta().getVersion())
                .dataDirectory(plugin.getDataFolder().toPath())
                .logger(TelemetryLogger.of(plugin.getLogger()))
                .serverExecutor(task -> server.getGlobalRegionScheduler().execute(plugin, task))
                .platform(() -> new PlatformSnapshot(
                        server.getName(),
                        server.getMinecraftVersion(),
                        server.getOnlinePlayers().size(),
                        server.getOnlineMode()
                ));
    }
}
