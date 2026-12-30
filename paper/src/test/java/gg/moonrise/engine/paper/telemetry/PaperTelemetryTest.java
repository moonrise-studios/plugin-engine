package gg.moonrise.engine.paper.telemetry;

import gg.moonrise.engine.paper.telemetry.example.ExamplePlugin;
import gg.moonrise.engine.telemetry.ReportResult;
import gg.moonrise.engine.telemetry.ReportResult.Status;
import gg.moonrise.engine.telemetry.Telemetry;
import gg.moonrise.engine.telemetry.TelemetryConsent;
import gg.moonrise.moss.paper.MossPaper;
import io.papermc.paper.plugin.configuration.PluginMeta;
import io.papermc.paper.plugin.provider.classloader.ConfiguredPluginClassLoader;
import io.papermc.paper.plugin.provider.classloader.PluginClassLoaderGroup;
import io.papermc.paper.threadedregions.scheduler.AsyncScheduler;
import io.papermc.paper.threadedregions.scheduler.GlobalRegionScheduler;
import io.papermc.paper.threadedregions.scheduler.RegionScheduler;
import org.bukkit.Server;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.PluginDescriptionFile;
import org.bukkit.plugin.java.JavaPlugin;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.mockbukkit.mockbukkit.MockBukkit;
import org.mockbukkit.mockbukkit.ServerMock;

import java.lang.reflect.Proxy;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Timeout(30)
class PaperTelemetryTest {

    @TempDir
    Path dataFolder;

    private ServerMock server;

    @BeforeEach
    void setUpServer() {
        server = MockBukkit.mock(new SchedulingServer());
    }

    @AfterEach
    void tearDownServer() {
        MockBukkit.unmock();
    }

    @Test
    void reportsFromAnEnginePluginUntilTheLastComponentIsDisabled() throws Exception {
        JavaPlugin plugin = new ExampleLoader(server, dataFolder).load();
        plugin.onLoad();
        plugin.setEnabled(true);
        server.addPlayer();
        server.addPlayer();
        Telemetry telemetry = MossPaper.CONTEXT.getBean(Telemetry.class);
        CompletableFuture<ReportResult> request = telemetry.reportNow();
        while (!request.isDone()) {
            server.getScheduler().performOneTick();
            Thread.sleep(1);
        }
        assertEquals(Status.RETRYING, request.join().status());

        plugin.setEnabled(false);

        List<String> reports = Files.readAllLines(pendingReports(plugin));
        assertEquals(2, reports.size());
        String first = reports.getFirst();
        assertTrue(first.contains("\"pluginVersion\":\"" + plugin.getPluginMeta().getVersion() + "\""), first);
        assertTrue(first.contains("\"platform\":\"" + server.getName() + "\""), first);
        assertTrue(first.contains("\"minecraftVersion\":\"" + server.getMinecraftVersion() + "\""), first);
        assertTrue(first.contains("\"players\":2,\"onlineMode\":" + server.getOnlineMode()), first);
        assertTrue(first.contains("\"thread\":{\"type\":\"category\",\"value\":\"" + Thread.currentThread().getName()), first);
        assertTrue(first.contains("{\"enabled\":1}"), first);
        assertTrue(reports.getLast().contains("{\"disabled\":1}"), reports.getLast());
        assertFalse(telemetry.isEnabled());
    }

    @Test
    void worksWithoutTheEngineLifecycle() throws Exception {
        Plugin plugin = MockBukkit.createMockPlugin();
        Telemetry telemetry = PaperTelemetry.builder(plugin).endpoint("http://127.0.0.1:1").writeKey("example")
                .consent(TelemetryConsent.OPT_OUT).start();
        assertTrue(telemetry.ready().get());
        telemetry.counter("joins").increment();
        telemetry.close();

        assertEquals(1, Files.readAllLines(pendingReports(plugin)).size());
    }

    private static Path pendingReports(Plugin plugin) {
        return plugin.getDataFolder().toPath().resolve("telemetry/pending-reports.jsonl");
    }

    /** Loads the example like Paper does. MockBukkit would move it to the default package, where Moss scans everything. */
    private static final class ExampleLoader extends URLClassLoader implements ConfiguredPluginClassLoader {

        private final PluginDescriptionFile description =
                new PluginDescriptionFile("Example", "1.2.3", ExamplePlugin.class.getName());
        private final Server server;
        private final Path dataFolder;
        private JavaPlugin plugin;

        private ExampleLoader(Server server, Path dataFolder) {
            super(new URL[]{ExamplePlugin.class.getProtectionDomain().getCodeSource().getLocation()},
                    ExamplePlugin.class.getClassLoader());
            this.server = server;
            this.dataFolder = dataFolder;
        }

        private JavaPlugin load() throws ReflectiveOperationException {
            return (JavaPlugin) loadClass(ExamplePlugin.class.getName()).getConstructor().newInstance();
        }

        @Override
        protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
            if (!name.startsWith(ExamplePlugin.class.getPackageName())) return super.loadClass(name, resolve);
            synchronized (getClassLoadingLock(name)) {
                Class<?> loaded = findLoadedClass(name);
                return loaded == null ? findClass(name) : loaded;
            }
        }

        @Override
        public Class<?> loadClass(String name, boolean resolve, boolean checkGlobal, boolean checkLibraries)
                throws ClassNotFoundException {
            return loadClass(name, resolve);
        }

        @Override
        public void init(JavaPlugin plugin) {
            this.plugin = plugin;
            plugin.init(server, description, dataFolder.toFile(), dataFolder.resolve("example.jar").toFile(), this,
                    description, Logger.getLogger("Example"));
        }

        @Override
        public PluginMeta getConfiguration() {
            return description;
        }

        @Override
        public JavaPlugin getPlugin() {
            return plugin;
        }

        @Override
        public PluginClassLoaderGroup getGroup() {
            return null;
        }
    }

    /** Adds the region schedulers that MockBukkit does not implement. The global one runs on the next tick. */
    private static final class SchedulingServer extends ServerMock {

        @Override
        public GlobalRegionScheduler getGlobalRegionScheduler() {
            return proxy(GlobalRegionScheduler.class);
        }

        @Override
        public RegionScheduler getRegionScheduler() {
            return proxy(RegionScheduler.class);
        }

        @Override
        public AsyncScheduler getAsyncScheduler() {
            return proxy(AsyncScheduler.class);
        }

        private <T> T proxy(Class<T> type) {
            return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (proxy, method, args) -> {
                if (method.getName().equals("execute") && args.length == 2) {
                    getScheduler().runTask((Plugin) args[0], (Runnable) args[1]);
                }
                return null;
            }));
        }
    }
}
