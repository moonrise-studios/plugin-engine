package gg.moonrise.engine.paper.telemetry;

import gg.moonrise.engine.paper.telemetry.example.ExamplePlugin;
import gg.moonrise.engine.telemetry.ReportResult;
import gg.moonrise.engine.telemetry.ReportResult.Status;
import gg.moonrise.engine.telemetry.Telemetry;
import gg.moonrise.engine.telemetry.TelemetryBuilder;
import gg.moonrise.engine.telemetry.TelemetryConsent;
import gg.moonrise.moss.paper.MossPaper;
import io.papermc.paper.plugin.configuration.PluginMeta;
import io.papermc.paper.plugin.provider.classloader.ConfiguredPluginClassLoader;
import io.papermc.paper.plugin.provider.classloader.PluginClassLoaderGroup;
import io.papermc.paper.threadedregions.scheduler.AsyncScheduler;
import io.papermc.paper.threadedregions.scheduler.GlobalRegionScheduler;
import io.papermc.paper.threadedregions.scheduler.RegionScheduler;
import org.bukkit.Server;
import org.bukkit.plugin.IllegalPluginAccessException;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.PluginDescriptionFile;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.mockbukkit.mockbukkit.MockBukkit;
import org.mockbukkit.mockbukkit.ServerMock;
import org.mockbukkit.mockbukkit.scheduler.BukkitSchedulerMock;
import org.springframework.asm.ClassWriter;
import org.springframework.asm.Opcodes;

import java.lang.reflect.Proxy;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Timeout(30)
class PaperTelemetryTest {

    @TempDir
    Path dataFolder;

    private SchedulingServer server;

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
        tickUntil(request::isDone);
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
    void theFirstReportWaitsUntilTheEnginePluginIsEnabled() throws Exception {
        JavaPlugin plugin = new ExampleLoader(server, dataFolder).load();
        plugin.onLoad();
        BlockingQueue<ReportResult> results = new LinkedBlockingQueue<>();
        List<Thread> readers = new CopyOnWriteArrayList<>();
        // The interval is ten minutes, so a failed first attempt would never be repeated here.
        Telemetry telemetry = whileLoading(plugin).onResult(results::add).start();
        telemetry.gauge("g", () -> {
            readers.add(Thread.currentThread());
            return 1;
        });
        CompletableFuture<ReportResult> request = MossPaper.CONTEXT.getBean(Telemetry.class).reportNow();

        assertNull(results.poll(300, TimeUnit.MILLISECONDS));
        assertFalse(request.isDone());

        plugin.setEnabled(true);
        tickUntil(() -> !results.isEmpty() && request.isDone());
        assertEquals(Status.RETRYING, results.remove().status());
        assertEquals(Status.RETRYING, request.join().status());
        assertEquals(List.of(Thread.currentThread()), readers);

        telemetry.close();
        plugin.setEnabled(false);
    }

    @Test
    void closingBeforeTheEnginePluginIsEnabledReadsNothing() throws Exception {
        JavaPlugin plugin = new ExampleLoader(server, dataFolder).load();
        plugin.onLoad();
        List<Object> events = new CopyOnWriteArrayList<>();
        Telemetry telemetry = whileLoading(plugin).onResult(events::add).start();
        telemetry.counts("n", () -> {
            events.add("read");
            return Map.of("a", 1);
        });
        Telemetry bean = MossPaper.CONTEXT.getBean(Telemetry.class);
        CompletableFuture<ReportResult> request = telemetry.reportNow();
        assertTrue(telemetry.ready().get());
        assertTrue(bean.ready().get());

        telemetry.close();
        // Spring does this too when another bean fails to load.
        MossPaper.CONTEXT.close();

        assertEquals(Status.CLOSED, request.get().status());
        assertTrue(telemetry.closeAsync().isDone(), "the telemetry thread has ended");
        assertTrue(bean.closeAsync().isDone());
        assertEquals(List.of(), events);
        assertFalse(Files.exists(pendingReports(plugin)));
        assertFalse(Files.exists(dataFolder.resolve("loading/telemetry/pending-reports.jsonl")));
    }

    @Test
    void doesNotWaitWhenTheOwnerHasNotAgreed() throws Exception {
        JavaPlugin plugin = new ExampleLoader(server, dataFolder).load();
        plugin.onLoad();
        Telemetry telemetry = whileLoading(plugin).consent(TelemetryConsent.OPT_IN).start();

        assertFalse(telemetry.ready().get());
        assertEquals(Status.DISABLED, telemetry.reportNow().get().status());
        telemetry.closeAsync().get();
        MossPaper.CONTEXT.close();
    }

    private void tickUntil(BooleanSupplier done) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (!done.getAsBoolean()) {
            assertTrue(System.nanoTime() < deadline, "no report within five seconds");
            server.getScheduler().performOneTick();
            Thread.sleep(1);
        }
    }

    /** A second client of the plugin that is due at once, with files of its own. */
    private TelemetryBuilder whileLoading(Plugin plugin) {
        return PaperTelemetry.builder(plugin).endpoint("http://127.0.0.1:1").writeKey("example")
                .consent(TelemetryConsent.OPT_OUT).initialDelay(Duration.ZERO).jitter(0)
                .dataDirectory(dataFolder.resolve("loading"));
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

    @Test
    void usesTheSchedulerThatRunsOnThePlatform() {
        Plugin plugin = MockBukkit.createMockPlugin();
        List<String> runs = new ArrayList<>();

        PaperTelemetry.serverExecutor(plugin, false).execute(() -> runs.add("main"));
        assertEquals(List.of(), server.globalTasks);
        server.getScheduler().performOneTick();
        assertEquals(List.of("main"), runs);

        PaperTelemetry.serverExecutor(plugin, true).execute(() -> runs.add("global"));
        server.getScheduler().performOneTick();
        assertEquals(List.of("main"), runs);
        assertEquals(1, server.globalTasks.size());
        server.globalTasks.getFirst().run();
        assertEquals(List.of("main", "global"), runs);
    }

    @Test
    void recognizesFolia() {
        String marker = "io.papermc.paper.threadedregions.RegionizedServer";
        assertFalse(PaperTelemetry.isFolia(server.getClass().getClassLoader()));
        assertTrue(PaperTelemetry.isFolia(new ClassLoader(server.getClass().getClassLoader()) {
            @Override
            protected Class<?> findClass(String name) throws ClassNotFoundException {
                if (!name.equals(marker)) throw new ClassNotFoundException(name);
                ClassWriter type = new ClassWriter(0);
                type.visit(Opcodes.V21, Opcodes.ACC_PUBLIC, name.replace('.', '/'), null, "java/lang/Object", null);
                byte[] bytes = type.toByteArray();
                return defineClass(name, bytes, 0, bytes.length);
            }
        }));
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

    /** Refuses tasks of a plugin that is not enabled, like Paper and unlike MockBukkit. */
    private static final class StrictScheduler extends BukkitSchedulerMock {

        @Override
        public synchronized BukkitTask runTask(Plugin plugin, Runnable task) {
            if (!plugin.isEnabled()) {
                throw new IllegalPluginAccessException("Plugin attempted to register task while disabled");
            }
            return super.runTask(plugin, task);
        }
    }

    /** Adds the region schedulers that MockBukkit lacks. Like on a paused Paper server, global tasks only pile up. */
    private static final class SchedulingServer extends ServerMock {

        private final List<Runnable> globalTasks = new ArrayList<>();
        private final StrictScheduler scheduler = new StrictScheduler();

        @Override
        public BukkitSchedulerMock getScheduler() {
            return scheduler;
        }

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
                    globalTasks.add((Runnable) args[1]);
                }
                return null;
            }));
        }
    }
}
