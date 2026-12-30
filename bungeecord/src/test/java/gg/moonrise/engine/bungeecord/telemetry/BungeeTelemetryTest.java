package gg.moonrise.engine.bungeecord.telemetry;

import gg.moonrise.engine.telemetry.Telemetry;
import gg.moonrise.engine.telemetry.TelemetryConsent;
import net.md_5.bungee.api.ProxyConfig;
import net.md_5.bungee.api.ProxyServer;
import net.md_5.bungee.api.plugin.Plugin;
import net.md_5.bungee.api.plugin.PluginDescription;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class BungeeTelemetryTest {

    @TempDir
    Path dataFolder;

    @Test
    void reportsThePluginAndTheProxy() throws Exception {
        ProxyConfig config = mock(ProxyConfig.class);
        when(config.isOnlineMode()).thenReturn(true);
        ProxyServer proxy = mock(ProxyServer.class);
        when(proxy.getName()).thenReturn("BungeeCord");
        when(proxy.getGameVersion()).thenReturn("1.8.x-1.21.x");
        when(proxy.getOnlineCount()).thenReturn(7);
        when(proxy.getConfig()).thenReturn(config);
        PluginDescription description = new PluginDescription();
        description.setVersion("1.2.3");
        Plugin plugin = mock(Plugin.class);
        when(plugin.getProxy()).thenReturn(proxy);
        when(plugin.getDescription()).thenReturn(description);
        when(plugin.getDataFolder()).thenReturn(dataFolder.toFile());
        when(plugin.getLogger()).thenReturn(Logger.getAnonymousLogger());

        Telemetry telemetry = BungeeTelemetry.builder(plugin).endpoint("http://127.0.0.1:1").writeKey("example")
                .consent(TelemetryConsent.OPT_OUT).start();
        assertTrue(telemetry.ready().get());
        telemetry.counter("joins").increment();
        telemetry.close();

        String report = Files.readString(dataFolder.resolve("telemetry/pending-reports.jsonl"));
        assertTrue(report.contains("\"pluginVersion\":\"1.2.3\",\"platform\":\"BungeeCord\","
                + "\"minecraftVersion\":\"1.8.x-1.21.x\",\"players\":7,\"onlineMode\":true"), report);
    }
}
