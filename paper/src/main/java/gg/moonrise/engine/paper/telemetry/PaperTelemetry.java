package gg.moonrise.engine.paper.telemetry;

import gg.moonrise.engine.telemetry.PlatformSnapshot;
import gg.moonrise.engine.telemetry.Telemetry;
import gg.moonrise.engine.telemetry.TelemetryBuilder;
import gg.moonrise.engine.telemetry.TelemetryLogger;
import org.bukkit.Server;
import org.bukkit.plugin.Plugin;

import java.util.concurrent.Executor;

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
     * Prepares a client with the version, data directory, logger and server state of a plugin. Hooks run on the main
     * thread, on Folia on the global region thread.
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
                .serverExecutor(serverExecutor(plugin, isFolia(server.getClass().getClassLoader())))
                .platform(() -> new PlatformSnapshot(
                        server.getName(),
                        server.getMinecraftVersion(),
                        server.getOnlinePlayers().size(),
                        server.getOnlineMode()
                ));
    }

    /**
     * Paper keeps running Bukkit tasks while it is paused without players ({@code pause-when-empty-seconds}), but not
     * tasks of the global region. Folia supports only the latter.
     */
    static Executor serverExecutor(Plugin plugin, boolean folia) {
        Server server = plugin.getServer();
        return folia
                ? task -> server.getGlobalRegionScheduler().execute(plugin, task)
                : task -> server.getScheduler().runTask(plugin, task);
    }

    /**
     * Looks for the class that Paper documents for detecting Folia.
     */
    static boolean isFolia(ClassLoader serverLoader) {
        try {
            Class.forName("io.papermc.paper.threadedregions.RegionizedServer", false, serverLoader);
            return true;
        } catch (ClassNotFoundException e) {
            return false;
        }
    }
}
