# Plugin telemetry

Anonymous usage statistics for Minecraft plugins, similar to bStats, for a collector that you run yourself. Plain Java 21
without dependencies. Works in any plugin, with or without Plugin Engine.

- [Install](#install)
- [Use it with Plugin Engine](#use-it-with-plugin-engine)
- [Use it in any other plugin](#use-it-in-any-other-plugin)
- [Metrics](#metrics)
- [Settings](#settings)
- [For server owners](#for-server-owners)
- [Privacy](#privacy)
- [The write key is public](#the-write-key-is-public)
- [Delivery](#delivery)
- [Threads and lifecycle](#threads-and-lifecycle)
- [Footprint](#footprint)
- [Wire format](#wire-format)
- [Test against a collector](#test-against-a-collector)

## Install

`plugin-engine-paper`, `plugin-engine-bungeecord` and `plugin-engine-velocity` contain this client since 1.11.0. Do not
add it again next to them. It does nothing, and loads no class, until your plugin starts it.

> **1.11.0 is not released yet.** Until it is on Maven Central, use a build of this branch as described under
> [Before the release](#before-the-release).

Without Plugin Engine, add the client and bundle it in your plugin jar:

```kotlin
plugins {
    java
    id("com.gradleup.shadow") version "9.2.2"
}

repositories {
    mavenCentral()
}

dependencies {
    implementation("gg.moonrise.engine:plugin-engine-telemetry:1.11.0")
}

tasks.shadowJar {
    relocate("gg.moonrise.engine", "com.example.plugin.libs.engine")
}
```

Always relocate `gg.moonrise.engine`, so that plugins with different versions do not collide. Existing rules for Plugin
Engine already cover the client, whose package is `gg.moonrise.engine.telemetry`. With Maven, use the
`maven-shade-plugin` with the same relocation.

### Before the release

Build the artifacts from source and publish them to your local Maven repository:

```bash
git clone --branch feat/telemetry https://github.com/moonrise-studios/plugin-engine
cd plugin-engine
./gradlew publishToMavenLocal
```

Then add `mavenLocal()` to the repositories of your plugin and use version `1.11.0`.

Every pushed commit is also published as `1.11.0-<first 7 characters of the commit>` to
`https://repo.moonrise.gg/repository/experimental/`. These builds are for tests only.

## Use it with Plugin Engine

Declare the client as a Spring bean and inject it where you count things:

```java
@Configuration
public class TelemetryConfiguration {

    @Bean
    public Telemetry telemetry(PaperPlugin plugin) {
        Telemetry telemetry = PaperTelemetry.builder(plugin)
                .endpoint("https://telemetry.example.com")
                .writeKey("the write key of your project")
                .start();
        telemetry.gauge("tps", () -> plugin.getServer().getTPS()[0]);
        return telemetry;
    }
}

@SpringComponent
@RequiredArgsConstructor
public class JoinListener implements Listener {

    private final Telemetry telemetry;

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        telemetry.counter("joins").increment();
    }
}
```

Spring closes the client when the plugin stops, after the `Disableable` components. The adapter provides the plugin
version, data directory, logger, server software, Minecraft version, player count and online mode.

The bean starts while the plugin is still loading. On Paper and Folia, its first report waits until the plugin is enabled
and the server ticks. A client that is closed before the plugin is enabled, for example because another bean fails, reads
and sends nothing.

| Platform | Adapter | Hooks run on |
| --- | --- | --- |
| Paper, Folia | `PaperTelemetry.builder(plugin)` | Main thread, on Folia the global region thread |
| BungeeCord | `BungeeTelemetry.builder(plugin)` | Telemetry thread |
| Velocity | `VelocityTelemetry.builder(server, plugin)` | Telemetry thread |

The adapters also accept plugins that do not extend the Engine base classes. Those have to call `close()` themselves.

## Use it in any other plugin

Tell the builder how to read the server and how to reach its main thread:

```java
public final class ExamplePlugin extends JavaPlugin {

    private Telemetry telemetry;

    @Override
    public void onEnable() {
        telemetry = Telemetry.builder()
                .endpoint("https://telemetry.example.com")
                .writeKey("the write key of your project")
                .pluginVersion(getPluginMeta().getVersion())
                .dataDirectory(getDataFolder().toPath())
                .logger(TelemetryLogger.of(getLogger()))
                .serverExecutor(task -> getServer().getScheduler().runTask(this, task))
                .platform(() -> new PlatformSnapshot(getServer().getName(), getServer().getMinecraftVersion(),
                        getServer().getOnlinePlayers().size(), getServer().getOnlineMode()))
                .start();
    }

    @Override
    public void onDisable() {
        if (telemetry != null) telemetry.close();
    }
}
```

On Folia use `task -> getServer().getGlobalRegionScheduler().execute(this, task)`. Do not use it on Paper, where these
tasks stop while an empty server is paused. On Spigot use `getDescription().getVersion()` and
`getServer().getBukkitVersion()`.

## Metrics

Every report contains the plugin version, server software, Minecraft version, player count, online mode, Java version,
operating system and CPU cores. Add your own metrics at any time and from any thread:

```java
// Events since the previous report. The collector adds them up.
telemetry.counter("joins").increment();
telemetry.counter("blocks-broken").add(64);

// The current value of a number. Set it yourself or let the client read it before each report.
telemetry.gauge("open-auctions").set(12);
telemetry.gauge("tps", () -> server.getTPS()[0]);

// One choice per server.
telemetry.category("language").set("en");
telemetry.category("storage", () -> config.storageType());

// Events per label.
telemetry.counts("commands").increment("home");
telemetry.counts("items-sold").add("DIAMOND", 5);

// How often values fall into ranges: up to 5, up to 25, up to 100, and more.
telemetry.histogram("query-ms", 5, 25, 100).record(elapsedMillis);
```

| bStats | Here |
| --- | --- |
| `SimplePie` | `category` |
| `AdvancedPie`, `SimpleBarChart`, `AdvancedBarChart` | `counts` |
| `DrilldownPie` | `counts` with labels such as `1.21/1.21.8`, or two metrics |
| `SingleLineChart` | `counter` for events, `gauge` for a current value |
| `MultiLineChart` | `counts` for events, one `gauge` per line for current values |

Rules:

- Names match `[a-zA-Z][a-zA-Z0-9_.-]{0,63}`. A plugin can have 64 metrics. Mistakes throw when the metric is created.
- Without a hook, the same name returns the same metric. Keep it in a field on hot paths to save the lookup.
- `counts` keeps the first 31 labels. Everything after that is counted as `Other`, so use a small fixed set of labels.
- Text is trimmed, stripped of control characters and cut to 96 UTF-8 bytes.
- A hook that throws or returns null, and a gauge that is not finite or beyond ±1e15, leaves the metric out of the
  report. The first failure of a hook is logged.
- A `counts` hook must return only what is new since its previous call. The collector adds up all reports. Returning a
  current state, such as items per category, would count it again every ten minutes. Use gauges for that. `close()` reads
  these hooks one last time.

`reportNow()` sends a report without waiting for the interval and returns a `CompletableFuture<ReportResult>`. Never
wait for it on the server thread.

## Settings

| Builder method | Default | Range |
| --- | --- | --- |
| `endpoint` | required | Base URL without `/v1/reports`. HTTPS, or HTTP to `localhost`, `127.0.0.0/8` and `[::1]` |
| `writeKey` | required | Visible ASCII |
| `consent` | `OPT_IN` | `OPT_IN` or `OPT_OUT` |
| `interval` | 10 minutes | 1 minute to 1 hour. The collector expects 10 minutes |
| `jitter` | 0.1 | 0 to 0.5 of the interval, in both directions |
| `initialDelay` | 1 minute | 0 to 1 hour. Up to `interval × jitter` is added |
| `retryBackoff` | 30 seconds to 10 minutes | 1 second to 1 day |
| `requestTimeout` | 10 seconds | 1 second to 1 minute, for connecting and for each read |
| `sharedInstallationId` | own id per plugin | Directory of the shared `installation-id` file |
| `onResult` | none | Called after every attempt, on the telemetry thread |

### Consent

With `OPT_IN`, the default, nothing is sent until the server owner sets `enabled=true`. With `OPT_OUT`, reports are sent
until the owner sets `enabled=false`:

```java
PaperTelemetry.builder(plugin).consent(TelemetryConsent.OPT_OUT)
```

Tell server owners about it in your plugin description either way. An explicit choice in the file always wins. A file
that was only generated is not a choice, so switching a plugin from `OPT_OUT` to `OPT_IN` works as expected.

### One id for several plugins

By default every plugin has its own random installation id, and nobody can tell that two plugins run on the same server.
If you publish several plugins and want to count a server once, point them to one directory:

```java
PaperTelemetry.builder(plugin)
        .sharedInstallationId(plugin.getDataFolder().toPath().resolveSibling("ExampleStudio"))
```

The collector can then link the reports of these plugins. Mention that in your privacy notes. Consent, undelivered
reports and write keys stay separate. Reports still waiting under a previous id are dropped after the switch.

## For server owners

Each plugin has its own `plugins/<plugin>/telemetry/` directory:

| File | Content |
| --- | --- |
| `config.properties` | `enabled=true`, `false` or `default`. Anything else, or an unreadable file, turns reporting off. Restart after a change |
| `installation-id` | A random id. If plugins share it, it is in their common directory next to an empty `installation-id.lock`. Delete it to get a new one. Delete it on copies of a server, which would otherwise count as one |
| `pending-reports.jsonl` | Reports that were not delivered before the last stop. Deleted when reporting is off |

To turn off every plugin that uses this client, start the server with `-Dmoonrise.telemetry.disabled=true` or the
environment variable `MOONRISE_TELEMETRY_DISABLED=true`. This overrides all configuration files.

While reporting is off, no request is made, metrics ignore updates and no telemetry thread is left.

## Privacy

Reports contain the values listed under [Metrics](#metrics), the random installation id and what the plugin adds. The
client does not read player names, player ids, addresses, host names or world data. Keep it that way: never put any of
them in a category or label. The collector necessarily sees the IP address of the server that connects to it.

## The write key is public

Anyone can extract the key from your published plugin. That is expected, because it can only add reports to one project
and cannot read anything. It also means that anyone can send made-up reports. Never use the statistics for billing,
licensing or security decisions, and never use another kind of credential as the write key.

The client does not log the key, does not repeat it in exceptions, does not follow redirects and does not send it over
unencrypted connections, except to the same machine.

## Delivery

- Only the response `204` confirms a report. Everything else keeps it for a retry or, as listed below, rejects it.
- A report has a random id and is never changed. Retries send the same bytes, so the collector can recognize a report
  whose confirmation was lost.
- While the server runs, at most one report waits. Metrics keep counting during an outage and the next report covers the
  whole time, so an outage costs time resolution but no counts and no memory.
- After a failure the client waits with exponential backoff and jitter, and at least as long as `Retry-After` says. It
  does not give up, because a waiting report costs one small request every few minutes.
- `400`, `409`, `413`, `415` and `422` mean that this report can never be accepted. It is dropped, including its counts,
  and a warning is logged.
- Any other success, redirects, a refused key and other `4xx` responses mean that the endpoint or key is wrong. They are
  retried about once per hour.
- On shutdown, undelivered reports are saved to `pending-reports.jsonl` and sent after the next start. At most 8 reports
  are kept. The collector assigns timestamps when a report arrives, so these counts appear at the later time.
- A crash or `kill -9` loses the counts since the last delivered report.
- A problem is logged once when it starts, not on every retry, and once when it is over. `lastResult()` and `onResult`
  show every attempt.

## Threads and lifecycle

- `start()` returns immediately. Files, DNS and network are used on one virtual thread per client. The client creates no
  platform thread. The JDK keeps a used connection open for a few seconds.
- Only hooks and the player count run on the server thread, once per report. Before the first report, the client waits
  until the server runs an empty task, however long the start takes.
- `close()` stops new updates from being reported, reads the server state and the `counts` hooks on the calling thread and
  waits for the telemetry thread to save undelivered counts. This normally takes a few milliseconds. Apart from the time
  that your own hooks take, it never waits longer than two seconds. A running request is aborted.
- Call `close()` in `onDisable()`. Without it the telemetry thread keeps the plugin's class loader alive after a reload.
- `closeAsync()` does the same without waiting. Use it only while the class loader and the JVM stay alive, for example
  when a feature is turned off at runtime.

## Footprint

`./gradlew :telemetry:footprint` measures the packaged client under load. Each client has 14 metrics, and each player
causes 20 updates from 8 threads. Results on a busy 6-core Linux server with Java 21 and G1:

| Clients in one JVM | Players | Updates | Heap per client | Platform threads added | Allocated per update |
| ---: | ---: | ---: | ---: | ---: | ---: |
| 1 | 100 | 2,000 | 35 KB | 0 | 5 B |
| 30 | 200 | 4,000 | 17 KB | 0 | 34 B |
| 30 | 1,000 | 20,000 | 19 KB | 0 | 13 B |
| 30 | 100,000 | 2,000,000 | 27 KB | 0 | 0.3 B |
| 1,000 | 1,000 | 20,000 | 15 KB | 0 | 40 B |
| 1,000 | 1,000,000 | 20,000,000 | 21 KB | 0 | 0.5 B |

A report of such a client has 2 KB, or 0.5 KB compressed. The first use of a label allocates its counter, and threads that
compete for a counter get separate cells, at most one per CPU core. After that, updates do not allocate. Neither memory
nor report size depends on the number of players. The values include JVM-wide caches, which weigh most with a single
client. The tool also prints the time per update, which depends mostly on how many threads compete for the CPU cores.

## Wire format

The client speaks version 1 of the protocol: `POST /v1/reports` with `Authorization: Bearer <write key>` and
`Content-Type: application/json`. Bodies from 1 KiB are sent with `Content-Encoding: gzip`. A body has at most 65536
bytes. Metrics that do not fit are left for the next report.

```json
{
  "schema": 1,
  "reportId": "3f0c2b9e-8f55-4c0e-9a51-0d2b7a6f1e11",
  "installationId": "b7f0e6a4-3c1d-4a57-8f0e-5d9c1a2b3c4d",
  "pluginVersion": "1.2.3",
  "platform": "Paper",
  "minecraftVersion": "1.21.8",
  "players": 12,
  "onlineMode": true,
  "javaVersion": "21.0.4",
  "os": "Linux",
  "cores": 8,
  "metrics": {
    "joins": {"type": "counter", "value": 12},
    "tps": {"type": "gauge", "value": 19.98},
    "storage": {"type": "category", "value": "SQLite"},
    "commands": {"type": "counts", "value": {"home": 12}},
    "latency": {"type": "histogram", "bounds": [5, 25], "counts": [1, 2, 3]}
  }
}
```

Counters, counts and histograms are differences to the previous report. Histogram bounds are inclusive upper limits and
the last count is everything above. `204` confirms a report.

The `schema` number and the path change only when an old collector could not read a new report. Both are independent of
the library version. Within a major version of Plugin Engine, the public API stays compatible.

## Test against a collector

`./gradlew :telemetry:check` tests the client without a collector: every metric and its limits, the exact request over
real local HTTP, retries with identical bytes, lost confirmations, concurrent updates during failures and restarts,
consent, shutdown during a request, class loader release and unsafe endpoints. The Paper and Velocity
adapters are tested through the Engine lifecycle on simulated servers, the BungeeCord adapter with a simulated plugin.

The integration driver sends real reports with the packaged jar and checks every response:

```bash
TELEMETRY_ENDPOINT=http://127.0.0.1:8080 TELEMETRY_KEY=... ./gradlew :telemetry:integrationDriver
```

`TELEMETRY_ENDPOINT` is the base URL. `TELEMETRY_KEY` is the write key of a project for tests. Both are read from the
environment, so the key stays out of the process list. `TELEMETRY_DATA` optionally names an empty directory where the
client's files are kept. The driver exits with 0 when every step worked and prints the installation id. Its
[Javadoc](src/test/java/gg/moonrise/engine/telemetry/tool/IntegrationDriver.java) lists the totals that the project
must show afterwards.

`./gradlew :telemetry:shadowJar` builds the jar as
`telemetry/build/libs/plugin-engine-telemetry-<version>.jar`. To run the driver without Gradle:

```bash
./gradlew :telemetry:shadowJar :telemetry:testClasses
java -cp "telemetry/build/libs/plugin-engine-telemetry-1.11.0.jar:telemetry/build/classes/java/test" \
    gg.moonrise.engine.telemetry.tool.IntegrationDriver
```
